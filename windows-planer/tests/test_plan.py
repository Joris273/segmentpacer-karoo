"""Tests des Dateiformats.

Das Format teilen sich dieses Tool und die Android-App (``data/PlanFile.kt``). Die Tests
hier spiegeln bewusst ``PlanFileTest.kt`` — weicht eine Seite ab, fällt es hier auf.
"""

import json

import pytest

from karoo_plan_tool.plan import (
    FORMAT_VERSION,
    MAX_INTERVAL_MINUTES,
    Hydration,
    Nutrition,
    NutritionPoint,
    Plan,
    PlanFormatError,
    Segment,
    Settings,
)


def full_plan() -> Plan:
    return Plan(
        id="plan-1",
        name="Radmarathon Mai",
        saved_at_millis=1_700_000_000_000,
        settings=Settings(
            rolling_window_seconds=240,
            reference_metric="SMOOTHED_3S",
            distance_basis="ROUTE_DISTANCE",
            upper_tolerance_watts=15,
            lower_tolerance_watts=25,
            debounce_seconds=4,
            segments=[
                Segment(id="s1", start_km=0.0, end_km=12.5, target_watts=210),
                Segment(id="s2", start_km=12.5, end_km=30.0, target_watts=245),
            ],
            hydration=Hydration(
                enabled=True, interval_minutes=12, alert_seconds=8, sound_enabled=False
            ),
            nutrition=Nutrition(
                enabled=True,
                alert_seconds=20,
                sound_enabled=True,
                points=[
                    NutritionPoint(id="p1", at_km=10.0, type="NORMAL"),
                    NutritionPoint(id="p2", at_km=30.0, type="CAFFEINE"),
                ],
            ),
        ),
    )


def test_round_trip_ist_verlustfrei():
    restored = Plan.from_json(full_plan().to_json())
    original = full_plan()
    assert restored.id == original.id
    assert restored.name == original.name
    assert restored.saved_at_millis == original.saved_at_millis
    assert restored.settings == original.settings


def test_w_untergrenzen_ueberstehen_round_trip():
    plan = Plan(
        name="Brocken",
        settings=Settings(
            segments=[
                Segment(id="a", start_km=0.0, end_km=3.1, target_watts=260, w_prime_floor_percent=90),
                Segment(id="b", start_km=3.1, end_km=7.7, target_watts=300, w_prime_floor_percent=35),
                Segment(id="c", start_km=7.7, end_km=11.1, target_watts=320),
            ]
        ),
    )
    restored = Plan.from_json(plan.to_json())
    assert [s.w_prime_floor_percent for s in restored.settings.segments] == [90, 35, None]


def test_plan_im_alten_format_bleibt_lesbar():
    # Plaene aus v2 der App tragen formatVersion 1 und kennen keine W'-Grenzen.
    raw = json.loads(full_plan().to_json())
    raw["formatVersion"] = 1
    restored = Plan.from_json(json.dumps(raw))
    assert all(s.w_prime_floor_percent is None for s in restored.settings.segments)


def test_unsinnige_untergrenze_gilt_als_keine_vorgabe():
    raw = json.loads(full_plan().to_json())
    raw["settings"]["segments"][0]["wPrimeFloorPercent"] = 250
    assert Plan.from_json(json.dumps(raw)).settings.segments[0].w_prime_floor_percent is None


def test_boolesche_untergrenze_wird_nicht_als_1_prozent_gedeutet():
    # Audit M6: In Python ist isinstance(True, int) True — bool muss ausdrücklich abgewiesen werden.
    raw = json.loads(full_plan().to_json())
    raw["settings"]["segments"][0]["wPrimeFloorPercent"] = True
    assert Plan.from_json(json.dumps(raw)).settings.segments[0].w_prime_floor_percent is None


def test_ohne_untergrenze_steht_kein_feld_in_der_datei():
    plan = Plan(name="Ohne", settings=Settings(segments=[Segment(0.0, 5.0, 200)]))
    assert "wPrimeFloorPercent" not in plan.to_json()


def test_schnitt_ab_segmentbeginn_uebersteht_round_trip():
    # Gegenstueck zu PlanFileTest.kt der App: Ein neuer Enum-Wert muss auf beiden Seiten
    # ankommen, sonst faellt er still auf ROLLING_POWER zurueck.
    plan = full_plan()
    plan.settings.reference_metric = "SEGMENT_ROLLING"
    assert Plan.from_json(plan.to_json()).settings.reference_metric == "SEGMENT_ROLLING"


def test_leere_listen_ueberstehen_round_trip():
    plan = Plan(name="Leer", settings=Settings(segments=[], nutrition=Nutrition(points=[])))
    restored = Plan.from_json(plan.to_json())
    assert restored.settings.segments == []
    assert restored.settings.nutrition.points == []


def test_segmente_kommen_sortiert_zurueck():
    plan = Plan(
        name="Unsortiert",
        settings=Settings(
            segments=[
                Segment(id="b", start_km=20.0, end_km=30.0, target_watts=200),
                Segment(id="a", start_km=0.0, end_km=20.0, target_watts=190),
            ]
        ),
    )
    restored = Plan.from_json(plan.to_json())
    assert [s.id for s in restored.settings.segments] == ["a", "b"]


def test_defektes_json_wird_abgelehnt():
    with pytest.raises(PlanFormatError, match="JSON"):
        Plan.from_json("das ist kein json")


def test_unbekannte_formatversion_wird_abgelehnt():
    raw = json.loads(full_plan().to_json())
    raw["formatVersion"] = 99
    with pytest.raises(PlanFormatError, match="99"):
        Plan.from_json(json.dumps(raw))


def test_plan_ohne_namen_wird_abgelehnt():
    raw = json.dumps({"formatVersion": FORMAT_VERSION, "settings": {}})
    with pytest.raises(PlanFormatError, match="Namen"):
        Plan.from_json(raw)


def test_plan_ohne_einstellungen_wird_abgelehnt():
    raw = json.dumps({"formatVersion": FORMAT_VERSION, "name": "X"})
    with pytest.raises(PlanFormatError, match="Einstellungen"):
        Plan.from_json(raw)


def test_fehlende_abschnitte_fallen_auf_defaults():
    raw = json.dumps({"formatVersion": FORMAT_VERSION, "name": "Minimal", "settings": {}})
    restored = Plan.from_json(raw)
    default = Settings()
    assert restored.settings.rolling_window_seconds == default.rolling_window_seconds
    assert restored.settings.reference_metric == default.reference_metric
    assert restored.settings.hydration == Hydration()
    assert restored.settings.nutrition == Nutrition()
    # Ein fehlender Segmentabschnitt ergibt eine LEERE Liste, nicht den Beispielplan:
    # erfundene Zielwatt sehen echt aus und waeren gefaehrlich.
    assert restored.settings.segments == []


def test_unbekannter_enum_wert_faellt_auf_default():
    raw = json.loads(full_plan().to_json())
    raw["settings"]["referenceMetric"] = "QUATSCH"
    assert Plan.from_json(json.dumps(raw)).settings.reference_metric == "ROLLING_POWER"


def test_werte_ausserhalb_der_grenzen_werden_geklemmt():
    raw = json.loads(full_plan().to_json())
    raw["settings"]["hydration"]["intervalMinutes"] = 99999
    restored = Plan.from_json(json.dumps(raw))
    assert restored.settings.hydration.interval_minutes == MAX_INTERVAL_MINUTES


def test_plan_ohne_id_bekommt_eine_neue():
    raw = json.dumps({"formatVersion": FORMAT_VERSION, "name": "Ohne Id", "settings": {}})
    assert Plan.from_json(raw).id


def test_unvollstaendiges_segment_wird_abgelehnt():
    raw = json.loads(full_plan().to_json())
    del raw["settings"]["segments"][0]["targetWatts"]
    with pytest.raises(PlanFormatError, match="Segment"):
        Plan.from_json(json.dumps(raw))


def test_json_ist_utf8_lesbar():
    """Umlaute duerfen nicht als \\u-Escapes herausfallen — die App liest reines UTF-8."""
    plan = Plan(name="Höhenmeter-Träning", settings=Settings())
    assert "Höhenmeter-Träning" in plan.to_json()
