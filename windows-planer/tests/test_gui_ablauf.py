"""Der Ablauf in der echten ``PlanToolApp`` mit unsichtbarem Fenster und adb-Attrappe.

Es wird nichts angezeigt: Das Fenster wird sofort versteckt, Meldungs- und Bestätigungs-
dialoge sind durch Aufzeichner ersetzt. Die Einstellungsdatei des Nutzers wird umgebogen.
Ohne verfügbare Anzeige überspringen sich die Tests selbst.
"""

import json
import shlex
import time
import tkinter as tk
from types import SimpleNamespace

import pytest
from test_device import PLANS_DIR, FakeKaroo

from karoo_plan_tool import app as appmod
from karoo_plan_tool.device import ACTIVE_FILE, EXPORT_ACTION, RemotePlan
from karoo_plan_tool.geraete import AppStand, GeraetStatus
from karoo_plan_tool.plan import Plan, Segment, Settings


class SyncThread:
    """Führt die adb-Arbeit im Hauptthread aus. Tk-Aufrufe aus Nebenthreads wären ohne
    laufende Hauptschleife nicht zuverlässig; die Ablaufreihenfolge bleibt gleich."""

    def __init__(self, target, daemon=False):
        self._target = target

    def start(self):
        self._target()


class Karoo(FakeKaroo):
    """Verhält sich wie der Karoo: Aktivieren kopiert den Plan in den aktiven Stand.

    ``aktivierung``: ``ok`` | ``fehler`` | ``keine`` | ``abweichung`` | ``ausnahme``.
    """

    def __init__(self, aktivierung: str = "ok") -> None:
        super().__init__()
        self.aktivierung = aktivierung
        self.aktiv_id: str | None = None

    def _run(self, args, timeout=30):
        if args[:1] == ["shell"] and args[1].startswith("ls -1"):
            self.calls.append(args)
            namen = [
                p[len(PLANS_DIR) + 1 :]
                for p in self.files
                if p.startswith(PLANS_DIR + "/") and p.endswith(".json")
            ]
            return "\n".join(sorted(namen)) + "\n"
        if args[:3] == ["shell", "am", "broadcast"]:
            self.calls.append(args)
            aktion = shlex.split(args[6])[0]
            if aktion == EXPORT_ACTION:
                return f'Broadcast completed: result=0, data="OK: {self.aktiv_id or ""}"'
            return self._aktivieren(shlex.split(args[-1])[0])
        return super()._run(args, timeout)

    def _aktivieren(self, plan_id: str) -> str:
        if self.aktivierung == "ausnahme":
            raise RuntimeError("Karoo-Verbindung unerwartet abgebrochen")
        if self.aktivierung == "keine":
            return "Broadcast completed: result=0"
        if self.aktivierung == "fehler":
            return 'Broadcast completed: result=0, data="FEHLER: Plan unbekannt"'
        quelle = next(
            (
                self.files[p]
                for p in self.files
                if p.startswith(PLANS_DIR + "/") and p.endswith(".json")
                and Plan.from_json(self.files[p]).id == plan_id
            ),
            None,
        )
        if quelle is None:
            return 'Broadcast completed: result=0, data="FEHLER: Plan nicht gefunden"'
        plan = json.loads(quelle)
        if self.aktivierung == "abweichung":
            plan["settings"]["upperToleranceWatts"] = 42
        self.files[ACTIVE_FILE] = json.dumps(plan, ensure_ascii=False)
        self.aktiv_id = plan_id
        return f'Broadcast completed: result=0, data="OK: {plan["name"]}"'


def _plan(name="Ötztaler 🏁 „Nord“", plan_id="p1", saved=1_700_000_000_000) -> Plan:
    return Plan(
        name=name,
        id=plan_id,
        saved_at_millis=saved,
        settings=Settings(
            segments=[
                Segment(start_km=0.0, end_km=10.0, target_watts=200, id="a"),
                Segment(start_km=10.0, end_km=20.0, target_watts=210, id="b"),
            ]
        ),
    )


def _callbacks_abraeumen(app) -> None:
    """Alle ausstehenden after-Rückrufe entfernen (Geräteabfrage, Fenster-Symbol)."""
    for aid in app.tk.call("after", "info"):
        try:
            app.after_cancel(aid)
        except tk.TclError:
            pass


@pytest.fixture(scope="module")
def _app_modul(tmp_path_factory):
    """Ein Fenster für das ganze Modul: Tk-Fenster mehrfach zu erzeugen ist hier unzuverlässig
    (sporadisch „Can't find a usable init.tcl“). Pro Test wird der Zustand zurückgesetzt.

    Die Einstellungsdatei des Nutzers wird schon beim Erzeugen umgebogen: die App liest sie
    beim Start."""
    mp = pytest.MonkeyPatch()
    mp.setattr(appmod, "SETTINGS_FILE", tmp_path_factory.mktemp("einstellungen") / "einst.json")
    try:
        app = appmod.PlanToolApp()
    except tk.TclError as exc:
        mp.undo()
        # Ohne Anzeige überspringt sich das Modul selbst (Tests bleiben grün, werden aber nicht gezählt).
        pytest.skip(f"keine Anzeige verfügbar: {exc}")
    app.withdraw()
    yield app
    _callbacks_abraeumen(app)
    app.destroy()
    mp.undo()


@pytest.fixture
def gui(_app_modul, tmp_path, monkeypatch):
    app = _app_modul
    _callbacks_abraeumen(app)
    # Die Geräteabfrage im Hintergrund stören die Tests nicht: sie läuft erst sehr spät.
    app.after(10**9, app._poll_devices)

    monkeypatch.setattr(appmod, "SETTINGS_FILE", tmp_path / "einstellungen.json")
    monkeypatch.setattr(appmod, "find_adb", lambda explicit=None: "fake-adb")
    monkeypatch.setattr(appmod, "threading", SimpleNamespace(Thread=SyncThread))
    app.adb_path = None
    app.serial = None
    app.devices = {}
    app.device_models = {}
    app.app_cache = {}
    app.remote_plans = []
    app.active = None
    app.active_error = None
    app.current_file = None
    app._polling = False
    app._upload_busy = False
    app._geraet_gen += 1
    app.menu_device.pack_forget()
    app._show_plan(Plan(name="Neuer Plan", settings=Settings()), "default", "Neuer Plan")
    app._status("Bereit")

    state = SimpleNamespace(statuses=[], karoos={}, aufrufe=[])

    def scan(path, cache, refresh):
        state.aufrufe.append(refresh)
        for status in state.statuses:
            if status.state == "device" and status.app is not None:
                cache[status.serial] = status.app
        return list(state.statuses)

    def adb_fuer(path, serial=None):
        return state.karoos.setdefault(serial, Karoo())

    monkeypatch.setattr(appmod, "scan_geraete", scan)
    monkeypatch.setattr(appmod, "Adb", adb_fuer)

    # Antworten je Dialogtitel; ohne Eintrag wird bestätigt.
    dialoge = SimpleNamespace(alarme=[], fragen=[], antworten={})

    class Alarm:
        def __init__(self, parent, title, text):
            dialoge.alarme.append((title, text))

        def ask(self):
            return None

    class Frage:
        def __init__(self, parent, title, text, ok_text, danger=False):
            dialoge.fragen.append((title, text))
            self.title = title

        def ask(self):
            return dialoge.antworten.get(self.title, True)

    monkeypatch.setattr(appmod, "AlertDialog", Alarm)
    monkeypatch.setattr(appmod, "ConfirmDialog", Frage)

    state.app = app
    yield SimpleNamespace(app=app, state=state, dialoge=dialoge, tmp=tmp_path)
    _callbacks_abraeumen(app)
    app.after(10**9, app._poll_devices)


def pump(app, bedingung, timeout=5.0):
    ende = time.time() + timeout
    while time.time() < ende:
        app.update()
        if bedingung():
            return
        time.sleep(0.01)
    raise AssertionError("Zeitüberschreitung beim Warten auf die Oberfläche")


def _karoo_verbinden(g, *statuses):
    """Gerät(e) anstecken und warten, bis Geräteabfrage und Stand-Lesen durch sind."""
    g.state.statuses = list(statuses) or [
        GeraetStatus("K1", "Karoo3", "device", AppStand("1.1"))
    ]
    g.app._refresh_devices(quiet=False, force_reload=True)

    def fertig() -> bool:
        if g.app._polling:
            return False
        if g.app.serial is None:
            return True
        return g.app.active is not None or g.app.active_error is not None

    pump(g.app, fertig)


def _editor_mit(g, plan):
    g.app._show_plan(plan, "new", "Test")


def _status(g) -> str:
    return g.app.lbl_status.cget("text")


def _fertig(g):
    return lambda: not g.app._upload_busy


# ------------------------------------------------------------ Erfolg


def test_erfolg_uebertraegt_aktiviert_und_prueft_zurueck(gui):
    _karoo_verbinden(gui)
    plan = _plan()
    _editor_mit(gui, plan)
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))

    karoo = gui.state.karoos["K1"]
    assert f"{PLANS_DIR}/p1.json" in karoo.files
    assert ACTIVE_FILE in karoo.files
    assert "geprüft" in _status(gui)
    assert gui.app.btn_upload.cget("state") == "normal"
    # Emoji, „“ im Namen und die Hinweisfrage kamen an.
    assert gui.dialoge.fragen and gui.dialoge.fragen[-1][0] == "Übertragen?"
    assert "Ötztaler 🏁 „Nord“" in gui.dialoge.fragen[-1][1]
    assert not gui.dialoge.alarme


def test_knopf_bleibt_bedienbar_nach_jedem_fehler(gui):
    _karoo_verbinden(gui)
    karoo = gui.state.karoos["K1"]
    karoo.aktivierung = "fehler"
    _editor_mit(gui, _plan())
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))
    assert gui.app.btn_upload.cget("state") == "normal"
    assert any("Plan unbekannt" in text for _, text in gui.dialoge.alarme)


def test_keine_antwort_der_app_ist_kein_erfolg(gui):
    _karoo_verbinden(gui)
    gui.state.karoos["K1"].aktivierung = "keine"
    _editor_mit(gui, _plan())
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))
    assert "übertragen, aktiviert und geprüft" not in _status(gui)
    assert any("nicht geantwortet" in text for _, text in gui.dialoge.alarme)
    assert gui.app.btn_upload.cget("state") == "normal"


def test_abweichung_beim_zuruecklesen_wird_gemeldet(gui):
    _karoo_verbinden(gui)
    gui.state.karoos["K1"].aktivierung = "abweichung"
    _editor_mit(gui, _plan())
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))
    titel_text = [text for _, text in gui.dialoge.alarme]
    assert any("anderen Stand" in t and "upperToleranceWatts" in t for t in titel_text)
    assert gui.app.btn_upload.cget("state") == "normal"


def test_unerwartete_ausnahme_wird_protokolliert_und_knopf_frei(gui):
    _karoo_verbinden(gui)
    gui.state.karoos["K1"].aktivierung = "ausnahme"
    _editor_mit(gui, _plan())
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))
    assert any("Unerwarteter Fehler" in text for _, text in gui.dialoge.alarme)
    protokoll = gui.tmp / ".segmentpacer-planer-fehler.log"
    assert protokoll.exists()
    assert "RuntimeError" in protokoll.read_text(encoding="utf-8")
    assert gui.app.btn_upload.cget("state") == "normal"


# ------------------------------------------------------------ H6


def test_neuerer_anderer_stand_fragt_und_abbrechen_schreibt_nichts(gui):
    _karoo_verbinden(gui)
    karoo = gui.state.karoos["K1"]
    fremd = _plan(saved=1_800_000_000_000)
    fremd.settings.upper_tolerance_watts = 25
    karoo.files[f"{PLANS_DIR}/p1.json"] = fremd.to_json()
    _editor_mit(gui, _plan(saved=1_700_000_000_000))

    gui.dialoge.antworten["Überschreiben?"] = False
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))

    assert any(t == "Überschreiben?" for t, _ in gui.dialoge.fragen)
    assert "abgebrochen" in _status(gui)
    assert karoo.files[f"{PLANS_DIR}/p1.json"] == fremd.to_json()
    assert not any(p.endswith(".part") for p in karoo.files)
    assert gui.app.btn_upload.cget("state") == "normal"


def test_neuerer_stand_nach_bestaetigung_wird_ueberschrieben(gui):
    _karoo_verbinden(gui)
    karoo = gui.state.karoos["K1"]
    fremd = _plan(saved=1_800_000_000_000)
    fremd.settings.upper_tolerance_watts = 25
    karoo.files[f"{PLANS_DIR}/p1.json"] = fremd.to_json()
    _editor_mit(gui, _plan(saved=1_700_000_000_000))

    gui.dialoge.antworten["Überschreiben?"] = True
    gui.app._upload_and_activate()
    pump(gui.app, _fertig(gui))
    assert "geprüft" in _status(gui)
    assert Plan.from_json(karoo.files[f"{PLANS_DIR}/p1.json"]).settings.upper_tolerance_watts == 10


# ------------------------------------------------------------ Geräte


def test_handy_mit_karoo_nimmt_den_karoo(gui):
    _karoo_verbinden(
        gui,
        GeraetStatus("H1", "Pixel", "device", None),
        GeraetStatus("K1", "Karoo3", "device", AppStand("1.1")),
    )
    assert gui.app.serial == "K1"
    # Ohne Mehrfachauswahl ist das Auswahlmenü ausgepackt.
    assert gui.app.menu_device.winfo_manager() == ""


def test_mehrere_karoos_ohne_stille_auswahl(gui):
    _karoo_verbinden(
        gui,
        GeraetStatus("K1", "Karoo3", "device", AppStand("1.1")),
        GeraetStatus("K2", "Karoo3", "device", AppStand("1.1")),
    )
    assert gui.app.serial is None
    assert "Mehrere" in gui.app.lbl_conn_sub.cget("text")
    assert set(gui.app.devices) == {"Karoo3 · K1", "Karoo3 · K2"}


def test_usb_debugging_nicht_freigegeben_wird_klar_gemeldet(gui):
    _karoo_verbinden(gui, GeraetStatus("U1", "Karoo3", "unauthorized", None))
    assert "Zulassen" in gui.app.lbl_conn_sub.cget("text")
    assert gui.app.btn_upload.cget("state") == "disabled"


def test_veraltete_app_bekommt_hinweis_und_bleibt_uebertragbar(gui):
    _karoo_verbinden(gui, GeraetStatus("K1", "Karoo3", "device", AppStand("1.0")))
    assert "1.1" in gui.app.lbl_conn_sub.cget("text")
    assert gui.app.btn_upload.cget("state") == "normal"


def test_veraltete_plan_liste_wird_verworfen(gui):
    """Antwort von K1 kommt an, nachdem schon K2 gewählt ist: sie darf nichts überschreiben."""
    _karoo_verbinden(
        gui,
        GeraetStatus("K1", "Karoo3", "device", AppStand("1.1")),
        GeraetStatus("K2", "Karoo3", "device", AppStand("1.1")),
    )
    gui.app.devices = {"Karoo3 · K1": "K1", "Karoo3 · K2": "K2"}

    class Langsam(Karoo):
        def list_plans(self):
            # Während K1 noch antwortet, wählt der Nutzer K2 (K2 hat keine Pläne).
            gui.app._on_device_chosen("Karoo3 · K2")
            return [RemotePlan("alt.json", _plan())]

    gui.state.karoos["K1"] = Langsam()
    gui.app.serial = "K1"
    gui.app._geraet_gen += 1
    gui.app._refresh_remote()
    # Rückrufe der Oberfläche laufen erst in der Ereignisschleife.
    for _ in range(3):
        gui.app.update()
    # Die Liste von K1 (ein Plan) wurde verworfen; die Anzeige gehört zu K2 und ist leer.
    assert gui.app.serial == "K2"
    assert gui.app.remote_plans == []


def test_gerätewechsel_leert_die_anzeige_sofort(gui):
    _karoo_verbinden(
        gui,
        GeraetStatus("K1", "Karoo3", "device", AppStand("1.1")),
        GeraetStatus("K2", "Karoo3", "device", AppStand("1.1")),
    )
    gui.app.remote_plans = [object()]  # stellt eine alte Liste nach
    gui.app.devices = {"Karoo3 · K1": "K1", "Karoo3 · K2": "K2"}
    gui.app._on_device_chosen("Karoo3 · K2")
    assert gui.app.serial == "K2"
    assert gui.app.remote_plans == []
    assert gui.app.active is None
