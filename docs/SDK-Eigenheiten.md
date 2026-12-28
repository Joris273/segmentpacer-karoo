# Karoo SDK (karoo-ext 1.1.9) – geprüfte Eigenheiten

Die Punkte sind aus dem dekompilierten AAR bzw. am Karoo 3 (k24, Android 12L, zuletzt Karoo OS
1.674) verifiziert. Sie stehen nicht in der Doku, haben aber jeweils zu echten Fehlern geführt oder
hätten es getan. Das AAR liegt im Gradle-Cache unter
`~/.gradle/caches/modules-2/files-2.1/com.github.hammerheadnav/karoo-ext/1.1.9/` und lässt sich mit
`javap` untersuchen.

## Verbindung und Streams
- **`KarooSystemService.connect { }` feuert bei jedem Reconnect erneut mit `true`.** Ohne Guard
  entsteht ein zweiter Satz Consumer. `clearController` leert die Consumer-Map **nicht**, und
  `onServiceConnected` meldet alle Consumer selbst neu an. Deshalb beim Disconnect weder den
  Guard zurücksetzen noch die Consumer-Ids verwerfen.
- **Der POWER-Stream kommt mit 1 Hz, auch bei unverändertem Wert.** Bleiben die Werte 5 s aus,
  ist das ein echter Sensorabriss. Für SPEED gilt dasselbe.
- **Die 3-s-Leistung ist der einfache Mittelwert der letzten drei Einzelwerte.** Mit stark springenden
  Werten nachgerechnet: Im Gesamtschnitt geht nichts verloren.
- **Die Streams liefern immer SI-Einheiten** (Meter, m/s), unabhängig von der Einheit des Nutzers.
- **`RIDE_TIME` zählt Pausen mit**, sogar die Zeit, in der das Gerät aus war. Die reine
  Aufzeichnungszeit heißt **`ELAPSED_TIME`**. Beide kommen in Millisekunden.
- **`RideState.Paused.auto`** unterscheidet Auto-Pause von manueller Pause. Nach fünf Minuten Pause
  schaltet der Karoo den Bildschirm ab, der Dienst läuft weiter.
- **Startet man die Aufzeichnung im Stand,** folgt auf `Recording` sofort die Auto-Pause. „Los geht es“ ist
  deshalb erst der Wechsel zurück, nicht der Druck auf ▶.
- **`ActiveRideProfile.profile.indoor`** sagt, ob das gewählte Karoo-Profil für drinnen ist. Das Gewicht des
  Fahrers steht in `UserProfile.weight`, in Kilogramm.

## Ohne GPS (Tunnel)
- **`DISTANCE` bleibt sofort stehen**, auch wenn ein Tempo-Sensor weiter misst (gemessen mit einem
  Sensor aus einer Extension). Die Strecke wird danach **nicht nachgeholt**.
- **`SPEED`** läuft mit Tempo-Sensor weiter. Ohne ihn bleibt der letzte Wert zehn Sekunden lang ohne neues
  Event stehen, dann kommt `Idle`. `LOCATION` meldet ebenfalls nach zehn Sekunden `Idle`.
- **Die Fahrt läuft weiter** (`Recording`), es gibt keine Auto-Pause.
- **Nach dem Tunnel** stimmt die Restdistanz mal sofort, mal meldet der Karoo erst rund zehn Sekunden
  lang einen Rückweg und eine falsche Restdistanz.

`DistanceBridge` zählt die fehlende Strecke deshalb selbst.

## Navigation
- **`OnNavigationState` meldet nur Änderungen.** Einen gespiegelten Navigationszustand deshalb
  nie beim Fahrtende zurücksetzen.
- **Das Höhenprofil steckt in `routeElevationPolyline`** (bei Zielen `elevationPolyline`), kodiert wie eine
  Google-Polyline, aber mit **einer** Nachkommastelle statt fünf. Die Paare sind Distanz und Höhe in Metern,
  etwa alle 30 m eines. Geprüft an Routen von 9,7 bis 98,7 km. Es ist schon vor dem Start da, ohne GPS.
- **`DISTANCE_TO_DESTINATION` sendet im Stand nicht von selbst neu.** Ein gelöschter Spiegelwert
  bleibt leer, bis sich die Position ändert.
- **Abseits der Route** (schon wenige Meter neben dem Start, erst recht weit entfernt) meldet der
  Karoo oft `DISTANCE_TO_DESTINATION = 0` und `rejoinDistance = null`, also dasselbe wie am Ziel.
  In einem Rennen hing dieser Zustand bis zu einem Neustart des Karoo.
- **`NavigatingRoute.rejoinDistance`** ist der kanonische Off-Route-Indikator (nicht null =
  off-route), kommt aber erst, wenn der Karoo eine Rückführung berechnet hat. Das kann eine Minute
  dauern. Die Restdistanz enthält dann den Weg zurück, und der kann mehrere Kilometer lang sein,
  obwohl man nur 250 m neben der Route parallel fährt.
- **Wer umdreht oder abbiegt,** bekommt zuerst 10 bis 15 Sekunden lang Restdistanz 0 ohne
  `rejoinDistance`. Das sieht aus wie das Ziel, der Rückweg kommt erst danach.
- **Nach der Rückkehr auf die Route** kommt sofort wieder ein echter Wert, aber erst innerhalb von
  rund zehn Metern um die Route. Nach dem Wenden dauerte es rund 10 Sekunden, beim Losfahren an der
  Startlinie 15 bis 30 Sekunden oder 70 bis 160 m.
- **Das Ziel gilt schon 30 bis 45 m vor dem Ende der Route als erreicht.** Die Restdistanz springt dort auf 0,
  danach kommt kein neuer Wert, auch wenn man auf derselben Route weiterfährt. Die Anstiegswerte bleiben noch
  zehn Sekunden stehen und melden dann `Idle`. Erst neu geladen gilt die Route wieder.
- **Nach einem Neustart des Geräts** meldet die Navigation zuerst `Idle`. Die Route kam 17 s später, zunächst
  mit Restdistanz 0. Echte Werte, auch für den Anstieg, gab es nach weiteren 7 s.

Der `RouteProgressTracker` fängt das ab. `app/src/test/resources/karoo_umleitung_tunnel.csv` enthält eine
echte Aufzeichnung davon, `KarooAufzeichnungTest` spielt sie ab.

## Anstiege
- **`DISTANCE_TO_TOP` und `ELEVATION_TO_TOP` kommen auch ohne Route.** Der Karoo erkennt den Anstieg selbst,
  gesehen nach 60 m, und schätzt, wohin es weitergeht. Mit Route kommen sie am Fuß oder bis zu 100 m danach.
  Strecke und Höhe wichen am Gerät um höchstens 15 m und 1 % von der eigenen Rechnung ab.
- **Ohne Route ist die Kuppe nur geschätzt.** Der Karoo nahm am Gerät an, dass es noch 1161 m hinaufgeht, und
  korrigierte sich erst 25 m hinter der wirklichen Kuppe.
- **Zwischen den Anstiegen melden beide `NotAvailable`,** nicht `Idle` und nicht null. Das kommt 1 bis 2 s nach
  der Kuppe, eine eigene Altersgrenze für den letzten Wert ist nicht nötig.
- **`CLIMB`** liefert dasselbe in einem Punkt, dazu Strecke und Höhe ab dem Fuß. **`CLIMB_NUMBER`** enthält ohne
  Route nur die laufende Nummer, mit Route auch die Zahl aller Anstiege.
- **Die Liste `climbs` in `NavigatingRoute` war leer.** Die App sucht die Anstiege deshalb selbst im Höhenprofil.
- **Felder aus Apps gehen auch in der Steigungsanzeige** (Karoo-Profil → Climber → „Climber-Schublade
  konfigurieren“). Sie sind dort so groß wie ein halbes Feld, `viewSize=(238,126)`.

## Datenfelder
- **DataPoints eines Extension-DataType dürfen nur `DataType.Field.SINGLE` enthalten.** Mit weiteren
  Feldern verwirft Karoo den ganzen Punkt still (`Filtering invalid datapoint … noExtraFields=false`).
- **Numerische Extension-Felder zeigen bei `NotAvailable` „Kein Sensor“, bei `Searching` „Suchen…“
  und bei `Idle` eine 0**, wie die eigenen Felder des Karoo vor dem Start. Ohne Wert deshalb `Idle`.
- **`ViewEmitter.updateView` verwirft alles unter 900 ms Abstand** („ignoring updateView, too soon“)
  und misst mit der **Wanduhr**. Wird sie zurückgestellt (kommt nach dem Einschalten vor), bleibt das
  Feld so lange eingefroren. Wer einen Render-Diff führt, muss beides berücksichtigen.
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

## Meldungen
- **`InRideAlert`**: `backgroundColor`/`textColor` sind `@ColorRes`, `icon` ist `@DrawableRes`.
  Alle sieben Argumente sind Pflicht.
- **Kommt eine zweite Meldung, während die erste noch sichtbar ist, verwirft der Karoo sie
  ersatzlos.** `dispatch` liefert trotzdem `true`. Deshalb die `AlertQueue`.
- **Meldungen erscheinen nur während einer Aufzeichnung und nur auf der Fahrtseite,** auch in der Auto-Pause.
  Zurückziehen lässt sich eine Meldung nicht.
- **Die Überschrift wird in Großbuchstaben gesetzt und abgeschnitten,** auf dem Karoo 3 nach rund 330 Pixeln,
  das sind etwa 17 Zeichen. Darunter passen zwei Zeilen mit je 17 bis 18 Zeichen, der Rest fehlt ohne Hinweis.
- **`PlayBeepPattern`** kennt keine Lautstärke. Hohe Frequenzen ab 880 Hz sind im Fahrbetrieb
  unangenehm. Sind die Audio-Warnungen des Karoo aus (Leiste von oben → System → Glocke), bleibt der Ton
  stumm. Die Android-Lautstärke wirkt auf den Summer nicht.

## Prozess und Gerät
- **Nach einem Absturz** startet der Karoo den Dienst nach etwa fünf Sekunden neu. Der erste
  Fahrtzustand ist dann sofort `Recording`.
- **Nach einem Neustart des Geräts** kommt zuerst `Idle`. Der Karoo fragt „Fährst du noch?“, und „Weiter“
  führt in eine **manuelle Pause** (`Paused(auto=false)`), auch wenn man rollt. Erst ▶ nimmt wieder auf.
  Fahrzeit und Distanz kommen rund fünf Sekunden nach „Weiter“. Die Uhr kann dabei springen, gesehen
  wurden zehn Sekunden bis knapp eine Minute.
- **Der Karoo sichert seine Aufzeichnung nur einmal je Minute.** Nach einem Neustart setzen
  `ELAPSED_TIME` und `DISTANCE` entsprechend früher wieder auf (gemessen: 54 s und 537 m). Einstellungen
  und Dateien der eigenen App sind dagegen bis zur letzten Sekunde da.
- **Bonus-Actions** (`<BonusAction actionId=… displayName=…/>` in `extension_info.xml`) feuern nur
  über eine gekoppelte Controller-Taste. Sie erscheinen weder im Fahrtmenü noch in den
  Einstellungen.
- **`DataType` hat kein `shortName`.**
- **Es gibt keinen App-Drawer für sideloadete Apps.** Erreichbar sind sie über Einstellungen → Apps
  oder über ein Datenfeld. Der Screen „Erweiterungen“ ist der Store-Katalog von Hammerhead.
- **Der ▶-Knopf auf dem Startbildschirm startet sofort eine Aufzeichnung.**
- **Audio-Warnungen sind eine Einstellung des Karoo-Profils.** Beim Öffnen der Fahrtseite setzt der Karoo den
  Schalter auf „An am Beginn der Fahrt“ zurück. Zum stillen Testen ihn im Profil auf „Aus“ stellen.

## Ohne Rad testen
Der Karoo nutzt den normalen Android-Provider `gps`. Eine Test-App mit Mock-Location-Recht
(`adb shell appops set <paket> android:mock_location allow`) kann ihn eine Route „fahren“ lassen, und eine
Extension kann über `startScan`/`connectDevice` Leistung und Tempo als virtuelle Sensoren liefern. So
lassen sich Umleitung, Tunnel, Sensorausfall, Absturz und Neustart am echten Gerät prüfen. Der
simulierte Leistungsmesser sollte springen wie ein echter (Streuung knapp 20 %): Mit glatten Werten sieht
jede Farbe und jede Anzeige ruhiger aus, als sie draußen ist. Danach
das Test-GPS mit `removeTestProvider` abmelden und die Test-App deinstallieren, sonst bleibt das echte GPS
aus. Ob es zurück ist, zeigt `dumpsys location`: Hinter „gps provider“ darf kein `[mock]` stehen.
