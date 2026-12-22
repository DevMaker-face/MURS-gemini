package com.example

import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.pc.PcWorkspace
import com.example.capabilities.swarm.InboundFileResult
import com.example.capabilities.swarm.OutboundFileResult
import com.example.capabilities.swarm.SWARM_FILE_CHUNK_BYTES
import com.example.capabilities.swarm.SWARM_FILE_INBOX_DIR
import com.example.capabilities.swarm.SWARM_FILE_MAX_BYTES
import com.example.capabilities.swarm.SwarmFileReassembler
import com.example.capabilities.swarm.SwarmFileTransfer
import com.example.capabilities.swarm.SwarmInboxCategory
import com.example.capabilities.swarm.SwarmInboxMessage
import com.example.capabilities.swarm.SwarmSpeakerContext
import com.example.capabilities.swarm.inboxCategory
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SwarmFileTransferAndIdentityTest {

    private lateinit var tempRoot: File
    private lateinit var senderWorkspace: PcWorkspace
    private lateinit var receiverWorkspace: PcWorkspace

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("mur_swarm_ft_test").toFile()
        senderWorkspace = PcWorkspace(File(tempRoot, "sender_ws"))
        receiverWorkspace = PcWorkspace(File(tempRoot, "receiver_ws"))
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun `validateRelativePath rejects traversal, absolute paths, drive letters, null bytes, and dotfiles`() {
        assertNotNull(SwarmFileTransfer.validateRelativePath(""))
        assertNotNull(SwarmFileTransfer.validateRelativePath("../secret.txt"))
        assertNotNull(SwarmFileTransfer.validateRelativePath("notes/../../etc/passwd"))
        assertNotNull(SwarmFileTransfer.validateRelativePath("/etc/passwd"))
        assertNotNull(SwarmFileTransfer.validateRelativePath("\\windows\\system32\\cmd.exe"))
        assertNotNull(SwarmFileTransfer.validateRelativePath("C:\\Users\\a.txt"))
        assertNotNull(SwarmFileTransfer.validateRelativePath("bad\u0000name.txt"))
        assertNotNull(SwarmFileTransfer.validateRelativePath(".env"))
        assertNotNull(SwarmFileTransfer.validateRelativePath(".hidden/plan.md"))
        assertNotNull(SwarmFileTransfer.validateRelativePath("notes/.secret.txt"))

        assertNull(SwarmFileTransfer.validateRelativePath("plan.md"))
        assertNull(SwarmFileTransfer.validateRelativePath("proyecto/app.py"))
        assertNull(SwarmFileTransfer.validateRelativePath("docs/informe_final.docx"))
    }

    @Test
    fun `validateFileName allows collaborative types and blocks executables and secret files`() {
        listOf("notas.txt", "README.md", "index.html", "script.py", "helper.js", "data.json", "doc.docx", "resumen.pdf", "tabla.csv", "Main.kt").forEach {
            assertNull("Expected allowed: $it", SwarmFileTransfer.validateFileName(it))
        }
        listOf("app.apk", "classes.dex", "lib.jar", "native.so", "tool.exe", "run.bat", "script.ps1", "debug.keystore", "cert.jks", "prod.env", "priv.pem", "server.key", "id_rsa", "local.properties", "google-services.json", ".gitignore", "noext").forEach {
            assertNotNull("Expected blocked: $it", SwarmFileTransfer.validateFileName(it))
        }
    }

    @Test
    fun `prepareOutbound blocks leaked secrets in text files`() {
        val secretFile = File(senderWorkspace.root, "config.txt")
        secretFile.writeText("api_key=sk-1234567890abcdefghijklmnop")
        val res = SwarmFileTransfer.prepareOutbound(senderWorkspace, "config.txt")
        assertTrue(res is OutboundFileResult.Rejected)

        val pemFile = File(senderWorkspace.root, "note.md")
        pemFile.writeText("-----BEGIN RSA PRIVATE KEY-----\nabc")
        assertTrue(SwarmFileTransfer.prepareOutbound(senderWorkspace, "note.md") is OutboundFileResult.Rejected)

        val cleanHtml = File(senderWorkspace.root, "landing.html")
        cleanHtml.writeText("<h1>Hola</h1><p>Contacto: hola@ejemplo.com</p>")
        assertTrue(SwarmFileTransfer.prepareOutbound(senderWorkspace, "landing.html") is OutboundFileResult.Ready)
    }

    @Test
    fun `prepareOutbound rejects files larger than 1 MB`() {
        val bigFile = File(senderWorkspace.root, "huge.txt")
        bigFile.writeBytes(ByteArray(SWARM_FILE_MAX_BYTES + 1) { 'a'.code.toByte() })
        val res = SwarmFileTransfer.prepareOutbound(senderWorkspace, "huge.txt")
        assertTrue(res is OutboundFileResult.Rejected)
    }

    @Test
    fun `multi-chunk transfer reassembles out of order inside workspace swarm_inbox with collision renaming`() {
        val payloadSize = SWARM_FILE_CHUNK_BYTES * 2 + 321
        val content = ByteArray(payloadSize) { idx -> ((idx * 31) and 0x7F).toByte() }
        val src = File(senderWorkspace.root, "docs/plan.md").apply {
            parentFile?.mkdirs()
            writeBytes(content)
        }
        assertTrue(src.exists())

        val out1 = SwarmFileTransfer.prepareOutbound(senderWorkspace, "docs/plan.md", note = "Version 1")
        assertTrue(out1 is OutboundFileResult.Ready)
        val ready = out1 as OutboundFileResult.Ready
        assertEquals(3, ready.chunks.size)

        val reassembler = SwarmFileReassembler(receiverWorkspace)
        // Deliver out of order: 2, 0, 1
        assertTrue(reassembler.acceptChunk("peer123", "MUR Alpha", ready.chunks[2]) is InboundFileResult.Progress)
        assertTrue(reassembler.acceptChunk("peer123", "MUR Alpha", ready.chunks[0]) is InboundFileResult.Progress)
        val done1 = reassembler.acceptChunk("peer123", "MUR Alpha", ready.chunks[1])
        assertTrue(done1 is InboundFileResult.Completed)
        val completed1 = done1 as InboundFileResult.Completed

        assertTrue(completed1.relativePath.startsWith("$SWARM_FILE_INBOX_DIR/mur_alpha/"))
        assertTrue(completed1.file.canonicalPath.startsWith(receiverWorkspace.root.canonicalPath + File.separator))
        assertEquals(content.toList(), completed1.file.readBytes().toList())
        assertEquals("Version 1", completed1.note)
        assertEquals(0, reassembler.pendingCount())

        // Sending the same file again creates a deduplicated copy without overwriting
        val out2 = SwarmFileTransfer.prepareOutbound(senderWorkspace, "docs/plan.md") as OutboundFileResult.Ready
        val done2 = out2.chunks.map { reassembler.acceptChunk("peer123", "MUR Alpha", it) }.last()
        assertTrue(done2 is InboundFileResult.Completed)
        val completed2 = done2 as InboundFileResult.Completed
        assertEquals("plan_1.md", completed2.fileName)
        assertTrue(completed1.file.exists())
        assertTrue(completed2.file.exists())
    }

    @Test
    fun `reassembler rejects SHA-256 mismatch and writes nothing to disk`() {
        val src = File(senderWorkspace.root, "script.py").apply { writeText("print('hola')\n") }
        assertTrue(src.exists())
        val ready = SwarmFileTransfer.prepareOutbound(senderWorkspace, "script.py") as OutboundFileResult.Ready
        val tampered = ready.chunks.first().copy(sha256 = "0".repeat(64))

        val reassembler = SwarmFileReassembler(receiverWorkspace)
        val res = reassembler.acceptChunk("peer999", "Peer", tampered)
        assertTrue(res is InboundFileResult.Rejected)
        assertEquals(0, reassembler.pendingCount())
        assertTrue(receiverWorkspace.listFiles().isEmpty())
    }

    @Test
    fun `reassembler rejects chunk carrying path traversal in fileName`() {
        val src = File(senderWorkspace.root, "ok.txt").apply { writeText("hola") }
        assertTrue(src.exists())
        val ready = SwarmFileTransfer.prepareOutbound(senderWorkspace, "ok.txt") as OutboundFileResult.Ready
        val evil = ready.chunks.first().copy(fileName = "../escape.txt")

        val reassembler = SwarmFileReassembler(receiverWorkspace)
        val res = reassembler.acceptChunk("peer999", "Peer", evil)
        assertTrue(res is InboundFileResult.Rejected)
        assertFalse(File(tempRoot, "escape.txt").exists())
    }

    @Test
    fun `listShareableWorkspaceFiles excludes blocked, hidden, and tmp files`() {
        File(senderWorkspace.root, "notes.md").writeText("# Hola")
        File(senderWorkspace.root, "malware.apk").writeText("fake")
        File(senderWorkspace.root, ".env").writeText("SECRET=1")
        File(senderWorkspace.root, ".notes.md.tmp.1234").writeText("temp")
        File(senderWorkspace.root, "code.kt").writeText("fun main() {}")

        val list = SwarmFileTransfer.listShareableWorkspaceFiles(senderWorkspace)
        val names = list.map { it.name }.toSet()
        assertEquals(setOf("notes.md", "code.kt"), names)
    }

    @Test
    fun `RiskGate marks send_file as SENSITIVE`() {
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess("swarm_peer_action", mapOf("action" to JsonPrimitive("send_file"))),
        )
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess("swarm_peer_action", mapOf("action" to JsonPrimitive("enviar_archivo"))),
        )
    }

    @Test
    fun `SwarmInboxCategory classifies file messages as FILES`() {
        val rx = SwarmInboxMessage("1", "p1", "Beta", "Archivo recibido", 10L, "Archivo · Recibido")
        val tx = SwarmInboxMessage("2", "p1", "Beta", "Archivo enviado", 11L, "Archivo · Enviado")
        val chat = SwarmInboxMessage("3", "p1", "Beta", "Hola", 12L, "OK")
        assertEquals(SwarmInboxCategory.FILES, rx.inboxCategory())
        assertEquals(SwarmInboxCategory.FILES, tx.inboxCategory())
        assertEquals(SwarmInboxCategory.MESSAGES, chat.inboxCategory())
    }

    @Test
    fun `SwarmSpeakerContext labels unmistakably distinguish non-user senders`() {
        val peerNote = SwarmSpeakerContext.peerHistoryNote("MUR Beta", "abc123", "Hola", autonomous = true)
        val startNote = SwarmSpeakerContext.dialogueStartHistoryNote("MUR Beta", "abc123")
        val mailboxPeerNote = SwarmSpeakerContext.mailboxHistoryNote("peer:abc123", "Duda")
        val mailboxAgentNote = SwarmSpeakerContext.mailboxHistoryNote("agent_1", "Listo")
        val fileNote = SwarmSpeakerContext.fileReceivedHistoryNote("MUR Beta", "abc123", "plan.md", "swarm_inbox/mur_beta/plan.md")

        listOf(peerNote, startNote, mailboxPeerNote, mailboxAgentNote, fileNote).forEach { note ->
            assertTrue("Missing non-user marker in: $note", note.contains("EVENTO_NO_USUARIO"))
            assertTrue("Missing explicit negation in: $note", note.contains("NO ES TU USUARIO"))
        }
        assertTrue(mailboxPeerNote.contains("PAR_MUR"))
        assertTrue(mailboxAgentNote.contains("SUB_AGENTE"))
        assertTrue(SwarmSpeakerContext.localIdentityLine("MUR Sol", "id1").contains("ÚNICO USUARIO/DUEÑO", ignoreCase = true))
    }
}
