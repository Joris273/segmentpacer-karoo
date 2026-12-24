package io.hammerhead.rollingpower.data

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fahrtprotokoll als Datei — der Ringpuffer des Karoo reicht dafür nicht.
 *
 * Am Gerät gemessen: `logcat` hält im Fahrbetrieb selbst mit 4 MB nur rund 14 Minuten; von
 * einer Runde blieb ausgerechnet der Anfang nicht erhalten. Außerdem fällt die vergrößerte
 * Puffereinstellung bei jedem Neustart des Geräts wieder weg. Diese Datei liegt im
 * App-Ordner, übersteht Neustarts und lässt sich mit dem Windows-Tool abholen.
 *
 * Geschrieben wird eine Zeile pro Ereignis, wenige Kilobyte je Fahrt. Wird die Datei zu
 * groß, wandert sie auf `.1` und es beginnt eine neue — so bleibt der Platzbedarf gedeckelt
 * und die jüngste Fahrt immer vollständig.
 *
 * Audit H4: Im Produktivbetrieb (`async = true`) entkoppelt eine begrenzte Warteschlange samt
 * eigenem Hintergrund-Schreiber und gepuffertem [BufferedWriter] die Datei-I/O vollständig vom
 * Tick- und Binder-Thread. Warnungen/Fehler (`W`, `E`, `A`) werden sofort geflusht, normale
 * Zeilen gebündelt alle paar Sekunden. Fehler werden bewusst verschluckt — ein Protokoll darf
 * nie die Ursache eines Absturzes sein.
 */
class DiagnosticsLog(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    /** Eigene Namen erlauben eine zweite Datei, etwa das Sekundenprotokoll des Testmodus. */
    private val fileName: String = FILE_NAME,
    private val previousName: String = PREVIOUS_NAME,
    private val async: Boolean = false,
    private val flushIntervalMillis: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE
) {
    private sealed interface Command {
        data class Line(val text: String, val urgent: Boolean) : Command
        data class Flush(val latch: CountDownLatch) : Command
        data class Clear(val latch: CountDownLatch) : Command
        data class Close(val latch: CountDownLatch) : Command
    }

    private val stamp = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.GERMANY)
    }
    private val lock = Any()
    private val closed = AtomicBoolean(false)

    private var writer: BufferedWriter? = null
    private var currentBytes: Long = 0L
    private var dirty: Boolean = false
    private var lastFlushMillis: Long = 0L

    private val queue: LinkedBlockingQueue<Command>? =
        if (async) LinkedBlockingQueue(maxQueueSize.coerceAtLeast(1)) else null

    private val worker: Thread? = if (async) {
        Thread({ runWriterLoop() }, "pacing-log-$fileName").apply {
            isDaemon = true
            start()
        }
    } else {
        null
    }

    private val current: File get() = File(directory, fileName)
    private val previous: File get() = File(directory, previousName)

    /** Ältere Datei zuerst — so liest sich das Protokoll durchgehend von vorn nach hinten. */
    fun files(): List<File> {
        if (async) flush()
        return listOf(previous, current).filter { it.isFile }
    }

    fun append(level: String, tag: String?, message: String) {
        if (closed.get()) return
        val formatted = "${stamp.get()!!.format(Date())} $level ${tag ?: "Pacing"}: $message\n"
        val urgent = level == "W" || level == "E" || level == "A"
        val q = queue
        if (q != null) {
            val cmd = Command.Line(formatted, urgent)
            if (!q.offer(cmd)) {
                // Warteschlange voll (z. B. langsamer Flash): ältesten nicht-kritischen Eintrag
                // verwerfen, niemals den Aufrufer blockieren.
                q.poll()
                q.offer(cmd)
            }
            return
        }
        synchronized(lock) {
            writeLineLocked(formatted, flushNow = true)
        }
    }

    /** Schreibt ausstehende gepufferte Zeilen vollständig auf den Datenträger. */
    fun flush(timeoutMillis: Long = DEFAULT_BARRIER_TIMEOUT_MS) {
        val q = queue
        if (q != null) {
            if (closed.get() || worker?.isAlive != true) return
            val latch = CountDownLatch(1)
            if (!enqueueBarrier(q, Command.Flush(latch))) return
            runCatching { latch.await(timeoutMillis, TimeUnit.MILLISECONDS) }
            return
        }
        synchronized(lock) { flushWriterLocked() }
    }

    fun clear() {
        val q = queue
        if (q != null) {
            if (closed.get() || worker?.isAlive != true) {
                synchronized(lock) { deleteFilesLocked() }
                return
            }
            val latch = CountDownLatch(1)
            q.clear()
            if (enqueueBarrier(q, Command.Clear(latch))) {
                runCatching { latch.await(DEFAULT_BARRIER_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            }
            return
        }
        synchronized(lock) { deleteFilesLocked() }
    }

    /** Flusht ausstehende Einträge und beendet den Hintergrund-Schreiber sauber. */
    fun close(timeoutMillis: Long = DEFAULT_BARRIER_TIMEOUT_MS) {
        if (!closed.compareAndSet(false, true)) return
        val q = queue
        if (q != null) {
            if (worker?.isAlive == true) {
                val latch = CountDownLatch(1)
                if (enqueueBarrier(q, Command.Close(latch))) {
                    runCatching { latch.await(timeoutMillis, TimeUnit.MILLISECONDS) }
                }
            }
            return
        }
        synchronized(lock) { closeWriterLocked() }
    }

    private fun enqueueBarrier(q: LinkedBlockingQueue<Command>, cmd: Command): Boolean {
        while (!q.offer(cmd)) {
            val dropped = q.poll()
            if (dropped is Command.Flush) dropped.latch.countDown()
            if (dropped is Command.Clear) dropped.latch.countDown()
            if (dropped is Command.Close) dropped.latch.countDown()
            if (worker?.isAlive != true) return false
        }
        return true
    }

    private fun runWriterLoop() {
        val q = queue ?: return
        val pollMs = flushIntervalMillis.coerceAtLeast(100L)
        while (true) {
            try {
                val cmd = q.poll(pollMs, TimeUnit.MILLISECONDS)
                if (cmd == null) {
                    synchronized(lock) {
                        if (dirty) flushWriterLocked()
                    }
                    continue
                }
                when (cmd) {
                    is Command.Line -> synchronized(lock) {
                        val now = System.currentTimeMillis()
                        val due = cmd.urgent || now - lastFlushMillis >= flushIntervalMillis
                        writeLineLocked(cmd.text, flushNow = due)
                    }
                    is Command.Flush -> {
                        synchronized(lock) { flushWriterLocked() }
                        cmd.latch.countDown()
                    }
                    is Command.Clear -> {
                        synchronized(lock) { deleteFilesLocked() }
                        cmd.latch.countDown()
                    }
                    is Command.Close -> {
                        synchronized(lock) { closeWriterLocked() }
                        cmd.latch.countDown()
                        return
                    }
                }
            } catch (_: InterruptedException) {
                synchronized(lock) { closeWriterLocked() }
                return
            } catch (_: Exception) {
                // Bewusst still: Ein fehlgeschlagenes Protokoll darf die Fahrt nicht stören.
            }
        }
    }

    private fun writeLineLocked(formatted: String, flushNow: Boolean) {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            val file = current
            if (writer == null) {
                currentBytes = if (file.isFile) file.length() else 0L
            }
            if (currentBytes > maxBytes) {
                closeWriterLocked()
                rotate(file)
                currentBytes = 0L
            }
            val out = ensureWriterLocked(file) ?: return
            out.write(formatted)
            currentBytes += formatted.toByteArray(Charsets.UTF_8).size
            dirty = true
            if (flushNow) {
                flushWriterLocked()
            }
        } catch (_: Exception) {
            closeWriterLocked()
        }
    }

    private fun ensureWriterLocked(file: File): BufferedWriter? {
        writer?.let { return it }
        return try {
            val w = BufferedWriter(FileWriter(file, true), WRITER_BUFFER_BYTES)
            writer = w
            w
        } catch (_: Exception) {
            null
        }
    }

    private fun flushWriterLocked() {
        try {
            writer?.flush()
            dirty = false
            lastFlushMillis = System.currentTimeMillis()
        } catch (_: Exception) {
            closeWriterLocked()
        }
    }

    private fun closeWriterLocked() {
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Exception) {
            // Bewusst still
        } finally {
            writer = null
            dirty = false
        }
    }

    private fun deleteFilesLocked() {
        closeWriterLocked()
        runCatching { current.delete() }
        runCatching { previous.delete() }
        currentBytes = 0L
    }

    private fun rotate(file: File) {
        val backup = previous
        if (backup.exists()) backup.delete()
        if (!file.renameTo(backup)) file.delete()
    }

    companion object {
        const val DIR_NAME = "logs"
        const val FILE_NAME = "pacing.log"
        const val PREVIOUS_NAME = "pacing.1.log"

        /** Je Datei; zwei Dateien ergeben rund ein halbes MB und viele Fahrten Historie. */
        const val DEFAULT_MAX_BYTES = 256L * 1024L

        /** Sekundenprotokoll des Testmodus — getrennt, damit es das Fahrtprotokoll nicht verdrängt. */
        const val TRACE_FILE_NAME = "diagnostics.log"
        const val TRACE_PREVIOUS_NAME = "diagnostics.1.log"

        /**
         * Je Datei. Bei rund 380 Byte je Sekunde sind das knapp sechs Stunden, mit der
         * Vorgängerdatei also fast zwölf — ein ganzes Rennen. 2 MB (bis 1.0) verloren ab der
         * dritten Stunde den Anfang.
         */
        const val TRACE_MAX_BYTES = 8L * 1024L * 1024L

        const val DEFAULT_FLUSH_INTERVAL_MS = 5_000L
        const val DEFAULT_MAX_QUEUE_SIZE = 512
        private const val DEFAULT_BARRIER_TIMEOUT_MS = 2_000L
        private const val WRITER_BUFFER_BYTES = 8 * 1024

        fun inFilesDir(filesDir: File?): DiagnosticsLog? =
            filesDir?.let { DiagnosticsLog(File(it, DIR_NAME), async = true) }

        fun traceInFilesDir(filesDir: File?): DiagnosticsLog? =
            filesDir?.let {
                DiagnosticsLog(
                    File(it, DIR_NAME),
                    maxBytes = TRACE_MAX_BYTES,
                    fileName = TRACE_FILE_NAME,
                    previousName = TRACE_PREVIOUS_NAME,
                    async = true
                )
            }
    }
}
