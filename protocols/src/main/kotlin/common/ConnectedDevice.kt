package io.github.rakiir.universalremote.protocols.common

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.RemoteDevice
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface TvSession : Closeable {
    val isOpen: Boolean
    suspend fun deliver(payload: String)
}

/**
 * Keeps a TV's connection open for a short while after a button press, so that
 * holding the volume button does not repeat the slow handshake every time. The
 * connection closes itself when idle; nothing stays connected in the background.
 */
abstract class ConnectedDevice internal constructor(
    private val idleTimeoutMillis: Long,
) : RemoteDevice, Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var session: TvSession? = null
    private var idleJob: Job? = null

    internal abstract suspend fun open(): TvSession

    /** Handles payloads that need no connection, such as waking the TV. */
    protected open suspend fun handleOffline(payload: String): CommandResult? = null

    final override suspend fun send(payload: String): CommandResult = safely {
        handleOffline(payload)?.let { return@safely it }
        mutex.withLock {
            idleJob?.cancel()
            try {
                val reused = session?.takeIf { it.isOpen }
                try {
                    (reused ?: reopen()).deliver(payload)
                } catch (e: IOException) {
                    // The TV may have dropped an idle connection without telling us.
                    if (reused == null) throw e
                    reopen().deliver(payload)
                }
            } catch (e: Exception) {
                closeSession()
                throw e
            }
            idleJob = scope.launch {
                delay(idleTimeoutMillis)
                mutex.withLock { closeSession() }
            }
        }
        CommandResult.Success
    }

    private suspend fun reopen(): TvSession {
        closeSession()
        return open().also { session = it }
    }

    private fun closeSession() {
        session?.close()
        session = null
    }

    override fun close() {
        scope.launch { mutex.withLock { idleJob?.cancel(); closeSession() } }
    }

    companion object {
        const val IDLE_TIMEOUT_MILLIS = 20_000L
    }
}
