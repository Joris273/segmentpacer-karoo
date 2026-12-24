package io.hammerhead.rollingpower

import android.content.Intent
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.TextView
import io.hammerhead.rollingpower.alerts.LiveTexts
import io.hammerhead.rollingpower.model.PacingMode
import kotlin.math.roundToInt

/**
 * Hauptmenü: Profil, Verpflegung und woher die Vorgabe kommt.
 *
 * Alles auf dieser Seite gilt sofort. Zahlen stehen auf eigenen Seiten mit Speichern-Knopf.
 */
class SettingsActivity : BaseSettingsActivity() {

    private lateinit var cardLive: View
    private lateinit var tvLiveTitle: TextView
    private lateinit var tvLiveStatus: TextView
    private lateinit var rowSegments: View
    private lateinit var btnSegmentAuto: Button
    private lateinit var btnAthlete: Button
    private lateinit var btnFuel: Button
    private lateinit var btnPlan: Button
    private lateinit var rgMode: RadioGroup
    private lateinit var tvModeHint: TextView
    private lateinit var cbDiagnostics: CheckBox

    /** Die Karte zeigt laufende Werte und wird deshalb jede Sekunde erneuert. */
    private val refreshCard = object : Runnable {
        override fun run() {
            showLiveCard()
            cardLive.postDelayed(this, CARD_REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        cardLive = findViewById(R.id.card_live)
        tvLiveTitle = findViewById(R.id.tv_live_title)
        tvLiveStatus = findViewById(R.id.tv_live_status)
        rowSegments = findViewById(R.id.row_live_segments)
        btnSegmentAuto = findViewById(R.id.btn_live_seg_auto)
        btnAthlete = findViewById(R.id.btn_open_athlete)
        btnFuel = findViewById(R.id.btn_open_fuel)
        btnPlan = findViewById(R.id.btn_open_plan)
        rgMode = findViewById(R.id.rg_mode)
        tvModeHint = findViewById(R.id.tv_mode_hint)
        cbDiagnostics = findViewById(R.id.cb_diagnostics)

        btnAthlete.setOnClickListener { open(AthleteSettingsActivity::class.java) }
        btnFuel.setOnClickListener { open(FuelSettingsActivity::class.java) }
        btnPlan.setOnClickListener { open(PlanSettingsActivity::class.java) }
        findViewById<Button>(R.id.btn_live_seg_prev).segmentAction(RollingPowerExtension.ACTION_SEGMENT_PREVIOUS)
        btnSegmentAuto.segmentAction(RollingPowerExtension.ACTION_SEGMENT_REANCHOR)
        findViewById<Button>(R.id.btn_live_seg_next).segmentAction(RollingPowerExtension.ACTION_SEGMENT_NEXT)

        rgMode.setOnCheckedChangeListener { _, id ->
            val mode = MODE_BUTTONS.entries.first { it.value == id }.key
            if (mode != settingsManager.pacingMode) settingsManager.pacingMode = mode
            tvModeHint.setText(hintOf(mode))
        }
        cbDiagnostics.setOnCheckedChangeListener { _, checked ->
            if (checked != settingsManager.diagnosticsEnabled) settingsManager.diagnosticsEnabled = checked
        }
    }

    override fun onStart() {
        super.onStart()
        refreshCard.run()
    }

    override fun onStop() {
        cardLive.removeCallbacks(refreshCard)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        showSettings()
    }

    override fun onSettingsChanged() = showSettings()

    override fun onUnitChanged() = showLiveCard()

    /** Hier gibt es nichts zu verwerfen. */
    override fun hasUnsavedChanges(): Boolean = false

    private fun open(screen: Class<*>) = startActivity(Intent(this, screen))

    private fun Button.segmentAction(action: String) = setOnClickListener {
        if (RollingPowerExtension.dispatchLiveAction(action)) postDelayed({ showLiveCard() }, 150L)
    }

    private fun showSettings() {
        val mode = settingsManager.pacingMode
        rgMode.check(MODE_BUTTONS.getValue(mode))
        tvModeHint.setText(hintOf(mode))
        cbDiagnostics.isChecked = settingsManager.diagnosticsEnabled

        val texts = LiveTexts(this, formatter)
        val athlete = settingsManager.loadAthlete()
        val hint = settingsManager.minimumCpHint
        btnAthlete.text = when {
            hint > 0 -> entry(R.string.athlete_title, getString(R.string.athlete_cp_hint_short_fmt, hint), warn = true)
            else -> entry(
                R.string.athlete_title, texts.athleteSummary(athlete),
                warn = athlete.criticalPowerWatts == 0 && athlete.ftpWatts == 0
            )
        }
        btnFuel.text = entry(R.string.fuel_title, texts.fuelSummary(settingsManager.loadFuel()))
        btnPlan.text = entry(
            R.string.plan_title,
            settingsManager.activePlanName?.takeIf { settingsManager.activePlanId != null && it.isNotBlank() }
                ?: getString(R.string.plan_none)
        )
    }

    /** Knopf mit Überschrift und kleiner Zeile darunter. */
    private fun entry(title: Int, summary: String, warn: Boolean = false): CharSequence {
        val head = getString(title)
        return SpannableString("$head\n$summary").apply {
            val from = head.length + 1
            setSpan(RelativeSizeSpan(0.8f), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val color = getColor(if (warn) R.color.accent_orange else R.color.text_secondary)
            setSpan(ForegroundColorSpan(color), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun showLiveCard() {
        val status = RollingPowerExtension.liveStatus
        val live = status?.live
        if (status == null || (!status.rideActive && live == null)) {
            cardLive.visibility = View.GONE
            return
        }
        cardLive.visibility = View.VISIBLE
        rowSegments.visibility = if (status.rideActive && status.mode == PacingMode.PLAN) View.VISIBLE else View.GONE
        if (!status.rideActive) {
            tvLiveTitle.setText(R.string.section_course)
            tvLiveStatus.text = LiveTexts(this, formatter).course(live!!)
            return
        }
        tvLiveTitle.setText(R.string.section_live_control)
        val target = (live?.targetWatts ?: status.activeSegment?.targetWatts)?.let { "$it W" } ?: "---"
        val skip = when {
            status.skipOffset > 0 -> " [+${status.skipOffset}]"
            status.skipOffset < 0 -> " [${status.skipOffset}]"
            else -> ""
        }
        val reserve = status.wPrimePercent?.takeIf { it.isFinite() }
            ?.let { "${it.coerceIn(0.0, 100.0).roundToInt()} %" } ?: "—"
        tvLiveStatus.text =
            getString(R.string.live_status_fmt, formatter.formatDistance(status.progressKm), target + skip, reserve) +
            if (status.offRoute) " · OFF-ROUTE" else ""
        btnSegmentAuto.isEnabled = status.skipOffset != 0
        btnSegmentAuto.alpha = if (status.skipOffset != 0) 1f else 0.45f
    }

    private fun hintOf(mode: PacingMode): Int = when (mode) {
        PacingMode.AUTO -> R.string.mode_auto_hint
        PacingMode.TIME_TRIAL -> R.string.mode_time_trial_hint
        PacingMode.RACE -> R.string.mode_race_hint
        PacingMode.PLAN -> R.string.mode_plan_hint
    }

    companion object {
        private const val CARD_REFRESH_MS = 1_000L

        private val MODE_BUTTONS = mapOf(
            PacingMode.AUTO to R.id.rb_mode_auto,
            PacingMode.TIME_TRIAL to R.id.rb_mode_time_trial,
            PacingMode.RACE to R.id.rb_mode_race,
            PacingMode.PLAN to R.id.rb_mode_plan
        )
    }
}
