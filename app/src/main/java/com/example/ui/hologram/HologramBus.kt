package com.example.ui.hologram

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Tipo de línea en la pantalla holográfica. */
enum class HoloLineKind { COMMAND, OUTPUT, FILE, DOC, INFO, SUCCESS, ERROR }

/** Una línea del feed del holograma. */
data class HoloLine(
    val id: Long,
    val text: String,
    val kind: HoloLineKind,
    val at: Long,
)

/** Foto de la sesión del holograma: qué está haciendo la PC de MUR ahora. */
data class HologramSession(
    val active: Boolean = false,
    val pinned: Boolean = false,
    val machine: String = "local",
    val lines: List<HoloLine> = emptyList(),
    val lastEventAt: Long = 0L,
    val eventCount: Long = 0L,
)

/**
 * Lógica pura del holograma (testeable sin teléfono): cuándo se muestra,
 * cuánto dura y cuánto feed se conserva.
 */
object HologramSessionLogic {
    const val AUTO_HIDE_MS = 8_000L
    const val MAX_LINES = 60

    fun isVisible(session: HologramSession, now: Long, enabled: Boolean): Boolean {
        if (!enabled) return false
        if (session.pinned) return true
        return session.active && now - session.lastEventAt < AUTO_HIDE_MS
    }

    fun append(lines: List<HoloLine>, newLines: List<HoloLine>): List<HoloLine> =
        (lines + newLines).takeLast(MAX_LINES)
}

/**
 * Bus entre las tools (publican lo que MUR hace en su PC) y la pantalla
 * holográfica (lo proyecta en el estudio). Estado puro en memoria: si algo
 * falla, el holograma simplemente no se muestra — nunca afecta al agente
 * (las emissions de MurTools van además envueltas en runCatching).
 */
object HologramBus {

    private val _session = MutableStateFlow(HologramSession())
    val session: StateFlow<HologramSession> = _session.asStateFlow()

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Publica una acción de la PC (y opcionalmente la primera línea del resultado). */
    fun post(text: String, kind: HoloLineKind = HoloLineKind.INFO, machine: String? = null, result: String? = null) {
        val clean = text.trim().take(160)
        if (clean.isEmpty()) return
        _session.update { current ->
            val now = System.currentTimeMillis()
            val newLines = mutableListOf(HoloLine(now, clean, kind, now))
            val preview = result?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(140)
            if (!preview.isNullOrBlank()) {
                newLines += HoloLine(
                    id = now + 1,
                    text = preview,
                    kind = if (kind == HoloLineKind.ERROR) HoloLineKind.ERROR else HologramFormatter.resultKind(result.orEmpty()),
                    at = now + 1,
                )
            }
            current.copy(
                active = true,
                machine = machine?.trim()?.takeIf { it.isNotEmpty() } ?: current.machine,
                lines = HologramSessionLogic.append(current.lines, newLines),
                lastEventAt = now,
                eventCount = current.eventCount + 1,
            )
        }
    }

    fun setPinned(pinned: Boolean) {
        _session.update { it.copy(pinned = pinned, active = it.active || pinned) }
    }

    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        if (!enabled) _session.update { it.copy(pinned = false, active = false) }
    }

    fun deactivate() {
        _session.update { it.copy(active = false) }
    }

    fun trimTo(maxLines: Int = 16) {
        val keep = maxLines.coerceAtLeast(0)
        _session.update { cur ->
            val trimmed = if (keep == 0) emptyList() else cur.lines.takeLast(keep)
            cur.copy(
                active = if (cur.pinned) cur.active else false,
                lines = trimmed,
            )
        }
    }

    fun clear() {
        _session.value = HologramSession(pinned = _session.value.pinned)
    }
}