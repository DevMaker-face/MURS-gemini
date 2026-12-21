package com.example

import com.example.data.PendingActionDetector
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El fallo real reportado: MUR dice "voy a ajustar X para que quede perfecta" y se queda
 * a la espera sin ejecutar nada. Estos tests fijan que ese anuncio se detecta (para forzar
 * la herramienta) y que una respuesta legítima NO se confunde con una promesa vacía.
 */
class PendingActionDetectorTest {

    @Test
    fun `detecta la frase exacta del fallo reportado`() {
        assertTrue(
            PendingActionDetector.looksLikePendingAction(
                "Voy a ajustar la pose para que quede perfecta.",
            ),
        )
    }

    @Test
    fun `detecta promesa dentro del JSON final de reply`() {
        val json = JSONObject()
            .put("reply", "Voy a ajustar los brazos para que quede perfecta.")
            .put("emotion", "neutral")
            .toString()
        assertTrue(PendingActionDetector.looksLikePendingAction(json))
    }

    @Test
    fun `detecta variantes de anuncio de accion`() {
        val variants = listOf(
            "Déjame revisar el archivo.",
            "Ahora lo aplico.",
            "Un momento, por favor.",
            "Procedo a ejecutar el cambio.",
            "Enseguida lo ajusto.",
            "Lo aplicaré en un segundo.",
            "Estoy ajustando la pose.",
            "Te aviso cuando termine.",
            "Espera un momento.",
        )
        variants.forEach { text ->
            assertTrue("Debería detectarse: $text", PendingActionDetector.looksLikePendingAction(text))
        }
    }

    @Test
    fun `no confunde una pregunta de permiso con una promesa`() {
        assertFalse(
            PendingActionDetector.looksLikePendingAction(
                "¿Quieres que ajuste la pose ahora o prefieres otra?",
            ),
        )
    }

    @Test
    fun `no confunde un resultado real con una promesa`() {
        val done = listOf(
            "Ya está: moví los brazos y quedó perfecta.",
            "Listo, apliqué la pose.",
            "Resultado: el archivo tiene 3 errores.",
            "He ajustado los brazos y la cabeza.",
            "Acabo de revisar el proyecto.",
        )
        done.forEach { text ->
            assertFalse("No debería detectarse: $text", PendingActionDetector.looksLikePendingAction(text))
        }
    }

    @Test
    fun `no detecta charla normal`() {
        val chat = listOf(
            "Hola, soy MUR. ¿En qué te ayudo?",
            "Puedo hacerlo, pero necesito que me digas qué pose quieres.",
            "Ese error viene de la conexión con el modelo.",
        )
        chat.forEach { text ->
            assertFalse("No debería detectarse: $text", PendingActionDetector.looksLikePendingAction(text))
        }
    }

    @Test
    fun `detecta narracion cortada en dos puntos`() {
        assertTrue(PendingActionDetector.looksLikePendingAction("Voy a ajustar la pose:"))
        assertTrue(PendingActionDetector.looksLikePendingAction("Déjame revisar el archivo:"))
        // Un dato con dos puntos NO es una promesa.
        assertFalse(PendingActionDetector.looksLikePendingAction("Precio: 5 euros"))
        assertFalse(PendingActionDetector.looksLikePendingAction("Resultado: 3 errores"))
    }

    @Test
    fun `extrae el reply del JSON y deja el texto plano intacto`() {
        val json = JSONObject().put("reply", "Voy a ajustar la pose.").put("emotion", "neutral").toString()
        assertTrue(PendingActionDetector.extractSpokenText(json).contains("Voy a ajustar"))
        assertTrue(PendingActionDetector.extractSpokenText("texto plano") == "texto plano")
        assertTrue(PendingActionDetector.extractSpokenText("") == "")
        assertTrue(PendingActionDetector.extractSpokenText(null) == "")
    }
}
