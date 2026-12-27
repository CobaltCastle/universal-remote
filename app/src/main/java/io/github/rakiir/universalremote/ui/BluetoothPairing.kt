package io.github.rakiir.universalremote.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rakiir.universalremote.bluetooth.BluetoothReadiness
import io.github.rakiir.universalremote.bluetooth.BluetoothRemote
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.SavedConnection

/** Pairs the phone with a TV as a Bluetooth remote. The TV searches for the phone, so the app never scans. */
@Composable
fun PairBluetoothScreen(vm: AppViewModel, nav: Navigator, deviceId: String, connectionId: String, modifier: Modifier) {
    val device by remember(deviceId) { vm.device(deviceId) }.collectAsStateWithLifecycle(null)
    val readiness by vm.bluetooth.collectAsStateWithLifecycle()
    val state by vm.pairing.collectAsStateWithLifecycle()
    val d = device ?: return
    val connection = d.connection(connectionId) ?: return

    DisposableEffect(deviceId) { onDispose { vm.cancelPairing() } }
    LifecycleStartEffect(deviceId) {
        vm.refreshBluetooth()
        onStopOrDispose { }
    }

    Column(modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Pair with ${d.name}", style = MaterialTheme.typography.headlineSmall)
        when (val s = state) {
            PairingState.Done -> {
                Text("Paired. You can use the remote now.")
                Button(onClick = { nav.back() }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
            PairingState.Working -> {
                CircularProgressIndicator()
                Text("Connecting over Bluetooth…")
            }
            else -> {
                if (s is PairingState.Failed) Text(s.reason, color = MaterialTheme.colorScheme.error)
                when (readiness) {
                    BluetoothReadiness.UNSUPPORTED ->
                        Text("This phone cannot act as a Bluetooth remote. That needs Bluetooth and Android 9 or newer.")
                    BluetoothReadiness.NEEDS_PERMISSION -> AskPermission(vm)
                    BluetoothReadiness.OFF, BluetoothReadiness.READY -> PairingSteps(vm, d, connection, readiness)
                }
            }
        }
        Text(
            "The app never searches for Bluetooth devices around you, and it is a remote only while it is on the screen.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun AskPermission(vm: AppViewModel) {
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        denied = granted.values.any { !it }
        vm.refreshBluetooth()
    }
    Text("Android asks for the \"Nearby devices\" permission so that this phone can connect to your TV and be visible to it.")
    if (denied) {
        Text("If Android no longer asks, allow \"Nearby devices\" for Universal Remote in the phone's app settings.")
    }
    Button(onClick = { launcher.launch(BluetoothRemote.REQUIRED_PERMISSIONS.toTypedArray()) }, modifier = Modifier.fillMaxWidth()) {
        Text("Allow Bluetooth")
    }
}

@Composable
private fun PairingSteps(vm: AppViewModel, device: Device, connection: SavedConnection, readiness: BluetoothReadiness) {
    val hosts by remember(readiness) { vm.bluetoothHosts() }.collectAsStateWithLifecycle(emptyList())
    // Android's own dialog. It also turns Bluetooth on if it is off.
    val visible = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refreshBluetooth() }
    val phone = remember(readiness) { vm.bluetoothPhoneName() }?.let { "\"$it\"" } ?: "this phone"

    Text("1. Make this phone visible, so that the TV can find it.")
    Button(
        onClick = {
            visible.launch(
                Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, VISIBLE_SECONDS),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Make visible for 2 minutes") }
    Text(
        "2. On the TV, open its Bluetooth or \"Remotes & accessories\" settings, add a device and choose $phone. " +
            "Accept the request on both. Keep this screen open meanwhile.",
    )
    Text("3. Choose the TV here once it is paired:")
    if (hosts.isEmpty()) Text("No paired TV yet.", style = MaterialTheme.typography.bodySmall)
    hosts.forEach { host ->
        ListItem(
            headlineContent = { Text(host.name) },
            supportingContent = { Text(if (host.connected) "Connected" else "Paired with this phone") },
            modifier = Modifier.clickableRow { vm.chooseBluetoothHost(device, connection, host.address) },
        )
        HorizontalDivider()
    }
}

private const val VISIBLE_SECONDS = 120
