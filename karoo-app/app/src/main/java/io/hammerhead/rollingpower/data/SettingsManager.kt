package io.hammerhead.rollingpower.data

import android.content.Context
import android.content.SharedPreferences
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import io.hammerhead.rollingpower.model.WPrimeModel
import io.hammerhead.rollingpower.pacing.RideSnapshot
import io.hammerhead.rollingpower.pacing.RollingPowerBuffer
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

class SettingsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Laufzeitstand, der sich während der Fahrt ständig ändert (Fahrt-Sicherung alle 5 s).
     *
     * Bewusst eine eigene Datei: In [prefs] löste jede Sicherung den Einstellungs-Listener aus —
     * der Service las dann alle paar Sekunden Plan und Verpflegung per JSON neu ein, und `apply()`
     * schrieb jedes Mal die komplette Datei samt Plan neu.
     */
    private val runtimePrefs: SharedPreferences =
        context.getSharedPreferences(RUNTIME_PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // Bis 1.0 wurde nur der W′-Stand gesichert, zuletzt neben den Einstellungen.
        for (store in listOf(prefs, runtimePrefs)) {
            val old = LEGACY_WPRIME_STATE_KEYS.filter { store.contains(it) }
            if (old.isNotEmpty()) {
                store.edit().apply { old.forEach { remove(it) } }.apply()
            }
        }
    }

    /**
     * Meldet Änderungen an den Einstellungen.
     *
     * Achtung: `SharedPreferences` hält Listener nur über eine `WeakReference`. Der
     * Aufrufer **muss** eine starke Referenz auf [listener] halten, sonst wird er
     * irgendwann still eingesammelt und die Einstellungen aktualisieren sich nicht mehr.
     */
    fun registerChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    /**
     * Name und Id des zuletzt aktivierten Plans — rein zur Anzeige.
     *
     * Bewusst getrennt von [AppSettings]: Die aktive Konfiguration bleibt das, was der
     * Service liest; die Plan-Bibliothek ist nur ein Vorrat. Wer die Einstellungen von Hand
     * ändert, macht damit keinen neuen Plan, sondern weicht vom gespeicherten ab.
     */
    var activePlanName: String?
        get() = prefs.getString(KEY_ACTIVE_PLAN_NAME, null)
        set(value) = prefs.edit().putString(KEY_ACTIVE_PLAN_NAME, value).apply()

    var activePlanId: String?
        get() = prefs.getString(KEY_ACTIVE_PLAN_ID, null)
        set(value) = prefs.edit().putString(KEY_ACTIVE_PLAN_ID, value).apply()

    /**
     * Testmodus: ausführliches Sekundenprotokoll in `diagnostics.log`.
     *
     * Eine Geräteeinstellung wie die Athletenwerte, bewusst **nicht** in [AppSettings] — ein
     * Planwechsel darf sie nicht anfassen. Der Modus protokolliert nur und ändert keine Rechnung.
     */
    var diagnosticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_DIAGNOSTICS_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_DIAGNOSTICS_ENABLED, value).apply()

    /**
     * An jedes Gel nach gut einer Minute ein zweites Mal erinnern.
     *
     * Eine Eigenschaft des Fahrers, nicht des Rennens — deshalb wie [diagnosticsEnabled] am Gerät
     * gespeichert und nicht im Plan, dessen Format der PC-Planer teilt.
     */
    var gelRepeatEnabled: Boolean
        get() = prefs.getBoolean(KEY_GEL_REPEAT, true)
        set(value) = prefs.edit().putBoolean(KEY_GEL_REPEAT, value).apply()

    // ------------------------------------------------------------------
    // Athletenwerte (CP und W′)
    // ------------------------------------------------------------------

    /**
     * Bewusst getrennt von [AppSettings] gespeichert: Diese Werte hängen an der Form des
     * Fahrers, nicht am Rennen. Ein Planwechsel darf sie nicht überschreiben.
     */
    fun loadAthlete(): AthleteSettings {
        val defaults = AthleteSettings()
        val modelName = prefs.getString(KEY_WPRIME_MODEL, defaults.model.name) ?: defaults.model.name
        val model = try {
            WPrimeModel.valueOf(modelName)
        } catch (e: Exception) {
            defaults.model
        }
        return AthleteSettings(
            // 0 heißt "nicht gesetzt" — dann rechnet die App kein W′, statt eine Zahl zu erfinden.
            criticalPowerWatts = prefs.getInt(KEY_CRITICAL_POWER, 0),
            wPrimeJoule = prefs.getInt(KEY_W_PRIME_JOULE, 0),
            model = model,
            alertsEnabled = prefs.getBoolean(KEY_WPRIME_ALERTS, defaults.alertsEnabled),
            soundEnabled = prefs.getBoolean(KEY_WPRIME_SOUND, defaults.soundEnabled)
        )
    }

    fun saveAthlete(athlete: AthleteSettings) {
        prefs.edit()
            .putInt(KEY_CRITICAL_POWER, athlete.criticalPowerWatts)
            .putInt(KEY_W_PRIME_JOULE, athlete.wPrimeJoule)
            .putString(KEY_WPRIME_MODEL, athlete.model.name)
            .putBoolean(KEY_WPRIME_ALERTS, athlete.alertsEnabled)
            .putBoolean(KEY_WPRIME_SOUND, athlete.soundEnabled)
            .apply()
    }

    // ------------------------------------------------------------------
    // Laufende Fahrt
    // ------------------------------------------------------------------

    /**
     * Sichert den Stand der laufenden Fahrt, damit sie einen Absturz der App oder einen Neustart
     * des Karoo übersteht. Ob er nach einem Neustart noch gilt, entscheidet `RideResume`.
     */
    fun saveRideSnapshot(snapshot: RideSnapshot) {
        val json = try {
            RideSnapshotJson.toJson(snapshot)
        } catch (e: Exception) {
            // Etwa eine nicht endliche Zahl: lieber der ältere Stand als gar keiner.
            Timber.e(e, "Fahrt konnte nicht gesichert werden")
            return
        }
        runtimePrefs.edit()
            .putString(KEY_RIDE_SNAPSHOT, json)
            .remove(KEY_RIDE_ENDED)
            .apply()
    }

    /** Der zuletzt gesicherte Stand, oder `null`. */
    fun loadRideSnapshot(): RideSnapshot? {
        val json = runtimePrefs.getString(KEY_RIDE_SNAPSHOT, null) ?: return null
        val snapshot = RideSnapshotJson.fromJson(json)
        if (snapshot == null) {
            clearRideSnapshot()
            return null
        }
        return snapshot.copy(ended = runtimePrefs.getBoolean(KEY_RIDE_ENDED, false))
    }

    /** Der Karoo hat die Fahrt beendet. Der Stand bleibt noch, falls sie doch weitergeht. */
    fun markRideEnded() {
        if (runtimePrefs.contains(KEY_RIDE_SNAPSHOT)) {
            runtimePrefs.edit().putBoolean(KEY_RIDE_ENDED, true).apply()
        }
    }

    fun clearRideSnapshot() {
        runtimePrefs.edit().remove(KEY_RIDE_SNAPSHOT).remove(KEY_RIDE_ENDED).apply()
    }

    fun loadSettings(): AppSettings {
        val windowSeconds = prefs.getInt(KEY_WINDOW_SECONDS, 180)
            .coerceIn(MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS)
        val metricName = prefs.getString(KEY_REFERENCE_METRIC, ReferenceMetric.ROLLING_POWER.name)
            ?: ReferenceMetric.ROLLING_POWER.name
        val referenceMetric = try {
            ReferenceMetric.valueOf(metricName)
        } catch (e: Exception) {
            ReferenceMetric.ROLLING_POWER
        }

        val basisName = prefs.getString(KEY_DISTANCE_BASIS, DistanceBasis.RIDE_DISTANCE.name)
            ?: DistanceBasis.RIDE_DISTANCE.name
        val distanceBasis = try {
            DistanceBasis.valueOf(basisName)
        } catch (e: Exception) {
            DistanceBasis.RIDE_DISTANCE
        }

        // Audit L2: Negative Toleranzen/Debounce beim Laden wie beim Speichern abfangen.
        val upperTol = prefs.getInt(KEY_UPPER_TOLERANCE, 10).coerceAtLeast(0)
        val lowerTol = prefs.getInt(KEY_LOWER_TOLERANCE, 10).coerceAtLeast(0)
        val debounce = prefs.getInt(KEY_DEBOUNCE_SECONDS, 3).coerceAtLeast(0)

        val segments = prefs.getString(KEY_SEGMENTS, null)
            ?.takeIf { it.isNotEmpty() }
            ?.let { parseSegments(it) }
            ?: emptyList()

        return AppSettings(
            rollingWindowSeconds = windowSeconds,
            referenceMetric = referenceMetric,
            distanceBasis = distanceBasis,
            upperToleranceWatts = upperTol,
            lowerToleranceWatts = lowerTol,
            debounceSeconds = debounce,
            segments = segments,
            hydration = loadHydration(),
            nutrition = loadNutrition()
        )
    }

    private fun loadHydration(): HydrationSettings = HydrationSettings(
        enabled = prefs.getBoolean(KEY_HYDRATION_ENABLED, false),
        intervalMinutes = prefs.getInt(KEY_HYDRATION_INTERVAL, 15)
            .coerceIn(
                HydrationSettings.MIN_INTERVAL_MINUTES,
                HydrationSettings.MAX_INTERVAL_MINUTES
            ),
        alertSeconds = prefs.getInt(KEY_HYDRATION_ALERT_SECONDS, 10)
            .coerceIn(HydrationSettings.MIN_ALERT_SECONDS, HydrationSettings.MAX_ALERT_SECONDS),
        soundEnabled = prefs.getBoolean(KEY_HYDRATION_SOUND, true)
    )

    private fun loadNutrition(): NutritionSettings = NutritionSettings(
        enabled = prefs.getBoolean(KEY_NUTRITION_ENABLED, false),
        alertSeconds = prefs.getInt(KEY_NUTRITION_ALERT_SECONDS, 15)
            .coerceIn(HydrationSettings.MIN_ALERT_SECONDS, HydrationSettings.MAX_ALERT_SECONDS),
        soundEnabled = prefs.getBoolean(KEY_NUTRITION_SOUND, true),
        points = prefs.getString(KEY_NUTRITION_POINTS, null)
            ?.takeIf { it.isNotEmpty() }
            ?.let { parseNutritionPoints(it) }
            ?: emptyList()
    )

    fun saveSettings(settings: AppSettings) {
        val segmentsJson = serializeSegments(settings.segments.sortedBy { it.startKm })
        prefs.edit()
            .putInt(
                KEY_WINDOW_SECONDS,
                settings.rollingWindowSeconds.coerceIn(MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS)
            )
            .putString(KEY_REFERENCE_METRIC, settings.referenceMetric.name)
            .putString(KEY_DISTANCE_BASIS, settings.distanceBasis.name)
            .putInt(KEY_UPPER_TOLERANCE, settings.upperToleranceWatts.coerceAtLeast(0))
            .putInt(KEY_LOWER_TOLERANCE, settings.lowerToleranceWatts.coerceAtLeast(0))
            .putInt(KEY_DEBOUNCE_SECONDS, settings.debounceSeconds.coerceAtLeast(0))
            .putString(KEY_SEGMENTS, segmentsJson)
            .putBoolean(KEY_HYDRATION_ENABLED, settings.hydration.enabled)
            .putInt(
                KEY_HYDRATION_INTERVAL,
                settings.hydration.intervalMinutes.coerceIn(
                    HydrationSettings.MIN_INTERVAL_MINUTES,
                    HydrationSettings.MAX_INTERVAL_MINUTES
                )
            )
            .putInt(
                KEY_HYDRATION_ALERT_SECONDS,
                settings.hydration.alertSeconds.coerceIn(
                    HydrationSettings.MIN_ALERT_SECONDS,
                    HydrationSettings.MAX_ALERT_SECONDS
                )
            )
            .putBoolean(KEY_HYDRATION_SOUND, settings.hydration.soundEnabled)
            .putBoolean(KEY_NUTRITION_ENABLED, settings.nutrition.enabled)
            .putInt(
                KEY_NUTRITION_ALERT_SECONDS,
                settings.nutrition.alertSeconds.coerceIn(
                    HydrationSettings.MIN_ALERT_SECONDS,
                    HydrationSettings.MAX_ALERT_SECONDS
                )
            )
            .putBoolean(KEY_NUTRITION_SOUND, settings.nutrition.soundEnabled)
            .putString(
                KEY_NUTRITION_POINTS,
                serializeNutritionPoints(settings.nutrition.points.sortedBy { it.atKm })
            )
            .apply()
    }

    private fun serializeNutritionPoints(points: List<NutritionPoint>): String {
        val array = JSONArray()
        for (point in points) {
            array.put(
                JSONObject().apply {
                    put("id", point.id)
                    put("atKm", point.atKm)
                    put("type", point.type.name)
                }
            )
        }
        return array.toString()
    }

    private fun parseNutritionPoints(json: String): List<NutritionPoint> {
        val list = mutableListOf<NutritionPoint>()
        try {
            val array = JSONArray(json)
            val ids = UniqueIds()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("id", "")
                val type = try {
                    GelType.valueOf(obj.optString("type", GelType.NORMAL.name))
                } catch (e: IllegalArgumentException) {
                    GelType.NORMAL
                }
                list.add(
                    NutritionPoint(
                        // Fester Ersatz statt Zufall: Die Einstellungen werden bei jeder
                        // Änderung neu gelesen, und eine neue Id machte einen gemeldeten
                        // Punkt wieder fällig.
                        id = ids.next(id.ifEmpty { "nutrition-$i" }),
                        atKm = obj.getDouble("atKm"),
                        type = type
                    )
                )
            }
        } catch (e: Exception) {
            // Wie bei den Segmenten: keine erfundenen Defaults. Ein ausgedachter
            // Verpflegungsplan waere schlimmer als gar keiner.
            Timber.e(e, "Verpflegungs-JSON unlesbar, Plan wird als leer behandelt")
            return emptyList()
        }
        return list.sortedBy { it.atKm }
    }

    private fun serializeSegments(segments: List<PacingSegment>): String {
        val array = JSONArray()
        for (seg in segments) {
            val obj = JSONObject().apply {
                put("id", seg.id)
                put("startKm", seg.startKm)
                put("endKm", seg.endKm)
                put("targetWatts", seg.targetWatts)
                // Muss mit: Sonst verlöre ein aktivierter Plan seine W′-Vorgaben beim
                // Umweg über die Preferences.
                seg.wPrimeFloorPercent?.let { put("wPrimeFloorPercent", it) }
            }
            array.put(obj)
        }
        return array.toString()
    }

    private fun parseSegments(json: String): List<PacingSegment> {
        val list = mutableListOf<PacingSegment>()
        try {
            val array = JSONArray(json)
            val ids = UniqueIds()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("id", "")
                val startKm = obj.getDouble("startKm")
                val endKm = obj.getDouble("endKm")
                val targetWatts = obj.getInt("targetWatts")
                list.add(
                    PacingSegment(
                        // Fester Ersatz statt Zufall, siehe parseNutritionPoints.
                        id = ids.next(id.ifEmpty { "segment-$i" }),
                        startKm = startKm,
                        endKm = endKm,
                        targetWatts = targetWatts,
                        wPrimeFloorPercent = obj.optInt("wPrimeFloorPercent", 0)
                            .takeIf { it in 1..100 }
                    )
                )
            }
        } catch (e: Exception) {
            // Bewusst KEIN Rückfall auf die Default-Segmente: die vorzugaukeln wäre
            // irreführend, weil der Fahrer dann fremde Zielwatt für seine eigenen hält.
            Timber.e(e, "Segment-JSON unlesbar, Plan wird als leer behandelt")
            return emptyList()
        }
        return list.sortedBy { it.startKm }
    }

    companion object {
        const val MIN_WINDOW_SECONDS = 5
        const val MAX_WINDOW_SECONDS = RollingPowerBuffer.MAX_WINDOW_SECONDS

        private const val PREFS_NAME = "karoo_pacing_power_prefs"
        private const val RUNTIME_PREFS_NAME = "karoo_pacing_runtime"
        private const val KEY_WINDOW_SECONDS = "rolling_window_seconds"
        private const val KEY_REFERENCE_METRIC = "reference_metric"
        private const val KEY_DISTANCE_BASIS = "distance_basis"
        private const val KEY_UPPER_TOLERANCE = "upper_tolerance"
        private const val KEY_LOWER_TOLERANCE = "lower_tolerance"
        private const val KEY_DEBOUNCE_SECONDS = "debounce_seconds"
        private const val KEY_SEGMENTS = "segments_json"
        private const val KEY_HYDRATION_ENABLED = "hydration_enabled"
        private const val KEY_HYDRATION_INTERVAL = "hydration_interval_minutes"
        private const val KEY_HYDRATION_ALERT_SECONDS = "hydration_alert_seconds"
        private const val KEY_HYDRATION_SOUND = "hydration_sound"
        private const val KEY_NUTRITION_ENABLED = "nutrition_enabled"
        private const val KEY_NUTRITION_ALERT_SECONDS = "nutrition_alert_seconds"
        private const val KEY_NUTRITION_SOUND = "nutrition_sound"
        private const val KEY_NUTRITION_POINTS = "nutrition_points_json"
        private const val KEY_ACTIVE_PLAN_NAME = "active_plan_name"
        private const val KEY_ACTIVE_PLAN_ID = "active_plan_id"
        private const val KEY_DIAGNOSTICS_ENABLED = "diagnostics_enabled"
        private const val KEY_CRITICAL_POWER = "critical_power_watts"
        private const val KEY_W_PRIME_JOULE = "w_prime_joule"
        private const val KEY_WPRIME_MODEL = "w_prime_model"
        private const val KEY_WPRIME_ALERTS = "w_prime_alerts"
        private const val KEY_WPRIME_SOUND = "w_prime_sound"
        private const val KEY_GEL_REPEAT = "gel_repeat_enabled"
        private const val KEY_RIDE_SNAPSHOT = "ride_snapshot"
        private const val KEY_RIDE_ENDED = "ride_ended"

        private val LEGACY_WPRIME_STATE_KEYS = listOf(
            "w_prime_state_joule",
            "w_prime_state_capacity",
            "w_prime_state_at",
            "w_prime_state_elapsed"
        )

        @Volatile
        private var instance: SettingsManager? = null

        fun getInstance(context: Context): SettingsManager {
            return instance ?: synchronized(this) {
                instance ?: SettingsManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
