package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Ein gespeicherter Plan: der vollständige Konfigurationsstand unter einem Namen.
 */
data class Plan(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val savedAtMillis: Long,
    val settings: AppSettings
)

/**
 * Serialisierung der Pläne.
 *
 * Bewusst von der Dateiablage getrennt ([PlanLibrary]), damit das Format ohne Android-
 * Abhängigkeiten getestet werden kann — und weil dasselbe Format vom Windows-Tool erzeugt
 * und gelesen wird. Änderungen hier betreffen immer beide Seiten.
 *
 * Distanzen stehen im Plan **immer in Kilometern**, unabhängig von der Anzeigeeinheit.
 */
object PlanFile {

    /**
     * Wird bei jeder inkompatiblen Formatänderung erhöht.
     *
     * Version 2 brachte die W′-Untergrenze je Segment. Gelesen werden **beide** Versionen:
     * Pläne aus v2 der App sollen weiter laufen, sie haben dann schlicht keine Untergrenzen.
     */
    const val FORMAT_VERSION = 2
    private val SUPPORTED_VERSIONS = setOf(1, 2)

    class PlanFormatException(message: String, cause: Throwable? = null) :
        Exception(message, cause)

    fun toJson(plan: Plan): String = JSONObject().apply {
        put("formatVersion", FORMAT_VERSION)
        put("id", plan.id)
        put("name", plan.name)
        put("savedAt", plan.savedAtMillis)
        put("settings", settingsToJson(plan.settings))
    }.toString(2)

    /**
     * @throws PlanFormatException bei unbekannter Version, defektem JSON oder fehlenden
     *   Pflichtfeldern. Bewusst eine Ausnahme statt eines Teilergebnisses: ein halb
     *   übernommener Plan wäre schlimmer als gar keiner.
     */
    fun fromJson(json: String): Plan {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw PlanFormatException("Datei ist kein gültiges JSON", e)
        }

        val version = root.optInt("formatVersion", -1)
        if (version !in SUPPORTED_VERSIONS) {
            throw PlanFormatException(
                "Nicht unterstützte Formatversion $version (erwartet ${SUPPORTED_VERSIONS.joinToString("/")})"
            )
        }

        val name = root.optString("name", "").ifBlank {
            throw PlanFormatException("Der Plan hat keinen Namen")
        }
        val settingsJson = root.optJSONObject("settings")
            ?: throw PlanFormatException("Der Plan enthält keine Einstellungen")

        return Plan(
            id = root.optString("id", "").ifBlank { UUID.randomUUID().toString() },
            name = name,
            savedAtMillis = root.optLong("savedAt", System.currentTimeMillis()),
            settings = try {
                settingsFromJson(settingsJson)
            } catch (e: PlanFormatException) {
                throw e
            } catch (e: Exception) {
                throw PlanFormatException("Einstellungen sind unvollständig oder fehlerhaft", e)
            }
        )
    }

    // ------------------------------------------------------------------
    // Einstellungen
    // ------------------------------------------------------------------

    private fun settingsToJson(s: AppSettings): JSONObject = JSONObject().apply {
        put("rollingWindowSeconds", s.rollingWindowSeconds)
        put("referenceMetric", s.referenceMetric.name)
        put("distanceBasis", s.distanceBasis.name)
        put("upperToleranceWatts", s.upperToleranceWatts)
        put("lowerToleranceWatts", s.lowerToleranceWatts)
        put("debounceSeconds", s.debounceSeconds)
        put(
            "segments",
            JSONArray().apply {
                s.segments.sortedBy { it.startKm }.forEach { seg ->
                    put(
                        JSONObject().apply {
                            put("id", seg.id)
                            put("startKm", seg.startKm)
                            put("endKm", seg.endKm)
                            put("targetWatts", seg.targetWatts)
                            // Nur schreiben, wenn gesetzt — ein Plan ohne W′-Vorgaben soll
                            // auch keine Felder dafür tragen.
                            seg.wPrimeFloorPercent?.let { put("wPrimeFloorPercent", it) }
                        }
                    )
                }
            }
        )
        put(
            "hydration",
            JSONObject().apply {
                put("enabled", s.hydration.enabled)
                put("intervalMinutes", s.hydration.intervalMinutes)
                put("alertSeconds", s.hydration.alertSeconds)
                put("soundEnabled", s.hydration.soundEnabled)
            }
        )
        put(
            "nutrition",
            JSONObject().apply {
                put("enabled", s.nutrition.enabled)
                put("alertSeconds", s.nutrition.alertSeconds)
                put("soundEnabled", s.nutrition.soundEnabled)
                put(
                    "points",
                    JSONArray().apply {
                        s.nutrition.points.sortedBy { it.atKm }.forEach { point ->
                            put(
                                JSONObject().apply {
                                    put("id", point.id)
                                    put("atKm", point.atKm)
                                    put("type", point.type.name)
                                }
                            )
                        }
                    }
                )
            }
        )
    }

    private fun settingsFromJson(o: JSONObject): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            rollingWindowSeconds = o.intIn(
                "rollingWindowSeconds",
                defaults.rollingWindowSeconds,
                SettingsManager.MIN_WINDOW_SECONDS,
                SettingsManager.MAX_WINDOW_SECONDS
            ),
            referenceMetric = enumOr(o.optString("referenceMetric"), defaults.referenceMetric),
            distanceBasis = enumOr(o.optString("distanceBasis"), defaults.distanceBasis),
            upperToleranceWatts =
                o.intIn("upperToleranceWatts", defaults.upperToleranceWatts, 0, Int.MAX_VALUE),
            lowerToleranceWatts =
                o.intIn("lowerToleranceWatts", defaults.lowerToleranceWatts, 0, Int.MAX_VALUE),
            debounceSeconds = o.intIn("debounceSeconds", defaults.debounceSeconds, 0, Int.MAX_VALUE),
            // Fehlt der Abschnitt ganz, ist eine leere Liste die ehrliche Antwort — ein
            // erfundener Standardplan wäre gefährlich, weil er nach echten Zielwatt aussieht.
            segments = parseSegments(o.optJSONArray("segments")),
            hydration = parseHydration(o.optJSONObject("hydration")),
            nutrition = parseNutrition(o.optJSONObject("nutrition"))
        )
    }

    private fun parseSegments(array: JSONArray?): List<PacingSegment> {
        if (array == null) return emptyList()
        val list = mutableListOf<PacingSegment>()
        val ids = UniqueIds()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val startKm = o.getDouble("startKm")
            val endKm = o.getDouble("endKm")
            val targetWatts = wholeWatts(o.getDouble("targetWatts"))
            if (!startKm.isFinite() || !endKm.isFinite()) {
                throw PlanFormatException("Segment enthält ungültige Distanzwerte")
            }
            list += PacingSegment(
                id = ids.next(o.optString("id", "").ifBlank { UUID.randomUUID().toString() }),
                startKm = startKm,
                endKm = endKm,
                targetWatts = targetWatts,
                // Fehlt (Format 1) oder unsinnig -> keine Vorgabe statt einer erfundenen.
                wPrimeFloorPercent = o.optInt("wPrimeFloorPercent", 0).takeIf { it in 1..100 }
            )
        }
        return list.sortedBy { it.startKm }
    }

    /**
     * `getInt` schneidet zu große Zahlen still auf 32 Bit ab — aus 4 294 967 546 W würden so
     * unbemerkt 250 W. Eine solche Datei ist kaputt und wird abgelehnt.
     */
    private fun wholeWatts(raw: Double): Int {
        if (!raw.isFinite() || raw < Int.MIN_VALUE || raw > Int.MAX_VALUE) {
            throw PlanFormatException("Zielleistung liegt außerhalb des gültigen Bereichs")
        }
        return raw.toInt()
    }

    /** Wie `optInt` mit anschließendem Begrenzen, aber ohne Überlauf vor dem Begrenzen. */
    private fun JSONObject.intIn(key: String, fallback: Int, min: Int, max: Int): Int {
        val raw = optDouble(key, fallback.toDouble())
        return if (raw.isNaN()) fallback else raw.coerceIn(min.toDouble(), max.toDouble()).toInt()
    }

    private fun parseHydration(o: JSONObject?): HydrationSettings {
        if (o == null) return HydrationSettings()
        val defaults = HydrationSettings()
        return HydrationSettings(
            enabled = o.optBoolean("enabled", defaults.enabled),
            intervalMinutes = o.intIn(
                "intervalMinutes",
                defaults.intervalMinutes,
                HydrationSettings.MIN_INTERVAL_MINUTES,
                HydrationSettings.MAX_INTERVAL_MINUTES
            ),
            alertSeconds = o.intIn(
                "alertSeconds",
                defaults.alertSeconds,
                HydrationSettings.MIN_ALERT_SECONDS,
                HydrationSettings.MAX_ALERT_SECONDS
            ),
            soundEnabled = o.optBoolean("soundEnabled", defaults.soundEnabled)
        )
    }

    private fun parseNutrition(o: JSONObject?): NutritionSettings {
        if (o == null) return NutritionSettings()
        val defaults = NutritionSettings()
        val points = mutableListOf<NutritionPoint>()
        o.optJSONArray("points")?.let { array ->
            val ids = UniqueIds()
            for (i in 0 until array.length()) {
                val p = array.getJSONObject(i)
                val atKm = p.getDouble("atKm")
                if (!atKm.isFinite()) {
                    throw PlanFormatException("Verpflegungspunkt enthält ungültige Distanz")
                }
                points += NutritionPoint(
                    id = ids.next(p.optString("id", "").ifBlank { UUID.randomUUID().toString() }),
                    atKm = atKm,
                    type = enumOr(p.optString("type"), GelType.NORMAL)
                )
            }
        }
        return NutritionSettings(
            enabled = o.optBoolean("enabled", defaults.enabled),
            alertSeconds = o.intIn(
                "alertSeconds",
                defaults.alertSeconds,
                HydrationSettings.MIN_ALERT_SECONDS,
                HydrationSettings.MAX_ALERT_SECONDS
            ),
            soundEnabled = o.optBoolean("soundEnabled", defaults.soundEnabled),
            points = points.sortedBy { it.atKm }
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(raw: String?, fallback: T): T =
        try {
            if (raw.isNullOrBlank()) fallback else enumValueOf(raw)
        } catch (e: IllegalArgumentException) {
            fallback
        }
}
