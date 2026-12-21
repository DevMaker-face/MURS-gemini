package com.example.capabilities.swarm

/**
 * Adaptador puro entre las herramientas `swarm_*` de MurTools y [SwarmController].
 * Separado para poder probar las herramientas con un doble sin Android.
 */
object SwarmToolHandlers {

    suspend fun peers(hub: SwarmController?, filter: String): String {
        if (hub == null) return "El enjambre MUR no está disponible en este modo."
        val base = hub.describePeers(includeBlocked = true)
        val onlyApproved = filter.equals("approved", ignoreCase = true) ||
            filter.equals("aprobados", ignoreCase = true)
        if (!onlyApproved) return base
        val snapshot = hub.state.value
        val approved = snapshot.peers.filter {
            it.status == SwarmPeerStatus.APPROVED && !it.blocked
        }
        if (approved.isEmpty()) return "$base\n\nNo hay pares aprobados todavía."
        return "$base\n\nAprobados: ${approved.joinToString { it.displayName }}"
    }

    suspend fun peerAction(
        hub: SwarmController?,
        action: String,
        peerId: String,
        name: String,
        message: String,
    ): String {
        if (hub == null) return "El enjambre MUR no está disponible en este modo."
        val cleanAction = action.trim().lowercase()
        return when (cleanAction) {
            "list", "listar" -> hub.describePeers()
            "dialogue_status", "estado_conversacion" -> hub.describeDialogues()
            "start_dialogue", "iniciar_charla", "reanudar_charla",
            "resume_dialogue", "reanudar_conversacion" -> hub.dialogueAction("start", peerId)
            "pause_dialogue", "pausar_charla", "pausar_conversacion" -> hub.dialogueAction("pause", peerId)
            "end_dialogue", "detener_charla", "terminar_conversacion" -> hub.dialogueAction("end", peerId)
            "export_card", "exportar_tarjeta" -> hub.exportInviteCard()
            "import_card", "importar_tarjeta" -> hub.importInviteCard(message.ifBlank { name })
            else -> hub.peerAction(
                action = cleanAction,
                peerId = peerId,
                name = name,
                message = message,
            )
        }
    }

    fun block(
        hub: SwarmController?,
        action: String,
        peerId: String,
        category: String,
        reason: String,
        ttlMinutes: Int?,
    ): String {
        if (hub == null) return "El enjambre MUR no está disponible en este modo."
        val cleanAction = action.trim().lowercase().ifBlank { "list" }
        return hub.blockAction(
            action = cleanAction,
            peerId = peerId.trim(),
            category = category.trim(),
            reason = reason.trim(),
            ttlMinutes = ttlMinutes,
        )
    }
}
