package com.example

import com.example.capabilities.networking.ProfileEvidenceSource
import com.example.capabilities.networking.ProfileFieldKind
import com.example.capabilities.networking.ProfileResearchSettings
import com.example.capabilities.networking.ProgressiveProfileBuilder
import com.example.capabilities.networking.UserNetworkingManager
import com.example.capabilities.networking.UserPublicNetworkingProfile
import com.example.capabilities.networking.WebFindingSource
import com.example.capabilities.sensors.DeviceOrientation
import com.example.capabilities.sensors.StudioEnvironmentSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressiveProfileBuilderTest {

    @Test
    fun extractFromText_buildsRealSuggestionsAndStripsPrivatePii() {
        val text = "Me llamo Carlos Méndez, soy electricista industrial y vivo en Santiago. " +
            "Ofrezco servicios de mantenimiento de tableros. Mi correo es carlos@privado.cl y tel +56 9 1234 5678."
        val sugs = ProgressiveProfileBuilder.extractFromText(
            rawText = text,
            source = ProfileEvidenceSource.USER_CHAT,
        )

        assertTrue(sugs.any { it.field == ProfileFieldKind.NAME && it.value == "Carlos Méndez" })
        assertTrue(sugs.any { it.field == ProfileFieldKind.HEADLINE && it.value.contains("Electricista", ignoreCase = true) })
        assertTrue(sugs.any { it.field == ProfileFieldKind.ZONE && it.value.contains("Santiago", ignoreCase = true) })
        assertTrue(sugs.any { it.field == ProfileFieldKind.SERVICE && it.value.contains("tableros", ignoreCase = true) })

        // Verify zero PII leaked into suggestions or evidence snippets
        sugs.forEach { sug ->
            assertFalse("PII leaked in value: ${sug.value}", ProgressiveProfileBuilder.containsPrivatePii(sug.value))
            assertFalse("PII leaked in snippet: ${sug.evidenceSnippet}", ProgressiveProfileBuilder.containsPrivatePii(sug.evidenceSnippet))
        }
    }

    @Test
    fun buildSafeResearchQuery_requiresAnchorsAndExcludesPii() {
        // Name alone -> too ambiguous (homonym risk) -> returns null
        assertNull(
            ProgressiveProfileBuilder.buildSafeResearchQuery(
                UserPublicNetworkingProfile(publicDisplayName = "Juan Pérez"),
            ),
        )
        // Name + profession + city -> safe query
        val query = ProgressiveProfileBuilder.buildSafeResearchQuery(
            UserPublicNetworkingProfile(
                publicDisplayName = "Carlos Méndez",
                headline = "Electricista",
                zoneOrCity = "Concepción",
            ),
        )
        assertNotNull(query)
        assertTrue(query!!.contains("Carlos Méndez"))
        assertTrue(query.contains("Electricista"))
        assertFalse(ProgressiveProfileBuilder.containsPrivatePii(query))
    }

    @Test
    fun canRunIdleWebResearch_enforcesOptInChargingUnattendedAndCooldown() {
        val profile = UserPublicNetworkingProfile(
            publicDisplayName = "Carlos Méndez",
            headline = "Electricista",
            zoneOrCity = "Santiago",
        )
        val unattended = StudioEnvironmentSnapshot(
            sensorsEnabled = true,
            orientation = DeviceOrientation.FLAT_FACE_UP,
            motionLevelMs2 = 0.01f,
            proximityNear = false,
            isBackground = true,
        )
        val inHand = StudioEnvironmentSnapshot(
            sensorsEnabled = true,
            orientation = DeviceOrientation.UPRIGHT,
            motionLevelMs2 = 0.7f,
            isBackground = false,
        )

        // Default opt-in is false -> blocked
        assertFalse(
            ProgressiveProfileBuilder.canRunIdleWebResearch(
                ProfileResearchSettings(), profile, unattended, isCharging = true, appInForeground = false, nowMs = 100_000L,
            ).first,
        )

        val enabled = ProfileResearchSettings(allowIdleWebResearch = true, lastResearchAtMs = 0L)
        // Not charging -> blocked
        assertFalse(
            ProgressiveProfileBuilder.canRunIdleWebResearch(
                enabled, profile, unattended, isCharging = false, appInForeground = false, nowMs = 100_000L,
            ).first,
        )
        // User holding phone -> blocked
        assertFalse(
            ProgressiveProfileBuilder.canRunIdleWebResearch(
                enabled, profile, inHand, isCharging = true, appInForeground = false, nowMs = 100_000L,
            ).first,
        )
        // Foreground -> blocked
        assertFalse(
            ProgressiveProfileBuilder.canRunIdleWebResearch(
                enabled, profile, unattended, isCharging = true, appInForeground = true, nowMs = 100_000L,
            ).first,
        )
        // All safe conditions met -> allowed!
        assertTrue(
            ProgressiveProfileBuilder.canRunIdleWebResearch(
                enabled, profile, unattended, isCharging = true, appInForeground = false, nowMs = 100_000L,
            ).first,
        )
        // Cooldown active -> blocked
        assertFalse(
            ProgressiveProfileBuilder.canRunIdleWebResearch(
                enabled.copy(lastResearchAtMs = 90_000L, cooldownHours = 24),
                profile, unattended, isCharging = true, appInForeground = false, nowMs = 100_000L,
            ).first,
        )
    }

    @Test
    fun parseWebFindings_blocksHomonymsAndBlockedDomains() {
        val profile = UserPublicNetworkingProfile(
            publicDisplayName = "Carlos Méndez",
            headline = "Electricista",
            zoneOrCity = "Santiago",
        )
        // Only name matches (no role/city) -> rejected as homonym risk
        val weakHit = ProgressiveProfileBuilder.parseWebFindings(
            answerText = "Carlos Méndez es un chef de cocina japonesa en Madrid.",
            sources = listOf(WebFindingSource("Chef", "https://otro.example/carlos", "otro.example")),
            profile = profile,
            existingSuggestions = emptyList(),
            blockedDomains = emptyList(),
        )
        assertTrue(weakHit.isEmpty())

        // Blocked domain -> rejected
        val blockedHit = ProgressiveProfileBuilder.parseWebFindings(
            answerText = "Carlos Méndez es electricista industrial en Santiago.",
            sources = listOf(WebFindingSource("Directorio", "https://bad-homonym.example/p", "bad-homonym.example")),
            profile = profile,
            existingSuggestions = emptyList(),
            blockedDomains = listOf("bad-homonym.example"),
        )
        assertTrue(blockedHit.isEmpty())

        // >=2 matching anchor signals -> accepted into review suggestions (NOT auto-published)
        val strongHit = ProgressiveProfileBuilder.parseWebFindings(
            answerText = "Carlos Méndez es electricista industrial en Santiago con foco en tableros.",
            sources = listOf(WebFindingSource("Perfil", "https://perfil.example/carlos", "perfil.example")),
            profile = profile,
            existingSuggestions = emptyList(),
            blockedDomains = emptyList(),
        )
        assertTrue(strongHit.isNotEmpty())
        assertEquals(ProfileEvidenceSource.WEB_RESEARCH, strongHit.first().source)
        assertEquals("perfil.example", strongHit.first().sourceDomain)
    }

    @Test
    fun manager_approvesLocalSuggestionsOnly_andBlocksRejectedWebDomain() = runTest {
        val manager = UserNetworkingManager(
            store = null,
            localPeerIdProvider = { "local" },
            localMurNameProvider = { "MUR-Local" },
        )
        // Local chat suggestion
        val chatSugs = manager.ingestInteractionSignals("Me llamo Sofía Ruiz, soy contadora en Valparaíso")
        assertTrue(chatSugs.isNotEmpty())

        // Web suggestion
        val webSug = com.example.capabilities.networking.ProfileSuggestion(
            id = "web_1",
            field = ProfileFieldKind.BIO,
            value = "Homónimo encontrado",
            source = ProfileEvidenceSource.WEB_RESEARCH,
            sourceDomain = "homonimo.example",
            matchSignals = listOf("Nombre: Sofía Ruiz", "Ancla: valparaiso"),
        )
        manager.recordWebResearchOutcome("query", "ok", listOf(webSug))

        // Approving local suggestions MUST keep web suggestion pending for explicit review!
        val approvedCount = manager.approveLocalSuggestions(announceIfVisible = false)
        assertTrue(approvedCount >= 2)
        assertEquals("Sofía Ruiz", manager.state.value.localPublicProfile.publicDisplayName)
        assertEquals(1, manager.state.value.profileSuggestions.size)
        assertEquals("web_1", manager.state.value.profileSuggestions.first().id)

        // Rejecting web suggestion with blockDomain = true stores domain to avoid future homonyms
        manager.rejectProfileSuggestion("web_1", blockDomain = true)
        assertTrue(manager.state.value.profileSuggestions.isEmpty())
        assertTrue("homonimo.example" in manager.state.value.researchSettings.blockedDomains)
    }
}
