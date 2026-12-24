package io.hammerhead.rollingpower

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import io.hammerhead.rollingpower.alerts.AlertFactory
import io.hammerhead.rollingpower.model.HydrationSettings

class HydrationSettingsActivity : BaseSettingsActivity() {

    private lateinit var loaded: HydrationSettings

    private lateinit var cbEnabled: CheckBox
    private lateinit var etInterval: EditText
    private lateinit var etAlertSeconds: EditText
    private lateinit var cbSound: CheckBox
    private lateinit var btnTest: Button
    private lateinit var btnSave: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_hydration)

        cbEnabled = findViewById(R.id.cb_hydration_enabled)
        etInterval = findViewById(R.id.et_hydration_interval)
        etAlertSeconds = findViewById(R.id.et_hydration_alert_seconds)
        cbSound = findViewById(R.id.cb_hydration_sound)
        btnTest = findViewById(R.id.btn_test_hydration)
        btnSave = findViewById(R.id.btn_save_hydration)

        loaded = settingsManager.loadSettings().hydration
        populate()

        btnTest.setOnClickListener { sendTestAlert() }
        btnSave.setOnClickListener { save() }
    }

    override fun onSettingsChanged() {
        // Audit M4: Externe Plan-Aktivierung (z. B. per PC-Tool) übernehmen, solange keine
        // lokalen ungespeicherten Eingaben vorliegen.
        val fresh = settingsManager.loadSettings().hydration
        if (fresh != loaded && !hasUnsavedChanges()) {
            loaded = fresh
            populate()
        }
    }

    private fun sendTestAlert() {
        // Bewusst die Werte aus dem Formular, nicht die gespeicherten: so lässt sich eine
        // geänderte Anzeigedauer beurteilen, bevor man sie speichert.
        val seconds = etAlertSeconds.text.toString().trim().toIntOrNull()
            ?.coerceIn(HydrationSettings.MIN_ALERT_SECONDS, HydrationSettings.MAX_ALERT_SECONDS)
            ?: loaded.alertSeconds
        val interval = etInterval.text.toString().trim().toIntOrNull() ?: loaded.intervalMinutes

        sendTestAlert(
            AlertFactory.drink(
                context = this,
                id = "hydration_test_${System.currentTimeMillis()}",
                rideMinutes = interval,
                alertSeconds = seconds
            ),
            AlertFactory.BEEP_DRINK.takeIf { cbSound.isChecked }
        )
    }

    private fun populate() {
        cbEnabled.isChecked = loaded.enabled
        etInterval.setText(loaded.intervalMinutes.toString())
        etAlertSeconds.setText(loaded.alertSeconds.toString())
        cbSound.isChecked = loaded.soundEnabled
    }

    /**
     * Liest den Bildschirm aus. Gibt `null` zurück, wenn ein Wert außerhalb des gültigen
     * Bereichs liegt — die Fehlermeldung wurde dann bereits angezeigt.
     */
    private fun readForm(showErrors: Boolean): HydrationSettings? {
        val interval = etInterval.text.toString().trim().toIntOrNull()
        val seconds = etAlertSeconds.text.toString().trim().toIntOrNull()

        val intervalValid = interval != null &&
            interval >= HydrationSettings.MIN_INTERVAL_MINUTES &&
            interval <= HydrationSettings.MAX_INTERVAL_MINUTES
        val secondsValid = seconds != null &&
            seconds >= HydrationSettings.MIN_ALERT_SECONDS &&
            seconds <= HydrationSettings.MAX_ALERT_SECONDS

        if (!intervalValid) {
            if (showErrors) {
                toast(
                    getString(
                        R.string.error_invalid_interval_fmt,
                        HydrationSettings.MIN_INTERVAL_MINUTES,
                        HydrationSettings.MAX_INTERVAL_MINUTES
                    )
                )
            }
            return null
        }
        if (!secondsValid) {
            if (showErrors) {
                toast(
                    getString(
                        R.string.error_invalid_alert_seconds_fmt,
                        HydrationSettings.MIN_ALERT_SECONDS,
                        HydrationSettings.MAX_ALERT_SECONDS
                    )
                )
            }
            return null
        }

        return HydrationSettings(
            enabled = cbEnabled.isChecked,
            intervalMinutes = interval!!,
            alertSeconds = seconds!!,
            soundEnabled = cbSound.isChecked
        )
    }

    private fun save() {
        val hydration = readForm(showErrors = true) ?: return
        // Immer die vollständigen Einstellungen neu laden und nur diesen Teil ersetzen,
        // damit parallele Änderungen in den anderen Screens nicht überschrieben werden.
        val current = settingsManager.loadSettings()
        saveSettingsAndPlan(current.copy(hydration = hydration))
        loaded = settingsManager.loadSettings().hydration
        populate()
        toast(R.string.settings_saved)
    }

    override fun hasUnsavedChanges(): Boolean {
        val form = readForm(showErrors = false)
            // Ungültige Eingabe zählt als Änderung, damit sie nicht unbemerkt verfällt.
            ?: return true
        return form != loaded
    }
}
