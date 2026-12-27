package io.github.rakiir.universalremote.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rakiir.universalremote.protocols.Protocols

@Composable
fun DeviceRemoteScreen(vm: AppViewModel, nav: Navigator, deviceId: String, modifier: Modifier) {
    val device by remember(deviceId) { vm.device(deviceId) }.collectAsStateWithLifecycle(null)
    val settings by vm.settings.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val d = device ?: return
    val preferred = d.preferred
    val commands by remember(d) { vm.commandsFor(d) }.collectAsStateWithLifecycle(emptyList())
    var addCommand by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().padding(12.dp)) {
        Text(d.name, style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { nav.go(Screen.EditDevice(d.id)) }) { Text("Edit") }
            TextButton(onClick = { nav.go(Screen.Connections(d.id)) }) { Text("Connections") }
            if (preferred != null) TextButton(onClick = { addCommand = true }) { Text("+ Command") }
            TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
        Text(preferred?.let(::connectionSummary) ?: "No connection", style = MaterialTheme.typography.bodySmall)
        if (preferred == null) {
            Text("There is no way to reach this device at the moment. Add a connection under \"Connections\".", Modifier.padding(vertical = 16.dp))
        } else if (commands.isEmpty()) {
            Text("This device has no commands yet. Add your own with \"+ Command\".", Modifier.padding(vertical = 16.dp))
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(commands, key = { (if (it.custom) "c:" else "k:") + it.id }) { command ->
                FilledTonalButton(onClick = {
                    if (settings.hapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.send(d, command.payload)
                }) { Text(command.label, maxLines = 2) }
            }
        }
    }

    if (addCommand) {
        CustomCommandDialog(
            protocolId = preferred?.protocolId.orEmpty(),
            onSave = { label, payload -> vm.addCustomCommand(d.id, label, payload); addCommand = false },
            onDismiss = { addCommand = false },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete ${d.name}?",
            text = "Its connections with their saved credentials and its own commands are removed. Custom remotes and activities that use it are kept.",
            confirm = "Delete",
            onConfirm = { confirmDelete = false; vm.deleteDevice(d.id); nav.back() },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun CustomCommandDialog(protocolId: String, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var label by remember { mutableStateOf("") }
    var payload by remember { mutableStateOf("") }
    val hint = when (protocolId) {
        Protocols.GENERIC_HTTP -> "HTTP request, e.g. POST /api/power"
        Protocols.ROKU_ECP -> "Roku key name, e.g. Home or Lit_a"
        Protocols.SAMSUNG_TIZEN -> "Samsung key name, e.g. KEY_TOOLS"
        Protocols.LG_WEBOS -> "LG button, e.g. button:NETFLIX"
        Protocols.SONY_BRAVIA -> "Sony IRCC code, e.g. AAAAAQAAAAEAAAASAw=="
        Protocols.VIZIO_SMARTCAST -> "Vizio key as codeset,code, e.g. 5,1"
        Protocols.ANDROID_TV -> "Android key name, e.g. KEYCODE_SEARCH"
        Protocols.HISENSE_VIDAA -> "Hisense key name, e.g. KEY_SUBTITLE"
        Protocols.BLUETOOTH_HID -> "Key name or HID code, e.g. SEARCH or consumer:0xE9"
        Protocols.INFRARED -> "Infrared code, e.g. nec:04FB:02 or raw:38000:9000,4500,560"
        else -> "Command"
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New command") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(label, { label = it }, label = { Text("Button label") }, singleLine = true)
                OutlinedTextField(payload, { payload = it }, label = { Text(hint) })
            }
        },
        confirmButton = { TextButton(onClick = { onSave(label, payload) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
