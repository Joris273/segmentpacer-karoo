package io.hammerhead.rollingpower

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.hammerhead.rollingpower.data.Plan
import io.hammerhead.rollingpower.data.PlanLibrary
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.pacing.SegmentValidator
import io.hammerhead.rollingpower.ui.PlanAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID

/**
 * Verwaltung der gespeicherten Pläne.
 *
 * „Aktivieren" schreibt den Plan über den [io.hammerhead.rollingpower.data.SettingsManager]
 * in die Preferences. Der Extension-Service übernimmt ihn von dort über seinen bestehenden
 * Change-Listener — dieser Screen greift also nie in die laufende Pacing-Logik ein.
 *
 * Bearbeitet wird immer der aktive Plan: Die Einstellungs-Screens schreiben jede
 * gespeicherte Änderung automatisch in ihn zurück (siehe
 * [BaseSettingsActivity.saveSettingsAndPlan]).
 */
class PlanLibraryActivity : BaseSettingsActivity() {

    private lateinit var library: PlanLibrary
    private lateinit var adapter: PlanAdapter

    private lateinit var btnNewPlan: Button
    private lateinit var rvPlans: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var tvHint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_plans)

        library = PlanLibrary(applicationContext)

        btnNewPlan = findViewById(R.id.btn_new_plan)
        rvPlans = findViewById(R.id.rv_plans)
        tvEmpty = findViewById(R.id.tv_plans_empty)
        tvHint = findViewById(R.id.tv_plans_hint)

        adapter = PlanAdapter(
            onActivate = { entry -> confirmActivate(entry) },
            onEdit = { entry -> editPlan(entry) },
            onRename = { entry -> askRename(entry) },
            onDelete = { entry -> confirmDelete(entry) }
        )
        rvPlans.layoutManager = LinearLayoutManager(this)
        rvPlans.adapter = adapter

        tvHint.text = getString(R.string.plans_hint_fmt, library.directoryPath)
        btnNewPlan.setOnClickListener { askNewPlan() }
    }

    override fun onResume() {
        super.onResume()
        // Neu einlesen, weil das PC-Tool zwischenzeitlich Dateien abgelegt haben kann.
        refresh()
    }

    override fun onSettingsChanged() = refresh()

    /** Dieser Screen bearbeitet keine Formularfelder — es gibt nichts zu verwerfen. */
    override fun hasUnsavedChanges(): Boolean = false

    /**
     * Dateizugriff und JSON-Parsing laufen auf dem IO-Dispatcher, die Liste wird auf dem
     * Main-Thread übernommen. Bei ein paar Plänen à wenigen KB ist das kaum messbar, aber
     * Datei-I/O gehört grundsätzlich nicht auf den UI-Thread.
     */
    private fun refresh() {
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { library.list() }
            adapter.activePlanId = settingsManager.activePlanId
            adapter.submitList(entries)
            tvEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    // ------------------------------------------------------------------
    // Neuer Plan
    // ------------------------------------------------------------------

    private fun askNewPlan() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_new_plan, null)
        val etName = view.findViewById<EditText>(R.id.et_plan_name)
        val rbCopy = view.findViewById<RadioButton>(R.id.rb_plan_copy)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton(R.string.btn_create_plan, null)
            .setNegativeButton(R.string.btn_cancel, null)
            .create()

        fun confirm() {
            val name = etName.text.toString().trim()
            if (name.isEmpty()) {
                toast(R.string.error_plan_name_empty)
                return
            }
            val copyCurrent = rbCopy.isChecked
            lifecycleScope.launch {
                val taken = withContext(Dispatchers.IO) { library.isNameTaken(name) }
                if (taken) {
                    toast(getString(R.string.error_plan_name_taken_fmt, name))
                    return@launch
                }
                dialog.dismiss()
                createPlan(name, copyCurrent)
            }
        }

        etName.onEnter { confirm() }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { confirm() }
        }
        dialog.show()
    }

    /**
     * Legt den Plan an, aktiviert ihn und springt in die Einstellungen.
     *
     * „Leer" heißt ausdrücklich ohne Segmente: Der Default von [AppSettings] enthält
     * Beispielsegmente, die in einem neuen Plan wie echte Zielwatt aussähen.
     */
    private fun createPlan(name: String, copyCurrent: Boolean) {
        val settings = if (copyCurrent) {
            settingsManager.loadSettings()
        } else {
            AppSettings(segments = emptyList())
        }
        val plan = Plan(
            id = UUID.randomUUID().toString(),
            name = name,
            savedAtMillis = System.currentTimeMillis(),
            settings = settings
        )
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { library.save(plan) } }
            result
                .onSuccess {
                    if (activate(plan)) {
                        toast(getString(R.string.plan_created_fmt, plan.name))
                        // Zurück in die Einstellungen: Die übernehmen den frisch
                        // aktivierten Plan in onResume.
                        finish()
                    }
                }
                .onFailure { e ->
                    Timber.e(e, "Plan konnte nicht angelegt werden")
                    toast(
                        getString(R.string.plan_save_failed_fmt, e.message ?: "unbekannter Fehler")
                    )
                }
        }
    }

    // ------------------------------------------------------------------
    // Umbenennen
    // ------------------------------------------------------------------

    private fun askRename(entry: PlanLibrary.Entry) {
        val plan = entry.plan ?: return
        val input = EditText(this).apply {
            setHint(R.string.hint_plan_name)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            setPadding(40, 30, 40, 30)
            // Einzeilig mit "Fertig"-Taste: auf dem kleinen Display verdeckt die Tastatur
            // sonst den OK-Button, und die Zurück-Taste würde den ganzen Dialog verwerfen.
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(plan.name)
            setSelection(plan.name.length)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.dialog_rename_plan_title)
            .setView(input)
            .setPositiveButton(R.string.btn_ok, null)
            .setNegativeButton(R.string.btn_cancel, null)
            .create()

        fun confirm() {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                toast(R.string.error_plan_name_empty)
                return
            }
            if (name == plan.name) {
                dialog.dismiss()
                return
            }
            lifecycleScope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        if (library.isNameTaken(name, exceptId = plan.id)) {
                            RenameOutcome.Taken
                        } else {
                            library.rename(plan.id, name, System.currentTimeMillis())
                                ?.let { RenameOutcome.Done(it) }
                                ?: RenameOutcome.Missing
                        }
                    }
                }
                outcome
                    .onSuccess { result ->
                        when (result) {
                            RenameOutcome.Taken ->
                                toast(getString(R.string.error_plan_name_taken_fmt, name))
                            RenameOutcome.Missing -> {
                                toast(getString(R.string.plan_load_failed_fmt, plan.name))
                                dialog.dismiss()
                                refresh()
                            }
                            is RenameOutcome.Done -> {
                                if (settingsManager.activePlanId == plan.id) {
                                    settingsManager.activePlanName = result.plan.name
                                }
                                toast(getString(R.string.plan_renamed_fmt, result.plan.name))
                                dialog.dismiss()
                                refresh()
                            }
                        }
                    }
                    .onFailure { e ->
                        Timber.e(e, "Plan konnte nicht umbenannt werden")
                        toast(
                            getString(
                                R.string.plan_save_failed_fmt,
                                e.message ?: "unbekannter Fehler"
                            )
                        )
                    }
            }
        }

        input.onEnter { confirm() }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { confirm() }
        }
        dialog.show()
    }

    /**
     * Bestätigt den Dialog mit der ↵-Taste der Bildschirmtastatur.
     *
     * Am Karoo verifiziert: Trotz `imeOptions="actionDone"` meldet die Tastatur im Dialog
     * „Weiter" und springt nur zum nächsten Element. Deshalb zählen Fertig, Weiter und eine
     * echte Enter-Taste gleichermaßen.
     */
    private fun EditText.onEnter(action: () -> Unit) {
        setOnEditorActionListener { _, actionId, event ->
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER
            val isAction = actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_NEXT ||
                actionId == EditorInfo.IME_ACTION_GO
            if (!isAction && !isEnterKey) return@setOnEditorActionListener false
            // Eine Enter-Taste liefert Down und Up — nur einmal auslösen.
            if (event == null || event.action == KeyEvent.ACTION_DOWN) action()
            true
        }
    }

    private sealed interface RenameOutcome {
        object Taken : RenameOutcome
        object Missing : RenameOutcome
        data class Done(val plan: Plan) : RenameOutcome
    }

    // ------------------------------------------------------------------
    // Aktivieren und Löschen
    // ------------------------------------------------------------------

    /**
     * Bearbeiten heißt: Plan aktivieren und in die Einstellungen springen.
     *
     * Die Einstellungsseiten arbeiten immer auf der aktiven Konfiguration und schreiben
     * jede gespeicherte Änderung in den aktiven Plan zurück — ein eigener Editor je Plan
     * wäre eine zweite, leicht abweichende Oberfläche für dieselbe Sache.
     */
    private fun editPlan(entry: PlanLibrary.Entry) {
        val plan = entry.plan ?: return
        if (!activate(plan)) return
        toast(getString(R.string.plan_edit_hint_fmt, plan.name))
        // Direkt zu den Segmenten: Sonst landet man oben im Einstellungs-Screen, die
        // Segmente stehen weit unten, und „Bearbeiten“ sieht aus wie bloßes Aktivieren.
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_FOCUS_SEGMENTS, true)
        )
        finish()
    }

    private fun confirmActivate(entry: PlanLibrary.Entry) {
        val plan = entry.plan ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.plan_activate_title)
            .setMessage(getString(R.string.plan_activate_message_fmt, plan.name))
            .setPositiveButton(R.string.btn_activate) { _, _ -> checkAndActivate(plan) }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun checkAndActivate(plan: Plan) {
        // Erst prüfen, dann schreiben: ein Plan mit überlappenden Segmenten darf nicht
        // unbemerkt aktiv werden, denn das Ergebnis wären stille Falschvorgaben.
        val issues = SegmentValidator.validate(plan.settings.segments)
        if (issues.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.warn_title)
                .setMessage(describe(issues))
                .setPositiveButton(R.string.warn_save_anyway) { _, _ -> activateWithToast(plan) }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
            return
        }
        activateWithToast(plan)
    }

    private fun activateWithToast(plan: Plan) {
        if (activate(plan)) {
            toast(getString(R.string.plan_activated_fmt, plan.name))
            refresh()
        }
    }

    /**
     * Übernimmt den Plan als aktive Konfiguration.
     *
     * Bewusst [settingsManager] direkt statt [saveSettingsAndPlan]: Der Inhalt kommt hier
     * gerade aus dem Plan, ein Zurückschreiben wäre ein sinnloser zweiter Schreibvorgang.
     */
    private fun activate(plan: Plan): Boolean = try {
        settingsManager.saveSettings(plan.settings)
        settingsManager.activePlanName = plan.name
        settingsManager.activePlanId = plan.id
        true
    } catch (e: Exception) {
        Timber.e(e, "Plan konnte nicht aktiviert werden")
        toast(getString(R.string.plan_load_failed_fmt, e.message ?: "unbekannter Fehler"))
        false
    }

    private fun describe(issues: List<SegmentValidator.Issue>): String =
        issues.joinToString("\n\n") { issue ->
            when (issue) {
                is SegmentValidator.Issue.Invalid -> getString(R.string.error_end_before_start)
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
        }

    private fun confirmDelete(entry: PlanLibrary.Entry) {
        val label = entry.plan?.name ?: entry.file.name
        AlertDialog.Builder(this)
            .setTitle(R.string.plan_delete_title)
            .setMessage(getString(R.string.plan_delete_message_fmt, label))
            .setPositiveButton(R.string.discard_confirm) { _, _ ->
                lifecycleScope.launch {
                    val deleted = withContext(Dispatchers.IO) { library.delete(entry) }
                    if (deleted) {
                        if (entry.plan?.id == settingsManager.activePlanId) {
                            // Die aktive Konfiguration bleibt bestehen; nur die Markierung
                            // verliert ihren Bezug.
                            settingsManager.activePlanId = null
                        }
                        toast(getString(R.string.plan_deleted_fmt, label))
                        refresh()
                    }
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }
}
