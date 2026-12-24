package io.hammerhead.rollingpower

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.os.Build
import android.util.Log
import io.hammerhead.rollingpower.data.DiagnosticsLog
import io.hammerhead.rollingpower.data.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In v1 fehlte diese Klasse — es gab kein `Timber.plant()`, wodurch sämtliche
 * `Timber.d/w/e`-Aufrufe der App **und** die SDK-internen Logs von karoo-ext stille
 * No-Ops waren. Damit gab es aus dem Feld null Diagnose.
 */
class PacingApplication : Application() {

    /**
     * Audit M4: App-weiter IO-Scope für das Plan-Zurückschreiben (`writeBack`), damit ein
     * sofortiges `finish()` der Settings-Activity das Schreiben auf den Datenträger nicht
     * über `lifecycleScope` abbricht.
     */
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        SettingsManager.getInstance(this).rememberInitialMode()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
            return
        }
        Timber.plant(ReleaseTree())
        // Fahrtprotokoll als Datei, siehe DiagnosticsLog: Der Ringpuffer des Karoo hält im
        // Fahrbetrieb nur Minuten, die Datei überlebt auch einen Neustart des Geräts.
        DiagnosticsLog.inFilesDir(getExternalFilesDir(null))?.let { log ->
            Timber.plant(FileTree(log))
            logCrashes(log)
        }
        logPreviousExit()
    }

    /**
     * Schreibt einen Absturz noch ins Fahrtprotokoll, bevor der Prozess endet. Das Systemprotokoll
     * des Karoo reicht nur Minuten zurück — zu Hause wäre die Ursache sonst nicht mehr zu finden.
     */
    private fun logCrashes(log: DiagnosticsLog) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                log.append("A", "Absturz", "Thread ${thread.name}\n${Log.getStackTraceString(error)}")
                log.flush(CRASH_FLUSH_TIMEOUT_MS)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Hält fest, woran der letzte Prozess endete — auch wenn das System ihn beendet hat. */
    private fun logPreviousExit() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val last = getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessExitReasons(packageName, 0, 1)
                ?.firstOrNull() ?: return
            val reason = when (last.reason) {
                ApplicationExitInfo.REASON_CRASH -> "Absturz"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "Absturz (nativ)"
                ApplicationExitInfo.REASON_ANR -> "keine Antwort (ANR)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Speichermangel"
                ApplicationExitInfo.REASON_USER_REQUESTED -> "vom Nutzer oder durch Update beendet"
                ApplicationExitInfo.REASON_SIGNALED -> "vom System beendet (Signal ${last.status})"
                else -> "Grund ${last.reason}"
            }
            val at = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.GERMANY).format(Date(last.timestamp))
            Timber.i("App gestartet (%s). Letztes Ende: %s am %s", BuildConfig.VERSION_NAME, reason, at)
        }.onFailure { Timber.w(it, "Letztes Prozessende nicht lesbar") }
    }

    private companion object {
        const val CRASH_FLUSH_TIMEOUT_MS = 1_500L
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
