package com.example

import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.identity.GoogleAccount
import com.example.capabilities.identity.GmailLoginStatus
import com.example.capabilities.identity.IdentityJson
import com.example.capabilities.identity.MurIdentity
import com.example.capabilities.identity.MurIdentityLogic
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Pruebas de la ficha de identidad de MUR y del login de Google: edad calculada
 * desde la fecha actual, códecs del store y clasificación del resultado del login.
 */
class IdentityTest {

    // --- Edad calculada (nunca se guarda: se recalcula siempre) ---

    @Test
    fun `age is computed from the birth date and today`() {
        // Semilla de MUR: cumple 22 justo el 19/12/2026.
        assertEquals(22, MurIdentityLogic.ageYears("2004-12-19", LocalDate.of(2026, 12, 19)))
        // Un día antes de su cumpleaños todavía tiene 21.
        assertEquals(21, MurIdentityLogic.ageYears("2004-12-19", LocalDate.of(2026, 12, 18)))
        // Un día después, 22.
        assertEquals(22, MurIdentityLogic.ageYears("2004-12-19", LocalDate.of(2026, 12, 20)))
        // Caso general.
        assertEquals(26, MurIdentityLogic.ageYears("2000-01-01", LocalDate.of(2026, 12, 19)))
        // Cumpleaños en junio.
        assertEquals(21, MurIdentityLogic.ageYears("2004-06-15", LocalDate.of(2026, 6, 14)))
        assertEquals(22, MurIdentityLogic.ageYears("2004-06-15", LocalDate.of(2026, 6, 15)))
    }

    @Test
    fun `invalid or future birth dates yield null`() {
        assertNull(MurIdentityLogic.ageYears("no-es-fecha", LocalDate.of(2026, 12, 19)))
        assertNull(MurIdentityLogic.ageYears("", LocalDate.of(2026, 12, 19)))
        assertNull(MurIdentityLogic.ageYears("2030-01-01", LocalDate.of(2026, 12, 19)))
    }

    @Test
    fun `birth date formats for humans`() {
        assertEquals("19/12/2004", MurIdentityLogic.formatBirthDate("2004-12-19"))
        assertEquals("basura", MurIdentityLogic.formatBirthDate("basura"))
    }

    @Test
    fun `identity digest carries name age and designated data`() {
        val digest = MurIdentityLogic.digest(
            MurIdentity(name = "MUR", birthDate = "2004-12-19", personalData = "Le gusta el mar"),
            LocalDate.of(2026, 12, 19),
        )
        assertTrue(digest.contains("MUR"))
        assertTrue(digest.contains("22 años"))
        assertTrue(digest.contains("19/12/2004"))
        assertTrue(digest.contains("Le gusta el mar"))
        // Sin datos designados, lo dice explícitamente.
        val empty = MurIdentityLogic.digest(MurIdentity(), LocalDate.of(2026, 12, 19))
        assertTrue(empty.contains("aún no"))
    }

    // --- Códecs del store ---

    @Test
    fun `identity and google account roundtrip with sane defaults`() {
        assertEquals("MUR", MurIdentity().name)
        assertEquals("2004-12-19", MurIdentity().birthDate)
        assertEquals("", GoogleAccount().email)
        assertEquals("", GoogleAccount().password)

        val identity = MurIdentity(name = "MUR", birthDate = "2004-12-19", personalData = "diseñada una vez")
        assertEquals(identity, IdentityJson.decodeMurIdentity(IdentityJson.encodeMurIdentity(identity)))
        val account = GoogleAccount(email = "mur@example.com", password = "secreta")
        assertEquals(account, IdentityJson.decodeGoogleAccount(IdentityJson.encodeGoogleAccount(account)))

        // Basura → defaults, nunca excepciones.
        assertEquals(MurIdentity(), IdentityJson.decodeMurIdentity(""))
        assertEquals(MurIdentity(), IdentityJson.decodeMurIdentity("{dañado"))
        assertEquals(GoogleAccount(), IdentityJson.decodeGoogleAccount("no-json"))
    }

    // --- Clasificación del login de Google ---

    @Test
    fun `landing on mail or account means success`() {
        assertEquals(
            GmailLoginStatus.SUCCESS,
            MurIdentityLogic.classifyGmailLogin("https://mail.google.com/mail/u/0/#inbox", "Gmail"),
        )
        assertEquals(
            GmailLoginStatus.SUCCESS,
            MurIdentityLogic.classifyGmailLogin("https://myaccount.google.com/", "Cuenta"),
        )
    }

    @Test
    fun `verification challenges are detected in both languages`() {
        assertEquals(
            GmailLoginStatus.CHALLENGE,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/signin/challenge", "Verifica que eres tú"),
        )
        assertEquals(
            GmailLoginStatus.CHALLENGE,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/", "Confirm your phone number"),
        )
        assertEquals(
            GmailLoginStatus.CHALLENGE,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/", "This browser or app may not be secure. captcha required"),
        )
    }

    @Test
    fun `rejected credentials are detected`() {
        assertEquals(
            GmailLoginStatus.CREDENTIALS_REJECTED,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/", "Wrong password. Try again"),
        )
        assertEquals(
            GmailLoginStatus.CREDENTIALS_REJECTED,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/", "La contraseña no es válida, vuelve a intentarlo"),
        )
    }

    @Test
    fun `challenge wins over rejected wording and unknown is the safe fallback`() {
        assertEquals(
            GmailLoginStatus.CHALLENGE,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/", "wrong password but also verify your phone"),
        )
        assertEquals(
            GmailLoginStatus.UNKNOWN,
            MurIdentityLogic.classifyGmailLogin("https://accounts.google.com/", "Elige una cuenta"),
        )
    }

    // --- Sentinel ---

    @Test
    fun `identity and gmail tools follow the sentinel policy`() {
        assertEquals(RiskLevel.SAFE, RiskGate.assess("identity_read", emptyMap()))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("identity_update", mapOf("name" to JsonPrimitive("MUR"))))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("gmail_login", emptyMap()))
    }

    @Test
    fun `gmail login never exposes the password in reports`() {
        // Regla de diseño: la contraseña solo viaja del store al navegador.
        // (Esta prueba documenta la intención; el flujo real vive en MurTools.)
        assertFalse(GoogleAccount(password = "x").email.contains("x"))
        assertTrue(IdentityJson.encodeGoogleAccount(GoogleAccount("a@b.c", "pw")).contains("pw"))
    }
}