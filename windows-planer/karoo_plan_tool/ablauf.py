"""Ablauf „prüfen → senden → aktivieren → zurücklesen“ und die Entscheidungen dazwischen.

Tkinter-frei: Die Oberfläche (``app.py``) ruft diese Funktionen auf und zeigt nur an. Der
adb-Teil wird über ein Objekt mit denselben Methoden wie :class:`device.Adb` übergeben,
damit sich der ganze Ablauf mit einer Attrappe testen lässt.
"""

from __future__ import annotations

import time
from typing import Protocol

from .device import ActiveState, AdbError
from .plan import Plan, Settings
from .profil import Profil, unterschiede
from .ui_logic import format_km
from .validation import Issue

#: Anzeigetexte der Distanz-Basis, wie im Editor.
_DISTANZ_NAMEN = {"RIDE_DISTANCE": "Tour (Tacho)", "ROUTE_DISTANCE": "Route"}

_MAX_ABWEICHUNGEN = 6


class PlanAdb(Protocol):
    """Die Teile von :class:`device.Adb`, die der Ablauf braucht."""

    def push_plan(self, plan: Plan) -> str: ...

    def activate_plan(self, plan_id: str, modus_behalten: bool = False) -> str: ...

    def export_active(self) -> ActiveState: ...

    def list_plans(self): ...


class ProfilAdb(Protocol):
    def push_profile(self, profil: Profil) -> None: ...

    def export_profile(self) -> Profil: ...


def zusammenfassung(plan: Plan) -> str:
    """Eine Zeile, damit man im Hinweis-Dialog den richtigen Plan erkennt."""
    s: Settings = plan.settings
    teile = [f"„{plan.name}“"]
    if s.segments:
        ende = max(seg.end_km for seg in s.segments)
        teile.append(f"Strecke bis {format_km(ende)} km")
    else:
        teile.append("keine Segmente")
    teile.append(f"{len(s.segments)} Segment{'e' if len(s.segments) != 1 else ''}")
    teile.append(f"Distanz: {_DISTANZ_NAMEN.get(s.distance_basis, s.distance_basis)}")
    gels = len(s.nutrition.points) if s.nutrition.enabled else 0
    teile.append(f"{gels} Gel{'s' if gels != 1 else ''}")
    if s.hydration.enabled:
        teile.append(f"Trinken alle {s.hydration.interval_minutes} min")
    else:
        teile.append("Trinken aus")
    return " · ".join(teile)


#: Aktivieren schaltet die App auf den festen Plan um.
STATT_AUTOMATIK = "Danach gilt auf dem Karoo dieser feste Plan statt der Live-Rechnung."


def sendedialog_text(plan: Plan, warnungen: list[Issue], statt_automatik: bool = False) -> str:
    """Text des Hinweis-Dialogs vor dem Übertragen: Zusammenfassung oben, dann die Hinweise."""
    zeilen = [zusammenfassung(plan), ""]
    if statt_automatik:
        zeilen += [STATT_AUTOMATIK, ""]
    if warnungen:
        zeilen += [f"•  {w.message}" for w in warnungen]
        zeilen += ["", "Trotzdem übertragen?"]
    else:
        zeilen += ["Keine Hinweise.", "", "Übertragen und aktivieren?"]
    return "\n".join(zeilen)


def _normal(plan: Plan) -> tuple[str, dict]:
    """Name und Einstellungen in der Form, wie sie auf der Platte stehen."""
    norm = Plan.from_json(plan.to_json())
    return norm.name, norm.settings.to_dict()


def pruefe_ueberschreiben(basis_millis: int, gesendet: Plan, karoo_plan: Plan | None) -> str | None:
    """H6: Liegt auf dem Karoo ein neuerer, inhaltlich anderer Stand mit derselben Id?

    ``None``: unbedenklich. Sonst der Fragetext für den Nutzer.
    ``basis_millis`` ist der Zeitstempel des Standes, auf dem die Bearbeitung beruht.
    """
    if karoo_plan is None or karoo_plan.id != gesendet.id:
        return None
    if karoo_plan.saved_at_millis <= basis_millis:
        return None
    if _normal(karoo_plan) == _normal(gesendet):
        return None
    stand = time.strftime("%d.%m.%Y um %H:%M", time.localtime(karoo_plan.saved_at_millis / 1000))
    return (
        f"Auf dem Karoo liegt ein neuerer Stand vom {stand}, der sich von diesem unterscheidet. "
        "Überschreiben?"
    )


def _flach(wert, praefix: str, out: dict) -> None:
    if isinstance(wert, dict):
        for key, sub in wert.items():
            _flach(sub, f"{praefix}.{key}" if praefix else key, out)
    elif isinstance(wert, list):
        out[f"{praefix} (Anzahl)"] = len(wert)
        for index, sub in enumerate(wert, start=1):
            _flach(sub, f"{praefix}[{index}]", out)
    else:
        out[praefix] = wert


def vergleiche_aktiv(gesendet: Plan, aktiv: ActiveState) -> list[str]:
    """Abweichungen zwischen dem gesendeten Plan und dem zurückgelesenen aktiven Stand.

    Leere Liste heißt: stimmt überein (Id und normalisierte Einstellungen).
    """
    abweichungen: list[str] = []
    if aktiv.linked_id != gesendet.id:
        if aktiv.linked_id is None:
            abweichungen.append("Der Karoo meldet keinen Plan als aktiv, erwartet war dieser.")
        else:
            abweichungen.append(
                f"Der Karoo meldet einen anderen Plan als aktiv (Id {aktiv.linked_id})."
            )
    _, soll = _normal(gesendet)
    ist = Plan.from_json(aktiv.plan.to_json()).settings.to_dict()
    flach_soll: dict = {}
    flach_ist: dict = {}
    _flach(soll, "", flach_soll)
    _flach(ist, "", flach_ist)
    for key in flach_soll.keys() | flach_ist.keys():
        a = flach_soll.get(key, "<fehlt>")
        b = flach_ist.get(key, "<fehlt>")
        if a != b:
            abweichungen.append(f"{key.lstrip('.')}: gesendet {a}, auf dem Karoo {b}")
    return sorted(abweichungen)


def aktivieren_und_pruefen(adb: PlanAdb, plan: Plan, modus_behalten: bool = False) -> str:
    """Aktiviert einen auf dem Karoo liegenden Plan und liest den aktiven Stand zurück.

    Wirft :class:`AdbError` mit einem Text für den Nutzer, wenn die App nicht bestätigt
    oder der zurückgelesene Stand vom gesendeten abweicht. Nur wenn beides passt, ist
    der Plan „aktiviert und geprüft“.
    """
    adb.activate_plan(plan.id, modus_behalten)
    aktiv = adb.export_active()
    abweichungen = vergleiche_aktiv(plan, aktiv)
    if abweichungen:
        gezeigt = abweichungen[:_MAX_ABWEICHUNGEN]
        rest = len(abweichungen) - len(gezeigt)
        zeilen = [
            "Der Plan wurde aktiviert, aber der Karoo hat einen anderen Stand als gesendet:",
            *[f"•  {a}" for a in gezeigt],
        ]
        if rest:
            zeilen.append(f"•  … und {rest} weitere Abweichung(en)")
        raise AdbError("\n".join(zeilen))
    return plan.name


def uebertragen_und_pruefen(adb: PlanAdb, plan: Plan) -> str:
    """Überträgt, aktiviert und liest den aktiven Stand zurück (siehe :func:`aktivieren_und_pruefen`)."""
    adb.push_plan(plan)
    return aktivieren_und_pruefen(adb, plan)


def abgleich(hier: Profil, bekannt: Profil | None, karoo: Profil) -> Profil:
    """Welche Werte im Formular stehen sollen, nachdem der Karoo gelesen ist.

    ``bekannt`` ist der Stand des Karoo beim letzten Mal. Eigene, noch nicht übertragene
    Änderungen bleiben stehen. Ist der Karoo leer, etwa nach einer Neuinstallation, bleiben
    die Werte vom PC.
    """
    eigene = hier != (bekannt or Profil())
    if eigene or (hier.leistung and not karoo.leistung):
        return hier
    return karoo


def profil_uebertragen_und_pruefen(
    adb: ProfilAdb, profil: Profil, bekannt: Profil | None
) -> tuple[bool, Profil]:
    """Überträgt das Profil, liest es zurück und wirft, wenn etwas anderes herauskommt.

    Wurde auf dem Karoo inzwischen etwas geändert, das der Nutzer hier noch nicht gesehen hat,
    geht nichts hinaus. Rückgabe: ob übertragen wurde, und was jetzt auf dem Karoo steht.
    """
    karoo = adb.export_profile()
    if karoo not in (bekannt, profil):
        return False, karoo
    adb.push_profile(profil)
    zurueck = adb.export_profile()
    abweichungen = unterschiede(zurueck, profil)
    if abweichungen:
        raise AdbError(
            "Das Profil wurde übertragen, aber auf dem Karoo steht danach etwas anderes: "
            + ", ".join(abweichungen)
        )
    return True, zurueck


def finde_karoo_plan(plans, plan_id: str) -> Plan | None:
    """Der Plan mit dieser Id aus einer frisch gelesenen Liste (``RemotePlan``-Einträge)."""
    for entry in plans:
        if entry.plan is not None and entry.plan.id == plan_id:
            return entry.plan
    return None


def fehlertext(exc: BaseException) -> str:
    """Verständlicher Text für eine Ausnahme, die nicht selbst eine Nutzermeldung ist."""
    text = str(exc).strip()
    return text or f"{type(exc).__name__} ohne Meldung"
