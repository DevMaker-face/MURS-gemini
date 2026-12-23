package com.example.capabilities.swarm

import kotlinx.coroutines.flow.StateFlow

/**
 * Fachada de operaciones del enjambre que consumen las herramientas de MUR y la
 * UI. Permite probar las herramientas con un doble en memoria sin Android.
 */
interface SwarmController {
    val state: StateFlow<SwarmRuntimeState>
    fun start()
    fun stop()
    fun approvePeer(peerId: String): String
    fun revokePeer(peerId: String): String
    fun forgetPeer(peerId: String): String
    fun rename(peerId: String?, newName: String): String
    suspend fun pingPeer(peerId: String): String
    suspend fun sendChat(peerId: String, text: String): String
    fun blockPeer(
        peerId: String,
        category: String = "",
        reason: String = "",
        ttlMinutes: Int? = null,
    ): String
    fun unblockPeer(peerId: String): String
    suspend fun peerAction(action: String, peerId: String, name: String, message: String = ""): String
    fun blockAction(
        action: String,
        peerId: String,
        category: String,
        reason: String,
        ttlMinutes: Int?,
    ): String
    fun describeBlocks(): String
    fun describePeers(includeBlocked: Boolean = true): String
    fun dialogueAction(action: String, peerId: String): String
    fun describeDialogues(): String
    fun exportInviteCard(): String = ""
    fun importInviteCard(raw: String): String = "Importación remota no disponible."
    suspend fun sendWorkspaceFile(peerId: String, relativePath: String, note: String = ""): String =
        "Envío de archivos no disponible."
    fun listShareableFiles(): List<com.example.capabilities.pc.PcFileEntry> = emptyList()
    suspend fun introducePeer(targetPeerId: String, recommendedPeerId: String, note: String = ""): String =
        "Presentación entre pares no disponible."
    fun describeRelationships(): String = "Sin memoria relacional disponible."
}
