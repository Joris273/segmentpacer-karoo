package io.hammerhead.rollingpower.data

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
 * Alle Methoden sind synchronisiert: Es schreiben der Tick-Thread und gelegentlich
 * Binder-Threads. Fehler werden bewusst verschluckt — ein Protokoll darf nie die Ursache
 * eines Absturzes sein.
 */
class DiagnosticsLog(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    /** Eigene Namen erlauben eine zweite Datei, etwa das Sekundenprotokoll des Testmodus. */
    private val fileName: String = FILE_NAME,
    private val previousName: String = PREVIOUS_NAME
) {
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.GERMANY)
    private val lock = Any()

    private val current: File get() = File(directory, fileName)
    private val previous: File get() = File(directory, previousName)

    /** Ältere Datei zuerst — so liest sich das Protokoll durchgehend von vorn nach hinten. */
    fun files(): List<File> = listOf(previous, current).filter { it.isFile }

    fun append(level: String, tag: String?, message: String) {
        synchronized(lock) {
            try {
                if (!directory.isDirectory && !directory.mkdirs()) return
                val file = current
                if (file.length() > maxBytes) rotate(file)
                file.appendText(
                    "${stamp.format(Date())} $level ${tag ?: "Pacing"}: $message\n"
                )
            } catch (e: Exception) {
                // Bewusst still: Ein fehlgeschlagenes Protokoll darf die Fahrt nicht stören.
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            runCatching { current.delete() }
            runCatching { previous.delete() }
        }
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

        /** Je Datei; bei rund 300 Byte je Sekunde reicht das für mehrere Stunden. */
        const val TRACE_MAX_BYTES = 2L * 1024L * 1024L

        fun inFilesDir(filesDir: File?): DiagnosticsLog? =
            filesDir?.let { DiagnosticsLog(File(it, DIR_NAME)) }

        fun traceInFilesDir(filesDir: File?): DiagnosticsLog? =
            filesDir?.let {
                DiagnosticsLog(
                    File(it, DIR_NAME),
                    maxBytes = TRACE_MAX_BYTES,
                    fileName = TRACE_FILE_NAME,
                    previousName = TRACE_PREVIOUS_NAME
                )
            }
    }
}
