package com.example

import com.example.browser.BrowserAwareness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de la conciencia del navegador de MUR: el estado vivo se describe
 * igual en el system prompt (cada turno) y en la tool browser_status.
 */
class BrowserAwarenessTest {

    private fun describe(
        open: Boolean = true,
        displayMode: String = "MUR_STUDIO",
        workspace: String = "WEB",
        url: String = "https://ejemplo.cl",
        title: String = "Ejemplo",
        loading: Boolean = false,
        handover: String = "",
        openedByMur: Boolean = false,
    ) = BrowserAwareness.describe(open, displayMode, workspace, url, title, loading, handover, openedByMur)

    @Test
    fun `closed browser is reported as closed`() {
        val text = describe(open = false)
        assertTrue(text.contains("CERRADO"))
        assertFalse(text.contains("estudio"))
    }

    @Test
    fun `open studio browser says where it is and what it shows`() {
        val text = describe()
        assertTrue(text.contains("estudio"))
        assertTrue(text.contains("Ejemplo"))
        assertTrue(text.contains("https://ejemplo.cl"))
        assertTrue(text.contains("ABIERTO"))
    }

    @Test
    fun `user sheet mode is distinguished from the studio`() {
        val text = describe(displayMode = "USER_SHEET")
        assertTrue(text.contains("hoja de la persona"))
        assertFalse(text.contains("detrás de ti"))
    }

    @Test
    fun `loading is announced`() {
        assertTrue(describe(loading = true).contains("cargando"))
        assertFalse(describe(loading = false).contains("cargando"))
    }

    @Test
    fun `handover tells MUR not to interact`() {
        val text = describe(handover = "login del banco")
        assertTrue(text.contains("LA PERSONA tiene el control"))
        assertTrue(text.contains("login del banco"))
        assertTrue(text.contains("no interactúes"))
    }

    @Test
    fun `video and email workspaces are named`() {
        assertTrue(describe(workspace = "VIDEO").contains("modo video"))
        assertTrue(describe(workspace = "EMAIL").contains("modo correo"))
    }

    @Test
    fun `auto-close note only applies to MUR-opened studio browsing`() {
        assertTrue(describe(openedByMur = true).contains("lo abriste tú"))
        assertFalse(describe(openedByMur = true, displayMode = "USER_SHEET").contains("lo abriste tú"))
        assertFalse(describe(openedByMur = false).contains("lo abriste tú"))
    }
}