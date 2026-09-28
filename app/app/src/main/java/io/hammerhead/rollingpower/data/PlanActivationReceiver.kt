package io.hammerhead.rollingpower.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import timber.log.Timber
import java.io.File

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
 */
class PlanActivationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_ACTIVATE_PLAN -> activate(context.applicationContext, intent)
            ACTION_EXPORT_ACTIVE -> exportActive(context.applicationContext)
        }
    }

    private fun activate(app: Context, intent: Intent) {
        val planId = intent.getStringExtra(EXTRA_PLAN_ID)
        if (planId.isNullOrBlank()) {
            reply("FEHLER: planId fehlt")
            return
        }

        val plan = PlanLibrary(app).find(planId)
        if (plan == null) {
            Timber.w("Plan %s nicht in der Bibliothek", planId)
            reply("FEHLER: Plan $planId nicht gefunden")
            return
        }

        try {
            val manager = SettingsManager.getInstance(app)
            manager.saveSettings(plan.settings)
            manager.activePlanName = plan.name
            manager.activePlanId = plan.id
            Timber.i("Plan '%s' per Broadcast aktiviert", plan.name)
            reply("OK: ${plan.name}")
        } catch (e: Exception) {
            Timber.e(e, "Plan konnte nicht aktiviert werden")
            reply("FEHLER: ${e.message}")
        }
    }

    private fun exportActive(app: Context) {
        try {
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
            val file = File(app.getExternalFilesDir(null), PlanLibrary.ACTIVE_EXPORT_FILE)
            file.writeText(PlanFile.toJson(plan))
            reply("OK: ${linkedId.orEmpty()}")
        } catch (e: Exception) {
            Timber.e(e, "Aktiver Stand konnte nicht exportiert werden")
            reply("FEHLER: ${e.message}")
        }
    }

    private fun BroadcastReceiver.reply(message: String) {
        if (isOrderedBroadcast) resultData = message
        Timber.i("Plan-Schnittstelle: %s", message)
    }

    companion object {
        // Müssen zum Manifest und zu planer/karoo_plan_tool/device.py passen.
        const val ACTION_ACTIVATE_PLAN = "de.segmentpacer.karoo.ACTIVATE_PLAN"
        const val ACTION_EXPORT_ACTIVE = "de.segmentpacer.karoo.EXPORT_ACTIVE"
        const val EXTRA_PLAN_ID = "planId"

        /** Id im Abbild, wenn die aktive Konfiguration zu keinem Plan gehört. */
        const val UNLINKED_ID = "active"
        const val UNLINKED_NAME = "Aktueller Stand"
    }
}
