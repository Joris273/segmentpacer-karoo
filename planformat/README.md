# Planformat – der Vertrag zwischen Planer und Karoo-App

Eine Plandatei ist UTF-8-JSON ohne BOM. Geschrieben und gelesen wird sie auf beiden Seiten:

| Seite | Code | Tests |
|---|---|---|
| Karoo-App | `karoo-app/…/data/PlanFile.kt`, `pacing/SegmentValidator.kt` | `PlanVertragTest.kt`, `PlanFileTest.kt` |
| Windows-Planer | `windows-planer/karoo_plan_tool/plan.py`, `validation.py` | `test_vertrag.py`, `test_plan.py` |

**Änderungen immer auf beiden Seiten.** Beide Testreihen lesen dieselbe Datei
[`vertragsfaelle.json`](vertragsfaelle.json): Aus jeder `eingabe` muss auf beiden Seiten genau
`erwartet` entstehen, bei `"erwartet": null` müssen beide Seiten die Datei ablehnen.

| Datei | Inhalt |
|---|---|
| `plan.schema.json` | JSON-Schema (Draft 2020-12) des geschriebenen Formats |
| `Beispielplan.json` | gültiger Plan über 40 km, liegt auch dem Release bei |
| `vertragsfaelle.json` | gemeinsame Testfälle für App und Planer |

## Felder

Distanzen sind immer **Kilometer** (Gleitkomma), Leistungen **ganze Watt**, Zeiten ganze Sekunden bzw.
Minuten. CP und W′ stehen bewusst **nicht** im Plan: Sie gehören zum Fahrer, nicht zum Rennen.

| Feld | Pflicht | Standard | Bereich / Verhalten |
|---|---|---|---|
| `formatVersion` | ja | – | 2 (gelesen wird auch 1, dann ohne W′-Untergrenzen), sonst Ablehnung |
| `id` | nein | neue Kennung | bestimmt den Dateinamen `<id>.json` auf dem Karoo |
| `name` | ja | – | nicht leer |
| `savedAt` | nein | jetzt | Millisekunden seit 1970, unlesbar = jetzt |
| `settings.rollingWindowSeconds` | nein | 180 | begrenzt auf 5–3600 |
| `settings.referenceMetric` | nein | `ROLLING_POWER` | auch `SMOOTHED_3S`, `SEGMENT_ROLLING`; Unbekanntes = Standard |
| `settings.distanceBasis` | nein | `RIDE_DISTANCE` | auch `ROUTE_DISTANCE`; Unbekanntes = Standard |
| `settings.upperToleranceWatts`, `lowerToleranceWatts` | nein | 10 | mindestens 0 |
| `settings.debounceSeconds` | nein | 3 | mindestens 0 |
| `settings.segments[]` | nein | leer | nach `startKm` sortiert |
| – `startKm`, `endKm`, `targetWatts` | ja | – | endliche Zahlen; fehlt eine, wird die Datei abgelehnt |
| – `wPrimeFloorPercent` | nein | keine Vorgabe | 1–100, sonst keine Vorgabe |
| `settings.hydration` | nein | aus | `intervalMinutes` 1–240 (15), `alertSeconds` 3–60 (10), `soundEnabled` (an) |
| `settings.nutrition` | nein | aus | `alertSeconds` 3–60 (15), `soundEnabled` (an) |
| – `points[]` | nein | leer | nach `atKm` sortiert; `atKm` ist Pflicht, `type` = `NORMAL` oder `CAFFEINE` |

**Kennungen** von Segmenten und Verpflegungspunkten sind eindeutig. Steht eine doppelt in der Datei,
bekommt die zweite beim Lesen den Zusatz `-2`, die dritte `-3` und so weiter. Ohne das hielte die App den zweiten
Gel-Punkt für schon gemeldet.

**Gültigkeit** (eigene Prüfung nach dem Lesen, auf beiden Seiten gleich): Ende größer als Start, Start
nicht negativ, Zielwatt 0–2000. Ein Plan mit einem ungültigen Segment lässt sich nicht aktivieren.

## Übertragung

1. `adb push` nach `/sdcard/Android/data/de.segmentpacer.karoo/files/plans/<id>.json`, danach vergleicht
   der Planer die SHA-256-Prüfsumme auf dem Karoo.
2. `am broadcast … -a de.segmentpacer.karoo.ACTIVATE_PLAN --es planId <id>`; Antwort `OK: <Name>` oder
   `FEHLER: <Grund>`. Nur `OK:` gilt als Erfolg.
3. `… -a de.segmentpacer.karoo.EXPORT_ACTIVE` schreibt den aktiven Stand nach `files/active.json`. Der
   Planer liest ihn zurück und vergleicht ihn mit dem gesendeten Plan.
