package com.example

import com.example.capabilities.models.ModelRegistryJson
import com.example.capabilities.models.ModelCapabilities
import com.example.capabilities.models.RegisteredModel
import com.example.capabilities.models.extractCodeBlock
import com.example.capabilities.models.buildCodingHarness
import com.example.capabilities.models.imageHeuristic
import com.example.capabilities.models.isModelGone
import com.example.capabilities.models.parseProbeScore
import com.example.capabilities.models.providerLabel
import com.example.capabilities.pc.PcRunResult
import com.example.capabilities.pc.formatRun
import com.example.capabilities.pc.remoteInterpreterHint
import com.example.capabilities.pc.remoteScriptCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de la agencia multi-modelo y la ejecución remota de scripts:
 * extracción de código, calificación de pruebas, heurísticas, detección de
 * 404, serialización del registro y comandos SSH de scripts.
 */
class ModelAgentTest {

    // --- Extracción y calificación de código ---

    @Test
    fun `code is extracted from markdown fences or plain text`() {
        val fenced = extractCodeBlock("Claro aquí tienes:\n```javascript\nfunction suma(a, b) { return a + b; }\n```\nEspero sirva.")
        assertEquals("function suma(a, b) { return a + b; }", fenced)
        val plain = extractCodeBlock("const suma = (a, b) => a + b;")
        assertEquals("const suma = (a, b) => a + b;", plain)
        assertNull(extractCodeBlock("Lo siento, no puedo hacer eso."))
        assertNull(extractCodeBlock(""))
    }

    @Test
    fun `coding harness wraps the generated code with three deterministic tests`() {
        val harness = buildCodingHarness("function suma(a, b) { return a + b; }")
        assertTrue(harness.startsWith("function suma"))
        assertTrue(harness.contains("suma(2, 3)"))
        assertTrue(harness.contains("suma(-1, 1)"))
        assertTrue(harness.contains("suma(0, 0)"))
        assertTrue(harness.contains("T1"))
        assertTrue(harness.contains("T2"))
        assertTrue(harness.contains("T3"))
    }

    @Test
    fun `probe score maps passed tests to 0-10`() {
        assertEquals(10, parseProbeScore("T1 5\nT2 0\nT3 0"))
        assertEquals(6, parseProbeScore("T1 5\nT2 ERR\nT3 0"))
        assertEquals(3, parseProbeScore("T1 5\nT2 ERR\nT3 ERR"))
        assertEquals(0, parseProbeScore("T1 ERR\nT2 ERR\nT3 ERR"))
        assertEquals(0, parseProbeScore(""))
        assertEquals(0, parseProbeScore("basura sin formato"))
        // Un 5 mal calculado cuenta como fallo.
        assertEquals(6, parseProbeScore("T1 5\nT2 99\nT3 0"))
    }

    @Test
    fun `image heuristic detects generators by name only`() {
        assertTrue(imageHeuristic("black-forest-labs/flux-dev"))
        assertTrue(imageHeuristic("imagen-3.0-generate"))
        assertTrue(imageHeuristic("stable-diffusion-xl"))
        assertFalse(imageHeuristic("meta-llama/Llama-3.3-70B"))
        assertFalse(imageHeuristic("gpt-4o"))
        assertFalse(imageHeuristic("Qwen/Qwen2.5-Coder-32B"))
    }

    @Test
    fun `model removal only triggers on 404-style errors`() {
        assertTrue(isModelGone("Endpoint no encontrado (404). Revisa que la URL termine en /v1."))
        assertTrue(isModelGone("The model `meta/llama` does not exist."))
        assertTrue(isModelGone("model_not_found: el modelo fue retirado"))
        assertFalse(isModelGone("Límite de peticiones excedido (429)"))
        assertFalse(isModelGone("API Key inválida o no autorizada (401)"))
        assertFalse(isModelGone("Error HTTP 500 al generar respuesta"))
    }

    @Test
    fun `provider label comes from the base url host`() {
        assertEquals("integrate.api.nvidia.com", providerLabel("https://integrate.api.nvidia.com/v1"))
        assertEquals("openrouter.ai", providerLabel("openrouter.ai/v1"))
        assertEquals("sin-esquema", providerLabel("https://sin-esquema"))
        // Una URL irrecuperable se usa tal cual como etiqueta.
        assertEquals("no-es-una-url", providerLabel("no-es-una-url"))
    }

    // --- Registro persistente ---

    @Test
    fun `registry json roundtrips and tolerates garbage`() {
        val models = listOf(
            RegisteredModel(
                id = "nvidia::meta/llama-3.3-70b",
                provider = "integrate.api.nvidia.com",
                baseUrl = "https://integrate.api.nvidia.com/v1",
                model = "meta/llama-3.3-70b",
                capabilities = ModelCapabilities(text = true, coding = true, codingScore = 10),
                classified = true,
                uses = 3,
            ),
            RegisteredModel(id = "p::otro", provider = "p", baseUrl = "https://p/v1", model = "otro"),
        )
        val encoded = ModelRegistryJson.encode(models)
        assertEquals(models, ModelRegistryJson.decode(encoded))
        assertEquals(emptyList<RegisteredModel>(), ModelRegistryJson.decode(""))
        assertEquals(emptyList<RegisteredModel>(), ModelRegistryJson.decode("{roto"))
        // Los modelos nuevos nacen sin clasificar.
        assertFalse(ModelRegistryJson.decode(encoded)[1].classified)
    }

    @Test
    fun `model ids are namespaced by provider`() {
        assertEquals("nvidia::meta/llama", ModelRegistryJson.idFor("nvidia", "meta/llama"))
    }

    // --- Ejecución remota de scripts ---

    @Test
    fun `remote script commands pick the right interpreter`() {
        assertTrue(remoteScriptCommand("py", "QUJD").contains("python3"))
        assertTrue(remoteScriptCommand("sh", "QUJD").contains("sh "))
        assertTrue(remoteScriptCommand("js", "QUJD").contains("node"))
        assertEquals("", remoteScriptCommand("exe", "QUJD"))
        // El script viaja en base64 entre comillas simples: sin problemas de escaping.
        val command = remoteScriptCommand("py", "aG9sYQ==")
        assertTrue(command.contains("'aG9sYQ=='"))
        assertTrue(command.contains("base64 -d"))
        assertTrue(command.contains("mktemp"))
        assertTrue(command.contains("rm -f"))
    }

    @Test
    fun `missing interpreter hints are actionable`() {
        assertTrue(remoteInterpreterHint("js", "sh: node: not found").contains("nodejs-lts"))
        assertTrue(remoteInterpreterHint("py", "sh: python3: not found").contains("pkg install python"))
        assertTrue(remoteInterpreterHint("py", "sh: base64: not found").contains("coreutils"))
        assertEquals("", remoteInterpreterHint("py", "Traceback: error de lógica"))
        assertEquals("", remoteInterpreterHint("js", "todo salió bien"))
    }

    @Test
    fun `run results format with exit codes and timeouts`() {
        assertEquals("(sin salida)", formatRun(PcRunResult(0, "", false)))
        assertEquals("hola\n[código de salida: 2]", formatRun(PcRunResult(2, "hola", false)))
        assertTrue(formatRun(PcRunResult(-1, "parcial", true)).contains("cancelado por tiempo"))
        assertEquals("ok", formatRun(PcRunResult(0, "ok", false)))
    }
}