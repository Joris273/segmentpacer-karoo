package io.hammerhead.rollingpower

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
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
import java.util.UUID

class SettingsActivity : BaseSettingsActivity() {

    private lateinit var loadedSettings: AppSettings
    private lateinit var segmentAdapter: SegmentAdapter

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

    /**
     * Springt direkt zu den Segmenten, wenn die Plan-Bibliothek zum Bearbeiten hierher
     * geschickt hat.
     *
     * Ohne das landet man oben im Screen, die Segmente stehen weit unten — und es sah aus,
     * als hätte „Bearbeiten" den Plan nur aktiviert.
     */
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
        cbDiagnostics.isChecked = settingsManager.diagnosticsEnabled
    }

    override fun onSettingsChanged() = reloadIfChanged()

    private fun reloadIfChanged() {
        showActivePlan()
        val fresh = settingsManager.loadSettings()
        if (fresh == loadedSettings) return

        if (hasUnsavedChanges()) {
            // Der Nutzer bearbeitet gerade Felder — die dürfen nicht unter der Hand
            // ersetzt werden. Nur die Bereiche übernehmen, die dieser Screen nicht
            // verwaltet, damit ein späteres Speichern sie nicht zurückschreibt.
            loadedSettings = loadedSettings.copy(
                hydration = fresh.hydration,
                nutrition = fresh.nutrition
            )
        } else {
            // Nichts angefasst: extern geänderte Werte vollständig übernehmen. Wichtig
            // nach dem Aktivieren eines Plans — sonst stünden hier noch die alten
            // Segmente und würden beim nächsten Speichern den Plan überschreiben.
            loadedSettings = fresh
            populateUI()
        }
    }

    override fun onUnitChanged() {
        segmentAdapter.formatter = formatter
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

    private fun initViews() {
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
        // Wirkt sofort und unabhängig vom Plan-Speichern: Der Testmodus ist eine
        // Geräteeinstellung und gehört nicht zum Plan.
        cbDiagnostics.setOnCheckedChangeListener { _, checked ->
            if (checked != settingsManager.diagnosticsEnabled) {
                settingsManager.diagnosticsEnabled = checked
            }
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

        // Vorbelegung merken: Unverändert gelassene Felder behalten beim Speichern ihren
        // Originalwert in voller Genauigkeit (siehe DistanceParser.resolveEdited).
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
            // Auch bei einem neuen Segment exakt an das bisherige Ende anschließen — sonst
            // entstünde durch die Rundung der Anzeige eine Scheinlücke zum Vorgänger.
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

        // Der Standard-Listener schließt den Dialog IMMER. In v1 ging bei ungültiger
        // Eingabe deshalb die komplette Eingabe verloren. Hier bleibt der Dialog offen,
        // bis die Werte stimmen.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                // Akzeptiert Komma und Punkt; null statt eines stillen 0.0-Defaults.
                // Unveränderte Felder behalten ihren Originalwert in voller Genauigkeit.
                val startKm = DistanceParser.resolveEdited(
                    originalStartKm, shownStart, etStart.text.toString(), formatter
                )
                if (startKm == null) {
                    toast(R.string.error_invalid_start); return@setOnClickListener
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
                if (endKm <= startKm) {
                    toast(R.string.error_end_before_start); return@setOnClickListener
                }
                // Leer heißt "keine Vorgabe" — nur eine gefüllte Zeile muss stimmen.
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
                            targetWatts = watts.coerceAtLeast(0),
                            wPrimeFloorPercent = floor
                        )
                    }
                } else {
                    updated += PacingSegment(
                        id = UUID.randomUUID().toString(),
                        startKm = startKm,
                        endKm = endKm,
                        targetWatts = watts.coerceAtLeast(0),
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

    private fun currentSettings(): AppSettings = AppSettings(
        rollingWindowSeconds = (etRollingWindow.text.toString().trim().toIntOrNull() ?: 180)
            .coerceIn(SettingsManager.MIN_WINDOW_SECONDS, SettingsManager.MAX_WINDOW_SECONDS),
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
        upperToleranceWatts = (etUpperTolerance.text.toString().trim().toIntOrNull() ?: 10)
            .coerceAtLeast(0),
        lowerToleranceWatts = (etLowerTolerance.text.toString().trim().toIntOrNull() ?: 10)
            .coerceAtLeast(0),
        debounceSeconds = (etDebounceSeconds.text.toString().trim().toIntOrNull() ?: 3)
            .coerceAtLeast(0),
        segments = segmentAdapter.getItems(),
        // Dieser Screen verwaltet die Erinnerungen nicht — unverändert durchreichen.
        hydration = loadedSettings.hydration,
        nutrition = loadedSettings.nutrition
    )

    private fun attemptSave() {
        val settings = currentSettings()
        // v1 prüfte nur end > start. Überlappungen wurden still nach Sortierreihenfolge
        // aufgelöst, Lücken führten unangekündigt zu "---".
        val issues = SegmentValidator.validate(settings.segments)
        if (issues.isEmpty()) {
            persist(settings)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.warn_title)
            .setMessage(issues.joinToString("\n\n") { describe(it) })
            .setPositiveButton(R.string.warn_save_anyway) { _, _ -> persist(settings) }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun describe(issue: SegmentValidator.Issue): String = when (issue) {
        is SegmentValidator.Issue.Invalid ->
            getString(R.string.error_end_before_start)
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
    }

    private fun persist(settings: AppSettings) {
        saveSettingsAndPlan(settings)
        loadedSettings = settingsManager.loadSettings()
        populateUI()
        toast(R.string.settings_saved)
    }

    override fun hasUnsavedChanges(): Boolean =
        currentSettings() != loadedSettings.copy(
            segments = loadedSettings.segments.sortedBy { it.startKm }
        )

    companion object {
        private const val DEFAULT_SEGMENT_LENGTH_KM = 10.0
        private const val DEFAULT_TARGET_WATTS = 220

        /** Bittet den Screen, direkt zu den Segmenten zu springen (siehe PlanLibraryActivity). */
        const val EXTRA_FOCUS_SEGMENTS = "focus_segments"
    }
}
