# SegmentPacer 2.1 – Anleitung

SegmentPacer ist eine Extension für den **Hammerhead Karoo**. Aus dem Höhenprofil deiner Route und
deinen Leistungswerten rechnet sie laufend aus, **wie viel Watt du fahren kannst**. Dazu zeigt sie deine
**W′-Reserve** und **wie lange es noch bis oben dauert**, und sie meldet, **wann du trinken und wann du ein
Gel nehmen solltest**. Feste Pläne mit Zielwatt je Abschnitt gehen weiterhin. Am PC hilft der
**SegmentPacer Planer**.

Die App ist auf Deutsch und ein privates Projekt. Sie ist nicht von Hammerhead. Ihre Zahlen sind
Vorschläge: Fühlt sich etwas falsch an, gilt dein Gefühl.

---

## Neu in 2.1

- **Neues Feld „Climb Time“:** am Berg die Zeit bis oben, dazwischen die Zeit bis zum nächsten Berg. Es geht
  auch ohne geladene Route und mit festem Plan. Mehr dazu unter [Das Bergfeld lesen](#das-bergfeld-lesen).
- **Zeit bis ins Ziel:** Nach einem Start aus dem Stand war sie zu kurz, im Bergzeitfahren anfangs um rund
  8 %. Das stimmt jetzt. An der Vorgabe ändert es fast nichts.
- **Einfahren und Umleitungen** bringen Zeiten und Vorgabe nicht mehr durcheinander. Kommst du nach dem
  Einfahren zurück an den Start, beginnt die Strecke von vorn.
- **CP oder Gewicht unterwegs ändern:** Alle Zeiten passen danach sofort zu den neuen Werten.

Der Planer ist unverändert und bleibt bei Version 2.0.

## Neu in 2.0

- **Vorgabe ohne Plan:** Route laden genügt. Die App verteilt deine Kraft auf die ganze Strecke und rechnet
  unterwegs neu. Warst du zu schnell, sinkt die Zahl. Hast du gespart, steigt sie.
- **Zeitfahren und Rennen:** Beides erkennt sie an der Strecke. Im Zeitfahren zeigt sie eine Vorgabe, im
  Rennen eine Obergrenze: am Anstieg bis oben, sonst bis ins Ziel.
- **Trinken und Gels nach Verbrauch,** nicht nach festem Takt. Du trägst nur ein, was du dabei hast.
- **Genauere Reserve:** Sie berücksichtigt jetzt die Höhe über dem Meer und die Ermüdung. Auch die Erholung
  ist näher an dem, was in Studien gemessen wurde.
- **Profil und Verpflegung** haben eigene Menüs, in der App und im Planer.

**Nach dem Update** rechnet die App live, sobald CP oder FTP eingetragen sind. Willst du lieber deinen Plan
fahren, wähle im Hauptmenü **„Fester Plan“**. Aktualisiere App und Planer zusammen. Pläne und Einstellungen
bleiben erhalten.

---

## Was im Paket liegt

| Datei | Wofür |
|---|---|
| `SegmentPacer-2.1.apk` | Die App für den Karoo |
| `SegmentPacer-Planer-2.0.exe` | PC-Programm (Windows) für Profil, Verpflegung und feste Pläne, optional |
| `Beispielplan.json` | Ein fester Plan über 40 km zum Ausprobieren |
| `Anleitung.md` | Diese Anleitung |

---

## Installation auf dem Karoo

SegmentPacer steht nicht im Extensions-Katalog von Hammerhead. Du installierst die App selbst
(„Sideloading“).

Die aktuelle Version gibt es unter
<https://github.com/Joris273/segmentpacer-karoo/releases/latest>.

**Karoo 3, per Handy:** Drücke auf dem Handy lange auf diesen Link, wähle
**Teilen → Hammerhead Companion App** und tippe am Karoo auf **Installieren**:
`https://github.com/Joris273/segmentpacer-karoo/releases/latest/download/SegmentPacer-2.1.apk`

**Per PC (Karoo 2 und 3):**
1. Am Karoo die Entwickleroptionen und das **USB-Debugging** einschalten.
2. `adb` installieren. Es gehört zu den „Android SDK Platform-Tools“ von Google.
3. Den Karoo per USB anschließen und `adb install -r SegmentPacer-2.1.apk` ausführen.

Updates installierst du genauso. Pläne und Einstellungen bleiben dabei erhalten.

---

## Erste Schritte

1. **Felder auf eine Datenseite legen.** Profil bearbeiten, Datenseite wählen, Feld hinzufügen. Unter
   „SegmentPacer“ findest du:
   - **Target Power:** die Wattvorgabe, das wichtigste Feld.
   - **W′ Reserve:** wie viel Kraft über deiner Schwelle noch da ist, in Prozent.
   - **Climb Time:** die Zeit bis oben, zwischen den Bergen die Zeit bis zum nächsten.
   - **Rolling Power** und **Segment Power:** ruhige Leistungsschnitte, vor allem für feste Pläne.

   Lege die ersten drei in das Karoo-Profil, mit dem du das Rennen fährst, am besten in die **obere Hälfte**
   der Seite. Am Anstieg klappt der Karoo seine Steigungsanzeige auf und verdeckt die untere. Mit einem Wisch
   nach unten schiebst du sie wieder weg. Lesbar sind sie auch in der kleinsten Kachel, bei zehn Feldern auf
   einer Seite. Nimm dann die oberen beiden Reihen.
2. **Hauptmenü öffnen:** Tippe auf die **Kopfzeile mit dem ⚙** eines Feldes. Ein langer Druck auf den
   übrigen Bereich tauscht das Feld wie gewohnt aus. Es geht auch über Karoo-Einstellungen → Apps →
   SegmentPacer.
3. **Profil ausfüllen:**

   | Wert | Bedeutung |
   |---|---|
   | CP | Critical Power: was du dauerhaft halten kannst. Davon hängt alles ab, halte sie aktuell |
   | W′ | der Vorrat darüber in kJ. Leer = vorsichtige 15 kJ |
   | FTP | zählt nur, wenn keine CP eingetragen ist |
   | Körpergewicht | leer = Gewicht aus dem Karoo-Profil |
   | Rad | mit Flaschen, Kleidung und allem, was mitfährt |

   Wie du CP und W′ bestimmst, steht in den
   [Rechengrundlagen](https://github.com/Joris273/segmentpacer-karoo/blob/main/docs/Rechengrundlagen.md#cp-und-w-bestimmen).
4. **Verpflegung ausfüllen:** Zahl und Größe der Flaschen, Kohlenhydrate je Flasche und je Gel, Zahl der
   Gels. Rechne Flaschen mit, die dir unterwegs gereicht werden. Die App sagt dir gleich, ob das für die
   geladene Strecke passt.
5. **Route laden** wie gewohnt. Oben im Hauptmenü steht unter „Geladene Strecke“, was die App daraus macht,
   zum Beispiel „Bergzeitfahren, 9,7 km, Start mit 248 W, etwa 34 min“.

Bequemer geht es am PC: Der Planer hat für Profil und Verpflegung eine eigene Seite.

---

## Das Zielfeld lesen

Die Kopfzeile sagt, wie die Zahl gemeint ist:

| Kopfzeile | Wann | Bedeutung |
|---|---|---|
| **ZIEL W** | Zeitfahren | Fahr diese Leistung. Damit ist deine Reserve im Ziel fast genau leer |
| **MAX BIS OBEN** | Rennen, am Anstieg | Mehr solltest du bis zur Kuppe nicht fahren. Oben bleiben dann rund 30 % Reserve |
| **MAX BIS ZIEL** | Rennen, sonst | Das hältst du **allein** bis ins Ziel durch, etwa als Ausreißer |

Darunter steht das Wichtigste zur Strecke:

| Unterzeile | Bedeutung |
|---|---|
| Zum Start · etwa 34 min | vor dem Start: erwartete Fahrzeit |
| noch 5,2 km · 14 min | Weg und Zeit bis ins Ziel |
| Berg in 2,1 km: 218 W | nächster Anstieg und was dort bis oben geht |
| noch 1,2 km · 25 W frei | am Anstieg: Rest bis oben und wie viel Luft du hast |
| noch 1,2 km · 15 W zu viel | dasselbe, nur bist du zu schnell |
| Alles geben! | Zeitfahren, letzte 75 Sekunden. Ab hier zählt keine Vorgabe mehr |

**Farbe:** Grün passt. **Rot** (`▲`) heißt mehr als 5 % zu viel. **Orange** (`▼`) gibt es nur im Zeitfahren und
heißt mehr als 5 % zu wenig. Im Rennen ist weniger nie falsch. **Grau** steht vor dem Start, in der Pause und
ohne Leistungsmesser.

Dass die Werte deines Leistungsmessers von Sekunde zu Sekunde springen, ist normal. Die Farbe folgt dem
ruhigen Schnitt der letzten rund 25 Sekunden. In die Reserve geht trotzdem jede einzelne Sekunde ein.

### Zeitfahren
Der Startwert ist die Leistung, mit der du ohne Einbruch ankommst und im Ziel fast nichts übrig hast. Die
App hält ihn nicht stur fest: Auf Steilstücken steigt die Zahl etwas, im Flachen sinkt sie, denn das ist
schneller. Alle zehn Sekunden rechnet sie mit dem weiter, was du wirklich gefahren bist.

### Rennen
Im Feld gibt die Gruppe das Tempo vor. Deshalb zeigt die App hier Grenzen und keine Vorgabe:
- **Am Anstieg** siehst du, wie viel bis oben geht. „W frei“ heißt: Du könntest schneller, ohne dass dir
  später die Kraft fehlt.
- **Dazwischen** siehst du, ob ein Alleingang bis ins Ziel reicht.
- **Im W′-Feld** steht unten, wie viele Antritte noch drin sind. Einer zählt 10 Sekunden mit 230 W über CP.

Endet der letzte Anstieg höchstens 2 km vor dem Ziel, rechnet die App dort gleich bis ins Ziel und lässt
nichts übrig.

### Modus von Hand
„Automatisch nach der Strecke“ passt fast immer: Geht es fast nur bergauf, ist es ein Zeitfahren, sonst ein
Rennen. Fährst du ein flaches Zeitfahren oder am Berg in einer Gruppe, wähle im Hauptmenü „Zeitfahren“ oder
„Rennen“. Das geht auch unterwegs.

---

## Das Bergfeld lesen

„Climb Time“ zeigt, wie lange es noch dauert. Was gemeint ist, steht in der Kopfzeile:

| Kopfzeile | Große Zahl | Darunter |
|---|---|---|
| **BIS OBEN 3/4** | Zeit bis zur Kuppe | Strecke, Höhenmeter und mittlere Steigung bis oben |
| **BERG 3/4 IN** | Zeit bis zum Fuß des nächsten Bergs | Entfernung, dann Länge und Steigung des Bergs |
| **BIS INS ZIEL** | nach dem letzten Berg: Zeit bis ins Ziel | Entfernung |
| **BERGZEIT** | `---` | warum es gerade keine Zahl gibt |

„3/4“ heißt: der dritte von vier Bergen. Es zählen dieselben wie im Zielfeld, also Anstiege ab etwa
100 Sekunden. Am Berg ist die Kachel **blau**, sonst grau. Bewertet wird hier nichts.

- **Womit gerechnet wird:** mit der Leistung, die du auf diesem Berg wirklich trittst, deinem Gewicht und den
  Steigungen, die noch kommen. Für flache Stücke nimmt die App weniger Leistung an, für steile mehr, so wie man
  am Berg eben tritt. Am Fuß gilt zuerst eine Annahme: im Zeitfahren die Vorgabe, sonst dein Schnitt an den
  bisherigen Bergen und beim ersten Berg 80 % der CP.
- **Sie lernt mit.** Bist du bei gleicher Leistung schneller oder langsamer als gerechnet, etwa durch Wind oder
  Gepäck, gleicht die App das nach und nach aus und nimmt es zum nächsten Berg mit.
- **Die Zahl springt nicht.** Sie zählt mit der Uhr herunter und passt sich nach und nach an. Trittst du
  plötzlich fester, steckt nach einer Minute ein Viertel der Änderung darin, nach drei Minuten gut die Hälfte.
- **Wie genau:** An 64 echten Anstiegen lag sie typisch 8 % daneben, in den letzten zwei Minuten 7 Sekunden.
  Am genauesten ist sie bei gleichmäßigem Tritt, in einem Bergzeitfahren waren es 3 %. Ab zehn Minuten zeigt
  sie deshalb ganze Minuten, darunter Schritte von 5 Sekunden.
- **Zwei Zeiten im Zeitfahren:** Das Zielfeld rechnet damit, dass du die Vorgabe fährst, das Bergfeld mit dem,
  was du wirklich trittst. Endet der Berg im Ziel und zeigt das Bergfeld mehr an, fährst du unter der Vorgabe.
- **Ohne Route** kommt die Zahl, sobald der Karoo selbst einen Anstieg erkennt, meist nach 50 bis 100 m.
  Zwischen den Bergen bleibt das Feld dann leer. Der Karoo schätzt dabei, welche Straße du nimmst. Fährst du
  anders, stimmt „bis oben“ erst nach dem Abbiegen wieder. Mit geladener Route kann das nicht passieren.
- **In der Steigungsanzeige des Karoo** geht es auch: Karoo-Profil bearbeiten → Climber →
  „Climber-Schublade konfigurieren“. Zu sehen ist es dort, wenn du die Anzeige am Berg ganz nach oben ziehst.
- **Pause und Stand:** Die Zahl bleibt stehen.

---

## Meldungen

| Meldung | Wann |
|---|---|
| Start mit 248 W, oder: Rennen, 98,7 km | beim Losfahren |
| Berg: bis 218 W | etwa 45 Sekunden vor einem Anstieg ab 60 Höhenmetern, nur im Rennen |
| Trinken, Flasche 1 | wenn eine Portion fällig ist, mit „4 große Schlucke, danach halb voll“ |
| Gel nehmen, oder: Koffein-Gel | wenn ein Gel fällig ist |
| Noch 18 % Reserve | im Rennen unter 20 %, im Zeitfahren unter 6 %. Darunter steht, bei welcher Leistung sie sich erholt |
| Noch 10,0 km | nur im Rennen: wie viel Reserve fürs Finale bleibt und was allein geht |

- Meldungen erscheinen nur **während einer Aufzeichnung** und auf der **Fahrtseite**.
- Sind mehrere fällig, kommen sie **nacheinander**.
- Ein **Gel** wird nach gut einer Minute noch einmal angesagt und steht zwei Minuten lang in der Zielkachel.
- **Töne** kommen nur, wenn die Audio-Warnungen des Karoo an sind: Leiste von oben herunterziehen, Seite
  „System“, Glocke. In der App lassen sie sich unter „Profil“ und „Verpflegung“ getrennt abschalten.

---

## Verpflegung

- **Wie viel** du brauchst, folgt aus der Dauer der Fahrt: bis 45 Minuten nichts, danach mehr, ab drei Stunden
  90 g Kohlenhydrate je Stunde. Dein Eintrag „Verträglich je Stunde“ ist die Obergrenze.
- **Wann** etwas dran ist, folgt aus deinem Verbrauch. Fährst du hart, kommt die Meldung früher. Sie wartet
  bis zu fünf Minuten auf einen ruhigen Moment, kommt vor einem Anstieg etwas eher und in schnellen
  Abfahrten nie.
- **Große Schlucke:** Eine Portion sind rund 200 ml in etwa vier Schlucken. „Danach halb voll“ hilft beim
  Schätzen: Ist die Flasche voller, waren die Schlucke zu klein.
- **Der Vorrat wird eingeteilt.** Hast du weniger dabei, als du bräuchtest, reicht er trotzdem bis kurz vor
  das Ziel. Das letzte Gel kommt 20 Minuten vor dem Ziel, Koffein 45 bis 75 Minuten davor.
- Die App nimmt an, dass du jeder Meldung folgst. Sehen kann sie es nicht. Bei Hitze trink nach Durst, auch
  wenn keine Meldung kommt.
- Ohne geladene Route kommen die Meldungen trotzdem, nur kennt die App dann das Ende der Fahrt nicht.

---

## Pausen und Aussetzer

- **Zu schnell oder zu langsam gefahren:** Du musst nichts tun. Die Zahl passt sich an.
- **Pause:** Die Reserve erholt sich weiter. Meldungen zum Essen und Trinken ruhen.
- **Einfahren mit laufender Aufzeichnung:** Das geht. Bis zu einer halben Minute nach dem Start erkennt der
  Karoo die Route wieder, dann beginnt die Strecke von vorn. Nur die Reserve und deine Verpflegung laufen weiter.
- **Umgedreht am Berg:** Zurückrollen zählt nicht. So lange stimmen Kilometer und Zeiten nicht, rund
  10 Sekunden nach dem Wenden passen sie wieder.
- **Leistungsmesser ausgefallen:** Nach 8 Sekunden zeigt das Feld grau „Kein Signal“, bis wieder Werte
  kommen. Die Reserve bleibt so lange stehen.
- **Umleitung:** Nach 300 m abseits der Route zählt die App den Kilometer selbst weiter. Beim Wiedereinstieg
  gilt der dortige Streckenkilometer. Dein Tempo auf der Umleitung ändert die Zeiten nicht.
- **Tunnel:** Ohne GPS zählt der Karoo keine Strecke. SegmentPacer schätzt sie nach etwa 5 Sekunden
  selbst, mit dem Tempo-Sensor recht genau, sonst mit deiner letzten Geschwindigkeit, solange du trittst.
- **Neustart des Karoo unterwegs:** Beantworte die Frage „Fährst du noch?“ mit **„Weiter“** und tippe
  danach **noch einmal auf ▶**. Vorher steht der Karoo auf Pause, und es kommen weder Aufzeichnung noch
  Meldungen. SegmentPacer macht an derselben Stelle weiter, mit Reserve, Ermüdung und allem, was schon
  gegessen und getrunken ist. Dem Karoo fehlt danach bis zu eine Minute Aufzeichnung.
- **Absturz von SegmentPacer allein:** Du musst nichts tun. Nach ein paar Sekunden geht es weiter.

### Zeichen in der Kopfzeile

| Zeichen | Bedeutung |
|---|---|
| ohne | Du fährst auf der Route |
| `⌛` | Route geladen, aber noch nicht erreicht, etwa in der Startaufstellung |
| `⏸` | Gerade kein brauchbarer Wert vom Karoo. Der Kilometer bleibt bis zu 300 m stehen |
| `≈` | Der Kilometer wird weitergezählt, bis der Karoo die Route wiederfindet: auf einer Umleitung oder im Tunnel. Steht das schon **vor dem Start** da: Karoo neu starten und Route neu laden |
| `OFF` | Du bist abseits der Route. Der Kilometer bleibt bis zu 300 m stehen |
| `OFF≈` | Länger abseits: Der Kilometer wird weitergezählt |
| `⟲` | Route in Gegenrichtung. Dann gibt es keine Vorgabe |
| `TOUR` | Nur im festen Plan: Routen-Distanz gewählt, aber keine Route geladen. Es gilt die Tacho-Distanz |
| `[+1]` | Nur im festen Plan: Segment von Hand weitergeschaltet |
| `●` | Testmodus ist an |

---

## Stimmt meine CP noch?

Nach einer Fahrt, die mit deinen Werten gar nicht möglich gewesen wäre, steht im Hauptmenü unter „Profil“ zum
Beispiel **„CP prüfen: mindestens 262 W“**. Dort kannst du den Wert übernehmen. Zeigte der Leistungsmesser zu
viel an, blende den Hinweis aus.

Eine **zu niedrige** CP bremst dich, eine **zu hohe** lässt dich einbrechen. In einem halbstündigen
Bergzeitfahren kosten 3 % daneben in beide Richtungen eine halbe bis eine Minute.

---

## Fester Plan

Willst du die Zielwatt selbst festlegen, wähle im Hauptmenü **„Fester Plan“**. Einstellungen, Pläne und
Erinnerungen dazu stehen unter dem gleichnamigen Knopf. Aktivierst du einen Plan mit Segmenten, in der App
oder mit dem Planer, gilt er sofort.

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

Nach einer Pause bis 2 Minuten läuft der Rolling-Schnitt nahtlos weiter, nach längeren beginnt er neu. Bis
genug Daten da sind, steht im Feld „Schnitt läuft an“.

Für die Reserve im festen Plan gilt das Erholungsmodell aus dem Profil. Lass es auf **Skiba 2015**: Die beiden
anderen taugen nur für Intervalle und zeigen in langen Anstiegen zu viel Reserve.

---

## Vor dem Rennen

1. Profil prüfen: Stimmen CP, W′ und Gewicht?
2. Verpflegung prüfen: Ist eingetragen, was wirklich am Rad ist?
3. Das Karoo-Profil mit den SegmentPacer-Feldern wählen und die Route laden.
4. Im Zielfeld nachsehen: Steht dort „Zum Start · etwa …“, ist alles bereit. Passt der Modus nicht, wähle ihn
   im Hauptmenü von Hand.
5. Testmodus ausschalten (kein `●` in der Kopfzeile).

---

## SegmentPacer Planer (PC, optional)

1. Voraussetzungen: Windows, USB-Debugging am Karoo, **adb** (siehe Installation). Der
   Planer sucht adb selbst, sonst kannst du es über „adb wählen…“ angeben.
2. `SegmentPacer-Planer-2.0.exe` starten und den Karoo anstecken. Hängen mehrere Karoos am PC, fragt der
   Planer nach.
3. **„Profil & Verpflegung“:** Werte eintragen und „Profil auf den Karoo übertragen“. Oben steht, ob beides
   übereinstimmt. Ohne Karoo bleiben die Werte auf dem PC gespeichert. Unter „Reicht das für … h?“ prüfst du
   deinen Vorrat für eine geplante Dauer.
4. **„Fester Plan“:** Segmente, Trinken und Gels bearbeiten, dann „Auf Karoo übertragen und aktivieren“. Der
   Planer prüft den Plan vorher und weist auf Auffälliges hin, etwa Lücken oder ungewöhnlich hohe Zielwatt.
   Danach liest er den Stand vom Karoo zurück. Erst wenn beides übereinstimmt, meldet er Erfolg.
5. Ist ein Plan auf dem Karoo neuer als der im Planer, fragt der Planer vor dem Überschreiben nach.
6. **Wichtig:** Deinstallierst du die App, löscht der Karoo auch alle Pläne auf dem Gerät.
   Sichere deine Pläne deshalb mit „Speichern…“ auch am PC.

„⤓ Fahrtprotokoll speichern …“ holt das Protokoll der App vom Karoo. Es hilft, wenn in
einer Fahrt etwas seltsam war.

---

## Testmodus

Im Hauptmenü ganz unten: **„Testmodus: ausführliches Protokoll“**. Die App schreibt dann
jede Sekunde alle Rechenwerte in eine eigene Datei (`files/logs/diagnostics.log`). Anzeige und
Rechnung ändern sich dadurch nicht. Er ist zur Fehlersuche gedacht und schaltet sich am Ende der Fahrt selbst
aus.

---

## Bekannte Eigenheiten des Karoo

- Werte von Extensions landen **nicht in der FIT-Datei** der Fahrt.
- Die Zusatzaktionen „Segment vor/zurück“ gelten nur im festen Plan und funktionieren nur mit einer
  gekoppelten Controller-Taste (z. B. SRAM AXS).
- Abseits einer geladenen Route meldet der Karoo manchmal „0 m bis zum Ziel“.
  SegmentPacer fängt das ab (Anzeige `≈`). Ein Neustart des Karoo samt neu geladener
  Route behebt den Zustand im Karoo.
- Im Ziel beendet der Karoo die Route. Willst du sie gleich **noch einmal fahren**, lade sie neu. Sonst bleiben
  die Felder bei „Im Ziel“.
