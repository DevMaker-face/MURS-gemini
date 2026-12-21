package com.example

import com.example.capabilities.shell.MurShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del shell (Fase 3.9): rechazo de patrones destructivos y limpieza
 * del entorno heredado.
 */
class MurShellTest {

    @Test
    fun `benign commands are allowed`() {
        assertNull(MurShell.blockedReason("ls -la"))
        assertNull(MurShell.blockedReason("echo hola"))
        assertNull(MurShell.blockedReason("df -h /data"))
        assertNull(MurShell.blockedReason("getprop ro.build.version.release"))
    }

    @Test
    fun `destructive patterns are blocked`() {
        assertNotNull(MurShell.blockedReason("rm -rf /"))
        assertNotNull(MurShell.blockedReason("rm -fr / "))
        assertNotNull(MurShell.blockedReason("mkfs.ext4 /dev/block/sda"))
        assertNotNull(MurShell.blockedReason("dd if=/dev/zero of=/dev/block/mmcblk0"))
        assertNotNull(MurShell.blockedReason("shutdown -h now"))
        assertNotNull(MurShell.blockedReason("reboot"))
        assertNotNull(MurShell.blockedReason(":(){ :|:& };:"))
        assertNotNull(MurShell.blockedReason("chmod -R 777 /"))
        assertNotNull(MurShell.blockedReason("chown -R nobody /"))
        assertNotNull(MurShell.blockedReason("echo hola > /dev/sda"))
        assertNotNull(MurShell.blockedReason("pm clear --user all"))
    }

    @Test
    fun `empty command is blocked`() {
        assertEquals("Comando vacío.", MurShell.blockedReason("   "))
    }

    @Test
    fun `rm inside the app directory is not blocked`() {
        // Solo se bloquea rm sobre la raíz, no borrados normales.
        assertNull(MurShell.blockedReason("rm -rf /data/data/com.example/cache/tmp"))
    }

    @Test
    fun `credentials are scrubbed from the child environment`() {
        val env = mapOf(
            "PATH" to "/system/bin",
            "HOME" to "/data",
            "OPENAI_API_KEY" to "sk-test",
            "GITHUB_TOKEN" to "ghp_test",
            "AWS_SECRET_ACCESS_KEY" to "aws",
            "MY_PASSWORD" to "hola",
            "LANG" to "es_CL.UTF-8",
        )
        val clean = MurShell.sanitizeEnvironment(env)
        assertEquals(setOf("PATH", "HOME", "LANG"), clean.keys)
    }

    @Test
    fun `blocked reason explains what was rejected`() {
        val reason = MurShell.blockedReason("rm -rf /")
        assertTrue(reason!!.contains("raíz"))
    }
}
