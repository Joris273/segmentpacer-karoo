# SegmentPacer 1.0 – Anleitung

SegmentPacer ist eine Extension für den **Hammerhead Karoo**. Sie gibt dir für jeden
Abschnitt deiner Strecke eine **Zielleistung** vor und zeigt per Farbe, ob du im Plan liegst.
Dazu kommen die **W′-Reserve** (anaerobe Kapazität), ein ruhiger **Rolling-Power-Wert** sowie
**Trink- und Gel-Erinnerungen**. Die Pläne legst du am Karoo an oder bequem am PC mit dem
**SegmentPacer Planer**.

Die App ist auf Deutsch und ein privates Projekt. Sie ist nicht von Hammerhead.

---

## Was im Paket liegt

| Datei | Wofür |
|---|---|
| `SegmentPacer-1.0.apk` | Die App für den Karoo |
| `SegmentPacer-Planer-1.0.exe` | PC-Programm (Windows) zum Bearbeiten und Übertragen von Plänen, optional |
| `Beispielplan.json` | Ein Beispielplan über 40 km zum Ausprobieren |
| `Anleitung.md` | Diese Anleitung |

---

## Installation auf dem Karoo

SegmentPacer steht nicht im Extensions-Katalog von Hammerhead. Du installierst die App selbst
(„Sideloading“).

Die aktuelle Version gibt es unter
<https://github.com/Joris273/segmentpacer-karoo/releases/latest>.

**Karoo 3, per Handy:** Drücke auf dem Handy lange auf diesen Link, wähle
**Teilen → Hammerhead Companion App** und tippe am Karoo auf **Installieren**:
`https://github.com/Joris273/segmentpacer-karoo/releases/latest/download/SegmentPacer-1.0.apk`

**Per PC (Karoo 2 und 3):**
1. Am Karoo die Entwickleroptionen und das **USB-Debugging** einschalten.
2. `adb` installieren. Es gehört zu den „Android SDK Platform-Tools“ von Google.
3. Den Karoo per USB anschließen und `adb install SegmentPacer-1.0.apk` ausführen.

Updates installierst du genauso. Pläne und Einstellungen bleiben dabei erhalten.

---

## Erste Schritte

1. **Felder auf eine Datenseite legen.** Profil bearbeiten, Datenseite wählen, Feld
   hinzufügen. Unter „SegmentPacer“ findest du:
   - **Target Power**: große Zielwatt-Zahl, der Hintergrund zeigt die Lage:
     **Grün** = im Zielbereich, **Gelb** = zu schwach, **Rot** = zu stark,
     **Grau** = keine Aufzeichnung, Pause oder noch zu wenig Daten.
   - **W′ Reserve**: verbleibende anaerobe Reserve in Prozent. Grün ab 60 %, orange ab 30 %,
     rot ab 10 %, darunter dunkelrot.
   - **Rolling Power**: gleitender Leistungsschnitt, standardmäßig über 180 s.
2. **Einstellungen öffnen:** Tippe auf die **Kopfzeile mit dem ⚙** eines Feldes. Ein
   langer Druck auf den übrigen Bereich tauscht das Feld wie gewohnt aus. Alternativ geht es
   über Karoo-Einstellungen → Apps → SegmentPacer.
3. **Athletenwerte eintragen** (Knopf „⚡ Athletenwerte“): **CP** (Critical Power) und **W′** in
   Joule, zum Beispiel CP 292 W und W′ 20 000 J. Ohne diese Werte zeigt das W′-Feld „CP fehlt“.
   Die Athletenwerte gehören zu dir und nicht zum Plan, ein Planwechsel ändert sie nicht.
4. **Plan anlegen** (Knopf „📋 Pläne“), am Karoo oder mit dem Planer am PC.

---

## Der Plan

Ein Plan besteht aus diesen Teilen:

- **Segmente:** von km bis km mit Zielwatt, optional mit einer **W′-Untergrenze** in %. Fällt
  die Reserve in diesem Segment darunter, meldet sich die App einmal.
  - Segmente **nahtlos** eingeben, zum Beispiel 0–3,1 und 3,1–5,0. Lücken meldet die App,
    und dort gibt es keine Vorgabe (`---`).
  - Der Wechsel ins nächste Segment kommt bewusst **30 m nach der Grenze**, damit
    GPS-Schwankungen die Vorgabe nicht hin- und herspringen lassen. Wer genau an einer
    Stelle wechseln will, legt die Grenze 30 m früher.
- **Distanz-Basis:**
  - **Tour-Distanz**: gezählt wird ab dem Start der Aufzeichnung.
  - **Routen-Distanz**: gezählt wird entlang einer geladenen Route. Das ist empfohlen für
    Rennen, weil es auch dann stimmt, wenn du vor dem Start schon gefahren bist oder
    unterwegs neu einsteigst.
- **Vergleichswert für die Farbe:**
  - **3s Power** reagiert sofort, ist aber unruhig.
  - **Rolling Power** ist ruhig, hängt nach einem Segmentwechsel aber nach.
  - **Rolling ab Segmentbeginn** beginnt an jeder Grenze neu. Das ist ein guter Kompromiss.
- **Toleranz** (± Watt) und **Entprellung** (Sekunden, bis die Farbe wechselt).
- **Trink-Erinnerung** alle *n* Minuten reiner Fahrzeit. Pausen zählen nicht mit.
- **Gels** an festen Kilometern, normal oder mit Koffein.

---

## Während der Fahrt

- **Pausen:** Bei einer Pause bis 2 Minuten (Ampel) läuft der Rolling-Schnitt danach
  nahtlos weiter. Nach längeren Pausen beginnt er neu. Die Farbe wertet erst, wenn
  mindestens 15 s Daten vorliegen, bis dahin steht dort „Schnitt läuft an“.
- **Kein Signal:** Fällt der Powermeter aus, wird das nicht als 0 W gewertet. Das Feld
  zeigt dann „Kein Signal“.
- **Unten im Feld** steht, woher der Kilometer kommt (nur in großen Feldern sichtbar):

| Anzeige | Bedeutung |
|---|---|
| Route | Du fährst auf der Route, alles bestätigt |
| Route ⌛ | Route geladen, aber noch nicht erreicht, etwa in der Startaufstellung. Es gilt das erste Segment |
| Route ⏸ | Kurz abseits der Route: Der letzte Stand wird gehalten |
| Route ≈ | Der Karoo meldet unmögliche Werte, deshalb rechnet die App mit dem Tacho weiter. **Vor dem Start: Karoo neu starten und Route neu laden** |
| Off-Route | Abseits der Route. Beim Wiedereinstieg setzt die App auf den dortigen Kilometer |
| Route rückwärts | Route in Gegenrichtung, der Plan passt nicht, deshalb keine Vorgabe |
| Tour / Tour-Fallback | Es gilt die Tacho-Distanz (Tour-Basis oder keine Route geladen) |

- **Meldungen** (Trinken, Gel, W′) erscheinen nur **während einer Aufzeichnung**.

---

## SegmentPacer Planer (PC, optional)

Mit dem Planer bearbeitest du Pläne auf einem großen Bildschirm, überträgst sie per USB und
aktivierst sie direkt.

1. Voraussetzungen: Windows, USB-Debugging am Karoo, **adb** (siehe Installation). Der
   Planer sucht adb selbst, sonst kannst du es über „adb wählen…“ angeben.
2. `SegmentPacer-Planer-1.0.exe` starten und den Karoo anstecken. Links erscheinen der
   aktive Stand und alle Pläne auf dem Karoo.
3. Bearbeiten, dann „Auf Karoo übertragen und aktivieren“.
4. **Wichtig:** Deinstallierst du die App, löscht der Karoo auch alle Pläne auf dem Gerät.
   Sichere deine Pläne deshalb mit „Speichern…“ auch am PC.

Zum Ausprobieren kannst du `Beispielplan.json` im Planer öffnen und übertragen.

„⤓ Fahrtprotokoll speichern …“ holt das Protokoll der App vom Karoo. Es hilft, wenn in
einer Fahrt etwas seltsam war.

---

## Testmodus

In den Einstellungen ganz unten: **„Testmodus: ausführliches Protokoll“**. Die App schreibt dann
jede Sekunde alle Rechenwerte in eine eigene Datei (`files/logs/diagnostics.log`). Anzeige und
Rechnung ändern sich dadurch nicht. Er ist zur Fehlersuche gedacht, für den normalen Betrieb
ausschalten.

---

## Bekannte Eigenheiten des Karoo

- Das Feld **Rolling Power** zeigt ohne Wert eine **0** statt „--“. Das legt der Karoo fest und
  lässt sich nicht ändern.
- Werte von Extensions landen **nicht in der FIT-Datei** der Fahrt.
- Die Zusatzaktionen „Segment vor/zurück“ funktionieren nur mit einer gekoppelten
  Controller-Taste (z. B. SRAM AXS).
- Steht man neben einer geladenen Route, meldet der Karoo manchmal „0 m bis zum Ziel“.
  SegmentPacer fängt das ab (Anzeige „Route ≈“). Ein Neustart des Karoo samt neu geladener
  Route behebt den Zustand im Karoo.
