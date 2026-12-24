"""Planprüfung — spiegelt ``pacing/SegmentValidator.kt`` der App.

Bewusst dieselben Regeln wie am Gerät: Was das Tool durchlässt, darf am Karoo nicht
plötzlich beanstandet werden, und umgekehrt.

Zwei Stufen:

* :func:`validate` — Regeln für Werte, die im Editor ständig angezeigt werden.
* :func:`validate_plan` — zusätzlich die Warnungen vor dem Übertragen (Rennbereitschaft).
  Dinge wie „keine Segmente“ gelten nur dort, sonst wäre ein neuer, leerer Plan schon
  beim Öffnen voller Warnungen.
"""

from __future__ import annotations

from dataclasses import dataclass

from .plan import Plan, Settings

#: Toleranz gegen reines Rundungsrauschen in km (5 m). Muss mit
#: ``SegmentValidator.EPSILON_KM`` der App übereinstimmen — beide Seiten sollen dasselbe
#: beanstanden. Bewusst nicht größer: echte Überlappungen sollen weiterhin auffallen.
EPSILON_KM = 0.005
EPSILON = EPSILON_KM

#: Zwei Verpflegungspunkte innerhalb von 10 m gelten als derselbe (wie in der App).
DUPLICATE_EPSILON_KM = 0.01

#: Empfohlene Mindestlänge eines Segments (50 m, wie in SegmentValidator.kt).
MIN_RECOMMENDED_SEGMENT_KM = 0.05

#: Obergrenze der Zielleistung. Muss zur App passen (``SegmentValidator`` dort).
MAX_TARGET_WATTS = 2000
#: Ab dieser Leistung wird eine Zielleistung als ungewöhnlich gemeldet (Tippfehler?).
UNUSUAL_TARGET_WATTS = 600
#: Zielleistungen von 1 bis 49 W sind fast immer ein Tippfehler.
SUSPICIOUS_LOW_WATTS = 50

#: Planende über dieser Distanz wird als Tippfehler gemeldet (Komma vergessen?).
MAX_PLAN_KM = 500.0

#: Meldungen unter dieser Dauer (s) sind am Fahrrad kaum zu lesen.
MIN_READABLE_ALERT_SECONDS = 5


@dataclass(frozen=True)
class Issue:
    severity: str  # "error" oder "warning"
    message: str
    category: str = "pacing"  # "pacing" | "nutrition" | "plan"

    @property
    def is_error(self) -> bool:
        return self.severity == "error"


def validate(settings: Settings) -> list[Issue]:
    """Prüft die Werte eines Plans (Editor und Übertragen).

    ``error`` verhindert das Übertragen, ``warning`` ist ein Hinweis — Lücken zwischen
    Segmenten können beabsichtigt sein (dort gilt dann schlicht keine Vorgabe).
    """
    issues: list[Issue] = []
    segments = sorted(settings.segments, key=lambda s: s.start_km)

    for seg in segments:
        if seg.end_km <= seg.start_km:
            issues.append(
                Issue("error", f"Segment {seg.start_km:g}–{seg.end_km:g} km: Ende ≤ Start")
            )
        elif seg.start_km >= 0 and seg.end_km - seg.start_km < MIN_RECOMMENDED_SEGMENT_KM:
            issues.append(
                Issue(
                    "warning",
                    f"Sehr kurzes Segment {seg.start_km:g}–{seg.end_km:g} km (unter 50 m)",
                )
            )
        if seg.start_km < 0:
            issues.append(Issue("error", f"Segment beginnt bei {seg.start_km:g} km"))
        if seg.target_watts < 0:
            issues.append(Issue("error", f"Negative Zielleistung: {seg.target_watts} W"))
        issues += _watt_issues(seg.target_watts, seg.start_km, seg.end_km)
        floor = seg.w_prime_floor_percent
        if floor is not None and not 1 <= floor <= 100:
            issues.append(
                Issue(
                    "error",
                    f"W′-Untergrenze {floor} % bei {seg.start_km:g}–{seg.end_km:g} km "
                    "liegt außerhalb von 1–100 %",
                )
            )

    for first, second in zip(segments, segments[1:]):
        if second.start_km < first.end_km - EPSILON:
            issues.append(
                Issue(
                    "error",
                    f"Überlappung: {first.start_km:g}–{first.end_km:g} km und "
                    f"{second.start_km:g}–{second.end_km:g} km",
                )
            )
        elif second.start_km > first.end_km + EPSILON:
            issues.append(
                Issue(
                    "warning",
                    f"Lücke zwischen {first.end_km:g} km und {second.start_km:g} km — "
                    "dort gibt es keine Vorgabe",
                )
            )

    if segments:
        max_end = max(s.end_km for s in segments)
        if max_end > MAX_PLAN_KM:
            issues.append(
                Issue(
                    "warning",
                    f"Planende bei {max_end:g} km — über {MAX_PLAN_KM:g} km. "
                    "Komma vergessen?",
                )
            )

    issues += _nutrition_issues(settings, segments)
    return issues


def _watt_issues(watts: int, start_km: float, end_km: float) -> list[Issue]:
    where = f"{start_km:g}–{end_km:g} km"
    if watts > MAX_TARGET_WATTS:
        return [
            Issue(
                "error",
                f"Zielleistung {watts} W bei {where} ist über {MAX_TARGET_WATTS} W "
                "(Tippfehler?)",
            )
        ]
    if watts > UNUSUAL_TARGET_WATTS:
        return [
            Issue("warning", f"Zielleistung {watts} W bei {where} ist ungewöhnlich hoch")
        ]
    if 0 < watts < SUSPICIOUS_LOW_WATTS:
        return [
            Issue("warning", f"Zielleistung {watts} W bei {where} (Tippfehler?)")
        ]
    return []


def _nutrition_issues(settings: Settings, segments: list) -> list[Issue]:
    issues: list[Issue] = []
    nutrition = settings.nutrition
    points = sorted(nutrition.points, key=lambda p: p.at_km)

    for point in points:
        if point.at_km < 0:
            issues.append(
                Issue(
                    "error",
                    f"Verpflegung bei {point.at_km:g} km ist negativ",
                    category="nutrition",
                )
            )
    for first, second in zip(points, points[1:]):
        if abs(second.at_km - first.at_km) < DUPLICATE_EPSILON_KM:
            issues.append(
                Issue(
                    "error",
                    f"Zwei Verpflegungspunkte bei {first.at_km:g} km",
                    category="nutrition",
                )
            )

    if points:
        if not nutrition.enabled:
            issues.append(
                Issue(
                    "warning",
                    "Gel-Punkte sind angelegt, aber die Verpflegung ist ausgeschaltet — "
                    "es wird nichts gemeldet",
                    category="nutrition",
                )
            )
        for point in points:
            if 0 <= point.at_km < EPSILON_KM:
                issues.append(
                    Issue(
                        "warning",
                        f"Gel bei km {point.at_km:g} — die App überspringt ihn beim Start still",
                        category="nutrition",
                    )
                )
        if segments:
            last_end = max(s.end_km for s in segments)
            for point in points:
                if point.at_km > last_end + EPSILON_KM:
                    issues.append(
                        Issue(
                            "warning",
                            f"Gel bei {point.at_km:g} km liegt hinter dem Ende des letzten "
                            f"Segments ({last_end:g} km)",
                            category="nutrition",
                        )
                    )
        if nutrition.enabled and nutrition.alert_seconds < MIN_READABLE_ALERT_SECONDS:
            issues.append(
                Issue(
                    "warning",
                    f"Gel-Meldung nur {nutrition.alert_seconds} s sichtbar — "
                    "kaum zu lesen am Fahrrad",
                    category="nutrition",
                )
            )

    hydration = settings.hydration
    if hydration.enabled and hydration.alert_seconds < MIN_READABLE_ALERT_SECONDS:
        issues.append(
            Issue(
                "warning",
                f"Trink-Meldung nur {hydration.alert_seconds} s sichtbar — "
                "kaum zu lesen am Fahrrad",
                category="plan",
            )
        )
    return issues


def validate_plan(plan: Plan) -> list[Issue]:
    """Alles, was vor dem Übertragen gesagt werden soll (Rennbereitschaft)."""
    settings = plan.settings
    issues = validate(settings)
    if not plan.name.strip():
        issues.append(Issue("error", "Der Plan hat keinen Namen", category="plan"))

    segments = sorted(settings.segments, key=lambda s: s.start_km)
    if not segments:
        issues.append(
            Issue(
                "warning",
                "Der Plan hat keine Segmente — es gibt keine Zielwerte",
                category="plan",
            )
        )
    elif segments[0].start_km > EPSILON_KM:
        issues.append(
            Issue(
                "warning",
                f"Der Plan beginnt bei {segments[0].start_km:g} km, nicht bei km 0 — "
                "die ersten Kilometer ohne Vorgabe",
                category="plan",
            )
        )

    nutrition = settings.nutrition
    if nutrition.enabled and not nutrition.points:
        issues.append(
            Issue(
                "warning",
                "Verpflegung ist eingeschaltet, aber es gibt keine Gel-Punkte",
                category="nutrition",
            )
        )
    return issues


def has_errors(issues: list[Issue]) -> bool:
    return any(i.is_error for i in issues)
