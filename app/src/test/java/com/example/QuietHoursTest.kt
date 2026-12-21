package com.example

import com.example.capabilities.background.Delivery
import com.example.capabilities.background.DeliveryOutbox
import com.example.capabilities.background.Proactivity
import com.example.capabilities.background.QuietHours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalTime

/**
 * Pruebas de horas de silencio, dial de proactividad y supresión del outbox.
 */
class QuietHoursTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun time(h: Int, m: Int = 0): LocalTime = LocalTime.of(h, m)

    @Test
    fun `normal range is quiet between start and end`() {
        val start = time(8)
        val end = time(22)
        assertTrue(QuietHours.isQuiet(time(12), start, end))
        assertFalse(QuietHours.isQuiet(time(23), start, end))
        assertFalse(QuietHours.isQuiet(time(6), start, end))
    }

    @Test
    fun `start is inclusive and end is exclusive`() {
        val start = time(22)
        val end = time(6)
        assertTrue(QuietHours.isQuiet(time(22), start, end))
        assertFalse(QuietHours.isQuiet(time(6), start, end))
    }

    @Test
    fun `range crossing midnight covers the night`() {
        val start = time(22)
        val end = time(8)
        assertTrue(QuietHours.isQuiet(time(23), start, end))
        assertTrue(QuietHours.isQuiet(time(3), start, end))
        assertTrue(QuietHours.isQuiet(time(7, 59), start, end))
        assertFalse(QuietHours.isQuiet(time(12), start, end))
        assertFalse(QuietHours.isQuiet(time(8), start, end))
    }

    @Test
    fun `equals start and end means never quiet`() {
        val t = time(10)
        assertFalse(QuietHours.isQuiet(time(12), t, t))
    }

    @Test
    fun `parseTime accepts HH mm format and rejects garbage`() {
        assertEquals(time(8, 30), QuietHours.parseTime("08:30"))
        assertEquals(time(22), QuietHours.parseTime("22:00"))
        assertNull(QuietHours.parseTime(""))
        assertNull(QuietHours.parseTime(null))
        assertNull(QuietHours.parseTime("25:00"))
        assertNull(QuietHours.parseTime("hola"))
    }

    @Test
    fun `proactivity dial pauses only on off`() {
        assertTrue(Proactivity.isPaused(Proactivity.OFF))
        assertFalse(Proactivity.isPaused(Proactivity.LOW))
        assertFalse(Proactivity.isPaused(Proactivity.DEFAULT))
        assertFalse(Proactivity.isPaused(Proactivity.HIGH))
        assertEquals("Normal", Proactivity.label(Proactivity.DEFAULT))
        assertEquals("Silencio total", Proactivity.label(Proactivity.OFF))
    }

    @Test
    fun `suppressed delivery is kept but never replayed`() {
        val outbox = DeliveryOutbox(java.io.File(tmp.root, "outbox.json"))
        val pending = outbox.ensurePending("r1", 1_000L)
        val suppressed = outbox.ensurePending("r2", 2_000L)
        assertEquals(2, outbox.undelivered().size)

        outbox.markSuppressed(suppressed.id)
        val stillPending = outbox.undelivered()
        assertEquals(1, stillPending.size)
        assertEquals(pending.id, stillPending.first().id)

        val record = outbox.read().first { it.id == suppressed.id }
        assertEquals(Delivery.STATUS_SUPPRESSED, record.status)
    }
}
