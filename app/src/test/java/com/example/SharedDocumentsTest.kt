package com.example

import com.example.capabilities.documents.DocumentAccessEngine
import com.example.capabilities.documents.DocumentAccessPolicy
import com.example.capabilities.documents.DocumentAccessRule
import com.example.capabilities.documents.DocumentAnalyzer
import com.example.capabilities.documents.DocumentTextExtractor
import com.example.capabilities.documents.PendingSharedDocument
import com.example.notifications.NotificationActionKind
import com.example.notifications.NotificationBridgeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SharedDocumentsTest {

    private fun makeDoc(
        name: String = "factura.pdf",
        mime: String = "application/pdf",
        sourceApp: String = "Gmail",
        sourcePkg: String = "com.google.android.gm",
        senderHint: String = "",
        subjectHint: String = "",
    ) = PendingSharedDocument(
        id = "doc_test",
        uriString = "content://com.google.android.gm.attachments/1",
        displayName = name,
        mimeType = mime,
        sizeBytes = 2048L,
        sourceApp = sourceApp,
        sourcePackage = sourcePkg,
        senderHint = senderHint,
        subjectHint = subjectHint,
    )

    @Test
    fun `deny rule for sender B overrides allow rule for Gmail`() {
        val rules = listOf(
            DocumentAccessRule(id = "r1", target = "Gmail", policy = DocumentAccessPolicy.ALLOW_ALWAYS),
            DocumentAccessRule(id = "r2", target = "Ana", policy = DocumentAccessPolicy.ALLOW_ALWAYS),
            DocumentAccessRule(id = "r3", target = "Carlos", policy = DocumentAccessPolicy.DENY_ALWAYS),
        )

        val fromAna = DocumentAccessEngine.evaluate(makeDoc(senderHint = "Ana"), rules)
        assertEquals(DocumentAccessPolicy.ALLOW_ALWAYS, fromAna.policy)

        val fromCarlos = DocumentAccessEngine.evaluate(makeDoc(senderHint = "Carlos"), rules)
        assertEquals(DocumentAccessPolicy.DENY_ALWAYS, fromCarlos.policy)
        assertEquals("r3", fromCarlos.matchedRule?.id)

        val unknownInGmail = DocumentAccessEngine.evaluate(makeDoc(senderHint = "Desconocido"), rules)
        assertEquals(DocumentAccessPolicy.ALLOW_ALWAYS, unknownInGmail.policy)
    }

    @Test
    fun `ignored notification target also blocks shared document`() {
        val doc = makeDoc(senderHint = "B", subjectHint = "Contrato urgente")
        val eval = DocumentAccessEngine.evaluate(
            doc = doc,
            rules = listOf(DocumentAccessRule(id = "r1", target = "Gmail", policy = DocumentAccessPolicy.ALLOW_ALWAYS)),
            ignoredNotificationTargets = listOf("B"),
        )
        assertEquals(DocumentAccessPolicy.DENY_ALWAYS, eval.policy)
    }

    @Test
    fun `default policy asks first when no rule matches`() {
        val eval = DocumentAccessEngine.evaluate(
            doc = makeDoc(senderHint = "Nuevo Contacto"),
            rules = emptyList(),
        )
        assertEquals(DocumentAccessPolicy.ASK_FIRST, eval.policy)
    }

    @Test
    fun `classifies dual A allow and B deny command in Spanish`() {
        val intents = DocumentAccessEngine.classifyCommand(
            "puedes leer correos y adjuntos de Ana pero no de Carlos",
        )
        assertEquals(2, intents.size)
        assertEquals(
            DocumentAccessEngine.DocumentCommandIntent.SetPolicy("ana", DocumentAccessPolicy.ALLOW_ALWAYS),
            intents[0],
        )
        assertEquals(
            DocumentAccessEngine.DocumentCommandIntent.SetPolicy("carlos", DocumentAccessPolicy.DENY_ALWAYS),
            intents[1],
        )
    }

    @Test
    fun `classifies deny allow remove and quick pending replies`() {
        assertEquals(
            listOf(DocumentAccessEngine.DocumentCommandIntent.SetPolicy("luis", DocumentAccessPolicy.DENY_ALWAYS)),
            DocumentAccessEngine.classifyCommand("no leas documentos de Luis"),
        )
        assertEquals(
            listOf(DocumentAccessEngine.DocumentCommandIntent.SetPolicy("rrhh", DocumentAccessPolicy.ALLOW_ALWAYS)),
            DocumentAccessEngine.classifyCommand("lee siempre los adjuntos de RRHH"),
        )
        assertEquals(
            listOf(DocumentAccessEngine.DocumentCommandIntent.RemoveRule("carlos")),
            DocumentAccessEngine.classifyCommand("vuelve a preguntar para documentos de Carlos"),
        )
        assertEquals(
            listOf(DocumentAccessEngine.DocumentCommandIntent.DenyPending(always = false)),
            DocumentAccessEngine.classifyCommand("no lo abras", activePendingTarget = "Carlos"),
        )
        assertEquals(
            listOf(DocumentAccessEngine.DocumentCommandIntent.DenyPending(always = true)),
            DocumentAccessEngine.classifyCommand("nunca de este origen", activePendingTarget = "Carlos"),
        )
        assertEquals(
            listOf(DocumentAccessEngine.DocumentCommandIntent.ApprovePending(always = true)),
            DocumentAccessEngine.classifyCommand("sí siempre", activePendingTarget = "Ana"),
        )
    }

    @Test
    fun `extracts text from minimal docx pptx xlsx and html`() {
        val docxBytes = buildZip(
            "word/document.xml" to "<w:document><w:body><w:p><w:r><w:t>Hola &amp; mundo</w:t></w:r></w:p><w:p><w:r><w:t>Punto clave 1</w:t></w:r></w:p></w:body></w:document>",
        )
        val docxText = DocumentTextExtractor.extractDocxText(docxBytes)
        assertTrue(docxText.contains("Hola & mundo"))
        assertTrue(docxText.contains("Punto clave 1"))

        val pptxBytes = buildZip(
            "ppt/slides/slide2.xml" to "<p:sld><a:p><a:r><a:t>Conclusiones</a:t></a:r></a:p></p:sld>",
            "ppt/slides/slide1.xml" to "<p:sld><a:p><a:r><a:t>Portada</a:t></a:r></a:p></p:sld>",
        )
        val pptxText = DocumentTextExtractor.extractPptxText(pptxBytes)
        assertTrue(pptxText.indexOf("Portada") < pptxText.indexOf("Conclusiones"))

        val xlsxBytes = buildZip(
            "xl/sharedStrings.xml" to "<sst><si><t>Producto</t></si><si><t>Precio</t></si></sst>",
            "xl/worksheets/sheet1.xml" to "<worksheet><sheetData><row><c t=\"s\"><v>0</v></c><c t=\"s\"><v>1</v></c></row><row><c t=\"inlineStr\"><is><t>Cafe</t></is></c><c><v>4500</v></c></row></sheetData></worksheet>",
        )
        val xlsxText = DocumentTextExtractor.extractXlsxText(xlsxBytes)
        assertTrue(xlsxText.contains("Producto | Precio"))
        assertTrue(xlsxText.contains("Cafe | 4500"))

        val htmlText = DocumentTextExtractor.stripHtml("<html><script>alert(1)</script><body><h1>Resumen</h1><p>Detalle importante.</p></body></html>")
        assertFalse(htmlText.contains("alert(1)"))
        assertTrue(htmlText.contains("Resumen"))
        assertTrue(htmlText.contains("Detalle importante."))
    }

    @Test
    fun `detects PDF header and binary files`() {
        assertTrue(DocumentTextExtractor.looksLikePdf("%PDF-1.7\n".toByteArray()))
        assertFalse(DocumentTextExtractor.looksLikePdf("Hola mundo".toByteArray()))
        assertTrue(DocumentTextExtractor.looksLikeBinary(byteArrayOf(0, 1, 0, 2, 0, 3)))
        assertFalse(DocumentTextExtractor.looksLikeBinary("Texto limpio".toByteArray()))
    }

    @Test
    fun `parses analyzer JSON even when wrapped in markdown fences`() {
        val raw = """
            ```json
            {
              "summary": "Es una factura de servicios de marzo.",
              "key_points": ["Vence el 30 de marzo", "Incluye recargo por mora"],
              "dates_and_numbers": ["$45.990", "30/03/2026"],
              "suggested_next_step": "Agendar el pago antes del vencimiento."
            }
            ```
        """.trimIndent()
        val record = DocumentAnalyzer.parseRecord(makeDoc(name = "luz_marzo.pdf", senderHint = "Enel"), raw)
        assertEquals("Es una factura de servicios de marzo.", record.summary)
        assertEquals(2, record.keyPoints.size)
        assertEquals(2, record.datesAndNumbers.size)
        assertTrue(record.toMarkdownPresentation().contains("## Puntos importantes"))
        assertTrue(record.toBriefSpeech().contains("luz_marzo.pdf"))
    }

    @Test
    fun `notification bridge suggests SHARE_DOCUMENT when message mentions attachment`() {
        assertTrue(DocumentAccessEngine.notificationMentionsAttachment("Te envié el contrato adjunto en PDF"))
        assertTrue(DocumentAccessEngine.notificationMentionsAttachment("Adjunto factura_marzo.xlsx"))
        val suggestions = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "Gmail",
            isWhatsApp = false,
            sender = "Ana",
            content = "Revisa el documento adjunto reporte.pdf",
            urls = emptyList(),
            canReply = false,
            packageName = "com.google.android.gm",
        )
        assertTrue(suggestions.any { it.kind == NotificationActionKind.SHARE_DOCUMENT })
    }

    @Test
    fun `parses analyzer JSON even when surrounded by extra explanation text`() {
        val raw = """
            Aquí tienes el análisis:
            {
              "summary": "Contrato de arriendo estándar.",
              "key_points": ["Duración de 12 meses"],
              "dates_and_numbers": [],
              "suggested_next_step": ""
            }
            Espero que te sirva.
        """.trimIndent()
        val record = DocumentAnalyzer.parseRecord(makeDoc(name = "contrato.pdf"), raw)
        assertEquals("Contrato de arriendo estándar.", record.summary)
        assertEquals(listOf("Duración de 12 meses"), record.keyPoints)
        assertTrue(record.datesAndNumbers.isEmpty())
        assertEquals("", record.suggestedNextStep)
    }

    @Test
    fun `keeps inline PDF size bounded and fails cleanly when no AI provider is configured on JVM`() = kotlinx.coroutines.test.runTest {
        assertTrue(DocumentTextExtractor.MAX_INLINE_PDF_BYTES <= 2_500_000)
        val result = DocumentAnalyzer.analyze(
            doc = makeDoc(name = "nota.txt", mime = "text/plain"),
            payload = com.example.capabilities.documents.ExtractedDocumentPayload.Text("Contenido de prueba"),
        )
        assertTrue(result.isFailure)
    }

    private fun buildZip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
