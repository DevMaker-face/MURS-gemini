package com.example

import com.example.capabilities.memory.MemoryConflictException
import com.example.capabilities.memory.MemoryDocKind
import com.example.capabilities.memory.MurMemoryDocs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pruebas de los documentos de memoria vivos (Fase 3.4): unión determinista de
 * bullets, rev optimista, tope de tamaño, rechazo de credenciales y digest.
 */
class MurMemoryDocsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun docs() = MurMemoryDocs(tmp.root)

    @Test
    fun `read of a missing doc returns the seed without writing`() {
        val doc = docs().read(MemoryDocKind.SOUL)
        assertFalse(doc.exists)
        assertEquals(0L, doc.rev)
        assertTrue(doc.content.contains("MUR"))
        // Leer no crea el archivo.
        assertFalse(tmp.root.resolve("SOUL.md").exists())
    }

    @Test
    fun `appendBullet never duplicates the same fact`() {
        val store = docs()
        store.appendBullet(MemoryDocKind.MEMORY, "Le gusta el café descafeinado")
        store.appendBullet(MemoryDocKind.MEMORY, "le gusta el café descafeinado") // misma cosa, otro caso
        store.appendBullet(MemoryDocKind.MEMORY, "- Le gusta el café descafeinado") // con guion
        val content = store.read(MemoryDocKind.MEMORY).content
        val occurrences = content.lineSequence().count { it.contains("cafeinado", ignoreCase = true) }
        assertEquals(1, occurrences)
    }

    @Test
    fun `appendBullet keeps different facts`() {
        val store = docs()
        store.appendBullet(MemoryDocKind.MEMORY, "Vive en Chile")
        store.appendBullet(MemoryDocKind.MEMORY, "Trabaja de noche")
        val content = store.read(MemoryDocKind.MEMORY).content
        assertTrue(content.contains("Vive en Chile"))
        assertTrue(content.contains("Trabaja de noche"))
    }

    @Test
    fun `write with stale revision conflicts`() {
        val store = docs()
        store.write(MemoryDocKind.USER, "# USER\n- primer valor\n")
        val current = store.read(MemoryDocKind.USER)
        store.write(MemoryDocKind.USER, "# USER\n- segundo valor\n")

        val result = store.write(MemoryDocKind.USER, "# USER\n- pisando el cambio\n", baseRev = current.rev)
        assertTrue(result.exceptionOrNull() is MemoryConflictException)
        // El cambio ajeno se conserva.
        assertTrue(store.read(MemoryDocKind.USER).content.contains("segundo valor"))
    }

    @Test
    fun `write with fresh revision succeeds`() {
        val store = docs()
        val first = store.write(MemoryDocKind.USER, "# USER\n- valor uno\n").getOrThrow()
        val second = store.write(MemoryDocKind.USER, "# USER\n- valor dos\n", baseRev = first.rev).getOrThrow()
        assertTrue(second.content.contains("valor dos"))
    }

    @Test
    fun `credentials are rejected`() {
        val store = docs()
        val result = store.write(MemoryDocKind.MEMORY, "mi clave sk-abcdefghijklmnopqrst")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("credenciales") == true)
    }

    @Test
    fun `document never exceeds the size cap`() {
        val store = docs()
        repeat(400) { i -> store.appendBullet(MemoryDocKind.MEMORY, "hecho número $i ".repeat(20)) }
        val size = store.read(MemoryDocKind.MEMORY).content.toByteArray(Charsets.UTF_8).size
        assertTrue("size=$size", size <= MurMemoryDocs.MAX_DOC_BYTES)
    }

    @Test
    fun `digest skips headers and keeps the tail`() {
        val store = docs()
        store.write(MemoryDocKind.MEMORY, "# MEMORY\n- uno\n- dos\n- tres\n").getOrThrow()
        val digest = store.digest(MemoryDocKind.MEMORY, maxLines = 2)
        assertEquals(listOf("- dos", "- tres"), digest.lines())
        assertFalse(digest.contains("#"))
    }
}
