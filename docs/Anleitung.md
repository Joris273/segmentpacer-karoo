# SegmentPacer 1.1 – Anleitung

SegmentPacer ist eine Extension für den **Hammerhead Karoo**. Sie gibt dir für jeden
Abschnitt deiner Strecke eine **Zielleistung** vor und zeigt per Farbe, ob du im Plan liegst.
Dazu kommen die **W′-Reserve** (anaerobe Kapazität), ein ruhiger **Rolling-Power-Wert** sowie
**Trink- und Gel-Erinnerungen**. Die Pläne legst du am Karoo an oder bequem am PC mit dem
**SegmentPacer Planer**.

Die App ist auf Deutsch und ein privates Projekt. Sie ist nicht von Hammerhead.

---

## Neu in 1.1

- **Meldungen gehen nicht mehr verloren.** Sind mehrere gleichzeitig fällig, kommen sie nacheinander.
  Ein Gel wird nach gut einer Minute noch einmal angesagt und steht zwei Minuten lang in der Zielkachel.
- **Umleitung und Tunnel:** Der Kilometer läuft weiter, auf einer Umleitung nach 300 m, ohne GPS nach
  etwa 5 Sekunden. Bisher blieb er stehen, und mit ihm Zielwatt und Gels.
- **Absturz oder Neustart unterwegs:** Die App macht an derselben Stelle weiter, mit W′-Reserve,
  Trink-Takt und erledigten Gels.
- **Leistungsmesser ausgefallen:** Nach 8 Sekunden wird das Feld grau. Bisher konnte es minutenlang
  grün bleiben.
- **Trink-Erinnerung:** Pausen zählen jetzt wirklich nicht mehr mit.
- **W′-Warnung:** Nach der ersten Meldung im Segment warnt die App noch einmal bei 50 % und bei 25 %.
- **Planer:** Er meldet einen Plan erst dann als aktiv, wenn der Karoo es bestätigt hat, und warnt vor
  auffälligen Plänen.

Aktualisiere App und Planer zusammen. Pläne und Einstellungen bleiben erhalten.

---

## Was im Paket liegt

| Datei | Wofür |
|---|---|
| `SegmentPacer-1.1.apk` | Die App für den Karoo |
| `SegmentPacer-Planer-1.1.exe` | PC-Programm (Windows) zum Bearbeiten und Übertragen von Plänen, optional |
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
`https://github.com/Joris273/segmentpacer-karoo/releases/latest/download/SegmentPacer-1.1.apk`

**Per PC (Karoo 2 und 3):**
1. Am Karoo die Entwickleroptionen und das **USB-Debugging** einschalten.
2. `adb` installieren. Es gehört zu den „Android SDK Platform-Tools“ von Google.
3. Den Karoo per USB anschließen und `adb install -r SegmentPacer-1.1.apk` ausführen.

Updates installierst du genauso. Pläne und Einstellungen bleiben dabei erhalten.

---

## Erste Schritte

1. **Felder auf eine Datenseite legen.** Profil bearbeiten, Datenseite wählen, Feld
   hinzufügen. Unter „SegmentPacer“ findest du:
   - **Target Power**: große Zielwatt-Zahl, der Hintergrund zeigt die Lage:
     **Grün** = im Zielbereich, **Orange** (`▼`) = zu schwach, **Rot** (`▲`) = zu stark,
     **Grau** = keine Aufzeichnung, Pause, kein Signal vom Leistungsmesser oder noch zu wenig
     Daten. Kurze Hinweise stehen in der Kopfzeile, auch auf halben Feldern (siehe unten).
   - **W′ Reserve**: verbleibende anaerobe Reserve in Prozent. Grün ab 60 %, orange ab 30 %,
     rot ab 10 %, darunter dunkelrot.
   - **Rolling Power**: gleitender Leistungsschnitt, standardmäßig über 180 s.
   - **Segment Power**: gleitender Leistungsschnitt ab Beginn des aktuellen Segments (ideal bei
     Vergleichsmetrik „Rolling ab Segmentbeginn“).

   Felder gehören zum **Profil**. Lege Target Power und W′ Reserve in das Profil, mit dem du das
   Rennen fährst.
2. **Einstellungen öffnen:** Tippe auf die **Kopfzeile mit dem ⚙** eines Feldes. Ein
   langer Druck auf den übrigen Bereich tauscht das Feld wie gewohnt aus. Alternativ geht es
   über Karoo-Einstellungen → Apps → SegmentPacer.
3. **Athletenwerte eintragen** (Knopf „⚡ Athletenwerte“): **CP** (Critical Power) und **W′** in
   Kilojoule (kJ), zum Beispiel CP 250 W und W′ 17,5 kJ. Ohne diese Werte zeigt das W′-Feld „CP
   fehlt“. Sie gehören zu dir und nicht zum Plan, ein Planwechsel ändert sie nicht. Lass das
   Erholungsmodell auf **Skiba 2015**: Die beiden anderen taugen nur für Intervalle und zeigen in
   langen Anstiegen zu viel Reserve. Wie du CP und W′ bestimmst und wie genau die Anzeige ist, steht in
   den [Rechengrundlagen](https://github.com/Joris273/segmentpacer-karoo/blob/main/docs/Rechengrundlagen.md).
4. **Plan anlegen** (Knopf „📋 Pläne“), am Karoo oder mit dem Planer am PC. Ohne Plan gibt es keine
   Vorgabe, das Feld zeigt dann `---`.

---

## Der Plan

Ein Plan besteht aus diesen Teilen:

- **Segmente:** von km bis km mit Zielwatt (höchstens 2000 W), optional mit einer
  **W′-Untergrenze** in %. Fällt die Reserve in diesem Segment darunter, warnt dich die App, danach
  noch einmal bei 50 % und bei 25 %.
  - Segmente **nahtlos** eingeben, zum Beispiel 0–3,1 und 3,1–5,0. Lücken meldet die App,
    und dort gibt es keine Vorgabe (`---`).
  - Der Wechsel ins nächste Segment kommt bewusst **30 m nach der Grenze**, damit
    GPS-Schwankungen die Vorgabe nicht hin- und herspringen lassen. Wer genau an einer
    Stelle wechseln will, legt die Grenze 30 m früher.
- **Distanz-Basis:**
  - **Tour-Distanz**: gezählt wird ab dem Start der Aufzeichnung, genau wie im Distanzfeld des
    Karoo. In Tunneln ohne GPS zählt er nicht mit, danach fehlen diese Meter.
  - **Routen-Distanz**: gezählt wird entlang einer geladenen Route. Das ist empfohlen für
    Rennen, weil es auch dann stimmt, wenn du vor dem Start schon gefahren bist oder
    unterwegs neu einsteigst.
- **Vergleichswert für die Farbe:**
  - **3s Power** reagiert sofort, ist aber unruhig.
  - **Rolling Power** ist ruhig, hängt nach einem Segmentwechsel aber nach.
  - **Rolling ab Segmentbeginn** beginnt an jeder Grenze neu. Das ist ein guter Kompromiss.
- **Toleranz** (± Watt) und **Entprellung** (Sekunden, bis die Farbe wechselt).
- **Trink-Erinnerung** alle *n* Minuten reiner Fahrzeit. Pausen zählen nicht mit.
- **Gels** an festen Kilometern, normal oder mit Koffein. Sie nutzen dieselbe Distanz-Basis wie die
  Segmente.

---

## Während der Fahrt

### Meldungen
- Trinken, Gel und W′ erscheinen nur **während einer Aufzeichnung** und auf der **Fahrtseite**. In
  den Karoo-Einstellungen oder anderen Apps siehst du sie nicht.
- Sind mehrere gleichzeitig fällig, kommen sie **nacheinander**: W′ vor Gel vor Trinken.
- Ein **Gel** wird nach gut einer Minute noch einmal angesagt (unter „🍫 Ernährung“ abschaltbar).
  Außerdem steht es zwei Minuten lang in der Zielkachel („Gel jetzt!“), eine Trink-Erinnerung eine
  Minute lang.
- **Töne** kommen nur, wenn die Audio-Warnungen des Karoo an sind: Leiste von oben herunterziehen, Seite
  „System“, Glocke.

### Pausen und Aussetzer
- **Pause:** Bei einer Pause bis 2 Minuten (Ampel) läuft der Rolling-Schnitt danach
  nahtlos weiter. Nach längeren Pausen beginnt er neu. Die Farbe wertet erst, wenn
  genug Daten vorliegen (15 s bei Rolling Power, 5 s bei Rolling ab Segmentbeginn),
  bis dahin steht dort „Schnitt läuft an“.
- **Leistungsmesser ausgefallen:** Das wird nicht als 0 W gewertet. Nach 8 Sekunden zeigt das Feld grau
  „Kein Signal“, bis wieder Werte kommen. Die W′-Reserve bleibt so lange stehen.
- **Tunnel:** Ohne GPS zählt der Karoo keine Strecke. SegmentPacer schätzt sie nach etwa 5 Sekunden
  selbst, mit dem Tempo-Sensor recht genau, sonst mit deiner letzten Geschwindigkeit, solange du trittst.
- **Neustart des Karoo unterwegs:** Beantworte die Frage „Fährst du noch?“ mit **„Weiter“** und tippe
  danach **noch einmal auf ▶**. Vorher steht der Karoo auf Pause, und es kommen weder Aufzeichnung noch
  Meldungen. SegmentPacer macht an derselben Stelle weiter, mit W′-Reserve, Trink-Takt und erledigten
  Gels. Dem Karoo fehlt danach bis zu eine Minute Aufzeichnung. Mit Routen-Distanz stimmt der Kilometer
  trotzdem sofort wieder, mit Tour-Distanz fehlen die Meter. Eine neue Fahrt beginnt immer bei null.
- **Absturz von SegmentPacer allein:** Du musst nichts tun. Nach ein paar Sekunden geht es weiter.

### Woher der Kilometer kommt

| Kopfzeile | Unten in großen Feldern | Bedeutung |
|---|---|---|
| ohne Zeichen | Route | Du fährst auf der Route |
| `⌛` | Route ⌛ | Route geladen, aber noch nicht erreicht, etwa in der Startaufstellung. Es gilt das erste Segment |
| `⏸` | Route ⏸ | Gerade kein brauchbarer Wert vom Karoo. Der Kilometer bleibt bis zu 300 m stehen |
| `≈` | Route ≈ | Der Kilometer wird weitergezählt, bis der Karoo die Route wiederfindet: auf einer Umleitung oder im Tunnel. Steht das schon **vor dem Start** da: Karoo neu starten und Route neu laden |
| `OFF` | Off-Route | Du bist abseits der Route. Der Kilometer bleibt bis zu 300 m stehen |
| `OFF≈` | Off-Route | Länger abseits: Der Kilometer wird weitergezählt. Beim Wiedereinstieg gilt der dortige Streckenkilometer |
| `⟲` | Route rückwärts | Route in Gegenrichtung. Der Plan passt nicht, deshalb gibt es weder Vorgabe noch Gels |
| `TOUR` | Tour-Fallback | Routen-Distanz gewählt, aber keine Route geladen. Es gilt die Tacho-Distanz |
| ohne Zeichen | Tour | Tour-Distanz gewählt |

Außerdem: `[+1]` = Segment von Hand weitergeschaltet, `●` = Testmodus ist an.

---

## Vor dem Rennen

1. Plan mit dem Planer übertragen. Am Ende muss dort „übertragen, aktiviert und geprüft“ stehen.
2. Am Karoo prüfen, ob in den SegmentPacer-Einstellungen oben der richtige Plan steht.
3. Das Profil wählen, auf dessen Datenseite Target Power und W′ Reserve liegen, und die Route laden.
4. Meldung testen: Fahrt starten, unter „💧 Trinken“ auf „Meldung testen“ tippen und innerhalb von
   5 Sekunden zur Fahrtseite wechseln. Die Testfahrt danach verwerfen.
5. Testmodus ausschalten (kein `●` in der Kopfzeile).

---

## SegmentPacer Planer (PC, optional)

Mit dem Planer bearbeitest du Pläne auf einem großen Bildschirm, überträgst sie per USB und
aktivierst sie direkt.

1. Voraussetzungen: Windows, USB-Debugging am Karoo, **adb** (siehe Installation). Der
   Planer sucht adb selbst, sonst kannst du es über „adb wählen…“ angeben.
2. `SegmentPacer-Planer-1.1.exe` starten und den Karoo anstecken. Links erscheinen der
   aktive Stand und alle Pläne auf dem Karoo. Hängen mehrere Karoos am PC, fragt der Planer nach.
3. Bearbeiten, dann „Auf Karoo übertragen und aktivieren“. Der Planer prüft den Plan vorher und
   weist auf Auffälliges hin, etwa Lücken, ungewöhnlich hohe Zielwatt oder Gels hinter dem Ziel.
   Danach liest er den Stand vom Karoo zurück. Erst wenn beides übereinstimmt, meldet er Erfolg.
4. Ist ein Plan auf dem Karoo neuer als der im Planer, fragt der Planer vor dem Überschreiben nach.
5. **Wichtig:** Deinstallierst du die App, löscht der Karoo auch alle Pläne auf dem Gerät.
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

- Werte von Extensions landen **nicht in der FIT-Datei** der Fahrt.
- Die Zusatzaktionen „Segment vor/zurück“ funktionieren nur mit einer gekoppelten
  Controller-Taste (z. B. SRAM AXS).
- Abseits einer geladenen Route meldet der Karoo manchmal „0 m bis zum Ziel“.
  SegmentPacer fängt das ab (Anzeige `≈`). Ein Neustart des Karoo samt neu geladener
  Route behebt den Zustand im Karoo.
