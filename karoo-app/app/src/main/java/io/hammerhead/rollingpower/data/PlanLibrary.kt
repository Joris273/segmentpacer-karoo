package io.hammerhead.rollingpower.data

import android.content.Context
import io.hammerhead.rollingpower.model.AppSettings
import timber.log.Timber
import java.io.File

/**
 * Ablage der gespeicherten Pläne als Dateien.
 *
 * Liegt in `getExternalFilesDir(null)/plans/`. Dieser Ort ist bewusst gewählt: Er braucht
 * keine Berechtigung, und er ist per `adb push`/`pull` erreichbar — das Windows-Tool
 * schreibt direkt hierher. Am Gerät verifiziert: per adb abgelegte Dateien bekommen
 * automatisch die UID der App und sind damit auch für sie les- und schreibbar.
 *
 * Achtung: Der Ordner wird bei einer **Deinstallation der App mitgelöscht**. Die Pläne
 * sollten deshalb am PC vorgehalten werden.
 *
 * Alle Methoden machen Datei-I/O und gehören auf einen Hintergrund-Thread.
 */
class PlanLibrary(private val directoryProvider: () -> File) {

    constructor(context: Context) : this({
        // Audit H4: getExternalFilesDir(null) kann null liefern, wenn externer Speicher
        // nicht gemountet ist — kein kaputter relativer Pfad `plans/`.
        val base = context.getExternalFilesDir(null)
            ?: throw IllegalStateException("Externer App-Speicher nicht verfügbar")
        File(base, DIR_NAME)
    })

    /** Ein Eintrag der Liste — ohne die vollständigen Einstellungen zu laden. */
    data class Entry(
        val file: File,
        val plan: Plan?,
        val error: String?
    ) {
        val isReadable: Boolean get() = plan != null
    }

    private val directory: File
        get() = directoryProvider().apply {
            if (!exists()) mkdirs()
        }

    /** Der Pfad, den der Nutzer braucht, um die Dateien per USB zu finden. */
    val directoryPath: String get() = directory.absolutePath

    /**
     * Alle Pläne, neueste zuerst.
     *
     * Unlesbare Dateien werden **nicht** verschwiegen, sondern mit Fehlertext geliefert —
     * sonst verschwände ein beschädigter Plan kommentarlos und der Fahrer wunderte sich,
     * warum sein Rennplan fehlt.
     */
    fun list(): List<Entry> {
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(EXTENSION) }
            ?: return emptyList()
        return files
            .map { file ->
                try {
                    Entry(file, PlanFile.fromJson(file.readText()), null)
                } catch (e: Exception) {
                    Timber.w(e, "Plan nicht lesbar: %s", file.name)
                    Entry(file, null, e.message ?: "unbekannter Fehler")
                }
            }
            .sortedByDescending { it.plan?.savedAtMillis ?: 0L }
    }

    /**
     * Der lesbare Plan mit dieser Id, sonst `null`.
     *
     * Audit H4: Prüft zuerst die direkte Zieldatei (`<id>.json`), statt bei jedem Zugriff
     * sämtliche JSON-Dateien im Ordner einzulesen. Nur wenn eine Datei von Hand umbenannt
     * wurde, fällt die Suche auf die vollständige Liste zurück.
     */
    fun find(id: String): Plan? {
        val direct = File(directory, "${sanitize(id)}$EXTENSION")
        if (direct.isFile) {
            val parsed = runCatching { PlanFile.fromJson(direct.readText()) }.getOrNull()
            if (parsed != null && parsed.id == id) return parsed
        }
        return list().firstOrNull { it.plan?.id == id }?.plan
    }

    /**
     * `true`, wenn schon ein anderer Plan so heißt (ohne Groß-/Kleinschreibung).
     *
     * Zwei gleichnamige Pläne wären auf dem kleinen Display nicht zu unterscheiden.
     */
    fun isNameTaken(name: String, exceptId: String? = null): Boolean =
        list().any { entry ->
            val plan = entry.plan ?: return@any false
            plan.id != exceptId && plan.name.trim().equals(name.trim(), ignoreCase = true)
        }

    fun save(plan: Plan): File {
        val dir = directory
        val file = File(dir, "${sanitize(plan.id)}$EXTENSION")
        // Erst vollständig schreiben, dann atomar umbenennen (Audit M4: Zieldatei NICHT
        // vorher löschen — unter Android/POSIX ersetzt renameTo sie atomar, sodass selbst
        // bei einem Absturz weder eine halbe noch gar keine Datei zurückbleibt).
        val temp = File(dir, "${sanitize(plan.id)}.tmp")
        temp.writeText(PlanFile.toJson(plan))
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
        return file
    }

    /**
     * Benennt einen Plan um. Id und damit Dateiname bleiben gleich — das Windows-Tool
     * und die Aktiv-Markierung finden ihn weiterhin.
     *
     * @return der umbenannte Plan, oder `null`, wenn es ihn nicht (mehr) gibt.
     */
    fun rename(id: String, newName: String, nowMillis: Long): Plan? {
        val plan = find(id) ?: return null
        val renamed = plan.copy(name = newName.trim(), savedAtMillis = nowMillis)
        save(renamed)
        return renamed
    }

    /**
     * Schreibt geänderte Einstellungen in den aktiven Plan zurück.
     *
     * Legt bewusst **keinen** Plan neu an: Wurde er inzwischen gelöscht — etwa über das
     * Windows-Tool —, soll er nicht still wieder auftauchen.
     *
     * @return der aktualisierte Plan, oder `null`, wenn es ihn nicht mehr gibt.
     */
    fun writeBack(id: String, settings: AppSettings, nowMillis: Long): Plan? {
        val plan = find(id) ?: return null
        val updated = plan.copy(settings = settings, savedAtMillis = nowMillis)
        save(updated)
        return updated
    }

    fun delete(entry: Entry): Boolean = entry.file.delete()

    private fun sanitize(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "plan" }

    companion object {
        private const val DIR_NAME = "plans"
        const val EXTENSION = ".json"

        /** Abbild der aktiven Konfiguration für das Windows-Tool (neben `plans/`). */
        const val ACTIVE_EXPORT_FILE = "active.json"
    }
}
