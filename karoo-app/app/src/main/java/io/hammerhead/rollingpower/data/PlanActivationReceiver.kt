package io.hammerhead.rollingpower.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.hammerhead.rollingpower.pacing.SegmentValidator
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors

/**
 * Schnittstelle für das Windows-Tool — ohne dass am Karoo nachgetippt werden muss.
 *
 * **Plan aktivieren** (ein frisch übertragener Plan wird sofort aktiv):
 * ```
 * adb shell am broadcast \
 *     -n de.segmentpacer.karoo/io.hammerhead.rollingpower.data.PlanActivationReceiver \
 *     -a de.segmentpacer.karoo.ACTIVATE_PLAN --es planId <id>
 * ```
 *
 * **Aktiven Stand auslesen:** Die aktive Konfiguration liegt in den SharedPreferences, und
 * die sind in der Release-Version per adb nicht lesbar (`run-as` ist gesperrt). Diese
 * Action schreibt deshalb ein Abbild nach `getExternalFilesDir(null)/active.json` im
 * gewohnten Planformat, das das Tool anschließend per `adb pull` holt:
 * ```
 * adb shell am broadcast \
 *     -n de.segmentpacer.karoo/io.hammerhead.rollingpower.data.PlanActivationReceiver \
 *     -a de.segmentpacer.karoo.EXPORT_ACTIVE
 * ```
 * Die Komponente nennt die Kennung der App (`de.segmentpacer.karoo`) und die volle
 * Klasse — die Kotlin-Pakete heißen weiterhin `io.hammerhead.rollingpower`.
 * Antwort `OK: <planId>`, wenn der Stand zu einem Plan der Bibliothek gehört, sonst
 * `OK: ` mit leerer Id.
 *
 * Der Receiver ist `exported`, damit adb ihn erreicht. Das bedeutet: Jede App auf dem Gerät
 * könnte die Pacing-Konfiguration umstellen oder lesen. Auf einem Karoo, auf dem
 * ausschließlich kuratierte Anwendungen laufen, ist das vertretbar — der Receiver kann nur
 * Pläne aktivieren, die bereits in der Bibliothek liegen, und das Abbild enthält nichts
 * außer Zielwatt und Erinnerungseinstellungen.
 *
 * Das Ergebnis wird über `resultData` zurückgegeben, damit das Tool Erfolg oder Fehlschlag
 * erkennt, statt blind zu hoffen.
 *
 * Audit H4: Datei-I/O läuft über `goAsync()` auf einem Hintergrund-Thread statt auf dem
 * Main-Thread, damit selbst langsamer Speicher keinen ANR auslöst.
 */
class PlanActivationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_ACTIVATE_PLAN && action != ACTION_EXPORT_ACTIVE) return

        val app = context.applicationContext
        val ordered = isOrderedBroadcast
        val pendingResult = goAsync()
        ioExecutor.execute {
            try {
                val message = when (action) {
                    ACTION_ACTIVATE_PLAN -> activate(app, intent)
                    ACTION_EXPORT_ACTIVE -> exportActive(app)
                    else -> return@execute
                }
                if (ordered) pendingResult.resultData = message
                Timber.i("Plan-Schnittstelle: %s", message)
            } catch (e: Exception) {
                val msg = "FEHLER: ${e.message ?: "unbekannter Fehler"}"
                if (ordered) pendingResult.resultData = msg
                Timber.e(e, "Plan-Schnittstelle fehlgeschlagen")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun activate(app: Context, intent: Intent): String {
        val planId = intent.getStringExtra(EXTRA_PLAN_ID)
        if (planId.isNullOrBlank()) {
            return "FEHLER: planId fehlt"
        }

        val plan = try {
            PlanLibrary(app).find(planId)
        } catch (e: Exception) {
            Timber.e(e, "Plan-Bibliothek nicht lesbar")
            return "FEHLER: ${e.message}"
        }
        if (plan == null) {
            Timber.w("Plan %s nicht in der Bibliothek", planId)
            return "FEHLER: Plan $planId nicht gefunden"
        }

        // Audit L2: Ungültige Segmente (z. B. Ende <= Start oder negative Werte) nicht aktivieren.
        val invalid = SegmentValidator.validate(plan.settings.segments)
            .filterIsInstance<SegmentValidator.Issue.Invalid>()
        if (invalid.isNotEmpty()) {
            Timber.w("Plan %s enthaelt %d ungueltige Segmente", planId, invalid.size)
            return "FEHLER: Plan enthält ungültige Segmente"
        }

        return try {
            val manager = SettingsManager.getInstance(app)
            manager.saveSettings(plan.settings)
            manager.activePlanName = plan.name
            manager.activePlanId = plan.id
            Timber.i("Plan '%s' per Broadcast aktiviert", plan.name)
            "OK: ${plan.name}"
        } catch (e: Exception) {
            Timber.e(e, "Plan konnte nicht aktiviert werden")
            "FEHLER: ${e.message}"
        }
    }

    private fun exportActive(app: Context): String {
        return try {
            val filesDir = app.getExternalFilesDir(null)
                ?: return "FEHLER: Externer App-Speicher nicht verfügbar"
            val manager = SettingsManager.getInstance(app)
            // Nur als "zugehörig" melden, wenn der Plan wirklich noch in der Bibliothek
            // liegt — sonst zeigte das Tool eine Verknüpfung zu einer gelöschten Datei.
            val linked = manager.activePlanId?.let { PlanLibrary(app).find(it) }
            val linkedId = linked?.id
            val plan = Plan(
                id = linkedId ?: UNLINKED_ID,
                // Name aus der Plandatei: Sie ist maßgeblich, falls das Tool umbenannt hat.
                name = linked?.name ?: UNLINKED_NAME,
                savedAtMillis = System.currentTimeMillis(),
                settings = manager.loadSettings()
            )
            val file = File(filesDir, PlanLibrary.ACTIVE_EXPORT_FILE)
            val temp = File(filesDir, "${PlanLibrary.ACTIVE_EXPORT_FILE}.tmp")
            temp.writeText(PlanFile.toJson(plan))
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
            "OK: ${linkedId.orEmpty()}"
        } catch (e: Exception) {
            Timber.e(e, "Aktiver Stand konnte nicht exportiert werden")
            "FEHLER: ${e.message}"
        }
    }

    companion object {
        // Müssen zum Manifest und zu windows-planer/karoo_plan_tool/device.py passen.
        const val ACTION_ACTIVATE_PLAN = "de.segmentpacer.karoo.ACTIVATE_PLAN"
        const val ACTION_EXPORT_ACTIVE = "de.segmentpacer.karoo.EXPORT_ACTIVE"
        const val EXTRA_PLAN_ID = "planId"

        /** Id im Abbild, wenn die aktive Konfiguration zu keinem Plan gehört. */
        const val UNLINKED_ID = "active"
        const val UNLINKED_NAME = "Aktueller Stand"

        private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "plan-receiver-io").apply { isDaemon = true }
        }
    }
}
