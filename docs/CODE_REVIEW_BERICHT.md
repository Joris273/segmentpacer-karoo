# Technischer Prüfbericht: Karoo Extension (Rolling Power & Segment Pacing v2.0)

**Projekt:** `io.hammerhead.rollingpower`  
**Version:** 2.0 (Target SDK 34, Min SDK 26, Karoo SDK `karoo-ext:1.1.9`)  
**Datum:** 19. September 2026  
**Status:** Audit & Code-Review (keine Codeänderungen durchgeführt)

---

## Executive Summary

Die Applikation `io.hammerhead.rollingpower` v2.0 stellt benutzerdefinierte Datenfelder (Rolling Power und grafisches Target Power mit Segmentpacing) sowie zeit- und distanzbasierte Trink- und Verpflegungserinnerungen für Hammerhead Karoo Radcomputer (Karoo 2 und Karoo 3) bereit.

Gegenüber der Vorgängerversion (v1) wurden wesentliche konzeptionelle Fortschritte erzielt:
- Auslagerung der Kernlogik in testbare Klassen (`RollingPowerBuffer`, `RouteProgressTracker`, `SegmentResolver`, `ColorStateMachine`, `RideTimeSource`).
- Trennung von Threading-Ebenen (Binder-IPC vs. dedizierter `tickExecutor`).
- Einführung von Hysterese an Segmentgrenzen und Render-Diffing über `TargetViewState`.

Die eingehende Analyse des Quellcodes sowie der Bytecode-Dekompilierung des zugrundeliegenden Karoo SDKs (`karoo-ext:1.1.9`) deckt jedoch **schwerwiegende Fehler in der Lifecycle-Führung, der Signalverarbeitung und der Pacing-Mathematik** auf, die im realen Fahrbetrieb zu hohem Akkuverbrauch, falschen Pacing-Vorgaben und Funktionsausfällen führen.

---

## Inhaltsverzeichnis
1. [Kritische Bugs & Logikfehler](#1-kritische-bugs--logikfehler)
   - 1.1 Reconnect-Kaskade & Consumer-Verdopplung in `RollingPowerExtension`
   - 1.2 Phantom-0W-Einspeisung bei Sensor-Abriss in `PowerSampleSource`
   - 1.3 Permanenter Pacing-Versatz nach manuellem Segment-Skip (`SegmentResolver`)
   - 1.4 Überempfindliche `routeChangeTolerance` (1,0 m) löst 3-Sekunden-Tachofallback aus
   - 1.5 Falscher Off-Route-Status am Routenstart durch striktes `dtd <= routeDistance`
   - 1.6 Zeitsprung-Kaskade in `RideTimeSource` bei `RIDE_TIME`-Abriss
   - 1.7 Fehlendes `isRideActive = true` bei Start im Zustand `RideState.Paused`
2. [Performance & Akkulaufzeit (Crucial für Embedded-Radcomputer)](#2-performance--akkulaufzeit)
   - 2.1 CPU-Dauerlauf im Leerlauf durch fehlerhafte `shouldTick()`-Bedingung
   - 2.2 Blind-Allokationen von `DataPoint` und `StreamState` ohne Emitter
   - 2.3 GC-Pressure & Binder-Overhead durch `RemoteViews` und `PendingIntent`
   - 2.4 Synchrone I/O- und JSON-Parsings auf dem Android-UI-Thread
3. [Edge Cases & Grenzwerte](#3-edge-cases--grenzwerte)
   - 3.1 Unbeabsichtigtes Löschen manueller Segment-Skips durch GPS-Jitter
   - 3.2 Geister-Alerts für Gels bei Initialisierung mit Distanz 0.0 km
   - 3.3 `SegmentValidator` EPSILON (1 mm) erzeugt permanente Scheingaps bei Imperial-Nutzung
   - 3.4 Umgekehrte Routennavigation ("Navigate in Reverse")
   - 3.5 Fallback-Layout bei `viewSize == (0, 0)` unlesbar (26px auf Karoo 3)
4. [Konkrete Refactoring-Vorschläge (Vorher/Nachher Diffs)](#4-konkrete-refactoring-vorschläge)
5. [Priorisierte Maßnahmen-Matrix](#5-priorisierte-maßnahmen-matrix)

---

## 1. Kritische Bugs & Logikfehler

### 1.1 Reconnect-Kaskade & Consumer-Verdopplung in `RollingPowerExtension`
- **Dateipfad:** `io/hammerhead/rollingpower/RollingPowerExtension.kt` (Zeilen 234–254)
- **Mechanismus:**
  Das Karoo SDK (`KarooSystemService`) hält intern eine `ConcurrentHashMap<String, KarooSystemListener>` aller registrierten Consumer. Bei einem temporären Binder-Disconnect (`onServiceDisconnected` oder `onBindingDied`) leert das SDK diese Map **nicht**, sondern ruft bei Wiederverbindung (`onServiceConnected`) automatisch `listener.register(controller)` für alle existierenden Consumer auf.
  Im Extension-Service ist jedoch Folgendes implementiert:
  ```kotlin
  karooSystem.connect { connected ->
      if (connected) {
          if (streamsSubscribed.compareAndSet(false, true)) {
              Timber.i("KarooSystem verbunden, abonniere Streams")
              subscribeToStreams()
          }
      } else {
          Timber.w("KarooSystem getrennt")
          streamsSubscribed.set(false) // <-- ZERSTÖRT DEN GUARD!
          consumerIds.clear()          // <-- IDs gehen verloren!
      }
  }
  ```
  Sobald `connected == false` signalisiert wird (z. B. wenn das Karoo OS im Hintergrund Dienste neu startet oder nach einem Sleep-Cycle), wird `streamsSubscribed` auf `false` zurückgesetzt und `consumerIds` geleert.
  Bei der Wiederverbindung meldet der Connect-Listener `connected = true`. `streamsSubscribed.compareAndSet(false, true)` evaluiert wieder zu `true` und ruft erneut `subscribeToStreams()` auf.
- **Auswirkung:**
  Die 7 Streams (Power, 3s Power, RideTime, Distance, Navigation, DistanceToDestination, RideState) sind nun doppelt abonniert (14 Consumer). Jeder Sensor- und GPS-Tick wird zweifach verarbeitet. Nach mehreren Reconnects vervielfachen sich die Listener (21, 28, ...). Da `consumerIds.clear()` die alten IDs verworfen hat, können diese beim Beenden des Dienstes in `onDestroy()` nicht mehr de-registriert werden (`removeConsumer`), was einen dauerhaften IPC-Leak erzeugt.

---

### 1.2 Phantom-0W-Einspeisung bei Sensor-Abriss in `PowerSampleSource`
- **Dateipfad:** `io/hammerhead/rollingpower/pacing/PowerSampleSource.kt` (Zeilen 70–75)
- **Mechanismus:**
  Die Dokumentation der Klasse deklariert explizit: *„Ein Signalverlust darf niemals als 0 Watt gewertet werden, da sonst der Schnitt gegen 0 sinkt.“*
  Der Implementierungscode lautet jedoch:
  ```kotlin
  State.ONLINE -> when {
      !isStale(nowMillis) -> lastValue
      rideRecording -> 0.0  // <-- INJIZIERT 0 WATT BEI SIGNALVERLUST!
      else -> null
  }
  ```
  Wenn ein Powermeter die Verbindung verliert (Batterie leer, ANT+/BLE-Verbindungsabriss), bleibt der Karoo-Stream oft noch 10 bis 30 Sekunden im Zustand `Streaming`, bevor Karoo auf `Searching` wechselt.
  In dieser Zeit passiert Folgendes:
  1. Die ersten 5 Sekunden (`!isStale`): `sampleFor` wiederholt sekündlich den letzten Messwert `lastValue` (selbst wenn der Fahrer abrupt stoppte).
  2. Nach 5 Sekunden (`isStale == true`): Wenn die Fahrt aufgezeichnet wird (`rideRecording == true`), speist `sampleFor` sekündlich `0.0 W` in den `RollingPowerBuffer` ein.
- **Auswirkung:**
  Der 3-Minuten-Leistungsschnitt fällt bei jedem Sensorausfall künstlich in den Keller. Die Anzeige wechselt auf Gelb („Unter Zielwert“), und der Fahrer erhält die irreführende Aufforderung, mehr Leistung zu treten.

---

### 1.3 Permanenter Pacing-Versatz nach manuellem Segment-Skip (`SegmentResolver`)
- **Dateipfad:** `io/hammerhead/rollingpower/pacing/SegmentResolver.kt` (Zeilen 43–45, 63–67)
- **Mechanismus:**
  `skipOffset` wird durch die Bonus-Actions als relativer Index-Offset geführt:
  ```kotlin
  fun shift(delta: Int) { skipOffset += delta }
  ...
  val index = segments.indexOfFirst { it.id == geometric.id }
  return segments.getOrNull(index + skipOffset)
  ```
  **Problem A (Permanenter Versatz):** Ein Fahrer befindet sich in Segment 0 (Warm-up, km 0–10) und überspringt vorzeitig via Bonus-Action auf Segment 1 (`skipOffset = +1`). Sobald der Fahrer nun physisch die 10,0-km-Marke erreicht, wechselt das geometrische Segment von 0 auf 1 (`index` wird 1). Da `skipOffset` jedoch persistent `+1` bleibt, berechnet `resolve()` nun `1 + 1 = 2` (Segment 2).
  Der gesamte restliche Rennplan bleibt für die nächsten zig Kilometer um ein Segment nach vorne verschoben.
  **Problem B (`IndexOutOfBounds` / Feldausfall):** Befindet sich der Fahrer im letzten Segment des Plans und drückt `ACTION_SEGMENT_NEXT`, evaluiert `segments.getOrNull(index + 1)` zu `null`. Das Datenfeld zeigt mitten im Wettkampf plötzlich `---` („Kein Segment“) an, ohne Möglichkeit der Selbstreparatur.

---

### 1.4 Überempfindliche `routeChangeTolerance` (1,0 m) löst 3-Sekunden-Tachofallback aus
- **Dateipfad:** `io/hammerhead/rollingpower/pacing/RouteProgressTracker.kt` (Zeilen 98–106, 171)
- **Mechanismus:**
  ```kotlin
  const val DEFAULT_ROUTE_CHANGE_TOLERANCE_METERS = 1.0
  ...
  val routeChanged = previousRouteDistance != null &&
      abs(previousRouteDistance - routeDistance) > routeChangeToleranceMeters
  if (routeChanged) {
      lastRouteKm = null
      onRouteStreak = 0
      reanchorPending = true
  }
  ```
  Die Karoo-Navigationsengine berechnet die Gesamtroutenlänge (`routeDistance`) bei dynamischem Rerouting oder internen Knoten-Snappings laufend neu. Schwankungen von 1,5 bis 5 Metern sind im Fahrbetrieb normal.
  Bei der winzigen Toleranz von 1,0 Meter schlägt `routeChanged` sofort an und setzt `lastRouteKm = null`.
  Da `lastRouteKm` nun `null` ist, kann die Halte-Logik für die nächsten 3 Sekunden (`confirmTicks = 3`) nicht greifen.
- **Auswirkung:**
  Für genau 3 Sekunden greift Zeile 139: `ProgressResult(rideDistanceMeters / 1000.0, ProgressSource.RIDE, ...)`. Der Fortschritt springt auf die Tacho-Gesamtdistanz. Ist der Fahrer z. B. 12 km zum Start geradelt, springt das Datenfeld bei km 25 der Route schlagartig auf km 37, blendet das falsche Segment ein und springt 3 Sekunden später wieder auf km 25 zurück.

---

### 1.5 Falscher Off-Route-Status am Routenstart durch striktes `dtd <= routeDistance`
- **Dateipfad:** `io/hammerhead/rollingpower/pacing/RouteProgressTracker.kt` (Zeilen 109–111)
- **Mechanismus:**
  ```kotlin
  val dtd = nav.distanceToDestinationMeters
  val plausible = dtd != null && dtd >= 0.0 && dtd <= routeDistance
  val onRoute = nav.rejoinDistanceMeters == null && plausible
  ```
  Befindet sich der Fahrer wenige Meter vor der Startlinie oder streut das GPS minimal, meldet Karoo für `distanceToDestination` z. B. `40003 m` bei einer `routeDistance` von `40000 m`.
  Aufgrund der strikten Bedingung `dtd <= routeDistance` wird `plausible` zu `false` und `onRoute` zu `false`.
- **Auswirkung:**
  Der Fahrer steht an der Startlinie, ist navigationsbereit auf der Route, wird von der App aber als „Off-Route“ eingestuft. Das Pacing verharrt im Haltezustand, bis die ersten Meter gefahren wurden und `dtd` unter `routeDistance` sinkt.

---

### 1.6 Zeitsprung-Kaskade in `RideTimeSource` bei `RIDE_TIME`-Abriss
- **Dateipfad:** `io/hammerhead/rollingpower/pacing/RideTimeSource.kt` (Zeilen 64–70, 83–88)
- **Mechanismus:**
  `ownMillis` läuft ab Dienststart von 0 hoch. Bei aktivem, kalibriertem Stream liefert `tick()` die absolute Zeit `(raw / divisor)`.
  Kommt es zu einem kurzzeitigen Stream-Abriss (`onStreamLost()`), fällt die Quelle hart auf `Source.OWN` zurück. Wurde die App mitten in einer 3-stündigen Fahrt neu gestartet, stand `raw / divisor` bei `10800 s`, während `ownMillis` erst bei `180 s` (3 Minuten) lag.
- **Auswirkung:**
  Die gemeldete Fahrzeit stürzt bei einem Signalabriss schlagartig von Stunden auf wenige Minuten ab. Kehrt das Signal zurück, springt sie 10 Sekunden später wieder um Stunden nach vorne. Der `HydrationTimer` verliert dadurch seine Berechnungsbasis.

---

### 1.7 Fehlendes `isRideActive = true` bei Start im Zustand `RideState.Paused`
- **Dateipfad:** `io/hammerhead/rollingpower/RollingPowerExtension.kt` (Zeilen 401–405)
- **Mechanismus:**
  ```kotlin
  is RideState.Paused -> {
      isRidePaused = true
      isAutoPaused = rideState.auto
  }
  ```
  Wird die Extension vom Betriebssystem bei Speichermangel während einer Pause (z. B. Ampel, Rast) beendet und neu gestartet, empfängt sie als ersten Status `RideState.Paused`. Da `isRideActive` standardmäßig mit `false` vorbesetzt ist, bleibt `isRideActive` `false`.
- **Auswirkung:**
  In `buildViewState()` greift `!isRideActive`. Das Datenfeld zeigt fälschlicherweise „Fahrt nicht aktiv“ anstelle des Pause-Status.

---

## 2. Performance & Akkulaufzeit

### 2.1 CPU-Dauerlauf im Leerlauf durch fehlerhafte `shouldTick()`-Bedingung
- **Dateipfad:** `io/hammerhead/rollingpower/RollingPowerExtension.kt` (Zeilen 526–535)
- **Analyse:**
  ```kotlin
  private fun shouldTick(): Boolean =
      isRideActive ||
          activeRollingEmitters.isNotEmpty() ||
          activeTargetStreamEmitters.isNotEmpty() ||
          activeTargetViewEmitters.isNotEmpty() ||
          cachedSettings.hydration.enabled ||
          cachedSettings.nutrition.enabled
  ```
  Sind Trinken oder Verpflegung in den Einstellungen aktiviert, gibt `shouldTick()` **durchgehend `true` zurück** – selbst wenn das Gerät im Standby auf dem Schreibtisch liegt, keine Fahrt aufgezeichnet wird (`isRideActive == false`) und kein Datenfeld auf dem Display liegt.
  In `tickOnce()` -> `updateReminders()` wird bei `!rideRecording` sofort abgebrochen. Die CPU wird dennoch **3.600-mal pro Stunde unnötig geweckt**, führt `tickOnce()` aus, allokiert Objekte und triggert den Garbage Collector.
- **Lösung:** Die Erinnerungen dürfen den Loop nur bei laufender Fahrt aufwecken. Da `isRideActive` ohnehin bereits als erste Bedingung geprüft wird, können die Zeilen `cachedSettings.hydration.enabled` und `cachedSettings.nutrition.enabled` ersatzlos entfallen.

---

### 2.2 Blind-Allokationen von `DataPoint` und `StreamState` ohne Emitter
- **Dateipfad:** `io/hammerhead/rollingpower/RollingPowerExtension.kt` (Zeilen 730–763)
- **Analyse:**
  In `broadcastRolling()` und `broadcastTarget()` werden sekündlich `mapOf(DataType.Field.SINGLE to ...)`, `DataPoint(...)` und `StreamState.Streaming(...)` auf dem Heap instanziiert, **bevor** geprüft wird, ob überhaupt ein Empfänger vorhanden ist (`broadcast()` prüft erst danach).
  Nutzt der Fahrer ausschließlich das grafische Datenfeld, erzeugt der numerische Rolling-Power-Stream 10.800 unnötige Allokationen pro Stunde.
- **Lösung:** Early-Exit prüfen, bevor Objekte erzeugt werden (`if (activeRollingEmitters.isEmpty()) return`).

---

### 2.3 GC-Pressure & Binder-Overhead durch `RemoteViews` und `PendingIntent`
- **Dateipfad:** `io/hammerhead/rollingpower/RollingPowerExtension.kt` (Zeilen 869–925)
- **Analyse:**
  Da sich die Ist-Leistung beim Fahren praktisch jede Sekunde um 1–2 Watt ändert, unterscheidet sich `TargetViewState` in fast jedem Tick (`state != lastViewState`).
  `buildRemoteViews()` serialisiert bei jedem Tick das vollständige Layout neu:
  - 4 Aufrufe von `setTextViewTextSize` mit `TypedValue.COMPLEX_UNIT_PX`,
  - `setOnClickPendingIntent` für die Kopfzeile,
  - `setViewVisibility` für Unterzeilen.
  Insbesondere das wiederholte Marshaling von `PendingIntent` über den Android-Binder erzeugt hohe CPU-Last im System-UI-Prozess des Karoo.
- **Lösung:** Das Layout (`TargetViewLayout`) ändert sich während der Fahrt nicht, sondern nur bei Konfigurationsänderungen des Datenfelds (`config.viewSize`). Textgrößen und PendingIntents müssen nur einmalig gesetzt werden; bei Ticks genügen `setTextViewText` und `setBackgroundColor`.

---

### 2.4 Synchrone I/O- und JSON-Parsings auf dem Android-UI-Thread
- **Dateipfad:** `io/hammerhead/rollingpower/PlanLibraryActivity.kt` (Zeilen 68–73) und `PlanLibrary.kt` (Zeilen 44–57)
- **Analyse:**
  In `onResume()` von `PlanLibraryActivity` wird `refresh()` aufgerufen. Dieses liest synchron über `file.readText()` alle gespeicherten Pläne von der Flash-Partition und parst das JSON auf dem Android-Main-Thread.
  Bei mehreren hinterlegten Plänen führt dies zu sichtbaren UI-Hängern (Dropping Frames).
- **Lösung:** Ausführen der Dateioperationen über `lifecycleScope.launch(Dispatchers.IO)`.

---

## 3. Edge Cases & Grenzwerte

### 3.1 Unbeabsichtigtes Löschen manueller Segment-Skips durch GPS-Jitter
- **Problem:** Bei einer Unterführung meldet Karoo für 1–2 Sekunden `rejoinDistanceMeters != null`. Beim Wiedereintritt setzt `RouteProgressTracker` das Flag `reanchored = true`. `RollingPowerExtension` ruft sofort `segmentResolver.reanchor()` auf, wodurch der manuelle Segment-Skip (`skipOffset`) gelöscht wird.
- **Abhilfe:** `reanchor()` im `SegmentResolver` darf manuelle Skips nur verwerfen, wenn ein echter Routenwechsel vorliegt (`routeChanged == true`), nicht bei temporärem Signalverlust.

### 3.2 Geister-Alerts für Gels bei Initialisierung mit Distanz 0.0 km
- **Problem:** `NutritionScheduler` setzt beim allerersten Tick `initialized = true`. Zu diesem Zeitpunkt hat der Karoo-Distanzstream noch keinen GPS-Wert geliefert (`km = 0.0`). Erst im Folgetick trifft die reale Distanz ein (z. B. 40.0 km nach einem App-Neustart mitten im Rennen). Da `initialized` nun bereits `true` ist, interpretiert das System alle Punkte von km 0 bis 40 als soeben erreicht und feuert sofort einen Sammelalarm ab.
- **Abhilfe:** Die Initialisierung darf erst erfolgen, sobald ein gültiger, verifizierter Distanzwert (`km > 0.0` oder Ride Recording aktiv) vorliegt.

### 3.3 `SegmentValidator` EPSILON (1 mm) erzeugt permanente Scheingaps bei Imperial-Nutzung
- **Problem:** In `SegmentValidator.kt` ist `EPSILON = 1e-6` definiert (1 Millimeter). Bei Fahrern mit Meilen-Einstellung rundet das UI auf eine Nachkommastelle (`6.2 mi` $\approx$ `9.97793 km`). Segment 2 startet bei `10.0 km`. Es entsteht eine mathematische Lücke von 22 Metern.
  Der Validator schlägt beim Speichern jedes Mal mit einem modalen Warn-Dialog an.
- **Abhilfe:** Anheben von `EPSILON` auf eine fahrradspezifische Toleranz von `0.02 km` (20 Meter).

### 3.4 Umgekehrte Routennavigation ("Navigate in Reverse")
- **Problem:** Karoo unterstützt das Umkehren einer Route („In Gegenrichtung abfahren“). Das SDK signalisiert dies via `NavigatingRoute.reversed = true`. Die Segmente sind jedoch von km 0 bis Ziel definiert.
- **Abhilfe:** Bei `reversed == true` muss der Routenfortschritt gespiegelt werden (`effectiveKm = routeDistance - progress.km`) oder das Datenfeld muss einen deutlichen Richtungshinweis anzeigen.

### 3.5 Fallback-Layout bei `viewSize == (0, 0)` unlesbar
- **Problem:** Meldet Karoo beim Initialisieren `viewSize = (0, 0)`, greift in `TargetViewLayout.kt` der Fallback mit festen Pixelgrößen (`primaryPx = 26f`). Auf dem Karoo 3 Display (300 dpi, Skalierungsfaktor 1.875) entspricht dies winzigen 13 dp, was auf dem Rad nicht ablesbar ist.
- **Abhilfe:** Multiplikation der Fallback-Werte mit der Display-Dichte (`density`).

---

## 4. Konkrete Refactoring-Vorschläge

### Refactoring 1: `RollingPowerExtension.kt` (Lifecycle & Standby)
```diff
--- a/RollingPowerExtension.kt
+++ b/RollingPowerExtension.kt
@@ -244,13 +244,11 @@ class RollingPowerExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_
                     subscribeToStreams()
                 } else {
-                    Timber.d("Reconnect — Streams sind bereits abonniert")
+                    Timber.d("Reconnect — KarooSystemService registriert bestehende Listener automatisch")
                 }
             } else {
-                Timber.w("KarooSystem getrennt")
-                streamsSubscribed.set(false)
-                consumerIds.clear()
+                Timber.w("KarooSystem getrennt — bestehende Listener bleiben in SDK-Map erhalten")
             }
         }
         startSamplingLoop()
@@ -402,6 +400,7 @@ class RollingPowerExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_
                 is RideState.Paused -> {
+                    isRideActive = true
                     isRidePaused = true
                     isAutoPaused = rideState.auto
                 }
@@ -527,10 +526,6 @@ class RollingPowerExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_
     private fun shouldTick(): Boolean =
         isRideActive ||
             activeRollingEmitters.isNotEmpty() ||
             activeTargetStreamEmitters.isNotEmpty() ||
-            activeTargetViewEmitters.isNotEmpty() ||
-            cachedSettings.hydration.enabled ||
-            cachedSettings.nutrition.enabled
+            activeTargetViewEmitters.isNotEmpty()
@@ -731,6 +726,7 @@ class RollingPowerExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_
     private fun broadcastRolling(average: Double?) {
+        if (activeRollingEmitters.isEmpty()) return
         val state = if (average != null) {
             val dp = DataPoint(
```

---

### Refactoring 2: `PowerSampleSource.kt` (Signalverlust vs. Coasting)
```diff
--- a/PowerSampleSource.kt
+++ b/PowerSampleSource.kt
@@ -69,9 +69,14 @@ class PowerSampleSource(
         State.NEVER_SEEN -> null
         State.LOST -> null
         State.ONLINE -> when {
             !isStale(nowMillis) -> lastValue
-            rideRecording -> 0.0
-            else -> null
+            // Wenn der Sensor länger als das Stale-Intervall schweigt, liegt ein
+            // Verbindungsabriss vor — NIEMALS 0.0 einspeisen, da dies den Schnitt verfälscht!
+            else -> {
+                state = State.LOST
+                null
+            }
         }
     }
```

---

### Refactoring 3: `SegmentResolver.kt` (Feste Ziel-Verankerung)
```diff
--- a/SegmentResolver.kt
+++ b/SegmentResolver.kt
@@ -24,8 +24,8 @@ class SegmentResolver(
     private var heldId: String? = null
-    private var skipOffset: Int = 0
+    private var pinnedSegmentId: String? = null
 
-    val currentSkipOffset: Int get() = skipOffset
+    val currentSkipOffset: Int get() = if (pinnedSegmentId != null) 1 else 0
 
     fun reanchor() {
         heldId = null
-        skipOffset = 0
+        pinnedSegmentId = null
     }
@@ -43,7 +43,11 @@ class SegmentResolver(
     fun shift(delta: Int, segments: List<PacingSegment>, currentKm: Double) {
-        skipOffset += delta
+        val base = resolve(currentKm, segments) ?: return
+        val currentIndex = segments.indexOfFirst { it.id == base.id }
+        if (currentIndex < 0) return
+        val targetIndex = (currentIndex + delta).coerceIn(0, segments.lastIndex)
+        pinnedSegmentId = segments[targetIndex].id
     }
 
     fun resolve(km: Double, segments: List<PacingSegment>): PacingSegment? {
         if (segments.isEmpty()) {
             heldId = null
+            pinnedSegmentId = null
             return null
         }
         val geometric = resolveGeometric(km, segments) ?: return null
-        if (skipOffset == 0) return geometric
-        val index = segments.indexOfFirst { it.id == geometric.id }
-        if (index < 0) return geometric
-        return segments.getOrNull(index + skipOffset)
+        
+        val pinnedId = pinnedSegmentId
+        if (pinnedId != null) {
+            // Sobald der Fahrer das manuell angewählte Segment physisch erreicht,
+            // fällt die Steuerung automatisch wieder auf die geometrische Führung zurück:
+            if (geometric.id == pinnedId) {
+                pinnedSegmentId = null
+                return geometric
+            }
+            return segments.firstOrNull { it.id == pinnedId } ?: geometric
+        }
+        return geometric
     }
```

---

### Refactoring 4: `RouteProgressTracker.kt` (Routenwechsel-Toleranz & DTD-Puffer)
```diff
--- a/RouteProgressTracker.kt
+++ b/RouteProgressTracker.kt
@@ -98,7 +98,7 @@ class RouteProgressTracker(
         val previousRouteDistance = knownRouteDistanceMeters
         val routeChanged = previousRouteDistance != null &&
-            abs(previousRouteDistance - routeDistance) > routeChangeToleranceMeters
+            abs(previousRouteDistance - routeDistance) > ROUTE_RELOAD_THRESHOLD_METERS
         if (routeChanged) {
-            lastRouteKm = null
             onRouteStreak = 0
             reanchorPending = true
         }
@@ -109,7 +109,8 @@ class RouteProgressTracker(
         val dtd = nav.distanceToDestinationMeters
-        val plausible = dtd != null && dtd >= 0.0 && dtd <= routeDistance
+        // 50 Meter Toleranz für GPS-Ungenauigkeiten an der Startlinie
+        val plausible = dtd != null && dtd >= 0.0 && dtd <= (routeDistance + START_TOLERANCE_METERS)
         val onRoute = nav.rejoinDistanceMeters == null && plausible
@@ -171,4 +172,6 @@ class RouteProgressTracker(
-        const val DEFAULT_ROUTE_CHANGE_TOLERANCE_METERS = 1.0
+        const val ROUTE_RELOAD_THRESHOLD_METERS = 50.0
+        const val START_TOLERANCE_METERS = 50.0
```

---

### Refactoring 5: `RideTimeSource.kt` (Unterbrechungsfreier Zähler)
```diff
--- a/RideTimeSource.kt
+++ b/RideTimeSource.kt
@@ -83,5 +83,8 @@ class RideTimeSource(
         return if (source == Source.STREAM && streamAlive && raw != null && currentDivisor != null) {
-            (raw / currentDivisor).toLong().coerceAtLeast(0L)
+            val seconds = (raw / currentDivisor).toLong().coerceAtLeast(0L)
+            // Internen Zähler kontinuierlich abgleichen, damit ein Signalausfall keinen Zeitsprung verursacht:
+            ownMillis = seconds * 1000L
+            seconds
         } else {
             ownMillis / 1000L
         }
```

---

## 5. Priorisierte Maßnahmen-Matrix

| Priorität | Komponente | Fehlerbeschreibung | Auswirkung im Feld |
| :--- | :--- | :--- | :--- |
| **P1 - Kritisch** | `RollingPowerExtension` | Reconnect-Guard wird bei Disconnect zurückgesetzt | Multiplikation der IPC-Consumer, Akku-Drain, verwaiste Listener |
| **P1 - Kritisch** | `PowerSampleSource` | Einspeisung von `0.0 W` nach 5s Stale-Timeout | Verfälscht den 3-Minuten-Schnitt gegen 0 bei Sensor-Dropout |
| **P1 - Kritisch** | `SegmentResolver` | Relativer `skipOffset` statt Ziel-Pinning | Permanenter Segmentversatz für restliche Fahrt; `null` im Finale |
| **P2 - Hoch** | `RouteProgressTracker` | 1,0 m `routeChangeTolerance` & fehlender Start-Puffer | 3-Sekunden-Sprünge auf Tacho-Gesamtdistanz; Startlinie als Off-Route |
| **P2 - Hoch** | `RollingPowerExtension` | `shouldTick()` läuft im Standby permanent durch | Erhöhter Akkuverbrauch vor dem Start und nach dem Finish |
| **P3 - Mittel** | `RideTimeSource` | `ownMillis` wird bei Stream-Betrieb nicht synchronisiert | Fahrzeit stürzt bei `RIDE_TIME`-Abriss auf wenige Minuten ab |
| **P3 - Mittel** | `NutritionScheduler` | Sofortiges `initialized = true` bei km 0.0 | Fehlalarm-Kaskade für Gels bei App-Start während der Fahrt |
| **P3 - Mittel** | `SegmentValidator` | `EPSILON = 1e-6` (1 mm) | Permanente Scheingaps/Überlappungswarnungen im Imperial-Modus |
| **P4 - Niedrig** | `PlanLibraryActivity` | Synchrone Datei-I/O in `onResume` | Kurze UI-Blockaden beim Öffnen der Plan-Bibliothek |
