package com.example

import com.example.capabilities.background.Cadence
import com.example.capabilities.background.Delivery
import com.example.capabilities.background.DeliveryOutbox
import com.example.capabilities.background.Routine
import com.example.capabilities.background.RoutineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Pruebas del sistema de rutinas (Fases 3.6/3.7): gramática de cadencia,
 * persistencia, vencimiento y outbox durable at-least-once.
 */
class RoutinesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = RoutineStore(java.io.File(tmp.root, "routines.json"))

    private fun outbox() = DeliveryOutbox(java.io.File(tmp.root, "outbox.json"))

    private fun epoch(now: LocalDateTime): Long =
        now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    // --- Cadencia ---

    @Test
    fun `parses the four cadences`() {
        assertEquals(Cadence.Daily(LocalTime.of(8, 0)), Cadence.parse("daily 08:00"))
        assertEquals(Cadence.Weekdays(LocalTime.of(7, 30)), Cadence.parse("weekdays 07:30"))
        assertEquals(Cadence.Weekly(DayOfWeek.MONDAY, LocalTime.of(9, 0)), Cadence.parse("weekly mon 09:00"))
        assertEquals(Cadence.Monthly(1, LocalTime.of(9, 0)), Cadence.parse("monthly 1 09:00"))
    }

    @Test
    fun `rejects garbage cadences`() {
        assertNull(Cadence.parse("cada rato"))
        assertNull(Cadence.parse("daily 25:00"))
        assertNull(Cadence.parse("weekly xyz 09:00"))
        assertNull(Cadence.parse(""))
    }

    @Test
    fun `daily next run is today or tomorrow`() {
        val before = LocalDateTime.of(2026, 3, 10, 7, 0)
        val after = LocalDateTime.of(2026, 3, 10, 9, 0)
        val daily = Cadence.Daily(LocalTime.of(8, 0))
        assertEquals(LocalDateTime.of(2026, 3, 10, 8, 0), daily.nextAfter(before))
        assertEquals(LocalDateTime.of(2026, 3, 11, 8, 0), daily.nextAfter(after))
    }

    @Test
    fun `weekdays skips the weekend`() {
        val weekdays = Cadence.Weekdays(LocalTime.of(7, 30))
        // Sábado 2026-03-14 → lunes 2026-03-16
        val saturday = LocalDateTime.of(2026, 3, 14, 10, 0)
        assertEquals(LocalDateTime.of(2026, 3, 16, 7, 30), weekdays.nextAfter(saturday))
        // Viernes por la mañana → ese mismo viernes
        val fridayMorning = LocalDateTime.of(2026, 3, 13, 6, 0)
        assertEquals(LocalDateTime.of(2026, 3, 13, 7, 30), weekdays.nextAfter(fridayMorning))
    }

    @Test
    fun `weekly jumps to the next matching day`() {
        val weekly = Cadence.Weekly(DayOfWeek.MONDAY, LocalTime.of(9, 0))
        val mondayMorning = LocalDateTime.of(2026, 3, 9, 8, 0) // lunes
        assertEquals(LocalDateTime.of(2026, 3, 9, 9, 0), weekly.nextAfter(mondayMorning))
        val mondayAfter = LocalDateTime.of(2026, 3, 9, 10, 0) // ya pasó hoy
        assertEquals(LocalDateTime.of(2026, 3, 16, 9, 0), weekly.nextAfter(mondayAfter))
    }

    @Test
    fun `monthly clamps to the month length`() {
        val monthly = Cadence.Monthly(31, LocalTime.of(9, 0))
        val now = LocalDateTime.of(2026, 4, 1, 10, 0) // abril tiene 30 días
        val next = monthly.nextAfter(now)
        // Se ajusta al último día del mes en vez de saltarse abril.
        assertEquals(30, next.dayOfMonth)
        assertEquals(4, next.monthValue)
        // Ya pasado el 30, pasa a mayo.
        val later = monthly.nextAfter(LocalDateTime.of(2026, 4, 30, 10, 0))
        assertEquals(5, later.monthValue)
    }

    @Test
    fun `describe is readable spanish`() {
        assertTrue(Cadence.Daily(LocalTime.of(8, 0)).describeEs().contains("08:00"))
        assertTrue(Cadence.Weekdays(LocalTime.of(7, 30)).describeEs().contains("lunes a viernes"))
        assertTrue(Cadence.Monthly(1, LocalTime.of(9, 0)).describeEs().contains("mes"))
    }

    // --- Store ---

    @Test
    fun `create validates cadence and instruction`() {
        val store = store()
        assertTrue(store.create("x", "cada rato", "hacer algo").isFailure)
        assertTrue(store.create("  ", "daily 08:00", "hacer algo").isFailure)
        assertTrue(store.create("ok", "daily 08:00", "  ").isFailure)
        val ok = store.create("Brief", "daily 08:00", "prepara el brief")
        assertTrue(ok.isSuccess)
        assertTrue(ok.getOrThrow().nextRunMs > System.currentTimeMillis())
    }

    @Test
    fun `due returns only overdue enabled routines`() {
        val store = store()
        val past = store.create("vencida", "daily 08:00", "hacer algo").getOrThrow()
        store.save(listOf(past.copy(nextRunMs = System.currentTimeMillis() - 60_000)))
        store.create("futura", "daily 08:00", "hacer algo")

        val now = LocalDateTime.now()
        val due = store.due(now)
        assertEquals(1, due.size)
        assertEquals("vencida", due.first().name)
    }

    @Test
    fun `remove and findByName work`() {
        val store = store()
        val routine = store.create("para borrar", "weekly fri 18:00", "revisar semana").getOrThrow()
        assertNotNull(store.findByName("para borrar"))
        store.remove(routine.id)
        assertNull(store.findByName("para borrar"))
        assertTrue(store.read().isEmpty())
    }

    @Test
    fun `nextRunFor advances after the current occurrence`() {
        val store = store()
        val routine = Routine(
            id = "r1",
            name = "diaria",
            cadence = "daily 08:00",
            instruction = "x",
            nextRunMs = epoch(LocalDateTime.of(2026, 3, 10, 8, 0)),
        )
        val next = store.nextRunFor(routine, LocalDateTime.of(2026, 3, 10, 9, 0))
        assertEquals(epoch(LocalDateTime.of(2026, 3, 11, 8, 0)), next)
    }

    // --- Outbox durable ---

    @Test
    fun `ensurePending never duplicates the same occurrence`() {
        val outbox = outbox()
        val first = outbox.ensurePending("r1", 1_000L)
        val second = outbox.ensurePending("r1", 1_000L)
        assertEquals(first.id, second.id)
        assertEquals(1, outbox.read().size)
    }

    @Test
    fun `undelivered lists pending and markDelivered clears it`() {
        val outbox = outbox()
        val a = outbox.ensurePending("r1", 1_000L)
        val b = outbox.ensurePending("r2", 2_000L)
        assertEquals(2, outbox.undelivered().size)

        outbox.markDelivered(a.id)
        val pending = outbox.undelivered()
        assertEquals(1, pending.size)
        assertEquals(b.id, pending.first().id)
    }

    @Test
    fun `attempts are counted for retries`() {
        val outbox = outbox()
        val delivery = outbox.ensurePending("r1", 1_000L)
        outbox.markAttempt(delivery.id)
        outbox.markAttempt(delivery.id)
        val stored = outbox.read().first { it.id == delivery.id }
        assertEquals(2, stored.attempts)
        assertEquals(Delivery.STATUS_PENDING, stored.status)
    }

    @Test
    fun `new pending delivery is written before being enqueued`() {
        // Simula el orden at-least-once: primero el disco, después el trabajo.
        val outbox = outbox()
        val routine = Routine(id = "r9", name = "n", cadence = "daily 08:00", instruction = "i", nextRunMs = 5_000L)
        val delivery = outbox.ensurePending(routine.id, routine.nextRunMs)
        assertTrue(outbox.undelivered().any { it.id == delivery.id })
        assertFalse(outbox.read().any { it.status == Delivery.STATUS_DELIVERED })
    }
}
