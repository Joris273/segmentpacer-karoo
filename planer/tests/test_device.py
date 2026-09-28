"""Tests der adb-Anbindung mit einem simulierten Karoo (kein Gerät nötig)."""

from pathlib import Path

import pytest

from karoo_plan_tool.device import (
    ACTIVE_FILE,
    EXPORT_ACTION,
    LOG_DIR,
    PLANS_DIR,
    UNLINKED_ID,
    Adb,
    AdbError,
)
from karoo_plan_tool.plan import Plan, Segment, Settings


class FakeKaroo(Adb):
    """Ersetzt nur ``_run``: Dateien liegen in einem Dict, Broadcasts antworten fest."""

    def __init__(self, broadcast_answer: str | None = "OK: ") -> None:
        super().__init__("adb")
        self.files: dict[str, str] = {}
        self.broadcast_answer = broadcast_answer
        self.calls: list[list[str]] = []

    def _run(self, args: list[str], timeout: int = 30) -> str:
        self.calls.append(args)
        if args[0] == "pull":
            remote, local = args[1], args[2]
            if remote not in self.files:
                raise AdbError(f"{remote}: No such file")
            Path(local).write_text(self.files[remote], encoding="utf-8")
            return ""
        if args[0] == "push":
            local, remote = args[1], args[2]
            self.files[remote] = Path(local).read_text(encoding="utf-8")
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
