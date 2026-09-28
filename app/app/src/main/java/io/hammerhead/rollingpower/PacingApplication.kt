package io.hammerhead.rollingpower

import android.app.Application
import android.util.Log
import io.hammerhead.rollingpower.data.DiagnosticsLog
import timber.log.Timber

/**
 * In v1 fehlte diese Klasse — es gab kein `Timber.plant()`, wodurch sämtliche
 * `Timber.d/w/e`-Aufrufe der App **und** die SDK-internen Logs von karoo-ext stille
 * No-Ops waren. Damit gab es aus dem Feld null Diagnose.
 */
class PacingApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
            return
        }
        Timber.plant(ReleaseTree())
        // Fahrtprotokoll als Datei, siehe DiagnosticsLog: Der Ringpuffer des Karoo hält im
        // Fahrbetrieb nur Minuten, die Datei überlebt auch einen Neustart des Geräts.
        DiagnosticsLog.inFilesDir(getExternalFilesDir(null))?.let { Timber.plant(FileTree(it)) }
    }
}

/**
 * Im Release nur noch Warnungen und Fehler.
 *
 * Ganz ohne Logging wäre ein Problem unterwegs nicht mehr nachvollziehbar — und genau das
 * war der Mangel in v1. Die gesprächigen `d`- und `i`-Meldungen des Sekundentakts gehören
 * aber nicht in den Dauerbetrieb, deshalb fallen sie hier weg, bevor sie irgendeine
 * Formatierung kosten.
 */
private class ReleaseTree : Timber.Tree() {
    override fun isLoggable(tag: String?, priority: Int): Boolean =
        priority >= Log.WARN

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        Log.println(priority, tag ?: "Pacing", message)
        t?.let { Log.println(priority, tag ?: "Pacing", Log.getStackTraceString(it)) }
    }
}

/**
 * Schreibt ins Fahrtprotokoll — bewusst **ab INFO**, also mehr als im `logcat`.
 *
 * Die Datei ist der Rekorder für den Feldtest: Routenposition, Segmentwechsel und
 * Erinnerungen sollen darin stehen, ohne dass das Gerätelog im Alltag zugeschrieben wird.
 */
private class FileTree(private val log: DiagnosticsLog) : Timber.Tree() {
    override fun isLoggable(tag: String?, priority: Int): Boolean =
        priority >= Log.INFO

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        val level = when (priority) {
            Log.INFO -> "I"
            Log.WARN -> "W"
            Log.ERROR -> "E"
            else -> "A"
        }
        log.append(level, tag, message)
        t?.let { log.append(level, tag, Log.getStackTraceString(it)) }
    }
}
