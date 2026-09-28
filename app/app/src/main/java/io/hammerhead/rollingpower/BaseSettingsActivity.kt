package io.hammerhead.rollingpower

import android.app.AlertDialog
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.UserProfile
import io.hammerhead.rollingpower.data.PlanLibrary
import io.hammerhead.rollingpower.data.SettingsManager
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.pacing.DistanceUnit
import io.hammerhead.rollingpower.pacing.UnitFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Gemeinsame Grundlage der drei Einstell-Screens:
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
        observeUserProfile()
        settingsManager.registerChangeListener(prefsListener)
    }

    override fun onStop() {
        settingsManager.unregisterChangeListener(prefsListener)
        window.decorView.removeCallbacks(notifyChanged)
        super.onStop()
    }

    override fun onDestroy() {
        profileConsumerId?.let { id -> runCatching { karooSystem?.removeConsumer(id) } }
        profileConsumerId = null
        runCatching { karooSystem?.disconnect() }
        karooSystem = null
        super.onDestroy()
    }

    private fun observeUserProfile() {
        if (karooSystem != null) return
        val system = KarooSystemService(applicationContext)
        karooSystem = system
        system.connect { connected ->
            if (!connected || profileConsumerId != null) return@connect
            profileConsumerId = system.addConsumer<UserProfile>(
                onError = { error -> Timber.w("UserProfile nicht lesbar: %s", error) }
            ) { profile ->
                val unit = when (profile.preferredUnit.distance) {
                    UserProfile.PreferredUnit.UnitType.IMPERIAL -> DistanceUnit.IMPERIAL
                    else -> DistanceUnit.METRIC
                }
                if (unit != formatter.unit) {
                    runOnUiThread {
                        formatter = UnitFormatter(unit)
                        onUnitChanged()
                    }
                }
            }
        }
    }

    /**
     * Sendet einen Karoo-Effekt (Meldung, Signalton) aus dem Einstell-Screen heraus.
     *
     * Damit lassen sich Farbe, Icon, Ton und Anzeigedauer beurteilen, ohne dafür erst eine
     * Fahrt starten und die jeweilige Distanz bzw. Fahrzeit erreichen zu müssen.
     *
     * @return `false`, wenn noch keine Verbindung steht oder das System den Effekt ablehnt.
     */
    protected fun dispatchEffect(effect: KarooEffect): Boolean {
        val system = karooSystem ?: return false
        return runCatching { system.dispatch(effect) }
            .getOrElse { error ->
                Timber.w(error, "Effekt konnte nicht gesendet werden")
                false
            }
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
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { library.writeBack(planId, snapshot, System.currentTimeMillis()) }
            }
            result
                .onSuccess { plan ->
                    if (plan == null && settingsManager.activePlanId == planId) {
                        // Plan wurde inzwischen gelöscht (etwa übers Windows-Tool). Die
                        // Konfiguration bleibt, sie gehört nur zu keinem Plan mehr.
                        settingsManager.activePlanId = null
                        onActivePlanChanged()
                    }
                }
                .onFailure { e ->
                    Timber.e(e, "Aktiver Plan konnte nicht aktualisiert werden")
                    toast(getString(R.string.plan_sync_failed_fmt, e.message ?: "unbekannter Fehler"))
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
