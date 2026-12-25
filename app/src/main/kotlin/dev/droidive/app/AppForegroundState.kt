package dev.droidive.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Tracks whether any DroiDive activity is currently started. */
object AppForegroundState {
    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground

    fun setForeground(value: Boolean) {
        _foreground.value = value
    }
}
