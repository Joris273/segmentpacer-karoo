package io.hammerhead.rollingpower

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import io.hammerhead.rollingpower.alerts.LiveTexts
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.WPrimeModel
import kotlin.math.roundToInt

/**
 * Profil: die persönlichen Werte, aus denen jede Vorgabe entsteht.
 *
 * Eigene Seite und eigene Speicherung, denn sie gehören zum Fahrer und nicht zum Rennen: Ein
 * Planwechsel darf sie nicht anfassen. W′ wird in kJ eingegeben, gerechnet wird in Joule.
 */
class AthleteSettingsActivity : BaseSettingsActivity() {

    private lateinit var loaded: AthleteSettings

    private lateinit var etCriticalPower: EditText
    private lateinit var etWPrimeKj: EditText
    private lateinit var etFtp: EditText
    private lateinit var etRiderKg: EditText
    private lateinit var etBikeKg: EditText
    private lateinit var rbModelOde: RadioButton
    private lateinit var rbModelSkiba2012: RadioButton
    private lateinit var rbModelBartram: RadioButton
    private lateinit var cbAlerts: CheckBox
    private lateinit var cbSound: CheckBox
    private lateinit var tvSummary: TextView
    private lateinit var cardCpHint: View
    private lateinit var tvCpHint: TextView
    private lateinit var btnTakeCp: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_athlete)

        etCriticalPower = findViewById(R.id.et_critical_power)
        etWPrimeKj = findViewById(R.id.et_w_prime_kj)
        etFtp = findViewById(R.id.et_ftp)
        etRiderKg = findViewById(R.id.et_rider_kg)
        etBikeKg = findViewById(R.id.et_bike_kg)
        rbModelOde = findViewById(R.id.rb_model_ode)
        rbModelSkiba2012 = findViewById(R.id.rb_model_skiba_2012)
        rbModelBartram = findViewById(R.id.rb_model_bartram)
        cbAlerts = findViewById(R.id.cb_wprime_alerts)
        cbSound = findViewById(R.id.cb_wprime_sound)
        tvSummary = findViewById(R.id.tv_athlete_summary)
        cardCpHint = findViewById(R.id.card_cp_hint)
        tvCpHint = findViewById(R.id.tv_cp_hint)
        btnTakeCp = findViewById(R.id.btn_take_cp)
        findViewById<Button>(R.id.btn_dismiss_cp_hint).setOnClickListener {
            settingsManager.minimumCpHint = 0
            showCpHint()
        }

        loaded = settingsManager.loadAthlete()
        populate()
        for (field in listOf(etCriticalPower, etWPrimeKj, etFtp)) field.doAfterTextChanged { showSummary() }
        findViewById<Button>(R.id.btn_save_athlete).setOnClickListener { save() }
    }

    override fun onSettingsChanged() {
        val fresh = settingsManager.loadAthlete()
        if (fresh != loaded && !hasUnsavedChanges()) {
            loaded = fresh
            populate()
        }
    }

    private fun populate() {
        etCriticalPower.setText(loaded.criticalPowerWatts.takeIf { it > 0 }?.toString().orEmpty())
        etWPrimeKj.setText(loaded.wPrimeJoule.takeIf { it > 0 }?.let { LiveTexts.exactKilojoule(it) }.orEmpty())
        etFtp.setText(loaded.ftpWatts.takeIf { it > 0 }?.toString().orEmpty())
        etRiderKg.setText(loaded.riderKg.takeIf { it > 0 }?.let { LiveTexts.plain(it) }.orEmpty())
        etBikeKg.setText(LiveTexts.plain(loaded.bikeKg))
        rbModelOde.isChecked = loaded.model == WPrimeModel.SKIBA_ODE
        rbModelSkiba2012.isChecked = loaded.model == WPrimeModel.SKIBA_2012
        rbModelBartram.isChecked = loaded.model == WPrimeModel.BARTRAM
        cbAlerts.isChecked = loaded.alertsEnabled
        cbSound.isChecked = loaded.soundEnabled
        showSummary()
        showCpHint()
    }

    /** Was die Zahlen bedeuten, schon während man sie eintippt. */
    private fun showSummary() {
        val form = readForm(showErrors = false)
        tvSummary.text = form?.let { LiveTexts(this, formatter).athleteHints(it).joinToString("\n") }.orEmpty()
    }

    /** Nach einer Fahrt, die mit der eingetragenen CP nicht möglich gewesen wäre. */
    private fun showCpHint() {
        val cp = settingsManager.minimumCpHint
        cardCpHint.visibility = if (cp > 0) View.VISIBLE else View.GONE
        if (cp <= 0) return
        tvCpHint.text = getString(R.string.athlete_cp_hint_fmt, loaded.usedCpWatts, cp)
        btnTakeCp.text = getString(R.string.btn_take_cp_fmt, cp)
        btnTakeCp.setOnClickListener { etCriticalPower.setText(cp.toString()) }
    }

    /** CP, W′, FTP und Gewicht dürfen leer bleiben, dann gilt der Ersatz aus [AthleteSettings.liveRider]. */
    private fun readForm(showErrors: Boolean): AthleteSettings? {
        val watts = AthleteSettings.MIN_CRITICAL_POWER..AthleteSettings.MAX_CRITICAL_POWER
        val kilojoule = AthleteSettings.MIN_W_PRIME_JOULE / 1000.0..AthleteSettings.MAX_W_PRIME_JOULE / 1000.0
        return AthleteSettings(
            criticalPowerWatts = readWhole(etCriticalPower, watts, 0, showErrors) ?: return null,
            wPrimeJoule = readNumber(etWPrimeKj, kilojoule, 0.0, showErrors)?.let { (it * 1000).roundToInt() } ?: return null,
            model = when {
                rbModelSkiba2012.isChecked -> WPrimeModel.SKIBA_2012
                rbModelBartram.isChecked -> WPrimeModel.BARTRAM
                else -> WPrimeModel.SKIBA_ODE
            },
            alertsEnabled = cbAlerts.isChecked,
            soundEnabled = cbSound.isChecked,
            ftpWatts = readWhole(etFtp, watts, 0, showErrors) ?: return null,
            riderKg = readKilograms(etRiderKg, AthleteSettings.MIN_RIDER_KG..AthleteSettings.MAX_RIDER_KG, 0.0, showErrors)
                ?: return null,
            bikeKg = readKilograms(etBikeKg, AthleteSettings.MIN_BIKE_KG..AthleteSettings.MAX_BIKE_KG, null, showErrors)
                ?: return null
        )
    }

    /** Gespeichert wird auf 0,1 kg genau. */
    private fun readKilograms(
        field: EditText,
        range: ClosedFloatingPointRange<Double>,
        empty: Double?,
        showErrors: Boolean
    ): Double? = readNumber(field, range, empty, showErrors)?.let { (it * 10).roundToInt() / 10.0 }

    private fun save() {
        val athlete = readForm(showErrors = true) ?: return
        // Während einer Fahrt rechnet die Extension mit demselben Stand der Reserve weiter.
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
