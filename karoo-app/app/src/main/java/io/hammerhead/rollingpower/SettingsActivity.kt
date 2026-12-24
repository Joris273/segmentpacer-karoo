package io.hammerhead.rollingpower

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.hammerhead.rollingpower.data.SettingsManager
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import io.hammerhead.rollingpower.pacing.DistanceParser
import io.hammerhead.rollingpower.pacing.SegmentValidator
import io.hammerhead.rollingpower.ui.SegmentAdapter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

class SettingsActivity : BaseSettingsActivity() {

    private lateinit var loadedSettings: AppSettings
    private lateinit var segmentAdapter: SegmentAdapter

    private lateinit var cardLiveControl: LinearLayout
    private lateinit var tvLiveStatus: TextView
    private lateinit var btnLivePrev: Button
    private lateinit var btnLiveAuto: Button
    private lateinit var btnLiveNext: Button

    private lateinit var etRollingWindow: EditText
    private lateinit var btnPreset60: Button
    private lateinit var btnPreset180: Button
    private lateinit var btnPreset300: Button
    private lateinit var rbMetricRolling: RadioButton
    private lateinit var rbMetric3s: RadioButton
    private lateinit var rbMetricSegment: RadioButton
    private lateinit var rbDistRide: RadioButton
    private lateinit var rbDistRoute: RadioButton
    private lateinit var etUpperTolerance: EditText
    private lateinit var etLowerTolerance: EditText
    private lateinit var etDebounceSeconds: EditText
    private lateinit var btnAddSegment: Button
    private lateinit var rvSegments: RecyclerView
    private lateinit var btnSave: Button
    private lateinit var btnOpenHydration: Button
    private lateinit var btnOpenNutrition: Button
    private lateinit var btnOpenPlans: Button
    private lateinit var btnOpenAthlete: Button
    private lateinit var tvActivePlan: TextView
    private lateinit var cbDiagnostics: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        initViews()
        setupListeners()
        loadedSettings = settingsManager.loadSettings()
        populateUI()
        handleFocusRequest(intent)
    }

    /** `launchMode="singleTop"`: Ein erneuter Start landet hier, nicht in [onCreate]. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleFocusRequest(intent)
    }

    private fun handleFocusRequest(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_FOCUS_SEGMENTS, false) != true) return
        intent.removeExtra(EXTRA_FOCUS_SEGMENTS)
        val scroll = findViewById<ScrollView>(R.id.sv_settings)
        val heading = findViewById<TextView>(R.id.tv_segments_heading)
        scroll.post { scroll.smoothScrollTo(0, heading.top) }
    }

    override fun onResume() {
        super.onResume()
        reloadIfChanged()
        updateButtonSummaries()
        updateLiveControl()
        cbDiagnostics.isChecked = settingsManager.diagnosticsEnabled
    }

    override fun onSettingsChanged() {
        reloadIfChanged()
        updateButtonSummaries()
    }

    private fun reloadIfChanged() {
        showActivePlan()
        val fresh = settingsManager.loadSettings()
        if (fresh == loadedSettings) return

        if (hasUnsavedChanges()) {
            loadedSettings = loadedSettings.copy(
                hydration = fresh.hydration,
                nutrition = fresh.nutrition
            )
        } else {
            loadedSettings = fresh
            populateUI()
        }
    }

    override fun onUnitChanged() {
        segmentAdapter.formatter = formatter
        updateLiveControl()
    }

    override fun onActivePlanChanged() = showActivePlan()

    private fun showActivePlan() {
        val name = settingsManager.activePlanName
        if (settingsManager.activePlanId != null && !name.isNullOrBlank()) {
            tvActivePlan.text = getString(R.string.active_plan_fmt, name)
            tvActivePlan.setTextColor(getColor(R.color.accent_green))
        } else {
            tvActivePlan.setText(R.string.active_plan_none)
            tvActivePlan.setTextColor(getColor(R.color.text_secondary))
        }
    }

    /** Zeigt Status-Kurzinfos direkt auf den Einstiegsknöpfen, ohne dass man sie öffnen muss. */
    private fun updateButtonSummaries() {
        val settings = settingsManager.loadSettings()
        btnOpenHydration.text = if (settings.hydration.enabled) {
            getString(R.string.btn_open_hydration_on_fmt, settings.hydration.intervalMinutes)
        } else {
            getString(R.string.btn_open_hydration)
        }
        btnOpenNutrition.text = if (settings.nutrition.enabled && settings.nutrition.points.isNotEmpty()) {
            getString(R.string.btn_open_nutrition_on_fmt, settings.nutrition.points.size)
        } else {
            getString(R.string.btn_open_nutrition)
        }
        val athlete = settingsManager.loadAthlete()
        btnOpenAthlete.text = if (athlete.isConfigured) {
            val kj = String.format(Locale.GERMANY, "%.1f", athlete.wPrimeJoule / 1000.0)
                .removeSuffix(",0")
            getString(R.string.btn_open_athlete_on_fmt, athlete.criticalPowerWatts, kj)
        } else {
            getString(R.string.btn_open_athlete)
        }
    }

    private fun updateLiveControl() {
        val status = RollingPowerExtension.liveStatus
        if (status == null || !status.rideActive) {
            cardLiveControl.visibility = View.GONE
            return
        }
        cardLiveControl.visibility = View.VISIBLE
        val distText = formatter.formatDistance(status.progressKm)
        val segText = status.activeSegment?.let { seg ->
            val skip = if (status.skipOffset != 0) {
                val signed = if (status.skipOffset > 0) "+${status.skipOffset}" else "${status.skipOffset}"
                " [$signed]"
            } else {
                ""
            }
            "${seg.targetWatts} W$skip"
        } ?: "---"
        val wPrimeText = status.wPrimePercent?.takeIf { it.isFinite() }
            ?.let { "${it.coerceIn(0.0, 100.0).roundToInt()} %" } ?: "—"
        val suffix = if (status.offRoute) " · OFF-ROUTE" else ""
        tvLiveStatus.text = getString(R.string.live_status_fmt, distText, segText, wPrimeText) + suffix
        btnLiveAuto.isEnabled = status.skipOffset != 0
        btnLiveAuto.alpha = if (status.skipOffset != 0) 1f else 0.45f
    }

    private fun initViews() {
        cardLiveControl = findViewById(R.id.card_live_control)
        tvLiveStatus = findViewById(R.id.tv_live_status)
        btnLivePrev = findViewById(R.id.btn_live_seg_prev)
        btnLiveAuto = findViewById(R.id.btn_live_seg_auto)
        btnLiveNext = findViewById(R.id.btn_live_seg_next)

        etRollingWindow = findViewById(R.id.et_rolling_window)
        btnPreset60 = findViewById(R.id.btn_preset_60)
        btnPreset180 = findViewById(R.id.btn_preset_180)
        btnPreset300 = findViewById(R.id.btn_preset_300)
        rbMetricRolling = findViewById(R.id.rb_metric_rolling)
        rbMetric3s = findViewById(R.id.rb_metric_3s)
        rbMetricSegment = findViewById(R.id.rb_metric_segment)
        rbDistRide = findViewById(R.id.rb_dist_ride)
        rbDistRoute = findViewById(R.id.rb_dist_route)
        etUpperTolerance = findViewById(R.id.et_upper_tolerance)
        etLowerTolerance = findViewById(R.id.et_lower_tolerance)
        etDebounceSeconds = findViewById(R.id.et_debounce_seconds)
        btnAddSegment = findViewById(R.id.btn_add_segment)
        rvSegments = findViewById(R.id.rv_segments)
        btnSave = findViewById(R.id.btn_save)
        btnOpenHydration = findViewById(R.id.btn_open_hydration)
        btnOpenNutrition = findViewById(R.id.btn_open_nutrition)
        btnOpenPlans = findViewById(R.id.btn_open_plans)
        btnOpenAthlete = findViewById(R.id.btn_open_athlete)
        tvActivePlan = findViewById(R.id.tv_active_plan)
        cbDiagnostics = findViewById(R.id.cb_diagnostics)

        segmentAdapter = SegmentAdapter(
            onEdit = { segment -> showEditSegmentDialog(segment) },
            onDelete = { segment ->
                segmentAdapter.setSegments(segmentAdapter.getItems().filter { it.id != segment.id })
            }
        )
        rvSegments.layoutManager = LinearLayoutManager(this)
        rvSegments.adapter = segmentAdapter
    }

    private fun setupListeners() {
        btnLivePrev.setOnClickListener { triggerLiveSegmentAction(RollingPowerExtension.ACTION_SEGMENT_PREVIOUS) }
        btnLiveAuto.setOnClickListener { triggerLiveSegmentAction(RollingPowerExtension.ACTION_SEGMENT_REANCHOR) }
        btnLiveNext.setOnClickListener { triggerLiveSegmentAction(RollingPowerExtension.ACTION_SEGMENT_NEXT) }

        btnPreset60.setOnClickListener { etRollingWindow.setText("60") }
        btnPreset180.setOnClickListener { etRollingWindow.setText("180") }
        btnPreset300.setOnClickListener { etRollingWindow.setText("300") }
        btnAddSegment.setOnClickListener { showEditSegmentDialog(null) }
        btnSave.setOnClickListener { attemptSave() }
        btnOpenHydration.setOnClickListener {
            startActivity(Intent(this, HydrationSettingsActivity::class.java))
        }
        btnOpenNutrition.setOnClickListener {
            startActivity(Intent(this, NutritionSettingsActivity::class.java))
        }
        btnOpenPlans.setOnClickListener {
            startActivity(Intent(this, PlanLibraryActivity::class.java))
        }
        btnOpenAthlete.setOnClickListener {
            startActivity(Intent(this, AthleteSettingsActivity::class.java))
        }
        tvActivePlan.setOnClickListener {
            startActivity(Intent(this, PlanLibraryActivity::class.java))
        }
        cbDiagnostics.setOnCheckedChangeListener { _, checked ->
            if (checked != settingsManager.diagnosticsEnabled) {
                settingsManager.diagnosticsEnabled = checked
            }
        }
    }

    private fun triggerLiveSegmentAction(actionId: String) {
        if (RollingPowerExtension.dispatchLiveAction(actionId)) {
            cardLiveControl.postDelayed({ updateLiveControl() }, 150L)
        }
    }

    private fun populateUI() {
        etRollingWindow.setText(loadedSettings.rollingWindowSeconds.toString())
        rbMetricRolling.isChecked = loadedSettings.referenceMetric == ReferenceMetric.ROLLING_POWER
        rbMetric3s.isChecked = loadedSettings.referenceMetric == ReferenceMetric.SMOOTHED_3S
        rbMetricSegment.isChecked =
            loadedSettings.referenceMetric == ReferenceMetric.SEGMENT_ROLLING
        rbDistRoute.isChecked = loadedSettings.distanceBasis == DistanceBasis.ROUTE_DISTANCE
        rbDistRide.isChecked = !rbDistRoute.isChecked
        etUpperTolerance.setText(loadedSettings.upperToleranceWatts.toString())
        etLowerTolerance.setText(loadedSettings.lowerToleranceWatts.toString())
        etDebounceSeconds.setText(loadedSettings.debounceSeconds.toString())
        segmentAdapter.setSegments(loadedSettings.segments)
    }

    // ------------------------------------------------------------------
    // Segment-Dialog
    // ------------------------------------------------------------------

    private fun showEditSegmentDialog(existing: PacingSegment?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_segment, null)
        val tvTitle = view.findViewById<TextView>(R.id.tv_dialog_title)
        val tvStartLabel = view.findViewById<TextView>(R.id.tv_dialog_start_label)
        val tvEndLabel = view.findViewById<TextView>(R.id.tv_dialog_end_label)
        val etStart = view.findViewById<EditText>(R.id.et_dialog_start_km)
        val etEnd = view.findViewById<EditText>(R.id.et_dialog_end_km)
        val etWatts = view.findViewById<EditText>(R.id.et_dialog_target_watts)
        val etFloor = view.findViewById<EditText>(R.id.et_dialog_wprime_floor)

        val unitLabel = formatter.distanceLabel
        tvStartLabel.text = getString(R.string.label_start_unit_fmt, unitLabel)
        tvEndLabel.text = getString(R.string.label_end_unit_fmt, unitLabel)

        val originalStartKm: Double
        val originalEndKm: Double
        if (existing != null) {
            tvTitle.setText(R.string.dialog_edit_segment_title)
            originalStartKm = existing.startKm
            originalEndKm = existing.endKm
            etWatts.setText(existing.targetWatts.toString())
            etFloor.setText(existing.wPrimeFloorPercent?.toString().orEmpty())
        } else {
            tvTitle.setText(R.string.dialog_add_segment_title)
            originalStartKm = segmentAdapter.getItems().maxOfOrNull { it.endKm } ?: 0.0
            originalEndKm = originalStartKm + DEFAULT_SEGMENT_LENGTH_KM
            etWatts.setText(DEFAULT_TARGET_WATTS.toString())
        }
        val shownStart = formatter.formatValue(originalStartKm)
        val shownEnd = formatter.formatValue(originalEndKm)
        etStart.setText(shownStart)
        etEnd.setText(shownEnd)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton(R.string.btn_ok, null)
            .setNegativeButton(R.string.btn_cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val startKm = DistanceParser.resolveEdited(
                    originalStartKm, shownStart, etStart.text.toString(), formatter
                )
                if (startKm == null) {
                    toast(R.string.error_invalid_start); return@setOnClickListener
                }
                // Audit M4: Negative Startdistanz explizit ablehnen (wie im PC-Planer).
                if (startKm < 0.0) {
                    toast(R.string.error_negative_distance); return@setOnClickListener
                }
                val endKm = DistanceParser.resolveEdited(
                    originalEndKm, shownEnd, etEnd.text.toString(), formatter
                )
                if (endKm == null) {
                    toast(R.string.error_invalid_end); return@setOnClickListener
                }
                val watts = etWatts.text.toString().trim().toIntOrNull()
                if (watts == null) {
                    toast(R.string.error_invalid_watts); return@setOnClickListener
                }
                if (watts < 0) {
                    toast(R.string.error_negative_watts); return@setOnClickListener
                }
                if (watts > SegmentValidator.MAX_TARGET_WATTS) {
                    toast(
                        getString(
                            R.string.error_watts_too_high_fmt,
                            SegmentValidator.MAX_TARGET_WATTS
                        )
                    )
                    return@setOnClickListener
                }
                if (endKm <= startKm) {
                    toast(R.string.error_end_before_start); return@setOnClickListener
                }
                val floorText = etFloor.text.toString().trim()
                val floor = if (floorText.isEmpty()) null else floorText.toIntOrNull()
                if (floorText.isNotEmpty() && (floor == null || floor !in 1..100)) {
                    toast(R.string.error_invalid_wprime_floor); return@setOnClickListener
                }

                val updated = segmentAdapter.getItems().toMutableList()
                if (existing != null) {
                    val index = updated.indexOfFirst { it.id == existing.id }
                    if (index >= 0) {
                        updated[index] = existing.copy(
                            startKm = startKm,
                            endKm = endKm,
                            targetWatts = watts,
                            wPrimeFloorPercent = floor
                        )
                    }
                } else {
                    updated += PacingSegment(
                        id = UUID.randomUUID().toString(),
                        startKm = startKm,
                        endKm = endKm,
                        targetWatts = watts,
                        wPrimeFloorPercent = floor
                    )
                }
                segmentAdapter.setSegments(updated)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    // ------------------------------------------------------------------
    // Speichern
    // ------------------------------------------------------------------

    /**
     * Audit M4: Explizite Bereichsprüfung über `readIntInRange` statt stiller Defaults bei
     * leeren oder ungültigen Eingaben.
     */
    private fun readForm(showErrors: Boolean): AppSettings? {
        val window = if (showErrors) {
            readIntInRange(
                etRollingWindow.text.toString(),
                SettingsManager.MIN_WINDOW_SECONDS,
                SettingsManager.MAX_WINDOW_SECONDS,
                R.string.error_invalid_window_fmt
            ) ?: return null
        } else {
            etRollingWindow.text.toString().trim().toIntOrNull()
                ?.takeIf { it in SettingsManager.MIN_WINDOW_SECONDS..SettingsManager.MAX_WINDOW_SECONDS }
                ?: return null
        }

        val upper = if (showErrors) {
            readIntInRange(
                etUpperTolerance.text.toString(),
                0,
                MAX_TOLERANCE_WATTS,
                R.string.error_invalid_tolerance_fmt
            ) ?: return null
        } else {
            etUpperTolerance.text.toString().trim().toIntOrNull()
                ?.takeIf { it in 0..MAX_TOLERANCE_WATTS }
                ?: return null
        }

        val lower = if (showErrors) {
            readIntInRange(
                etLowerTolerance.text.toString(),
                0,
                MAX_TOLERANCE_WATTS,
                R.string.error_invalid_tolerance_fmt
            ) ?: return null
        } else {
            etLowerTolerance.text.toString().trim().toIntOrNull()
                ?.takeIf { it in 0..MAX_TOLERANCE_WATTS }
                ?: return null
        }

        val debounce = if (showErrors) {
            readIntInRange(
                etDebounceSeconds.text.toString(),
                0,
                MAX_DEBOUNCE_SECONDS,
                R.string.error_invalid_debounce_fmt
            ) ?: return null
        } else {
            etDebounceSeconds.text.toString().trim().toIntOrNull()
                ?.takeIf { it in 0..MAX_DEBOUNCE_SECONDS }
                ?: return null
        }

        return AppSettings(
            rollingWindowSeconds = window,
            referenceMetric = when {
                rbMetricRolling.isChecked -> ReferenceMetric.ROLLING_POWER
                rbMetricSegment.isChecked -> ReferenceMetric.SEGMENT_ROLLING
                else -> ReferenceMetric.SMOOTHED_3S
            },
            distanceBasis = if (rbDistRoute.isChecked) {
                DistanceBasis.ROUTE_DISTANCE
            } else {
                DistanceBasis.RIDE_DISTANCE
            },
            upperToleranceWatts = upper,
            lowerToleranceWatts = lower,
            debounceSeconds = debounce,
            segments = segmentAdapter.getItems(),
            hydration = loadedSettings.hydration,
            nutrition = loadedSettings.nutrition
        )
    }

    private fun attemptSave() {
        val settings = readForm(showErrors = true) ?: return
        checkSegments(settings.segments) { persist(settings) }
    }

    private fun persist(settings: AppSettings) {
        saveSettingsAndPlan(settings)
        loadedSettings = settingsManager.loadSettings()
        populateUI()
        updateButtonSummaries()
        toast(R.string.settings_saved)
    }

    override fun hasUnsavedChanges(): Boolean {
        val form = readForm(showErrors = false) ?: return true
        return form != loadedSettings.copy(
            segments = loadedSettings.segments.sortedBy { it.startKm }
        )
    }

    companion object {
        private const val DEFAULT_SEGMENT_LENGTH_KM = 10.0
        private const val DEFAULT_TARGET_WATTS = 220
        private const val MAX_TOLERANCE_WATTS = 1000
        private const val MAX_DEBOUNCE_SECONDS = 600

        /** Bittet den Screen, direkt zu den Segmenten zu springen (siehe PlanLibraryActivity). */
        const val EXTRA_FOCUS_SEGMENTS = "focus_segments"
    }
}
