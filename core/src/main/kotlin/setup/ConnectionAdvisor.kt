package io.github.rakiir.universalremote.core.setup

import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.models.DiscoveredDevice
import io.github.rakiir.universalremote.models.catalog.CompatibleIrProfile
import io.github.rakiir.universalremote.models.catalog.CompatibleProtocol
import io.github.rakiir.universalremote.models.catalog.TelevisionDatabase
import io.github.rakiir.universalremote.models.catalog.Transport
import io.github.rakiir.universalremote.models.catalog.TvSelection

enum class SetupOutcome { NETWORK, INFRARED, BOTH, BLUETOOTH, NEITHER }

/** What the user can still do. */
enum class NextStep { SEARCH_AGAIN, ENTER_ADDRESS, CHOOSE_IR_PROFILE, FIND_MODEL_NUMBER }

data class NetworkOption(val compatible: CompatibleProtocol, val service: DiscoveredDevice)

/** The ways to control one TV from this phone, the recommended one first. */
data class SetupAdvice(
    val outcome: SetupOutcome,
    val explanation: String,
    val network: List<NetworkOption> = emptyList(),
    val bluetooth: CompatibleProtocol? = null,
    /** Only profiles this phone can transmit. Empty without a transmitter. */
    val infrared: List<CompatibleIrProfile> = emptyList(),
    val nextSteps: List<NextStep> = emptyList(),
)

/** Compares what the TV may support with what was found and with what this phone can do. */
class ConnectionAdvisor(private val blaster: IrBlaster, private val bluetoothAvailable: Boolean) {
    fun advise(database: TelevisionDatabase, selection: TvSelection, found: FoundTv?): SetupAdvice {
        val compatible = database.protocols(selection)
        val network = found?.protocols.orEmpty().mapNotNull { protocol ->
            found?.device?.service(protocol.protocol.id)?.let { NetworkOption(protocol, it) }
        }
        val bluetooth = compatible.firstOrNull { it.protocol.transport == Transport.BLUETOOTH && bluetoothAvailable }
        val profiles = database.irProfiles(selection)
        val infrared = profiles.filter { blaster.supports(it.profile.carrierHz) }
        val outcome = when {
            network.isNotEmpty() && infrared.isNotEmpty() -> SetupOutcome.BOTH
            network.isNotEmpty() -> SetupOutcome.NETWORK
            infrared.isNotEmpty() -> SetupOutcome.INFRARED
            bluetooth != null -> SetupOutcome.BLUETOOTH
            else -> SetupOutcome.NEITHER
        }
        val overNetwork = compatible.any { it.driver != null }
        val missing = when {
            network.isNotEmpty() -> null
            !overNetwork -> "The app knows no way to control ${selection.family?.name ?: "TVs from ${selection.manufacturer.name}"} over the network."
            found != null -> "The device you picked does not offer a protocol this TV is known for."
            else -> "The TV was not found on the network."
        }
        val withoutInfrared = when {
            infrared.isNotEmpty() -> null
            !blaster.isAvailable -> "This phone has no infrared transmitter."
            profiles.isEmpty() -> "There are no infrared codes for this TV yet."
            else -> "This phone's transmitter does not support the frequency this TV needs."
        }
        val explanation = when (outcome) {
            SetupOutcome.BOTH -> "The TV can be controlled over the network and by infrared. The network is the better choice: " +
                "it needs no line of sight and tells the app when something goes wrong."
            SetupOutcome.NETWORK -> "The TV can be controlled over the network."
            SetupOutcome.INFRARED -> "$missing Infrared can be used instead."
            SetupOutcome.BLUETOOTH -> "$missing Bluetooth may work instead."
            SetupOutcome.NEITHER -> listOfNotNull(missing, withoutInfrared).joinToString(" ")
        }
        val steps = buildList {
            if (network.isEmpty() && overNetwork) { add(NextStep.SEARCH_AGAIN); add(NextStep.ENTER_ADDRESS) }
            if (blaster.isAvailable) add(NextStep.CHOOSE_IR_PROFILE)
            if (selection.family == null) add(NextStep.FIND_MODEL_NUMBER)
        }
        return SetupAdvice(outcome, explanation, network, bluetooth, infrared, steps)
    }
}
