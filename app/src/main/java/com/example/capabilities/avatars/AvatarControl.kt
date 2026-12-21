package com.example.capabilities.avatars

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Resultado real tras completar el análisis, orientación y calibración en el renderer. */
data class AvatarLoadOutcome(
    val appliedYawDegrees: Float,
    val autoCorrected: Boolean,
    val discoveredBonesCount: Int,
    val facialMorphsCount: Int,
    val armRestAngleL: Float,
    val armRestAngleR: Float,
    val failedFallback: Boolean = false,
)

/**
 * Puente para que las tools de MUR (avatar_set / avatar_load) cambien su avatar
 * a través del ViewModel (mismo patrón que PcWindow para la ventana PC): la tool
 * publica la petición (opcionalmente con el registro ya analizado y un deferred
 * para esperar a que termine la verificación/calibración) y el VM la consume.
 */
object AvatarControl {

    sealed class Request {
        /** Avatar incorporado: id "avaturn" o "avaturn2". */
        data class SelectPersona(
            val personaId: String,
            val completion: CompletableDeferred<AvatarLoadOutcome?>? = null,
        ) : Request()

        /** Avatar personalizado de la biblioteca: id del registro y metadata opcional preanalizada. */
        data class SelectCustom(
            val id: String,
            val avatar: CustomAvatar? = null,
            val completion: CompletableDeferred<AvatarLoadOutcome?>? = null,
        ) : Request()

        /** Corrige la orientación del avatar actual (grados en Y). */
        data class FixOrientation(val degrees: Float) : Request()

        /** Ejecuta una verificación en vivo de rostro/ojos/boca o articulaciones bajo demanda. */
        data class Diagnose(
            val focus: String = "all",
            val completion: CompletableDeferred<com.example.avatar3d.AvatarDiagnosticReport?>? = null,
        ) : Request()

        /** Lectura de vuelta REAL de dónde quedaron las extremidades (verificación de pose). */
        data class LimbSnapshot(
            val completion: CompletableDeferred<Map<String, FloatArray>?>? = null,
        ) : Request()
    }

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    fun selectPersona(personaId: String) {
        _request.value = Request.SelectPersona(personaId)
    }

    fun selectCustom(id: String, avatar: CustomAvatar? = null) {
        _request.value = Request.SelectCustom(id, avatar)
    }

    suspend fun selectPersonaAndAwaitReady(
        personaId: String,
        timeoutMs: Long = 3_500L,
    ): AvatarLoadOutcome? {
        val deferred = CompletableDeferred<AvatarLoadOutcome?>()
        _request.value = Request.SelectPersona(personaId, deferred)
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    suspend fun selectCustomAndAwaitReady(
        id: String,
        avatar: CustomAvatar? = null,
        timeoutMs: Long = 3_500L,
    ): AvatarLoadOutcome? {
        val deferred = CompletableDeferred<AvatarLoadOutcome?>()
        _request.value = Request.SelectCustom(id, avatar, deferred)
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    suspend fun diagnoseAndAwaitReady(
        focus: String = "all",
        timeoutMs: Long = 6_000L,
    ): com.example.avatar3d.AvatarDiagnosticReport? {
        val deferred = CompletableDeferred<com.example.avatar3d.AvatarDiagnosticReport?>()
        _request.value = Request.Diagnose(focus, deferred)
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    /** Pide al renderer la posición mundial real de las extremidades y espera la lectura. */
    suspend fun limbSnapshotAndAwait(timeoutMs: Long = 2_500L): Map<String, FloatArray>? {
        val deferred = CompletableDeferred<Map<String, FloatArray>?>()
        _request.value = Request.LimbSnapshot(deferred)
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    fun fixOrientation(degrees: Float) {
        _request.value = Request.FixOrientation(degrees)
    }

    fun consume() {
        _request.value = null
    }
}