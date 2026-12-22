package com.example

import com.example.capabilities.agent.AgentMailbox
import com.example.capabilities.agent.AgentMessageStatus
import com.example.capabilities.agent.AgentMessageType
import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.memory.CompactionMode
import com.example.capabilities.memory.MemoryDocKind
import com.example.capabilities.memory.MurMemoryDocs
import com.example.capabilities.memory.StorageCompactionEngine
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StorageCompactionTest {

    private fun withTempRoot(block: (filesDir: File, cacheDir: File) -> Unit) {
        val root = Files.createTempDirectory("mur_storage_test").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            block(filesDir, cacheDir)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun safePrune_cleansStaleCacheAndOrphanTmp_andProtectsCriticalFiles() = withTempRoot { filesDir, cacheDir ->
        val now = 1_700_000_000_000L
        val oldTime = now - 30 * 60 * 60_000L
        val recentTime = now - 5 * 60_000L

        val dataDir = File(filesDir, "data").apply { mkdirs() }
        val memoryDir = File(filesDir, "memory").apply { mkdirs() }
        val swarmDir = File(filesDir, "swarm").apply { mkdirs() }
        val avatarsDir = File(filesDir, "avatars").apply { mkdirs() }

        val orphanTmp = File(dataDir, "tasks.json.tmp").apply {
            writeText("partial")
            setLastModified(now - 20 * 60_000L)
        }
        val activeTmp = File(dataDir, "live.json.tmp").apply {
            writeText("writing")
            setLastModified(recentTime)
        }
        val staleCache = File(cacheDir, "tts_old.mp3").apply {
            writeText("x".repeat(4096))
            setLastModified(oldTime)
        }
        val freshCache = File(cacheDir, "tts_new.mp3").apply {
            writeText("fresh")
            setLastModified(recentTime)
        }
        val lockCache = File(cacheDir, "db.lock").apply {
            writeText("lock")
            setLastModified(oldTime)
        }

        val soul = File(memoryDir, "SOUL.md").apply { writeText("# SOUL\n- Identidad protegida") }
        val user = File(memoryDir, "USER.md").apply { writeText("# USER\n- Nombre: Ana") }
        val swarmId = File(swarmDir, "identity.json").apply { writeText("""{"id":"abc"}""") }
        val avatarFile = File(avatarsDir, "mur.vrm").apply { writeText("vrm") }

        val engine = StorageCompactionEngine(
            filesDir = filesDir,
            cacheDir = cacheDir,
            clockMs = { now },
        )

        val reportBefore = engine.inspect()
        assertEquals(1, reportBefore.orphanTempFilesCount)

        val result = engine.compact(mode = CompactionMode.SAFE_PRUNE)

        assertFalse("El .tmp huérfano debe eliminarse", orphanTmp.exists())
        assertTrue("El .tmp reciente debe preservarse", activeTmp.exists())
        assertFalse("La caché vencida debe eliminarse", staleCache.exists())
        assertTrue("La caché reciente debe preservarse", freshCache.exists())
        assertTrue("El archivo .lock debe preservarse", lockCache.exists())
        assertTrue("SOUL.md nunca debe borrarse", soul.exists())
        assertTrue("USER.md nunca debe borrarse", user.exists())
        assertTrue("swarm/identity.json nunca debe borrarse", swarmId.exists())
        assertTrue("Los avatares 3D nunca deben borrarse", avatarFile.exists())
        assertEquals(1, result.tempFilesDeleted)
        assertEquals(1, result.cacheFilesDeleted)
        assertTrue(result.bytesFreed > 0L)
    }

    @Test
    fun safePrune_migratesLegacyMemoryFile_andDeletesIt() = withTempRoot { filesDir, cacheDir ->
        val dataDir = File(filesDir, "data").apply { mkdirs() }
        val memoryDir = File(filesDir, "memory").apply { mkdirs() }
        val legacyFile = File(dataDir, "memory.md").apply {
            writeText("Le gusta el café negro\nTrabaja con Kotlin\n")
        }
        val docs = MurMemoryDocs(memoryDir)
        val engine = StorageCompactionEngine(filesDir = filesDir, cacheDir = cacheDir)

        val result = engine.compact(mode = CompactionMode.SAFE_PRUNE, memoryDocs = docs)

        assertTrue(result.legacyMemoryMigrated)
        assertFalse(legacyFile.exists())
        val content = docs.read(MemoryDocKind.MEMORY).content
        assertTrue(content.contains("Le gusta el café negro"))
        assertTrue(content.contains("Trabaja con Kotlin"))
    }

    @Test
    fun aggressiveMode_prunesOnlyStaleWorkspaceTempFiles() = withTempRoot { filesDir, cacheDir ->
        val now = 1_700_000_000_000L
        val oldTime = now - 48 * 60 * 60_000L
        val wsDir = File(filesDir, "workspace").apply { mkdirs() }

        val staleLog = File(wsDir, "build.log").apply {
            writeText("old log")
            setLastModified(oldTime)
        }
        val staleTmp = File(wsDir, "draft.tmp").apply {
            writeText("old tmp")
            setLastModified(oldTime)
        }
        val freshLog = File(wsDir, "today.log").apply {
            writeText("recent log")
            setLastModified(now - 60_000L)
        }
        val realCode = File(wsDir, "app.js").apply {
            writeText("console.log('keep')")
            setLastModified(oldTime)
        }

        val engine = StorageCompactionEngine(filesDir = filesDir, cacheDir = cacheDir, clockMs = { now })
        val result = engine.compact(mode = CompactionMode.AGGRESSIVE)

        assertEquals(2, result.workspaceTempDeleted)
        assertFalse(staleLog.exists())
        assertFalse(staleTmp.exists())
        assertTrue(freshLog.exists())
        assertTrue(realCode.exists())
    }

    @Test
    fun mailboxPruneProcessed_keepsPendingAndDelivered() = withTempRoot { filesDir, _ ->
        var fakeClock = 1_700_000_000_000L
        val mailbox = AgentMailbox(File(filesDir, "data"), clockMs = { fakeClock })

        val pending = mailbox.send("m1", "a", "mur", AgentMessageType.TASK, "pendiente")
        val delivered = mailbox.send("m1", "a", "mur", AgentMessageType.REPORT, "entregado")
        mailbox.markDelivered(delivered.id)

        val oldProcessed = mailbox.send("m1", "a", "mur", AgentMessageType.REPORT, "viejo")
        mailbox.markProcessed(oldProcessed.id)

        fakeClock += 3 * 24 * 60 * 60_000L
        val freshProcessed = mailbox.send("m1", "a", "mur", AgentMessageType.REPORT, "reciente")
        mailbox.markProcessed(freshProcessed.id)

        val removed = mailbox.pruneProcessed(maxKept = 10, maxProcessedAgeMs = 24 * 60 * 60_000L)

        assertEquals(1, removed)
        val remaining = mailbox.messages.value
        assertTrue(remaining.any { it.id == pending.id && it.status == AgentMessageStatus.PENDING })
        assertTrue(remaining.any { it.id == delivered.id && it.status == AgentMessageStatus.DELIVERED })
        assertTrue(remaining.any { it.id == freshProcessed.id })
        assertFalse(remaining.any { it.id == oldProcessed.id })
    }

    @Test
    fun memoryDocsDeduplicateAndCompact_removesDuplicatesAndCapsBytes() = withTempRoot { filesDir, _ ->
        val docs = MurMemoryDocs(File(filesDir, "memory"))
        val memFile = File(filesDir, "memory/MEMORY.md").apply { parentFile?.mkdirs() }
        val repeated = buildString {
            appendLine("# MEMORY ·Hechos y agenda")
            appendLine("- Reunión con Carlos a las 10")
            appendLine("-   reunión con carlos a las 10")
            repeat(80) { i ->
                appendLine("- Registro histórico número $i con bastante detalle para probar el límite de bytes en memoria.")
            }
        }
        memFile.writeText(repeated)

        val removed = docs.deduplicateAndCompact(MemoryDocKind.MEMORY, maxBytes = 4096)
        val finalText = docs.read(MemoryDocKind.MEMORY).content

        assertTrue("Debe eliminar duplicados y/o líneas excedentes", removed > 0)
        assertTrue("Debe conservar el encabezado", finalText.startsWith("# MEMORY"))
        assertTrue(
            "Debe respetar el límite de bytes",
            finalText.toByteArray(Charsets.UTF_8).size <= 4096,
        )
    }

    @Test
    fun riskGate_classifiesStorageToolsCorrectly() {
        assertEquals(RiskLevel.SAFE, RiskGate.assess("storage_status", emptyMap()))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("storage_compact", emptyMap()))
        assertEquals(
            RiskLevel.MODERATE,
            RiskGate.assess("storage_compact", mapOf("mode" to JsonPrimitive("summarize"))),
        )
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess("storage_compact", mapOf("mode" to JsonPrimitive("aggressive"))),
        )
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess("storage_compact", mapOf("mode" to JsonPrimitive("profunda"))),
        )
    }
}
