package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hintergrund: Im Fahrtest war die Zielleistung erst unten abgeschnitten (feste
 * Schriftgrößen), später im Vergleich mit anderen Datenfeldern schlicht zu klein —
 * Kopfzeile winzig, Zahl halb so groß wie im nativen Leistungsfeld. Die Felder zeigen
 * deshalb im Normalbetrieb nur Kopfzeile und Zahl.
 */
class TargetViewLayoutTest {

    /** Die vom Gerät gemeldete Größe eines halben Feldes: `viewSize=(238, 126)`. */
    private val realField = TargetViewLayout.forSize(widthPx = 238, heightPx = 126)

    @Test
    fun `im Normalbetrieb gehoert die Hoehe der Zahl`() {
        // Ohne Unterzeile muss die Zahl in die Größenordnung der nativen Karoo-Felder
        // kommen (dort etwa 46–60 px bei dieser Feldgröße).
        assertTrue("Zahl nur ${realField.primaryPx}px", realField.primaryPx >= 55f)
        assertFalse(realField.showSub)
        assertFalse(realField.showInfo)
    }

    @Test
    fun `die Kopfzeile ist gut lesbar`() {
        // Vorher 14 px und damit deutlich kleiner als bei anderen Feldern.
        assertTrue("Kopfzeile nur ${realField.headerPx}px", realField.headerPx >= 17f)
        assertTrue(
            "Kopfzeile (${realField.headerPx}) darf die Zahl (${realField.primaryPx}) nicht überragen",
            realField.headerPx < realField.primaryPx
        )
    }

    @Test
    fun `eine Ausnahmemeldung bekommt ihre Zeile`() {
        val layout = TargetViewLayout.forSize(238, 126, wantsSub = true)
        assertTrue(layout.showSub)
        // Die Zahl wird dafür kleiner — das ist der gewollte Tausch.
        assertTrue(layout.primaryPx < realField.primaryPx)
        assertTrue("Zahl nur ${layout.primaryPx}px", layout.primaryPx >= 40f)
    }

    @Test
    fun `alles zusammen passt in die Feldhoehe`() {
        // Gerechnet wird mit der tatsächlich belegten Zeilenhöhe, nicht mit der bloßen
        // Schriftgröße — sonst passt die Rechnung und der Text ist trotzdem abgeschnitten.
        for (width in listOf(235, 470)) {
            for (height in listOf(95, 110, 130, 155, 200, 300)) {
                for (sub in listOf(false, true)) {
                    val layout = TargetViewLayout.forSize(
                        width, height, wantsSub = sub, wantsInfo = true
                    )
                    // Die große Zahl rechnet mit dem knapperen Faktor: Der Raum für
                    // Unterlängen bleibt bei Ziffern ohnehin leer.
                    var small = layout.headerPx
                    if (layout.showSub) small += layout.subPx
                    if (layout.showInfo) small += layout.infoPx
                    val used = small * TargetViewLayout.LINE_HEIGHT_FACTOR +
                        layout.primaryPx * TargetViewLayout.PRIMARY_LINE_FACTOR +
                        TargetViewLayout.HEADER_TOUCH_PADDING_DP * TargetViewLayout.DEFAULT_DENSITY
                    assertTrue(
                        "Bei ${width}x${height}px (sub=$sub) belegt der Inhalt ${used}px",
                        // Ein halbes Pixel Toleranz: Die Rechnung läuft in Fließkomma.
                        used <= height + 0.5f
                    )
                }
            }
        }
    }

    @Test
    fun `kurze Zahlen duerfen groesser werden als lange`() {
        // "100" (W′-Feld) hat mehr Luft als "1234 W" — vorher galt ein fester Teiler für
        // die längstmögliche Zahl und hielt kurze Werte unnötig klein.
        val kurz = TargetViewLayout.forSize(238, 126, primaryChars = 3)
        val lang = TargetViewLayout.forSize(238, 126, primaryChars = 8)
        assertTrue(kurz.primaryPx >= lang.primaryPx)
    }

    @Test
    fun `schmales Feld begrenzt die Zahl ueber die Breite`() {
        // Ein hohes, aber schmales Feld darf die Zahl nicht seitlich abschneiden.
        val layout = TargetViewLayout.forSize(widthPx = 120, heightPx = 300, primaryChars = 6)
        assertTrue("Zahl zu breit: ${layout.primaryPx}px", layout.primaryPx * 6 * 0.58f <= 120.01f)
    }

    @Test
    fun `die Unterzeile erscheint nur, wenn sie Inhalt hat`() {
        assertFalse(TargetViewLayout.forSize(470, 300, wantsSub = false).showSub)
        assertTrue(TargetViewLayout.forSize(470, 300, wantsSub = true).showSub)
        // Und nur, wenn das Feld hoch genug ist.
        assertFalse(TargetViewLayout.forSize(235, 95, wantsSub = true).showSub)
    }

    @Test
    fun `innerhalb einer Stufe waechst die Schrift mit der Hoehe`() {
        var previous = 0f
        for (height in 90..320 step 5) {
            val layout = TargetViewLayout.forSize(470, height)
            assertTrue(
                "Bei ${height}px schrumpfte die Schrift von $previous auf ${layout.primaryPx}",
                layout.primaryPx >= previous - 0.01f
            )
            previous = layout.primaryPx
        }
    }

    @Test
    fun `andere Displaydichte verschiebt die Aufteilung korrekt`() {
        // Das Tap-Ziel der Kopfzeile steht im Layout in dp. Wäre der Zuschlag als fester
        // Pixelwert gerechnet, stimmte die Aufteilung nur auf dem Karoo 3 (300 dpi).
        // Breites Feld, damit wirklich die Höhe entscheidet und nicht der Breitendeckel.
        val dense = TargetViewLayout.forSize(600, 126, density = 3.0f)
        val sparse = TargetViewLayout.forSize(600, 126, density = 1.0f)
        assertTrue(
            "Höhere Dichte muss mehr Höhe für das Tap-Ziel abziehen",
            dense.primaryPx < sparse.primaryPx
        )

        for (density in listOf(1.0f, 1.5f, 1.875f, 2.0f, 3.0f)) {
            val layout = TargetViewLayout.forSize(238, 126, density)
            val used = layout.headerPx * TargetViewLayout.LINE_HEIGHT_FACTOR +
                layout.primaryPx * TargetViewLayout.PRIMARY_LINE_FACTOR +
                TargetViewLayout.HEADER_TOUCH_PADDING_DP * density
            assertTrue("Bei Dichte $density belegt der Inhalt ${used}px", used <= 126f)
        }
    }

    @Test
    fun `unplausible Groesse liefert konservative Werte`() {
        for (layout in listOf(
            TargetViewLayout.forSize(0, 0),
            TargetViewLayout.forSize(-5, 100),
            TargetViewLayout.forSize(100, -5)
        )) {
            assertTrue(layout.primaryPx > 0)
            assertFalse(layout.showSub)
            assertFalse(layout.showInfo)
        }
    }

    @Test
    fun `Rueckfall bei unbekannter Groesse skaliert mit der Dichte`() {
        val karoo3 = TargetViewLayout.forSize(0, 0, density = 1.875f)
        val lowDensity = TargetViewLayout.forSize(0, 0, density = 1.0f)
        assertEquals(TargetViewLayout.FALLBACK_PRIMARY_DP * 1.875f, karoo3.primaryPx, 0.01f)
        assertTrue(karoo3.primaryPx > lowDensity.primaryPx)
    }

    @Test
    fun `Schriftgroesse bleibt in sinnvollen Grenzen`() {
        val huge = TargetViewLayout.forSize(2000, 2000, wantsSub = true, wantsInfo = true)
        assertEquals(140f, huge.primaryPx, 0.01f)
        assertTrue(huge.headerPx <= 26f)
        assertTrue(huge.subPx <= 18f)
        assertTrue(huge.infoPx <= 14f)
    }

    @Test
    fun `HEADER_TOUCH_PADDING_DP entspricht dem realen XML-Padding (2dp Container + 6dp Header)`() {
        // Audit M5: view_target_power.xml hat padding=1dp am Container (2dp) und 3dp oben/unten
        // am Header (6dp) = 8dp gesamt.
        assertEquals(8f, TargetViewLayout.HEADER_TOUCH_PADDING_DP, 0.01f)
    }
}
