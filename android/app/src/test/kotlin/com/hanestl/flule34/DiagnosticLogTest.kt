package com.hanestl.flule34

import java.io.ByteArrayOutputStream
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticLogTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = Instant.parse("2026-11-01T20:00:00Z")
    private fun DiagnosticLog.text() = ByteArrayOutputStream().also { export(it) }.toString("UTF-8")

    @Test fun statusIsRestrictedToHttpErrors() {
        val log = DiagnosticLog(temp.root, { now })
        log.record(DiagnosticEvent.HTTP_FAILURE, 503)
        log.record(DiagnosticEvent.NETWORK_FAILURE, 404)
        log.record(DiagnosticEvent.HTTP_FAILURE, 123456)
        val text = log.text()
        assertTrue(text.contains("HTTP_FAILURE 503"))
        assertFalse(text.contains("404"))
        assertFalse(text.contains("123456"))
    }

    @Test fun sevenCalendarDaysAndSelectiveClear() {
        val other = temp.newFile("unrelated.txt")
        val log = DiagnosticLog(temp.root, { now })
        log.record(DiagnosticEvent.START)
        now = now.plusSeconds(6 * 86400L)
        assertTrue(log.size() > 0)
        now = now.plusSeconds(86400L)
        assertEquals(0L, log.size())
        log.record(DiagnosticEvent.START)
        log.clear()
        assertEquals("", log.text())
        assertTrue(other.exists())
    }

    @Test fun limitsRotateFilesAndKeepLatestEvents() {
        val log = DiagnosticLog(temp.root, { now }, fileLimit = 48L, totalLimit = 96L)
        repeat(10) { log.record(DiagnosticEvent.HTTP_FAILURE, 400 + it) }
        assertTrue(temp.root.listFiles()!!.all { it.length() <= 48 })
        assertTrue(log.size() in 1..96L)
        assertTrue(log.text().contains("409"))
        assertFalse(log.text().contains("400"))
    }
}
