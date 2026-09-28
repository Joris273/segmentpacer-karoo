"""Reine Hilfslogik der Oberfläche — ohne tkinter, damit sie testbar bleibt."""

from __future__ import annotations

import math
from dataclasses import dataclass

from .plan import Segment
from .validation import EPSILON_KM

# Leistung → Farbe: leicht (grün) über gelb und orange bis hart (rot).
_WATT_STOPS = (
    (0.0, (0x00, 0xC8, 0x53)),
    (0.5, (0xFF, 0xD6, 0x00)),
    (0.75, (0xFF, 0x6D, 0x00)),
    (1.0, (0xE5, 0x39, 0x35)),
)

_TICK_STEPS = (0.5, 1, 2, 5, 10, 20, 25, 50, 100, 200, 500)


def format_km(value: float) -> str:
    """Kilometer mit Komma und höchstens drei Nachkommastellen: ``12,35``."""
    text = f"{value:.3f}".rstrip("0").rstrip(".")
    if text in ("-0", ""):
        text = "0"
    return text.replace(".", ",")


def parse_km(text: str | None) -> float | None:
    """Liest Komma und Punkt; ``None`` statt eines erfundenen Defaults."""
    if text is None:
        return None
    cleaned = text.strip().replace(",", ".")
    if not cleaned:
        return None
    try:
        value = float(cleaned)
    except ValueError:
        return None
    return value if math.isfinite(value) else None


def parse_int(text: str | None) -> int | None:
    if text is None:
        return None
    try:
        return int(text.strip())
    except ValueError:
        return None


def resolve_edited(original: float | None, shown: str, entered: str) -> float | None:
    """Verlustfreies Bearbeiten — Gegenstück zu ``DistanceParser.resolveEdited`` der App.

    Angezeigt wird gerundet. Bleibt das Feld unverändert, gilt der Originalwert in voller
    Genauigkeit; sonst würde schon das bloße Öffnen und Bestätigen eine Segmentgrenze
    verschieben.
    """
    if original is not None and entered.strip() == shown.strip():
        return original
    return parse_km(entered)


def watts_color(watts: int, low: int, high: int) -> str:
    """Farbe eines Segments relativ zur Spanne des Plans."""
    t = 0.5 if high - low < 1 else (watts - low) / (high - low)
    t = max(0.0, min(1.0, t))
    for (t0, c0), (t1, c1) in zip(_WATT_STOPS, _WATT_STOPS[1:]):
        if t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            rgb = tuple(round(a + (b - a) * f) for a, b in zip(c0, c1))
            return "#{:02X}{:02X}{:02X}".format(*rgb)
    return "#{:02X}{:02X}{:02X}".format(*_WATT_STOPS[-1][1])


def tick_step(span_km: float, width_px: float, min_px: float = 64.0) -> float:
    """Kleinster „runder" Abstand der Achsbeschriftung, der noch lesbar ist."""
    if span_km <= 0 or width_px <= 0:
        return 1.0
    for step in _TICK_STEPS:
        if step / span_km * width_px >= min_px:
            return float(step)
    return float(_TICK_STEPS[-1])


@dataclass(frozen=True)
class BarBlock:
    segment: Segment
    x0: float
    x1: float


@dataclass(frozen=True)
class BarMark:
    kind: str  # "gap" oder "overlap"
    start_km: float
    end_km: float
    x0: float
    x1: float


def layout_bar(
    segments: list[Segment], width: float, scale_km: float | None = None
) -> tuple[list[BarBlock], list[BarMark], float]:
    """Geometrie des Streckenprofils.

    Lücken und Überlappungen werden mit derselben Toleranz erkannt wie in der Prüfung
    (``validation.EPSILON_KM``) — der Balken soll nichts anderes zeigen, als beim
    Übertragen beanstandet wird.
    """
    ordered = sorted(segments, key=lambda s: s.start_km)
    if not ordered:
        return [], [], scale_km or 0.0
    scale = scale_km or max(s.end_km for s in ordered)
    if scale <= 0:
        scale = 1.0

    def px(km: float) -> float:
        return max(0.0, min(width, width * km / scale))

    blocks = [BarBlock(s, px(s.start_km), px(s.end_km)) for s in ordered]
    marks: list[BarMark] = []
    for first, second in zip(ordered, ordered[1:]):
        if second.start_km < first.end_km - EPSILON_KM:
            end = min(first.end_km, second.end_km)
            marks.append(BarMark("overlap", second.start_km, end, px(second.start_km), px(end)))
        elif second.start_km > first.end_km + EPSILON_KM:
            marks.append(
                BarMark("gap", first.end_km, second.start_km, px(first.end_km), px(second.start_km))
            )
    return blocks, marks, scale
