package io.github.rakiir.universalremote.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.rakiir.universalremote.AppContainer
import io.github.rakiir.universalremote.UniversalRemoteApp
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.setup.FoundTv
import io.github.rakiir.universalremote.core.setup.SetupResult
import io.github.rakiir.universalremote.core.setup.TvSetup
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Runs a [TvSetup] for the setup screen. What a TV can do is decided there, not here. */
class SetupViewModel(private val c: AppContainer) : ViewModel() {
    private val _setup = MutableStateFlow<TvSetup?>(null)
    val setup: StateFlow<TvSetup?> = _setup.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    /** What went wrong with the last step, or what it led to. */
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _suggestedName = MutableStateFlow("")
    val suggestedName: StateFlow<String> = _suggestedName.asStateFlow()

    private var search: Job? = null

    val hasInfrared: Boolean get() = c.infrared.isAvailable
    fun isOnLocalNetwork() = c.nsd.isOnLocalNetwork()

    fun begin(deviceId: String?) {
        search?.cancel()
        _setup.value = null
        _message.value = null
        viewModelScope.launch { _setup.value = c.tvSetup(deviceId?.let { c.devices.device(it).first() }) }
    }

    fun search() {
        search?.cancel()
        _message.value = null
        search = viewModelScope.launch { _setup.value?.search() }
    }

    fun stopSearch() { search?.cancel() }

    fun useAddress(host: String) = step { setup ->
        stopSearch()
        _message.value = "Checking $host…"
        _message.value = setup.useAddress(host)
        _suggestedName.value = setup.suggestedName()
    }

    fun pick(found: FoundTv?) = step { setup ->
        stopSearch()
        _message.value = null
        setup.pick(found)
        _suggestedName.value = setup.suggestedName()
    }

    fun identify(found: FoundTv) = step { setup ->
        _message.value = when (val result = setup.identify(found)) {
            CommandResult.Success -> "The volume of ${found.device.name} at ${found.device.key} was turned up one step. Did the right TV react? Then choose it."
            is CommandResult.Failure -> result.reason
        }
    }

    fun resolveDuplicate(deviceId: String?) = step { setup ->
        _message.value = setup.resolveDuplicate(deviceId)
        _suggestedName.value = setup.suggestedName()
    }

    fun sendTest() = step { it.sendTest() }

    fun save(action: suspend (TvSetup) -> SetupResult, onSaved: (SetupResult.Saved) -> Unit) = step { setup ->
        when (val result = action(setup)) {
            is SetupResult.Problem -> _message.value = result.reason
            is SetupResult.Saved -> { _message.value = null; onSaved(result) }
        }
    }

    private fun step(action: suspend (TvSetup) -> Unit) = viewModelScope.launch { _setup.value?.let { action(it) } }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as UniversalRemoteApp
                SetupViewModel(app.container)
            }
        }
    }
}
