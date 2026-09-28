"""Datenmodell und Dateiformat der SegmentPacer-Pläne.

Dieses Format wird von der Android-App (``data/PlanFile.kt``) und von diesem Tool gelesen
und geschrieben. **Änderungen müssen immer auf beiden Seiten erfolgen** — die Tests in
``tests/test_plan.py`` halten das Format fest.

Distanzen stehen im Plan grundsätzlich in Kilometern, unabhängig von der Anzeigeeinheit
auf dem Gerät.
"""

from __future__ import annotations

import json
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
        try:
            floor = d.get("wPrimeFloorPercent")
            return Segment(
                id=str(d.get("id") or _new_id()),
                start_km=float(d["startKm"]),
                end_km=float(d["endKm"]),
                target_watts=int(d["targetWatts"]),
                # Fehlt (Format 1) oder unsinnig -> keine Vorgabe statt einer erfundenen.
                w_prime_floor_percent=(
                    int(floor) if isinstance(floor, (int, float)) and 1 <= int(floor) <= 100 else None
                ),
            )
        except (KeyError, TypeError, ValueError) as exc:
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
        try:
            return NutritionPoint(
                id=str(d.get("id") or _new_id()),
                at_km=float(d["atKm"]),
                type=_enum_or(d.get("type"), GEL_TYPES, "NORMAL"),
            )
        except (KeyError, TypeError, ValueError) as exc:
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
        points = (
            [NutritionPoint.from_dict(p) for p in raw_points]
            if isinstance(raw_points, list)
            else []
        )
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
        segments = (
            [Segment.from_dict(s) for s in raw_segments]
            if isinstance(raw_segments, list)
            else []
        )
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
        try:
            root = json.loads(raw)
        except json.JSONDecodeError as exc:
            raise PlanFormatError(f"Datei ist kein gültiges JSON: {exc}") from exc
        if not isinstance(root, dict):
            raise PlanFormatError("Datei ist kein gültiges JSON-Objekt")

        version = root.get("formatVersion")
        if version not in SUPPORTED_VERSIONS:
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
        except (TypeError, ValueError) as exc:
            raise PlanFormatError(
                f"Einstellungen sind unvollständig oder fehlerhaft: {exc}"
            ) from exc

        return Plan(
            id=str(root.get("id") or _new_id()),
            name=name,
            saved_at_millis=int(root.get("savedAt") or int(time.time() * 1000)),
            settings=settings,
        )
