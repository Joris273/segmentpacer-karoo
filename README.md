# SegmentPacer

**Live-Pacing und Verpflegung für den Hammerhead Karoo.** Aus dem Höhenprofil deiner Route und deinen
Leistungswerten rechnet die App laufend aus, wie viel Watt du bis zur Kuppe oder bis ins Ziel fahren kannst.
Sie zeigt deine W′-Reserve und die Zeit bis oben und meldet nach deinem Verbrauch, wann du trinken und ein
Gel nehmen solltest. Dazu gibt es einen PC-Planer für Windows.

<p>
  <img src="docs/screenshots/datenseite.png" width="240" alt="Datenseite im Zeitfahren: Zeit bis oben, Wattvorgabe und W′ Reserve">
  <img src="docs/screenshots/verpflegung.png" width="240" alt="Meldung: Koffein-Gel, dazu die Leistung, die allein bis ins Ziel geht">
  <img src="docs/screenshots/hauptmenue.png" width="240" alt="Hauptmenü mit geladener Strecke, Profil und Verpflegung">
</p>

> **English summary:** SegmentPacer is a Karoo extension for **live power pacing and fuelling**. It reads the
> elevation profile of the loaded route and continuously computes the power you can sustain, based on your
> critical power, W′ and weight. For uphill time trials it shows a **target that empties your reserve exactly at
> the finish**. For road races it shows a **ceiling** for each climb and for going solo to the finish. The model
> covers two-phase W′ recovery, altitude and fatigue. A **climb time** field shows the minutes left to the top,
> or to the next climb. **Drink and gel alerts** follow your actual energy use instead of a fixed interval.
> Fixed plans with target watts per segment still work, and a Windows tool edits your profile, fuelling and
> plans.
> **The app UI is German only.** Download the APK from the
> [latest release](https://github.com/Joris273/segmentpacer-karoo/releases/latest).
> Tested on Karoo 3. Not affiliated with Hammerhead/SRAM.

---

## Funktionen

- **Vorgabe aus der Strecke:** Die App sucht die höchste Leistung, mit der deine Reserve reicht, und rechnet
  alle 10 bis 20 Sekunden neu. Warst du zu schnell, sinkt die Zahl. Hast du gespart, steigt sie.
- **Zeitfahren und Rennen:** Die App erkennt an der Strecke, was gefragt ist. Im Zeitfahren zeigt sie eine
  Vorgabe, im Rennen eine Obergrenze bis zur Kuppe oder allein bis ins Ziel. Vor jedem längeren Anstieg sagt
  sie an, was dort geht.
- **W′ Reserve:** verbleibende Kraft über der Schwelle in Prozent, mit Höhe über dem Meer, Ermüdung und
  zweiphasiger Erholung. Formeln, Quellen und Grenzen: [docs/Rechengrundlagen.md](docs/Rechengrundlagen.md).
- **Zeit bis oben:** Das Feld „Climb Time“ rechnet mit deiner Leistung, deinem Gewicht und den Steigungen, die
  noch kommen. Zwischen den Bergen zeigt es die Zeit bis zum nächsten. Es geht auch ohne geladene Route.
- **Trinken und Gels:** Du trägst ein, was du dabei hast. Wann etwas dran ist, folgt aus deinem laufenden
  Verbrauch, der Dauer der Fahrt und der Strecke. Koffein kommt spät, in schnellen Abfahrten kommt nichts.
- **Fester Plan:** Zielwatt je Abschnitt mit eigenen Trink- und Gel-Erinnerungen, wie in Version 1.
- **Robust im Rennen:** Umleitung, Tunnel, Ausfall des Leistungsmessers, Absturz und Neustart des Karoo sind
  berücksichtigt und am Gerät geprüft. Danach geht es an derselben Stelle weiter.
- **SegmentPacer Planer** für Windows: Profil, Verpflegung und feste Pläne am PC bearbeiten und übertragen.
- **Testmodus:** schreibt jede Sekunde alle Rechenwerte in ein Protokoll zum Nachrechnen.

## Installation

Die neueste APK findest du unter **[Releases](https://github.com/Joris273/segmentpacer-karoo/releases/latest)**.

- **Karoo 3, per Handy:** Drücke lange auf diesen Link, wähle „Teilen“ und dann
  „Hammerhead Companion App“, danach am Karoo auf „Installieren“ tippen:
  `https://github.com/Joris273/segmentpacer-karoo/releases/latest/download/SegmentPacer-2.1.apk`
- **Per PC (Karoo 2/3):** USB-Debugging einschalten, dann `adb install -r SegmentPacer-2.1.apk`.

Danach legst du die Felder „Target Power“, „W′ Reserve“ und „Climb Time“ auf eine Datenseite, trägst im Profil
CP, W′ und Gewicht ein und lädst eine Route. Die ausführliche Anleitung steht in
**[docs/Anleitung.md](docs/Anleitung.md)**.

## Entwicklung

Bauen, Testen, Signieren, Aufbau des Codes und Eigenheiten des Karoo-SDK:
**[docs/Bauanleitung.md](docs/Bauanleitung.md)** und **[docs/SDK-Eigenheiten.md](docs/SDK-Eigenheiten.md)**.

- `karoo-app/`: Android-Extension (Kotlin, [karoo-ext](https://github.com/hammerheadnav/karoo-ext) 1.1.9)
- `windows-planer/`: SegmentPacer Planer (Python 3.12, CustomTkinter)
- `planformat/`: gemeinsame Formate für Pläne und Profil mit Schema, Beispielen und Vertragsfällen, gegen die
  App und Planer getestet werden
- `referenz/`: unabhängige Nachrechnung der Live-Rechnung in Python, aus der die Goldwerte der Tests stammen

Die Kotlin-Pakete heißen aus historischen Gründen noch `io.hammerhead.rollingpower`. Die App ist
als `de.segmentpacer.karoo` installiert.

## Hinweise

- Privates Projekt, **nicht von Hammerhead/SRAM**. Nutzung auf eigene Verantwortung. Vorgaben und Meldungen
  sind Vorschläge und kein medizinischer Rat.
- Werte von Extensions landen nicht in der FIT-Datei der Fahrt, das legt der Karoo fest.
- Fehler und Ideen bitte als [Issue](https://github.com/Joris273/segmentpacer-karoo/issues)
  melden. Das Fahrtprotokoll (Planer → „Fahrtprotokoll speichern“) hilft bei der Fehlersuche.

## Lizenz

[MIT](LICENSE)
