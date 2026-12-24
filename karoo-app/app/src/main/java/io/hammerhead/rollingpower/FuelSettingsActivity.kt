package io.hammerhead.rollingpower

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import io.hammerhead.rollingpower.alerts.AlertFactory
import io.hammerhead.rollingpower.alerts.LiveTexts
import io.hammerhead.rollingpower.live.FuelEvent
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.model.FuelSettings

/**
 * Verpflegung: was für die Fahrt dabei ist. Daraus und aus dem laufenden Verbrauch entstehen die
 * Meldungen. Wie das Profil gehört das zur Person und nicht zum Plan.
 */
class FuelSettingsActivity : BaseSettingsActivity() {

    private lateinit var loaded: FuelSettings

    private lateinit var etBottles: EditText
    private lateinit var etBottleMl: EditText
    private lateinit var etBottleCarbs: EditText
    private lateinit var etGels: EditText
    private lateinit var etCaffeineGels: EditText
    private lateinit var etGelCarbs: EditText
    private lateinit var etMaxCarbs: EditText
    private lateinit var cbEnabled: CheckBox
    private lateinit var cbSound: CheckBox
    private lateinit var tvSummary: TextView

    /** Die Strecke wird erst kurz nach dem Öffnen gerechnet. */
    private val refreshSummary = object : Runnable {
        override fun run() {
            showSummary()
            tvSummary.postDelayed(this, SUMMARY_REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fuel)

        etBottles = findViewById(R.id.et_bottles)
        etBottleMl = findViewById(R.id.et_bottle_ml)
        etBottleCarbs = findViewById(R.id.et_bottle_carbs)
        etGels = findViewById(R.id.et_gels)
        etCaffeineGels = findViewById(R.id.et_caffeine_gels)
        etGelCarbs = findViewById(R.id.et_gel_carbs)
        etMaxCarbs = findViewById(R.id.et_max_carbs)
        cbEnabled = findViewById(R.id.cb_fuel_enabled)
        cbSound = findViewById(R.id.cb_fuel_sound)
        tvSummary = findViewById(R.id.tv_fuel_summary)

        loaded = settingsManager.loadFuel()
        populate()
        for (field in listOf(etBottles, etBottleMl, etBottleCarbs, etGels, etCaffeineGels, etGelCarbs, etMaxCarbs)) {
            field.doAfterTextChanged { showSummary() }
        }
        findViewById<Button>(R.id.btn_test_fuel).setOnClickListener { testAlert() }
        findViewById<Button>(R.id.btn_save_fuel).setOnClickListener { save() }
    }

    override fun onStart() {
        super.onStart()
        refreshSummary.run()
    }

    override fun onStop() {
        tvSummary.removeCallbacks(refreshSummary)
        super.onStop()
    }

    override fun onSettingsChanged() {
        val fresh = settingsManager.loadFuel()
        if (fresh != loaded && !hasUnsavedChanges()) {
            loaded = fresh
            populate()
        }
    }

    private fun populate() {
        etBottles.setText(loaded.bottles.toString())
        etBottleMl.setText(loaded.bottleMl.toString())
        etBottleCarbs.setText(loaded.bottleCarbs.toString())
        etGels.setText(loaded.gels.toString())
        etCaffeineGels.setText(loaded.caffeineGels.toString())
        etGelCarbs.setText(loaded.gelCarbs.toString())
        etMaxCarbs.setText(loaded.maxCarbsPerHour.toString())
        cbEnabled.isChecked = loaded.enabled
        cbSound.isChecked = loaded.soundEnabled
        showSummary()
    }

    private fun showSummary() {
        val form = readForm(showErrors = false)
        // Vor dem Start die Dauer der geladenen Strecke, unterwegs zählt sie nicht mehr.
        val seconds = RollingPowerExtension.liveStatus?.takeIf { !it.rideActive }?.live?.overview?.seconds
        tvSummary.text = form?.let { LiveTexts(this, formatter).fuelCheck(it, seconds) }.orEmpty()
    }

    private fun readForm(showErrors: Boolean): FuelSettings? {
        fun read(field: EditText, range: IntRange, empty: Int? = null) = readWhole(field, range, empty, showErrors)
        return FuelSettings(
            enabled = cbEnabled.isChecked,
            soundEnabled = cbSound.isChecked,
            bottles = read(etBottles, 0..FuelSettings.MAX_BOTTLES, empty = 0) ?: return null,
            bottleMl = read(etBottleMl, FuelSettings.MIN_BOTTLE_ML..FuelSettings.MAX_BOTTLE_ML) ?: return null,
            bottleCarbs = read(etBottleCarbs, 0..FuelSettings.MAX_BOTTLE_CARBS, empty = 0) ?: return null,
            gels = read(etGels, 0..FuelSettings.MAX_GELS, empty = 0) ?: return null,
            caffeineGels = read(etCaffeineGels, 0..FuelSettings.MAX_GELS, empty = 0) ?: return null,
            gelCarbs = read(etGelCarbs, FuelSettings.MIN_GEL_CARBS..FuelSettings.MAX_GEL_CARBS) ?: return null,
            maxCarbsPerHour = read(etMaxCarbs, FuelSettings.MIN_CARBS_PER_HOUR..FuelSettings.MAX_CARBS_PER_HOUR)
                ?: return null
        )
    }

    /** Zeigt die Trinkmeldung so, wie sie mit der eingetragenen Flasche aussieht. */
    private fun testAlert() {
        val fuel = readForm(showErrors = true) ?: return
        val supply = fuel.copy(enabled = true, bottles = fuel.bottles.coerceAtLeast(1)).supply() ?: return
        val left = supply.bottles * supply.portionsPerBottle - 1
        sendTestAlert(
            AlertFactory.live(
                context = this,
                id = "fuel_test_${System.currentTimeMillis()}",
                event = LiveEvent.Fuel(FuelEvent(gel = false, caffeine = false, drink = true, portionsLeft = left), supply),
                units = formatter
            ),
            AlertFactory.BEEP_DRINK.takeIf { cbSound.isChecked }
        )
    }

    private fun save() {
        val fuel = readForm(showErrors = true) ?: return
        settingsManager.saveFuel(fuel)
        loaded = settingsManager.loadFuel()
        populate()
        toast(R.string.settings_saved)
    }

    override fun hasUnsavedChanges(): Boolean {
        val form = readForm(showErrors = false) ?: return true
        return form != loaded
    }

    companion object {
        private const val SUMMARY_REFRESH_MS = 1_000L
    }
}
