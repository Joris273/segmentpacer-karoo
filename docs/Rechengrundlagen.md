# Rechengrundlagen

Wie SegmentPacer rechnet, worauf die Formeln beruhen, wie sie geprüft wurden und wo ihre Grenzen
liegen. Stand: Version 1.1.

## Das Wichtigste vorab

- Über deiner **Critical Power (CP)** verbrauchst du **W′**, darunter füllt es sich wieder auf. Der
  Verbrauch ist einfache Physik, die Erholung ist nur ungefähr bekannt.
- **Alles hängt an der CP.** Liegt sie um 3 W daneben, macht das in 30 Minuten über CP schon 5,4 kJ aus.
  Bei 20 kJ W′ sind das 27 Prozentpunkte.
- Für Anstiege und Zeitfahren ist das voreingestellte Modell **Skiba 2015** das richtige.
- Die Reserve ist ein Schätzwert und kein Messwert. Höhe, Hitze, lange Belastung und Tagesform kennt
  die App nicht.

---

## Leistungsschnitte

- **Rolling Power** ist das Mittel aller Sekundenwerte im eingestellten Fenster
  (voreingestellt 180 s). Rollen zählt als 0 W, ein Aussetzer des Leistungsmessers zählt nicht mit.
- **Rolling ab Segmentbeginn** nimmt nur die Werte seit der letzten Segmentgrenze, höchstens so viele,
  wie ins Fenster passen.
- **3s Power** ist der Wert, den der Karoo selbst liefert.

---

## W′-Reserve

### Verbrauch

Über CP sinkt die Reserve je Sekunde um `P − CP`. 50 W über CP kosten also in 100 Sekunden 5 kJ. Das
folgt direkt aus dem Critical-Power-Modell und gilt für alle drei Erholungsmodelle gleich.

### Erholung

Unter CP nähert sich die Reserve wieder 100 %, schnell am Anfang, dann immer langsamer. Wie schnell,
beschreibt die Zeitkonstante τ in Sekunden:

| Modell | τ | Herkunft |
|---|---|---|
| **Skiba 2015** (Standard) | `W′ / (CP − P)` mit der momentanen Leistung | Muskelversuch mit 10 Personen [1], Rechenform in [2] |
| Skiba 2012 | `546 · e^(−0,01 · D) + 316` | Intervalle 60 s / 30 s, 7 Personen [3] |
| Bartram 2018 | `2287,2 · D^(−0,688)` | 4 Spitzenradsportler [4] |

`D` ist der Abstand zwischen CP und dem Mittel aller Leistungen unter CP seit dem Start.

### Warum am Berg nur Skiba 2015 passt

Skiba 2012 und Bartram 2018 sind Integralmodelle: Jeder Verbrauch beginnt sofort wieder abzuklingen,
auch während du weiter über CP fährst. Bei Intervallen fällt das kaum auf, in einem langen Anstieg
schon. Ein Beispiel zum Nachrechnen, mit CP 250 W und W′ 20 kJ: 20 Minuten einrollen mit 150 W, dann
30 Minuten bergauf mit 258 W.

| Modell | Reserve oben |
|---|---|
| Skiba 2015 | 28 % |
| Skiba 2012 | 80 % |
| Bartram 2018 | 96 % |

Nach der Definition der CP sind 8 W · 1800 s = 14,4 kJ verbraucht und damit 28 % übrig.

### Sonderfälle

- **Eingang ist die 3-s-Leistung** des Karoo, einmal je Sekunde. Die Studien rechnen mit
  Sekundenwerten. Durch die Glättung verschwinden kurze Spitzen, deshalb zeigt die App bei unruhiger
  Fahrweise einige Prozentpunkte mehr an.
- **Kein Signal vom Leistungsmesser:** Die Reserve bleibt stehen.
- **Pause:** Die Reserve erholt sich wie bei 0 W.
- **Unter 0 %:** Die Rechnung läuft weiter, die Anzeige bleibt bei 0. Kannst du dann noch weiterfahren,
  ist deine CP oder dein W′ zu niedrig eingetragen.

---

## Wie genau ist das?

**Bis zur Erschöpfung: brauchbar.** Bei 8 Triathleten lag die berechnete Reserve im Moment der
Erschöpfung bei 0,5 ± 1,3 kJ. In Fahrten ohne Erschöpfung lag ihr tiefster Stand im Mittel bei 3,6 kJ [5].

**Bei der Erholung: grob.**

- Gemessen waren nach völliger Erschöpfung 37 / 65 / 86 % nach 2 / 6 / 15 Minuten wieder da [6]. Skiba
  2015 rechnet mit den Werten aus dem Beispiel oben 75 / 98 / 100 %.
- Trainierte Radfahrer erholten sich in zwei Phasen: etwa die Hälfte mit τ ≈ 22 s, der Rest mit
  τ ≈ 390 s. Nach der zweiten Erschöpfung ging die langsame Phase noch langsamer [7].
- In einem Vergleich mit 13 Radfahrern sagte keine von fünf gängigen Formeln die Erschöpfung richtig
  voraus. Die Autoren empfehlen eine eigene Zeitkonstante für jeden Fahrer [8].

In der Praxis heißt das: Nach ruhigen Abschnitten von mehr als ein bis zwei Minuten zeigt die App eher
zu viel an.

**Was die App nicht berücksichtigt:**

- **Höhe.** Neun trainierte Radfahrer hatten auf 1250 m eine um 13 W niedrigere CP als auf 250 m
  (270 W), also knapp 5 % weniger [9]. Für ein Bergrennen in dieser Höhe trägst du die CP besser
  entsprechend niedriger ein.
- **Ermüdung.** Nach 2 Stunden harter Fahrt ohne Kohlenhydrate waren die CP um 9 % und W′ um 23 %
  gesunken. Mit 60 g Kohlenhydraten je Stunde blieb die CP erhalten, W′ nicht [10]. Nach 3 Stunden in
  mäßigem Tempo sank die CP mit Wasser um 15 %, mit 60 g/h um 7 % und mit 120 g/h um 4 % [11].

---

## CP und W′ bestimmen

Zwei Fahrten mit vollem Einsatz reichen, eine über 3 und eine über 12 Minuten, ausgeruht und an
verschiedenen Tagen. Mit den Durchschnittsleistungen `P3` und `P12`:

```
CP = (P12 · 720 − P3 · 180) / 540
W′ = (P3 − CP) · 180
```

Beispiel: 330 W über 3 Minuten und 270 W über 12 Minuten ergeben CP 250 W und W′ 14,4 kJ.

Eine FTP ist keine CP. Wer nur die FTP kennt, kann sie als Startwert nehmen und sollte nachprüfen: Bist
du am Ende eines harten Anstiegs völlig leer, müsste die Reserve nahe 0 liegen.

---

## Wie die Rechnung geprüft wurde

- **Formeln und Konstanten** wurden mit den veröffentlichten Arbeiten und mit dem offenen Quelltext von
  GoldenCheetah verglichen.
- **Gegenrechnung:** Eine unabhängige Nachrechnung in Python lief über sechs echte Fahrten, Sekunde für
  Sekunde. Skiba 2015 stimmt auf weniger als 1 J überein. Die beiden Integralmodelle weichen um höchstens
  1,2 % von W′ ab, weil die App `D` laufend mittelt, statt die ganze Fahrt rückwirkend neu zu rechnen.
- **Unit-Tests** in `WPrimeBalanceTest`, `RollingPowerBufferTest` und `SegmentRollingAverageTest`.

Eigene Fahrten lassen sich nachrechnen: Testmodus einschalten, das Protokoll mit dem Planer holen und die
Skripte in `windows-planer/tools` benutzen.

---

## Quellen

1. Skiba et al. 2015, Eur J Appl Physiol. [doi:10.1007/s00421-014-3050-3](https://doi.org/10.1007/s00421-014-3050-3)
2. Skiba & Clarke 2021, Int J Sports Physiol Perform (Übersicht über beide Rechenwege).
   [doi:10.1123/ijspp.2021-0205](https://doi.org/10.1123/ijspp.2021-0205)
3. Skiba et al. 2012, Med Sci Sports Exerc. [doi:10.1249/MSS.0b013e3182517a80](https://doi.org/10.1249/MSS.0b013e3182517a80)
4. Bartram et al. 2018, Int J Sports Physiol Perform. [doi:10.1123/ijspp.2017-0034](https://doi.org/10.1123/ijspp.2017-0034)
5. Skiba et al. 2014, Int J Sports Physiol Perform. [doi:10.1123/ijspp.2013-0471](https://doi.org/10.1123/ijspp.2013-0471)
6. Ferguson et al. 2010, J Appl Physiol. [doi:10.1152/japplphysiol.91425.2008](https://doi.org/10.1152/japplphysiol.91425.2008)
7. Chorley et al. 2022, Eur J Appl Physiol. [doi:10.1007/s00421-021-04874-3](https://doi.org/10.1007/s00421-021-04874-3)
8. Welburn et al. 2026, Eur J Appl Physiol. [doi:10.1007/s00421-025-05912-0](https://doi.org/10.1007/s00421-025-05912-0)
9. Townsend et al. 2017, Front Physiol. [doi:10.3389/fphys.2017.00180](https://doi.org/10.3389/fphys.2017.00180)
10. Clark et al. 2019, J Appl Physiol. [doi:10.1152/japplphysiol.00207.2019](https://doi.org/10.1152/japplphysiol.00207.2019)
11. Norte et al. 2026, Scand J Med Sci Sports. [doi:10.1111/sms.70326](https://doi.org/10.1111/sms.70326)
