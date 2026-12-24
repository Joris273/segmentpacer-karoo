"""Härtung der adb-Anbindung (Audit K6, M6, M8, H4). Nur Attrappen, kein echtes adb."""

import shlex
import subprocess
from pathlib import Path

import pytest
from test_device import PLANS_DIR, FakeKaroo, _plan

from karoo_plan_tool import device
from karoo_plan_tool.device import PACKAGE, Adb, AdbError, scan_geraete
from karoo_plan_tool.geraete import AppStand
from karoo_plan_tool.plan import Plan


# ------------------------------------------------------------ Grundlagen


def test_adb_ausgabe_wird_als_utf8_gelesen_und_none_wird_leer(monkeypatch):
    aufrufe = {}

    def fake_run(cmd, **kwargs):
        aufrufe.update(kwargs)
        return subprocess.CompletedProcess(cmd, 0, stdout=None, stderr=None)

    monkeypatch.setattr(device.subprocess, "run", fake_run)
    assert Adb("adb")._run(["devices"]) == ""
    assert aufrufe["encoding"] == "utf-8"
    assert aufrufe["errors"] == "replace"


def test_fehlerausgabe_wird_als_adberror_gemeldet(monkeypatch):
    def fake_run(cmd, **kwargs):
        return subprocess.CompletedProcess(cmd, 1, stdout=None, stderr="Name ✗ fehlt")

    monkeypatch.setattr(device.subprocess, "run", fake_run)
    with pytest.raises(AdbError, match="Name ✗ fehlt"):
        Adb("adb")._run(["x"])


def test_nicht_ausfuehrbares_adb_wird_zum_adberror(monkeypatch):
    def fake_run(cmd, **kwargs):
        raise FileNotFoundError("adb")

    monkeypatch.setattr(device.subprocess, "run", fake_run)
    with pytest.raises(AdbError, match="nicht ausführbar"):
        Adb("adb")._run(["x"])


# ------------------------------------------------------------ Geräteliste


def test_geraeteliste_zeigt_status_und_ignoriert_kopfzeilen(monkeypatch):
    ausgabe = (
        "* daemon not running; starting now at tcp:5037\n"
        "* daemon started successfully\n"
        "List of devices attached\n"
        "K1234 device usb:1-1 product:x model:Karoo_3 device:y transport_id:1\n"
        "U5678 unauthorized usb:1-2 transport_id:2\n"
        "O9999 offline\n"
    )
    monkeypatch.setattr(Adb, "_run", lambda self, args, timeout=30: ausgabe)
    entries = Adb("adb").device_entries()
    assert entries == [
        ("K1234", "device", "Karoo_3"),
        ("U5678", "unauthorized", "unbekannt"),
        ("O9999", "offline", "unbekannt"),
    ]


def test_devices_liefert_nur_betriebsbereite(monkeypatch):
    ausgabe = "List of devices attached\nU1 unauthorized\nK1 device model:Karoo\n"
    monkeypatch.setattr(Adb, "_run", lambda self, args, timeout=30: ausgabe)
    assert [d.serial for d in Adb("adb").devices()] == ["K1"]


def test_app_stand_erkennt_installierte_app_und_version(monkeypatch):
    def fake_run(self, args, timeout=30):
        if "pm path" in args[1]:
            return f"package:/data/app/{PACKAGE}-1/base.apk\n"
        return "    versionCode=2 minSdk=28\n    versionName=1.1\n"

    monkeypatch.setattr(Adb, "_run", fake_run)
    assert Adb("adb", "K1").app_stand() == AppStand("1.1")


def test_app_stand_fehlt_wenn_pm_nichts_meldet(monkeypatch):
    monkeypatch.setattr(Adb, "_run", lambda self, args, timeout=30: "")
    assert Adb("adb", "K1").app_stand() is None


def test_app_stand_ohne_versionsnummer(monkeypatch):
    def fake_run(self, args, timeout=30):
        if "pm path" in args[1]:
            return "package:/x.apk\n"
        return ""

    monkeypatch.setattr(Adb, "_run", fake_run)
    assert Adb("adb", "K1").app_stand() == AppStand(None)


def test_scan_prueft_app_und_cached_nur_gefundene(monkeypatch):
    zaehler = {"app": 0}

    def fake_run(self, args, timeout=30):
        if args[0] == "devices":
            return "List of devices attached\nK1 device model:Karoo\nH1 device model:Pixel\n"
        if "pm path" in args[1]:
            zaehler["app"] += 1
            if self.serial == "K1":
                return "package:/x.apk\n"
            return ""
        return "versionName=1.1\n"

    monkeypatch.setattr(Adb, "_run", fake_run)
    cache: dict[str, AppStand] = {}
    statuses = scan_geraete("adb", cache, refresh=False)
    assert {s.serial: s.bereit for s in statuses} == {"K1": True, "H1": False}
    assert set(cache) == {"K1"}

    # Gecacht: K1 wird nicht erneut geprüft, H1 (ohne App) schon.
    zaehler["app"] = 0
    scan_geraete("adb", cache, refresh=False)
    assert zaehler["app"] == 1

    # Manuelles Aktualisieren verwirft den Cache.
    zaehler["app"] = 0
    scan_geraete("adb", cache, refresh=True)
    assert zaehler["app"] == 2


def test_scan_meldet_geraet_das_nicht_mehr_antwortet_als_offline(monkeypatch):
    def fake_run(self, args, timeout=30):
        if args[0] == "devices":
            return "List of devices attached\nK1 device model:Karoo\n"
        raise AdbError("device offline")

    monkeypatch.setattr(Adb, "_run", fake_run)
    statuses = scan_geraete("adb", {}, refresh=True)
    assert statuses[0].state == "offline"
    assert statuses[0].app is None


# ------------------------------------------------------------ Aktivieren und Antworten


def test_aktivieren_mit_ok_gibt_den_namen_zurueck():
    karoo = FakeKaroo(broadcast_answer="OK: Radmarathon")
    assert karoo.activate_plan("p1") == "Radmarathon"


def test_antwort_mit_anfuehrungszeichen_wird_bis_zum_letzten_gelesen():
    karoo = FakeKaroo(broadcast_answer='OK: Tour "Nord"')
    assert karoo.activate_plan("p1") == 'Tour "Nord"'


def test_emoji_und_umlaute_im_namen_kommen_heil_an():
    karoo = FakeKaroo(broadcast_answer="OK: Ötztaler „Harz“ 🏁 Á")
    assert karoo.activate_plan("p1") == "Ötztaler „Harz“ 🏁 Á"


def test_fehlerantwort_wirft_mit_dem_text_der_app():
    karoo = FakeKaroo(broadcast_answer="FEHLER: Plan unbekannt")
    with pytest.raises(AdbError, match="Plan unbekannt"):
        karoo.activate_plan("p1")


def test_keine_antwort_wirft_verstaendlich():
    karoo = FakeKaroo(broadcast_answer=None)
    with pytest.raises(AdbError, match="nicht geantwortet"):
        karoo.activate_plan("p1")


def test_leere_antwort_zaehlt_als_keine_antwort():
    karoo = FakeKaroo(broadcast_answer="")
    with pytest.raises(AdbError, match="nicht geantwortet"):
        karoo.activate_plan("p1")


def test_unerwartete_antwort_ist_kein_erfolg():
    karoo = FakeKaroo(broadcast_answer="Vielleicht")
    with pytest.raises(AdbError, match="Unerwartete Antwort"):
        karoo.activate_plan("p1")


# ------------------------------------------------------------ Übertragung (M6)


def test_uebertragung_landet_erst_nach_pruefung_unter_dem_richtigen_namen():
    karoo = FakeKaroo()
    karoo.push_plan(_plan(plan_id="abc"))
    assert f"{PLANS_DIR}/abc.json" in karoo.files
    assert not any(name.endswith(".part") for name in karoo.files)
    # Erst die Zwischendatei (.part, kein .json), dann per mv an den richtigen Namen.
    mv = [shlex.split(c[1]) for c in karoo.calls if c[0] == "shell" and c[1].startswith("mv -f ")]
    assert mv == [["mv", "-f", f"{PLANS_DIR}/abc.json.part", f"{PLANS_DIR}/abc.json"]]


def test_pruefsumme_falsch_loescht_zwischendatei_und_meldet_fehler():
    karoo = FakeKaroo(corrupt=True)
    with pytest.raises(AdbError, match="Prüfsumme"):
        karoo.push_plan(_plan(plan_id="abc"))
    assert karoo.files == {}


def test_ohne_sha256sum_wird_zurueckgelesen_und_verglichen():
    karoo = FakeKaroo(sha256sum=False)
    karoo.push_plan(_plan(plan_id="abc"))
    assert f"{PLANS_DIR}/abc.json" in karoo.files


def test_ohne_sha256sum_und_falsche_daten_schlagen_fehl():
    karoo = FakeKaroo(sha256sum=False, corrupt=True)
    with pytest.raises(AdbError, match="Prüfsumme"):
        karoo.push_plan(_plan(plan_id="abc"))
    assert karoo.files == {}


def test_umbenennen_ohne_sha256sum_behaelt_dateinamen():
    karoo = FakeKaroo(sha256sum=False)
    remote = f"{PLANS_DIR}/alt-name.json"
    karoo.files[remote] = _plan().to_json()
    renamed = karoo.rename_plan("alt-name.json", "Neu")
    assert renamed.name == "Neu"
    assert list(karoo.files) == [remote]


# ------------------------------------------------------------ Plan-Liste (H4)


class Listen(FakeKaroo):
    """Plan-Liste mit Rohdateien: ``raw`` liefert Bytes, die nicht UTF-8 sein müssen."""

    def __init__(self, names: list[str], raw: dict[str, bytes]) -> None:
        super().__init__()
        self.names = names
        self.raw = raw

    def _run(self, args, timeout=30):
        if args[:1] == ["shell"] and args[1].startswith("ls -1"):
            self.calls.append(args)
            return "\n".join(self.names) + "\n"
        if args[0] == "pull" and args[1] in self.raw:
            self.calls.append(args)
            Path(args[2]).write_bytes(self.raw[args[1]])
            return ""
        return super()._run(args, timeout)


def test_eine_defekte_datei_blockiert_die_liste_nicht():
    gut = _plan(name="Gut", plan_id="gut").to_json().encode("utf-8")
    raw = {
        f"{PLANS_DIR}/gut.json": gut,
        f"{PLANS_DIR}/latin.json": '{"name": "Käse"}'.encode("latin-1"),
        f"{PLANS_DIR}/zahl.json": b'{"formatVersion": 2, "name": "x", "savedAt": {}, "settings": 5}',
        f"{PLANS_DIR}/bom.json": b"\xef\xbb\xbf" + gut,
    }
    karoo = Listen(["gut.json", "latin.json", "zahl.json", "bom.json", "fehlt.json"], raw)
    plans = karoo.list_plans()
    namen = {p.filename: (p.plan.name if p.plan else None) for p in plans}
    assert namen["gut.json"] == "Gut"
    assert namen["bom.json"] == "Gut"
    assert namen["latin.json"] is None
    assert namen["zahl.json"] is None
    assert namen["fehlt.json"] is None
    assert all(p.error for p in plans if p.plan is None)


def test_unerwartete_ausnahme_bei_einer_datei_laesst_die_liste_stehen(monkeypatch):
    """Selbst ein Fehler, den niemand vorhergesehen hat, betrifft nur diese eine Datei."""
    from karoo_plan_tool import device as geraet

    original = geraet.Plan.from_json

    def kaputt(raw):
        if '"kaputt"' in raw:
            raise RuntimeError("unvorhergesehen")
        return original(raw)

    monkeypatch.setattr(geraet.Plan, "from_json", staticmethod(kaputt))
    gut = _plan(name="Gut", plan_id="gut").to_json().encode("utf-8")
    raw = {
        f"{PLANS_DIR}/gut.json": gut,
        f"{PLANS_DIR}/schlecht.json": b'{"name": "kaputt"}',
    }
    karoo = Listen(["gut.json", "schlecht.json"], raw)
    plans = {p.filename: p for p in karoo.list_plans()}
    assert plans["gut.json"].plan is not None
    assert plans["schlecht.json"].plan is None
    assert "unvorhergesehen" in plans["schlecht.json"].error


def test_nicht_json_endungen_werden_ignoriert():
    karoo = Listen(["notiz.txt", "x.json.part"], {})
    assert karoo.list_plans() == []

