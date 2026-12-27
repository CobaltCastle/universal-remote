package io.github.rakiir.universalremote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.rakiir.universalremote.core.setup.FoundTv
import io.github.rakiir.universalremote.core.setup.IrAnswer
import io.github.rakiir.universalremote.core.setup.IrTestState
import io.github.rakiir.universalremote.core.setup.NextStep
import io.github.rakiir.universalremote.core.setup.SetupAdvice
import io.github.rakiir.universalremote.core.setup.SetupResult
import io.github.rakiir.universalremote.core.setup.SetupState
import io.github.rakiir.universalremote.core.setup.TvSetup
import io.github.rakiir.universalremote.models.catalog.CompatibleProtocol
import io.github.rakiir.universalremote.models.catalog.ManufacturerDefinition

private const val FIND_MODEL_HELP =
    "The model number is on a label on the back of the TV, and in its settings under About, Support or System information."

/** Guided setup: manufacturer, model, finding the TV, choosing how to control it. */
@Composable
fun TvSetupScreen(vm: AppViewModel, nav: Navigator, deviceId: String?, modifier: Modifier) {
    val model: SetupViewModel = viewModel(factory = SetupViewModel.Factory)
    LaunchedEffect(deviceId) { model.begin(deviceId) }
    DisposableEffect(Unit) { onDispose { model.stopSearch() } }
    val current by model.setup.collectAsStateWithLifecycle()
    val setup = current ?: return
    val state by setup.state.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var manufacturer by remember(setup) { mutableStateOf<ManufacturerDefinition?>(null) }

    fun finish(saved: SetupResult.Saved, protocolId: String) {
        nav.back()
        if (deviceId == null) nav.go(Screen.DeviceRemote(saved.deviceId))
        if (saved.needsPairing) nav.go(pairingScreen(saved.deviceId, saved.connectionId, protocolId))
    }

    val chosen = manufacturer
    BackHandler(enabled = chosen != null || state.advice != null || (deviceId == null && state.selection != null)) {
        when {
            state.infrared != null -> setup.stopTest()
            state.advice != null -> setup.unpick()
            state.selection != null && deviceId == null -> setup.clearSelection()
            else -> manufacturer = null
        }
    }
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        when {
            state.selection == null && chosen == null -> ManufacturerStep(setup) { manufacturer = it }
            state.selection == null && chosen != null -> ModelStep(setup, chosen)
            state.advice == null -> FindStep(model, state, setup)
            else -> ConnectStep(vm, model, setup, state, ::finish)
        }
    }
}

@Composable
private fun ManufacturerStep(setup: TvSetup, onPick: (ManufacturerDefinition) -> Unit) {
    var query by remember { mutableStateOf("") }
    val makers = remember(query) { setup.database.manufacturers(query) }
    Text("Who made the TV?", style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(query, { query = it }, label = { Text("Search manufacturers") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (makers.isEmpty()) {
        Text("This manufacturer is not in the list. If the TV runs Roku TV, Fire TV, Android TV or Google TV, choose that instead. " +
            "Otherwise go back and choose \"Other device\".")
    }
    LazyColumn {
        items(makers, key = { it.id }) { maker ->
            ListItem(headlineContent = { Text(maker.name) }, modifier = Modifier.clickableRow { onPick(maker) })
            HorizontalDivider()
        }
    }
}

@Composable
private fun ModelStep(setup: TvSetup, maker: ManufacturerDefinition) {
    var query by remember { mutableStateOf("") }
    val choices = remember(query) { setup.database.models(maker.id, query) }
    Text("Which ${maker.name} TV is it?", style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(query, { query = it }, label = { Text("Model number, series or year") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (query.isNotBlank()) Button(onClick = { setup.select(maker.id, query) }) { Text("Use \"${query.trim()}\"") }
        OutlinedButton(onClick = { setup.select(maker.id) }) { Text("I don't know the model") }
    }
    Text(FIND_MODEL_HELP, style = MaterialTheme.typography.bodySmall)
    LazyColumn {
        items(choices, key = { "${it.family.id}/${it.modelNumber}" }) { choice ->
            val years = listOfNotNull(choice.family.yearFrom, choice.family.yearTo).distinct().joinToString("–")
            ListItem(
                headlineContent = { Text(choice.modelNumber ?: choice.family.name) },
                supportingContent = { Text(listOf(choice.family.name.takeIf { choice.modelNumber != null }, choice.family.platform, years).filterNot { it.isNullOrEmpty() }.joinToString(" · ")) },
                modifier = Modifier.clickableRow { setup.select(maker.id, choice.modelNumber, choice.family.id) },
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun FindStep(model: SetupViewModel, state: SetupState, setup: TvSetup) {
    val onLocal = remember { model.isOnLocalNetwork() }
    var askAddress by remember { mutableStateOf(false) }
    val selection = state.selection ?: return
    LaunchedEffect(selection) { if (onLocal) model.search() }

    Text("Find the TV", style = MaterialTheme.typography.headlineSmall)
    Text(
        "Turn the TV on. The app searches only your local network. Several TVs of the same kind are listed one by one: " +
            "compare the address with the one in the TV's network settings.",
        style = MaterialTheme.typography.bodyMedium,
    )
    if (!onLocal) Card { Text("Connect to Wi-Fi or Ethernet to find the TV.", Modifier.padding(16.dp)) }
    state.search.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = onLocal && !state.search.running, onClick = { model.search() }) { Text("Search again") }
        OutlinedButton(onClick = { askAddress = true }) { Text("Enter address") }
        if (state.search.running) CircularProgressIndicator(Modifier.padding(4.dp))
    }
    TextButton(onClick = { model.pick(null) }) { Text(if (model.hasInfrared) "Not listed: use infrared or see what else is possible" else "Not listed: see what else is possible") }
    if (state.search.finished && state.search.tvs.isEmpty() && state.search.problem == null) {
        Text(
            "No device answered. Check that the TV is on and on the same Wi-Fi as the phone, not on a guest network, and that " +
                "control by apps or over IP is allowed in its settings. Some routers keep Wi-Fi devices apart (\"client isolation\").",
        )
    }
    LazyColumn {
        items(state.search.tvs, key = { it.device.key }) { found -> FoundRow(model, setup, state, found) }
    }

    if (askAddress) {
        TextInputDialog(
            title = "Address of the TV",
            label = "For example 192.168.1.20",
            confirm = "Check",
            message = "The TV shows it in its network settings. Only this address is checked, on the ports this TV could use.",
            onConfirm = { askAddress = false; model.useAddress(it) },
            onDismiss = { askAddress = false },
        )
    }
}

@Composable
private fun FoundRow(model: SetupViewModel, setup: TvSetup, state: SetupState, found: FoundTv) {
    val vm: AppViewModel = viewModel(factory = AppViewModel.Factory)
    val devices by vm.devices.collectAsStateWithLifecycle()
    ListItem(
        headlineContent = { Text(found.device.name) },
        overlineContent = { Text(found.fit.label) },
        supportingContent = { Text(describe(found.device, found.known, devices)) },
        trailingContent = {
            if (state.search.tvs.size > 1 && setup.canIdentify(found)) {
                TextButton(onClick = { model.identify(found) }) { Text("Which one?") }
            }
        },
        modifier = Modifier.clickableRow { model.pick(found) },
    )
    HorizontalDivider()
}

@Composable
private fun ConnectStep(vm: AppViewModel, model: SetupViewModel, setup: TvSetup, state: SetupState, onSaved: (SetupResult.Saved, String) -> Unit) {
    val advice = state.advice ?: return
    val suggested by model.suggestedName.collectAsStateWithLifecycle()
    var typed by remember { mutableStateOf<String?>(null) }
    val name = typed ?: suggested
    val existing = state.device

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Connect", style = MaterialTheme.typography.headlineSmall)
        state.picked?.let { Text("${it.device.name} at ${it.device.key} · ${it.fit.label}") }
        if (state.possibleDuplicates.isNotEmpty()) {
            Text("This may be a TV you already set up. Is it?", style = MaterialTheme.typography.titleMedium)
            state.possibleDuplicates.forEach { device ->
                OutlinedButton(onClick = { model.resolveDuplicate(device.id) }, modifier = Modifier.fillMaxWidth()) { Text("Yes, it is ${device.name}") }
            }
            OutlinedButton(onClick = { model.resolveDuplicate(null) }, modifier = Modifier.fillMaxWidth()) { Text("No, it is another TV") }
            Text("If it is the same one, you may have to pair it again.", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        if (existing != null) {
            Text("This connection belongs to ${existing.name}.")
        } else {
            OutlinedTextField(name, { typed = it }, label = { Text("Name, for example Bedroom TV") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        val test = state.infrared
        if (test != null) {
            InfraredTest(model, setup, test) { model.save({ it.saveInfrared(name) }) { saved -> onSaved(saved, test.profile.commands.protocolId) } }
            return@Column
        }
        Text(advice.explanation)
        advice.network.forEach { option ->
            ProtocolCard(option.compatible, "Port ${option.service.port}", "Use ${option.compatible.protocol.name}") {
                model.save({ it.saveNetwork(option, name) }) { onSaved(it, option.compatible.protocol.id) }
            }
        }
        advice.bluetooth?.let { bluetooth ->
            ProtocolCard(bluetooth, null, "Use Bluetooth") {
                model.save({ it.saveBluetooth(bluetooth, name) }) { onSaved(it, bluetooth.protocol.id) }
            }
        }
        if (advice.infrared.isNotEmpty()) {
            OutlinedButton(onClick = { setup.testInfrared() }, modifier = Modifier.fillMaxWidth()) { Text("Test infrared codes (${advice.infrared.size})") }
        }
        NextSteps(vm, model, setup, advice)
    }
}

@Composable
private fun ProtocolCard(compatible: CompatibleProtocol, detail: String?, action: String, onUse: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(compatible.protocol.name, style = MaterialTheme.typography.titleMedium)
            Text(listOfNotNull(compatible.support.label, detail).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            Text(
                listOfNotNull(
                    if (compatible.protocol.requiresCredentials) "needs pairing" else "no pairing",
                    if (compatible.protocol.powerControl) "can switch the TV off" else null,
                    if (compatible.protocol.wakeFromSleep) "can wake it" else null,
                    if (compatible.protocol.stateFeedback) "reports whether a command arrived" else null,
                ).joinToString(", ").replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.bodySmall,
            )
            listOfNotNull(compatible.driver?.instructions, compatible.notes).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Button(onClick = onUse, modifier = Modifier.fillMaxWidth()) { Text(action) }
        }
    }
}

@Composable
private fun NextSteps(vm: AppViewModel, model: SetupViewModel, setup: TvSetup, advice: SetupAdvice) {
    var askAddress by remember { mutableStateOf(false) }
    var chooseProfile by remember { mutableStateOf(false) }
    advice.nextSteps.forEach { step ->
        when (step) {
            NextStep.SEARCH_AGAIN -> OutlinedButton(onClick = { setup.unpick() }, modifier = Modifier.fillMaxWidth()) { Text("Search again") }
            NextStep.ENTER_ADDRESS -> OutlinedButton(onClick = { askAddress = true }, modifier = Modifier.fillMaxWidth()) { Text("Enter the TV's address") }
            NextStep.CHOOSE_IR_PROFILE -> OutlinedButton(onClick = { chooseProfile = true }, modifier = Modifier.fillMaxWidth()) { Text("Choose infrared codes by hand") }
            NextStep.FIND_MODEL_NUMBER -> Text("Knowing the exact model helps. $FIND_MODEL_HELP", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (askAddress) {
        TextInputDialog("Address of the TV", "For example 192.168.1.20", confirm = "Check",
            onConfirm = { askAddress = false; model.useAddress(it) }, onDismiss = { askAddress = false })
    }
    if (chooseProfile) {
        PickerDialog(
            title = "Infrared codes",
            items = remember { setup.database.allIrProfiles() },
            label = { it.profile.name },
            subtitle = { "${it.profile.encoding}, ${it.profile.carrierHz / 1000} kHz · ${it.verification.label}" },
            onPick = { profile ->
                chooseProfile = false
                setup.testInfrared(profile)
                if (setup.state.value.infrared == null) vm.notify("This phone's transmitter does not support the frequency of these codes")
            },
            onDismiss = { chooseProfile = false },
        )
    }
}

@Composable
private fun InfraredTest(model: SetupViewModel, setup: TvSetup, test: IrTestState, onSave: () -> Unit) {
    Text("Test infrared codes", style = MaterialTheme.typography.titleMedium)
    if (test.exhausted) {
        Text("None of the ${test.total} code sets worked. Go closer, point the top edge of the phone at the TV, and make sure nothing covers its receiver.")
        Button(onClick = { setup.restartTest() }, modifier = Modifier.fillMaxWidth()) { Text("Try them again") }
        OutlinedButton(onClick = { setup.stopTest() }, modifier = Modifier.fillMaxWidth()) { Text("Back") }
        return
    }
    Text("${test.position} of ${test.total}: ${test.profile.profile.name}")
    Text("${test.profile.verification.label} · ${test.profile.profile.encoding}", style = MaterialTheme.typography.bodySmall)
    if (test.confirmed) {
        Text("You confirmed that the TV reacts to these codes.")
        Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        return
    }
    Text(
        "Turn the TV on and point the top edge of the phone at it. The test sends \"${test.command.label}\", never power. " +
            "Other TVs in the room that use the same codes may react too.",
    )
    test.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(onClick = { model.sendTest() }, modifier = Modifier.fillMaxWidth()) { Text(if (test.sent) "Send \"${test.command.label}\" again" else "Send \"${test.command.label}\"") }
    if (test.sent) {
        Text("Did the TV react? The phone cannot tell.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { setup.answerTest(IrAnswer.REACTED) }) { Text("Yes") }
            OutlinedButton(onClick = { setup.answerTest(IrAnswer.NOTHING) }) { Text("No, try the next") }
        }
    }
    TextButton(onClick = { setup.otherTestCommand() }) { Text("Test with another button") }
    TextButton(onClick = onSave) { Text("Save without confirming") }
    TextButton(onClick = { setup.stopTest() }) { Text("Back") }
}
