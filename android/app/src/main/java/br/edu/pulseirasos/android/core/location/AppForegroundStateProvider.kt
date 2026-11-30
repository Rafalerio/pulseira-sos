package br.edu.pulseirasos.android.core.location

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Abstração livre do Android Framework para consultar e observar se a interface do
 * aplicativo está visível em primeiro plano (essencial para decisões de início de FGS).
 */
interface AppForegroundStateProvider {
    val isForegroundFlow: StateFlow<Boolean>
    fun isAppInForeground(): Boolean
}

class MutableForegroundStateProvider(initialForeground: Boolean = true) : AppForegroundStateProvider {
    private val _isForeground = MutableStateFlow(initialForeground)
    override val isForegroundFlow: StateFlow<Boolean> = _isForeground.asStateFlow()

    override fun isAppInForeground(): Boolean = _isForeground.value

    fun setForeground(foreground: Boolean) {
        _isForeground.value = foreground
    }
}
