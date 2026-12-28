# SegmentPacer – Bauanleitung und Entwicklung

Diese Datei beschreibt, wie man den Quellcode baut, testet, signiert und aufs Gerät bringt, wie er
aufgebaut ist und worauf man achten muss.

```
karoo-app\        Android-Projekt (Kotlin, karoo-ext 1.1.9)
windows-planer\   SegmentPacer Planer (Python 3.12, CustomTkinter)
planformat\       gemeinsame Formate für Pläne und Profil: Schema, Beispiele, Vertragsfälle
referenz\         unabhängige Nachrechnung der Live-Rechnung in Python, Quelle der Goldwerte
docs\             Anleitung, Rechengrundlagen, diese Bauanleitung, Prüfbericht, SDK-Eigenheiten, Screenshots
```

---

## 1. Voraussetzungen

| Werkzeug | Version (gebaut und geprüft) |
|---|---|
| JDK | 17 (17.0.13) als `JAVA_HOME` |
| Android SDK | Platform 34, Build-Tools 36, Platform-Tools (adb) |
| Gradle | Wrapper 9.7.1 (liegt bei, auch mit 8.14 geprüft), Android Gradle Plugin 8.5.2, Kotlin 2.0.0 |
| karoo-ext | 1.1.9, über JitPack (`com.github.hammerheadnav:karoo-ext`), kein Token nötig |
| Python | 3.12.10, dazu `pip install -r windows-planer\requirements.txt` |

---

## 2. App bauen

```powershell
cd karoo-app
copy local.properties.example local.properties   # einmalig pro Rechner, Pfade anpassen
.\gradlew.bat testDebugUnitTest                   # Unit-Tests
.\gradlew.bat assembleRelease                     # -> app\build\outputs\apk\release\SegmentPacer-2.1.apk
```

**Signatur:** Der Schlüssel liegt nicht im Repository. `local.properties` (per `.gitignore`
ausgeschlossen) verweist mit `karoo.signing.file=<Pfad>\signing.properties` auf eine Datei außerhalb
des Repos. Diese enthält `karoo.keystore`, `karoo.keystore.password`, `karoo.key.alias` und
`karoo.key.password`. Fehlt sie, entsteht eine **unsignierte** Release-APK.

**Eigene Builds:** Zum Ausprobieren reicht `.\gradlew.bat assembleDebug` (Debug-Signatur). Mit einem
eigenen Schlüssel geht auch ein Release. Eine anders signierte APK lässt sich aber nicht über die
offizielle Release-Version installieren. Android verlangt dann erst die Deinstallation, und dabei
gehen die Pläne auf dem Gerät verloren.

> Die offiziellen Releases sind mit diesem Zertifikat signiert (SHA-256):
> `19a53eec01d1f5fb27f8ce9fbd0d4c6d7a4b60c794165ae4295edb2491cfa245`
> Prüfen lässt es sich mit `apksigner verify --print-certs SegmentPacer-2.1.apk`.
> Für den Maintainer: Der Schlüssel ist unersetzlich. Ohne ihn gibt es keine Updates für
> installierte Apps, deshalb immer eine zweite Sicherung aufbewahren.

**Kennung und Pakete:** Die App ist als `de.segmentpacer.karoo` installiert (`applicationId`), die
Kotlin-Pakete heißen aber weiterhin `io.hammerhead.rollingpower`. Das ist bewusst so, damit der
geprüfte Code unverändert bleibt. Wer die Kennung ändert, muss sie auch an diesen Stellen ändern:
`PlanActivationReceiver` (Actions), `AndroidManifest.xml` (intent-filter) und `windows-planer\karoo_plan_tool\device.py`
(`PACKAGE`). Die Extension-Id `rolling_power` und die Feld-Ids (`custom_*`) nicht ändern, sonst
verlieren die Datenseiten des Karoo die Felder.

**Versionen:** `versionCode` und `versionName` stehen in `karoo-app\app\build.gradle.kts`. Jedes Update
braucht einen höheren `versionCode`. App und Planer haben getrennte Nummern. Welche App der Planer mindestens
braucht, steht in `windows-planer\karoo_plan_tool\geraete.py` (`EMPFOHLENE_APP_VERSION`).
Nach einer neuen `versionName` immer mit `.\gradlew.bat clean assembleRelease` bauen. Ohne `clean` übersetzt
Gradle nicht jede Datei neu, und im Fahrtprotokoll steht beim Start der App weiter die alte Nummer.

### Bekannte Fallen beim Bauen (Windows)
- **Gradle sperrt `app\build`** (`AccessDeniedException`). Abhilfe: `.\gradlew.bat --stop`,
  `app\build` löschen, noch einmal bauen. `org.gradle.vfs.watch=false` steht schon in
  `gradle.properties`.
- **Ein fehlgeschlagener Build hinterlässt die alte APK.** Vor jedem `adb install` den
  **Zeitstempel der APK** prüfen.
- Minify bleibt aus. karoo-ext nutzt kotlinx.serialization, ohne gepflegte ProGuard-Regeln bricht
  das erst zur Laufzeit.

---

## 3. Aufs Gerät bringen und prüfen

```powershell
$adb = "$env:USERPROFILE\Android\sdk\platform-tools\adb.exe"   # adb liegt hier nicht im PATH
& $adb install -r karoo-app\app\build\outputs\apk\release\SegmentPacer-2.1.apk
& $adb shell dumpsys package de.segmentpacer.karoo | findstr versionName
& $adb shell tail -n 20 /sdcard/Android/data/de.segmentpacer.karoo/files/logs/pacing.log
& $adb logcat -d -b crash
```

- **Protokolle:** `files/logs/pacing.log` enthält Ereignisse ab INFO, Route und W′ alle 10 s,
  rotierend 2 × 256 KB. Dort steht nach einem Absturz auch dessen Ursache. `files/logs/diagnostics.log`
  ist das Sekundenprotokoll des Testmodus, 2 × 8 MB, das reicht für mehr als einen Renntag.
- **Aktiven Stand lesen:** Die SharedPreferences der Release-Version sind per adb nicht lesbar.
  `& $adb shell am broadcast -n de.segmentpacer.karoo/io.hammerhead.rollingpower.data.PlanActivationReceiver -a de.segmentpacer.karoo.EXPORT_ACTIVE`
  schreibt den aktiven Plan nach `files/active.json`, dasselbe mit `EXPORT_PROFILE` Profil, Verpflegung und
  Modus nach `files/profil.json`. Alle Aktionen stehen in `planformat\README.md`.
- **Nie ▶ auf dem Startbildschirm drücken**, nur um Felder zu sehen. Das startet eine Aufzeichnung.

### Testmodus und Nachrechnen
Den Schalter unten im Hauptmenü einschalten. Dann entsteht jede Sekunde eine Zeile mit
`schlüssel=wert` (`pacing/TickTrace.kt`), dazu eine `HEAD`-Kopfzeile mit CP, W′, Modell und Plan
bei jeder Änderung. Am Ende der Fahrt geht der Testmodus von selbst aus. Die Skripte rechnen Fahrten mit
festem Plan nach, für die Live-Rechnung siehe unten:

```powershell
& $adb pull /sdcard/Android/data/de.segmentpacer.karoo/files/logs/diagnostics.log .
python windows-planer\tools\check_wprime.py  diagnostics.log   # W′ Schritt für Schritt
python windows-planer\tools\check_rolling.py diagnostics.log   # Rolling-Schnitt
```

Trick für einen schonenden W′-Test am Trainer: **CP vorübergehend senken** (z. B. 150 W), dann
reichen lockere 200 W. Danach CP zurückstellen und den Testmodus ausschalten.

### Live-Rechnung nachrechnen
`referenz\rechenkern.py` ist eine zweite, unabhängig geschriebene Fassung der ganzen Live-Rechnung.
`referenz\goldwerte.py` erzeugt daraus `karoo-app\app\src\test\resources\goldwerte_live.json`, und
`LiveGoldwerteTest` prüft die App gegen diese Werte. Wer eine Formel oder Konstante ändert, ändert deshalb
beide Seiten und erzeugt die Goldwerte neu. Woher die Zahlen kommen, steht in `docs\Rechengrundlagen.md`.

---

## 4. Planer bauen

```powershell
cd windows-planer
pip install -r requirements.txt
python -m pytest              # Tests
.\build.ps1                   # Tests + dist\SegmentPacer-Planer-2.0.exe
```

`build.ps1` nicht mit `2>&1` aufrufen, sonst bricht PowerShell 5.1 an der stderr-Ausgabe von
PyInstaller ab. Die Datei bleibt ohne Umlaute, weil PS 5.1 sie als ANSI liest.

**Planformat:** Das JSON-Format teilen sich `windows-planer\karoo_plan_tool\plan.py` und
`karoo-app\…\data\PlanFile.kt` (formatVersion 2), beschrieben in `planformat\README.md`.
**Änderungen immer auf beiden Seiten.** Beide werden gegen dieselben Fälle in
`planformat\vertragsfaelle.json` getestet (`test_vertrag.py` und `PlanVertragTest.kt`): Ein neuer
Grenzfall gehört zuerst dorthin. Gemeinsame Grenzwerte sind die Segment-Toleranz (`EPSILON_KM` = 5 m) und
die höchste Zielleistung (2000 W), jeweils in `validation.py` und `SegmentValidator.kt`.

**Profil:** Leistungswerte, Verpflegung und Modus stehen in einer eigenen Datei
(`windows-planer\karoo_plan_tool\profil.py` und `karoo-app\…\data\ProfileFile.kt`). Die gemeinsamen
Fälle dafür sind `planformat\profilfaelle.json`.

---

## 5. Aufbau der App

Einstieg ist `RollingPowerExtension.kt`. Ihr Kopf beschreibt die **Thread-Regel**:
Binder-Threads schreiben nur `@Volatile`-Schnappschüsse, alle Logikobjekte gehören dem
Tick-Thread, der im Sekundentakt läuft. Diese Regel beim Ändern unbedingt einhalten.

| Datei (`karoo-app\app\src\main\java\io\hammerhead\rollingpower\`) | Aufgabe |
|---|---|
| `RollingPowerExtension.kt` | Streams, Tick-Schleife, Datenfelder, Zustellung der Meldungen |
| `PacingApplication.kt` | Protokoll starten, Abstürze und das letzte Prozessende festhalten |
| `pacing\PacingEngine.kt` | Rechenkern: ein Aufruf je Sekunde, verbindet alle folgenden Teile |
| `live\LiveCoach.kt` | Live-Rechnung: Modus, Vorgabe, Reserve, Meldungen. Rechnet im Hintergrund, die Anzeige wartet nie |
| `live\Course.kt` | Streckenprofil: Höhen einlesen und glätten, Anstiege finden, Bergzeitfahren erkennen |
| `live\PaceSolver.kt`, `SpeedTable.kt` | Höchste Leistung suchen, mit der die Reserve reicht; Tempo aus Leistung und Steigung |
| `live\EnergyModel.kt` | Reserve mit Sauerstoff-Nachlauf, zweiphasiger Erholung, Höhe und Ermüdung |
| `live\ArrivalEstimator.kt` | Zeit bis ins Ziel und bis zum nächsten Berg aus Profil und eigenem Tempo |
| `live\ClimbTimer.kt` | Zeit bis oben, was ein Berg für den nächsten lehrt, und die ruhige Zahl |
| `live\GradeShare.kt` | Wie sich die Leistung am Berg nach der Steigung verteilt |
| `live\ClimbGuide.kt` | Bergfeld: welcher Anstieg gilt, was gezählt wird, auch ohne Route und mit festem Plan |
| `live\RecentPower.kt` | Ruhiger Schnitt für die Farbe, beginnt nach einem deutlichen Wechsel neu |
| `live\FuelPlanner.kt`, `FuelCheck.kt` | Wann getrunken und gegessen wird; ob der Vorrat reicht |
| `alerts\LiveTexts.kt` | Alle Texte der Live-Rechnung für Felder, Meldungen und Menüs |
| `pacing\PowerSampleSource.kt` | Unterscheidet Rollen (0 W) von Sensorabriss (kein Wert) |
| `pacing\RollingPowerBuffer.kt` | Zeitfenster-Mittel in O(1), Neusummierung gegen Drift |
| `pacing\WindowClock.kt` | Fenster-Uhr: steht in der Pause, Neustart nach ≥ 2 min Pause |
| `pacing\SegmentRollingAverage.kt` | Rolling ab Segmentbeginn |
| `pacing\RouteProgressTracker.kt` | Routen-km: halten, nach 300 m (ohne GPS sofort) über den Tacho schätzen, wieder aufsetzen; Vorstartzone, Schutz gegen 0-m-Meldungen und Sprünge |
| `pacing\SegmentResolver.kt` | Segmentwahl mit 30 m Hysterese, manueller Pin |
| `pacing\ColorStateMachine.kt` | Toleranzvergleich und Entprellung |
| `pacing\WPrimeBalance.kt` | W′bal: Skiba ODE (Differential), Skiba 2012 und Bartram (Integral, mittleres D_CP) |
| `pacing\WPrimeAlarm.kt` | W′-Untergrenze je Segment, danach noch einmal bei 50 % und 25 % |
| `pacing\RideTimeSource.kt`, `HydrationTimer.kt`, `NutritionScheduler.kt` | Fahrzeit und Erinnerungen |
| `pacing\AlertQueue.kt`, `alerts\AlertFactory.kt` | Meldungen nacheinander zustellen, Inhalt und Aussehen |
| `pacing\RideSnapshot.kt`, `RideResume.kt`, `data\RideSnapshotJson.kt` | Fahrtstand alle 5 s sichern, nach Absturz oder Neustart prüfen und fortsetzen |
| `pacing\TargetViewLayout.kt`, `TargetViewState.kt`, `ViewRenderCoordinator.kt` | Feldlayout nach Feldgröße, Zeichnen nur bei Änderung |
| `pacing\TickTrace.kt` | Zeilenformat des Testmodus |
| `data\SettingsManager.kt` | Einstellungen, Profil, Verpflegung, Fahrtstand (eigene Datei `karoo_pacing_runtime`) |
| `data\PlanLibrary.kt`, `PlanFile.kt`, `ProfileFile.kt`, `PlanActivationReceiver.kt` | Pläne, Profil und die Schnittstelle zum Planer |
| `data\DiagnosticsLog.kt` | Protokolldateien |

Die rechnenden Klassen unter `pacing\` und `live\` sind frei von Android-Code und durch Unit-Tests abgedeckt
(`karoo-app\app\src\test\…`).

---

## 6. Historie (Kurzfassung)

- **v1:** erster Stand (rollierender Leistungsschnitt, Zielwatt je Segment).
- **v2:** Sanierung nach externem Prüfbericht (`docs\CODE_REVIEW_BERICHT.md`), Trink- und
  Gel-Erinnerungen, Plan-Bibliothek, PC-Tool.
- **v3:** W′-Reserve samt Athletenwerten, Planformat 2.
- **v3.1 (Peer-Review 23.09.2026):**
  - Fenster-Uhr für Pausen und Mindestdaten für die Farbe.
  - W′-Stand in eigener Datei, Integralmodell für Skiba 2012 und Bartram, W′ darf unter 0 fallen.
  - Navigationszustand bleibt beim Fahrtende erhalten.
  - Vorstartzone für die Startaufstellung, Testmodus.
  - Schutz gegen „0 m bis zum Ziel“ nach einem Einsatz im Rennen.
- **SegmentPacer 1.0 (27.09.2026):** Stand v3.1, neuer Name und eigene Kennung.
- **SegmentPacer 1.1 (Dezember 2026):**
  - Meldungen nacheinander mit Vorrang, Wiederholung für Gels, offene Erinnerung in der Zielkachel.
  - Kilometer läuft auf Umleitungen und im Tunnel über den Tacho weiter.
  - Fahrtstand übersteht Absturz und Neustart, Abstürze stehen im Protokoll.
  - Trink-Takt nach `ELAPSED_TIME`, Ausfall des Leistungsmessers nach 8 s sichtbar.
  - W′-Warnung in drei Stufen. Rechenwege mit Literatur und Gegenrechnung geprüft (`docs\Rechengrundlagen.md`).
  - Planer bestätigt erst nach Prüfsumme und Zurücklesen, gemeinsames Planformat mit Vertragstests.
- **SegmentPacer 2.0 (Dezember 2026):**
  - Live-Rechnung aus dem Höhenprofil der Route: Vorgabe im Zeitfahren, Obergrenze im Rennen.
  - Reserve mit Sauerstoff-Nachlauf, zweiphasiger Erholung, Höhe und Ermüdung.
  - Trinken und Gels nach laufendem Verbrauch und mitgeführtem Vorrat.
  - Eigene Menüs für Profil und Verpflegung, dieselbe Seite im Planer. Feste Pläne sind ein Modus.
  - Unabhängige Nachrechnung in Python als Quelle der Testwerte.
- **SegmentPacer 2.1 (Dezember 2026):**
  - Neues Feld „Climb Time“ (`custom_climb_time`): Zeit bis oben, sonst bis zum nächsten Berg oder ins Ziel. Auch
    ohne Route und mit festem Plan.
  - Zeit bis ins Ziel stimmt jetzt auch nach einem Start aus dem Stand.
  - Einfahren, Umleitungen und ein neues Profil unterwegs bringen Zeiten und Vorgabe nicht mehr durcheinander.
  - Der Planer bleibt bei 2.0.
