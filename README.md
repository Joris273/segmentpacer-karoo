# SegmentPacer

**Watt-Pacing nach Streckensegmenten für den Hammerhead Karoo**, mit W′-Reserve,
ruhigem Rolling-Power-Wert sowie Trink- und Gel-Erinnerungen. Dazu gibt es einen PC-Planer zum
Bearbeiten und Übertragen der Pläne.

<p>
  <img src="docs/screenshots/datenseite.png" width="240" alt="Datenseite mit Target Power und W′ Reserve">
  <img src="docs/screenshots/einstellungen.png" width="240" alt="Einstellungen">
  <img src="docs/screenshots/plaene.png" width="240" alt="Plan-Bibliothek">
</p>

> **English summary:** SegmentPacer is a Karoo extension for **segment-based power pacing**. You
> define target watts per section of your route. A colour-coded data field shows whether you are
> on target (green), too hard (red) or too easy (orange). It also shows your **W′ balance**
> (Skiba / Bartram models) and a rolling-power average, and it sends drink and gel reminders. A
> Windows tool lets you edit plans on the PC and push them to the Karoo via adb.
> **The app UI is German only.** Download the APK from the
> [latest release](https://github.com/Joris273/segmentpacer-karoo/releases/latest).
> Tested on Karoo 3. Not affiliated with Hammerhead/SRAM.

---

## Funktionen

- **Target Power:** große Zielwatt-Zahl je Segment. Die Hintergrundfarbe zeigt, ob du im
  Zielbereich liegst (Toleranz und Entprellung einstellbar).
- **Vergleichswert wählbar:** 3-s-Leistung, Rolling Power oder „Rolling ab Segmentbeginn“.
- **W′ Reserve:** verbleibende anaerobe Kapazität in Prozent nach Skiba (Differentialmodell),
  Skiba 2012 oder Bartram 2018. Warnung, wenn sie in einem Segment unter eine Grenze fällt, danach
  noch einmal bei 50 % und 25 %. Formeln, Quellen und Grenzen:
  [docs/Rechengrundlagen.md](docs/Rechengrundlagen.md).
- **Routen-Distanz:** Das Pacing folgt dem Fortschritt auf der geladenen Route. Auf Umleitungen und
  im Tunnel läuft der Kilometer weiter, beim Wiedereinstieg gilt wieder die Route.
  Rundkurse, die Startaufstellung vor dem Routenbeginn und falsche „0 m bis zum Ziel“-Meldungen
  des Karoo sind berücksichtigt.
- **Pausen:** Nach einem Ampelstopp läuft der Schnitt nahtlos weiter, nach einer langen Pause
  beginnt er neu.
- **Erinnerungen:** Trinken nach reiner Fahrzeit, Gels an festen Kilometern (normal oder Koffein).
  Gleichzeitig fällige Meldungen kommen nacheinander, ein Gel wird einmal wiederholt.
- **Absturz oder Neustart:** Die App macht an derselben Stelle weiter, mit W′, Trink-Takt und
  erledigten Gels.
- **Plan-Bibliothek** am Karoo und **SegmentPacer Planer** für Windows.
- **Testmodus:** schreibt jede Sekunde alle Rechenwerte in ein Protokoll. Mit den Skripten in
  `windows-planer/tools` lassen sich W′ und Rolling Power unabhängig nachrechnen.

## Installation

Die neueste APK findest du unter **[Releases](https://github.com/Joris273/segmentpacer-karoo/releases/latest)**.

- **Karoo 3, per Handy:** Drücke lange auf diesen Link, wähle „Teilen“ und dann
  „Hammerhead Companion App“, danach am Karoo auf „Installieren“ tippen:
  `https://github.com/Joris273/segmentpacer-karoo/releases/latest/download/SegmentPacer-1.1.apk`
- **Per PC (Karoo 2/3):** USB-Debugging einschalten, dann `adb install -r SegmentPacer-1.1.apk`.

Danach legst du die Felder „Target Power“, „W′ Reserve“ und „Rolling Power“ auf eine Datenseite.
Anschließend trägst du die Athletenwerte (CP, W′) ein und legst einen Plan an. Die ausführliche
Anleitung steht in **[docs/Anleitung.md](docs/Anleitung.md)**.

## Entwicklung

Bauen, Testen, Signieren, Aufbau des Codes und Eigenheiten des Karoo-SDK:
**[docs/Bauanleitung.md](docs/Bauanleitung.md)** und **[docs/SDK-Eigenheiten.md](docs/SDK-Eigenheiten.md)**.

- `karoo-app/`: Android-Extension (Kotlin, [karoo-ext](https://github.com/hammerheadnav/karoo-ext) 1.1.9)
- `windows-planer/`: SegmentPacer Planer (Python 3.12, CustomTkinter)
- `planformat/`: gemeinsames Planformat mit Schema, Beispielplan und Vertragsfällen, gegen die
  App und Planer getestet werden

Die Kotlin-Pakete heißen aus historischen Gründen noch `io.hammerhead.rollingpower`. Die App ist
als `de.segmentpacer.karoo` installiert.

## Hinweise

- Privates Projekt, **nicht von Hammerhead/SRAM**. Nutzung auf eigene Verantwortung.
- Werte von Extensions landen nicht in der FIT-Datei der Fahrt, das legt der Karoo fest.
- Fehler und Ideen bitte als [Issue](https://github.com/Joris273/segmentpacer-karoo/issues)
  melden. Das Fahrtprotokoll (Planer → „Fahrtprotokoll speichern“) hilft bei der Fehlersuche.

## Lizenz

[MIT](LICENSE)
