# Karoo SDK (karoo-ext 1.1.9) – geprüfte Eigenheiten

Die Punkte sind aus dem dekompilierten AAR bzw. am Karoo 3 (k24, Android 12) verifiziert. Sie
stehen nicht in der Doku, haben aber jeweils zu echten Fehlern geführt oder hätten es getan.
Das AAR liegt im Gradle-Cache unter `~/.gradle/caches/modules-2/files-2.1/com.github.hammerheadnav/karoo-ext/1.1.9/`
und lässt sich mit `javap` untersuchen.

## Verbindung und Streams
- **`KarooSystemService.connect { }` feuert bei jedem Reconnect erneut mit `true`.** Ohne Guard
  entsteht ein zweiter Satz Consumer. `clearController` leert die Consumer-Map **nicht**, und
  `onServiceConnected` meldet alle Consumer selbst neu an. Deshalb beim Disconnect weder den
  Guard zurücksetzen noch die Consumer-Ids verwerfen.
- **Der POWER-Stream kommt mit 1 Hz, auch bei unverändertem Wert.** Bleiben die Werte 5 s aus,
  ist das ein echter Sensorabriss.
- **Die Streams liefern immer SI-Meter**, unabhängig von der Einheit des Nutzers.
- **`RIDE_TIME` liefert Millisekunden.**
- **`DISTANCE_TO_DESTINATION` sendet im Stand nicht von selbst neu.** Ein gelöschter Spiegelwert
  bleibt leer, bis sich die Position ändert.
- **Abseits der Route** (schon wenige Meter neben dem Start, erst recht weit entfernt) meldet der
  Karoo `DISTANCE_TO_DESTINATION = 0` und `rejoinDistance = null`. Am 26.09.2026 hing dieser
  Zustand bis zu einem Neustart des Karoo. Der `RouteProgressTracker` fängt das ab.
- **`NavigatingRoute.rejoinDistance`** ist der kanonische Off-Route-Indikator (nicht null =
  off-route), aber nicht verlässlich, siehe oben.
- **`OnNavigationState` meldet nur Änderungen.** Einen gespiegelten Navigationszustand deshalb
  nie beim Fahrtende zurücksetzen.
- **`RideState.Paused.auto`** unterscheidet Auto-Pause von manueller Pause.

## Datenfelder
- **DataPoints eines Extension-DataType dürfen nur `DataType.Field.SINGLE` enthalten.** Mit weiteren
  Feldern verwirft Karoo den ganzen Punkt still (`Filtering invalid datapoint … noExtraFields=false`).
- **Numerische Extension-Felder zeigen bei `NotAvailable` eine 0**, kein „--“.
- **`ViewEmitter.updateView` verwirft alles unter 900 ms Abstand** („ignoring updateView, too soon“).
  Wer einen Render-Diff führt, muss das berücksichtigen, sonst friert das Feld auf dem Platzhalter ein.
- **Karoo baut RemoteViews bei jedem `updateView` komplett neu auf.** Schriftgrößen, Sichtbarkeit
  und Tap-Intent müssen deshalb in jedem Update mit.
- **`UpdateGraphicConfig(showHeader = false)`**, sonst zeichnet Karoo einen zweiten Header.
- **`ViewConfig.viewSize` enthält den Karoo-Header**, ohne dessen Höhe zu verraten. Halbes Feld
  auf dem k24: `viewSize=(238,126)`, `textSize=46`, 300 dpi.
- **`ViewConfig.preview`** kennzeichnet die Vorschau im Feld-Picker. Diesen Emitter nicht live
  mitfüttern.
- **Ein Click-Intent auf dem Container** eines grafischen Feldes schluckt den langen Druck zum
  Feldwechsel. Ihn nur auf ein Kind-Element legen (bei uns die Kopfzeile).
- **Extension-Werte landen nicht in der FIT-Datei.**

## Meldungen und Sonstiges
- **`InRideAlert`**: `backgroundColor`/`textColor` sind `@ColorRes`, `icon` ist `@DrawableRes`.
  Alle sieben Argumente sind Pflicht. Angezeigt wird die Meldung **nur während einer Aufzeichnung**.
- **`PlayBeepPattern`** kennt keine Lautstärke. Hohe Frequenzen ab 880 Hz sind im Fahrbetrieb
  unangenehm.
- **Bonus-Actions** (`<BonusAction actionId=… displayName=…/>` in `extension_info.xml`) feuern nur
  über eine gekoppelte Controller-Taste. Sie erscheinen weder im Fahrtmenü noch in den
  Einstellungen.
- **`DataType` hat kein `shortName`.**
- **Es gibt keinen App-Drawer für sideloadete Apps.** Erreichbar sind sie über Einstellungen → Apps
  oder über ein Datenfeld. Der Screen „Erweiterungen“ ist der Store-Katalog von Hammerhead.
- **Der ▶-Knopf auf dem Startbildschirm startet sofort eine Aufzeichnung.**
