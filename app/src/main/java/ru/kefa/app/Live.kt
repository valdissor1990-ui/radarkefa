package ru.kefa.app

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Состояние процесса: экран, фоновый цикл и оверлей читают одно и то же.
 * Живёт в памяти — после перезапуска заполняется заново первым замером.
 */
object Live {
    val appVisible = MutableStateFlow(false)
    val local = MutableStateFlow<Map<String, Reading>>(emptyMap())
    val location = MutableStateFlow<Pair<Double, Double>?>(null)
    val error = MutableStateFlow<String?>(null)
    val tariff = MutableStateFlow("econom")
    val overlay = MutableStateFlow(false)
    val overlayTariffs = MutableStateFlow("econom,comfort")
}
