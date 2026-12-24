"""Der Ablauf in der echten ``PlanToolApp`` mit unsichtbarem Fenster und adb-Attrappe.

Es wird nichts angezeigt: Das Fenster wird sofort versteckt, Meldungs- und Bestätigungs-
dialoge sind durch Aufzeichner ersetzt. Die Einstellungsdatei des Nutzers wird umgebogen.
Ohne verfügbare Anzeige überspringen sich die Tests selbst.
"""

import json
import shlex
import time
import tkinter as tk
from dataclasses import replace
from types import SimpleNamespace

import customtkinter as ctk
import pytest
from test_device import PLANS_DIR, FakeKaroo

from karoo_plan_tool import app as appmod
from karoo_plan_tool.bausteine import LINE, RED_TEXT
from karoo_plan_tool.device import (
    ACTIVE_FILE,
    EXPORT_ACTION,
    EXPORT_PROFILE_ACTION,
    PROFILE_FILE,
    SET_PROFILE_ACTION,
    RemotePlan,
)
from karoo_plan_tool.geraete import AppStand, GeraetStatus
from karoo_plan_tool.plan import NutritionPoint, Plan, Segment, Settings
from karoo_plan_tool.profil import Profil

#: Was auf dem gedachten Karoo steht.
AUF_DEM_KAROO = Profil(cp=250, w_strich=17_500, gewicht=72.5, flaschen=2, flasche_kh=60, gels=2)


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
        self.profil = AUF_DEM_KAROO
        self.profil_antwort = "ok"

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
            if aktion == EXPORT_PROFILE_ACTION:
                self.files[PROFILE_FILE] = self.profil.to_json()
                return 'Broadcast completed: result=0, data="OK: Profil geschrieben"'
            if aktion == SET_PROFILE_ACTION:
                if self.profil_antwort != "ok":
                    return f'Broadcast completed: result=0, data="{self.profil_antwort}"'
                self.profil = Profil.from_json(self.files[PROFILE_FILE])
                return 'Broadcast completed: result=0, data="OK: Profil übernommen"'
            extras = shlex.split(" ".join(args[7:]))
            return self._aktivieren(extras[2], modus_behalten="keepMode" in extras)
        return super()._run(args, timeout)

    def _aktivieren(self, plan_id: str, modus_behalten: bool) -> str:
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
        if plan["settings"]["segments"] and not modus_behalten:
            self.profil = replace(self.profil, modus="PLAN")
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
    app.profil_karoo = None
    app.profil_gelesen = False
    app._profil_laeuft = False
    app.page_profile.zeige(Profil())
    app.page_profile.var_dauer.set("")
    app._show_page("profile")
    app._geraet_gen += 1
    app.menu_device.pack_forget()
    app._show_plan(Plan(name="Neuer Plan", settings=Settings()), "default", "Neuer Plan")
    app._set_connection(None)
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
        GeraetStatus("K1", "Karoo3", "device", AppStand("2.0"))
    ]
    g.app._refresh_devices(quiet=False, force_reload=True)

    def fertig() -> bool:
        if g.app._polling:
            return False
        if g.app.serial is None:
            return True
        if g.app._profile_possible() and not g.app.profil_gelesen:
            return False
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
        GeraetStatus("K1", "Karoo3", "device", AppStand("2.0")),
    )
    assert gui.app.serial == "K1"
    # Ohne Mehrfachauswahl ist das Auswahlmenü ausgepackt.
    assert gui.app.menu_device.winfo_manager() == ""


def test_mehrere_karoos_ohne_stille_auswahl(gui):
    _karoo_verbinden(
        gui,
        GeraetStatus("K1", "Karoo3", "device", AppStand("2.0")),
        GeraetStatus("K2", "Karoo3", "device", AppStand("2.0")),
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
    assert "2.0" in gui.app.lbl_conn_sub.cget("text")
    assert gui.app.btn_upload.cget("state") == "normal"
    assert gui.app.btn_profile.cget("state") == "disabled"
    assert "2.0" in gui.app.lbl_profile_state.cget("text")
    gui.app._send_profile()
    assert not any(SET_PROFILE_ACTION in " ".join(c) for c in gui.state.karoos["K1"].calls)


def test_veraltete_plan_liste_wird_verworfen(gui):
    """Antwort von K1 kommt an, nachdem schon K2 gewählt ist: sie darf nichts überschreiben."""
    _karoo_verbinden(
        gui,
        GeraetStatus("K1", "Karoo3", "device", AppStand("2.0")),
        GeraetStatus("K2", "Karoo3", "device", AppStand("2.0")),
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
        GeraetStatus("K1", "Karoo3", "device", AppStand("2.0")),
        GeraetStatus("K2", "Karoo3", "device", AppStand("2.0")),
    )
    gui.app.remote_plans = [object()]  # stellt eine alte Liste nach
    gui.app.devices = {"Karoo3 · K1": "K1", "Karoo3 · K2": "K2"}
    gui.app._on_device_chosen("Karoo3 · K2")
    assert gui.app.serial == "K2"
    assert gui.app.remote_plans == []
    assert gui.app.active is None


# ------------------------------------------------------------ Profil und Verpflegung


def _form(g) -> Profil:
    return g.app.page_profile.lies()[0]


def _tippe(g, **werte) -> None:
    for name, text in werte.items():
        g.app.page_profile._werte[name].set(text)


def _stand(g) -> str:
    return g.app.lbl_profile_state.cget("text")


def _profil_senden(g) -> None:
    g.app._send_profile()
    pump(g.app, lambda: not g.app._profil_laeuft)
    g.app.update()


def test_beim_verbinden_kommen_die_werte_vom_karoo(gui):
    assert "Noch nie übertragen" in _stand(gui)
    assert gui.app.btn_profile.cget("state") == "disabled"
    _karoo_verbinden(gui)
    assert _form(gui) == AUF_DEM_KAROO
    assert _stand(gui) == "Stimmt mit dem Karoo überein"
    assert gui.app.btn_profile.cget("state") == "normal"
    assert gui.app.btn_profile_load.cget("state") == "disabled"
    # Sofort auf dem PC gemerkt, nicht erst beim Schließen.
    gemerkt = json.loads(appmod.SETTINGS_FILE.read_text(encoding="utf-8"))
    assert Profil.from_json(json.dumps(gemerkt["profilKaroo"])) == AUF_DEM_KAROO
    assert Profil.from_json(json.dumps(gemerkt["profil"])) == AUF_DEM_KAROO


def test_schliessen_merkt_sich_die_eingaben(gui, monkeypatch):
    _tippe(gui, cp="262")
    geschlossen = []
    monkeypatch.setattr(gui.app, "destroy", lambda: geschlossen.append(True))
    gui.app._on_close()
    assert geschlossen
    assert json.loads(appmod.SETTINGS_FILE.read_text(encoding="utf-8"))["profil"]["rider"]["criticalPowerWatts"] == 262


def test_werte_laden_gilt_nicht_als_eingabe(gui, monkeypatch):
    gemeldet = []
    monkeypatch.setattr(gui.app.page_profile, "_geaendert", lambda: gemeldet.append(True))
    gui.app.page_profile.zeige(AUF_DEM_KAROO)
    assert not gemeldet
    _tippe(gui, cp="262")
    assert len(gemeldet) == 1


def test_profil_aendern_und_uebertragen(gui):
    _karoo_verbinden(gui)
    _tippe(gui, cp="262", w_strich="20,5", gels="4")
    gui.app.page_profile._schalter["ton"].set(False)
    gui.app.page_profile.wahl_modus.set("RACE", notify=True)
    assert "Noch nicht übertragen" in _stand(gui)
    assert "CP 250 W" in _stand(gui) and "mehr" in _stand(gui)
    _profil_senden(gui)

    erwartet = replace(AUF_DEM_KAROO, cp=262, w_strich=20_500, gels=4, ton=False, modus="RACE")
    assert gui.state.karoos["K1"].profil == erwartet == _form(gui)
    assert _stand(gui) == "Stimmt mit dem Karoo überein"
    assert "geprüft" in _status(gui)
    assert not gui.dialoge.alarme and not gui.dialoge.fragen


def test_eigene_eingaben_ueberleben_das_verbinden(gui):
    _tippe(gui, cp="262", gewicht="70")
    _karoo_verbinden(gui)
    assert _form(gui).cp == 262
    assert "CP 250 W" in _stand(gui)
    gui.app._take_profile()
    assert _form(gui) == AUF_DEM_KAROO
    assert _stand(gui) == "Stimmt mit dem Karoo überein"


def test_ungueltiger_wert_wird_nicht_uebertragen(gui):
    _karoo_verbinden(gui)
    seite = gui.app.page_profile
    _tippe(gui, cp="25")
    assert seite._eingaben["cp"].cget("border_color") == LINE  # noch beim Tippen
    seite._verlassen("cp")
    assert seite._eingaben["cp"].cget("border_color") == RED_TEXT
    assert "50 bis 600 W" in seite.lbl_fahrer.cget("text")

    _tippe(gui, flasche_ml="")
    gui.app._send_profile()
    assert "CP" in gui.dialoge.alarme[-1][1] and "Größe je Flasche fehlt" in gui.dialoge.alarme[-1][1]
    assert seite._eingaben["flasche_ml"].cget("border_color") == RED_TEXT
    assert gui.state.karoos["K1"].profil == AUF_DEM_KAROO

    # Ein neuer Stand vom Karoo überschreibt nicht, was gerade getippt wird.
    gui.app._apply_profile(replace(AUF_DEM_KAROO, rad=8.0))
    assert seite._werte["cp"].get() == "25"

    _tippe(gui, cp="255", flasche_ml="750")
    assert seite._eingaben["cp"].cget("border_color") == LINE
    assert "255 W" not in seite.lbl_fahrer.cget("text") and "305 W" in seite.lbl_fahrer.cget("text")


@pytest.mark.parametrize("ueberschreiben", [False, True])
def test_auf_dem_karoo_inzwischen_geaendert_wird_gefragt(gui, ueberschreiben):
    _karoo_verbinden(gui)
    karoo = gui.state.karoos["K1"]
    karoo.profil = replace(AUF_DEM_KAROO, rad=7.5)
    _tippe(gui, cp="262")
    gui.dialoge.antworten["Überschreiben?"] = ueberschreiben
    _profil_senden(gui)

    assert "Rad mit Ausrüstung 7,5 kg" in gui.dialoge.fragen[-1][1]
    assert len(gui.dialoge.fragen) == 1
    assert _form(gui).cp == 262, "die Eingabe bleibt in jedem Fall"
    if ueberschreiben:
        assert karoo.profil == replace(AUF_DEM_KAROO, cp=262)
        assert _stand(gui) == "Stimmt mit dem Karoo überein"
    else:
        assert karoo.profil == replace(AUF_DEM_KAROO, rad=7.5)
        assert "Rad mit Ausrüstung 7,5 kg" in _stand(gui)
    assert gui.app.btn_profile.cget("state") == "normal"


def test_ablehnung_der_app_laesst_den_knopf_bedienbar(gui):
    _karoo_verbinden(gui)
    gui.state.karoos["K1"].profil_antwort = "FEHLER: Profilformat 1 wird nicht unterstützt"
    _tippe(gui, cp="262")
    _profil_senden(gui)
    assert "Profilformat 1" in gui.dialoge.alarme[-1][1]
    assert _form(gui).cp == 262
    assert "Noch nicht übertragen" in _stand(gui)
    assert gui.app.btn_profile.cget("state") == "normal"


def test_werte_bleiben_ohne_karoo_auf_dem_pc(gui):
    _karoo_verbinden(gui)
    _tippe(gui, cp="262")
    gui.app.page_profile.var_dauer.set("2:30")
    gui.app._save_tool_settings()
    assert not list(gui.tmp.glob("*.tmp"))

    # Neustart ohne Karoo
    gui.app.serial = None
    gui.app.profil_karoo = None
    gui.app.profil_gelesen = False
    gui.app.page_profile.zeige(Profil())
    gui.app.page_profile.var_dauer.set("")
    gui.app._load_tool_settings()
    assert _form(gui) == replace(AUF_DEM_KAROO, cp=262)
    assert gui.app.page_profile.var_dauer.get() == "2:30"
    assert "fehlen" in gui.app.page_profile.lbl_dauer.cget("text") or "passt" in gui.app.page_profile.lbl_dauer.cget("text")
    assert "Auf dem Karoo steht: CP 250 W" in _stand(gui)
    assert gui.app.btn_profile_load.cget("state") == "disabled"


@pytest.mark.parametrize(
    "inhalt",
    ["", "[]", "kaputt", "{}", '{"adbPath": "x"}', '{"profil": {"cp": 1}, "profilKaroo": 3, "dauer": null}'],
)
def test_defekte_oder_alte_einstellungen_stoeren_den_start_nicht(gui, inhalt):
    appmod.SETTINGS_FILE.write_text(inhalt, encoding="utf-8")
    gui.app._load_tool_settings()
    assert _form(gui) == Profil()
    assert gui.app.adb_path == ("x" if "adbPath" in inhalt else None)
    assert gui.app.profil_karoo is None


def _texte(widget) -> list[str]:
    eigene = [widget.cget("text")] if isinstance(widget, (ctk.CTkLabel, ctk.CTkButton)) else []
    return eigene + [t for kind in widget.winfo_children() for t in _texte(kind)]


def test_automatik_benutzt_den_gespeicherten_plan_nicht(gui):
    karoo = gui.state.karoos["K1"] = Karoo()
    karoo.files[f"{PLANS_DIR}/p1.json"] = _plan().to_json()
    karoo.files[ACTIVE_FILE] = _plan().to_json()
    karoo.aktiv_id = "p1"
    _karoo_verbinden(gui)
    pump(gui.app, lambda: gui.app.remote_plans)
    assert gui.app.lbl_active_name.cget("text") == "Automatisch"
    assert "nicht benutzt" in gui.app.lbl_active_info.cget("text")
    assert "●  aktiv" not in _texte(gui.app.plan_list)

    # Umbenennen lässt den Modus in Ruhe, Aktivieren schaltet um. Das Formular zieht mit.
    class Name:
        def __init__(self, *_):
            pass

        def ask(self):
            return "Neuer Name"

    appmod.NameDialog, vorher = Name, appmod.NameDialog
    try:
        gui.app._rename_remote(gui.app.remote_plans[0])
    finally:
        appmod.NameDialog = vorher
    pump(gui.app, lambda: gui.app.remote_plans[0].plan.name == "Neuer Name")
    assert karoo.profil.modus == "AUTO"

    gui.app._activate_remote(gui.app.remote_plans[0])
    assert "statt der Live-Rechnung" in gui.dialoge.fragen[-1][1]
    pump(gui.app, lambda: gui.app.lbl_active_name.cget("text") == "Neuer Name")
    assert "●  aktiv" in _texte(gui.app.plan_list)
    assert karoo.profil.modus == "PLAN" == _form(gui).modus
    assert _stand(gui) == "Stimmt mit dem Karoo überein"


def test_plan_uebertragen_warnt_vor_dem_wechsel(gui):
    _karoo_verbinden(gui)
    _editor_mit(gui, _plan())
    gui.app._upload_and_activate()
    assert "statt der Live-Rechnung" in gui.dialoge.fragen[-1][1]
    pump(gui.app, lambda: not gui.app._upload_busy and gui.app.profil_karoo.modus == "PLAN")
    gui.app._upload_and_activate()
    assert "statt der Live-Rechnung" not in gui.dialoge.fragen[-1][1]
    pump(gui.app, _fertig(gui))


def test_seiten_zeigen_ihren_knopf(gui):
    app = gui.app
    for seite, knopf, weg in (
        ("profile", app.btn_profile, app.btn_upload),
        ("nutrition", app.btn_upload, app.btn_profile),
        ("pacing", app.btn_upload, app.btn_profile),
    ):
        app._show_page(seite)
        assert knopf.winfo_manager() == "grid" and weg.winfo_manager() == ""
    karoo = gui.state.karoos["K1"] = Karoo()
    karoo.files[ACTIVE_FILE] = _plan().to_json()
    _karoo_verbinden(gui)
    app._show_page("profile")
    app._load_active_clicked()
    assert app.tabs.get() == "pacing"


def test_balken_zeichnen_auch_luecken_und_ueberlappungen(gui):
    app = gui.app
    app._show_page("pacing")
    plan = _plan()
    plan.settings.segments = [
        Segment(start_km=0.0, end_km=10.0, target_watts=200, id="a"),
        Segment(start_km=8.0, end_km=15.0, target_watts=210, id="b"),
        Segment(start_km=18.0, end_km=20.0, target_watts=220, id="c"),
    ]
    plan.settings.nutrition.points = [NutritionPoint(at_km=5.0, id="g")]
    _editor_mit(gui, plan)
    # Ein verstecktes Fenster hat keine Breite, gezeichnet wird deshalb mit einer gedachten.
    for canvas, zeichne in (
        (app.canvas_segments, app._draw_segment_bar), (app.canvas_points, app._draw_point_bar)
    ):
        canvas.winfo_width, canvas.winfo_height = (lambda: 700), (lambda: 88)
        try:
            zeichne()
        finally:
            del canvas.winfo_width, canvas.winfo_height
        assert len(canvas.find_all()) > 3
