"""Defekte Plandateien: ``Plan.from_json`` wirft ausschließlich ``PlanFormatError`` (Audit H4/M4/M7)."""

import json
import time

import pytest

from karoo_plan_tool.plan import Plan, PlanFormatError


def _plan_mit(settings: dict, **extra) -> str:
    payload = {"formatVersion": 2, "id": "x", "name": "Test", "savedAt": 5, "settings": settings}
    payload.update(extra)
    return json.dumps(payload)


DEFEKTE = [
    ("liste", "[1, 2]"),
    ("zahl", "42"),
    ("leer", ""),
    ("segment_als_zahl", _plan_mit({"segments": [1]})),
    ("segment_null", _plan_mit({"segments": [None]})),
    ("endlos_start", _plan_mit({"segments": [{"startKm": "Infinity", "endKm": 1, "targetWatts": 1}]})),
    ("nan_ende", _plan_mit({"segments": [{"startKm": 0, "endKm": "NaN", "targetWatts": 1}]})),
    ("watt_zu_gross", _plan_mit({"segments": [{"startKm": 0, "endKm": 1, "targetWatts": 99999999999}]})),
    ("watt_inf", _plan_mit({"segments": [{"startKm": 0, "endKm": 1, "targetWatts": "Infinity"}]})),
    ("watt_text", _plan_mit({"segments": [{"startKm": 0, "endKm": 1, "targetWatts": "viel"}]})),
    ("watt_bool", _plan_mit({"segments": [{"startKm": 0, "endKm": 1, "targetWatts": True}]})),
    ("gel_als_zahl", _plan_mit({"nutrition": {"enabled": True, "points": [7]}})),
    ("gel_km_inf", _plan_mit({"nutrition": {"enabled": True, "points": [{"atKm": "Infinity"}]}})),
    ("fenster_inf", _plan_mit({"rollingWindowSeconds": "Infinity"})),
    ("toleranz_text", _plan_mit({"upperToleranceWatts": "zehn"})),
    ("hydration_inf", _plan_mit({"hydration": {"enabled": True, "intervalMinutes": "Infinity"}})),
    # Zu tiefe Verschachtelung: json.loads wirft RecursionError, die muss trotzdem PlanFormatError werden.
    ("zu_tief", "[" * 100_000 + "]" * 100_000),
]


@pytest.mark.parametrize("name,raw", DEFEKTE, ids=[d[0] for d in DEFEKTE])
def test_defekte_datei_wirft_nur_planformat_fehler(name, raw):
    with pytest.raises(PlanFormatError):
        Plan.from_json(raw)


def test_byte_order_mark_wird_toleriert():
    raw = "\ufeff" + _plan_mit({"segments": []})
    assert Plan.from_json(raw).name == "Test"


def test_savedAt_als_text_heisst_jetzt():
    # Vertrag: unlesbares savedAt = jetzt (vorher wurde die ganze Datei abgelehnt).
    vorher = int(time.time() * 1000)
    plan = Plan.from_json(_plan_mit({}, savedAt="gestern"))
    assert plan.saved_at_millis >= vorher


def test_savedAt_fehlt_heisst_jetzt():
    vorher = int(time.time() * 1000)
    raw = json.dumps({"formatVersion": 2, "id": "x", "name": "Test", "settings": {}})
    assert Plan.from_json(raw).saved_at_millis >= vorher


def test_zielwatt_an_der_32_bit_grenze_wird_noch_gelesen():
    raw = _plan_mit({"segments": [{"startKm": 0, "endKm": 1, "targetWatts": 2**31 - 1}]})
    assert Plan.from_json(raw).settings.segments[0].target_watts == 2**31 - 1


def test_zielwatt_ueber_2000_wird_gelesen_aber_als_fehler_gemeldet():
    # Die fachliche Grenze 2000 W prüft validation.py; das Format lehnt nur Überläufe ab.
    from karoo_plan_tool.validation import has_errors, validate_plan

    plan = Plan.from_json(_plan_mit({"segments": [{"startKm": 0, "endKm": 1, "targetWatts": 2500}]}))
    assert has_errors(validate_plan(plan))
