package com.example

import com.example.capabilities.providers.ModelSlots
import com.example.capabilities.providers.ProviderDef
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pruebas del catálogo de proveedores y los slots de modelo (Fase 3.5).
 * El JSON probado es el mismo asset que carga la app.
 */
class ProviderCatalogueTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun loadAsset(): List<ProviderDef> {
        val file = File("src/main/assets/providers.json")
        assertTrue("Falta el asset providers.json", file.exists())
        return json.decodeFromString(file.readText())
    }

    @Test
    fun `catalogue is valid and has unique ids`() {
        val providers = loadAsset()
        assertTrue(providers.size >= 10)
        val ids = providers.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(providers.all { it.name.isNotBlank() })
    }

    @Test
    fun `every keyed provider declares a base url and a key page`() {
        loadAsset().filter { it.auth == "key" }.forEach { provider ->
            assertTrue("${provider.id} sin baseUrl", provider.baseUrl.startsWith("https://"))
            assertTrue("${provider.id} sin keyPage", provider.keyPage.isNotBlank())
        }
    }

    @Test
    fun `local providers do not require a key`() {
        val locals = loadAsset().filter { it.auth == "local" }
        assertTrue(locals.isNotEmpty())
        locals.forEach { assertTrue(it.baseUrl.startsWith("http://")) }
    }

    @Test
    fun `capabilities are recognised`() {
        val openai = loadAsset().first { it.id == "openai" }
        assertTrue(openai.supports("chat"))
        assertTrue(openai.supports("vision"))
        assertFalse(openai.supports("video"))
    }

    @Test
    fun `slots serialize and parse round trip`() {
        val slots = ModelSlots(chat = "gpt-4o", hands = "glm-4v", image = "", video = "kling")
        val parsed = ModelSlots.serialize(slots).let { ModelSlots.parse(it) }
        assertEquals(slots, parsed)
    }

    @Test
    fun `empty slots resolve to chat automatically`() {
        val slots = ModelSlots(chat = "modelo-chat")
        assertEquals("modelo-chat", slots.modelFor(ModelSlots.Slot.CHAT))
        assertEquals("modelo-chat", slots.modelFor(ModelSlots.Slot.HANDS))
        assertEquals("modelo-chat", slots.modelFor(ModelSlots.Slot.IMAGE))
        assertEquals("modelo-chat", slots.modelFor(ModelSlots.Slot.VIDEO))
    }

    @Test
    fun `explicit slot wins over chat fallback`() {
        val slots = ModelSlots(chat = "chat-model", hands = "vision-model")
        assertEquals("vision-model", slots.modelFor(ModelSlots.Slot.HANDS))
        assertEquals("chat-model", slots.modelFor(ModelSlots.Slot.CHAT))
    }

    @Test
    fun `parse of garbage returns empty slots`() {
        assertEquals(ModelSlots(), ModelSlots.parse("no-es-json"))
        assertEquals(ModelSlots(), ModelSlots.parse(null))
        assertEquals(ModelSlots(), ModelSlots.parse(""))
    }
}
