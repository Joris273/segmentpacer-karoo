"""Profil und Verpflegung: Werte, Dateiformat, Eingabe und Vorratsprüfung. Ohne tkinter.

Format, Grenzen und Rechnung sind dieselben wie in der Karoo-App (``data/ProfileFile.kt``,
``live/FuelCheck.kt``, Texte in ``alerts/LiveTexts.kt``). ``tests/test_profil.py`` und
``ProfilVertragTest.kt`` prüfen beide Seiten gegen ``planformat/profilfaelle.json``.
"""

from __future__ import annotations

import json
import math
from dataclasses import dataclass

from .ui_logic import format_km as zahl
from .ui_logic import parse_km as lies_zahl

FORMAT = "segmentpacer-profil"
VERSION = 1

#: Modus → Anzeigename und Erklärung, wie im Hauptmenü der App.
MODI = {
    "AUTO": (
        "Automatisch",
        "Geht es fast nur bergauf, rechnet die App ein Zeitfahren, sonst ein Rennen. "
        "Dafür braucht der Karoo eine Route.",
    ),
    "TIME_TRIAL": (
        "Zeitfahren",
        "Die Zahl ist die Vorgabe: so verteilt, dass die Reserve genau bis ins Ziel reicht.",
    ),
    "RACE": (
        "Rennen",
        "Die Zahl ist eine Obergrenze: am Berg bis zur Kuppe, sonst allein bis ins Ziel. "
        "Weniger ist immer erlaubt.",
    ),
    "PLAN": (
        "Fester Plan",
        "Feste Zielwatt je Abschnitt aus dem aktiven Plan, mit dessen Erinnerungen.",
    ),
}

#: Ohne W′ rechnet die App mit diesem vorsichtigen Wert (``AthleteSettings``).
ERSATZ_W_STRICH = 15_000


class ProfilFehler(Exception):
    """Ein Wert oder die Datei ist ungültig. Übernommen wird immer alles oder nichts."""


@dataclass(frozen=True)
class Feld:
    """Ein Zahlenwert des Profils: Schlüssel in der Datei, Grenzen und Anzeige."""

    abschnitt: str
    schluessel: str
    name: str
    einheit: str
    von: float
    bis: float
    #: 0 heißt „nicht eingetragen“ und ist erlaubt.
    darf_fehlen: bool = False
    ganz: bool = True
    #: Angezeigt und eingegeben wird der Wert geteilt durch diese Zahl (W′ in kJ).
    teiler: int = 1

    @property
    def bereich(self) -> str:
        return f"{zahl(self.von / self.teiler)} bis {zahl(self.bis / self.teiler)} {self.einheit}".strip()

    def pruefe(self, wert: float) -> float:
        """Der Wert so, wie er gespeichert wird. Gewichte werden auf 0,1 kg gerundet."""
        if self.darf_fehlen and wert == 0:
            return 0
        if not self.von <= wert <= self.bis:
            raise ProfilFehler(f"{self.name}: möglich sind {self.bereich}")
        if not self.ganz:
            return math.floor(wert * 10 + 0.5) / 10
        if wert != int(wert):
            raise ProfilFehler(f"{self.name}: bitte eine ganze Zahl")
        return int(wert)

    def lies(self, text: str) -> float:
        """Eingabe im Formular, mit Komma oder Punkt."""
        if not text.strip():
            if self.darf_fehlen:
                return 0
            raise ProfilFehler(f"{self.name} fehlt")
        wert = lies_zahl(text)
        if wert is None:
            raise ProfilFehler(f"{self.name}: bitte eine Zahl eingeben")
        return self.pruefe(wert if self.teiler == 1 else round(wert * self.teiler))

    def zeige(self, wert: float) -> str:
        """Gegenstück zu :meth:`lies`: ``feld.lies(feld.zeige(x)) == x``."""
        return "" if self.darf_fehlen and wert == 0 else zahl(wert / self.teiler)


FELDER = {
    "cp": Feld("rider", "criticalPowerWatts", "CP", "W", 50, 600, darf_fehlen=True),
    "w_strich": Feld(
        "rider", "wPrimeJoule", "W′", "kJ", 1_000, 50_000, darf_fehlen=True, teiler=1_000
    ),
    "ftp": Feld("rider", "ftpWatts", "FTP", "W", 50, 600, darf_fehlen=True),
    "gewicht": Feld("rider", "riderKg", "Körpergewicht", "kg", 30, 200, darf_fehlen=True, ganz=False),
    "rad": Feld("rider", "bikeKg", "Rad mit Ausrüstung", "kg", 4, 60, ganz=False),
    "flaschen": Feld("fuel", "bottles", "Flaschen", "", 0, 20),
    "flasche_ml": Feld("fuel", "bottleMl", "Größe je Flasche", "ml", 200, 3_000),
    "flasche_kh": Feld("fuel", "bottleCarbs", "Kohlenhydrate je Flasche", "g", 0, 400),
    "gels": Feld("fuel", "gels", "Gels ohne Koffein", "", 0, 40),
    "koffein_gels": Feld("fuel", "caffeineGels", "Gels mit Koffein", "", 0, 40),
    "gel_kh": Feld("fuel", "gelCarbs", "Kohlenhydrate je Gel", "g", 5, 120),
    "kh_je_stunde": Feld("fuel", "maxCarbsPerHour", "Verträglich je Stunde", "g", 20, 150),
}

#: Schalter im Abschnitt ``fuel``: Schlüssel in der Datei und Name.
SCHALTER = {
    "melden": ("enabled", "Trinken und Gels melden"),
    "ton": ("soundEnabled", "Ton"),
}


@dataclass(frozen=True)
class Profil:
    """Leistungswerte, Verpflegung und Modus. Standardwerte wie in der App, 0 = nicht eingetragen."""

    modus: str = "AUTO"
    cp: int = 0
    w_strich: int = 0
    ftp: int = 0
    gewicht: float = 0
    rad: float = 10
    melden: bool = True
    ton: bool = True
    flaschen: int = 0
    flasche_ml: int = 750
    flasche_kh: int = 0
    gels: int = 0
    koffein_gels: int = 0
    gel_kh: int = 30
    kh_je_stunde: int = 90

    @property
    def leistung(self) -> int:
        """CP, ersatzweise FTP. 0: Es gibt keine Vorgabe."""
        return self.cp or self.ftp

    @property
    def alle_gels(self) -> int:
        return self.gels + self.koffein_gels

    @property
    def gramm(self) -> int:
        return self.flaschen * self.flasche_kh + self.alle_gels * self.gel_kh

    @property
    def liter(self) -> float:
        return self.flaschen * self.flasche_ml / 1000

    def to_json(self) -> str:
        daten: dict = {"format": FORMAT, "version": VERSION, "mode": self.modus, "rider": {}, "fuel": {}}
        for name, (schluessel, _) in SCHALTER.items():
            daten["fuel"][schluessel] = getattr(self, name)
        for name, feld in FELDER.items():
            daten[feld.abschnitt][feld.schluessel] = getattr(self, name)
        return json.dumps(daten, indent=2, ensure_ascii=False)

    @staticmethod
    def from_json(text: str) -> Profil:
        try:
            daten = json.loads(text)
        except ValueError as exc:
            raise ProfilFehler("Die Profildatei ist kein gültiges JSON") from exc
        if not isinstance(daten, dict) or daten.get("format") != FORMAT:
            raise ProfilFehler("Das ist keine Profildatei")
        version = daten.get("version")
        if isinstance(version, bool) or version != VERSION:
            raise ProfilFehler(f"Profilformat {version} wird nicht unterstützt")
        modus = daten.get("mode", "AUTO")
        if modus not in tuple(MODI):
            raise ProfilFehler(f"Unbekannter Modus „{modus}“")
        for abschnitt in ("rider", "fuel"):
            if not isinstance(daten.get(abschnitt), dict):
                raise ProfilFehler(f"Der Abschnitt „{abschnitt}“ fehlt")

        werte: dict = {"modus": modus}
        for name, feld in FELDER.items():
            roh = daten[feld.abschnitt].get(feld.schluessel)
            if isinstance(roh, bool) or not isinstance(roh, (int, float)):
                raise ProfilFehler(f"{feld.name} fehlt oder ist keine Zahl")
            werte[name] = feld.pruefe(roh)
        for name, (schluessel, anzeige) in SCHALTER.items():
            roh = daten["fuel"].get(schluessel)
            if not isinstance(roh, bool):
                raise ProfilFehler(f"„{anzeige}“ fehlt")
            werte[name] = roh
        return Profil(**werte)


def unterschiede(karoo: Profil, hier: Profil) -> list[str]:
    """Was auf dem Karoo anders eingetragen ist, etwa ``CP 250 W``. Leer heißt: beide gleich."""
    texte = []
    if karoo.modus != hier.modus:
        texte.append(f"Vorgabe {MODI[karoo.modus][0]}")
    for name, feld in FELDER.items():
        wert = getattr(karoo, name)
        if wert != getattr(hier, name):
            texte.append(f"{feld.name} {feld.zeige(wert) or 'leer'} {feld.einheit if wert else ''}".strip())
    for name, (_, anzeige) in SCHALTER.items():
        if getattr(karoo, name) != getattr(hier, name):
            texte.append(f"{anzeige} {'an' if getattr(karoo, name) else 'aus'}")
    return texte


# ----------------------------------------------------------------------
# Hinweise zum Profil
# ----------------------------------------------------------------------

#: CP und FTP liegen im Mittel gleichauf; mehr Abstand deutet auf einen Tippfehler.
_CP_FTP_ABSTAND = 0.12


def profil_hinweise(p: Profil) -> list[str]:
    """Was aus den Leistungswerten folgt und was auffällt."""
    if not p.leistung:
        return ["Ohne CP oder FTP gibt es keine Vorgabe."]
    texte = []
    if not p.cp:
        texte.append(f"Ohne CP rechnet die App mit der FTP, also {p.ftp} W.")
    w_strich = p.w_strich or ERSATZ_W_STRICH
    if not p.w_strich:
        texte.append(f"Ohne W′ rechnet sie mit vorsichtigen {zahl(w_strich / 1000)} kJ.")
    # 50 W über CP: Ohne diesen Bezug sind 18 kJ für die meisten eine abstrakte Größe.
    sekunden = w_strich // 50
    texte.append(
        f"Damit hältst du {p.leistung + 50} W rechnerisch {sekunden // 60}:{sekunden % 60:02d} min durch."
    )
    if p.cp and p.ftp and abs(p.cp - p.ftp) > _CP_FTP_ABSTAND * p.ftp:
        texte.append("CP und FTP liegen weit auseinander. Stimmen beide?")
    return texte


# ----------------------------------------------------------------------
# Reicht der Vorrat?
# ----------------------------------------------------------------------

#: Bis zu dieser Dauer ist unterwegs nichts nötig.
OHNE_BEDARF_STUNDEN = 0.75
#: Empfohlene Gramm je Stunde nach Dauer der ganzen Fahrt. Quellen: ``docs/Rechengrundlagen.md``.
_BEDARF = ((OHNE_BEDARF_STUNDEN, 0.0), (1.0, 30.0), (1.5, 45.0), (2.0, 60.0), (2.5, 75.0), (3.0, 90.0))
#: In den letzten zehn Minuten kommt nichts mehr.
_ENDE_STUNDEN = 1 / 6
#: Übliche Trinkmenge in ml je Stunde.
_TRINKEN = (400, 800)
_LAENGSTE_STUNDEN = 48.0
#: Weniger als ein halbes Gel fehlt nicht wirklich.
_FEHLT_GRAMM = 15
_FEHLT_TRINKEN = 0.8


def bedarf_je_stunde(stunden: float) -> float:
    if stunden <= _BEDARF[0][0]:
        return 0.0
    for (h0, g0), (h1, g1) in zip(_BEDARF, _BEDARF[1:]):
        if stunden <= h1:
            return g0 + (g1 - g0) * (stunden - h0) / (h1 - h0)
    return _BEDARF[-1][1]


def sinnvolle_gramm(stunden: float, hoechstens: float) -> float:
    """Kohlenhydrate für eine Fahrt dieser Dauer."""
    return min(bedarf_je_stunde(stunden), hoechstens) * max(stunden - _ENDE_STUNDEN, 0.0)


def trinkmenge(stunden: float) -> tuple[float, float]:
    """Übliche Spanne in Millilitern."""
    if stunden <= OHNE_BEDARF_STUNDEN:
        return 0.0, 0.0
    return _TRINKEN[0] * stunden, _TRINKEN[1] * stunden


def reicht_stunden(gramm: float, hoechstens: float) -> float:
    kurz, lang = OHNE_BEDARF_STUNDEN, _LAENGSTE_STUNDEN
    for _ in range(30):
        mitte = (kurz + lang) / 2
        if sinnvolle_gramm(mitte, hoechstens) <= gramm:
            kurz = mitte
        else:
            lang = mitte
    return kurz


def dauer_text(stunden: float) -> str:
    """``45 min`` oder ``2:50 h``."""
    minuten = math.floor(stunden * 60 + 0.5)
    return f"{minuten} min" if minuten < 60 else f"{minuten // 60}:{minuten % 60:02d} h"


def lies_dauer(text: str) -> float | None:
    """Stunden aus ``2:50``, ``2,5`` oder ``3``; ``None``, wenn leer oder nicht lesbar."""
    stunden, doppelpunkt, minuten = text.strip().removesuffix("h").strip().partition(":")
    if doppelpunkt:
        if not (stunden.isdecimal() and minuten.isdecimal() and int(minuten) < 60):
            return None
        wert = int(stunden) + int(minuten) / 60
    else:
        wert = lies_zahl(stunden) or 0.0
    return wert if 0 < wert <= _LAENGSTE_STUNDEN else None


def _liter(milliliter: float) -> str:
    return f"{milliliter / 1000:.1f}".removesuffix(".0").replace(".", ",")


def _auf_fuenf(gramm: float) -> int:
    return math.floor(gramm / 5 + 0.5) * 5


def vorrat_text(p: Profil) -> str:
    """Was dabei ist und wie lange es reicht."""
    if not p.flaschen and not p.alle_gels:
        return "Noch nichts eingetragen, deshalb kommen keine Meldungen."
    zehner = math.floor(reicht_stunden(p.gramm, p.kh_je_stunde) * 6 + 0.5)
    return (
        f"Dabei: {p.gramm} g Kohlenhydrate und {_liter(p.liter * 1000)} l. "
        f"Das reicht für etwa {dauer_text(zehner / 6)}."
    )


def dauer_pruefung(p: Profil, stunden: float) -> str:
    """Passt der Vorrat zu einer Fahrt dieser Dauer?"""
    if stunden <= OHNE_BEDARF_STUNDEN:
        return "So kurz brauchst du unterwegs nichts."
    gramm = sinnvolle_gramm(stunden, p.kh_je_stunde)
    von, bis = trinkmenge(stunden)
    urteil = []
    fehlt = _auf_fuenf(gramm - p.gramm)
    if fehlt >= _FEHLT_GRAMM:
        urteil.append(f"Es fehlen rund {fehlt} g.")
    if p.liter * 1000 < _FEHLT_TRINKEN * von:
        urteil.append("Zu trinken ist wenig dabei.")
    return (
        f"Sinnvoll sind rund {_auf_fuenf(gramm)} g und {_liter(von)} bis {_liter(bis)} l. "
        + " ".join(urteil or ["Das passt."])
    )
