"""Warnungen vor dem Übertragen (Audit H5) und die Regeln des Editors.

Jede Regel hat einen Test, der ohne die Regel scheitern würde.
"""

from karoo_plan_tool.plan import Hydration, Nutrition, NutritionPoint, Plan, Segment, Settings
from karoo_plan_tool.validation import (
    has_errors,
    validate,
    validate_plan,
)


def _segment(start=0.0, end=10.0, watts=200, **kw) -> Segment:
    return Segment(start_km=start, end_km=end, target_watts=watts, **kw)


def _plan(settings: Settings, name="Testplan") -> Plan:
    return Plan(name=name, settings=settings)


def _texte(issues) -> str:
    return " | ".join(i.message for i in issues)


# ---------------------------------------------------------------- Editor-Regeln


def test_leerer_neuer_plan_ist_im_editor_ruhig():
    assert validate(Settings()) == []


def test_editor_zeigt_keine_send_warnungen_fuer_leeren_plan():
    # Ein neuer leerer Plan darf nicht schon beim Öffnen mit Warnungen zugeschüttet werden.
    assert validate(Settings()) == []


def test_zielwatt_ueber_2000_ist_ein_fehler():
    issues = validate(Settings(segments=[_segment(watts=2500)]))
    assert has_errors(issues)
    assert "2500" in _texte(issues)


def test_zielwatt_genau_2000_ist_kein_fehler():
    assert not has_errors(validate(Settings(segments=[_segment(watts=2000)])))


def test_zielwatt_ueber_600_ist_ein_hinweis():
    issues = validate(Settings(segments=[_segment(watts=650)]))
    assert not has_errors(issues)
    assert any("ungewöhnlich" in i.message for i in issues)


def test_zielwatt_zwischen_1_und_49_ist_ein_tippfehler_hinweis():
    issues = validate(Settings(segments=[_segment(watts=20)]))
    assert not has_errors(issues)
    assert any("Tippfehler" in i.message for i in issues)


def test_zielwatt_null_ist_kein_hinweis():
    assert validate(Settings(segments=[_segment(watts=0)])) == []


def test_planende_ueber_500_km_ist_ein_hinweis():
    issues = validate(Settings(segments=[_segment(0, 5000)]))
    assert any("500 km" in i.message for i in issues)


def test_gel_bei_km_null_ist_ein_hinweis():
    settings = Settings(
        segments=[_segment()],
        nutrition=Nutrition(enabled=True, points=[NutritionPoint(at_km=0.0)]),
    )
    issues = validate(settings)
    assert any("km 0" in i.message and "überspringt" in i.message for i in issues)


def test_gel_hinter_dem_ende_ist_ein_hinweis():
    settings = Settings(
        segments=[_segment(0, 10)],
        nutrition=Nutrition(enabled=True, points=[NutritionPoint(at_km=12.0)]),
    )
    issues = validate(settings)
    assert any("hinter dem Ende" in i.message for i in issues)


def test_gel_angelegt_aber_verpflegung_aus_ist_ein_hinweis():
    settings = Settings(
        segments=[_segment()],
        nutrition=Nutrition(enabled=False, points=[NutritionPoint(at_km=5.0)]),
    )
    issues = validate(settings)
    assert any("ausgeschaltet" in i.message for i in issues)


def test_meldung_unter_5_sekunden_bei_trinken_ist_ein_hinweis():
    settings = Settings(
        segments=[_segment()],
        hydration=Hydration(enabled=True, alert_seconds=3),
    )
    assert any("3 s" in i.message for i in validate_plan(_plan(settings)))


def test_meldung_unter_5_sekunden_bei_gel_ist_ein_hinweis():
    settings = Settings(
        segments=[_segment()],
        nutrition=Nutrition(enabled=True, alert_seconds=4, points=[NutritionPoint(at_km=5.0)]),
    )
    assert any("4 s" in i.message for i in validate(settings))


# ------------------------------------------------- Rennbereitschaft (validate_plan)


def test_plan_ohne_segmente_ist_vor_dem_senden_ein_hinweis():
    issues = validate_plan(_plan(Settings()))
    assert not has_errors(issues)
    assert any("keine Segmente" in i.message for i in issues)


def test_plan_beginnt_spaeter_als_km_null_ist_ein_hinweis():
    issues = validate_plan(_plan(Settings(segments=[_segment(start=5.0, end=10.0)])))
    assert any("beginnt bei 5 km" in i.message for i in issues)


def test_plan_beginnt_bei_km_null_innerhalb_der_toleranz_ist_still():
    # 5 m Toleranz wie in der App.
    issues = validate_plan(_plan(Settings(segments=[_segment(start=0.004, end=10.0)])))
    assert not any("beginnt" in i.message for i in issues)


def test_verpflegung_an_ohne_gels_ist_vor_dem_senden_ein_hinweis():
    settings = Settings(segments=[_segment()], nutrition=Nutrition(enabled=True))
    issues = validate_plan(_plan(settings))
    assert any("keine Gel-Punkte" in i.message for i in issues)


def test_saubere_plan_hat_keine_warnungen():
    settings = Settings(
        segments=[_segment(0, 10, 200), _segment(10, 20, 210)],
        nutrition=Nutrition(enabled=True, points=[NutritionPoint(at_km=5.0)]),
        hydration=Hydration(enabled=True, alert_seconds=10),
    )
    assert validate_plan(_plan(settings)) == []


def test_fehlender_name_bleibt_fehler():
    issues = validate_plan(_plan(Settings(segments=[_segment()]), name="   "))
    assert has_errors(issues)
