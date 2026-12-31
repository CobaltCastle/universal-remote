package io.github.rakiir.universalremote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rakiir.universalremote.data.RemoteButtonEntity
import io.github.rakiir.universalremote.data.RemoteLayoutEntity
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.RemoteCommand
import io.github.rakiir.universalremote.models.layout.Bounds
import io.github.rakiir.universalremote.models.layout.ButtonColor
import io.github.rakiir.universalremote.models.layout.ButtonGeometry
import io.github.rakiir.universalremote.models.layout.ButtonGroup
import io.github.rakiir.universalremote.models.layout.ButtonShape
import io.github.rakiir.universalremote.models.layout.Point
import io.github.rakiir.universalremote.models.layout.RemoteCanvas
import io.github.rakiir.universalremote.models.layout.Rotation
import io.github.rakiir.universalremote.models.layout.Snapped
import java.util.UUID

/** Wider than this, a remote is centered instead of growing further. */
private val WIDEST = 540.dp
/** Very large text would push grouped buttons into each other; the canvas is enlarged with the screen already. */
private const val LARGEST_FONT_SCALE = 1.5f
private const val LONGEST_LABEL = 40

/** What is selected and moved together: a group, or a single button. */
private val RemoteButtonEntity.block get() = groupId ?: id

private fun List<PlacedButton>.union(): Bounds = map { it.bounds }.reduce(Bounds::union)

/** Blocks being dragged together: where it started, how far the finger went, and how it snaps from there. */
private class Drag(val blocks: Set<String>, val start: Map<String, Point>, val box: Bounds, val distance: Point, val snapped: Snapped) {
    fun placeOf(button: PlacedButton): Point = start.getValue(button.button.id) + distance + snapped.move
}

@Composable
fun RemoteLayoutScreen(vm: AppViewModel, nav: Navigator, layoutId: String, modifier: Modifier) {
    val layout by remember(layoutId) { vm.layout(layoutId) }.collectAsStateWithLifecycle(null)
    val stored by remember(layoutId) { vm.buttons(layoutId) }.collectAsStateWithLifecycle(emptyList())
    BoxWithConstraints(modifier.fillMaxSize()) {
        val scale = min(maxWidth, WIDEST) / RemoteCanvas.WIDTH.dp
        layout?.let { RemoteLayout(vm, nav, it, stored, scale) }
    }
}

@Composable
private fun RemoteLayout(vm: AppViewModel, nav: Navigator, l: RemoteLayoutEntity, stored: List<RemoteButtonEntity>, scale: Float) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    // While this is on, taps add to the selection instead of replacing it.
    var selectingMore by rememberSaveable { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var addingGroup by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    // One canvas unit is one dp of this density, so everything on the canvas scales with it.
    val screen = LocalDensity.current
    val density = remember(screen, scale) { Density(screen.density * scale, screen.fontScale.coerceAtMost(LARGEST_FONT_SCALE)) }
    val measurer = rememberTextMeasurer()
    val looks = remember(density, measurer) { ButtonLooks(measurer, density) }

    // Changes count from the moment they are made, not only once they come back from the
    // database, so that quick taps build on each other and a dropped button does not jump back.
    // They are kept while the screen is open: nothing else changes these buttons, and what the
    // database reports in between can be older than the last tap.
    var changes by remember { mutableStateOf(emptyMap<String, RemoteButtonEntity>()) }
    val buttons = remember(stored, changes) { stored.map { changes[it.id] ?: it } }
    // Works on the latest state, not on the one last drawn: on a slow phone the next tap can come before that.
    fun change(ids: List<String>, transform: (RemoteButtonEntity) -> RemoteButtonEntity) {
        val changed = ids.mapNotNull { id -> changes[id] ?: stored.firstOrNull { it.id == id } }.map(transform)
        changes = changes + changed.associateBy { it.id }
        vm.saveButtons(changed)
    }
    fun savePlaces(placed: List<PlacedButton>) {
        val centers = placed.associate { it.button.id to it.center }
        change(placed.map { it.button.id }) { it.copy(x = centers.getValue(it.id).x, y = centers.getValue(it.id).y) }
    }

    var drag by remember { mutableStateOf<Drag?>(null) }
    val resting = remember(buttons, looks) { place(buttons, l.columns, looks) }
    val placed = drag?.let { d -> resting.map { if (it.button.id in d.start) PlacedButton(it.button, it.look, d.placeOf(it)) else it } } ?: resting
    LaunchedEffect(resting) {
        val unplaced = resting.filter { it.button.x == null || it.button.y == null }
        if (unplaced.isNotEmpty()) savePlaces(unplaced)
    }

    val selection = placed.filter { editing && it.button.block in selected }
    fun select(blocks: List<String>) { selected = blocks; selectingMore = false }

    /** Moves the selected blocks, and then all of them up or down if they would cover others. */
    fun arrange(moves: Map<String, Point>) {
        val moved = selection.map { PlacedButton(it.button, it.look, it.center + (moves[it.button.block] ?: Point(0f, 0f))) }
        val others = placed.filter { it.button.block !in selected }
        val off = RemoteCanvas.moveOffOthers(moved.map { it.outline }, others.map { it.outline }, onlyVertically = true)
        savePlaces(moved.map { PlacedButton(it.button, it.look, it.center + off) })
    }
    val nextPosition = (buttons.maxOfOrNull { it.position } ?: -1) + 1

    Column(Modifier.fillMaxSize()) {
        Text(l.name, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            TextButton(onClick = { editing = !editing; select(emptyList()) }) { Text(if (editing) "Done" else "Edit") }
            if (editing) {
                TextButton(onClick = { adding = true }) { Text("+ Button") }
                TextButton(onClick = { addingGroup = true }) { Text("+ Group") }
                TextButton(onClick = { rename = true }) { Text("Rename") }
                TextButton(onClick = { confirmDelete = true }) { Text("Delete remote") }
            }
        }
        if (buttons.isEmpty()) {
            Text(
                if (editing) "Add a button, or a group such as a direction pad." else "No buttons yet. Tap Edit, then + Button or + Group.",
                Modifier.padding(horizontal = 16.dp),
            )
        } else if (editing && selection.isEmpty()) {
            Text("Drag buttons to move them. Tap one to change it.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        CompositionLocalProvider(LocalDensity provides density) {
            RemoteSurface(
                Modifier.weight(1f).fillMaxWidth(), placed, editing, selected, drag,
                onPress = { vm.send(it.deviceId, it.commandPayload) },
                onSelect = { block ->
                    when {
                        block == null -> select(emptyList())
                        !selectingMore -> selected = listOf(block)
                        else -> selected = if (block in selected) selected - block else selected + block
                    }
                },
                onDrag = { drag = it },
                onDrop = { dropped ->
                    drag = null
                    if (!dropped.isNullOrEmpty()) {
                        val others = placed.filter { p -> dropped.none { it.button.id == p.button.id } }
                        val move = RemoteCanvas.moveOffOthers(dropped.map { it.outline }, others.map { it.outline })
                        savePlaces(dropped.map { PlacedButton(it.button, it.look, it.center + move) })
                        val blocks = dropped.map { it.button.block }.distinct()
                        if (!selected.containsAll(blocks)) selected = if (selectingMore) selected + blocks else blocks
                    }
                },
                onStep = { block, way ->
                    val members = placed.filter { it.button.block == block }
                    val by = way * RemoteCanvas.GRID
                    val move = by + RemoteCanvas.keepOnCanvas(members.union().moved(by))
                    savePlaces(members.map { PlacedButton(it.button, it.look, it.center + move) })
                },
            )
        }
        if (selection.isNotEmpty()) {
            ButtonEditor(
                selection.map { it.button },
                selectingMore = selectingMore,
                onSelectMore = { selectingMore = !selectingMore },
                onCenter = {
                    val move = RemoteCanvas.center(selection.union())
                    arrange(selection.associate { it.button.block to move })
                },
                onSpace = {
                    val blocks = selection.groupBy { it.button.block }
                    val moves = RemoteCanvas.spaceEvenly(blocks.values.map { it.union() })
                    if (moves == null) vm.notify("These buttons are too wide for one row") else arrange(blocks.keys.zip(moves).toMap())
                },
                onChange = { transform -> change(selection.map { it.button.id }, transform) },
                onDelete = { vm.deleteButtons(selection.map { it.button.id }); select(emptyList()) },
                onUngroup = { change(selection.map { it.button.id }) { it.copy(groupId = null) }; select(emptyList()) },
            )
        }
    }

    if (adding) {
        DeviceCommandPicker(vm, onPick = { d, c ->
            adding = false
            val size = looks.of(c.label, ButtonShape.DEFAULT, 0).fitted
            val at = RemoteCanvas.freeSpot(size.width, size.height, placed.map { it.bounds })
            val new = RemoteButtonEntity(UUID.randomUUID().toString(), l.id, nextPosition, c.label, d.id, c.payload, at.x, at.y, commandName = c.label)
            vm.saveButtons(listOf(new))
            select(listOf(new.id))
        }, onDismiss = { adding = false })
    }
    if (addingGroup) {
        ButtonGroupPicker(vm, onPick = { group, d, commands ->
            addingGroup = false
            val box = group.bounds
            val corner = RemoteCanvas.freeSpot(box.width, box.height, placed.map { it.bounds }) - box.center
            // A group of one is an ordinary button, so all of it can be changed.
            val groupId = if (group.parts.size > 1) UUID.randomUUID().toString() else null
            val new = group.parts.mapIndexed { i, part ->
                val command = commands[part.name]
                val at = corner + part.offset
                RemoteButtonEntity(
                    UUID.randomUUID().toString(), l.id, nextPosition + i, part.label, d.id.takeIf { command != null }, command?.payload.orEmpty(),
                    at.x, at.y, part.shape.id, part.rotation, groupId = groupId, commandName = command?.label,
                )
            }
            vm.saveButtons(new)
            select(listOf(new.first().block))
        }, onDismiss = { addingGroup = false })
    }
    if (rename) {
        TextInputDialog("Rename remote", "Name", initial = l.name,
            onConfirm = { vm.updateRemote(l.copy(name = it.ifBlank { l.name })); rename = false }, onDismiss = { rename = false })
    }
    if (confirmDelete) {
        ConfirmDialog("Delete ${l.name}?", "Only this remote layout is deleted. Your devices are not affected.", "Delete",
            onConfirm = { confirmDelete = false; vm.deleteRemote(l.id); nav.back() }, onDismiss = { confirmDelete = false })
    }
}

/** Sizes the buttons, and arranges those that have no place yet below the others. */
private fun place(buttons: List<RemoteButtonEntity>, perRow: Int, looks: ButtonLooks): List<PlacedButton> {
    val (done, open) = buttons.map { it to looks.of(it.label, ButtonShape.of(it.shape), it.rotation) }.partition { (b, _) -> b.x != null && b.y != null }
    val placed = done.map { (b, look) ->
        val at = Point(b.x!!, b.y!!)
        PlacedButton(b, look, at + RemoteCanvas.keepOnCanvas(Bounds.around(at, look.fitted.width, look.fitted.height)))
    }
    if (open.isEmpty()) return placed
    val places = RemoteCanvas.arrange(
        open.map { (_, look) -> look.fitted.width to look.fitted.height }, perRow, placed.maxOfOrNull { it.bounds.bottom } ?: 0f,
    )
    return placed + open.zip(places) { (b, look), at -> PlacedButton(b, look, at) }
}

/** The canvas with the buttons. It scrolls if they need more room than the screen has. */
@Composable
private fun RemoteSurface(
    modifier: Modifier,
    placed: List<PlacedButton>,
    editing: Boolean,
    selected: List<String>,
    drag: Drag?,
    onPress: (RemoteButtonEntity) -> Unit,
    onSelect: (String?) -> Unit,
    onDrag: (Drag) -> Unit,
    onDrop: (List<PlacedButton>?) -> Unit,
    onStep: (String, Point) -> Unit,
) {
    // Gestures outlive a composition, so they must not hold on to what it was given.
    val now by rememberUpdatedState(placed)
    val nowSelected by rememberUpdatedState(selected)
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val dots = MaterialTheme.colorScheme.outlineVariant
    val guides = MaterialTheme.colorScheme.primary

    BoxWithConstraints(modifier, contentAlignment = Alignment.TopCenter) {
        val viewport = maxHeight.value
        val lowest = placed.maxOfOrNull { it.bounds.bottom } ?: 0f
        // While editing there is always room to drag something further down.
        val height = maxOf(viewport, lowest + if (editing) 160f else 16f)

        LaunchedEffect(selected, viewport) {
            // With several, the screen stays where the user is choosing.
            val box = now.filter { it.button.block == selected.singleOrNull() }.ifEmpty { return@LaunchedEffect }.union()
            val top = scroll.value / density.density
            val target = when {
                box.top < top -> box.top - RemoteCanvas.MARGIN
                box.bottom > top + viewport -> minOf(box.bottom + RemoteCanvas.MARGIN - viewport, box.top)
                else -> return@LaunchedEffect
            }
            scroll.animateScrollTo((target * density.density).toInt())
        }

        Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            Box(
                Modifier
                    .size(RemoteCanvas.WIDTH.dp, height.dp)
                    .then(if (editing) Modifier.pointerInput(Unit) { detectTapGestures { onSelect(null) } } else Modifier)
                    .drawBehind {
                        if (!editing) return@drawBehind
                        val step = 2 * RemoteCanvas.GRID
                        val points = buildList {
                            var y = step
                            while (y < height) {
                                var x = step
                                while (x < RemoteCanvas.WIDTH) { add(Offset(x.dp.toPx(), y.dp.toPx())); x += step }
                                y += step
                            }
                        }
                        drawPoints(points, PointMode.Points, dots, 2.dp.toPx(), StrokeCap.Round)
                        drag?.snapped?.guideX?.let { drawLine(guides, Offset(it.dp.toPx(), 0f), Offset(it.dp.toPx(), size.height), 1.dp.toPx()) }
                        drag?.snapped?.guideY?.let { drawLine(guides, Offset(0f, it.dp.toPx()), Offset(size.width, it.dp.toPx()), 1.dp.toPx()) }
                    },
            ) {
                placed.forEach { p ->
                    val button = p.button
                    key(button.id) {
                        val active = editing && button.block in (drag?.blocks ?: selected)
                        RemoteButtonView(
                            p,
                            if (!editing) Modifier else Modifier
                                .pointerInput(button.id, button.block) {
                                    // Kept here, because several events can arrive before the next composition.
                                    var d: Drag? = null
                                    detectDragGestures(
                                        onDragStart = {
                                            val blocks = if (button.block in nowSelected) nowSelected.toSet() else setOf(button.block)
                                            val members = now.filter { it.button.block in blocks }
                                            d = Drag(blocks, members.associate { it.button.id to it.center }, members.union(), Point(0f, 0f), Snapped(Point(0f, 0f)))
                                                .also(onDrag)
                                        },
                                        onDragEnd = { d?.let { end -> onDrop(now.filter { it.button.id in end.start }.map { PlacedButton(it.button, it.look, end.placeOf(it)) }) } },
                                        onDragCancel = { onDrop(null) },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            d = d?.let { last ->
                                                val distance = last.distance + Point(amount.x.toDp().value, amount.y.toDp().value)
                                                val others = now.filter { it.button.block !in last.blocks }.map { it.bounds }
                                                Drag(last.blocks, last.start, last.box, distance, RemoteCanvas.snap(last.box.moved(distance), others))
                                            }?.also(onDrag)
                                        },
                                    )
                                },
                            selected = active,
                            moves = if (editing) MoveActions { onStep(button.block, it) } else null,
                            onClick = when {
                                editing -> { { onSelect(button.block) } }
                                button.commandPayload.isNotEmpty() -> { { onPress(button) } }
                                else -> null
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Changes what is selected. Several buttons, or a group, can only be recolored, arranged or deleted as a whole. */
@Composable
private fun ButtonEditor(
    buttons: List<RemoteButtonEntity>,
    selectingMore: Boolean,
    onSelectMore: () -> Unit,
    onCenter: () -> Unit,
    onSpace: () -> Unit,
    onChange: ((RemoteButtonEntity) -> RemoteButtonEntity) -> Unit,
    onDelete: () -> Unit,
    onUngroup: () -> Unit,
) {
    val single = buttons.singleOrNull()?.takeIf { it.groupId == null }
    val blocks = buttons.map { it.block }.distinct().size
    var editText by remember(single?.id) { mutableStateOf(false) }
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    single?.let { it.commandName ?: it.label } ?: if (blocks == 1) "Button group" else "$blocks selected", Modifier.weight(1f),
                    maxLines = 1, style = MaterialTheme.typography.titleMedium,
                )
                if (single != null) TextButton(onClick = { editText = true }) { Text("Edit text") }
                else if (blocks == 1) TextButton(onClick = onUngroup) { Text("Ungroup") }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
            if (single != null) {
                val shape = ButtonShape.of(single.shape)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    ButtonShape.entries.forEach { choice ->
                        ShapeChoice(choice, choice == shape) { onChange { it.copy(shape = choice.id) } }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Rotate", Modifier.padding(end = 8.dp))
                    TextButton(enabled = shape.rotates, onClick = { onChange { it.copy(rotation = Rotation.counterclockwise(it.rotation)) } }) {
                        Text("↺ 45°", Modifier.semantics { contentDescription = "Rotate counterclockwise" })
                    }
                    Text(if (shape.rotates) "${Rotation.normalize(single.rotation)}°" else "–")
                    TextButton(enabled = shape.rotates, onClick = { onChange { it.copy(rotation = Rotation.clockwise(it.rotation)) } }) {
                        Text("↻ 45°", Modifier.semantics { contentDescription = "Rotate clockwise" })
                    }
                }
            }
            Row {
                TextButton(onClick = onSelectMore) { Text(if (selectingMore) "✓ Select more" else "Select more") }
                TextButton(onClick = onCenter) { Text("Center") }
                TextButton(enabled = blocks > 1, onClick = onSpace) { Text("Space evenly") }
            }
            if (selectingMore) Text("Tap buttons to add or remove them.", style = MaterialTheme.typography.bodySmall)
            Row {
                ButtonColor.entries.forEach { choice ->
                    ColorChoice(choice, Modifier.weight(1f), buttons.all { ButtonColor.of(it.color) == choice }) { onChange { it.copy(color = choice.id) } }
                }
            }
        }
    }
    if (editText && single != null) {
        TextInputDialog("Button text", "Text", initial = single.label,
            onConfirm = { text -> onChange { it.copy(label = text.trim().take(LONGEST_LABEL).ifEmpty { it.label }) }; editText = false },
            onDismiss = { editText = false })
    }
}

@Composable
private fun ShapeChoice(shape: ButtonShape, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val color = if (selected) colors.primary else colors.onSurfaceVariant
    val fitted = remember(shape) { ButtonGeometry.fit(shape, 0, 0f, 0f) }
    Box(
        Modifier.size(48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = shape.title },
        contentAlignment = Alignment.Center,
    ) {
        if (shape == ButtonShape.TEXT) {
            Text("Aa", color = color)
        } else {
            val size = 32f / maxOf(fitted.width, fitted.height)
            Canvas(Modifier.size((fitted.width * size).dp, (fitted.height * size).dp)) {
                drawButtonShape(fitted, if (selected) color else Color.Transparent, color)
            }
        }
    }
}

@Composable
private fun ColorChoice(color: ButtonColor, modifier: Modifier, selected: Boolean, onClick: () -> Unit) {
    val fill = colorsOf(color, ButtonShape.CIRCLE).fill
    val ring = MaterialTheme.colorScheme.onSurface
    Canvas(modifier.height(48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = color.title }) {
        drawCircle(fill, 13.dp.toPx())
        drawCircle(ring, (if (selected) 16 else 13).dp.toPx(), style = Stroke((if (selected) 2.5f else 0.5f).dp.toPx()))
    }
}

/**
 * Asks for a group and a device, and finds the device's commands for it. For those it does not
 * find, for example because the user wrote the device's commands, it asks. The result is by name of the part.
 */
@Composable
private fun ButtonGroupPicker(vm: AppViewModel, onPick: (ButtonGroup, Device, Map<String, RemoteCommand>) -> Unit, onDismiss: () -> Unit) {
    val devices by vm.devices.collectAsStateWithLifecycle()
    var group by remember { mutableStateOf<ButtonGroup?>(null) }
    var device by remember { mutableStateOf<Device?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(emptyMap<String, RemoteCommand>()) }
    val g = group
    val d = device
    if (g == null) {
        PickerDialog("Choose a button group", ButtonGroup.entries, { it.title }, { group = it }, onDismiss, subtitle = { it.contents })
        return
    }
    if (d == null) {
        PickerDialog("Choose a device", devices, { it.name }, { device = it }, onDismiss)
        return
    }
    val commands = remember(d) { vm.commandsFor(d) }.collectAsStateWithLifecycle(null).value ?: return
    val buttons = g.parts.filter { it.commandIds.isNotEmpty() }
    val found = buttons.mapNotNull { part ->
        val command = chosen[part.name] ?: part.commandIds.firstNotNullOfOrNull { id -> commands.firstOrNull { !it.custom && it.id == id } }
            // A command the user wrote counts if it is called the same.
            ?: commands.firstOrNull { it.custom && it.label.equals(part.name, ignoreCase = true) }
        command?.let { part.name to it }
    }.toMap()
    val missing = buttons.firstOrNull { it.name !in found }
    if (found.isEmpty() && buttons.size > 1 && !choosing) {
        ConfirmDialog(
            "No buttons for this", "The app knows no \"${g.title}\" commands for ${d.name}. You can choose a command for each of the ${buttons.size} buttons yourself.",
            "Choose", onConfirm = { choosing = true }, onDismiss = onDismiss,
        )
    } else if (missing == null) {
        LaunchedEffect(Unit) { onPick(g, d, found) }
    } else {
        PickerDialog("${d.name} has no known command for \"${missing.name}\". Choose one", commands, { it.label }, { chosen = chosen + (missing.name to it) }, onDismiss)
    }
}

private val ButtonGroup.contents get() = if (this == ButtonGroup.NUMBERS) "0 to 9" else parts.filter { it.commandIds.isNotEmpty() }.joinToString { it.name }
