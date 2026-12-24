"""Profil und Verpflegung: gemeinsames Format mit der App, Eingabe und Vorratsprüfung."""

import json
from dataclasses import replace
from pathlib import Path

import pytest

from karoo_plan_tool.profil import (
    FELDER,
    MODI,
    SCHALTER,
    Profil,
    ProfilFehler,
    dauer_pruefung,
    dauer_text,
    lies_dauer,
    profil_hinweise,
    reicht_stunden,
    sinnvolle_gramm,
    trinkmenge,
    unterschiede,
    vorrat_text,
)

PLANFORMAT = Path(__file__).resolve().parents[2] / "planformat"
GEMEINSAM = json.loads((PLANFORMAT / "profilfaelle.json").read_text(encoding="utf-8"))

VOLL = Profil(
    modus="RACE", cp=250, w_strich=17_500, ftp=245, gewicht=72.5, rad=9.5, ton=False,
    flaschen=2, flasche_kh=60, gels=2, koffein_gels=1,
)


# ------------------------------------------------------------ Vertrag mit der App


@pytest.mark.parametrize("fall", GEMEINSAM["faelle"], ids=lambda f: f["name"])
def test_gemeinsamer_fall(fall):
    text = fall.get("eingabeText")
    if text is None:
        text = json.dumps(fall["eingabe"], ensure_ascii=False)
    if fall["erwartet"] is None:
        with pytest.raises(ProfilFehler) as fehler:
            Profil.from_json(text)
        assert str(fehler.value).strip()
        return
    assert json.loads(Profil.from_json(text).to_json()) == fall["erwartet"]


@pytest.mark.parametrize("fall", GEMEINSAM["vorrat"], ids=lambda f: f"{f['stunden']}h-{f['hoechstens']}g")
def test_vorrat_rechnet_wie_die_app(fall):
    assert sinnvolle_gramm(fall["stunden"], fall["hoechstens"]) == pytest.approx(fall["gramm"], abs=1e-5)
    assert trinkmenge(fall["stunden"]) == pytest.approx((fall["mlVon"], fall["mlBis"]), abs=1e-5)


def test_beispielprofil():
    profil = Profil.from_json((PLANFORMAT / "Beispielprofil.json").read_text(encoding="utf-8"))
    assert profil == replace(VOLL, modus="AUTO")


@pytest.mark.parametrize("zahl", ["NaN", "Infinity", "-Infinity", "1e999", "1" + "0" * 400])
def test_unmoegliche_zahlen_werden_abgelehnt(zahl):
    text = VOLL.to_json().replace('"criticalPowerWatts": 250', f'"criticalPowerWatts": {zahl}')
    assert zahl in text
    with pytest.raises(ProfilFehler):
        Profil.from_json(text)


# ------------------------------------------------------------ Eingabe


@pytest.mark.parametrize("name", FELDER)
def test_anzeige_und_eingabe_sind_umkehrbar(name):
    feld = FELDER[name]
    werte = [feld.von, feld.bis, getattr(VOLL, name)]
    werte += [17_550, 20_341] if name == "w_strich" else []
    werte += [0] if feld.darf_fehlen else []
    for wert in werte:
        assert feld.lies(feld.zeige(wert)) == wert


def test_eingabe_mit_komma_und_punkt():
    assert FELDER["w_strich"].lies(" 17,5 ") == 17_500
    assert FELDER["w_strich"].lies("17.55") == 17_550
    assert FELDER["gewicht"].lies("72,46") == 72.5
    assert FELDER["cp"].lies("250") == 250
    assert isinstance(FELDER["cp"].lies("250,0"), int)


@pytest.mark.parametrize(
    ("name", "text", "teil"),
    [
        ("cp", "49", "50 bis 600 W"),
        ("cp", "250,5", "ganze Zahl"),
        ("cp", "abc", "eine Zahl"),
        ("w_strich", "17500", "1 bis 50 kJ"),
        ("rad", "", "fehlt"),
        ("rad", "0", "4 bis 60 kg"),
        ("flaschen", "-1", "0 bis 20"),
        ("gel_kh", "nan", "eine Zahl"),
    ],
)
def test_falsche_eingabe_nennt_den_grund(name, text, teil):
    with pytest.raises(ProfilFehler) as fehler:
        FELDER[name].lies(text)
    assert teil in str(fehler.value)
    assert FELDER[name].name in str(fehler.value)


def test_leer_ist_nur_erlaubt_wo_es_einen_ersatz_gibt():
    erlaubt = {name for name, feld in FELDER.items() if feld.darf_fehlen}
    assert erlaubt == {"cp", "w_strich", "ftp", "gewicht"}
    assert FELDER["cp"].lies("  ") == 0
    assert FELDER["cp"].zeige(0) == ""
    assert FELDER["flaschen"].zeige(0) == "0"


# ------------------------------------------------------------ Vergleich


def test_unterschiede_nennen_den_wert_auf_dem_karoo():
    assert unterschiede(VOLL, VOLL) == []
    hier = replace(VOLL, cp=262, w_strich=17_550, gels=4, melden=False)
    assert unterschiede(VOLL, hier) == [
        "CP 250 W", "W′ 17,5 kJ", "Gels ohne Koffein 2", "Trinken und Gels melden an"
    ]
    assert unterschiede(Profil(), VOLL)[:2] == ["Vorgabe Automatisch", "CP leer"]


def test_jeder_wert_faellt_beim_vergleich_auf():
    anders = {name: feld.bis for name, feld in FELDER.items()}
    anders |= {name: not getattr(VOLL, name) for name in SCHALTER}
    anders |= {"modus": "PLAN"}
    assert set(anders) == set(VOLL.__dataclass_fields__)
    for name, wert in anders.items():
        assert len(unterschiede(VOLL, replace(VOLL, **{name: wert}))) == 1, name


# ------------------------------------------------------------ Hinweise


def test_hinweise_wie_in_der_app():
    # Dieselben Erwartungen wie in LiveTextsTest.kt.
    assert profil_hinweise(VOLL) == ["Damit hältst du 300 W rechnerisch 5:50 min durch."]
    assert profil_hinweise(Profil(w_strich=15_000)) == ["Ohne CP oder FTP gibt es keine Vorgabe."]
    assert profil_hinweise(Profil(ftp=245)) == [
        "Ohne CP rechnet die App mit der FTP, also 245 W.",
        "Ohne W′ rechnet sie mit vorsichtigen 15 kJ.",
        "Damit hältst du 295 W rechnerisch 5:00 min durch.",
    ]
    assert profil_hinweise(replace(VOLL, ftp=205))[-1].startswith("CP und FTP liegen weit auseinander")


def test_vorrat_in_worten_wie_in_der_app():
    assert vorrat_text(VOLL) == "Dabei: 210 g Kohlenhydrate und 1,5 l. Das reicht für etwa 2:40 h."
    assert vorrat_text(Profil()) == "Noch nichts eingetragen, deshalb kommen keine Meldungen."
    assert dauer_pruefung(VOLL, 10_200 / 3600) == (
        "Sinnvoll sind rund 225 g und 1,1 bis 2,3 l. Es fehlen rund 15 g."
    )
    assert dauer_pruefung(VOLL, 2.5).endswith("Das passt.")
    assert dauer_pruefung(VOLL, 0.5) == "So kurz brauchst du unterwegs nichts."
    assert dauer_pruefung(replace(VOLL, flaschen=0, gels=6), 2.5).endswith("Zu trinken ist wenig dabei.")
    # Üblich sind ab 1 l für 2:30 h. Ein Fünftel weniger geht noch durch.
    assert "wenig" in dauer_pruefung(replace(VOLL, flaschen=1, flasche_ml=790, gels=6), 2.5)
    assert "wenig" not in dauer_pruefung(replace(VOLL, flaschen=1, flasche_ml=800, gels=6), 2.5)


def test_reichweite_und_bedarf_passen_zusammen():
    for stunden in (1.2, 2.0, 2.83, 4.5):
        for hoechstens in (60, 90):
            gramm = sinnvolle_gramm(stunden, hoechstens)
            assert reicht_stunden(gramm, hoechstens) == pytest.approx(stunden, abs=0.01)


def test_dauer():
    assert dauer_text(0.75) == "45 min"
    assert dauer_text(2 + 50 / 60) == "2:50 h"
    assert dauer_text(0.999) == "1:00 h"
    assert lies_dauer("2:30") == lies_dauer("2,5") == lies_dauer("2.5 h") == 2.5
    assert lies_dauer("3") == 3
    for unsinn in ("", "h", "2:", "2:75", ":30", "-1", "0", "0:00", "49", "zwei", "2:30:00"):
        assert lies_dauer(unsinn) is None, unsinn


def test_modi_haben_name_und_erklaerung():
    assert list(MODI) == ["AUTO", "TIME_TRIAL", "RACE", "PLAN"]
    assert all(name and text.endswith(".") for name, text in MODI.values())
