"""Geräteauswahl und Versionshinweis (Audit K6/M8). Reine Logik, kein adb."""

import pytest

from karoo_plan_tool.geraete import (
    AppStand,
    GeraetStatus,
    app_hinweis,
    ist_aktuell,
    meldung_ohne_ziel,
    version_tupel,
    waehle,
)

APP = AppStand("2.0")
ALT = AppStand("1.1")


def karoo(serial="K1", app=APP, state="device", model="Karoo3"):
    return GeraetStatus(serial, model, state, app)


def handy(serial="H1", state="device"):
    return GeraetStatus(serial, "Pixel", state, None)


def test_einziges_bereites_geraet_wird_gewaehlt():
    auswahl = waehle([karoo()], None)
    assert auswahl.serial == "K1"
    assert auswahl.meldung is None


def test_handy_ohne_app_wird_nie_ziel_auch_nicht_allein():
    auswahl = waehle([handy()], None)
    assert auswahl.serial is None
    assert "SegmentPacer-App fehlt" in auswahl.meldung
    assert "Pixel" in auswahl.meldung


def test_handy_und_karoo_nimmt_den_karoo():
    auswahl = waehle([handy(), karoo()], None)
    assert auswahl.serial == "K1"


def test_mehrere_karoos_werden_nicht_still_gewaehlt():
    auswahl = waehle([karoo("K1"), karoo("K2")], None)
    assert auswahl.serial is None
    assert "Mehrere" in auswahl.meldung
    assert [s.serial for s in auswahl.waehlbar] == ["K1", "K2"]


def test_bisherige_wahl_bleibt_solange_das_geraet_da_ist():
    auswahl = waehle([karoo("K1"), karoo("K2")], "K2")
    assert auswahl.serial == "K2"
    assert auswahl.meldung is None


def test_bisherige_wahl_verschwunden_fuehrt_zurueck_zur_auswahl():
    auswahl = waehle([karoo("K1"), karoo("K2")], "K9")
    assert auswahl.serial is None


def test_unauthorized_wird_klar_benannt():
    statuses = [GeraetStatus("U1", "Karoo3", "unauthorized", None)]
    assert meldung_ohne_ziel(statuses) == (
        "USB-Debugging ist nicht freigegeben. Bitte am Karoo ‚Zulassen‘ antippen."
    )
    assert waehle(statuses, None).serial is None


def test_offline_wird_klar_benannt():
    statuses = [GeraetStatus("O1", "Karoo3", "offline", None)]
    assert meldung_ohne_ziel(statuses) == "Karoo antwortet nicht, Kabel neu einstecken."


def test_kein_geraet_sagt_das_auch():
    assert meldung_ohne_ziel([]).startswith("Kein Karoo verbunden")


def test_unauthorized_hat_vorrang_vor_fehlender_app():
    statuses = [handy(), GeraetStatus("U1", "Karoo3", "unauthorized", None)]
    assert "USB-Debugging" in meldung_ohne_ziel(statuses)


def test_app_auf_bereit_nur_mit_status_device():
    assert not karoo(state="offline").bereit
    assert karoo().bereit


@pytest.mark.parametrize(
    "text,erwartet",
    [("1.1", (1, 1)), ("1.1.0", (1, 1, 0)), ("1.0", (1, 0)), (" 2.0 ", (2, 0)), (None, None), ("", None), ("x", None)],
)
def test_version_tupel(text, erwartet):
    assert version_tupel(text) == erwartet


def test_aeltere_app_bekommt_hinweis():
    hinweis = app_hinweis(ALT)
    assert hinweis is not None
    assert "1.1" in hinweis and "2.0" in hinweis
    assert "Pläne lassen sich weiter übertragen" in hinweis
    assert not ist_aktuell(ALT)


def test_aktuelle_app_bekommt_keinen_hinweis():
    assert app_hinweis(APP) is None
    assert app_hinweis(AppStand("2.0.1")) is None
    assert app_hinweis(AppStand("10.0")) is None


def test_unbekannte_version_bekommt_keinen_hinweis():
    assert app_hinweis(AppStand(None)) is None
    assert ist_aktuell(AppStand(None))
