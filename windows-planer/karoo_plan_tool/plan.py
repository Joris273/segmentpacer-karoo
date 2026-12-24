"""Datenmodell und Dateiformat der SegmentPacer-Pläne.

Dieses Format wird von der Android-App (``data/PlanFile.kt``) und von diesem Tool gelesen
und geschrieben. **Änderungen müssen immer auf beiden Seiten erfolgen** — die Tests in
``tests/test_plan.py`` und ``tests/test_vertrag.py`` halten das Format fest.

Distanzen stehen im Plan grundsätzlich in Kilometern, unabhängig von der Anzeigeeinheit
auf dem Gerät.
"""

from __future__ import annotations

import json
import math
import time
import uuid
from dataclasses import dataclass, field, replace
from typing import Any

#: Version 2 brachte die W′-Untergrenze je Segment. Geschrieben wird immer 2, gelesen werden
#: beide Versionen — Pläne aus v2 der App sollen weiter laufen.
FORMAT_VERSION = 2
SUPPORTED_VERSIONS = (1, 2)

# Grenzen, identisch zu HydrationSettings.kt bzw. SettingsManager.kt
MIN_WINDOW_SECONDS = 5
MAX_WINDOW_SECONDS = 3600
MIN_INTERVAL_MINUTES = 1
MAX_INTERVAL_MINUTES = 240
MIN_ALERT_SECONDS = 3
MAX_ALERT_SECONDS = 60

#: Zielleistung außerhalb dieses Bereichs ist kein Zahlendreher mehr, sondern eine Datei,
#: die nicht zu einer Leistung passt (Audit M7). Die fachliche Obergrenze von 2000 W prüft
#: :mod:`validation` als Fehler.
MIN_WATTS_INT32 = -(2**31)
MAX_WATTS_INT32 = 2**31 - 1

REFERENCE_METRICS = ("ROLLING_POWER", "SMOOTHED_3S", "SEGMENT_ROLLING")
DISTANCE_BASES = ("RIDE_DISTANCE", "ROUTE_DISTANCE")
GEL_TYPES = ("NORMAL", "CAFFEINE")


class PlanFormatError(Exception):
    """Die Datei ist kein gültiger Plan.

    Wird bewusst geworfen, statt ein Teilergebnis zu liefern: Ein halb gelesener Plan wäre
    schlimmer als gar keiner, weil er nach echten Zielwerten aussieht.
    """


def _clamp(value: int, low: int, high: int) -> int:
    return max(low, min(high, value))


def _enum_or(raw: Any, allowed: tuple[str, ...], fallback: str) -> str:
    return raw if isinstance(raw, str) and raw in allowed else fallback


def _new_id() -> str:
    return str(uuid.uuid4())


def _endliche_zahl(raw: Any, was: str) -> float:
    """Distanz oder Kilometer: endlich, sonst wird die Datei abgelehnt (Vertragsfall)."""
    value = float(raw)
    if not math.isfinite(value):
        raise PlanFormatError(f"{was} ist keine endliche Zahl: {raw!r}")
    return value


def _ganze_leistung(raw: Any) -> int:
    """Zielleistung: ganze Zahl im 32-Bit-Bereich, sonst Ablehnung statt Umbruch."""
    if isinstance(raw, bool):
        raise PlanFormatError("Zielleistung ist keine Zahl")
    value = int(raw)
    if not MIN_WATTS_INT32 <= value <= MAX_WATTS_INT32:
        raise PlanFormatError(f"Zielleistung {value} W liegt außerhalb des gültigen Bereichs")
    return value


def _eindeutig(kennung: str, belegt: set[str]) -> str:
    """Macht eine Kennung innerhalb einer Liste eindeutig (wie in der App).

    Doppelte bekommen ``-2``, ``-3`` … — in Dateireihenfolge und gegen alle bereits
    vergebenen Kennungen geprüft.
    """
    if kennung not in belegt:
        belegt.add(kennung)
        return kennung
    k = 2
    while f"{kennung}-{k}" in belegt:
        k += 1
    neu = f"{kennung}-{k}"
    belegt.add(neu)
    return neu


@dataclass
class Segment:
    start_km: float
    end_km: float
    target_watts: int
    id: str = field(default_factory=_new_id)
    #: Untergrenze der anaeroben Reserve in Prozent, oder None ohne Vorgabe.
    w_prime_floor_percent: int | None = None

    def to_dict(self) -> dict:
        data = {
            "id": self.id,
            "startKm": self.start_km,
            "endKm": self.end_km,
            "targetWatts": self.target_watts,
        }
        # Nur schreiben, wenn gesetzt — ein Plan ohne W′-Vorgaben trägt auch keine Felder.
        if self.w_prime_floor_percent is not None:
            data["wPrimeFloorPercent"] = self.w_prime_floor_percent
        return data

    @staticmethod
    def from_dict(d: dict) -> "Segment":
        if not isinstance(d, dict):
            raise PlanFormatError("Segment ist kein Objekt")
        try:
            floor = d.get("wPrimeFloorPercent")
            return Segment(
                id=str(d.get("id") or _new_id()),
                start_km=_endliche_zahl(d["startKm"], "Segmentstart"),
                end_km=_endliche_zahl(d["endKm"], "Segmentende"),
                target_watts=_ganze_leistung(d["targetWatts"]),
                # Fehlt (Format 1), bool oder unsinnig -> keine Vorgabe statt einer erfundenen.
                w_prime_floor_percent=(
                    int(floor)
                    if isinstance(floor, (int, float))
                    and not isinstance(floor, bool)
                    and 1 <= int(floor) <= 100
                    else None
                ),
            )
        except PlanFormatError:
            raise
        except (KeyError, TypeError, ValueError, OverflowError) as exc:
            raise PlanFormatError(f"Segment unvollständig: {exc}") from exc


@dataclass
class NutritionPoint:
    at_km: float
    type: str = "NORMAL"
    id: str = field(default_factory=_new_id)

    def to_dict(self) -> dict:
        return {"id": self.id, "atKm": self.at_km, "type": self.type}

    @staticmethod
    def from_dict(d: dict) -> "NutritionPoint":
        if not isinstance(d, dict):
            raise PlanFormatError("Verpflegungspunkt ist kein Objekt")
        try:
            return NutritionPoint(
                id=str(d.get("id") or _new_id()),
                at_km=_endliche_zahl(d["atKm"], "Verpflegungskilometer"),
                type=_enum_or(d.get("type"), GEL_TYPES, "NORMAL"),
            )
        except PlanFormatError:
            raise
        except (KeyError, TypeError, ValueError, OverflowError) as exc:
            raise PlanFormatError(f"Verpflegungspunkt unvollständig: {exc}") from exc


@dataclass
class Hydration:
    enabled: bool = False
    interval_minutes: int = 15
    alert_seconds: int = 10
    sound_enabled: bool = True

    def to_dict(self) -> dict:
        return {
            "enabled": self.enabled,
            "intervalMinutes": self.interval_minutes,
            "alertSeconds": self.alert_seconds,
            "soundEnabled": self.sound_enabled,
        }

    @staticmethod
    def from_dict(d: dict | None) -> "Hydration":
        if not isinstance(d, dict):
            return Hydration()
        default = Hydration()
        return Hydration(
            enabled=bool(d.get("enabled", default.enabled)),
            interval_minutes=_clamp(
                int(d.get("intervalMinutes", default.interval_minutes)),
                MIN_INTERVAL_MINUTES,
                MAX_INTERVAL_MINUTES,
            ),
            alert_seconds=_clamp(
                int(d.get("alertSeconds", default.alert_seconds)),
                MIN_ALERT_SECONDS,
                MAX_ALERT_SECONDS,
            ),
            sound_enabled=bool(d.get("soundEnabled", default.sound_enabled)),
        )


@dataclass
class Nutrition:
    enabled: bool = False
    alert_seconds: int = 15
    sound_enabled: bool = True
    points: list[NutritionPoint] = field(default_factory=list)

    def to_dict(self) -> dict:
        return {
            "enabled": self.enabled,
            "alertSeconds": self.alert_seconds,
            "soundEnabled": self.sound_enabled,
            "points": [p.to_dict() for p in sorted(self.points, key=lambda p: p.at_km)],
        }

    @staticmethod
    def from_dict(d: dict | None) -> "Nutrition":
        if not isinstance(d, dict):
            return Nutrition()
        default = Nutrition()
        raw_points = d.get("points")
        points: list[NutritionPoint] = []
        if isinstance(raw_points, list):
            belegt: set[str] = set()
            for raw in raw_points:
                point = NutritionPoint.from_dict(raw)
                # In Dateireihenfolge vergeben, bevor sortiert wird (wie in der App).
                point.id = _eindeutig(point.id, belegt)
                points.append(point)
        return Nutrition(
            enabled=bool(d.get("enabled", default.enabled)),
            alert_seconds=_clamp(
                int(d.get("alertSeconds", default.alert_seconds)),
                MIN_ALERT_SECONDS,
                MAX_ALERT_SECONDS,
            ),
            sound_enabled=bool(d.get("soundEnabled", default.sound_enabled)),
            points=sorted(points, key=lambda p: p.at_km),
        )


@dataclass
class Settings:
    rolling_window_seconds: int = 180
    reference_metric: str = "ROLLING_POWER"
    distance_basis: str = "RIDE_DISTANCE"
    upper_tolerance_watts: int = 10
    lower_tolerance_watts: int = 10
    debounce_seconds: int = 3
    segments: list[Segment] = field(default_factory=list)
    hydration: Hydration = field(default_factory=Hydration)
    nutrition: Nutrition = field(default_factory=Nutrition)

    def to_dict(self) -> dict:
        return {
            "rollingWindowSeconds": self.rolling_window_seconds,
            "referenceMetric": self.reference_metric,
            "distanceBasis": self.distance_basis,
            "upperToleranceWatts": self.upper_tolerance_watts,
            "lowerToleranceWatts": self.lower_tolerance_watts,
            "debounceSeconds": self.debounce_seconds,
            "segments": [
                s.to_dict() for s in sorted(self.segments, key=lambda s: s.start_km)
            ],
            "hydration": self.hydration.to_dict(),
            "nutrition": self.nutrition.to_dict(),
        }

    @staticmethod
    def from_dict(d: dict) -> "Settings":
        if not isinstance(d, dict):
            raise PlanFormatError("Einstellungen fehlen")
        default = Settings()
        raw_segments = d.get("segments")
        # Fehlt der Abschnitt, ist eine leere Liste die ehrliche Antwort — ein erfundener
        # Standardplan waere gefaehrlich, weil er nach echten Zielwatt aussieht.
        segments: list[Segment] = []
        if isinstance(raw_segments, list):
            belegt: set[str] = set()
            for raw in raw_segments:
                segment = Segment.from_dict(raw)
                segment.id = _eindeutig(segment.id, belegt)
                segments.append(segment)
        return Settings(
            rolling_window_seconds=_clamp(
                int(d.get("rollingWindowSeconds", default.rolling_window_seconds)),
                MIN_WINDOW_SECONDS,
                MAX_WINDOW_SECONDS,
            ),
            reference_metric=_enum_or(
                d.get("referenceMetric"), REFERENCE_METRICS, default.reference_metric
            ),
            distance_basis=_enum_or(
                d.get("distanceBasis"), DISTANCE_BASES, default.distance_basis
            ),
            upper_tolerance_watts=max(
                0, int(d.get("upperToleranceWatts", default.upper_tolerance_watts))
            ),
            lower_tolerance_watts=max(
                0, int(d.get("lowerToleranceWatts", default.lower_tolerance_watts))
            ),
            debounce_seconds=max(
                0, int(d.get("debounceSeconds", default.debounce_seconds))
            ),
            segments=sorted(segments, key=lambda s: s.start_km),
            hydration=Hydration.from_dict(d.get("hydration")),
            nutrition=Nutrition.from_dict(d.get("nutrition")),
        )


def _gespeichert_am(raw: Any) -> int:
    """``savedAt`` in Millisekunden. Unlesbar oder fehlend heißt „jetzt“ (Format-Vertrag)."""
    if isinstance(raw, (int, float)) and not isinstance(raw, bool):
        if math.isfinite(raw) and raw > 0:
            return int(raw)
    return int(time.time() * 1000)


@dataclass
class Plan:
    name: str
    settings: Settings = field(default_factory=Settings)
    id: str = field(default_factory=_new_id)
    saved_at_millis: int = field(default_factory=lambda: int(time.time() * 1000))

    def with_timestamp_now(self) -> "Plan":
        return replace(self, saved_at_millis=int(time.time() * 1000))

    def to_json(self) -> str:
        payload = {
            "formatVersion": FORMAT_VERSION,
            "id": self.id,
            "name": self.name,
            "savedAt": self.saved_at_millis,
            "settings": self.settings.to_dict(),
        }
        return json.dumps(payload, indent=2, ensure_ascii=False)

    @staticmethod
    def from_json(raw: str) -> "Plan":
        """Liest einen Plan. Wirft ausschließlich :class:`PlanFormatError`."""
        try:
            return _plan_aus_text(raw)
        except PlanFormatError:
            raise
        except Exception as exc:  # noqa: BLE001 - jede unerwartete Form ist eine defekte Datei
            raise PlanFormatError(f"Datei ist nicht lesbar: {exc}") from exc


def _plan_aus_text(raw: str) -> Plan:
    if not isinstance(raw, str):
        raise PlanFormatError("Datei ist kein Text")
    # Ein Byte-Order-Mark am Anfang ist harmlos und wird toleriert.
    raw = raw.lstrip("\ufeff")
    try:
        root = json.loads(raw)
    except json.JSONDecodeError as exc:
        raise PlanFormatError(f"Datei ist kein gültiges JSON: {exc}") from exc
    if not isinstance(root, dict):
        raise PlanFormatError("Datei ist kein gültiges JSON-Objekt")

    version = root.get("formatVersion")
    if isinstance(version, bool) or version not in SUPPORTED_VERSIONS:
        erwartet = "/".join(str(v) for v in SUPPORTED_VERSIONS)
        raise PlanFormatError(
            f"Nicht unterstützte Formatversion {version} (erwartet {erwartet})"
        )

    name = str(root.get("name") or "").strip()
    if not name:
        raise PlanFormatError("Der Plan hat keinen Namen")

    settings_raw = root.get("settings")
    if not isinstance(settings_raw, dict):
        raise PlanFormatError("Der Plan enthält keine Einstellungen")

    try:
        settings = Settings.from_dict(settings_raw)
    except PlanFormatError:
        raise
    except (TypeError, ValueError, OverflowError) as exc:
        raise PlanFormatError(
            f"Einstellungen sind unvollständig oder fehlerhaft: {exc}"
        ) from exc

    return Plan(
        id=str(root.get("id") or _new_id()),
        name=name,
        saved_at_millis=_gespeichert_am(root.get("savedAt")),
        settings=settings,
    )
