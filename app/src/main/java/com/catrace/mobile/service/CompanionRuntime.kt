package com.catrace.mobile.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Process-wide observable state shared by the service, notification listener and UI. */
object CompanionRuntime {
    data class Activity(
        val at: Long,
        val text: String,
        val isError: Boolean = false,
    )

    data class DesktopConnection(
        val key: String,
        val name: String,
        val baseUrl: String,
        val connected: Boolean = false,
        val lastSyncAt: Long? = null,
        val lastError: String? = null,
    )

    data class State(
        val serviceRunning: Boolean = false,
        val connected: Boolean = false,
        val desktopName: String = "",
        val baseUrl: String = "",
        val listenerConnected: Boolean = false,
        val screenOn: Boolean? = null,
        val lastSyncAt: Long? = null,
        val lastError: String? = null,
        val connections: List<DesktopConnection> = emptyList(),
        val activity: List<Activity> = emptyList(),
    )

    private const val MAX_ACTIVITY = 30
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun update(transform: (State) -> State) {
        _state.update(transform)
    }

    fun addActivity(text: String, isError: Boolean = false, at: Long = System.currentTimeMillis()) {
        update { current ->
            current.copy(activity = (listOf(Activity(at, text, isError)) + current.activity).take(MAX_ACTIVITY))
        }
    }

    fun clearActivity() {
        update { it.copy(activity = emptyList()) }
    }
}
