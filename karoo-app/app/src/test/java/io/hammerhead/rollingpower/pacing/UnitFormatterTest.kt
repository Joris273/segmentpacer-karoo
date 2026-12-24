package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnitFormatterTest {

    @Test
    fun `metrisch rechnet nicht um`() {
        val formatter = UnitFormatter(DistanceUnit.METRIC)
        assertEquals(12.5, formatter.toDisplay(12.5), 1e-9)
        assertEquals(12.5, formatter.fromDisplay(12.5), 1e-9)
        assertEquals("km", formatter.distanceLabel)
    }

    @Test
    fun `imperial rechnet km in Meilen um`() {
        val formatter = UnitFormatter(DistanceUnit.IMPERIAL)
        assertEquals(10.0 / UnitFormatter.KM_PER_MILE, formatter.toDisplay(10.0), 1e-9)
        assertEquals("mi", formatter.distanceLabel)
    }

    @Test
    fun `Hin- und Rueckrechnung ist verlustfrei`() {
        val formatter = UnitFormatter(DistanceUnit.IMPERIAL)
        val original = 37.42
        assertEquals(original, formatter.fromDisplay(formatter.toDisplay(original)), 1e-9)
    }

    @Test
    fun `Parser akzeptiert den Punkt`() {
        assertEquals(12.5, DistanceParser.parse("12.5")!!, 1e-9)
    }

    @Test
    fun `Parser akzeptiert das Komma`() {
        // Das war der stille Datenverlust in v1: eine deutsche numberDecimal-Tastatur
        // liefert ein Komma, toDoubleOrNull() gab null und der Fallback machte daraus 0.0.
        assertEquals(12.5, DistanceParser.parse("12,5")!!, 1e-9)
    }

    @Test
    fun `Parser ignoriert umgebende Leerzeichen`() {
        assertEquals(7.0, DistanceParser.parse("  7 ")!!, 1e-9)
    }

    @Test
    fun `Parser lehnt Unsinn ab statt einen Default zu erfinden`() {
        assertNull(DistanceParser.parse("abc"))
        assertNull(DistanceParser.parse(""))
        assertNull(DistanceParser.parse("   "))
        assertNull(DistanceParser.parse(null))
    }

    @Test
    fun `Parser lehnt nicht endliche Werte ab`() {
        assertNull(DistanceParser.parse("NaN"))
        assertNull(DistanceParser.parse("Infinity"))
    }

    @Test
    fun `negative Werte werden durchgereicht und muessen oben geprueft werden`() {
        assertEquals(-3.0, DistanceParser.parse("-3")!!, 1e-9)
    }

    // ------------------------------------------------------------------
    // Verlustfreies Bearbeiten
    // ------------------------------------------------------------------

    @Test
    fun `unveraendertes Feld behaelt den genauen Originalwert`() {
        // Die eigentliche Ursache der Scheinluecken: Am PC 12,35 km angelegt, am Karoo nur
        // die Watt geaendert — frueher wurde die Grenze dabei auf 12,4 km verschoben.
        val metric = UnitFormatter(DistanceUnit.METRIC)
        val shown = metric.formatValue(12.35)
        assertEquals(12.35, DistanceParser.resolveEdited(12.35, shown, shown, metric)!!, 1e-12)
    }

    @Test
    fun `unveraendertes Feld behaelt den Wert auch in Meilen`() {
        val imperial = UnitFormatter(DistanceUnit.IMPERIAL)
        val shown = imperial.formatValue(10.0)
        assertEquals(10.0, DistanceParser.resolveEdited(10.0, shown, shown, imperial)!!, 1e-12)
    }

    @Test
    fun `Leerzeichen am Rand zaehlen nicht als Aenderung`() {
        val metric = UnitFormatter(DistanceUnit.METRIC)
        val shown = metric.formatValue(12.35)
        assertEquals(12.35, DistanceParser.resolveEdited(12.35, shown, " $shown ", metric)!!, 1e-12)
    }

    @Test
    fun `geaendertes Feld wird neu gelesen`() {
        val metric = UnitFormatter(DistanceUnit.METRIC)
        val shown = metric.formatValue(12.35)
        assertEquals(15.5, DistanceParser.resolveEdited(12.35, shown, "15,5", metric)!!, 1e-12)
    }

    @Test
    fun `geaendertes Feld in Meilen wird in km umgerechnet`() {
        val imperial = UnitFormatter(DistanceUnit.IMPERIAL)
        val shown = imperial.formatValue(10.0)
        val km = DistanceParser.resolveEdited(10.0, shown, "5", imperial)!!
        assertEquals(5 * UnitFormatter.KM_PER_MILE, km, 1e-9)
    }

    @Test
    fun `ungueltige Aenderung liefert null`() {
        val metric = UnitFormatter(DistanceUnit.METRIC)
        val shown = metric.formatValue(12.35)
        assertNull(DistanceParser.resolveEdited(12.35, shown, "abc", metric))
    }

    @Test
    fun `ohne Originalwert wird immer gelesen`() {
        val metric = UnitFormatter(DistanceUnit.METRIC)
        assertEquals(7.0, DistanceParser.resolveEdited(null, "7", "7", metric)!!, 1e-12)
    }
}
