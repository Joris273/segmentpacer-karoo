package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.FuelSettings
import io.hammerhead.rollingpower.model.PacingMode
import org.json.JSONObject
import kotlin.math.roundToInt

/** Alles Persönliche, was der Windows-Planer mit dem Karoo austauscht. */
data class RiderProfile(
    val athlete: AthleteSettings,
    val fuel: FuelSettings,
    val mode: PacingMode
)

/**
 * Profil und Verpflegung als Datei (`profil.json`), Format 1. Beschreibung in
 * `planformat/README.md`, gemeinsame Prüffälle in `planformat/profilfaelle.json`.
 *
 * Getrennt vom Plan, weil diese Werte zur Person gehören: Wer einen Plan weitergibt, gibt damit nicht
 * sein Gewicht weiter. Beim Lesen gilt alles oder nichts — ein halb übernommenes Profil wäre schlimmer
 * als eine Fehlermeldung.
 */
object ProfileFile {
    const val FORMAT = "segmentpacer-profil"
    const val VERSION = 1

    class InvalidProfile(message: String) : Exception(message)

    fun toJson(profile: RiderProfile): String {
        val a = profile.athlete
        val f = profile.fuel
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("mode", profile.mode.name)
            .put(
                "rider",
                JSONObject()
                    .put("criticalPowerWatts", a.criticalPowerWatts)
                    .put("wPrimeJoule", a.wPrimeJoule)
                    .put("ftpWatts", a.ftpWatts)
                    .put("riderKg", a.riderKg)
                    .put("bikeKg", a.bikeKg)
            )
            .put(
                "fuel",
                JSONObject()
                    .put("enabled", f.enabled)
                    .put("soundEnabled", f.soundEnabled)
                    .put("bottles", f.bottles)
                    .put("bottleMl", f.bottleMl)
                    .put("bottleCarbs", f.bottleCarbs)
                    .put("gels", f.gels)
                    .put("caffeineGels", f.caffeineGels)
                    .put("gelCarbs", f.gelCarbs)
                    .put("maxCarbsPerHour", f.maxCarbsPerHour)
            )
            .toString(2)
    }

    /**
     * @param current Werte, die nicht in der Datei stehen (W′-Modell, W′-Warnung), bleiben erhalten.
     * @throws InvalidProfile mit einem Text, den der Planer anzeigen kann.
     */
    fun fromJson(text: String, current: AthleteSettings): RiderProfile {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw InvalidProfile("Profildatei ist kein gültiges JSON")
        }
        if (root.optString("format") != FORMAT) throw InvalidProfile("Keine Profildatei")
        val version = root.optInt("version", 0)
        if (version != VERSION) throw InvalidProfile("Profilformat $version wird nicht unterstützt")

        val rider = root.optJSONObject("rider") ?: throw InvalidProfile("Abschnitt „rider“ fehlt")
        val fuel = root.optJSONObject("fuel") ?: throw InvalidProfile("Abschnitt „fuel“ fehlt")
        val modeName = root.optString("mode", PacingMode.AUTO.name)
        val mode = PacingMode.entries.firstOrNull { it.name == modeName }
            ?: throw InvalidProfile("Unbekannter Modus „$modeName“")

        return RiderProfile(
            athlete = current.copy(
                criticalPowerWatts = rider.whole(
                    "criticalPowerWatts", "CP", AthleteSettings.MIN_CRITICAL_POWER, AthleteSettings.MAX_CRITICAL_POWER, optional = true
                ),
                wPrimeJoule = rider.whole(
                    "wPrimeJoule", "W′", AthleteSettings.MIN_W_PRIME_JOULE, AthleteSettings.MAX_W_PRIME_JOULE, optional = true
                ),
                ftpWatts = rider.whole(
                    "ftpWatts", "FTP", AthleteSettings.MIN_CRITICAL_POWER, AthleteSettings.MAX_CRITICAL_POWER, optional = true
                ),
                riderKg = rider.kilograms(
                    "riderKg", "Gewicht", AthleteSettings.MIN_RIDER_KG, AthleteSettings.MAX_RIDER_KG, optional = true
                ),
                bikeKg = rider.kilograms("bikeKg", "Rad", AthleteSettings.MIN_BIKE_KG, AthleteSettings.MAX_BIKE_KG)
            ),
            fuel = FuelSettings(
                enabled = fuel.flag("enabled"),
                soundEnabled = fuel.flag("soundEnabled"),
                bottles = fuel.whole("bottles", "Flaschen", 0, FuelSettings.MAX_BOTTLES),
                bottleMl = fuel.whole("bottleMl", "Flaschengröße", FuelSettings.MIN_BOTTLE_ML, FuelSettings.MAX_BOTTLE_ML),
                bottleCarbs = fuel.whole("bottleCarbs", "Kohlenhydrate je Flasche", 0, FuelSettings.MAX_BOTTLE_CARBS),
                gels = fuel.whole("gels", "Gels", 0, FuelSettings.MAX_GELS),
                caffeineGels = fuel.whole("caffeineGels", "Koffein-Gels", 0, FuelSettings.MAX_GELS),
                gelCarbs = fuel.whole("gelCarbs", "Kohlenhydrate je Gel", FuelSettings.MIN_GEL_CARBS, FuelSettings.MAX_GEL_CARBS),
                maxCarbsPerHour = fuel.whole(
                    "maxCarbsPerHour", "Verträglichkeit", FuelSettings.MIN_CARBS_PER_HOUR, FuelSettings.MAX_CARBS_PER_HOUR
                )
            ),
            mode = mode
        )
    }

    private fun JSONObject.number(key: String, label: String): Double {
        val value = opt(key)
        if (value !is Number) throw InvalidProfile("$label fehlt oder ist keine Zahl")
        return value.toDouble().takeIf { it.isFinite() } ?: throw InvalidProfile("$label ist keine Zahl")
    }

    /** @param optional 0 heißt „nicht eingetragen“ und ist erlaubt. */
    private fun JSONObject.whole(key: String, label: String, min: Int, max: Int, optional: Boolean = false): Int {
        val value = number(key, label)
        if (value != Math.rint(value)) throw InvalidProfile("$label muss eine ganze Zahl sein")
        if (optional && value == 0.0) return 0
        if (value < min || value > max) throw InvalidProfile("$label muss zwischen $min und $max liegen")
        return value.toInt()
    }

    private fun JSONObject.kilograms(key: String, label: String, min: Double, max: Double, optional: Boolean = false): Double {
        val value = number(key, label)
        if (optional && value == 0.0) return 0.0
        if (value < min || value > max) {
            throw InvalidProfile("$label muss zwischen ${min.toInt()} und ${max.toInt()} kg liegen")
        }
        // Gespeichert wird auf 0,1 kg genau.
        return (value * 10).roundToInt() / 10.0
    }

    private fun JSONObject.flag(key: String): Boolean =
        opt(key) as? Boolean ?: throw InvalidProfile("„$key“ fehlt")
}
