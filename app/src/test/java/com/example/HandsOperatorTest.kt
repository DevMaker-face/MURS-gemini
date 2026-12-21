package com.example

import com.example.capabilities.hands.HandsOperator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del operador de pantalla (Fase 3.10): gramática de acciones y
 * reglas duras del prompt.
 */
class HandsOperatorTest {

    @Test
    fun `parses tap and swipe`() {
        assertEquals(HandsOperator.HandsAction.Tap(3), HandsOperator.parseAction("tap 3"))
        assertEquals(HandsOperator.HandsAction.Swipe("up"), HandsOperator.parseAction("swipe up"))
        assertEquals(HandsOperator.HandsAction.Swipe("left"), HandsOperator.parseAction("SWIPE LEFT"))
    }

    @Test
    fun `type keeps the whole text including spaces`() {
        val action = HandsOperator.parseAction("type 5 hola como estas")
        assertEquals(HandsOperator.HandsAction.Type(5, "hola como estas"), action)
    }

    @Test
    fun `done and blocked keep the full reason`() {
        assertEquals(
            HandsOperator.HandsAction.Done("abrió la app y escribió el texto"),
            HandsOperator.parseAction("done abrió la app y escribió el texto"),
        )
        val blocked = HandsOperator.parseAction("blocked pide una contraseña de doble factor")
        assertTrue(blocked is HandsOperator.HandsAction.Blocked)
        assertTrue((blocked as HandsOperator.HandsAction.Blocked).reason.contains("contraseña"))
    }

    @Test
    fun `global actions are recognized`() {
        assertEquals(HandsOperator.HandsAction.Back, HandsOperator.parseAction("back"))
        assertEquals(HandsOperator.HandsAction.Home, HandsOperator.parseAction("home"))
    }

    @Test
    fun `ignores markdown bullets and surrounding prose lines`() {
        // El modelo a veces responde con viñetas o texto extra: se toma la primera
        // línea que parezca una acción.
        assertEquals(HandsOperator.HandsAction.Tap(2), HandsOperator.parseAction("- tap 2"))
        assertEquals(HandsOperator.HandsAction.Tap(7), HandsOperator.parseAction("**tap 7**"))
    }

    @Test
    fun `invalid actions return null`() {
        assertNull(HandsOperator.parseAction("hola cómo estás"))
        assertNull(HandsOperator.parseAction("tap"))
        assertNull(HandsOperator.parseAction("tap abc"))
        assertNull(HandsOperator.parseAction("type 3"))       // sin texto
        assertNull(HandsOperator.parseAction(""))
        assertNull(HandsOperator.parseAction("   "))
    }

    @Test
    fun `prose is not an action and stops the loop`() {
        // Regla dura del prompt: una sola línea. Si el modelo responde con prosa,
        // no hay acción y el bucle se detiene en vez de adivinar.
        assertNull(HandsOperator.parseAction("Claro, voy a tocar el botón de aceptar."))
        assertEquals(HandsOperator.HandsAction.Tap(4), HandsOperator.parseAction("tap 4"))
    }

    @Test
    fun `prompt forbids passwords and payments`() {
        val prompt = HandsOperator.promptFor("entrar a mi correo", "1. [botón] \"Entrar\"", 1)
        assertTrue(prompt.contains("contraseña"))
        assertTrue(prompt.contains("pago"))
        assertTrue(prompt.contains("tap N"))
        assertTrue(prompt.contains("blocked"))
        assertTrue(prompt.contains("1. [botón]"))
    }
}
