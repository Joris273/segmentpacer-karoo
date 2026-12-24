package io.hammerhead.rollingpower

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.hammerhead.rollingpower.alerts.AlertFactory
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.pacing.DistanceParser
import io.hammerhead.rollingpower.ui.NutritionAdapter
import java.util.UUID
import kotlin.math.abs

class NutritionSettingsActivity : BaseSettingsActivity() {

    private lateinit var loaded: NutritionSettings
    private lateinit var adapter: NutritionAdapter

    private lateinit var cbEnabled: CheckBox
    private lateinit var etAlertSeconds: EditText
    private lateinit var cbSound: CheckBox
    private lateinit var cbRepeat: CheckBox
    private lateinit var btnAdd: Button
    private lateinit var rvPoints: RecyclerView
    private lateinit var btnTestNormal: Button
    private lateinit var btnTestCaffeine: Button
    private lateinit var btnSave: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_nutrition)

        cbEnabled = findViewById(R.id.cb_nutrition_enabled)
        etAlertSeconds = findViewById(R.id.et_nutrition_alert_seconds)
        cbSound = findViewById(R.id.cb_nutrition_sound)
        cbRepeat = findViewById(R.id.cb_gel_repeat)
        btnAdd = findViewById(R.id.btn_add_point)
        rvPoints = findViewById(R.id.rv_points)
        btnTestNormal = findViewById(R.id.btn_test_gel_normal)
        btnTestCaffeine = findViewById(R.id.btn_test_gel_caffeine)
        btnSave = findViewById(R.id.btn_save_nutrition)

        adapter = NutritionAdapter(
            onEdit = { point -> showPointDialog(point) },
            onDelete = { point ->
                adapter.setPoints(adapter.getItems().filter { it.id != point.id })
            }
        )
        rvPoints.layoutManager = LinearLayoutManager(this)
        rvPoints.adapter = adapter

        loaded = settingsManager.loadSettings().nutrition
        populate()

        btnAdd.setOnClickListener { showPointDialog(null) }
        btnTestNormal.setOnClickListener { sendTestAlert(GelType.NORMAL) }
        btnTestCaffeine.setOnClickListener { sendTestAlert(GelType.CAFFEINE) }
        btnSave.setOnClickListener { save() }
    }

    override fun onSettingsChanged() {
        // Audit M4: Externe Plan-Aktivierung übernehmen, solange keine ungespeicherten
        // lokalen Änderungen vorliegen.
        val fresh = settingsManager.loadSettings().nutrition
        if (fresh != loaded && !hasUnsavedChanges()) {
            loaded = fresh
            populate()
        }
    }

    /** Nimmt die Distanz des ersten passenden Punktes, damit die Meldung aussieht wie die echte. */
    private fun sendTestAlert(type: GelType) {
        val seconds = etAlertSeconds.text.toString().trim().toIntOrNull()
            ?.coerceIn(HydrationSettings.MIN_ALERT_SECONDS, HydrationSettings.MAX_ALERT_SECONDS)
            ?: loaded.alertSeconds
        val sampleKm = adapter.getItems().firstOrNull { it.type == type }?.atKm
            ?: SAMPLE_DISTANCE_KM

        sendTestAlert(
            AlertFactory.gel(
                context = this,
                id = "nutrition_test_${System.currentTimeMillis()}",
                type = type,
                where = formatter.formatDistance(sampleKm),
                skippedCount = 0,
                alertSeconds = seconds
            ),
            AlertFactory.beepForGel(type).takeIf { cbSound.isChecked }
        )
    }

    override fun onUnitChanged() {
        adapter.formatter = formatter
    }

    private fun populate() {
        cbEnabled.isChecked = loaded.enabled
        etAlertSeconds.setText(loaded.alertSeconds.toString())
        cbSound.isChecked = loaded.soundEnabled
        cbRepeat.isChecked = settingsManager.gelRepeatEnabled
        adapter.setPoints(loaded.points)
    }

    // ------------------------------------------------------------------
    // Punkt-Dialog
    // ------------------------------------------------------------------

    private fun showPointDialog(existing: NutritionPoint?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_nutrition_point, null)
        val tvTitle = view.findViewById<TextView>(R.id.tv_point_dialog_title)
        val tvLabel = view.findViewById<TextView>(R.id.tv_point_distance_label)
        val etDistance = view.findViewById<EditText>(R.id.et_point_distance)
        val rbNormal = view.findViewById<RadioButton>(R.id.rb_gel_normal)
        val rbCaffeine = view.findViewById<RadioButton>(R.id.rb_gel_caffeine)

        tvLabel.text = getString(R.string.label_point_distance_fmt, formatter.distanceLabel)

        // Unverändert gelassene Distanz behält ihren Originalwert in voller Genauigkeit
        // (siehe DistanceParser.resolveEdited) — sonst würde schon das Umschalten des
        // Gel-Typs einen am PC gesetzten Punkt auf eine Nachkommastelle verschieben.
        val originalKm = if (existing != null) {
            tvTitle.setText(R.string.dialog_edit_point_title)
            rbCaffeine.isChecked = existing.type == GelType.CAFFEINE
            rbNormal.isChecked = !rbCaffeine.isChecked
            existing.atKm
        } else {
            tvTitle.setText(R.string.dialog_add_point_title)
            rbNormal.isChecked = true
            (adapter.getItems().maxOfOrNull { it.atKm } ?: 0.0) + DEFAULT_SPACING_KM
        }
        val shownDistance = formatter.formatValue(originalKm)
        etDistance.setText(shownDistance)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton(R.string.btn_ok, null)
            .setNegativeButton(R.string.btn_cancel, null)
            .create()

        // Der Standard-Listener schließt den Dialog immer; hier bleibt er bei ungültiger
        // Eingabe offen, damit nichts stillschweigend verloren geht.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val atKm = DistanceParser.resolveEdited(
                    originalKm, shownDistance, etDistance.text.toString(), formatter
                )
                if (atKm == null) {
                    toast(R.string.error_invalid_distance); return@setOnClickListener
                }
                if (atKm < 0.0) {
                    toast(R.string.error_negative_distance); return@setOnClickListener
                }

                val others = adapter.getItems().filter { it.id != existing?.id }
                if (others.any { abs(it.atKm - atKm) < DUPLICATE_EPSILON_KM }) {
                    toast(R.string.error_duplicate_distance); return@setOnClickListener
                }

                val type = if (rbCaffeine.isChecked) GelType.CAFFEINE else GelType.NORMAL
                val updated = others + NutritionPoint(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    atKm = atKm,
                    type = type
                )
                adapter.setPoints(updated)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    // ------------------------------------------------------------------
    // Speichern
    // ------------------------------------------------------------------

    private fun readForm(showErrors: Boolean): NutritionSettings? {
        val seconds = etAlertSeconds.text.toString().trim().toIntOrNull()
        val valid = seconds != null &&
            seconds >= HydrationSettings.MIN_ALERT_SECONDS &&
            seconds <= HydrationSettings.MAX_ALERT_SECONDS
        if (!valid) {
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
        return NutritionSettings(
            enabled = cbEnabled.isChecked,
            alertSeconds = seconds!!,
            soundEnabled = cbSound.isChecked,
            points = adapter.getItems()
        )
    }

    private fun save() {
        val nutrition = readForm(showErrors = true) ?: return
        val current = settingsManager.loadSettings()
        settingsManager.gelRepeatEnabled = cbRepeat.isChecked
        saveSettingsAndPlan(current.copy(nutrition = nutrition))
        loaded = settingsManager.loadSettings().nutrition
        populate()
        toast(R.string.settings_saved)
    }

    override fun hasUnsavedChanges(): Boolean {
        val form = readForm(showErrors = false) ?: return true
        return form != loaded.copy(points = loaded.points.sortedBy { it.atKm }) ||
            cbRepeat.isChecked != settingsManager.gelRepeatEnabled
    }

    companion object {
        private const val DEFAULT_SPACING_KM = 10.0

        /** Distanz in der Testmeldung, wenn noch kein Punkt dieses Typs angelegt ist. */
        private const val SAMPLE_DISTANCE_KM = 10.0

        /** Zwei Punkte innerhalb von 10 m gelten als derselbe. */
        private const val DUPLICATE_EPSILON_KM = 0.01
    }
}
