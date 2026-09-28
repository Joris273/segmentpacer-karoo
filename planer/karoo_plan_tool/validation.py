"""Planprüfung — spiegelt ``pacing/SegmentValidator.kt`` der App.

Bewusst dieselben Regeln wie am Gerät: Was das Tool durchlässt, darf am Karoo nicht
plötzlich beanstandet werden, und umgekehrt.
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


@dataclass(frozen=True)
class Issue:
    severity: str  # "error" oder "warning"
    message: str

    @property
    def is_error(self) -> bool:
        return self.severity == "error"


def validate(settings: Settings) -> list[Issue]:
    """Prüft einen Plan.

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
        if seg.start_km < 0:
            issues.append(Issue("error", f"Segment beginnt bei {seg.start_km:g} km"))
        if seg.target_watts < 0:
            issues.append(Issue("error", f"Negative Zielleistung: {seg.target_watts} W"))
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

    points = sorted(settings.nutrition.points, key=lambda p: p.at_km)
    for point in points:
        if point.at_km < 0:
            issues.append(Issue("error", f"Verpflegung bei {point.at_km:g} km ist negativ"))
    for first, second in zip(points, points[1:]):
        if abs(second.at_km - first.at_km) < DUPLICATE_EPSILON_KM:
            issues.append(
                Issue("error", f"Zwei Verpflegungspunkte bei {first.at_km:g} km")
            )

    return issues


def validate_plan(plan: Plan) -> list[Issue]:
    issues = validate(plan.settings)
    if not plan.name.strip():
        issues.append(Issue("error", "Der Plan hat keinen Namen"))
    return issues


def has_errors(issues: list[Issue]) -> bool:
    return any(i.is_error for i in issues)
