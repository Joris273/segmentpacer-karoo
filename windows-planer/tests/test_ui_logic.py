"""Tests der oberflächenunabhängigen Hilfslogik."""

from karoo_plan_tool.plan import Segment
from karoo_plan_tool.ui_logic import (
    format_km,
    layout_bar,
    parse_int,
    parse_km,
    resolve_edited,
    tick_step,
    watts_color,
)


def test_format_km_mit_komma_und_ohne_nullen():
    assert format_km(12.35) == "12,35"
    assert format_km(10.0) == "10"
    assert format_km(0.0) == "0"
    assert format_km(12.3456) == "12,346"


def test_parse_km_akzeptiert_komma_und_punkt():
    assert parse_km("12,5") == 12.5
    assert parse_km(" 7.25 ") == 7.25
    assert parse_km("abc") is None
    assert parse_km("") is None
    assert parse_km("nan") is None
    assert parse_km("inf") is None


def test_parse_int():
    assert parse_int(" 220 ") == 220
    assert parse_int("22,0") is None


def test_unveraendertes_feld_behaelt_den_genauen_wert():
    # Anzeige rundet auf drei Stellen; das bloße Bestätigen darf nichts verschieben.
    original = 12.3456
    shown = format_km(original)
    assert resolve_edited(original, shown, shown) == original
    assert resolve_edited(original, shown, f" {shown} ") == original


def test_geaendertes_feld_wird_neu_gelesen():
    assert resolve_edited(12.35, "12,35", "15,5") == 15.5
    assert resolve_edited(12.35, "12,35", "x") is None
    assert resolve_edited(None, "7", "7") == 7.0


def test_watts_farbe_von_leicht_nach_hart():
    assert watts_color(150, 150, 300) == "#00C853"
    assert watts_color(300, 150, 300) == "#E53935"
    # Gleiche Watt überall: neutrale Mitte statt Division durch null.
    assert watts_color(200, 200, 200) == "#FFD600"


def test_tick_step_bleibt_lesbar():
    assert tick_step(100, 800) == 10  # 10 km = 80 px
    assert tick_step(12, 800) == 1
    assert tick_step(0, 800) == 1


def test_balken_markiert_luecke_und_ueberlappung():
    segments = [
        Segment(0.0, 10.0, 200),
        Segment(12.0, 20.0, 220),  # Lücke 10–12
        Segment(19.0, 30.0, 240),  # Überlappung 19–20
    ]
    blocks, marks, scale = layout_bar(segments, width=300)
    assert scale == 30.0
    assert [round(b.x1) for b in blocks] == [100, 200, 300]
    assert [(m.kind, m.start_km, m.end_km) for m in marks] == [
        ("gap", 10.0, 12.0),
        ("overlap", 19.0, 20.0),
    ]


def test_balken_toleranz_wie_die_pruefung():
    # 3 m sind Rundungsrauschen — weder in der Prüfung noch im Balken ein Befund.
    _, marks, _ = layout_bar([Segment(0.0, 10.0, 200), Segment(10.003, 20.0, 220)], 300)
    assert marks == []


def test_leerer_balken():
    assert layout_bar([], 300) == ([], [], 0.0)
