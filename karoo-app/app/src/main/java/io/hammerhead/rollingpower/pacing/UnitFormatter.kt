package io.hammerhead.rollingpower.pacing

import java.util.Locale

enum class DistanceUnit { METRIC, IMPERIAL }

/**
 * Trennt interne Rechnung von Darstellung.
 *
 * Wichtig: Die SDK-Streams liefern durchgängig SI-Meter, unabhängig davon, was der Nutzer
 * im Karoo-Profil eingestellt hat. Die Pacing-Mathematik bleibt deshalb metrisch, und
 * Segmente werden weiterhin **intern in Kilometern** persistiert. Umgerechnet wird
 * ausschließlich an der Oberfläche.
 */
class UnitFormatter(val unit: DistanceUnit) {

    val distanceLabel: String
        get() = if (unit == DistanceUnit.IMPERIAL) "mi" else "km"

    /** Interner km-Wert -> Anzeigewert in der Nutzereinheit. */
    fun toDisplay(km: Double): Double =
        if (unit == DistanceUnit.IMPERIAL) km / KM_PER_MILE else km

    /** Anzeigewert in der Nutzereinheit -> interner km-Wert. */
    fun fromDisplay(value: Double): Double =
        if (unit == DistanceUnit.IMPERIAL) value * KM_PER_MILE else value

    /** Zahl ohne Einheit, mit dem Dezimaltrenner der Geräte-Locale. */
    fun formatValue(km: Double, decimals: Int = 1): String =
        String.format(Locale.getDefault(), "%.${decimals}f", toDisplay(km))

    /** Zahl mit Einheit, z. B. `12,5 km`. */
    fun formatDistance(km: Double, decimals: Int = 1): String =
        "${formatValue(km, decimals)} $distanceLabel"

    /** Bereichsangabe, z. B. `0,0 – 10,0 km`. */
    fun formatRange(startKm: Double, endKm: Double, decimals: Int = 1): String =
        "${formatValue(startKm, decimals)} – ${formatValue(endKm, decimals)} $distanceLabel"

    companion object {
        const val KM_PER_MILE = 1.609344

        val METRIC = UnitFormatter(DistanceUnit.METRIC)
    }
}

/**
 * Parser für Distanzeingaben.
 *
 * In v1 schrieb die Settings-UI per `Locale.US` ein `12.5` ins Eingabefeld, während eine
 * deutsche `numberDecimal`-Tastatur `12,5` zurückliefert. `toDoubleOrNull()` akzeptiert nur
 * den Punkt, und der `?: 0.0`-Fallback griff **still** — das Segment landete
 * kommentarlos bei km 0,0. Deshalb akzeptiert dieser Parser beide Trenner und gibt bei
 * ungültiger Eingabe `null` zurück, damit der Aufrufer einen Fehler anzeigen kann statt
 * einen Default zu erfinden.
 */
object DistanceParser {

    /**
     * Liest ein bearbeitetes Distanzfeld, ohne unveränderte Werte zu verfälschen.
     *
     * Im Bearbeiten-Dialog steht der Wert gerundet (eine Nachkommastelle). Würde das Feld
     * beim Speichern einfach zurückgelesen, verschöbe schon das bloße Ändern der Watt eine
     * am PC angelegte Grenze von `12,35 km` still auf `12,4` — mit 50 m Überlappung zum
     * Nachbarsegment. Deshalb: Hat der Nutzer das Feld nicht angefasst, bleibt der
     * Originalwert in voller Genauigkeit erhalten; nur ein geänderter Text wird neu gelesen.
     *
     * @param originalKm Wert vor dem Bearbeiten, oder `null` bei einem neuen Eintrag.
     * @param shownText der Text, mit dem das Feld vorbelegt wurde.
     * @param enteredText der Text beim Bestätigen.
     * @return der Wert in Kilometern, oder `null` bei ungültiger Eingabe.
     */
    fun resolveEdited(
        originalKm: Double?,
        shownText: String,
        enteredText: String?,
        formatter: UnitFormatter
    ): Double? {
        if (originalKm != null && enteredText?.trim() == shownText.trim()) return originalKm
        val display = parse(enteredText) ?: return null
        return formatter.fromDisplay(display)
    }

    fun parse(text: String?): Double? {
        val normalized = text?.trim()
            ?.replace(' ', ' ')
            ?.replace(" ", "")
            ?.replace(',', '.')
            ?: return null
        if (normalized.isEmpty()) return null
        val value = normalized.toDoubleOrNull() ?: return null
        return if (value.isFinite()) value else null
    }
}
