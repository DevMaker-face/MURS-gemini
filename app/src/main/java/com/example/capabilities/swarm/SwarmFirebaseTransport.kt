package com.example.capabilities.swarm

import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.annotation.Keep
import com.example.R
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val FB_TAG = "SwarmFirebase"
private val FIRESTORE_SAFE_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]+$")

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun handleFirestoreError(exception: Throwable, operationType: OperationType, path: String?): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()
    val providerInfoList = currentUser?.providerData?.map { provider ->
        JSONObject().apply {
            put("providerId", provider.providerId)
            put("email", provider.email)
        }
    } ?: emptyList()

    val authInfoJson = JSONObject().apply {
        put("userId", currentUser?.uid)
        put("email", currentUser?.email)
        put("emailVerified", currentUser?.isEmailVerified)
        put("tenantId", currentUser?.tenantId)
        put("providerInfo", JSONArray(providerInfoList))
    }

    val errorInfoJson = JSONObject().apply {
        put("error", rootError.message ?: rootError.toString())
        put("operationType", operationType.value)
        put("path", path)
        put("authInfo", authInfoJson)
    }

    val jsonString = errorInfoJson.toString()
    Log.e("FirestoreError", "Firestore Error: $jsonString")
    return jsonString
}

@Keep
@IgnoreExtraProperties
data class FirestoreSwarmDeviceDoc(
    val userId: String = "",
    val peerId: String = "",
    val displayName: String = "",
    val sigPublicKey: String = "",
    val kaPublicKey: String = "",
    val fingerprint: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestoreSwarmPacketDoc(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val sid: String = "",
    val fromPid: String = "",
    val fromFp: String = "",
    val senderUid: String = "",
    val recipientUid: String = "",
    val seq: Int = 0,
    val total: Int = 1,
    val idx: Int = 0,
    val dataB64: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestoreCircleDirectoryDoc(
    val ownerUid: String = "",
    val peerId: String = "",
    val murName: String = "",
    val publicDisplayName: String = "",
    val headline: String = "",
    val zoneOrCity: String = "",
    val skillsSummary: String = "",
    val sigPublicKey: String = "",
    val kaPublicKey: String = "",
    val fingerprint: String = "",
    val inviteCard: String = "",
    val discoverable: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

data class CircleDirectoryMatch(
    val peerId: String,
    val ownerUid: String,
    val murName: String,
    val publicDisplayName: String,
    val headline: String,
    val zoneOrCity: String,
    val skillsSummary: String,
    val inviteCard: String,
    val score: Int,
)

/**
 * Transporte remoto E2EE sobre Cloud Firestore (base nombrada `R.string.firestore_database_id`)
 * con aislamiento por UID autenticado mediante Google Sign-In.
 *
 * - Registra la identidad pública del dispositivo en `/users/{uid}/swarm_devices/{peerId}`
 *   para autodescubrimiento entre tus propios dispositivos con la misma cuenta.
 * - Recibe paquetes cifrados en `/users/{uid}/swarm_inbox/{packetId}` y los borra tras leerlos.
 * - Envía paquetes cifrados a `/users/{targetUid}/swarm_inbox/{packetId}` de cualquier par
 *   conocido (misma cuenta o tarjeta compartida con `firebaseUid`).
 */
class SwarmFirebaseTransport(
    context: Context,
    private val identityProvider: () -> SwarmOwnIdentity,
    private val isBlocked: (peerId: String?, fingerprint: String?) -> Boolean,
    private val peerUidProvider: (peerId: String) -> String?,
    private val authorizePeer: (card: SwarmPeerCard, remoteUid: String) -> Boolean,
    private val onPeerDiscoveredSameAccount: (card: SwarmPeerCard, uid: String) -> Unit,
    private val onConnection: (SwarmConnection) -> Unit,
    private val onStatusChanged: (connected: Boolean, status: String) -> Unit,
) : Closeable {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val linksBySid = ConcurrentHashMap<String, RelaySwarmStreamLink>()
    private val reassembler = RemoteReassemblyBuffer()
    private val processedPackets = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var running = false
    @Volatile
    private var activeUid: String? = null
    @Volatile
    private var listenersAttached = false
    @Volatile
    private var lastReportedConnected: Boolean? = null
    @Volatile
    private var lastReportedStatus: String? = null
    private var retryJob: Job? = null
    private var devicesListener: ListenerRegistration? = null
    private var inboxListener: ListenerRegistration? = null

    private fun reportStatus(connected: Boolean, status: String) {
        if (lastReportedConnected == connected && lastReportedStatus == status) return
        lastReportedConnected = connected
        lastReportedStatus = status
        onStatusChanged(connected, status)
    }

    private fun firestoreOrNull(): FirebaseFirestore? {
        if (FirebaseApp.getApps(appContext).isEmpty()) return null
        val dbId = appContext.getString(R.string.firestore_database_id)
        return runCatching { FirebaseFirestore.getInstance(dbId) }.getOrNull()
    }

    private fun requireUserId(): String =
        Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Inicia sesión con Google para usar el enlace Firebase.")

    fun currentUidOrNull(): String? {
        if (FirebaseApp.getApps(appContext).isEmpty()) return null
        return runCatching { Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun start() {
        synchronized(lock) {
            val uid = currentUidOrNull()
            if (uid == null) {
                stopInternal()
                reportStatus(false, "Requiere iniciar sesión con Google")
                return
            }
            val db = firestoreOrNull()
            if (db == null) {
                stopInternal()
                reportStatus(false, "Firebase Firestore no inicializado")
                return
            }
            if (running && activeUid == uid && (listenersAttached || retryJob?.isActive == true)) return
            stopInternal()
            running = true
            activeUid = uid
            reportStatus(false, "Conectando a Firebase…")
            launchRegistrationWithRetry(db, uid, identityProvider())
        }
    }

    /** Reintenta registro/listeners si el enlace quedó pendiente tras un fallo de red móvil. */
    fun ensureConnected() {
        val uid = currentUidOrNull() ?: return
        synchronized(lock) {
            if (running && activeUid == uid && listenersAttached) return
            if (running && activeUid == uid && retryJob?.isActive == true) return
        }
        start()
    }

    private fun launchRegistrationWithRetry(db: FirebaseFirestore, uid: String, own: SwarmOwnIdentity) {
        retryJob?.cancel()
        retryJob = scope.launch {
            var backoffMs = 3_000L
            while (isActive && running && activeUid == uid) {
                val res = registerSelfProfileAndDevice(db, uid, own)
                if (res.isSuccess) {
                    if (running && activeUid == uid) {
                        attachListeners(db, uid, own)
                    }
                    return@launch
                }
                val err = res.exceptionOrNull()
                reportStatus(false, "Error Firebase: ${err?.message ?: "permisos o red"}")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            stopInternal()
            reportStatus(false, "Apagado")
        }
    }

    private fun stopInternal() {
        running = false
        activeUid = null
        listenersAttached = false
        retryJob?.cancel()
        retryJob = null
        runCatching { devicesListener?.remove() }
        devicesListener = null
        runCatching { inboxListener?.remove() }
        inboxListener = null
        linksBySid.values.toList().forEach { runCatching { it.close() } }
        linksBySid.clear()
        processedPackets.clear()
    }

    private suspend fun registerSelfProfileAndDevice(
        db: FirebaseFirestore,
        uid: String,
        own: SwarmOwnIdentity,
    ): Result<Unit> {
        val userPath = "users/$uid"
        val userRef = db.collection("users").document(uid)
        val userResult = try {
            val existingUser = userRef.get(Source.SERVER).awaitTask()
            if (!existingUser.exists()) {
                userRef.set(
                    mapOf(
                        "userId" to uid,
                        "primaryPeerId" to own.peerId,
                        "displayName" to own.displayName.take(64).ifBlank { "MUR" },
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).awaitTask()
            } else {
                userRef.update(
                    mapOf(
                        "primaryPeerId" to own.peerId,
                        "displayName" to own.displayName.take(64).ifBlank { "MUR" },
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).awaitTask()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, userPath)
            Result.failure(e)
        }
        if (userResult.isFailure) return userResult

        val devicePath = "users/$uid/swarm_devices/${own.peerId}"
        val deviceRef = userRef.collection("swarm_devices").document(own.peerId)
        return try {
            val existingDev = deviceRef.get(Source.SERVER).awaitTask()
            if (!existingDev.exists()) {
                deviceRef.set(
                    mapOf(
                        "userId" to uid,
                        "peerId" to own.peerId,
                        "displayName" to own.displayName.take(64).ifBlank { "MUR" },
                        "sigPublicKey" to own.card.sigPublicKey,
                        "kaPublicKey" to own.card.kaPublicKey,
                        "fingerprint" to own.card.fingerprint,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).awaitTask()
            } else {
                deviceRef.update(
                    mapOf(
                        "displayName" to own.displayName.take(64).ifBlank { "MUR" },
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).awaitTask()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, devicePath)
            Result.failure(e)
        }
    }

    private fun attachListeners(db: FirebaseFirestore, uid: String, own: SwarmOwnIdentity) {
        synchronized(lock) {
            if (!running || activeUid != uid) return
            listenersAttached = true
            val devicesPath = "users/$uid/swarm_devices"
            devicesListener = db.collection("users").document(uid).collection("swarm_devices")
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        handleFirestoreError(error, OperationType.LIST, devicesPath)
                        reportStatus(false, "Error leyendo dispositivos Firebase")
                        return@addSnapshotListener
                    }
                    if (!running || snapshot == null) return@addSnapshotListener
                    val docs = snapshot.toObjects(
                        FirestoreSwarmDeviceDoc::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                    docs.forEach { dev ->
                        if (dev.peerId.isBlank() || dev.peerId.equals(own.peerId, ignoreCase = true)) return@forEach
                        val card = SwarmPeerCard(
                            v = SWARM_PROTOCOL_VERSION,
                            peerId = dev.peerId,
                            displayName = dev.displayName.ifBlank { "MUR-${dev.peerId.take(6)}" },
                            sigPublicKey = dev.sigPublicKey,
                            kaPublicKey = dev.kaPublicKey,
                            fingerprint = dev.fingerprint,
                        )
                        val valid = runCatching { SwarmHandshake.validateCard(card) }.isSuccess
                        if (valid && !isBlocked(card.peerId, card.fingerprint)) {
                            onPeerDiscoveredSameAccount(card, uid)
                        }
                    }
                }

            val inboxPath = "users/$uid/swarm_inbox"
            // Sin .orderBy("createdAt") para no omitir escrituras con serverTimestamp pendiente.
            inboxListener = db.collection("users").document(uid).collection("swarm_inbox")
                .limit(100)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        handleFirestoreError(error, OperationType.LIST, inboxPath)
                        reportStatus(false, "Error en buzón Firebase")
                        return@addSnapshotListener
                    }
                    if (!running || snapshot == null) return@addSnapshotListener
                    val live = !snapshot.metadata.isFromCache
                    if (live) {
                        reportStatus(true, "Firebase activo (${uid.take(6)}…)")
                    } else {
                        reportStatus(false, "Firebase sin red (caché local)")
                    }

                    val parsedDocs = snapshot.documents.map { doc ->
                        val pktDoc = runCatching {
                            doc.toObject(
                                FirestoreSwarmPacketDoc::class.java,
                                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                            )
                        }.getOrNull()
                        doc to pktDoc
                    }.sortedWith(
                        compareBy<Pair<DocumentSnapshot, FirestoreSwarmPacketDoc?>>(
                            { it.second?.createdAt?.toDate()?.time ?: Long.MAX_VALUE },
                            { it.second?.seq ?: Int.MAX_VALUE },
                            { it.second?.idx ?: Int.MAX_VALUE },
                        ),
                    )

                    for ((doc, pktDoc) in parsedDocs) {
                        val docId = doc.id
                        if (pktDoc == null) {
                            if (!doc.metadata.hasPendingWrites()) {
                                doc.reference.delete().addOnFailureListener { delErr ->
                                    handleFirestoreError(delErr, OperationType.DELETE, "$inboxPath/$docId")
                                }
                            }
                            continue
                        }
                        // Mismo usuario en dos dispositivos: nunca borrar nuestros propios paquetes salientes.
                        if (pktDoc.fromPid.equals(own.peerId, ignoreCase = true)) continue
                        if (pktDoc.recipientUid.isNotBlank() && pktDoc.recipientUid != uid) continue
                        if (!processedPackets.add(docId)) continue
                        if (processedPackets.size > 512) {
                            processedPackets.clear()
                            processedPackets.add(docId)
                        }
                        handleInboundDoc(pktDoc)
                        doc.reference.delete().addOnFailureListener { delErr ->
                            handleFirestoreError(delErr, OperationType.DELETE, "$inboxPath/$docId")
                        }
                    }
                }
        }
    }

    private fun handleInboundDoc(doc: FirestoreSwarmPacketDoc) {
        val own = identityProvider()
        if (doc.fromPid.equals(own.peerId, ignoreCase = true)) return
        if (isBlocked(doc.fromPid, doc.fromFp)) return
        if (doc.senderUid.isBlank() || doc.v != SWARM_PROTOCOL_VERSION) return
        val packet = RemotePacket(
            v = doc.v,
            sid = doc.sid,
            fromPid = doc.fromPid,
            fromFp = doc.fromFp,
            seq = doc.seq,
            total = doc.total,
            idx = doc.idx,
            dataB64 = doc.dataB64,
        )
        val fullFrame = reassembler.push(packet) ?: return
        val existing = linksBySid[packet.sid]
        if (existing != null) {
            existing.deliverInboundFrame(packet.seq, fullFrame)
            return
        }

        val senderUid = peerUidProvider(packet.fromPid)?.takeIf { it.isNotBlank() } ?: doc.senderUid
        val responderLink = createLink(
            sid = packet.sid,
            targetUid = senderUid,
        ) ?: return
        responderLink.deliverInboundFrame(packet.seq, fullFrame)

        scope.launch {
            var conn: SwarmConnection? = null
            try {
                conn = SwarmConnection(
                    link = responderLink,
                    identity = identityProvider(),
                    initiator = false,
                )
                conn.performHandshake { card ->
                    if (!card.peerId.equals(packet.fromPid, ignoreCase = true)) {
                        false
                    } else {
                        authorizePeer(card, senderUid)
                    }
                }
                if (!running) {
                    conn.close()
                    return@launch
                }
                onConnection(conn)
            } catch (e: Exception) {
                Log.d(FB_TAG, "Handshake Firebase entrante rechazado: ${e.message}")
                if (conn != null) conn.close() else responderLink.close()
            }
        }
    }

    /** Inicia una sesión cifrada hacia un par conocido con `lastRemoteUid`. */
    fun connectSync(record: SwarmPeerRecord): SwarmConnection? {
        if (!running) return null
        val own = identityProvider()
        if (record.card.peerId.equals(own.peerId, ignoreCase = true)) return null
        if (isBlocked(record.card.peerId, record.card.fingerprint)) return null
        val targetUid = record.lastRemoteUid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!FIRESTORE_SAFE_ID_REGEX.matches(targetUid)) return null
        val sid = UUID.randomUUID().toString().replace("-", "").take(16)
        val link = createLink(sid = sid, targetUid = targetUid) ?: return null
        return try {
            val conn = SwarmConnection(
                link = link,
                identity = own,
                initiator = true,
            )
            conn.performHandshake { card ->
                if (!card.peerId.equals(record.card.peerId, ignoreCase = true)) {
                    false
                } else {
                    authorizePeer(card, targetUid)
                }
            }
            onConnection(conn)
            conn
        } catch (e: Exception) {
            Log.d(FB_TAG, "Fallo conexión Firebase con ${record.publicName}: ${e.message}")
            link.close()
            null
        }
    }

    private fun createLink(sid: String, targetUid: String): RelaySwarmStreamLink? {
        val db = firestoreOrNull() ?: return null
        val myUid = runCatching { requireUserId() }.getOrNull() ?: return null
        lateinit var created: RelaySwarmStreamLink
        created = RelaySwarmStreamLink(
            sid = sid,
            remoteHost = "firebase:${targetUid.take(8)}",
            sendFramePackets = { frameBytes, seq ->
                val own = identityProvider()
                val packets = RemotePacketChunker.splitFrame(
                    sid = sid,
                    fromPid = own.peerId,
                    fromFp = own.card.fingerprint,
                    seq = seq,
                    frameBytes = frameBytes,
                )
                packets.forEach { pkt ->
                    val packetId = "${pkt.sid}_${pkt.seq}_${pkt.idx}_${UUID.randomUUID().toString().take(8)}"
                    val inboxPath = "users/$targetUid/swarm_inbox/$packetId"
                    val payload = mapOf(
                        "v" to pkt.v,
                        "sid" to pkt.sid,
                        "fromPid" to pkt.fromPid,
                        "fromFp" to pkt.fromFp,
                        "senderUid" to myUid,
                        "recipientUid" to targetUid,
                        "seq" to pkt.seq,
                        "total" to pkt.total,
                        "idx" to pkt.idx,
                        "dataB64" to pkt.dataB64,
                        "createdAt" to FieldValue.serverTimestamp(),
                    )
                    val writeTask = db.collection("users").document(targetUid)
                        .collection("swarm_inbox").document(packetId)
                        .set(payload)
                    if (Looper.myLooper() != Looper.getMainLooper()) {
                        try {
                            Tasks.await(writeTask, 10, TimeUnit.SECONDS)
                        } catch (err: Exception) {
                            handleFirestoreError(err, OperationType.CREATE, inboxPath)
                            reportStatus(false, "Error Firebase: ${err.message ?: "envío fallido"}")
                            throw IOException("No se pudo enviar paquete por Firebase", err)
                        }
                    } else {
                        writeTask.addOnFailureListener { err ->
                            handleFirestoreError(err, OperationType.CREATE, inboxPath)
                            reportStatus(false, "Error Firebase: ${err.message ?: "envío fallido"}")
                        }
                    }
                }
            },
            onCloseCallback = { closedSid -> linksBySid.remove(closedSid, created) },
            watchdogScope = scope,
        )
        linksBySid[sid] = created
        return created
    }

    /**
     * Publica o retira el perfil público laboral (sin PII) en `/circle_directory/{peerId}`.
     * Respeta opt-in explícito: si `discoverableInCircle == false`, borra la ficha pública.
     */
    suspend fun publishToCircleDirectory(
        profile: com.example.capabilities.networking.UserPublicNetworkingProfile,
    ): Result<Boolean> {
        val db = firestoreOrNull() ?: return Result.failure(IllegalStateException("Firebase Firestore no inicializado."))
        val uid = currentUidOrNull() ?: return Result.failure(IllegalStateException("Inicia sesión con Google primero."))
        val own = identityProvider()
        if (!FIRESTORE_SAFE_ID_REGEX.matches(own.peerId)) {
            return Result.failure(IllegalArgumentException("peerId inválido para Firestore."))
        }
        val path = "circle_directory/${own.peerId}"
        val docRef = db.collection("circle_directory").document(own.peerId)
        if (!profile.discoverableInCircle || !profile.isConfigured) {
            return try {
                val existing = docRef.get(Source.SERVER).awaitTask()
                if (existing.exists()) {
                    docRef.delete().awaitTask()
                }
                Result.success(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.DELETE, path)
                Result.failure(e)
            }
        }

        val ensureUser = registerSelfProfileAndDevice(db, uid, own)
        if (ensureUser.isFailure) {
            return Result.failure(ensureUser.exceptionOrNull() ?: IllegalStateException("No se pudo registrar usuario."))
        }

        val strip = com.example.capabilities.networking.ProgressiveProfileBuilder::stripPrivatePii
        val murName = own.displayName.trim().take(64).ifBlank { "MUR" }
        val publicName = strip(profile.publicDisplayName.trim()).take(64).ifBlank { murName }
        val headline = strip(profile.headline.trim()).take(96)
        val zoneOrCity = strip(profile.zoneOrCity.trim()).take(64)
        val skillsJoined = (profile.servicesOffered + profile.skills + profile.knowledgeAreas)
            .map { strip(it.trim()) }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(", ")
            .take(240)
        val inviteCard = runCatching {
            SwarmInviteCardCodec.encode(card = own.card, firebaseUid = uid)
        }.getOrElse { return Result.failure(it) }.take(1024)

        return try {
            val snap = docRef.get(Source.SERVER).awaitTask()
            if (!snap.exists()) {
                docRef.set(
                    mapOf(
                        "ownerUid" to uid,
                        "peerId" to own.peerId,
                        "murName" to murName,
                        "publicDisplayName" to publicName,
                        "headline" to headline,
                        "zoneOrCity" to zoneOrCity,
                        "skillsSummary" to skillsJoined,
                        "sigPublicKey" to own.card.sigPublicKey,
                        "kaPublicKey" to own.card.kaPublicKey,
                        "fingerprint" to own.card.fingerprint,
                        "inviteCard" to inviteCard,
                        "discoverable" to true,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).awaitTask()
            } else {
                docRef.update(
                    mapOf(
                        "murName" to murName,
                        "publicDisplayName" to publicName,
                        "headline" to headline,
                        "zoneOrCity" to zoneOrCity,
                        "skillsSummary" to skillsJoined,
                        "sigPublicKey" to own.card.sigPublicKey,
                        "kaPublicKey" to own.card.kaPublicKey,
                        "fingerprint" to own.card.fingerprint,
                        "inviteCard" to inviteCard,
                        "discoverable" to true,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).awaitTask()
            }
            Result.success(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    /** Elimina la entrada pública de este MUR en `/circle_directory/{peerId}`. */
    suspend fun removeFromCircleDirectory(): Result<Unit> {
        val db = firestoreOrNull() ?: return Result.success(Unit)
        currentUidOrNull() ?: return Result.success(Unit)
        val own = identityProvider()
        val path = "circle_directory/${own.peerId}"
        return try {
            db.collection("circle_directory").document(own.peerId).delete().awaitTask()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    /**
     * Consulta pares opt-in en `/circle_directory` con `.whereEqualTo("discoverable", true)`
     * alineado con `firestore.rules` y puntúa coincidencia local sin exponer PII.
     */
    suspend fun searchCircleDirectory(
        query: String,
        limit: Long = 35L,
    ): Result<List<CircleDirectoryMatch>> {
        val db = firestoreOrNull() ?: return Result.failure(IllegalStateException("Firebase Firestore no inicializado."))
        if (currentUidOrNull() == null) {
            return Result.failure(IllegalStateException("Inicia sesión con Google para explorar el directorio."))
        }
        val own = identityProvider()
        val terms = com.example.capabilities.networking.UserNetworkingMatcher.extractKeywords(query)
        val path = "circle_directory"
        return try {
            val snap = db.collection("circle_directory")
                .whereEqualTo("discoverable", true)
                .limit(limit.coerceIn(1L, 60L))
                .get(Source.SERVER)
                .awaitTask()
            val docs = snap.toObjects(
                FirestoreCircleDirectoryDoc::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            val matches = docs.mapNotNull { doc ->
                if (!doc.discoverable) return@mapNotNull null
                if (doc.peerId.isBlank() || doc.peerId.equals(own.peerId, ignoreCase = true)) return@mapNotNull null
                if (isBlocked(doc.peerId, doc.fingerprint)) return@mapNotNull null
                val card = SwarmPeerCard(
                    v = SWARM_PROTOCOL_VERSION,
                    peerId = doc.peerId,
                    displayName = doc.murName.ifBlank { doc.publicDisplayName },
                    sigPublicKey = doc.sigPublicKey,
                    kaPublicKey = doc.kaPublicKey,
                    fingerprint = doc.fingerprint,
                )
                if (runCatching { SwarmHandshake.validateCard(card) }.isFailure) return@mapNotNull null

                val haystack = "${doc.headline} ${doc.skillsSummary} ${doc.zoneOrCity} ${doc.publicDisplayName} ${doc.murName}".lowercase()
                val score = if (terms.isEmpty()) {
                    1
                } else {
                    terms.count { term -> haystack.contains(term) }
                }
                if (terms.isNotEmpty() && score == 0) return@mapNotNull null
                CircleDirectoryMatch(
                    peerId = doc.peerId,
                    ownerUid = doc.ownerUid,
                    murName = doc.murName.ifBlank { "MUR-${doc.peerId.take(6)}" },
                    publicDisplayName = doc.publicDisplayName.ifBlank { doc.murName },
                    headline = doc.headline,
                    zoneOrCity = doc.zoneOrCity,
                    skillsSummary = doc.skillsSummary,
                    inviteCard = doc.inviteCard,
                    score = score,
                )
            }.sortedByDescending { it.score }.take(10)
            Result.success(matches)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    override fun close() {
        stop()
        scope.cancel()
    }
}
