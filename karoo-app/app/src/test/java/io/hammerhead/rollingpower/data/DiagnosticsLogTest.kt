package io.hammerhead.rollingpower.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Hintergrund: Nach der ersten Testrunde fehlte der Anfang der Fahrt — der Ringpuffer des
 * Karoo hielt im Fahrbetrieb nur rund 14 Minuten. Diese Datei muss eine ganze Fahrt tragen.
 */
class DiagnosticsLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dir: File by lazy { File(tmp.root, "logs") }

    @Test
    fun `legt den Ordner an und schreibt eine Zeile je Ereignis`() {
        val log = DiagnosticsLog(dir)
        log.append("I", "Pacing", "Route: 1,000km")
        log.append("W", "Pacing", "Verpflegung NORMAL bei 3,0 km")

        val lines = File(dir, DiagnosticsLog.FILE_NAME).readLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith("I Pacing: Route: 1,000km"))
        assertTrue(lines[1].contains("Verpflegung"))
        // Zeitstempel vorn, damit sich die Zeilen der Fahrt zuordnen lassen.
        assertTrue(lines[0].startsWith("20"))
    }

    @Test
    fun `ohne Tag steht trotzdem eine Kennung in der Zeile`() {
        DiagnosticsLog(dir).append("I", null, "ohne Tag")
        assertTrue(File(dir, DiagnosticsLog.FILE_NAME).readText().contains("Pacing: ohne Tag"))
    }

    @Test
    fun `bei Ueberlaenge wandert die Datei zur Seite statt zu wachsen`() {
        val log = DiagnosticsLog(dir, maxBytes = 200)
        repeat(20) { log.append("I", "Pacing", "Zeile $it mit etwas Text zum Fuellen") }

        val current = File(dir, DiagnosticsLog.FILE_NAME)
        val previous = File(dir, DiagnosticsLog.PREVIOUS_NAME)
        assertTrue(previous.isFile)
        // Die jüngste Zeile steht immer in der aktuellen Datei …
        assertTrue(current.readText().contains("Zeile 19"))
        // … die zur Seite gelegte trägt ältere Zeilen.
        val ältesteImAktuellen = Regex("Zeile (\\d+)").find(current.readText())!!.groupValues[1].toInt()
        val jüngsteImVorigen = Regex("Zeile (\\d+)")
            .findAll(previous.readText()).last().groupValues[1].toInt()
        assertTrue(jüngsteImVorigen < ältesteImAktuellen)
        // Der Platzbedarf bleibt gedeckelt — alles davor fällt bewusst weg.
        assertTrue(current.length() + previous.length() < 1000)
    }

    @Test
    fun `nur zwei Dateien, aelteste zuerst`() {
        val log = DiagnosticsLog(dir, maxBytes = 100)
        repeat(60) { log.append("I", "Pacing", "Zeile $it") }

        assertEquals(2, dir.listFiles()!!.size)
        val files = log.files()
        assertEquals(DiagnosticsLog.PREVIOUS_NAME, files[0].name)
        assertEquals(DiagnosticsLog.FILE_NAME, files[1].name)
    }

    @Test
    fun `ohne Datei gibt es nichts zu holen`() {
        assertTrue(DiagnosticsLog(dir).files().isEmpty())
    }

    @Test
    fun `clear raeumt beide Dateien weg`() {
        val log = DiagnosticsLog(dir, maxBytes = 100)
        repeat(30) { log.append("I", "Pacing", "Zeile $it") }
        log.clear()
        assertTrue(log.files().isEmpty())
    }

    @Test
    fun `das Testmodus-Protokoll hat eigene Dateien und laesst das Fahrtprotokoll unberuehrt`() {
        val pacing = DiagnosticsLog(dir)
        val trace = DiagnosticsLog.traceInFilesDir(tmp.root)!!
        pacing.append("I", "Pacing", "Ereignis")
        repeat(3) { trace.append("T", "Trace", "ride=R p=200 wJ=18000") }
        trace.flush()

        assertEquals(1, File(dir, DiagnosticsLog.FILE_NAME).readLines().size)
        assertEquals(3, File(dir, DiagnosticsLog.TRACE_FILE_NAME).readLines().size)
        assertEquals(listOf(DiagnosticsLog.TRACE_FILE_NAME), trace.files().map { it.name })
        trace.close()
    }

    @Test
    fun `das Testmodus-Protokoll rotiert unter eigenem Namen`() {
        val trace = DiagnosticsLog(
            dir,
            maxBytes = 100,
            fileName = DiagnosticsLog.TRACE_FILE_NAME,
            previousName = DiagnosticsLog.TRACE_PREVIOUS_NAME
        )
        repeat(30) { trace.append("T", "Trace", "Zeile $it") }
        assertEquals(
            listOf(DiagnosticsLog.TRACE_PREVIOUS_NAME, DiagnosticsLog.TRACE_FILE_NAME),
            trace.files().map { it.name }
        )
        assertFalse(File(dir, DiagnosticsLog.FILE_NAME).exists())
    }

    @Test
    fun `ein nicht anlegbarer Ordner stuerzt nicht ab`() {
        // Protokollieren darf nie die Ursache eines Absturzes sein: Hier steht schon eine
        // Datei dort, wo der Ordner hin soll.
        val blocked = File(tmp.root, "blockiert")
        blocked.writeText("keine Ordner hier")
        val log = DiagnosticsLog(File(blocked, "logs"))
        log.append("I", "Pacing", "egal")
        assertTrue(log.files().isEmpty())
        assertFalse(blocked.isDirectory)
    }

    @Test
    fun `asynchroner Modus schreibt, rotiert und flusht deterministisch`() {
        val log = DiagnosticsLog(
            directory = dir,
            maxBytes = 150,
            async = true,
            flushIntervalMillis = 10_000L
        )
        repeat(30) { log.append("I", "Pacing", "AsyncZeile $it mit etwas Text") }
        log.append("W", "Pacing", "Warnung wird sofort geflusht")
        log.flush()

        val files = log.files()
        assertEquals(listOf(DiagnosticsLog.PREVIOUS_NAME, DiagnosticsLog.FILE_NAME), files.map { it.name })
        assertTrue(File(dir, DiagnosticsLog.FILE_NAME).readText().contains("Warnung wird sofort geflusht"))
        log.close()
    }

    @Test
    fun `asynchroner Modus blockiert auch bei voller Warteschlange nicht`() {
        val log = DiagnosticsLog(
            directory = dir,
            async = true,
            maxQueueSize = 4,
            flushIntervalMillis = 5_000L
        )
        repeat(100) { log.append("I", "Pacing", "Burst $it") }
        log.close()
        assertTrue(File(dir, DiagnosticsLog.FILE_NAME).isFile)
    }
}
