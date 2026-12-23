package com.example.capabilities.networking

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class PublicNetworkingSnapshot(
    val localPublicProfile: UserPublicNetworkingProfile = UserPublicNetworkingProfile(),
    val peerProfiles: List<UserPublicNetworkingProfile> = emptyList(),
    val profileSuggestions: List<ProfileSuggestion> = emptyList(),
    val researchSettings: ProfileResearchSettings = ProfileResearchSettings(),
    val requests: List<NetworkingRequest> = emptyList(),
    val incomingAuthRequests: List<IncomingContactAuthRequest> = emptyList(),
    val deferredAlerts: List<DeferredPresenceAlert> = emptyList(),
    val feedbackHistory: List<NetworkingFeedbackEntry> = emptyList(),
    val bulletinPosts: List<CircleBulletinPost> = emptyList(),
    val boardReplies: List<BoardReply> = emptyList(),
)

/**
 * Persistencia local separada para networking:
 * - `user-networking.json`: perfil público laboral, caché de perfiles anunciados por MURs, solicitudes y avisos programados.
 * - `user-contacts.json`: directorio de contactos humanos AUTORIZADOS del usuario (separado de los MURs del Enjambre).
 * - `user-private-contact.json`: datos privados de contacto propios (teléfono/WhatsApp/correo)
 *   estrictamente aislados; jamás se serializan junto con el perfil público.
 */
class UserNetworkingStore(context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val dir: File by lazy { File(context.filesDir, "data").apply { mkdirs() } }
    private val publicFile: File by lazy { File(dir, "user-networking.json") }
    private val userContactsFile: File by lazy { File(dir, "user-contacts.json") }
    private val privateContactFile: File by lazy { File(dir, "user-private-contact.json") }

    @Synchronized
    fun loadState(): UserNetworkingState {
        val snap = if (publicFile.exists()) {
            runCatching {
                json.decodeFromString<PublicNetworkingSnapshot>(publicFile.readText())
            }.getOrDefault(PublicNetworkingSnapshot())
        } else {
            PublicNetworkingSnapshot()
        }
        val now = System.currentTimeMillis()
        val contact = loadPrivateContact()
        val contacts = loadUserContacts()
        val activePosts = snap.bulletinPosts.filterNot { it.isExpired(now) }
        val activePostIds = activePosts.mapTo(HashSet()) { it.id }
        return UserNetworkingState(
            localPublicProfile = snap.localPublicProfile,
            localPrivateContact = contact,
            peerProfiles = snap.peerProfiles,
            userContacts = contacts,
            profileSuggestions = snap.profileSuggestions,
            researchSettings = snap.researchSettings,
            requests = snap.requests,
            incomingAuthRequests = snap.incomingAuthRequests,
            deferredAlerts = snap.deferredAlerts,
            feedbackHistory = snap.feedbackHistory,
            bulletinPosts = activePosts,
            boardReplies = snap.boardReplies.filter { it.postId in activePostIds },
        )
    }

    @Synchronized
    fun saveState(state: UserNetworkingState) {
        val snap = PublicNetworkingSnapshot(
            localPublicProfile = state.localPublicProfile,
            peerProfiles = state.peerProfiles.take(60),
            profileSuggestions = state.profileSuggestions.take(40),
            researchSettings = state.researchSettings,
            requests = state.requests.take(25),
            incomingAuthRequests = state.incomingAuthRequests.take(25),
            deferredAlerts = state.deferredAlerts.take(30),
            feedbackHistory = state.feedbackHistory.take(40),
            bulletinPosts = state.bulletinPosts.filterNot { it.isExpired() }.take(50),
            boardReplies = state.boardReplies.take(80),
        )
        runCatching {
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(publicFile, json.encodeToString(snap))
        }
        saveUserContacts(state.userContacts)
        savePrivateContact(state.localPrivateContact)
    }

    @Synchronized
    fun loadUserContacts(): List<AuthorizedUserContact> {
        if (!userContactsFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AuthorizedUserContact>>(userContactsFile.readText())
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveUserContacts(contacts: List<AuthorizedUserContact>) {
        runCatching {
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(
                userContactsFile,
                json.encodeToString(contacts.take(200)),
            )
        }
    }

    @Synchronized
    fun loadPrivateContact(): UserPrivateContactInfo {
        if (!privateContactFile.exists()) return UserPrivateContactInfo()
        return runCatching {
            json.decodeFromString<UserPrivateContactInfo>(privateContactFile.readText())
        }.getOrDefault(UserPrivateContactInfo())
    }

    @Synchronized
    fun savePrivateContact(contact: UserPrivateContactInfo) {
        runCatching {
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(
                privateContactFile,
                json.encodeToString(contact),
            )
        }
    }
}
