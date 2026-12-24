"""Tests der adb-Anbindung mit einem simulierten Karoo (kein Gerät nötig)."""

from pathlib import Path

import hashlib
import shlex

import pytest

from karoo_plan_tool.device import (
    ACTIVE_FILE,
    ACTIVATE_ACTION,
    EXPORT_ACTION,
    EXPORT_PROFILE_ACTION,
    LOG_DIR,
    PLANS_DIR,
    PROFILE_FILE,
    SET_PROFILE_ACTION,
    UNLINKED_ID,
    Adb,
    AdbError,
)
from karoo_plan_tool.plan import Plan, Segment, Settings
from karoo_plan_tool.profil import Profil


class FakeKaroo(Adb):
    """Ersetzt nur ``_run``: Dateien liegen in einem Dict, Broadcasts antworten fest.

    ``sha256sum=False`` simuliert ein Gerät ohne ``sha256sum``; ``corrupt=True`` verfälscht
    jede hochgeladene Zwischendatei (Übertragungsfehler).
    """

    def __init__(
        self,
        broadcast_answer: str | None = "OK: ",
        sha256sum: bool = True,
        corrupt: bool = False,
    ) -> None:
        super().__init__("adb")
        self.files: dict[str, str] = {}
        self.broadcast_answer = broadcast_answer
        self.has_sha256sum = sha256sum
        self.corrupt = corrupt
        self.calls: list[list[str]] = []

    def _run(self, args: list[str], timeout: int = 30) -> str:
        self.calls.append(args)
        if args[0] == "pull":
            remote, local = args[1], args[2]
            if remote not in self.files:
                raise AdbError(f"{remote}: No such file")
            # Bytes, nicht Text: Windows würde sonst Zeilenenden umschreiben.
            Path(local).write_bytes(self.files[remote].encode("utf-8"))
            return ""
        if args[0] == "push":
            local, remote = args[1], args[2]
            text = Path(local).read_bytes().decode("utf-8")
            if self.corrupt and remote.endswith(".part"):
                text += "x"
            self.files[remote] = text
            return ""
        if args[:1] == ["shell"] and args[1].startswith("sha256sum "):
            if not self.has_sha256sum:
                raise AdbError("/system/bin/sh: sha256sum: not found")
            path = shlex.split(args[1])[1]
            if path not in self.files:
                raise AdbError(f"sha256sum: {path}: No such file")
            digest = hashlib.sha256(self.files[path].encode("utf-8")).hexdigest()
            return f"{digest}  {path}\n"
        if args[:1] == ["shell"] and args[1].startswith("mv -f "):
            old, new = shlex.split(args[1])[2:4]
            if old not in self.files:
                raise AdbError(f"mv: {old}: No such file")
            self.files[new] = self.files.pop(old)
            return ""
        if args[:1] == ["shell"] and args[1].startswith("rm -f "):
            for path in shlex.split(args[1])[2:]:
                self.files.pop(path, None)
            return ""
        if args[:3] == ["shell", "am", "broadcast"]:
            if self.broadcast_answer is None:
                return "Broadcast completed: result=0"
            return f'Broadcast completed: result=0, data="{self.broadcast_answer}"'
        return ""


def _plan(plan_id: str = "p1", name: str = "Radmarathon") -> Plan:
    return Plan(
        name=name,
        id=plan_id,
        settings=Settings(segments=[Segment(start_km=0.0, end_km=12.35, target_watts=215)]),
    )


def test_aktiver_stand_eines_plans():
    karoo = FakeKaroo(broadcast_answer="OK: p1")
    karoo.files[ACTIVE_FILE] = _plan().to_json()

    state = karoo.export_active()

    assert state.linked_id == "p1"
    assert state.plan.name == "Radmarathon"
    assert state.plan.settings.segments[0].end_km == 12.35
    assert any(EXPORT_ACTION in call for call in karoo.calls)


def test_aktiver_stand_ohne_plan():
    karoo = FakeKaroo(broadcast_answer="OK: ")
    karoo.files[ACTIVE_FILE] = _plan(plan_id=UNLINKED_ID, name="Aktueller Stand").to_json()

    state = karoo.export_active()

    assert state.linked_id is None
    assert state.plan.id == UNLINKED_ID


def test_alte_app_ohne_export_meldet_klaren_fehler():
    # Eine App-Version ohne EXPORT_ACTIVE antwortet gar nicht.
    karoo = FakeKaroo(broadcast_answer=None)
    with pytest.raises(AdbError, match="nicht geantwortet"):
        karoo.export_active()


def test_fehlerantwort_wird_weitergereicht():
    karoo = FakeKaroo(broadcast_answer="FEHLER: kaputt")
    with pytest.raises(AdbError, match="kaputt"):
        karoo.export_active()


def test_umbenennen_behaelt_id_und_datei():
    karoo = FakeKaroo()
    # Absichtlich ein Dateiname, der NICHT aus der Id gebildet ist: Er muss trotzdem
    # erhalten bleiben, sonst entstuende eine zweite Datei.
    remote = f"{PLANS_DIR}/alt-name.json"
    karoo.files[remote] = _plan().to_json()

    renamed = karoo.rename_plan("alt-name.json", "  Ötztaler 2027 ")

    assert renamed.id == "p1"
    assert renamed.name == "Ötztaler 2027"
    assert list(karoo.files) == [remote]
    assert Plan.from_json(karoo.files[remote]).name == "Ötztaler 2027"


def test_umbenennen_verweigert_fremde_pfade():
    karoo = FakeKaroo()
    with pytest.raises(AdbError):
        karoo.rename_plan("../evil.json", "x")


def test_fahrtprotokoll_wird_zusammengesetzt():
    # Die aeltere Datei gehoert nach vorn, damit sich das Protokoll durchgehend liest.
    karoo = FakeKaroo()
    karoo.files[f"{LOG_DIR}/pacing.1.log"] = "alte Zeile\n"
    karoo.files[f"{LOG_DIR}/pacing.log"] = "neue Zeile\n"
    assert karoo.fetch_log() == "alte Zeile\nneue Zeile\n"


def test_fahrtprotokoll_auch_mit_nur_einer_datei():
    karoo = FakeKaroo()
    karoo.files[f"{LOG_DIR}/pacing.log"] = "nur eine\n"
    assert karoo.fetch_log() == "nur eine\n"


def test_fehlendes_fahrtprotokoll_meldet_sich_verstaendlich():
    with pytest.raises(AdbError, match="noch kein Protokoll"):
        FakeKaroo().fetch_log()


def test_push_ohne_dateiname_nutzt_die_id():
    karoo = FakeKaroo()
    assert karoo.push_plan(_plan(plan_id="abc-1")) == "abc-1.json"
    assert f"{PLANS_DIR}/abc-1.json" in karoo.files


def test_dateinamen_mit_leerzeichen_und_klammern_werden_sicher_gequotet():
    karoo = FakeKaroo()
    name = "Berg Tour (2026).json"
    remote = f"{PLANS_DIR}/{name}"
    karoo.files[remote] = _plan().to_json()

    karoo.delete_plan(name)
    shell_calls = [c[1] for c in karoo.calls if c[0] == "shell" and c[1].startswith("rm -f")]
    assert len(shell_calls) == 1
    assert f"'{remote}'" in shell_calls[0]


def test_activate_plan_quotet_plan_id_fuer_android_shell():
    karoo = FakeKaroo(broadcast_answer="OK: Test")
    karoo.activate_plan("id mit leerzeichen;rm")
    broadcast = next(c for c in karoo.calls if c[:3] == ["shell", "am", "broadcast"])
    assert "'id mit leerzeichen;rm'" in broadcast


def test_steuerzeichen_und_backslash_im_dateinamen_werden_abgelehnt():
    karoo = FakeKaroo()
    for bad in ("a\\b.json", "bad\nname.json", ""):
        with pytest.raises(AdbError):
            karoo.delete_plan(bad)


def test_diagnoseprotokoll_wird_zusammengesetzt_und_fehlend_gemeldet():
    karoo = FakeKaroo()
    with pytest.raises(AdbError, match="Diagnoseprotokoll"):
        karoo.fetch_trace_log()

    karoo.files[f"{LOG_DIR}/diagnostics.1.log"] = "alt\n"
    karoo.files[f"{LOG_DIR}/diagnostics.log"] = "neu\n"
    assert karoo.fetch_trace_log() == "alt\nneu\n"


# ------------------------------------------------------------ Profil


def _aktionen(karoo: FakeKaroo) -> list[str]:
    return [shlex.split(" ".join(call))[6] for call in karoo.calls if call[:3] == ["shell", "am", "broadcast"]]


def test_profil_wird_vollstaendig_abgelegt_und_dann_uebernommen():
    karoo = FakeKaroo(broadcast_answer="OK: Profil übernommen")
    profil = Profil(cp=250, gewicht=72.5, flaschen=2, flasche_kh=60)
    karoo.push_profile(profil)

    assert Profil.from_json(karoo.files[PROFILE_FILE]) == profil
    assert not any(name.endswith(".part") for name in karoo.files)
    assert _aktionen(karoo) == [SET_PROFILE_ACTION]
    # Erst die geprüfte Datei an ihrem Platz, dann der Auftrag an die App.
    befehle = [" ".join(call) for call in karoo.calls]
    assert befehle.index(next(b for b in befehle if "mv -f" in b)) < len(befehle) - 1


def test_beschaedigte_uebertragung_wird_nie_uebernommen():
    karoo = FakeKaroo(corrupt=True)
    with pytest.raises(AdbError, match="Prüfsumme"):
        karoo.push_profile(Profil(cp=250))
    assert _aktionen(karoo) == []
    assert PROFILE_FILE not in karoo.files


def test_profil_lesen_schreibt_die_app_erst_ihren_stand():
    karoo = FakeKaroo(broadcast_answer="OK: Profil geschrieben")
    karoo.files[PROFILE_FILE] = Profil(cp=250).to_json()
    assert karoo.export_profile() == Profil(cp=250)
    assert _aktionen(karoo) == [EXPORT_PROFILE_ACTION]


@pytest.mark.parametrize("aufruf", [lambda k: k.push_profile(Profil()), lambda k: k.export_profile()])
def test_alte_app_antwortet_nicht_auf_profil(aufruf):
    with pytest.raises(AdbError, match="ab Version 2.0"):
        aufruf(FakeKaroo(broadcast_answer=None))


def test_ablehnung_der_app_und_kaputte_datei_werden_gemeldet():
    with pytest.raises(AdbError, match="CP muss zwischen"):
        FakeKaroo(broadcast_answer="FEHLER: CP muss zwischen 50 und 600 liegen").push_profile(Profil())
    karoo = FakeKaroo()
    karoo.files[PROFILE_FILE] = "{"
    with pytest.raises(AdbError, match="nicht lesbar"):
        karoo.export_profile()


def test_umbenennen_laesst_den_modus_in_ruhe():
    karoo = FakeKaroo(broadcast_answer="OK: Neu")
    karoo.activate_plan("p1", modus_behalten=True)
    karoo.activate_plan("p1")
    erster, zweiter = (shlex.split(" ".join(call)) for call in karoo.calls)
    assert erster[6] == ACTIVATE_ACTION
    assert erster[7:] == ["--es", "planId", "p1", "--ez", "keepMode", "true"]
    assert zweiter[7:] == ["--es", "planId", "p1"]
