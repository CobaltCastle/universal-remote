package io.github.rakiir.universalremote.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.protocols.Protocols

/** All the ways to control one device, and which of them its buttons use. */
@Composable
fun ConnectionsScreen(vm: AppViewModel, nav: Navigator, deviceId: String, modifier: Modifier) {
    val device by remember(deviceId) { vm.device(deviceId) }.collectAsStateWithLifecycle(null)
    val protocols by vm.protocols.collectAsStateWithLifecycle()
    val checks by vm.checks.collectAsStateWithLifecycle()
    var identify by remember { mutableStateOf<SavedConnection?>(null) }
    var asked by remember { mutableStateOf<SavedConnection?>(null) }
    var remove by remember { mutableStateOf<SavedConnection?>(null) }
    val d = device ?: return

    Column(modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(d.name, style = MaterialTheme.typography.headlineSmall)
        if (d.connections.isEmpty()) Text("No connection yet.")
        d.connections.forEach { connection ->
            val protocol = protocols.firstOrNull { it.id == connection.protocolId }
            val pairable = connection.protocolId == Protocols.BLUETOOTH_HID || protocol?.requiresCredentials == true
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (d.connections.size > 1) {
                            RadioButton(selected = connection.id == d.preferred?.id, onClick = { vm.prefer(d, connection.id) })
                        }
                        Column {
                            Text(protocol?.name ?: connection.protocolId, style = MaterialTheme.typography.titleMedium)
                            Text(
                                connectionSummary(connection) + if (d.connections.size > 1 && connection.id == d.preferred?.id) " · preferred" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    checks[connection.id]?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { vm.check(d, connection) }) { Text("Test") }
                        TextButton(onClick = { identify = connection }) { Text("Which TV is it?") }
                        if (pairable) TextButton(onClick = { nav.go(pairingScreen(d.id, connection.id, connection.protocolId)) }) { Text("Pair") }
                        TextButton(onClick = { remove = connection }) { Text("Remove") }
                    }
                }
            }
        }
        OutlinedButton(onClick = { nav.go(Screen.SetUpTv(d.id)) }, modifier = Modifier.fillMaxWidth()) { Text("+ Add a connection") }
        if (d.connections.any { it.host != null && it.protocolId != Protocols.BLUETOOTH_HID }) {
            OutlinedButton(onClick = { nav.go(Screen.Discover) }, modifier = Modifier.fillMaxWidth()) { Text("Find it on the network again") }
        }
        Text(
            "The buttons, remotes and activities of this device use the preferred connection. Removing a connection keeps the device.",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    identify?.let { connection ->
        ConfirmDialog(
            title = "Find out which TV this is",
            text = "The app turns the volume up one step. It never switches a TV off for this. " +
                if (connection.protocolId == Protocols.INFRARED) "Infrared reaches every TV in the room that uses the same codes, so cover the others or go close to one." else "Watch your TVs.",
            confirm = "Send",
            onConfirm = { identify = null; vm.identify(d, connection) { asked = connection } },
            onDismiss = { identify = null },
        )
    }
    asked?.let { connection ->
        ReactionDialog(
            deviceName = d.name,
            infrared = connection.protocolId == Protocols.INFRARED,
            onYes = { asked = null; vm.confirmConnection(d, connection.id) },
            onDismiss = { asked = null },
        )
    }
    remove?.let { connection ->
        ConfirmDialog(
            title = "Remove this connection?",
            text = "Its saved access is deleted. ${d.name} stays, with its other connections, remotes and activities.",
            confirm = "Remove",
            onConfirm = { remove = null; vm.removeConnection(d, connection.id) },
            onDismiss = { remove = null },
        )
    }
}

/** Only the user can see which TV reacted. */
@Composable
private fun ReactionDialog(deviceName: String, infrared: Boolean, onYes: () -> Unit, onDismiss: () -> Unit) {
    var no by remember { mutableStateOf(false) }
    if (!no) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Did $deviceName react?") },
            text = { Text("Answer no if nothing happened or if another TV reacted.") },
            confirmButton = { TextButton(onClick = onYes) { Text("Yes") } },
            dismissButton = { TextButton(onClick = { no = true }) { Text("No") } },
        )
    } else {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("$deviceName did not react") },
            text = {
                Text(
                    if (infrared) "Point the top of the phone at the TV from up to a few metres and try again. If it still does not react, add a connection and test other infrared codes."
                    else "If another TV reacted, this connection belongs to that one: remove it here, then add a connection and pick the right TV. " +
                        "If nothing happened, choose Test to see what is wrong.",
                )
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
    }
}
