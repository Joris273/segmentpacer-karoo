"""Geräteauswahl: welches angesteckte Gerät das Ziel ist. Ohne tkinter und ohne adb, damit testbar.

Ziel kann nur ein Gerät werden, auf dem die SegmentPacer-App installiert ist. Ein Handy am
selben USB-Anschluss darf nie übertragen bekommen. Sind mehrere passende Geräte da, wählt
das Tool nicht still das erste aus, sondern der Nutzer entscheidet.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

#: Ab dieser Version kennt die App Profil und Verpflegung. Pläne nehmen auch ältere an.
EMPFOHLENE_APP_VERSION = "2.0"

_VERSION_TEIL = re.compile(r"^\d+(\.\d+)*")


@dataclass(frozen=True)
class AppStand:
    """Die SegmentPacer-App ist auf dem Gerät installiert. ``version`` ist ``None``, wenn
    die Versionsnummer nicht ausgelesen werden konnte."""

    version: str | None


@dataclass(frozen=True)
class GeraetStatus:
    serial: str
    model: str
    #: ``device``, ``unauthorized``, ``offline`` oder roh durchgereicht.
    state: str
    #: ``None``, wenn die App nicht gefunden wurde (oder das Gerät nicht bereit ist).
    app: AppStand | None = None

    @property
    def bereit(self) -> bool:
        return self.state == "device" and self.app is not None

    @property
    def label(self) -> str:
        return f"{self.model} · {self.serial}"


@dataclass(frozen=True)
class Auswahl:
    """Ergebnis der Geräteauswahl.

    ``serial`` ist das gewählte Ziel oder ``None``. ``meldung`` erklärt, warum keines
    gewählt ist. ``waehlbar`` listet die passenden Geräte für das Auswahlmenü.
    """

    serial: str | None
    meldung: str | None
    waehlbar: tuple[GeraetStatus, ...] = ()


def version_tupel(text: str | None) -> tuple[int, ...] | None:
    """``"1.1.0"`` → ``(1, 1, 0)``; alles, was keine Versionsnummer ist, → ``None``."""
    if not text:
        return None
    match = _VERSION_TEIL.match(text.strip())
    if not match:
        return None
    return tuple(int(teil) for teil in match.group(0).split("."))


def ist_aktuell(app: AppStand) -> bool:
    """Eine unbekannte Version gilt als aktuell: Dann zeigt die Antwort der App, was sie kann."""
    gefunden = version_tupel(app.version)
    return gefunden is None or gefunden >= version_tupel(EMPFOHLENE_APP_VERSION)


def app_hinweis(app: AppStand | None) -> str | None:
    """Hinweis, wenn die Karoo-App älter als die empfohlene Version ist."""
    if app is None or ist_aktuell(app):
        return None
    return (
        f"Die Karoo-App ist Version {app.version}. Profil und Verpflegung gibt es ab "
        f"{EMPFOHLENE_APP_VERSION}, Pläne lassen sich weiter übertragen."
    )


def waehle(statuses: list[GeraetStatus], bisher: str | None) -> Auswahl:
    """Wählt das Ziel aus den angesteckten Geräten.

    * Ist das bisherige Ziel noch da und bereit, bleibt es.
    * Genau ein bereites Gerät: wird automatisch gewählt.
    * Mehrere bereite Geräte: keine stille Auswahl, der Nutzer muss wählen.
    * Keines: die Meldung sagt, woran es liegt.
    """
    bereit = tuple(s for s in statuses if s.bereit)
    if bisher and any(s.serial == bisher for s in bereit):
        return Auswahl(bisher, None, bereit)
    if len(bereit) == 1:
        return Auswahl(bereit[0].serial, None, bereit)
    if len(bereit) > 1:
        return Auswahl(
            None,
            "Mehrere Karoos mit der SegmentPacer-App gefunden. Bitte das gewünschte wählen.",
            bereit,
        )
    return Auswahl(None, meldung_ohne_ziel(statuses), ())


def meldung_ohne_ziel(statuses: list[GeraetStatus]) -> str:
    """Erklärt, warum kein Gerät gewählt werden kann. Die erste zutreffende Ursache zählt."""
    if any(s.state == "unauthorized" for s in statuses):
        return "USB-Debugging ist nicht freigegeben. Bitte am Karoo ‚Zulassen‘ antippen."
    if any(s.state == "offline" for s in statuses):
        return "Karoo antwortet nicht, Kabel neu einstecken."
    ohne_app = [s for s in statuses if s.state == "device" and s.app is None]
    if ohne_app:
        namen = ", ".join(s.model for s in ohne_app)
        return (
            f"Die SegmentPacer-App fehlt auf dem angesteckten Gerät ({namen}). "
            "Übertragen ist nur auf einem Karoo mit installierter App möglich."
        )
    andere = [s for s in statuses if s.state not in ("device", "unauthorized", "offline")]
    if andere:
        return f"Das Gerät meldet den Status „{andere[0].state}“. Kabel neu einstecken."
    return "Kein Karoo verbunden. Karoo per USB anschließen, USB-Debugging muss an sein."
