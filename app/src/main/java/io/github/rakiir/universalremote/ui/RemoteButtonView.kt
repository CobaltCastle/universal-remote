package io.github.rakiir.universalremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.rakiir.universalremote.data.RemoteButtonEntity
import io.github.rakiir.universalremote.models.layout.Bounds
import io.github.rakiir.universalremote.models.layout.ButtonColor
import io.github.rakiir.universalremote.models.layout.ButtonGeometry
import io.github.rakiir.universalremote.models.layout.ButtonShape
import io.github.rakiir.universalremote.models.layout.FittedShape
import io.github.rakiir.universalremote.models.layout.POWER_SYMBOL
import io.github.rakiir.universalremote.models.layout.Point
import kotlin.math.ceil

/** What a button looks like: its shape at the size its text needs, and the text itself. */
internal class ButtonLook(val fitted: FittedShape, val text: TextLayoutResult?, val symbol: String?)

/** Arrows are drawn, because fonts show some of them as colorful emoji. The value is the direction in degrees.
 * The power symbol is drawn too, because many phones have no font with it. */
private val ARROWS = mapOf("▲" to 0, "▶" to 90, "▼" to 180, "◀" to 270)
private const val SYMBOL_SIZE = 20f

private val WORDS = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
private val SYMBOL = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
private val CHARACTER = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
private val CAPTION = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)

/** Remembers looks, because all buttons are placed again with every movement of a finger. [density] is that of the canvas. */
internal class ButtonLooks(private val measurer: TextMeasurer, private val density: Density) {
    private val known = HashMap<Triple<String, ButtonShape, Int>, ButtonLook>()

    fun of(label: String, shape: ButtonShape, rotation: Int): ButtonLook =
        known.getOrPut(Triple(label, shape, rotation)) { measurer.look(label, shape, rotation, density) }
}

/** Finds the line breaks with which the shape needs the least space. */
private fun TextMeasurer.look(label: String, shape: ButtonShape, rotation: Int, density: Density): ButtonLook {
    if (label in ARROWS || label == POWER_SYMBOL) {
        return ButtonLook(ButtonGeometry.fit(shape, rotation, SYMBOL_SIZE, SYMBOL_SIZE), null, label)
    }
    val style = when {
        label.length == 1 && !label[0].isLetterOrDigit() -> SYMBOL
        label.length == 1 -> CHARACTER
        shape == ButtonShape.TEXT -> CAPTION
        else -> WORDS
    }
    val oneLine = measure(label, style, density = density)
    val narrowest = ceil(oneLine.multiParagraph.intrinsics.minIntrinsicWidth).toInt() + 1
    val candidates = if (shape == ButtonShape.TEXT || ' ' !in label) listOf(oneLine) else {
        listOf(oneLine) + listOf(0.7f, 0.5f, 0.35f).map { maxOf(ceil(oneLine.size.width * it).toInt(), narrowest) }.distinct().map { limit ->
            val broken = measure(label, style, constraints = Constraints(maxWidth = limit), density = density)
            val width = (0 until broken.lineCount).maxOf { broken.getLineRight(it) - broken.getLineLeft(it) }
            measure(label, style, constraints = Constraints.fixedWidth(minOf(ceil(width).toInt() + 1, limit)), density = density)
        }
    }
    return candidates.map {
        ButtonLook(ButtonGeometry.fit(shape, rotation, it.size.width / density.density, it.size.height / density.density), it, null)
    }.minBy { it.fitted.width * it.fitted.height }
}

/** A button with its look and its place on the canvas. */
internal class PlacedButton(val button: RemoteButtonEntity, val look: ButtonLook, val center: Point) {
    val bounds get() = Bounds.around(center, look.fitted.width, look.fitted.height)
    val outline get() = Point(bounds.left, bounds.top).let { corner -> look.fitted.outline.map { it + corner } }
}

private fun FittedShape.path(density: Float) = Path().apply {
    outline.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * density, p.y * density) else lineTo(p.x * density, p.y * density) }
    close()
}

private class PolygonShape(private val fitted: FittedShape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Generic(fitted.path(density.density))
}

internal class ButtonColors(val fill: Color, val content: Color)

/** The color of a button and of what is written on it. A caption without a shape gets a color that is readable on the screen. */
@Composable
internal fun colorsOf(color: ButtonColor, shape: ButtonShape): ButtonColors {
    val scheme = MaterialTheme.colorScheme
    if (shape != ButtonShape.TEXT) {
        return when (color) {
            ButtonColor.DEFAULT -> ButtonColors(scheme.secondaryContainer, scheme.onSecondaryContainer)
            ButtonColor.RED -> ButtonColors(Color(0xFFC62828), Color.White)
            ButtonColor.ORANGE -> ButtonColors(Color(0xFFFB8C00), Color.Black)
            ButtonColor.YELLOW -> ButtonColors(Color(0xFFFDD835), Color.Black)
            ButtonColor.GREEN -> ButtonColors(Color(0xFF2E7D32), Color.White)
            ButtonColor.BLUE -> ButtonColors(Color(0xFF1565C0), Color.White)
            ButtonColor.CYAN -> ButtonColors(Color(0xFF26C6DA), Color.Black)
            ButtonColor.PURPLE -> ButtonColors(Color(0xFF7B1FA2), Color.White)
            ButtonColor.LIGHT_GREY -> ButtonColors(Color(0xFFCFCFCF), Color.Black)
        }
    }
    val dark = scheme.background.luminance() < 0.5f
    val text = when (color) {
        ButtonColor.DEFAULT -> scheme.onBackground
        ButtonColor.RED -> Color(if (dark) 0xFFFF8A80 else 0xFFC62828)
        ButtonColor.ORANGE -> Color(if (dark) 0xFFFFB74D else 0xFFB34700)
        ButtonColor.YELLOW -> Color(if (dark) 0xFFFFE57F else 0xFF7A5F00)
        ButtonColor.GREEN -> Color(if (dark) 0xFF81C784 else 0xFF2E7D32)
        ButtonColor.BLUE -> Color(if (dark) 0xFF82B1FF else 0xFF1565C0)
        ButtonColor.CYAN -> Color(if (dark) 0xFF4DD0E1 else 0xFF006978)
        ButtonColor.PURPLE -> Color(if (dark) 0xFFCE93D8 else 0xFF7B1FA2)
        ButtonColor.LIGHT_GREY -> Color(if (dark) 0xFFCFCFCF else 0xFF616161)
    }
    return ButtonColors(Color.Transparent, text)
}

/** Draws the shape, filling the size it was given. Also used for the choices in the editor. */
internal fun DrawScope.drawButtonShape(fitted: FittedShape, color: Color, outline: Color? = null) {
    val path = fitted.path(size.width / fitted.width)
    drawPath(path, color)
    outline?.let { drawPath(path, it, style = Stroke(2.dp.toPx())) }
}

/** How a button that cannot be dragged with a finger is moved, for example with a screen reader. */
internal class MoveActions(val move: (Point) -> Unit)

/**
 * One button on the canvas. Only the shape itself reacts to touch, so buttons whose
 * corners are close together do not get in each other's way; that goes for [gestures] too. [onClick] is null for a caption.
 */
@Composable
internal fun RemoteButtonView(
    placed: PlacedButton,
    gestures: Modifier = Modifier,
    selected: Boolean = false,
    moves: MoveActions? = null,
    onClick: (() -> Unit)?,
) {
    val button = placed.button
    val look = placed.look
    val shape = ButtonShape.of(button.shape)
    val colors = colorsOf(ButtonColor.of(button.color), shape)
    val missing = button.deviceId == null && button.commandPayload.isNotEmpty()
    val alpha = if (missing) 0.4f else 1f
    val highlight = MaterialTheme.colorScheme.primary
    val clip = remember(look.fitted) { PolygonShape(look.fitted) }
    val description = (button.commandName ?: button.label) + if (missing) " (device missing)" else ""
    Box(
        Modifier
            // A selected button is on top, so that it is not dragged underneath others.
            .zIndex(if (selected) 1f else 0f)
            .absoluteOffset(placed.bounds.left.dp, placed.bounds.top.dp)
            .size(look.fitted.width.dp, look.fitted.height.dp)
            .drawBehind {
                drawButtonShape(look.fitted, colors.fill.copy(alpha = colors.fill.alpha * alpha), highlight.takeIf { selected })
            }
            .clip(clip)
            .then(gestures)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {
                text = AnnotatedString(button.label)
                if (description != button.label) contentDescription = description
                if (moves != null) {
                    this.selected = selected
                    role = Role.Button
                    customActions = listOf("up" to Point(0f, -1f), "down" to Point(0f, 1f), "left" to Point(-1f, 0f), "right" to Point(1f, 0f))
                        .map { (name, way) -> CustomAccessibilityAction("Move $name") { moves.move(way); true } }
                }
            }
            .drawBehind {
                val center = Offset(look.fitted.textCenter.x.dp.toPx(), look.fitted.textCenter.y.dp.toPx())
                val content = colors.content.copy(alpha = alpha)
                when (look.symbol) {
                    null -> Unit
                    POWER_SYMBOL -> drawPower(center, content)
                    else -> drawArrow(center, ARROWS.getValue(look.symbol), content)
                }
                look.text?.let { drawText(it, content, center - Offset(it.size.width / 2f, it.size.height / 2f)) }
            },
    )
}

/** A ring that is open at the top, with a line in the opening. */
private fun DrawScope.drawPower(center: Offset, color: Color) {
    val radius = 8.5.dp.toPx()
    val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
    drawArc(color, -90f + 38f, 360f - 76f, useCenter = false, topLeft = center - Offset(radius, radius), size = Size(2 * radius, 2 * radius), style = stroke)
    drawLine(color, center - Offset(0f, radius + 1.dp.toPx()), center - Offset(0f, 1.dp.toPx()), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawArrow(center: Offset, degrees: Int, color: Color) {
    val corners = listOf(Point(0f, -7f), Point(9f, 7f), Point(-9f, 7f)).map { it.rotated(degrees) }
    drawPath(
        Path().apply {
            corners.forEachIndexed { i, p ->
                val at = center + Offset(p.x.dp.toPx(), p.y.dp.toPx())
                if (i == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
            }
            close()
        },
        color,
    )
}
