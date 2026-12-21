package com.example

import com.example.audio.GeminiVoiceSynthesizer
import com.example.audio.SpeechController
import com.example.audio.SystemVoiceDescriptor
import com.example.audio.TtsCategory
import com.example.audio.TtsPolicyContext
import com.example.audio.TtsVoicePolicy
import com.example.capabilities.background.Proactivity
import com.example.capabilities.swarm.SwarmProximity
import com.example.data.GeminiRestClient
import com.example.domain.VoiceOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceAndAudioTest {

    @Test
    fun `parseSampleRateFromMime extracts sample rate cleanly`() {
        assertEquals(24_000, GeminiVoiceSynthesizer.parseSampleRateFromMime("audio/L16;codec=pcm;rate=24000"))
        assertEquals(16_000, GeminiVoiceSynthesizer.parseSampleRateFromMime("audio/pcm; rate=16000"))
        assertNull(GeminiVoiceSynthesizer.parseSampleRateFromMime("audio/wav"))
    }

    @Test
    fun `isEncodedNonPcmMime distinguishes compressed audio from PCM and WAV`() {
        assertTrue(GeminiVoiceSynthesizer.isEncodedNonPcmMime("audio/mpeg"))
        assertTrue(GeminiVoiceSynthesizer.isEncodedNonPcmMime("audio/mp3"))
        assertTrue(GeminiVoiceSynthesizer.isEncodedNonPcmMime("audio/ogg"))
        assertFalse(GeminiVoiceSynthesizer.isEncodedNonPcmMime("audio/L16;codec=pcm;rate=24000"))
        assertFalse(GeminiVoiceSynthesizer.isEncodedNonPcmMime("audio/wav"))
    }

    @Test
    fun `parseWavHeader finds data offset even with extra LIST metadata chunk`() {
        val buf = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(56)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(22050)
        buf.putInt(44100)
        buf.putShort(2)
        buf.putShort(16)
        // Extra 12-byte chunk ("LIST" + size 4 + 4 bytes data)
        buf.put("LIST".toByteArray())
        buf.putInt(4)
        buf.putInt(0)
        // "data" chunk header
        buf.put("data".toByteArray())
        buf.putInt(8)
        val header = GeminiVoiceSynthesizer.parseWavHeader(buf.array())
        assertNotNull(header)
        assertEquals(22050, header!!.sampleRateHz)
        assertEquals(1, header.channels)
        assertEquals(16, header.bitsPerSample)
        assertEquals(56, header.dataOffset)
    }

    @Test
    fun `pickBestSystemVoiceName selects regional match when available and distributes voices distinctly`() {
        val installed = listOf(
            SystemVoiceDescriptor("es-es-x-eea-local", "es-ES", isNetwork = false, isInstalled = true),
            SystemVoiceDescriptor("es-es-x-eef-local", "es-ES", isNetwork = false, isInstalled = true),
            SystemVoiceDescriptor("es-us-x-sfb-local", "es-US", isNetwork = false, isInstalled = true),
            SystemVoiceDescriptor("es-mx-x-mxa-local", "es-MX", isNetwork = false, isInstalled = true),
            SystemVoiceDescriptor("en-us-x-sfg-local", "en-US", isNetwork = false, isInstalled = true),
        )

        val pickedDalia = SpeechController.pickBestSystemVoiceName(installed, VoiceOption.DALIA)
        assertEquals("es-mx-x-mxa-local", pickedDalia)

        val pickedCatalina = SpeechController.pickBestSystemVoiceName(installed, VoiceOption.CATALINA)
        val pickedElena = SpeechController.pickBestSystemVoiceName(installed, VoiceOption.ELENA)
        val pickedElvira = SpeechController.pickBestSystemVoiceName(installed, VoiceOption.ELVIRA)

        assertNotNull(pickedCatalina)
        assertNotNull(pickedElena)
        assertEquals("es-es-x-eea-local", pickedCatalina) // slot 0 in fallback Spanish pool
        assertNotEquals(pickedCatalina, pickedElena)
        assertTrue(pickedElvira!!.startsWith("es-es-"))
    }

    @Test
    fun `buildTtsAttemptChain starts with active 3_8 flash tts and falls back cleanly`() {
        val chain = GeminiVoiceSynthesizer.buildTtsAttemptChain()
        assertTrue(chain.size >= 4)
        assertEquals(GeminiVoiceSynthesizer.PRIMARY_TTS_MODEL, chain.first().modelName)
        assertEquals("gemini-3.8-flash-tts", chain.first().modelName)
        assertTrue(chain.any { it.modelName == GeminiVoiceSynthesizer.FALLBACK_TTS_MODEL })
        assertTrue(chain.any { !it.useLanguageCode && !it.useStyleMetadata })
        assertEquals(GeminiVoiceSynthesizer.LEGACY_TTS_MODEL, chain.last().modelName)
    }

    @Test
    fun `shouldRetryTtsMessage retries unavailable and transient errors but not auth failures`() {
        assertTrue(GeminiVoiceSynthesizer.shouldRetryTtsMessage("HTTP 404 model not found"))
        assertTrue(GeminiVoiceSynthesizer.shouldRetryTtsMessage("This model is deprecated and sunset"))
        assertTrue(GeminiVoiceSynthesizer.shouldRetryTtsMessage("503 Service Unavailable"))
        assertTrue(GeminiVoiceSynthesizer.shouldRetryTtsMessage("400 Invalid argument speechMetadata"))
        assertFalse(GeminiVoiceSynthesizer.shouldRetryTtsMessage("401 Unauthorized"))
        assertFalse(GeminiVoiceSynthesizer.shouldRetryTtsMessage("403 Forbidden"))
        assertFalse(GeminiVoiceSynthesizer.shouldRetryTtsMessage("App Check token is invalid"))
    }

    @Test
    fun `extractPcmPayload strips trailing WAV metadata chunks so they are never played as static`() {
        val pcmData = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        val trailingNoise = "C2PA_FAKE_TRAILING_METADATA_NOISE_12345678".toByteArray()
        val totalChunkSize = 4 + 24 + 8 + pcmData.size + 8 + trailingNoise.size
        val buf = ByteBuffer.allocate(8 + totalChunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(totalChunkSize)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(24000)
        buf.putInt(48000)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(pcmData.size)
        buf.put(pcmData)
        // Trailing non-audio chunk after "data"
        buf.put("JUNK".toByteArray())
        buf.putInt(trailingNoise.size)
        buf.put(trailingNoise)

        val extracted = GeminiVoiceSynthesizer.extractPcmPayload(buf.array(), "audio/wav")
        assertEquals(24000, extracted.sampleRateHz)
        assertEquals(1, extracted.channelCount)
        assertEquals(pcmData.size, extracted.pcm.size)
        assertTrue(pcmData.contentEquals(extracted.pcm))
    }

    @Test
    fun `applyEdgeFade tapers start and end samples to zero and survives tiny buffers`() {
        val buf = ByteBuffer.allocate(400).order(ByteOrder.LITTLE_ENDIAN)
        repeat(200) { buf.putShort(10_000) }
        val pcm = buf.array()
        GeminiVoiceSynthesizer.applyEdgeFade(pcm, pcm.size, sampleRateHz = 24_000, channelCount = 1)
        val out = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, out.getShort(0).toInt())
        assertEquals(0, out.getShort(pcm.size - 2).toInt())
        assertEquals(10_000, out.getShort(200).toInt())

        // Tiny buffer (< 8 frames) must not throw
        val tiny = ByteArray(4) { 0x10 }
        GeminiVoiceSynthesizer.applyEdgeFade(tiny, tiny.size, sampleRateHz = 24_000, channelCount = 1)
    }

    @Test
    fun `buildTtsPayload keeps transcript verbatim and puts style inside speechMetadata`() {
        val client = GeminiRestClient()
        val withStyle = client.buildTtsPayload(
            text = "Hola, ¿cómo estás?",
            voiceName = "Aoede",
            stylePrompt = "warm, cheerful female Latin American Spanish voice",
            languageCode = "es-US",
        )
        val partWithStyle = withStyle.getJSONArray("contents")
            .getJSONObject(0)
            .getJSONArray("parts")
            .getJSONObject(0)
        assertEquals("Hola, ¿cómo estás?", partWithStyle.getString("text"))
        assertFalse(partWithStyle.getString("text").contains("Read aloud", ignoreCase = true))
        assertEquals(
            "warm, cheerful female Latin American Spanish voice",
            partWithStyle.getJSONObject("speechMetadata").getString("style"),
        )

        val withoutStyle = client.buildTtsPayload(
            text = "Hola",
            voiceName = "Aoede",
            stylePrompt = null,
            languageCode = null,
        )
        val partWithoutStyle = withoutStyle.getJSONArray("contents")
            .getJSONObject(0)
            .getJSONArray("parts")
            .getJSONObject(0)
        assertEquals("Hola", partWithoutStyle.getString("text"))
        assertFalse(partWithoutStyle.has("speechMetadata"))
    }

    @Test
    fun `tts voice policy speaks for user replies and critical notifications while respecting silent mode`() {
        assertTrue(
            TtsVoicePolicy.shouldSpeak(TtsPolicyContext(category = TtsCategory.USER_DIRECT_REPLY)),
        )
        assertFalse(
            TtsVoicePolicy.shouldSpeak(
                TtsPolicyContext(category = TtsCategory.USER_DIRECT_REPLY, voiceSilentMode = true),
            ),
        )
        assertFalse(
            TtsVoicePolicy.shouldSpeak(
                TtsPolicyContext(category = TtsCategory.USER_NOTIFICATION, voiceSilentMode = true),
            ),
        )
        assertFalse(
            TtsVoicePolicy.shouldSpeak(
                TtsPolicyContext(category = TtsCategory.SYSTEM_ALERT, voiceSilentMode = true),
            ),
        )
        // Notificaciones críticas sí hablan incluso en modo silencioso u horas de silencio
        assertTrue(
            TtsVoicePolicy.shouldSpeak(
                TtsPolicyContext(
                    category = TtsCategory.CRITICAL_USER_NOTIFICATION,
                    voiceSilentMode = true,
                    inQuietHours = true,
                    proactiveLevel = Proactivity.OFF,
                ),
            ),
        )
    }

    @Test
    fun `tts voice policy silences MUR-MUR dialogue by default and when device is in hand, pocket, or user foreground`() {
        val baseSwarm = TtsPolicyContext(
            category = TtsCategory.SWARM_DIALOGUE,
            swarmReadPeerAloud = true,
            peerProximity = SwarmProximity.NEAR,
            appInForeground = true,
            userForegroundActive = false,
            deviceInUseOrPocket = false,
            voiceSilentMode = false,
        )
        assertTrue(TtsVoicePolicy.shouldSpeak(baseSwarm))
        // Por defecto sin autorización explícita NO habla
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(swarmReadPeerAloud = false)))
        // Lejos (>1m) o desconocido NO habla
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(peerProximity = SwarmProximity.FAR)))
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(peerProximity = SwarmProximity.UNKNOWN)))
        // Dispositivo en mano/en uso/en bolsillo NO habla
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(deviceInUseOrPocket = true)))
        // Usuario interactuando con MUR NO habla
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(userForegroundActive = true)))
        // App en segundo plano NO habla
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(appInForeground = false)))
        // Modo silencioso NO habla
        assertFalse(TtsVoicePolicy.shouldSpeak(baseSwarm.copy(voiceSilentMode = true)))
    }
}

