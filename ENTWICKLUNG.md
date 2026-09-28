# SegmentPacer – Entwicklung

Diese Datei beschreibt, wie man den Quellcode baut, testet, signiert und aufs Gerät bringt, wie er
aufgebaut ist und worauf man achten muss. SegmentPacer 1.0 entspricht dem im Rennen geprüften
Entwicklungsstand **v3.1** der Vorgängerversion „Pacing & Power“.

```
app\        Android-Projekt (Kotlin, karoo-ext 1.1.9)
planer\     SegmentPacer Planer (Python 3.12, CustomTkinter)
docs\       Anleitung, Prüfbericht, SDK-Eigenheiten, Screenshots
```

---

## 1. Voraussetzungen

| Werkzeug | Version (gebaut und geprüft) |
|---|---|
| JDK | 17 (17.0.13) als `JAVA_HOME` |
| Android SDK | Platform 34, Build-Tools 36, Platform-Tools (adb) |
| Gradle | Wrapper 8.14 (liegt bei), Android Gradle Plugin 8.5.2, Kotlin 2.0.0 |
| karoo-ext | 1.1.9, über JitPack (`com.github.hammerheadnav:karoo-ext`), kein Token nötig |
| Python | 3.12.10, dazu `pip install -r planer\requirements.txt` |

---

## 2. App bauen

```powershell
cd app
copy local.properties.example local.properties   # einmalig pro Rechner, Pfade anpassen
.\gradlew.bat testDebugUnitTest                   # 245 Unit-Tests
.\gradlew.bat assembleRelease                     # -> app\build\outputs\apk\release\SegmentPacer-1.0.apk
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
> Prüfen lässt es sich mit `apksigner verify --print-certs SegmentPacer-1.0.apk`.
> Für den Maintainer: Der Schlüssel ist unersetzlich. Ohne ihn gibt es keine Updates für
> installierte Apps, deshalb immer eine zweite Sicherung aufbewahren.

**Kennung und Pakete:** Die App ist als `de.segmentpacer.karoo` installiert (`applicationId`), die
Kotlin-Pakete heißen aber weiterhin `io.hammerhead.rollingpower`. Das ist bewusst so, damit der
geprüfte Code unverändert bleibt. Wer die Kennung ändert, muss sie auch an diesen Stellen ändern:
`PlanActivationReceiver` (Actions), `AndroidManifest.xml` (intent-filter) und `planer\karoo_plan_tool\device.py`
(`PACKAGE`). Die Extension-Id `rolling_power` und die Feld-Ids (`custom_*`) nicht ändern, sonst
verlieren die Datenseiten des Karoo die Felder.

**Versionen:** `versionCode` und `versionName` stehen in `app\app\build.gradle.kts`. Jedes Update
braucht einen höheren `versionCode`.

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
& $adb install -r app\app\build\outputs\apk\release\SegmentPacer-1.0.apk
& $adb shell dumpsys package de.segmentpacer.karoo | findstr versionName
& $adb shell tail -n 20 /sdcard/Android/data/de.segmentpacer.karoo/files/logs/pacing.log
& $adb logcat -d -b crash
```

- **Protokolle:** `files/logs/pacing.log` enthält Ereignisse ab INFO, Route und W′ alle 10 s,
  rotierend 2 × 256 KB. `files/logs/diagnostics.log` ist das Sekundenprotokoll des Testmodus,
  2 × 2 MB.
- **Aktiven Stand lesen:** Die SharedPreferences der Release-Version sind per adb nicht lesbar.
  `& $adb shell am broadcast -n de.segmentpacer.karoo/io.hammerhead.rollingpower.data.PlanActivationReceiver -a de.segmentpacer.karoo.EXPORT_ACTIVE`
  schreibt `files/active.json`.
- **Nie ▶ auf dem Startbildschirm drücken**, nur um Felder zu sehen. Das startet eine Aufzeichnung.

### Testmodus und Nachrechnen
Den Schalter unten in den Einstellungen einschalten. Dann entsteht jede Sekunde eine Zeile mit
`schlüssel=wert` (`pacing/TickTrace.kt`), dazu eine `HEAD`-Kopfzeile mit CP, W′, Modell und Plan
bei jeder Änderung. Auswerten:

```powershell
& $adb pull /sdcard/Android/data/de.segmentpacer.karoo/files/logs/diagnostics.log .
python planer\tools\check_wprime.py  diagnostics.log   # W′ Schritt für Schritt
python planer\tools\check_rolling.py diagnostics.log   # Rolling-Schnitt
```

Trick für einen schonenden W′-Test am Trainer: **CP vorübergehend senken** (z. B. 150 W), dann
reichen lockere 200 W. Danach CP zurückstellen und den Testmodus ausschalten.

---

## 4. Planer bauen

```powershell
cd planer
pip install -r requirements.txt
python -m pytest              # 53 Tests
.\build.ps1                   # Tests + dist\SegmentPacer-Planer-1.0.exe
```

`build.ps1` nicht mit `2>&1` aufrufen, sonst bricht PowerShell 5.1 an der stderr-Ausgabe von
PyInstaller ab. Die Datei bleibt ohne Umlaute, weil PS 5.1 sie als ANSI liest.

**Planformat:** Das JSON-Format teilen sich `planer\karoo_plan_tool\plan.py` und
`app\…\data\PlanFile.kt` (formatVersion 2). **Änderungen immer auf beiden Seiten**, die Tests
(`test_plan.py` und `PlanFileTest.kt`) spiegeln sich. Dasselbe gilt für die Segment-Toleranz
(`EPSILON_KM` = 5 m in `validation.py` und `SegmentValidator.kt`).

---

## 5. Aufbau der App

Einstieg ist `RollingPowerExtension.kt`. Ihr Kopf beschreibt die **Thread-Invariante**:
Binder-Threads schreiben nur `@Volatile`-Schnappschüsse, alle Logikobjekte gehören dem
Tick-Thread, der im Sekundentakt läuft. Diese Regel beim Ändern unbedingt einhalten.

| Datei (`app\app\src\main\java\io\hammerhead\rollingpower\`) | Aufgabe |
|---|---|
| `RollingPowerExtension.kt` | Streams, Tick-Schleife, Datenfelder, Meldungen, Testmodus |
| `pacing\PowerSampleSource.kt` | Unterscheidet Rollen (0 W) von Sensorabriss (kein Wert) |
| `pacing\RollingPowerBuffer.kt` | Zeitfenster-Mittel in O(1), Neusummierung gegen Drift |
| `pacing\WindowClock.kt` | Fenster-Uhr: steht in der Pause, Neustart nach ≥ 2 min Pause |
| `pacing\SegmentRollingAverage.kt` | Rolling ab Segmentbeginn |
| `pacing\RouteProgressTracker.kt` | Routen-km, Off-Route, Re-Anchor, Vorstartzone, Schutz gegen 0-m-Meldungen |
| `pacing\SegmentResolver.kt` | Segmentwahl mit 30 m Hysterese, manueller Pin |
| `pacing\ColorStateMachine.kt` | Toleranzvergleich und Entprellung |
| `pacing\WPrimeBalance.kt` | W′bal: Skiba ODE (Differential), Skiba 2012 und Bartram (Integral, mittleres D_CP) |
| `pacing\WPrimeAlarm.kt` | W′-Untergrenze je Segment, einmal je Segment |
| `pacing\RideTimeSource.kt`, `HydrationTimer.kt`, `NutritionScheduler.kt` | Fahrzeit und Erinnerungen |
| `pacing\TargetViewLayout.kt`, `TargetViewState.kt` | Feldlayout nach Feldgröße, Render-Diff |
| `pacing\TickTrace.kt` | Zeilenformat des Testmodus |
| `data\SettingsManager.kt` | Einstellungen, Athletenwerte, W′-Stand (eigene Datei `karoo_pacing_runtime`) |
| `data\PlanLibrary.kt`, `PlanFile.kt`, `PlanActivationReceiver.kt` | Pläne und die Schnittstelle zum Planer |
| `data\DiagnosticsLog.kt` | Protokolldateien |

Die rechnenden Klassen unter `pacing\` sind frei von Android-Code und durch Unit-Tests abgedeckt
(`app\app\src\test\…`).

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
  - Schutz gegen „0 m bis zum Ziel“ nach dem Rennen am 26.09.2026.
- **SegmentPacer 1.0 (27.09.2026):** Stand v3.1, neuer Name und eigene Kennung.
