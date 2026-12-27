package io.github.rakiir.universalremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rakiir.universalremote.data.CatalogModelEntity
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceCapabilities
import io.github.rakiir.universalremote.models.DiscoveredDevice
import io.github.rakiir.universalremote.protocols.Protocols
import io.github.rakiir.universalremote.protocols.common.PairingMethod
import java.util.UUID

@Composable
fun DevicesScreen(vm: AppViewModel, nav: Navigator, modifier: Modifier) {
    val devices by vm.devices.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { nav.go(Screen.EditDevice()) }) { Text("+ Add device") }
            OutlinedButton(onClick = { nav.go(Screen.Discover) }) { Text("Find on network") }
        }
        if (devices.isEmpty()) {
            Text(
                "No devices yet. Add one by its IP address, or find devices on your Wi-Fi. " +
                    "Everything is stored on this phone only.",
                Modifier.padding(16.dp),
            )
        }
        LazyColumn {
            items(devices, key = { it.id }) { device ->
                ListItem(
                    headlineContent = { Text(device.name) },
                    supportingContent = { Text(connectionSummary(device)) },
                    trailingContent = {
                        TextButton(onClick = { vm.toggleFavorite(device) }) { Text(if (device.favorite) "★" else "☆") }
                    },
                    modifier = Modifier.clickableRow { nav.go(Screen.DeviceRemote(device.id)) },
                )
            }
        }
    }
}

private fun connectionSummary(device: Device): String = when {
    device.protocolId == Protocols.BLUETOOTH_HID -> if (device.host == null) "Bluetooth, not paired yet" else "Bluetooth"
    device.host != null -> "${device.host}:${device.port}"
    else -> "No network needed"
}

@Composable
fun EditDeviceScreen(vm: AppViewModel, nav: Navigator, deviceId: String?, discovered: DiscoveredDevice?, modifier: Modifier) {
    val existing by remember(deviceId) { deviceId?.let { vm.device(it) } ?: kotlinx.coroutines.flow.flowOf(null) }
        .collectAsStateWithLifecycle(null)
    val models by vm.models.collectAsStateWithLifecycle()
    val manufacturers by vm.manufacturers.collectAsStateWithLifecycle()
    val protocols by vm.protocols.collectAsStateWithLifecycle()

    var loaded by remember { mutableStateOf(deviceId == null) }
    var name by remember { mutableStateOf(discovered?.name ?: "") }
    var model by remember { mutableStateOf<CatalogModelEntity?>(null) }
    var host by remember { mutableStateOf(discovered?.address?.hostAddress ?: "") }
    var port by remember { mutableStateOf(discovered?.port?.toString() ?: "") }
    var useTls by remember { mutableStateOf(false) }
    var credential by remember { mutableStateOf("") }
    var hadCredential by remember { mutableStateOf(false) }
    var pickModel by remember { mutableStateOf(false) }

    LaunchedEffect(existing, models) {
        val e = existing
        if (!loaded && e != null && models.isNotEmpty()) {
            name = e.name; host = e.host.orEmpty(); port = e.port?.toString().orEmpty(); useTls = e.useTls
            model = models.firstOrNull { it.manufacturerId == e.manufacturerId && it.id == e.modelId }
            vm.hasCredential(e.id) { hadCredential = it }
            loaded = true
        }
        if (model == null && discovered != null) {
            model = models.firstOrNull { discovered.protocolId in it.protocolIds.split(",") }
        }
    }

    val protocolId = model?.protocolIds?.split(",")?.firstOrNull()
    val protocol = protocols.firstOrNull { it.id == protocolId }
    val bluetooth = protocolId == Protocols.BLUETOOTH_HID
    val needsNetwork = protocolId != null && protocolId != Protocols.DEMO && !bluetooth
    // Paired TVs need only an address: pairing finds the right port and encryption.
    val pairs = protocol?.requiresCredentials == true

    Column(modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { pickModel = true }, modifier = Modifier.fillMaxWidth()) {
            Text(model?.let { m -> "${manufacturers.firstOrNull { it.id == m.manufacturerId }?.name ?: ""} · ${m.name}" } ?: "Choose device type")
        }
        protocol?.let { Text(it.description, style = MaterialTheme.typography.bodySmall) }
        model?.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (needsNetwork) {
            OutlinedTextField(host, { host = it.trim() }, label = { Text("IP address or local name (e.g. 192.168.1.20)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (!pairs) {
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit).take(5) },
                    label = { Text("Port" + (protocol?.defaultPort?.let { " (usually $it)" } ?: "")) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(useTls, { useTls = it }); Spacer(Modifier.padding(4.dp)); Text("Use HTTPS")
                }
            }
            if (protocolId == Protocols.GENERIC_HTTP) {
                OutlinedTextField(
                    credential, { credential = it },
                    label = { Text(if (hadCredential) "Authorization (saved; type to replace)" else "Authorization header (optional)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Stored encrypted with a key that never leaves this phone's keystore.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = model != null,
            onClick = {
                val m = model ?: return@Button
                val sameProtocol = existing?.protocolId == protocolId
                val savedPort = when {
                    !needsNetwork -> null
                    pairs -> existing?.port?.takeIf { sameProtocol } ?: protocol?.defaultPort
                    else -> port.toIntOrNull() ?: protocol?.defaultPort
                }
                val device = Device(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.trim(),
                    categoryId = m.categoryId,
                    protocolId = protocolId!!,
                    manufacturerId = m.manufacturerId,
                    modelId = m.id,
                    host = when {
                        needsNetwork -> host.takeIf { it.isNotBlank() }
                        bluetooth -> existing?.host?.takeIf { sameProtocol } // set by pairing
                        else -> null
                    },
                    port = savedPort,
                    useTls = if (pairs) sameProtocol && existing?.useTls == true else needsNetwork && useTls,
                    favorite = existing?.favorite ?: false,
                    discoveredName = discovered?.name ?: existing?.discoveredName,
                    discoveredModel = discovered?.model ?: existing?.discoveredModel,
                    lastSeenAtEpochMillis = if (discovered != null) System.currentTimeMillis() else existing?.lastSeenAtEpochMillis,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: System.currentTimeMillis(),
                )
                vm.saveDevice(device, credential.takeIf { it.isNotEmpty() }) { id, needsPairing ->
                    nav.back()
                    if (deviceId == null) nav.go(Screen.DeviceRemote(id))
                    if (needsPairing) nav.go(pairingScreen(id, device.protocolId))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if ((pairs || bluetooth) && deviceId == null) "Save and pair" else "Save") }
    }

    if (pickModel) {
        PickerDialog(
            title = "Device type",
            items = models,
            label = { m -> m.name },
            subtitle = { m ->
                listOfNotNull(
                    manufacturers.firstOrNull { it.id == m.manufacturerId }?.name,
                    DeviceCapabilities.of(m.capabilities.split(",")).summary.ifEmpty { null },
                ).joinToString(" · ")
            },
            onPick = { m ->
                model = m
                if (port.isBlank()) protocols.firstOrNull { it.id == m.protocolIds.split(",").first() }?.defaultPort?.let { port = it.toString() }
                pickModel = false
            },
            onDismiss = { pickModel = false },
        )
    }
}

@Composable
fun DiscoverScreen(vm: AppViewModel, nav: Navigator, modifier: Modifier) {
    val found by vm.discovered.collectAsStateWithLifecycle()
    val running by vm.discovering.collectAsStateWithLifecycle()
    val onLocal = remember { vm.isOnLocalNetwork() }
    DisposableEffect(Unit) {
        if (onLocal) vm.startDiscovery()
        onDispose { vm.stopDiscovery() }
    }
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Searching only on your local network (SSDP and mDNS). Nothing is looked up online.",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!onLocal) {
            Card { Text("Connect to Wi-Fi or Ethernet to find devices. You can still add a device by its address.", Modifier.padding(16.dp)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(enabled = !running, onClick = { vm.startDiscovery() }) { Text("Search again") }
            if (running) CircularProgressIndicator(Modifier.padding(4.dp))
        }
        if (!running && found.isEmpty()) Text("No devices answered. Check that remote control over the network is enabled on the device.")
        LazyColumn {
            items(found, key = { it.key }) { d ->
                ListItem(
                    headlineContent = { Text(d.name) },
                    supportingContent = {
                        Text(listOfNotNull(d.manufacturer, d.model, "${d.address.hostAddress}:${d.port}").joinToString(" · "))
                    },
                    modifier = Modifier.clickableRow { nav.go(Screen.EditDevice(discovered = d)) },
                )
            }
        }
    }
}

/** Asks a TV for access. What the owner has to do depends on the brand. */
@Composable
fun PairDeviceScreen(vm: AppViewModel, nav: Navigator, deviceId: String, modifier: Modifier) {
    val device by remember(deviceId) { vm.device(deviceId) }.collectAsStateWithLifecycle(null)
    val state by vm.pairing.collectAsStateWithLifecycle()
    var entry by remember { mutableStateOf("") }
    val d = device ?: return
    val method = Protocols.pairingMethod(d.protocolId) ?: return
    val usesKey = method == PairingMethod.KEY_FROM_TV_SETTINGS

    DisposableEffect(deviceId) { onDispose { vm.cancelPairing() } }
    LaunchedEffect(deviceId) { if (!usesKey) vm.startPairing(d) }

    Column(modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Pair with ${d.name}", style = MaterialTheme.typography.headlineSmall)
        when (val s = state) {
            PairingState.Done -> {
                Text("Paired. You can use the remote now.")
                Button(onClick = { nav.back() }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
            PairingState.Working -> {
                CircularProgressIndicator()
                Text(
                    if (method == PairingMethod.APPROVE_ON_TV) {
                        "Look at your TV and choose Allow or Accept when it asks about \"Universal Remote\"."
                    } else {
                        "Talking to the TV…"
                    },
                )
            }
            PairingState.CodeNeeded -> {
                Text("Enter the code shown on your TV.")
                OutlinedTextField(entry, { entry = it }, label = { Text("Code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = entry.isNotBlank(), onClick = { vm.submitPairingCode(d, entry); entry = "" }, modifier = Modifier.fillMaxWidth()) {
                    Text("Pair")
                }
            }
            PairingState.Idle, is PairingState.Failed -> {
                if (s is PairingState.Failed) Text(s.reason, color = MaterialTheme.colorScheme.error)
                if (usesKey) {
                    Text("Enter the pre-shared key you set in the TV's IP control settings.")
                    OutlinedTextField(
                        entry, { entry = it }, label = { Text("Pre-shared key") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                }
                Button(enabled = !usesKey || entry.isNotBlank(), onClick = { vm.startPairing(d, entry) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (s is PairingState.Failed) "Try again" else "Pair")
                }
            }
        }
        Text(
            "Pairing happens directly between this phone and the TV. The access it grants is stored encrypted on this phone.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

fun Modifier.clickableRow(onClick: () -> Unit): Modifier = clickable(onClick = onClick)
