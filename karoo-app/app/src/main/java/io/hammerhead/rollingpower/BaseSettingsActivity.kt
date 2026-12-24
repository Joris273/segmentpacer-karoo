package io.hammerhead.rollingpower

import android.app.AlertDialog
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.UserProfile
import io.hammerhead.rollingpower.alerts.LiveTexts
import io.hammerhead.rollingpower.data.PlanLibrary
import io.hammerhead.rollingpower.data.SettingsManager
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.pacing.DistanceParser
import io.hammerhead.rollingpower.pacing.DistanceUnit
import io.hammerhead.rollingpower.pacing.SegmentValidator
import io.hammerhead.rollingpower.pacing.UnitFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.math.roundToInt

/**
 * Gemeinsame Grundlage der Einstell-Screens:
 *
 *  - Anzeigeeinheit aus dem Karoo-Profil (nicht aus der Geräte-Locale),
 *  - Rückfrage beim Verlassen mit ungespeicherten Änderungen,
 *  - Zugriff auf den [SettingsManager].
 */
abstract class BaseSettingsActivity : AppCompatActivity() {

    protected lateinit var settingsManager: SettingsManager
        private set

    protected var formatter: UnitFormatter = UnitFormatter.METRIC
        private set

    private var karooSystem: KarooSystemService? = null
    private var profileConsumerId: String? = null

    /** `true`, wenn der Screen Änderungen enthält, die noch nicht gespeichert sind. */
    protected abstract fun hasUnsavedChanges(): Boolean

    /** Wird auf dem UI-Thread gerufen, wenn sich die Anzeigeeinheit geändert hat. */
    protected open fun onUnitChanged() = Unit

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsManager = SettingsManager.getInstance(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (hasUnsavedChanges()) confirmDiscard() else finish()
            }
        })
    }

    /**
     * Stark gehalten, weil `SharedPreferences` Listener nur schwach referenziert (siehe
     * [SettingsManager.registerChangeListener]).
     */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        // Mehrere Schlüssel ändern sich pro Speichern — nur einmal reagieren.
        window.decorView.removeCallbacks(notifyChanged)
        window.decorView.post(notifyChanged)
    }
    private val notifyChanged = Runnable { onSettingsChanged() }

    /**
     * Die gespeicherten Einstellungen haben sich geändert — auch von außen, etwa weil das
     * Windows-Tool einen Plan aktiviert, umbenannt oder übertragen hat, während dieser
     * Screen offen ist. Ohne das zeigte er bis zum nächsten Öffnen den alten Stand.
     */
    protected open fun onSettingsChanged() = Unit

    override fun onStart() {
        super.onStart()
        RollingPowerExtension.onSettingsScreen(open = true)
        observeUserProfile()
        settingsManager.registerChangeListener(prefsListener)
    }

    override fun onStop() {
        RollingPowerExtension.onSettingsScreen(open = false)
        settingsManager.unregisterChangeListener(prefsListener)
        window.decorView.removeCallbacks(notifyChanged)
        // Audit M4: KarooSystem-Verbindung bereits in onStop freigeben (Spiegel zu onStart),
        // damit gestapelte Einstellungs-Screens keine mehrfachen offenen Binder-Verbindungen
        // halten und verspätete Callbacks nach dem Verlassen verworfen werden.
        disconnectKarooSystem()
        super.onStop()
    }

    override fun onDestroy() {
        disconnectKarooSystem()
        super.onDestroy()
    }

    private fun disconnectKarooSystem() {
        val system = karooSystem ?: return
        karooSystem = null
        profileConsumerId?.let { id -> runCatching { system.removeConsumer(id) } }
        profileConsumerId = null
        runCatching { system.disconnect() }
    }

    private fun observeUserProfile() {
        if (karooSystem != null) return
        val system = KarooSystemService(applicationContext)
        karooSystem = system
        system.connect { connected ->
            // Audit M4: Identitätsprüfung gegen bereits in onStop/onDestroy getrennte Instanz.
            if (!connected || karooSystem !== system || profileConsumerId != null) return@connect
            profileConsumerId = system.addConsumer<UserProfile>(
                onError = { error -> Timber.w("UserProfile nicht lesbar: %s", error) }
            ) { profile ->
                val unit = when (profile.preferredUnit.distance) {
                    UserProfile.PreferredUnit.UnitType.IMPERIAL -> DistanceUnit.IMPERIAL
                    else -> DistanceUnit.METRIC
                }
                if (unit != formatter.unit) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        formatter = UnitFormatter(unit)
                        onUnitChanged()
                    }
                }
            }
        }
    }

    /**
     * Zeigt eine Meldung zur Probe: So lassen sich Farbe, Icon, Ton und Anzeigedauer beurteilen,
     * ohne erst die jeweilige Distanz bzw. Fahrzeit erreichen zu müssen.
     *
     * Normalerweise schickt sie der Extension-Service mit einigen Sekunden Vorlauf — der
     * Einstell-Screen verdeckt die Fahrtseite, und seine eigene Verbindung endet beim Verlassen.
     * Läuft der Service nicht, geht die Meldung sofort über diese Verbindung.
     */
    protected fun sendTestAlert(alert: InRideAlert, tones: List<PlayBeepPattern.Tone>?) {
        val message = when {
            RollingPowerExtension.scheduleTestAlert(alert, tones) -> R.string.test_alert_scheduled
            dispatchEffect(alert) -> {
                tones?.let { dispatchEffect(PlayBeepPattern(it)) }
                R.string.test_alert_sent
            }
            else -> R.string.test_alert_failed
        }
        toast(message)
    }

    /** @return `false`, wenn noch keine Verbindung steht oder das System den Effekt ablehnt. */
    private fun dispatchEffect(effect: KarooEffect): Boolean {
        val system = karooSystem ?: return false
        return runCatching { system.dispatch(effect) }
            .getOrElse { error ->
                Timber.w(error, "Effekt konnte nicht gesendet werden")
                false
            }
    }

    // ------------------------------------------------------------------
    // Segmentplan prüfen
    // ------------------------------------------------------------------

    /**
     * Prüft die Segmente, bevor sie gelten: Bei Lücken und Überlappungen fragt der Screen nach,
     * denn das Ergebnis wären stille Falschvorgaben. Ungültige Segmente lassen sich gar nicht
     * übernehmen — wie beim Aktivieren über den PC-Planer.
     */
    protected fun checkSegments(segments: List<PacingSegment>, proceed: () -> Unit) {
        val issues = SegmentValidator.validate(segments)
        if (issues.isEmpty()) {
            proceed()
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.warn_title)
            .setMessage(issues.joinToString("\n\n") { describe(it) })
            .setNegativeButton(R.string.btn_cancel, null)
        if (issues.none { it is SegmentValidator.Issue.Invalid }) {
            dialog.setPositiveButton(R.string.warn_save_anyway) { _, _ -> proceed() }
        }
        dialog.show()
    }

    private fun describe(issue: SegmentValidator.Issue): String = when (issue) {
        is SegmentValidator.Issue.Invalid -> getString(
            R.string.error_invalid_segment_fmt,
            formatter.formatRange(issue.segment.startKm, issue.segment.endKm),
            issue.segment.targetWatts,
            SegmentValidator.MAX_TARGET_WATTS
        )
        is SegmentValidator.Issue.Overlap -> getString(
            R.string.warn_overlap_fmt,
            formatter.formatRange(issue.first.startKm, issue.first.endKm),
            formatter.formatRange(issue.second.startKm, issue.second.endKm)
        )
        is SegmentValidator.Issue.Gap -> getString(
            R.string.warn_gap_fmt,
            formatter.formatValue(issue.before.endKm),
            formatter.formatValue(issue.after.startKm)
        )
        is SegmentValidator.Issue.ShortSegment -> getString(
            R.string.warn_short_segment_fmt,
            formatter.formatRange(issue.segment.startKm, issue.segment.endKm)
        )
    }

    /**
     * Speichert die Einstellungen und schreibt sie in den aktiven Plan zurück.
     *
     * Ohne das Zurückschreiben landeten Änderungen am Karoo nur in der aktiven
     * Konfiguration; die Plandatei — und damit alles, was das Windows-Tool sieht — blieb
     * auf dem alten Stand, bis man den Plan von Hand unter demselben Namen neu sicherte.
     *
     * Zurückgeschrieben wird der Stand, wie er nach dem Speichern in den Preferences steht
     * (also bereits normalisiert), damit Plan und aktive Konfiguration exakt gleich sind.
     */
    protected fun saveSettingsAndPlan(settings: AppSettings) {
        settingsManager.saveSettings(settings)
        val planId = settingsManager.activePlanId ?: return
        val snapshot = settingsManager.loadSettings()
        val library = PlanLibrary(applicationContext)
        val appScope = (application as? PacingApplication)?.ioScope ?: lifecycleScope
        // Audit M4: Im app-weiten IO-Scope schreiben, damit ein sofortiges Schließen des
        // Screens das Zurückschreiben in die Plandatei nicht abbricht.
        appScope.launch(Dispatchers.IO) {
            val result = runCatching { library.writeBack(planId, snapshot, System.currentTimeMillis()) }
            withContext(Dispatchers.Main) {
                result
                    .onSuccess { plan ->
                        if (plan == null && settingsManager.activePlanId == planId) {
                            // Plan wurde inzwischen gelöscht (etwa übers Windows-Tool). Die
                            // Konfiguration bleibt, sie gehört nur zu keinem Plan mehr.
                            settingsManager.activePlanId = null
                            if (!isFinishing && !isDestroyed) onActivePlanChanged()
                        }
                    }
                    .onFailure { e ->
                        Timber.e(e, "Aktiver Plan konnte nicht aktualisiert werden")
                        if (!isFinishing && !isDestroyed) {
                            toast(
                                getString(
                                    R.string.plan_sync_failed_fmt,
                                    e.message ?: "unbekannter Fehler"
                                )
                            )
                        }
                    }
            }
        }
    }

    /** Wird gerufen, wenn der aktive Plan nach dem Speichern nicht mehr existiert. */
    protected open fun onActivePlanChanged() = Unit

    private fun confirmDiscard() {
        AlertDialog.Builder(this)
            .setTitle(R.string.discard_title)
            .setMessage(R.string.discard_message)
            .setPositiveButton(R.string.discard_confirm) { _, _ -> finish() }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    protected fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    protected fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    /**
     * Liest ein Zahlenfeld, mit Komma oder Punkt.
     *
     * @param empty Ergebnis für ein leeres Feld, `null` = das Feld muss ausgefüllt sein.
     * @return `null` bei einer ungültigen Eingabe; mit [showErrors] steht der Fehler dann am Feld.
     */
    protected fun readNumber(
        field: EditText,
        range: ClosedFloatingPointRange<Double>,
        empty: Double?,
        showErrors: Boolean
    ): Double? {
        val text = field.text.toString().trim()
        val value = if (text.isEmpty()) empty else DistanceParser.parse(text)?.takeIf { it in range }
        if (value == null && showErrors) {
            val from = LiveTexts.plain(range.start)
            field.error = getString(R.string.error_range_fmt, from, LiveTexts.plain(range.endInclusive))
            field.requestFocus()
        }
        return value
    }

    /** Wie [readNumber] für ganze Zahlen. */
    protected fun readWhole(field: EditText, range: IntRange, empty: Int?, showErrors: Boolean): Int? =
        readNumber(field, range.first.toDouble()..range.last.toDouble(), empty?.toDouble(), showErrors)?.roundToInt()

    /** Liest eine Ganzzahl und meldet einen Bereichsfehler sichtbar, statt still zu defaulten. */
    protected fun readIntInRange(
        raw: String,
        min: Int,
        max: Int,
        errorFormatRes: Int
    ): Int? {
        val value = raw.trim().toIntOrNull()
        if (value == null || value < min || value > max) {
            toast(getString(errorFormatRes, min, max))
            return null
        }
        return value
    }
}
