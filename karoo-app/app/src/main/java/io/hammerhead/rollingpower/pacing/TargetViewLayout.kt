package io.hammerhead.rollingpower.pacing

/**
 * Wie viel Inhalt passt in ein Datenfeld dieser Größe — und wie groß darf die Schrift sein.
 *
 * Nötig geworden, weil feste Schriftgrößen im Fahrtest die Zielwatt unten abgeschnitten
 * haben und die beiden Infozeilen ganz aus dem Feld fielen. Karoo liefert die tatsächliche
 * Feldgröße über `ViewConfig.viewSize` mit; ausgewertet wurde sie bis dahin nicht.
 *
 * Gerechnet wird in Pixeln, weil `viewSize` Pixel liefert und `RemoteViews` die Schriftgröße
 * mit `COMPLEX_UNIT_PX` direkt setzen kann — so entfällt jede Annahme über die Displaydichte.
 */
data class TargetViewLayout(
    val headerPx: Float,
    val primaryPx: Float,
    val subPx: Float,
    val infoPx: Float,
    val showSub: Boolean,
    val showInfo: Boolean
) {
    companion object {
        /**
         * Unterhalb dieser Höhe bleibt nur die Zielzahl.
         *
         * Bewusst großzügig: Eine zusätzliche Zeile kostet Höhe, und zusammen mit dem
         * Tap-Ziel der Kopfzeile schrumpfte die Zielzahl sonst unter das, was sich im
         * Fahren noch ablesen lässt.
         */
        const val MIN_HEIGHT_FOR_SUB = 120

        /** Ab dieser Höhe ist zusätzlich die Segment-/Distanzzeile sinnvoll. */
        const val MIN_HEIGHT_FOR_INFO = 165

        private const val MIN_PRIMARY_PX = 16f

        /**
         * Obergrenze der Schriftgröße. 72 px war zu knapp: Auf einem halben Karoo-Feld
         * braucht es rund 86 px, um die Ziffernhöhe der nativen Felder zu erreichen.
         */
        private const val MAX_PRIMARY_PX = 140f

        /**
         * Breite eines Zeichens im Verhältnis zur Schriftgröße.
         *
         * Damit wird die Zahl an der Feldbreite gedeckelt — und zwar abhängig davon, wie
         * lang sie wirklich ist: „100" darf größer werden als „1234 W". Vorher galt ein
         * fester Teiler für die längstmögliche Zahl, was kurze Werte unnötig klein hielt.
         */
        private const val CHAR_WIDTH_FACTOR = 0.62f

        /**
         * Eine Textzeile belegt mehr als ihre Schriftgröße. Mit diesem Faktor wird aus der
         * Schriftgröße die tatsächlich belegte Zeilenhöhe — sonst passt die Rechnung auf
         * dem Papier und die Zahl ist trotzdem abgeschnitten.
         */
        const val LINE_HEIGHT_FACTOR = 1.3f

        /**
         * Für die große Zahl gilt: Schriftgröße = verfügbare Höhe.
         *
         * Am Gerät ausgemessen: Das native Leistungsfeld bringt bei 126 px Feldhöhe eine
         * 67 px hohe Ziffer unter, unseres kam auf 45–56. Grund war der mitgerechnete Raum
         * für Unterlängen, den Ziffern gar nicht brauchen. Die Zahl sitzt deshalb unten im
         * Feld (siehe `view_target_power.xml`), der leere Rest darunter fällt weg, und die
         * Schriftgröße darf so groß sein wie die Zeile hoch ist.
         */
        const val PRIMARY_LINE_FACTOR = 1.16f

        /**
         * Anteil der gemeldeten Feldhöhe, der tatsächlich verplant wird. Der Rest ist
         * Reserve für Innenabstand und Rundung — ohne sie liegt das Ergebnis exakt auf der
         * Kante, und schon ein Pixel Abweichung schneidet wieder ab.
         */
        const val USABLE_SHARE = 1.0f

        /**
         * Vertikaler Innenabstand in dp: Container `padding="1dp"` (oben + unten = 2 dp) plus
         * Kopfzeile `paddingTop="3dp"` + `paddingBottom="3dp"` (= 6 dp) = 8 dp (Audit M5).
         *
         * Die Kopfzeile ist das Tap-Ziel für die Einstellungen; ohne diesen Zuschlag wäre
         * sie zu schmal zum Treffen. Er muss hier mitgerechnet werden, sonst verschiebt er
         * den übrigen Inhalt nach unten aus dem Feld heraus.
         *
         * Bewusst in dp und mit der Displaydichte umgerechnet: Als fester Pixelwert galt
         * die Rechnung nur für die 300 dpi des Karoo 3 und wäre auf jedem anderen Gerät
         * falsch.
         */
        const val HEADER_TOUCH_PADDING_DP = 8f

        /** Dichte des Karoo 3 (300 dpi) — Rückfall, wenn keine gemeldet wird. */
        const val DEFAULT_DENSITY = 1.875f

        // Rückfallgrößen bei unbekannter Feldgröße, in dp.
        const val FALLBACK_HEADER_DP = 9f
        const val FALLBACK_PRIMARY_DP = 20f
        const val FALLBACK_SUB_DP = 8f
        const val FALLBACK_INFO_DP = 7f

        /**
         * @param widthPx Breite des Feldes, @param heightPx dessen Höhe.
         *
         * Unplausible Größen (0 oder negativ, etwa wenn ein Gerät nichts meldet) ergeben
         * eine konservative Aufteilung: lieber eine etwas kleinere Zahl als eine
         * abgeschnittene.
         */
        /**
         * @param wantsSub ob der Zustand überhaupt eine Unterzeile hat. Im Normalbetrieb
         *   zeigen die Felder nur Kopfzeile und Zahl — so groß wie die nativen Karoo-Felder.
         *   Eine Unterzeile gibt es nur in Ausnahmen („Kein Signal", „Pausiert"), und dann
         *   ist die etwas kleinere Zahl der richtige Tausch.
         * @param wantsInfo ob eine dritte Zeile Inhalt hätte (nur in hohen Feldern sichtbar).
         * @param primaryChars Länge der großen Zahl inklusive Einheit; steuert den
         *   Breitendeckel.
         */
        fun forSize(
            widthPx: Int,
            heightPx: Int,
            density: Float = DEFAULT_DENSITY,
            wantsSub: Boolean = false,
            wantsInfo: Boolean = false,
            primaryChars: Int = 6
        ): TargetViewLayout {
            val safeDensity = density.coerceAtLeast(0.5f)
            if (widthPx <= 0 || heightPx <= 0) {
                // Unbekannte Feldgröße: konservativ, aber in dp geführt und mit der Dichte
                // umgerechnet. Feste Pixelwerte (frühere Fassung) ergaben auf dem Karoo 3
                // eine Zielzahl von nur etwa 14 dp. Am Gerät liefert Karoo bislang immer
                // eine echte Größe — dies ist reine Absicherung.
                return TargetViewLayout(
                    headerPx = FALLBACK_HEADER_DP * safeDensity,
                    primaryPx = FALLBACK_PRIMARY_DP * safeDensity,
                    subPx = FALLBACK_SUB_DP * safeDensity,
                    infoPx = FALLBACK_INFO_DP * safeDensity,
                    showSub = false,
                    showInfo = false
                )
            }
            val headerPaddingPx = HEADER_TOUCH_PADDING_DP * safeDensity

            // Die Extension zeichnet den Header selbst (UpdateGraphicConfig showHeader=false).
            // Grund: `viewSize` meldet die Feldgröße INKLUSIVE des Karoo-Headers, ohne
            // preiszugeben, wie viel davon er belegt. Mit eigenem Header ist die Rechnung
            // deterministisch — genau daran ist die vorige Fassung gescheitert, die die
            // volle Höhe für den Inhalt verplante und die Zielwatt abschnitt.
            val usable = heightPx * USABLE_SHARE

            val showSub = wantsSub && heightPx >= MIN_HEIGHT_FOR_SUB
            val showInfo = wantsInfo && heightPx >= MIN_HEIGHT_FOR_INFO

            // Zuerst die kleinen Zeilen, der Rest gehört der Zielzahl. Andersherum — ein
            // fester Anteil für die Zahl — blieb bei drei Zeilen Platz ungenutzt, und ein
            // größeres Feld bekam dadurch eine kleinere Schrift als ein kleineres.
            //
            // Die Kopfzeile ist bewusst kräftig: In der ersten Fassung war sie halb so groß
            // wie bei den nativen Karoo-Feldern und im Fahren schlecht zu lesen.
            val headerPx = (usable * 0.16f).coerceIn(15f, 24f)
            val subPx = if (showSub) (usable * 0.13f).coerceIn(10f, 18f) else 0f
            val infoPx = if (showInfo) (usable * 0.11f).coerceIn(9f, 14f) else 0f

            val consumedByLines =
                (headerPx + subPx + infoPx) * LINE_HEIGHT_FACTOR + headerPaddingPx
            val byHeight = (usable - consumedByLines) / PRIMARY_LINE_FACTOR

            // Zusätzlich an der Breite deckeln, sonst wäre die Zahl in schmalen Feldern
            // seitlich abgeschnitten statt unten.
            val byWidth = widthPx / (CHAR_WIDTH_FACTOR * primaryChars.coerceAtLeast(1))
            val primary = minOf(byHeight, byWidth).coerceIn(MIN_PRIMARY_PX, MAX_PRIMARY_PX)

            return TargetViewLayout(
                headerPx = headerPx,
                primaryPx = primary,
                subPx = subPx,
                infoPx = infoPx,
                showSub = showSub,
                showInfo = showInfo
            )
        }
    }
}
