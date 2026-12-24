# SegmentPacer Planer

Profil, Verpflegung und feste Pläne für die Karoo-App **SegmentPacer** am PC pflegen und zum
Hammerhead Karoo übertragen. (Bis v3 hieß das Tool „Karoo Plan-Tool“, die App „Pacing & Power“.)

Entstanden, weil Tippen auf dem kleinen Display des Karoo mühsam ist. Seit Version 2.0 rechnet die App die
Wattvorgabe selbst aus der Strecke. Dafür braucht sie nur die Werte der ersten Seite. Wer eigene Zielwatt je
Abschnitt fahren will, legt weiterhin feste Pläne an.

## Voraussetzungen

* **Karoo mit aktiviertem USB-Debugging**, per Kabel verbunden
* **adb** aus den Android-SDK platform-tools. Das Tool sucht es selbst im `PATH` und an den
  üblichen SDK-Pfaden; findet es nichts, lässt sich der Pfad über „adb wählen…" setzen und
  wird gemerkt.
* Die Extension **SegmentPacer** (Kennung `de.segmentpacer.karoo`) muss auf dem Karoo
  installiert sein. Profil und Verpflegung brauchen Version **2.0**, feste Pläne lassen sich ab
  **1.0** übertragen. Ist eine ältere Version installiert, zeigt das Tool einen Hinweis.
  Mit der Vorgängerversion „Pacing & Power“ arbeitet dieser Planer nicht zusammen — sie hat
  eine andere Kennung.

**Geräteauswahl:** Als Ziel kommt nur ein Gerät infrage, auf dem die SegmentPacer-App
installiert ist. Ein angestecktes Handy wird nie gewählt. Sind mehrere Karoos mit der App
angesteckt, wählt das Tool nichts still aus — du wählst im Menü. Ist USB-Debugging am Karoo
nicht freigegeben oder antwortet das Gerät nicht, nennt die Anzeige genau diesen Grund.

adb wird bewusst nicht mitgeliefert — es gehört zum Android-SDK und wird dort gepflegt.

## Bedienung

**Links (Seitenleiste „Karoo"):** Verbindungsstatus — ein angesteckter Karoo wird von selbst
erkannt —, der gerade **aktive Stand** und alle **Pläne auf dem Karoo** als Karten mit
*Laden*, *Aktivieren*, *✎ Umbenennen* und *✕ Löschen*.

**Rechts:** drei Seiten:

| Seite | Inhalt |
|---|---|
| **Profil & Verpflegung** | CP, W′, FTP, Gewicht und Rad; Flaschen, Gels und Kohlenhydrate; woher die Wattvorgabe kommt (automatisch, Zeitfahren, Rennen, fester Plan) |
| **Fester Plan: Pacing** | Planname, Vergleichsgröße, Distanz-Basis, Rolling-Fenster, Toleranzen, Debounce; das Streckenprofil als farbiger km-Balken (grün = leicht … rot = hart, Lücken orange gestrichelt, Überlappungen rot) und die Segmentliste |
| **Fester Plan: Trinken & Gels** | Trink-Erinnerung sowie die Gels nach Strecke mit Typ Normal/Koffein |

### Profil und Verpflegung

* Die Werte liegen in der Einstellungsdatei auf dem PC und auf dem Karoo. Beim Verbinden übernimmt das Tool
  den Stand des Karoo. Hast du hier schon etwas geändert, bleibt das stehen. Oben steht immer, ob beide
  übereinstimmen, und wenn nicht, was auf dem Karoo steht.
* `Profil auf den Karoo übertragen` liest die Werte danach zurück und meldet erst dann Erfolg.
  „Werte vom Karoo holen“ geht in die andere Richtung.
* Unter „Reicht das für … h?“ rechnet das Tool aus, ob der Vorrat für eine geplante Dauer passt, mit
  derselben Regel wie die App.

### Feste Pläne

Beim Verbinden lädt das Tool den **aktiven Stand des Karoo automatisch in den Editor** —
sofern dort keine eigene, ungesicherte Arbeit liegt. „●  geändert" neben dem Namen zeigt,
dass der Editor vom zuletzt geladenen, gespeicherten oder übertragenen Stand abweicht.

`Auf Karoo übertragen und aktivieren` stellt die App auf „Fester Plan“ und läuft in dieser Reihenfolge ab:

1. **Prüfen.** Dieselben Regeln wie in der App. Überlappende Segmente, doppelte
   Verpflegungspunkte, Zielwatt über 2000 W oder ein Name, der fehlt, verhindern die
   Übertragung. Hinweise (z. B. Lücken, Zielwatt über 600 W oder unter 50 W, Gel bei km 0,
   Gel hinter dem Ende, Planende über 500 km, Plan beginnt nicht bei km 0, Meldungen unter 5 s)
   erscheinen im Dialog davor.
2. **Bestätigen.** Der Dialog zeigt oben eine Zeile mit Strecke, Segmenten, Distanz-Basis,
   Gels und Trink-Intervall, damit du den richtigen Plan erkennst.
3. **Neueren Stand schützen.** Liegt auf dem Karoo ein neuerer Stand desselben Plans, der
   sich unterscheidet, fragt das Tool, bevor er überschrieben wird.
4. **Sicher übertragen.** Die Datei landet zuerst unter einem Zwischennamen, die Prüfsumme wird
   auf dem Karoo verglichen, erst dann wird sie an ihren Namen gesetzt.
5. **Aktivieren und zurücklesen.** Erfolg meldet das Tool nur, wenn die App mit `OK:` antwortet
   und der aktive Stand auf dem Karoo mit dem gesendeten Plan übereinstimmt. Sonst nennt es,
   was abweicht.

## Womit die Vorgabe verglichen wird

Die Farbe des Datenfelds vergleicht die Zielwatt mit einer von drei Größen — einstellbar je
Plan, am Karoo wie hier:

| Auswahl | Verhalten |
|---|---|
| **3s Power** | Der Wert, den der Karoo auch im eigenen Leistungsfeld zeigt. Reagiert sofort, schwankt aber mit jeder Bodenwelle. |
| **Rolling Power** | Gleitender Schnitt über das eingestellte Fenster (Standard 180 s). Ruhig, zieht nach einem Segmentwechsel aber noch minutenlang die alten Watt mit. |
| **Ab Segmentbeginn** | Derselbe gleitende Schnitt, aber er startet an jeder Segmentgrenze neu: im neuen Segment sofort brauchbar, danach zunehmend ruhig. |

Das Rolling-Fenster wirkt nur auf die beiden Rolling-Varianten.

## Fahrtprotokoll

„⤓ Fahrtprotokoll speichern …" in der Seitenleiste holt das Protokoll der Extension vom
Karoo: Routenposition alle zehn Sekunden, jeder Segmentwechsel mit Zielwatt und
Vergleichswert, Gel- und Trinkmeldungen, Start und Ende der Fahrt.

Die App schreibt es selbst in eine Datei (`files/logs/pacing.log`, wenige Kilobyte je
Fahrt, rotierend). Der Ringpuffer des Karoo taugt dafür nicht: Im Fahrbetrieb hält er
selbst mit 4 MB nur rund 14 Minuten, und nach jedem Neustart des Geräts ist er ohnehin
wieder klein.

## Zusammenspiel mit der App

Am Karoo wird immer der **aktive Plan** bearbeitet: Jede dort gespeicherte Änderung schreibt
die App automatisch in diesen Plan zurück. Deshalb sieht das Tool nach dem Laden stets den
aktuellen Stand. Neue Pläne lassen sich am Karoo über „+ Neuer Plan" anlegen (leer oder als
Kopie), umbenennen über ✎.

Gehört die aktive Konfiguration zu keinem gespeicherten Plan, zeigt das Tool „Kein Plan
aktiv". Lädt man diesen Stand, wird beim Übertragen ein neuer Plan daraus.

## Wo die Pläne liegen

Auf dem Gerät: `/sdcard/Android/data/de.segmentpacer.karoo/files/plans/`

> **Achtung:** Dieser Ordner wird bei einer **Deinstallation der App mitgelöscht**. Die
> Pläne sollten deshalb über „Speichern…" auch am PC vorgehalten werden — dort liegt die
> verlässliche Quelle.

## Dateiformat

Das JSON-Format teilen sich dieses Tool (`karoo_plan_tool/plan.py`) und die App
(`data/PlanFile.kt`). **Änderungen müssen immer auf beiden Seiten erfolgen**. Die Tests
`tests/test_plan.py` und `tests/test_vertrag.py` halten das Format fest; letzterer liest die
gemeinsamen Fälle in `..\planformat\vertragsfaelle.json` direkt und prüft sie gegen
`plan.schema.json`. Distanzen stehen grundsätzlich in Kilometern, unabhängig von der
Anzeigeeinheit am Gerät.

Defekte Plandateien auf dem Karoo fallen nur einzeln auf: Die Liste zeigt sie als „nicht
lesbar“ mit Grund, die übrigen Pläne bleiben nutzbar.

## Fehlerprotokoll

Unerwartete Fehler stehen mit Zeitpunkt und Traceback in `.segmentpacer-planer-fehler.log`
neben der Einstellungsdatei (`~\.segmentpacer-planer.json`). Die Datei ist auf rund 200 KB
begrenzt. Die Meldung auf dem Bildschirm nennt den Pfad.

## Entwicklung

```powershell
python -m pytest        # Tests
.\build.ps1             # Tests + exe nach dist\SegmentPacer-Planer-2.0.exe
python tools\check_wprime.py  <diagnostics.log>   # W′ aus dem Testmodus nachrechnen
python tools\check_rolling.py <diagnostics.log>   # Rolling-Schnitt nachrechnen
```

Abhängigkeiten: `pip install -r requirements.txt` (CustomTkinter, pytest, PyInstaller).

Die Oberfläche nutzt **CustomTkinter** (`pip install customtkinter`). Die rechnende
Hilfslogik der Oberfläche liegt tkinter-frei in `ui_logic.py` und ist getestet.

`pytest.ini` schaltet das global installierte `logfire`-Plugin ab — es zieht ein pydantic
mit unpassender pydantic-core-Version nach und ließe pytest schon beim Sammeln abstürzen.
`build.ps1` ist bewusst frei von Umlauten, weil Windows PowerShell 5.1 `.ps1`-Dateien als
ANSI liest.

## Wie das Aktivieren funktioniert

Das Tool legt die Plandatei per `adb push` ab und schickt anschließend einen Broadcast an
`PlanActivationReceiver` in der App (Komponente
`de.segmentpacer.karoo/io.hammerhead.rollingpower.data.PlanActivationReceiver` — Kennung und
Kotlin-Paket der App unterscheiden sich, siehe `device.py`). Die App lädt den Plan aus der Bibliothek, prüft ihn und
schreibt ihn in ihre Einstellungen — der Extension-Service übernimmt ihn von dort über
seinen normalen Change-Listener. Am Karoo muss nichts angetippt werden.

Den aktiven Stand liest das Tool ebenfalls per Broadcast (`EXPORT_ACTIVE`): Die App
schreibt ihn als `files/active.json` im gewohnten Planformat, das Tool holt die Datei per
`adb pull`. Direkt lesbar sind die Einstellungen der Release-Version per adb nicht. Für das Profil gilt
dasselbe mit `files/profil.json`. Alle Aktionen beschreibt `..\planformat\README.md`.
