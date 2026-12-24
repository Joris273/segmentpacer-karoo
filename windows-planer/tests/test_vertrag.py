"""Vertragstests: der Planer gegen ``..\\planformat`` (gemeinsam mit der Karoo-App).

Die Fälle stehen in ``vertragsfaelle.json``. Aus jeder ``eingabe`` (oder ``eingabeText``)
muss genau ``erwartet`` entstehen; ist ``erwartet`` null, muss die Datei abgelehnt werden.
Die Datei wird hier direkt gelesen, nicht kopiert, damit Änderungen am Vertrag sofort
auffallen.
"""

import json
from pathlib import Path

import pytest

from karoo_plan_tool.plan import Plan, PlanFormatError
from karoo_plan_tool.validation import validate_plan

PLANFORMAT = Path(__file__).resolve().parents[2] / "planformat"
FAELLE = json.loads((PLANFORMAT / "vertragsfaelle.json").read_text(encoding="utf-8"))["faelle"]


def _text_des_falls(fall: dict) -> str:
    if "eingabeText" in fall:
        return fall["eingabeText"]
    return json.dumps(fall["eingabe"], ensure_ascii=False)


@pytest.mark.parametrize("fall", FAELLE, ids=[f["name"] for f in FAELLE])
def test_vertragsfall(fall):
    if fall["erwartet"] is None:
        with pytest.raises(PlanFormatError):
            Plan.from_json(_text_des_falls(fall))
        return
    plan = Plan.from_json(_text_des_falls(fall))
    assert json.loads(plan.to_json()) == fall["erwartet"]


def test_beispielplan_ist_lesbar_ohne_fehler_und_ohne_warnungen():
    plan = Plan.from_json((PLANFORMAT / "Beispielplan.json").read_text(encoding="utf-8"))
    assert validate_plan(plan) == []


def test_erwartete_ausgaben_entsprechen_dem_schema():
    jsonschema = pytest.importorskip("jsonschema")
    schema = json.loads((PLANFORMAT / "plan.schema.json").read_text(encoding="utf-8"))
    for fall in FAELLE:
        if fall["erwartet"] is None:
            continue
        jsonschema.validate(fall["erwartet"], schema)
    beispiel = json.loads((PLANFORMAT / "Beispielplan.json").read_text(encoding="utf-8"))
    jsonschema.validate(beispiel, schema)
    jsonschema.validate(json.loads(Plan.from_json(json.dumps(beispiel)).to_json()), schema)
