package io.hammerhead.rollingpower

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.WPrimeModel
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Die persönlichen Leistungswerte für die W′-Berechnung.
 *
 * Eigener Screen und eigene Speicherung: CP und W′ gehören zum Fahrer, nicht zum Rennen —
 * ein Planwechsel darf sie nicht anfassen. Eingegeben wird W′ in kJ, weil die Zahl so
 * handlicher ist; gerechnet wird in Joule.
 */
class AthleteSettingsActivity : BaseSettingsActivity() {

    private lateinit var loaded: AthleteSettings

    private lateinit var etCriticalPower: EditText
    private lateinit var etWPrimeKj: EditText
    private lateinit var rbModelOde: RadioButton
    private lateinit var rbModelSkiba2012: RadioButton
    private lateinit var rbModelBartram: RadioButton
    private lateinit var cbAlerts: CheckBox
    private lateinit var cbSound: CheckBox
    private lateinit var tvSummary: TextView
    private lateinit var btnSave: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_athlete)

        etCriticalPower = findViewById(R.id.et_critical_power)
        etWPrimeKj = findViewById(R.id.et_w_prime_kj)
        rbModelOde = findViewById(R.id.rb_model_ode)
        rbModelSkiba2012 = findViewById(R.id.rb_model_skiba_2012)
        rbModelBartram = findViewById(R.id.rb_model_bartram)
        cbAlerts = findViewById(R.id.cb_wprime_alerts)
        cbSound = findViewById(R.id.cb_wprime_sound)
        tvSummary = findViewById(R.id.tv_athlete_summary)
        btnSave = findViewById(R.id.btn_save_athlete)

        loaded = settingsManager.loadAthlete()
        populate()
        btnSave.setOnClickListener { save() }
    }

    override fun onSettingsChanged() {
        val fresh = settingsManager.loadAthlete()
        if (fresh != loaded && !hasUnsavedChanges()) {
            loaded = fresh
            populate()
        }
    }

    private fun populate() {
        etCriticalPower.setText(if (loaded.criticalPowerWatts > 0) {
            loaded.criticalPowerWatts.toString()
        } else {
            ""
        })
        etWPrimeKj.setText(if (loaded.wPrimeJoule > 0) formatKj(loaded.wPrimeJoule) else "")
        rbModelOde.isChecked = loaded.model == WPrimeModel.SKIBA_ODE
        rbModelSkiba2012.isChecked = loaded.model == WPrimeModel.SKIBA_2012
        rbModelBartram.isChecked = loaded.model == WPrimeModel.BARTRAM
        cbAlerts.isChecked = loaded.alertsEnabled
        cbSound.isChecked = loaded.soundEnabled
        showSummary()
    }

    /**
     * Was die Zahlen bedeuten: die Zeit, die man theoretisch 50 W über CP durchhält.
     * Ohne diesen Bezug sind 18 kJ für die meisten eine abstrakte Größe.
     */
    private fun showSummary() {
        val cp = loaded.criticalPowerWatts
        val wPrime = loaded.wPrimeJoule
        tvSummary.text = if (cp > 0 && wPrime > 0) {
            val seconds = wPrime / 50
            getString(R.string.athlete_summary_fmt, cp + 50, seconds / 60, seconds % 60)
        } else {
            getString(R.string.athlete_summary_missing)
        }
    }

    /** Mit deutschem Komma — so, wie der Wert auch eingegeben wird. */
    private fun formatKj(joule: Int): String =
        String.format(Locale.GERMANY, "%.1f", joule / 1000.0).removeSuffix(",0")

    private fun readForm(showErrors: Boolean): AthleteSettings? {
        val cpText = etCriticalPower.text.toString().trim()
        val kjText = etWPrimeKj.text.toString().trim()

        // Beide Felder leer heißt "noch nicht eingerichtet" — das ist erlaubt, die App
        // rechnet dann einfach kein W′.
        if (cpText.isEmpty() && kjText.isEmpty()) {
            return AthleteSettings(
                criticalPowerWatts = 0,
                wPrimeJoule = 0,
                model = selectedModel(),
                alertsEnabled = cbAlerts.isChecked,
                soundEnabled = cbSound.isChecked
            )
        }

        val cp = cpText.toIntOrNull()
        if (cp == null ||
            cp < AthleteSettings.MIN_CRITICAL_POWER ||
            cp > AthleteSettings.MAX_CRITICAL_POWER
        ) {
            if (showErrors) {
                toast(
                    getString(
                        R.string.error_invalid_critical_power_fmt,
                        AthleteSettings.MIN_CRITICAL_POWER,
                        AthleteSettings.MAX_CRITICAL_POWER
                    )
                )
            }
            return null
        }

        // Komma wie Punkt annehmen — die Tastatur des Karoo liefert auf Deutsch ein Komma.
        // Audit M4: roundToInt() statt toInt(), damit z. B. 18,3 * 1000 nicht abgerundet wird.
        val kj = kjText.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        val joule = kj?.let { (it * 1000.0).roundToInt() }
        if (joule == null ||
            joule < AthleteSettings.MIN_W_PRIME_JOULE ||
            joule > AthleteSettings.MAX_W_PRIME_JOULE
        ) {
            if (showErrors) {
                toast(
                    getString(
                        R.string.error_invalid_w_prime_fmt,
                        AthleteSettings.MIN_W_PRIME_JOULE / 1000,
                        AthleteSettings.MAX_W_PRIME_JOULE / 1000
                    )
                )
            }
            return null
        }

        return AthleteSettings(
            criticalPowerWatts = cp,
            wPrimeJoule = joule,
            model = selectedModel(),
            alertsEnabled = cbAlerts.isChecked,
            soundEnabled = cbSound.isChecked
        )
    }

    private fun selectedModel(): WPrimeModel = when {
        rbModelSkiba2012.isChecked -> WPrimeModel.SKIBA_2012
        rbModelBartram.isChecked -> WPrimeModel.BARTRAM
        else -> WPrimeModel.SKIBA_ODE
    }

    private fun save() {
        val athlete = readForm(showErrors = true) ?: return
        // Während einer Fahrt rechnet die Extension mit demselben Prozentstand weiter.
        settingsManager.saveAthlete(athlete)
        loaded = settingsManager.loadAthlete()
        populate()
        toast(R.string.settings_saved)
    }

    override fun hasUnsavedChanges(): Boolean {
        val form = readForm(showErrors = false) ?: return true
        return form != loaded
    }
}
