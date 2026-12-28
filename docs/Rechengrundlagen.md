# Rechengrundlagen

Wie SegmentPacer rechnet, worauf die Formeln beruhen, wie sie geprüft wurden und wo ihre Grenzen
liegen. Stand: Version 2.1. Zahlen in eckigen Klammern verweisen auf die [Quellen](#quellen).

## Das Wichtigste vorab

- Über deiner **Critical Power (CP)** verbrauchst du **W′**, darunter füllt es sich wieder auf. Aus dem
  Höhenprofil der Route sucht die App die höchste Leistung, mit der W′ bis ins Ziel oder bis zur Kuppe
  reicht. Unterwegs rechnet sie alle 10 bis 20 Sekunden neu.
- **Alles hängt an der CP.** In der Simulation eines halbstündigen Bergzeitfahrens kosteten 3 % zu viel
  rund eine Minute, weil der Fahrer mehrmals einbrach. 3 % zu wenig kosteten eine halbe Minute, weil im
  Ziel die halbe Reserve übrig war.
- Modelle dieser Art sagten Zeitfahrleistungen im Feld mit 7 ± 5 % Fehler voraus [11]. Dein Gefühl
  behält das letzte Wort.
- Nicht alles ist durch Studien gedeckt. Die [Übersicht](#belegt-oder-festgelegt) trennt Belegtes von
  eigenen Festlegungen.

---

## Reserve in der Live-Rechnung

**Verbrauch.** Über CP sinkt die Reserve je Sekunde um `P − CP`. 50 W über CP kosten also in 100
Sekunden 5 kJ. Wie man sie einteilt, ändert die Menge nicht [2].

**Erholung.** Unter CP kommt die Reserve in zwei Phasen zurück: 50,7 % mit der Zeitkonstante 21,5 s, der
Rest mit 388 s, gemessen an zehn trainierten Radfahrern bei 250 W unter CP [3]. Näher an der CP dauert es
im selben Verhältnis länger. Die einfachen Formeln mit nur einer Zeitkonstante überschätzen die
Erholung [4].

**Nachlauf der Sauerstoffaufnahme.** Sie folgt der Leistung mit Verzug. Gemessen wurden 9 bis 15 s bei
trainierten Radfahrern [5] und rund 28 s in einer gemischten Gruppe [6], die App nimmt 25 s. Nach einer
kurzen Spitze deckt die noch hohe Aufnahme einen Teil des Verbrauchs sofort. Ohne das würde jedes
Schwanken im Tritt doppelt bestraft.

**Höhe.** Bei neun trainierten Radfahrern lag die CP auf 1250 m um 4,8 %, auf 2250 m um 12,9 % und auf
3250 m um 19,4 % unter dem Wert auf 250 m [1]. Dazwischen rechnet die App linear. W′ blieb bis 3250 m
gleich. In einem Karoo-Profil für drinnen ist die Korrektur aus.

**Ermüdung.** Je Stunde an der CP sinken die CP um 7 % und W′ um 20 %. Leichtere Stunden zählen mit der
dritten Potenz der Leistung: Eine Stunde bei 70 % der CP ermüdet nur ein Drittel so stark. Die
Größenordnung stammt aus diesen Arbeiten:
- Nach 3 Stunden in mäßigem Tempo war die CP mit Wasser um 15 % niedriger, mit 60 g Kohlenhydraten je
  Stunde um 7 % und mit 120 g um 4 % [8].
- Nach 2 harten Stunden blieb die CP mit 60 g je Stunde erhalten, W′ sank trotzdem um 23 % [7].
- Bei 112 Profis fielen die Bestleistungen nach 45 kJ/kg um 6 bis 10 % [10].
- Hohe Intensität ermüdet stärker als viel Arbeit [9].

Die eingetragene CP gilt für rund 20 Minuten Dauer. Ganz am Anfang rechnet die App mit 1,2 % mehr.

---

## Vom Höhenprofil zur Vorgabe

### Tempo
Aus Leistung, Steigung und Gewicht folgt das Tempo nach dem üblichen Modell [15]: Hangabtrieb,
Rollwiderstand (0,005), Luftwiderstand (Fläche 0,35 m²) und 2,5 % Verlust im Antrieb. Wind und
Windschatten kennt die App nicht. Sie vergleicht deshalb laufend die gefahrene Zeit mit der gerechneten,
getrennt nach bergauf und Rest, und gleicht das aus.

Die Strecke wird in Abschnitte von 50 m geteilt, ab 40 km von 100 m. Die Höhe ist geglättet, damit
einzelne Messfehler keine Rampe vortäuschen.

### Zeitfahren
1. Für ein Leistungsniveau fährt die App die restliche Strecke in Gedanken ab.
2. Sie sucht das höchste Niveau, bei dem die Reserve unterwegs nie unter 10 % fällt und im Ziel noch
   2 % beträgt.
3. Verteilt wird nach der Steigung: steiler etwas mehr, bergab weniger. Mit der Steigung mitzugehen
   spart Zeit, Schwanken ohne Bezug zur Strecke kostet welche [12, 13, 14].
4. Im Feld steht das Mittel der nächsten 300 m. Die Zahl springt erst ab 2 W um.
5. Die Vorgabe steigt höchstens 8 % über den Startwert, in den letzten sechs Minuten bis 20 %. Bei zu
   hoch eingetragener CP verlangte die App sonst am Schluss Unmögliches.

Auf einem gleichmäßigen Berg ist das fast eine konstante Leistung. In welligem Gelände sind es bergauf
rund 5 % mehr und sonst 3 % weniger.

### Rennen
Die Zahl ist eine **Obergrenze**, keine Pflicht.
- **Am Anstieg** gilt das Kleinere aus zwei Werten: 95 % dessen, was bis oben möglich wäre, und die
  Leistung, bei der oben noch 30 % Reserve übrig sind. Bei sehr unruhigem Tritt werden es bis zu
  7 Punkte weniger. Endet der Anstieg höchstens 2 km vor dem Ziel, rechnet die App bis ins Ziel und ohne
  Abschlag.
- **Sonst** steht dort, was du allein bis ins Ziel durchhalten würdest.
- **Als Anstieg zählt,** was mindestens 25 Höhenmeter, 400 m Länge und 3 % Steigung hat. Kurze
  Gegengefälle beenden ihn nicht. Eine eigene Zahl gibt es ab etwa 100 Sekunden Dauer, eine Meldung davor
  ab 60 Höhenmetern.
- **Im W′-Feld** steht, wie viele Antritte noch drin sind. Einer zählt 2,3 kJ, das sind 10 Sekunden mit
  230 W über CP.

### Welcher Modus gilt
„Automatisch“ rechnet ein Zeitfahren, wenn das Ziel mindestens 100 m höher liegt als der Start, es im
Mittel mit 2,5 % steigt und mindestens 80 % aller Höhenmeter dorthin führen. Alles andere ist ein Rennen.

### Farbe
Viele starten ein Zeitfahren zu schnell, auch erfahrene Fahrer [14]. Die Farbe muss deshalb schon in der
ersten Minute stimmen. Verglichen wird ein Schnitt, in dem Älteres immer weniger zählt (Zeitkonstante
25 s) und der nach einem deutlichen Wechsel neu beginnt. Rot und Orange erscheinen nur, solange auch der
aktuelle 3-s-Wert noch danebenliegt. Der Spielraum beträgt 5 %, kurz nach einem Wechsel bis zu 15 %. Im
Rennen ist weniger nie falsch.

### Springende Einzelwerte
Ein Leistungsmesser springt auch bei ruhigem Tritt von Sekunde zu Sekunde um 10 % und mehr. Beruhigt sind
nur Farbe und Anzeige. In die Reserve geht jede Sekunde ein, gedämpft allein durch den Nachlauf der
Sauerstoffaufnahme. Unruhig zu fahren kostet deshalb etwas mehr als dieselbe Durchschnittsleistung
gleichmäßig, und das soll es auch.

Im Test streuten die Einzelwerte um 18 %. Der gerechnete Fahrer kam nach 39 Minuten Bergzeitfahren 17
Sekunden später an als mit völlig glattem Tritt, seine Reserve war nie leer, und das Feld war 87 % der Zeit
grün. Die Vorgabe änderte sich nie um mehr als 8 W auf einmal.

### Zeit bis ins Ziel
Sie ergibt sich aus Streckenprofil und eigenem Tempo, getrennt nach bergauf und Rest. Der Schnitt der
bisherigen Fahrt taugt dafür nicht: Vor einem langen Anstieg wäre er viel zu schnell, danach zu langsam.
Verglichen wird mit einem gedachten Fahrer, der deine Leistung tritt, geglättet auf 10 s. Bis Version 2.0 war
es die nachlaufende Sauerstoffaufnahme. Sie beginnt beim Start aus dem Stand bei null, deshalb war die Zeit im
Bergzeitfahren nach einer Minute um 8 % zu kurz und nach 20 Minuten noch um 3 %.

Gelernt wird nur auf der Route, denn abseits gehört das Höhenprofil nicht zur Straße. Wer nach dem Einfahren
wieder am Start steht, beginnt von vorn. Bis Version 2.0 zählte beides mit: Im Test war die Zeit im
Bergzeitfahren nach zehn Minuten Rollen am Start um 31 % zu kurz und die Vorgabe um 4 W zu hoch.

### Zeit bis oben
Das Feld „Climb Time“ rechnet mit dem, was du wirklich trittst, und nicht mit der Vorgabe.

1. **Weg:** Für jeden Abschnitt bis zur Kuppe folgt das Tempo aus erwarteter Leistung, Gewicht und Steigung.
   Los geht es mit deinem aktuellen Tempo. Wer mit Schwung in den Berg fährt, ist die ersten Meter schneller:
   `d(v²)/dx = 2/m · (P/v − m·g·(Steigung + 0,005) − k·v²)`.
2. **Erwartete Leistung:** dein Schnitt seit dem Fuß, in dem Älteres immer weniger zählt (Zeitkonstante
   180 s). Es zählen nur Sekunden über 2,5 % Steigung, sonst würde Rollen im Flachstück die Zeit verfälschen.
   Der Startwert zählt wie zwei Minuten: im Zeitfahren die Vorgabe, im festen Plan dessen Zielwatt, sonst der
   Schnitt aller bisherigen Berge dieser Fahrt und am ersten 80 % der CP.
3. **Verteilung nach Steigung:** Flach tritt man leichter, steil fester. Jeder Abschnitt bekommt deshalb seinen
   eigenen Anteil dieser Leistung, gemessen an eigenen Fahrten, dazwischen gleichmäßig gemittelt:

   | Steigung | −3 % | 0,75 % | 2 % | 3,25 % | 5 % | 7 % | 9 % | ab 12 % |
   |---|---|---|---|---|---|---|---|---|
   | Anteil | 0,35 | 0,65 | 0,77 | 0,90 | 0,96 | 1,00 | 1,06 | 1,10 |

   Er bezieht sich auf den Schnitt der Stücke über 2,5 % am selben Berg. Wer einer Vorgabe folgt, tritt
   gleichmäßiger: In einem Bergzeitfahren war der Unterschied nur ein Drittel so groß. Im Zeitfahren und mit
   festem Plan zählt er deshalb nur zu 35 %.
4. **Eichung:** Ein gedachter Fahrer tritt dieselbe Leistung wie du, geglättet auf 10 s. Das Ergebnis wird mal
   `(gefahrene Zeit + 900 s) / (seine Zeit + 900 s)` genommen, höchstens mal 1,4 und mindestens mal 0,7. Beide
   Zeiten laufen über alle Berge der Fahrt weiter. Das fängt Gegenwind, Windschatten und ein falsches Gewicht
   nach und nach ab. Ohne Leistungsmesser lernt sie schneller, mit 120 statt 900 s und Grenzen von 0,6 und 1,6.
   Stand, Zurückrollen und Umleitungen zählen nicht mit. Wer bis auf die ersten 500 m des Bergs zurückrollt, hat
   sich nur eingefahren: Davon lernt die Eichung nichts. Ein Berg, dessen Zeit außerhalb dieser Grenzen liegt,
   zählt für die nächsten auch nicht, denn dann war es wohl eine andere Straße.
5. **Anzeige:** Die Zahl zählt mit der Uhr herunter und zieht sich mit 10 s Zeitkonstante auf den gerechneten
   Wert. Sie wechselt erst, wenn sie um mehr als 0,6 Schritte danebenliegt.

**Ohne Route** liefert der Karoo Strecke und Höhenmeter bis oben. Gerechnet wird dann mit der mittleren
Steigung. Wo der Berg beginnt, weiß die App nicht, deshalb zählt auch eine abgebrochene Auffahrt für die
nächste. Bei Wiederholungen am selben Berg hilft das: Im Test lag die Zeit am Fuß 2 statt 21 % daneben. Nach
lockerem Einfahren ist sie dafür zuerst viel zu lang, am Fuß um rund 50 % und nach fünf Minuten noch um 6 %.

**Bis zum nächsten Berg** gilt die Zeit bis ins Ziel, abzüglich der Zeit ab dessen Fuß.

**Neues Profil unterwegs:** Trägst du während der Fahrt eine andere CP oder ein anderes Gewicht ein, gilt alles
Gelernte weiter, umgerechnet auf die neuen Werte. Getretene Watt und gefahrene Zeit bleiben ja dieselben. Bis
Version 2.0 bezog sich das Tempo weiter auf das alte Profil: Mit 10 % anderer CP lag die Zeit bis ins Ziel
danach bis zu 4 % daneben, und das über viele Kilometer. Die Reserve wird nicht rückwirkend neu berechnet. Weil
im Zeitfahren die Vorgabe daran hängt, kann die Zeit bis ins Ziel dort noch etwas abweichen: Mit 20 % weniger CP
waren es im Test 3 %.

Abgestimmt und geprüft ist das an 64 Anstiegen aus 28 eigenen Fahrten, 2 bis 102 Minuten lang, vom lockeren
Ausflug in der Gruppe bis zum Rennen. Verglichen wurde immer die Zahl, die im Feld stünde, mit der wirklich
gefahrenen Zeit:

| Rechenweg | typisch daneben | schlechteste 10 % | letzte 2 min | springt hoch je 10 min |
|---|---|---|---|---|
| Tempo der letzten 30 s | 16 % | ab 38 % | 12 s | 37-mal |
| Leistung der letzten 30 s | 14 % | ab 45 % | 11 s | 38-mal |
| **diese Rechnung** | **8 %** | **ab 15 %** | **7 s** | **0,2-mal** |
| ohne Leistungsmesser | 8 % | ab 14 % | 7 s | unter 0,1-mal |
| ohne Route | 9 % | ab 15 % | 7 s | 0,4-mal |

Viel genauer geht es nicht. Selbst wenn die spätere Leistung schon bekannt wäre, blieben rund 6 %, denn bei
gleicher Leistung ist man nicht jeden Tag gleich schnell. Am selben Hügel lag die gefahrene Zeit an acht Tagen
zwischen 14 % unter und 5 % über der gerechneten. Wind erklärt davon nur einen kleinen Teil, geschätzt aus
Leistung, Tempo und Fahrtrichtung. Je gleichmäßiger der Tritt, desto genauer: Im Bergzeitfahren waren es 3 %.

Damit sich die Rechnung nicht selbst lobt, wurde die Verteilung nach Steigung für jede Fahrt noch einmal nur
aus den anderen bestimmt. Das Ergebnis blieb bis auf 0,1 Prozentpunkte gleich. Ein persönlicher Tempofaktor
fiel dabei durch: Er lag in den einen Fahrten bei 0,95 und in den anderen bei 1,00.

Bis zum nächsten Berg liegt die Zeit 10 km vorher rund 5 % daneben und 1 km vorher rund 12 Sekunden.

---

## Verpflegung

**Verbrauch.** Aus Leistung und Gewicht folgt die Sauerstoffaufnahme (10,8 ml je Watt und 7 ml je
Kilogramm und Minute), daraus die Energie und daraus der Anteil der Kohlenhydrate. Er steigt mit der
Intensität. Nachgerechnet an zwei Studien: 3,51 g/min gegen gemessene 3,49 [16] und 2,04 gegen 2,16 [8].

**Bedarf.** Er richtet sich nach der erwarteten Dauer der ganzen Fahrt [17, 18, 19]. Dazwischen steigt er
gleichmäßig.

| Dauer | bis 45 min | 1 h | 1,5 h | 2 h | 2,5 h | ab 3 h |
|---|---|---|---|---|---|---|
| Kohlenhydrate je Stunde | keine | 30 g | 45 g | 60 g | 75 g | 90 g |

Nach oben begrenzen ihn dein Eintrag „Verträglich je Stunde“ und 60 % des laufenden Verbrauchs. Wer locker
fährt, braucht weniger [17]. Mehr als 60 g je Stunde nimmt der Darm nur mit Glukose und Fruktose
zusammen auf [17], und auch das will geübt sein.

**Zeitpunkt.** Es gibt keinen festen Takt. Zwei Konten laufen mit, eins für die Flasche und eins für die
Gels. Sie füllen sich so, dass der Vorrat bis kurz vor dem Ziel reicht, und schneller, wenn du gerade
mehr verbrennst. Ist eine Portion beisammen, ist sie fällig. Sie wartet dann höchstens 3 Minuten
(Trinken) oder 5 Minuten (Gel) auf einen ruhigen Moment. Vor einem Anstieg kommt sie etwas früher, in
schnellen Abfahrten nie.

**Große Schlucke.** Eine Portion hat rund 200 ml, die Flasche geht immer genau auf. Beim Laufen kamen mit
200 ml alle 20 Minuten 23 % mehr Kohlenhydrate aus dem Getränk im Stoffwechsel an als mit 50 ml alle 5
Minuten [20].

**Trinkmenge.** 400 bis 800 ml je Stunde sind üblich [21], mehr plant die App nicht ein. Dicke Getränke
bremsen den Magen: Von 1,3 l in einer Stunde hatten ihn nach 80 Minuten bei 4,5 % Glukose 1,2 l verlassen,
bei 17 % nur 0,8 l [22]. Wie warm es ist, weiß die App nicht. Bei Hitze gilt der Durst, damit fuhren Radfahrer in
Zeitfahren am besten [25].

**Gels** wirken wie dieselbe Menge im Getränk [23]. Das letzte kommt 20 Minuten vor dem Ziel, die letzte
Trinkmeldung 10 Minuten davor.

**Koffein** kommt spät: 45 bis 75 Minuten vor dem Ziel. 100 bis 200 mg nach 80 Minuten Fahrt machten ein
Zeitfahren am Ende einer zweistündigen Belastung um 4 bis 7 % schneller [24].

Gerechnet wird, als würdest du jeder Meldung folgen. Was du wirklich trinkst, sieht der Karoo nicht.

---

## Belegt oder festgelegt

| Teil | Grundlage |
|---|---|
| CP und W′, zweiphasige Erholung, Höhe | Studien, zum Teil mit nur 8 bis 10 Personen |
| Umrechnung der Erholung auf andere Leistungen | Festlegung |
| Ermüdung | Größenordnung aus Studien, die Formel ist eine eigene Zusammenfassung |
| gleichmäßig am Berg, etwas mehr auf Steilstücken | Studien und eigene Simulation |
| 10 % und 2 % im Zeitfahren, 95 % und 30 % im Rennen | Festlegung nach Simulationen mit echten Rennen |
| Zeit bis oben | übliches Tempomodell [15], Verteilung, Glättung und Eichung an 64 eigenen Anstiegen abgestimmt |
| Gramm je Stunde, große Schlucke, Koffein spät | Studien |
| Verschieben der Meldungen nach dem laufenden Verbrauch | eigene Regel, dazu gibt es keine Studie |
| letztes Gel 20, letztes Trinken 10 Minuten vor dem Ziel | Festlegung |

---

## Fester Plan

Mit einem festen Plan gelten die Regeln aus Version 1.

### Leistungsschnitte
- **Rolling Power** ist das Mittel aller Sekundenwerte im eingestellten Fenster
  (voreingestellt 180 s). Rollen zählt als 0 W, ein Aussetzer des Leistungsmessers zählt nicht mit.
- **Rolling ab Segmentbeginn** nimmt nur die Werte seit der letzten Segmentgrenze, höchstens so viele,
  wie ins Fenster passen.
- **3s Power** ist der Wert, den der Karoo selbst liefert.

### Erholungsmodelle
Der Verbrauch über CP ist in allen Modellen gleich. Unter CP nähert sich die Reserve wieder 100 %, schnell
am Anfang, dann immer langsamer. Wie schnell, beschreibt die Zeitkonstante τ in Sekunden:

| Modell | τ | Herkunft |
|---|---|---|
| **Skiba 2015** (Standard) | `W′ / (CP − P)` mit der momentanen Leistung | Muskelversuch mit 10 Personen [28], Rechenform in [29] |
| Skiba 2012 | `546 · e^(−0,01 · D) + 316` | Intervalle 60 s / 30 s, 7 Personen [30] |
| Bartram 2018 | `2287,2 · D^(−0,688)` | 4 Spitzenradsportler [31] |

`D` ist der Abstand zwischen CP und dem Mittel aller Leistungen unter CP seit dem Start.

Am Berg passt nur Skiba 2015. Die beiden anderen sind Integralmodelle: Jeder Verbrauch beginnt sofort
wieder abzuklingen, auch während du weiter über CP fährst. Bei Intervallen fällt das kaum auf, in einem
langen Anstieg schon. Ein Beispiel mit CP 250 W und W′ 20 kJ, 20 Minuten einrollen mit 150 W, dann 30
Minuten bergauf mit 258 W:

| Modell | Reserve oben |
|---|---|
| Skiba 2015 | 28 % |
| Skiba 2012 | 80 % |
| Bartram 2018 | 96 % |

Nach der Definition der CP sind 8 W · 1800 s = 14,4 kJ verbraucht und damit 28 % übrig.

**Genauigkeit.** Bei 8 Triathleten lag die berechnete Reserve im Moment der Erschöpfung bei
0,5 ± 1,3 kJ [32]. Die Erholung treffen diese Modelle nur grob: Gemessen waren nach völliger Erschöpfung
37 / 65 / 86 % nach 2 / 6 / 15 Minuten wieder da [33], Skiba 2015 rechnet im Beispiel oben mit
75 / 98 / 100 %. In einem Vergleich mit 13 Radfahrern sagte keine von fünf gängigen Formeln die
Erschöpfung richtig voraus [34]. Höhe und Ermüdung kennt nur die Live-Rechnung.

### Sonderfälle in beiden Rechnungen
- **Eingang ist die 3-s-Leistung** des Karoo, einmal je Sekunde.
- **Kein Signal vom Leistungsmesser:** Die Reserve bleibt stehen.
- **Pause:** Die Reserve erholt sich wie bei 0 W.
- **Unter 0 %:** Kannst du dann noch weiterfahren, ist deine CP oder dein W′ zu niedrig eingetragen. Nach
  der Fahrt nennt dir die Live-Rechnung im Menü „Profil“ die CP, die mindestens nötig war.

---

## CP und W′ bestimmen

Zwei Fahrten mit vollem Einsatz reichen, eine über 3 und eine über 12 Minuten, ausgeruht und an
verschiedenen Tagen. Mit den Durchschnittsleistungen `P3` und `P12`:

```
CP = (P12 · 720 − P3 · 180) / 540
W′ = (P3 − CP) · 180
```

Beispiel: 330 W über 3 Minuten und 270 W über 12 Minuten ergeben CP 250 W und W′ 14,4 kJ.

Eine FTP ist keine CP. Im Mittel liegen beide fast gleichauf, im Einzelfall aber rund 30 W
auseinander [26, 27]. Ohne CP rechnet die App mit der FTP, ohne W′ mit vorsichtigen 15 kJ.

**Nachprüfen:** Bist du am Ende eines harten Anstiegs völlig leer, müsste die Reserve nahe 0 liegen. Steht
dort noch viel, ist die CP zu hoch oder das Rennen war doch nicht am Limit. Gewicht und Rad beeinflussen
nur die Zeitschätzung: 4 kg Unterschied änderten in der Simulation nichts an der Endzeit.

---

## Wie die Rechnung geprüft wurde

- **Zweimal programmiert.** Die Live-Rechnung gibt es unabhängig in Python (`referenz/rechenkern.py`) und
  in Kotlin. `LiveGoldwerteTest` vergleicht beide auf 0,5 W und 0,5 Prozentpunkte.
- **Simulierte Rennen.** Ein gerechneter Fahrer folgt der Vorgabe mit der Trittunruhe eines echten
  Rennens. Startet er 10 % zu schnell oder zu langsam, gleicht die Vorgabe das bis ins Ziel aus und
  kostet auf 30 Minuten 5 bis 18 Sekunden. Ein starrer Plan führte im ersten Fall zu fünf Einbrüchen.
- **Eigene Rennen.** Die üblichen Modelle erklärten einige gefahrene Rennen für unmöglich, die Reserve lag
  rechnerisch weit unter null. Mit dem Modell von oben gehen alle auf.
- **Zeit bis oben.** Die Tabelle stammt aus dem Code der App, Sekunde für Sekunde mit den aufgezeichneten
  Fahrten gefüttert. Die Nachrechnung in Python kommt auf dieselben Werte. Eine unabhängige Rechnung in
  Hundertstelsekunden stimmt auf 1 % überein, wenn der Fahrer so tritt, wie es die Verteilung annimmt.
- **Gegenproben.** Rund 300 absichtlich eingebaute Fehler in App und Planer wurden alle von den Tests gefunden.
- **Am Gerät.** Simulierte Fahrten auf dem Karoo 3 mit springenden Einzelwerten, Umleitung, Sensorausfall
  und Neustart. Ein ganzes Bergzeitfahren, bei dem der Fahrer nur dem Zielfeld folgte, dauerte 33:12 Minuten
  statt der angekündigten 34 und endete mit 3,9 % Reserve statt der geplanten 2 %. Eine Rechnung dauert dort
  20 bis 40 ms.
- **Zeit bis oben am Gerät.** Ein simuliertes Bergzeitfahren mit wechselnder Leistung dauerte 30,4 Minuten, am
  Start zeigte das Feld 30. Mit der jetzigen Rechnung nachgespielt, lag es unterwegs typisch 3 % daneben, in den
  letzten zwei Minuten 8 Sekunden. Nach oben ging die Zahl nur einmal, auf den letzten Metern von 5 auf
  10 Sekunden. Ausfall des Leistungsmessers, Absturz der App und Neustart des Karoo störten sie nicht.
- **Von Berg zu Berg am Gerät.** Im Profil standen 10 kg zu wenig. Am ersten Berg lernte die App deshalb eine um
  3,6 % längere Zeit und begann den nächsten vom ersten Meter an damit, auch nach einem Absturz dazwischen.
- **Grenze des Simulators.** Er kennt weder Wind noch Windschatten. Für draußen ist die Tabelle bei „Zeit bis
  oben“ der bessere Maßstab.
- **Fester Plan.** Eine Nachrechnung in Python lief über sechs echte Fahrten. Skiba 2015 stimmt auf weniger
  als 1 J überein. Die beiden Integralmodelle weichen um höchstens 1,2 % von W′ ab, weil die App `D`
  laufend mittelt, statt die ganze Fahrt rückwirkend neu zu rechnen.

Eigene Fahrten mit festem Plan lassen sich nachrechnen: Testmodus einschalten, das Protokoll mit dem Planer
holen und die Skripte in `windows-planer/tools` benutzen.

---

## Quellen

Reserve und Vorgabe
1. Townsend et al. 2017, Front Physiol. [doi:10.3389/fphys.2017.00180](https://doi.org/10.3389/fphys.2017.00180)
2. Chidnok et al. 2013, Med Sci Sports Exerc. [doi:10.1249/MSS.0b013e3182860325](https://doi.org/10.1249/MSS.0b013e3182860325)
3. Chorley et al. 2022, Eur J Appl Physiol. [doi:10.1007/s00421-021-04874-3](https://doi.org/10.1007/s00421-021-04874-3)
4. Sreedhara et al. 2020, Med Sci Sports Exerc. [doi:10.1249/MSS.0000000000002425](https://doi.org/10.1249/MSS.0000000000002425)
5. Koppo et al. 2004, Med Sci Sports Exerc. [doi:10.1249/01.MSS.0000113473.48220.20](https://doi.org/10.1249/01.MSS.0000113473.48220.20)
6. Solleiro Pons et al. 2024, J Appl Physiol. [doi:10.1152/japplphysiol.00429.2023](https://doi.org/10.1152/japplphysiol.00429.2023)
7. Clark et al. 2019, J Appl Physiol. [doi:10.1152/japplphysiol.00207.2019](https://doi.org/10.1152/japplphysiol.00207.2019)
8. Norte et al. 2026, Scand J Med Sci Sports. [doi:10.1111/sms.70326](https://doi.org/10.1111/sms.70326)
9. Spragg et al. 2024, Eur J Sport Sci. [doi:10.1002/ejsc.12077](https://doi.org/10.1002/ejsc.12077)
10. Mateo-March et al. 2022, Int J Sports Physiol Perform. [doi:10.1123/ijspp.2021-0403](https://doi.org/10.1123/ijspp.2021-0403)
11. Puchowicz et al. 2020, J Sports Sci. [doi:10.1080/02640414.2020.1735609](https://doi.org/10.1080/02640414.2020.1735609)
12. Swain 1997, Med Sci Sports Exerc. [doi:10.1097/00005768-199708000-00017](https://doi.org/10.1097/00005768-199708000-00017)
13. Wells & Marwood 2016, Eur J Sport Sci. [doi:10.1080/17461391.2016.1156162](https://doi.org/10.1080/17461391.2016.1156162)
14. Atkinson et al. 2007, Sports Med. [doi:10.2165/00007256-200737080-00001](https://doi.org/10.2165/00007256-200737080-00001)
15. Martin et al. 1998, J Appl Biomech. [doi:10.1123/jab.14.3.276](https://doi.org/10.1123/jab.14.3.276)

Verpflegung

16. Podlogar et al. 2022, Eur J Appl Physiol. [doi:10.1007/s00421-022-05019-w](https://doi.org/10.1007/s00421-022-05019-w)
17. Jeukendrup 2014, Sports Med. [doi:10.1007/s40279-014-0148-z](https://doi.org/10.1007/s40279-014-0148-z)
18. Smith et al. 2013, Med Sci Sports Exerc. [doi:10.1249/MSS.0b013e31827205d1](https://doi.org/10.1249/MSS.0b013e31827205d1)
19. King et al. 2019, Eur J Appl Physiol. [doi:10.1007/s00421-019-04106-9](https://doi.org/10.1007/s00421-019-04106-9)
20. Mears et al. 2020, Med Sci Sports Exerc. [doi:10.1249/MSS.0000000000002334](https://doi.org/10.1249/MSS.0000000000002334)
21. Sawka et al. 2007, Med Sci Sports Exerc. [doi:10.1249/mss.0b013e31802ca597](https://doi.org/10.1249/mss.0b013e31802ca597),
    Spanne nach dem Bericht im [BMJ 2012](https://www.bmj.com/content/345/bmj.e4868)
22. Rehrer et al. 1992, J Appl Physiol. [doi:10.1152/jappl.1992.72.2.468](https://doi.org/10.1152/jappl.1992.72.2.468)
23. Pfeiffer et al. 2010, Med Sci Sports Exerc. [doi:10.1249/MSS.0b013e3181e0efe6](https://doi.org/10.1249/MSS.0b013e3181e0efe6)
24. Talanian & Spriet 2016, Appl Physiol Nutr Metab. [doi:10.1139/apnm-2016-0053](https://doi.org/10.1139/apnm-2016-0053)
25. Goulet 2011, Br J Sports Med. [doi:10.1136/bjsm.2010.077966](https://doi.org/10.1136/bjsm.2010.077966)

CP und FTP

26. Morgan et al. 2019, J Sports Sci. [doi:10.1080/02640414.2018.1535772](https://doi.org/10.1080/02640414.2018.1535772)
27. Karsten et al. 2021, Front Physiol. [doi:10.3389/fphys.2020.613151](https://doi.org/10.3389/fphys.2020.613151)

Erholungsmodelle für feste Pläne

28. Skiba et al. 2015, Eur J Appl Physiol. [doi:10.1007/s00421-014-3050-3](https://doi.org/10.1007/s00421-014-3050-3)
29. Skiba & Clarke 2021, Int J Sports Physiol Perform. [doi:10.1123/ijspp.2021-0205](https://doi.org/10.1123/ijspp.2021-0205)
30. Skiba et al. 2012, Med Sci Sports Exerc. [doi:10.1249/MSS.0b013e3182517a80](https://doi.org/10.1249/MSS.0b013e3182517a80)
31. Bartram et al. 2018, Int J Sports Physiol Perform. [doi:10.1123/ijspp.2017-0034](https://doi.org/10.1123/ijspp.2017-0034)
32. Skiba et al. 2014, Int J Sports Physiol Perform. [doi:10.1123/ijspp.2013-0471](https://doi.org/10.1123/ijspp.2013-0471)
33. Ferguson et al. 2010, J Appl Physiol. [doi:10.1152/japplphysiol.91425.2008](https://doi.org/10.1152/japplphysiol.91425.2008)
34. Welburn et al. 2026, Eur J Appl Physiol. [doi:10.1007/s00421-025-05912-0](https://doi.org/10.1007/s00421-025-05912-0)
