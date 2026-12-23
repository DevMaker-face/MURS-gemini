package com.example.capabilities.background

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Entrega programada de una rutina. La idea portada de nanoMuse es el
 * **outbox durable at-least-once**:
 *  1. la entrega se escribe en disco ANTES de encoluar el trabajo;
 *  2. al terminarse bien se marca [delivered];
 *  3. al arrancar, lo que quedó [pending] se re-encola UNA vez;
 *  4. una misma ocurrencia nunca se encola dos veces (dedup por rutina+fecha).
 */
@Serializable
data class Delivery(
    val id: String,
    val routineId: String,
    val scheduledForMs: Long,
    val status: String = STATUS_PENDING,
    val attempts: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_DELIVERED = "delivered"

        /** Se suprimió a propósito (horas de silencio o dial en Off): no se reintenta. */
        const val STATUS_SUPPRESSED = "suppressed"
    }
}

class DeliveryOutbox(private val file: File) {

    constructor(context: Context) : this(
        File(context.filesDir, "data/outbox.json").apply { parentFile?.mkdirs() },
    )

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    @Synchronized
    fun read(): List<Delivery> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<Delivery>>(file.readText()) }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun save(list: List<Delivery>) {
        // Se conservan solo las últimas [MAX_KEPT] entregas para no crecer sin fin.
        val trimmed = list.sortedByDescending { it.createdAtMs }.take(MAX_KEPT)
        runCatching {
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(file, json.encodeToString(trimmed))
        }
    }

    /**
     * Registra la entrega pendiente de la ocurrencia [scheduledForMs] de [routineId].
     * Si ya existe una entrega para esa misma ocurrencia, devuelve la existente
     * (nunca se duplica).
     */
    fun ensurePending(routineId: String, scheduledForMs: Long): Delivery {
        val existing = read().firstOrNull { it.routineId == routineId && it.scheduledForMs == scheduledForMs }
        if (existing != null) return existing
        val delivery = Delivery(
            id = UUID.randomUUID().toString().take(8),
            routineId = routineId,
            scheduledForMs = scheduledForMs,
        )
        save(read() + delivery)
        return delivery
    }

    fun markDelivered(deliveryId: String) {
        save(read().map { if (it.id == deliveryId) it.copy(status = Delivery.STATUS_DELIVERED) else it })
    }

    /** Marca la entrega como suprimida: queda el registro, pero no se reintenta. */
    fun markSuppressed(deliveryId: String) {
        save(read().map { if (it.id == deliveryId) it.copy(status = Delivery.STATUS_SUPPRESSED) else it })
    }

    fun markAttempt(deliveryId: String) {
        save(read().map { if (it.id == deliveryId) it.copy(attempts = it.attempts + 1) else it })
    }

    /** Entregas pendientes (para re-encolar al arrancar). */
    fun undelivered(): List<Delivery> = read().filter { it.status == Delivery.STATUS_PENDING }

    companion object {
        private const val MAX_KEPT = 200
    }
}
