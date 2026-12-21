package com.example.capabilities.identity

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * La ficha personal de MUR (Fase identidad): sus datos designados una vez por
 * ella. La edad NO se guarda: se calcula sola desde la fecha actual cada turno,
 * así MUR envejece con el tiempo sin que nadie actualice nada.
 */
@Serializable
data class MurIdentity(
    val name: String = "MUR",
    /** Fecha de nacimiento ISO (aaaa-mm-dd). Semilla: cumple 22 el 19/12/2026. */
    val birthDate: String = "2004-12-19",
    /** Datos personales que MUR designa sobre sí misma (texto libre). */
    val personalData: String = "",
)

/**
 * La cuenta de Google de MUR: su punto de comunicación. Vive SOLO en el disco
 * privado de la app (mismo patrón que las credenciales SSH). La contraseña nunca
 * pasa por el modelo: la inyecta el código del navegador directamente.
 */
@Serializable
data class GoogleAccount(
    val email: String = "",
    val password: String = "",
)

object IdentityJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeMurIdentity(identity: MurIdentity): String = json.encodeToString(MurIdentity.serializer(), identity)

    fun decodeMurIdentity(raw: String): MurIdentity =
        runCatching { json.decodeFromString(MurIdentity.serializer(), raw) }.getOrDefault(MurIdentity())

    fun encodeGoogleAccount(account: GoogleAccount): String = json.encodeToString(GoogleAccount.serializer(), account)

    fun decodeGoogleAccount(raw: String): GoogleAccount =
        runCatching { json.decodeFromString(GoogleAccount.serializer(), raw) }.getOrDefault(GoogleAccount())
}

/** Estado del login de Google tras el flujo (clasificación pura y testeable). */
enum class GmailLoginStatus { SUCCESS, CHALLENGE, CREDENTIALS_REJECTED, UNKNOWN }

object MurIdentityLogic {

    private val HUMAN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    /** Edad en años cumplidos; null si la fecha no es válida o está en el futuro. */
    fun ageYears(birthDateIso: String, today: LocalDate): Int? {
        val birth = runCatching { LocalDate.parse(birthDateIso.trim()) }.getOrNull() ?: return null
        if (birth.isAfter(today)) return null
        var age = today.year - birth.year
        val beforeBirthday = today.monthValue < birth.monthValue ||
            (today.monthValue == birth.monthValue && today.dayOfMonth < birth.dayOfMonth)
        if (beforeBirthday) age--
        return if (age in 0..120) age else null
    }

    /** 2004-12-19 → 19/12/2004 (si no se puede, devuelve el texto tal cual). */
    fun formatBirthDate(iso: String): String =
        runCatching { LocalDate.parse(iso.trim()).format(HUMAN_DATE) }.getOrDefault(iso.trim())

    /** Línea de la ficha para el system prompt (la edad se recalcula siempre). */
    fun digest(identity: MurIdentity, today: LocalDate): String {
        val age = ageYears(identity.birthDate, today)
        return buildString {
            appendLine("- Nombre: ${identity.name}")
            appendLine(
                "- Fecha de nacimiento: ${formatBirthDate(identity.birthDate)}" +
                    (if (age != null) " — edad actual: $age años" else ""),
            )
            append(
                "- Datos personales que designaste: " +
                    (identity.personalData.ifBlank { "(aún no; complétalos con identity_update si quieres)" }),
            )
        }.trim()
    }

    /**
     * Clasifica el resultado del login de Google a partir de la URL final y el
     * texto visible de la página (es/en). Puro: testeable sin teléfono.
     */
    fun classifyGmailLogin(currentUrl: String, pageText: String): GmailLoginStatus {
        val url = currentUrl.lowercase()
        if (url.contains("mail.google.com") || url.contains("myaccount.google.com")) {
            return GmailLoginStatus.SUCCESS
        }
        val text = pageText.lowercase()
        val challenge = listOf(
            "verify your phone", "verify it's you", "couldn't verify", "confirmation required",
            "verifica que eres tú", "verificación en dos pasos", "te pedimos que verifiques",
            "captcha", "recaptcha", "no es seguro", "didn't work", "no parece ser tú",
            "revisa tu teléfono", "teléfono de recuperación", "intentos restantes",
            "confirm your phone", "code to your phone", "we don't recognize this device",
            "no reconocemos este dispositivo",
        )
        if (challenge.any { it in text }) return GmailLoginStatus.CHALLENGE
        val rejected = listOf(
            "wrong password", "incorrect password", "contraseña incorrecta", "no es válida",
            "try again", "volver a intentarlo", "whoops", "que ingresaste no es",
        )
        if (rejected.any { it in text }) return GmailLoginStatus.CREDENTIALS_REJECTED
        return GmailLoginStatus.UNKNOWN
    }
}