package io.github.rakiir.universalremote.core.setup

import io.github.rakiir.universalremote.core.CommandManager
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.models.catalog.CommandDefinition
import io.github.rakiir.universalremote.models.catalog.CompatibleIrProfile

/** What the user saw the TV do. */
enum class IrAnswer { REACTED, NOTHING }

data class IrTestState(
    val profile: CompatibleIrProfile,
    /** The command that is sent as a test. Never one for power. */
    val command: CommandDefinition,
    /** Counts from 1. */
    val position: Int,
    val total: Int,
    /** Whether the signal for this step has left the phone. That says nothing about the TV. */
    val sent: Boolean = false,
    val problem: String? = null,
    /** Set only after the user said that the TV reacted. */
    val confirmed: Boolean = false,
    /** Every profile was tried and the user saw nothing. */
    val exhausted: Boolean = false,
)

/**
 * Tries infrared profiles one after the other. The phone cannot see whether a
 * TV received anything, so only the user's answer counts as success.
 */
class IrCodeTester(
    profiles: List<CompatibleIrProfile>,
    private val transmit: suspend (CompatibleIrProfile, CommandDefinition) -> CommandResult,
) {
    private val candidates = profiles.filter { testCommands(it).isNotEmpty() }
    var state: IrTestState? = candidates.firstOrNull()?.let { step(0, 0) }
        private set

    private fun step(profile: Int, command: Int) =
        IrTestState(candidates[profile], testCommands(candidates[profile])[command], profile + 1, candidates.size)

    /** Sends the current test command. It can be repeated as often as the user likes. */
    suspend fun send() {
        val current = state?.takeIf { !it.confirmed && !it.exhausted } ?: return
        val result = transmit(current.profile, current.command)
        if (state?.profile == current.profile && state?.command == current.command) {
            state = current.copy(sent = result == CommandResult.Success, problem = (result as? CommandResult.Failure)?.reason)
        }
    }

    /** Records what the user saw. Ignored until something was sent. */
    fun answer(answer: IrAnswer) {
        val current = state?.takeIf { it.sent && !it.confirmed && !it.exhausted } ?: return
        state = when {
            answer == IrAnswer.REACTED -> current.copy(confirmed = true)
            current.position < current.total -> step(current.position, 0)
            else -> current.copy(sent = false, exhausted = true)
        }
    }

    /** Tests the same profile with another harmless button, for example when the volume belongs to a soundbar. */
    fun otherCommand() {
        val current = state?.takeIf { !it.confirmed } ?: return
        val commands = testCommands(current.profile)
        state = step(current.position - 1, (commands.indexOf(current.command) + 1) % commands.size)
    }

    /** Continues with the next profile without an answer. */
    fun skip() {
        val current = state?.takeIf { !it.confirmed && !it.exhausted } ?: return
        state = if (current.position < current.total) step(current.position, 0) else current.copy(sent = false, exhausted = true)
    }

    fun choose(profileId: String) {
        val index = candidates.indexOfFirst { it.profile.id == profileId }
        if (index >= 0) state = step(index, 0)
    }

    fun restart() { state = candidates.firstOrNull()?.let { step(0, 0) } }

    companion object {
        fun testCommands(profile: CompatibleIrProfile): List<CommandDefinition> =
            CommandManager.HARMLESS_COMMANDS.mapNotNull { id -> profile.commands.commands.firstOrNull { it.id == id } }
    }
}
