package com.example

import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.pc.MarkdownLite
import com.example.capabilities.pc.MdBlock
import com.example.capabilities.pc.PcDocx
import com.example.capabilities.pc.PcRunner
import com.example.capabilities.pc.PcWorkspace
import com.example.capabilities.pc.PdfLayout
import com.example.capabilities.pc.humanSize
import com.example.capabilities.pc.sanitizeDocName
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pruebas de la PC de MUR (Fase PC): disco privado con sandbox de rutas,
 * Markdown Lite, documentos Word reales, layout de PDF paginado y el runner
 * de programas (shell y JavaScript con Rhino en sandbox).
 */
class PcWorkbenchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun workspace() = PcWorkspace(tmp.root.resolve("workspace").also { it.mkdirs() })

    // --- Disco de MUR (PcWorkspace) ---

    @Test
    fun `write read list delete roundtrip`() {
        val ws = workspace()
        ws.writeText("notas.md", "# Hola\n\ncontenido").getOrThrow()
        val (text, truncated) = ws.readText("notas.md").getOrThrow()
        assertEquals("# Hola\n\ncontenido", text)
        assertFalse(truncated)

        val listing = ws.listFiles()
        assertTrue(listing.any { it.relativePath == "notas.md" && it.size > 0 })

        ws.delete("notas.md").getOrThrow()
        assertFalse(ws.exists("notas.md"))
    }

    @Test
    fun `nested write creates parent folders`() {
        val ws = workspace()
        ws.writeText("datos/ventas/enero.csv", "mes,total\nenero,100").getOrThrow()
        assertTrue(tmp.root.resolve("workspace/datos/ventas/enero.csv").isFile)
        assertTrue(ws.listFiles().any { it.relativePath == "datos/ventas/enero.csv" })
    }

    @Test
    fun `path escapes outside the workspace are rejected`() {
        val ws = workspace()
        assertNull(ws.safeChild("../secreto.txt"))
        assertNull(ws.safeChild("datos/../../secreto.txt"))
        assertNull(ws.safeChild(".."))
        assertNull(ws.safeChild("a/b/../../../x"))
        // Las rutas con barra inicial se anclan dentro del workspace.
        assertNotNull(ws.safeChild("/etc/passwd"))
        assertTrue(ws.safeChild("/etc/passwd")!!.path.startsWith(ws.rootPath))
    }

    @Test
    fun `oversized writes are rejected`() {
        val ws = workspace()
        val result = ws.writeText("grande.txt", "x".repeat(600 * 1024))
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("límite") == true)
    }

    @Test
    fun `delete cannot remove the whole workspace`() {
        val ws = workspace()
        assertTrue(ws.delete(".").isFailure)
    }

    // --- Markdown Lite ---

    @Test
    fun `markdown parses headings bullets and paragraphs`() {
        val blocks = MarkdownLite.parse("# Título\n\n## Sección\n\n- uno\n  - dos\n\ntexto uno\ntexto dos\n\nfinal")
        assertEquals(MdBlock.Heading(1, "Título"), blocks[0])
        assertEquals(MdBlock.Heading(2, "Sección"), blocks[1])
        assertEquals(MdBlock.Bullet("uno"), blocks[2])
        assertEquals(MdBlock.Bullet("dos", indent = 1), blocks[3])
        assertEquals(MdBlock.Paragraph("texto uno texto dos"), blocks[4])
        assertEquals(MdBlock.Paragraph("final"), blocks[5])
    }

    @Test
    fun `markdown code fences become code lines`() {
        val blocks = MarkdownLite.parse("```js\nconsole.log(1)\nvar x = 2;\n```")
        assertEquals(listOf(MdBlock.CodeLine("console.log(1)"), MdBlock.CodeLine("var x = 2;")), blocks)
    }

    @Test
    fun `inline runs detect bold italic and code`() {
        val runs = MarkdownLite.runs("hola **mundo** *suave* `código`!")
        assertEquals(
            listOf(
                com.example.capabilities.pc.MdRun("hola "),
                com.example.capabilities.pc.MdRun("mundo", bold = true),
                com.example.capabilities.pc.MdRun(" "),
                com.example.capabilities.pc.MdRun("suave", italic = true),
                com.example.capabilities.pc.MdRun(" "),
                com.example.capabilities.pc.MdRun("código", code = true),
                com.example.capabilities.pc.MdRun("!"),
            ),
            runs,
        )
    }

    // --- Documentos Word (.docx) ---

    @Test
    fun `docx is a valid zip with well-formed word xml`() {
        val file = tmp.root.resolve("informe.docx")
        PcDocx.build(
            file,
            "Informe de ventas",
            MarkdownLite.parse("# Resumen\n\nVentas de **enero**: $ 100\n\n- mes 1\n- mes 2"),
        )
        ZipFile(file).use { zip ->
            assertNotNull(zip.getEntry("[Content_Types].xml"))
            assertNotNull(zip.getEntry("_rels/.rels"))
            assertNotNull(zip.getEntry("word/document.xml"))
            assertNotNull(zip.getEntry("word/styles.xml"))

            val documentXml = zip.getDocument("word/document.xml").readText()
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(ByteArrayInputStream(documentXml.toByteArray()))
            assertNotNull(document.getElementsByTagName("w:body").item(0) as Element?)
            assertTrue(documentXml.contains("Informe de ventas"))
            assertTrue(documentXml.contains("Heading1"))
            assertTrue(documentXml.contains("<w:b/>"))
            assertTrue(documentXml.contains("•"))
        }
    }

    @Test
    fun `docx escapes xml special characters`() {
        val file = tmp.root.resolve("seguro.docx")
        PcDocx.build(file, "A & B < C \"D\"", MarkdownLite.parse("Precio < 100 & más > 50"))
        ZipFile(file).use { zip ->
            val documentXml = zip.getDocument("word/document.xml").readText()
            assertTrue(documentXml.contains("A &amp; B &lt; C &quot;D&quot;"))
            assertTrue(documentXml.contains("Precio &lt; 100 &amp; más &gt; 50"))
            // El documento sigue siendo XML bien formado.
            DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(ByteArrayInputStream(documentXml.toByteArray()))
        }
    }

    // --- Layout del PDF (puro, con medición falsa) ---

    private val fakeMeasure: (String, Float, Boolean) -> Float = { text, size, _ ->
        text.length * size * 0.5f
    }

    @Test
    fun `pdf layout wraps long paragraphs and keeps bullets`() {
        val words = (1..120).joinToString(" ") { "palabra$it" }
        val pages = PdfLayout.paginate(
            items = PdfLayout.flatten(MarkdownLite.parse(words)),
            title = null,
            contentWidthPt = 483f,
            pageHeightPt = 300f, // página corta para forzar varios saltos
            marginPt = 56f,
            measure = fakeMeasure,
        )
        assertTrue(pages.size > 1)
        pages.flatten().forEach { line ->
            assertTrue(line.y <= 300f - 56f + 0.01f)
            assertTrue(line.text.length < 200)
        }
    }

    @Test
    fun `pdf layout puts the title first and indents bullets`() {
        val pages = PdfLayout.paginate(
            items = PdfLayout.flatten(MarkdownLite.parse("- primero\n- segundo")),
            title = "Mi informe",
            contentWidthPt = 483f,
            pageHeightPt = 842f,
            marginPt = 56f,
            measure = fakeMeasure,
        )
        val firstPage = pages.first()
        assertEquals("Mi informe", firstPage.first().text)
        assertTrue(firstPage.first().bold)
        // El ajuste de línea colapsa espacios: la viñeta empieza con "•".
        assertTrue(firstPage.any { it.text.startsWith("•") && it.text.contains("primero") && it.indent > 0f })
    }

    @Test
    fun `pdf layout splits very long single words`() {
        val pages = PdfLayout.paginate(
            items = PdfLayout.flatten(MarkdownLite.parse("https://ejemplo.com/" + "a".repeat(300))),
            title = null,
            contentWidthPt = 200f,
            pageHeightPt = 842f,
            marginPt = 56f,
            measure = fakeMeasure,
        )
        val lines = pages.flatten()
        assertTrue(lines.size > 1)
        lines.forEach { line -> assertTrue(line.text.length <= 80) }
    }

    // --- Runner de programas ---

    @Test
    fun `js program runs and captures console output`() = runBlocking {
        val ws = workspace()
        val file = ws.writeText("hola.js", "console.log('hola', 1 + 2, true);").getOrThrow()
        val result = PcRunner.run(file, ws)
        assertEquals(0, result.exitCode)
        assertFalse(result.timedOut)
        assertTrue(result.output.contains("hola 3 true"))
    }

    @Test
    fun `js file bridge reads and writes inside the workspace`() = runBlocking {
        val ws = workspace()
        val file = ws.writeText(
            "puente.js",
            """
            writeFile("salida.txt", "desde javascript");
            var contenido = readFile("salida.txt");
            console.log("contenido:", contenido);
            console.log("faltan:", readFile("no-existe.txt"));
            """.trimIndent(),
        ).getOrThrow()
        val result = PcRunner.run(file, ws)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("contenido: desde javascript"))
        assertTrue(result.output.contains("[error]"))
        assertEquals("desde javascript", ws.readText("salida.txt").getOrThrow().first)
    }

    @Test
    fun `js sandbox blocks java io and runtime access`() = runBlocking {
        val ws = workspace()
        val file = ws.writeText("evil.js", "var x = new java.io.File('/etc');").getOrThrow()
        val result = PcRunner.run(file, ws)
        assertEquals(1, result.exitCode)
        assertTrue(result.output.contains("[error]"))

        val file2 = ws.writeText("evil2.js", "java.lang.Runtime.getRuntime().exec('id');").getOrThrow()
        val result2 = PcRunner.run(file2, ws)
        assertEquals(1, result2.exitCode)
    }

    @Test
    fun `js runtime errors are reported with exit code 1`() = runBlocking {
        val ws = workspace()
        val file = ws.writeText("roto.js", "var y = funcionInexistente();").getOrThrow()
        val result = PcRunner.run(file, ws)
        assertEquals(1, result.exitCode)
        assertTrue(result.output.contains("[error]"))
        assertTrue(result.output.contains("funcionInexistente"))
    }

    @Test
    fun `js programs that exceed the timeout are cancelled`() = runBlocking {
        val ws = workspace()
        val file = ws.writeText("lento.js", "sleep(3000); console.log('nunca');").getOrThrow()
        val result = PcRunner.run(file, ws, timeoutMs = 400L)
        assertTrue(result.timedOut)
        assertTrue(result.output.contains("tardó más"))
        assertFalse(result.output.contains("nunca"))
    }

    @Test
    fun `only js and sh files can run`() = runBlocking {
        val ws = workspace()
        val file = ws.writeText("nota.txt", "solo texto").getOrThrow()
        val result = PcRunner.run(file, ws)
        assertEquals(-1, result.exitCode)
        assertTrue(result.output.contains("Solo se ejecutan"))
        assertFalse(PcRunner.isRunnable("nota.txt"))
        assertTrue(PcRunner.isRunnable("programa.js"))
        assertTrue(PcRunner.isRunnable("script.SH"))
    }

    @Test
    fun `shell scripts run with sh when available`() {
        val shAvailable = runCatching {
            ProcessBuilder("sh", "-c", "exit 0").redirectErrorStream(true).start().waitFor()
        }.isSuccess
        Assume.assumeTrue("sh no disponible en esta máquina", shAvailable)
        val ws = workspace()
        val file = ws.writeText("saludo.sh", "echo hola_desde_sh\nexit 0").getOrThrow()
        val result = runBlocking { PcRunner.run(file, ws) }
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("hola_desde_sh"))
    }

    // --- Sentinel y utilidades ---

    @Test
    fun `pc tools follow the sentinel risk policy`() {
        fun args(vararg pairs: Pair<String, String>) =
            pairs.toMap().mapValues { JsonPrimitive(it.value) }

        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("pc_run", args("path" to "x.js")))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("pc_doc", args("format" to "docx")))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("pc_open", emptyMap()))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("pc_file", args("action" to "list")))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("pc_file", args("action" to "read", "path" to "a.txt")))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("pc_file", args("action" to "write", "path" to "a.txt", "content" to "x")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("pc_file", args("action" to "delete", "path" to "a.txt")))
        // Los permisos se ligan a tool:acción.
        assertEquals("pc_file:delete", RiskGate.grantKey("pc_file", args("action" to "delete")))
    }

    @Test
    fun `helpers format sizes and sanitize document names`() {
        assertEquals("512 B", humanSize(512))
        assertEquals("2.0 KB", humanSize(2048))
        assertEquals("5.0 MB", humanSize(5 * 1024 * 1024))

        assertEquals("informe.docx", sanitizeDocName("informe", "docx"))
        assertEquals("passwd.pdf", sanitizeDocName("../../etc/passwd", "pdf"))
        assertEquals("documento.docx", sanitizeDocName("   ", "docx"))
        assertEquals("a_b_.docx", sanitizeDocName("a<b>.docx", "docx"))
    }

    private fun ZipFile.getDocument(name: String): java.io.BufferedReader =
        getEntry(name)?.let { entry -> getInputStream(entry).bufferedReader(Charsets.UTF_8) }
            ?: throw IllegalArgumentException("Entrada ausente: $name")
}