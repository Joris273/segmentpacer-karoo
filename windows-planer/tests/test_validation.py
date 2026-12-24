"""Tests der Planprüfung — spiegelt ``SegmentValidatorTest.kt`` der App."""

from karoo_plan_tool.plan import Nutrition, NutritionPoint, Plan, Segment, Settings
from karoo_plan_tool.validation import has_errors, validate, validate_plan


def test_lueckenloser_plan_ist_sauber():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200),
            Segment(start_km=10.0, end_km=25.0, target_watts=220),
        ]
    )
    assert validate(settings) == []


def test_ueberlappung_ist_ein_fehler():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=20.0, target_watts=200),
            Segment(start_km=10.0, end_km=30.0, target_watts=220),
        ]
    )
    issues = validate(settings)
    assert has_errors(issues)
    assert "Überlappung" in issues[0].message


def test_luecke_ist_nur_ein_hinweis():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200),
            Segment(start_km=20.0, end_km=30.0, target_watts=220),
        ]
    )
    issues = validate(settings)
    # Eine Luecke kann gewollt sein — dort gilt dann schlicht keine Vorgabe.
    assert not has_errors(issues)
    assert "Lücke" in issues[0].message


def test_gueltige_w_untergrenze_ist_kein_befund():
    settings = Settings(
        segments=[Segment(start_km=0.0, end_km=10.0, target_watts=200, w_prime_floor_percent=35)]
    )
    assert validate(settings) == []


def test_w_untergrenze_ausserhalb_des_bereichs_ist_ein_fehler():
    settings = Settings(
        segments=[Segment(start_km=0.0, end_km=10.0, target_watts=200, w_prime_floor_percent=0)]
    )
    issues = validate(settings)
    assert has_errors(issues)
    assert "W′-Untergrenze" in issues[0].message


def test_umgedrehtes_segment_ist_ein_fehler():
    settings = Settings(segments=[Segment(start_km=10.0, end_km=5.0, target_watts=200)])
    assert has_errors(validate(settings))


def test_negative_distanz_ist_ein_fehler():
    settings = Settings(segments=[Segment(start_km=-1.0, end_km=5.0, target_watts=200)])
    assert has_errors(validate(settings))


def test_doppelter_verpflegungspunkt_ist_ein_fehler():
    settings = Settings(
        nutrition=Nutrition(
            points=[NutritionPoint(at_km=10.0), NutritionPoint(at_km=10.004)]
        )
    )
    issues = validate(settings)
    assert has_errors(issues)
    assert "Verpflegungspunkte" in issues[0].message


def test_dicht_beieinander_aber_unterscheidbar_ist_erlaubt():
    settings = Settings(
        nutrition=Nutrition(
            points=[NutritionPoint(at_km=10.0), NutritionPoint(at_km=10.05)]
        )
    )
    assert not has_errors(validate(settings))


def test_plan_ohne_namen_ist_ein_fehler():
    assert has_errors(validate_plan(Plan(name="   ", settings=Settings())))


def test_leerer_plan_ist_sauber():
    assert validate(Settings()) == []


# Die Toleranz muss identisch zu SegmentValidatorTest.kt der App sein.


def test_3m_abweichung_ist_rundungsrauschen():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200),
            Segment(start_km=10.003, end_km=20.0, target_watts=220),
        ]
    )
    assert validate(settings) == []


def test_3m_ueberlappung_ist_rundungsrauschen():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200),
            Segment(start_km=9.997, end_km=20.0, target_watts=220),
        ]
    )
    assert validate(settings) == []


def test_10m_luecke_wird_gemeldet():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200),
            Segment(start_km=10.01, end_km=20.0, target_watts=220),
        ]
    )
    issues = validate(settings)
    assert len(issues) == 1 and "Lücke" in issues[0].message


def test_20m_ueberlappung_wird_weiterhin_gemeldet():
    settings = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200),
            Segment(start_km=9.98, end_km=20.0, target_watts=220),
        ]
    )
    assert has_errors(validate(settings))


def test_sehr_kurzes_segment_ist_eine_warnung():
    settings = Settings(segments=[Segment(start_km=0.0, end_km=0.03, target_watts=350)])
    issues = validate(settings)
    assert not has_errors(issues)
    assert len(issues) == 1
    assert issues[0].category == "pacing"
    assert "kurzes Segment" in issues[0].message


def test_kategorien_trennen_pacing_und_verpflegung():
    settings = Settings(
        segments=[Segment(start_km=0.0, end_km=10.0, target_watts=200)],
        # Verpflegung eingeschaltet, damit nur der Fehler selbst geprüft wird (die Warnung
        # „Gel-Punkte angelegt, Verpflegung aus“ hat eigene Tests).
        nutrition=Nutrition(enabled=True, points=[NutritionPoint(at_km=-1.0)]),
    )
    issues = validate(settings)
    assert len(issues) == 1
    assert issues[0].category == "nutrition"
