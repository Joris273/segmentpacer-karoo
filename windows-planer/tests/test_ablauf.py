"""Ablauf „prüfen → senden → aktivieren → zurücklesen“ und H6 (neuerer Stand) mit einer Attrappe."""

import time

import pytest

from karoo_plan_tool.ablauf import (
    STATT_AUTOMATIK,
    abgleich,
    aktivieren_und_pruefen,
    fehlertext,
    finde_karoo_plan,
    profil_uebertragen_und_pruefen,
    pruefe_ueberschreiben,
    sendedialog_text,
    uebertragen_und_pruefen,
    vergleiche_aktiv,
    zusammenfassung,
)
from karoo_plan_tool.device import UNLINKED_ID, ActiveState, AdbError
from karoo_plan_tool.plan import Hydration, Nutrition, NutritionPoint, Plan, Segment, Settings
from karoo_plan_tool.profil import Profil
from karoo_plan_tool.validation import Issue

ZEIT = 1_700_000_000_000


def _settings(**kw) -> Settings:
    base = Settings(
        segments=[
            Segment(start_km=0.0, end_km=10.0, target_watts=200, id="a"),
            Segment(start_km=10.0, end_km=20.0, target_watts=215, id="b"),
        ],
        nutrition=Nutrition(enabled=True, points=[NutritionPoint(at_km=5.0, id="g1")]),
    )
    for key, value in kw.items():
        setattr(base, key, value)
    return base


def _plan(name="Ötztaler 🏁 „Nord“", plan_id="p1", settings=None, saved=ZEIT) -> Plan:
    return Plan(name=name, id=plan_id, settings=settings or _settings(), saved_at_millis=saved)


class Attrappe:
    """Ersetzt die adb-Schicht: zeichnet Aufrufe auf und liefert festgelegte Antworten."""

    def __init__(self, aktiv: ActiveState | None = None, activate_fehler: Exception | None = None):
        self.aufrufe: list[str] = []
        self.aktiv = aktiv
        self.activate_fehler = activate_fehler

    def push_plan(self, plan):
        self.aufrufe.append("push")
        return f"{plan.id}.json"

    def activate_plan(self, plan_id, modus_behalten=False):
        self.aufrufe.append("activate, Modus bleibt" if modus_behalten else "activate")
        if self.activate_fehler:
            raise self.activate_fehler
        return "ok"

    def export_active(self):
        self.aufrufe.append("export")
        if self.aktiv is None:
            raise AdbError("kein Stand")
        return self.aktiv

    def list_plans(self):
        self.aufrufe.append("list")
        return []


_GLEICH = object()


def _aktiv_wie(plan: Plan, linked=_GLEICH) -> ActiveState:
    """Der Stand, wie ihn der Karoo zurückliefert. ``linked=None`` heißt „kein Plan aktiv“."""
    return ActiveState(Plan.from_json(plan.to_json()), plan.id if linked is _GLEICH else linked)


# ------------------------------------------------------------ Zurücklesen


def test_gleicher_stand_hat_keine_abweichung():
    plan = _plan()
    assert vergleiche_aktiv(plan, _aktiv_wie(plan)) == []


def test_abweichende_toleranz_wird_genannt():
    plan = _plan()
    anders = _plan(settings=_settings(upper_tolerance_watts=12))
    abw = vergleiche_aktiv(plan, _aktiv_wie(anders))
    assert len(abw) == 1
    assert "upperToleranceWatts" in abw[0]
    assert "gesendet 10" in abw[0]
    assert "auf dem Karoo 12" in abw[0]


def test_fehlendes_segment_wird_genannt():
    plan = _plan()
    weniger = _plan(settings=_settings(segments=[Segment(0.0, 10.0, 200, id="a")]))
    abw = vergleiche_aktiv(plan, _aktiv_wie(weniger))
    assert any("segments (Anzahl)" in a for a in abw)


def test_anderer_aktiver_plan_wird_genannt():
    plan = _plan()
    abw = vergleiche_aktiv(plan, _aktiv_wie(plan, linked="fremd"))
    assert any("anderen Plan" in a for a in abw)


def test_kein_plan_aktiv_wird_genannt():
    plan = _plan()
    abw = vergleiche_aktiv(plan, _aktiv_wie(plan, linked=None))
    assert any("keinen Plan" in a for a in abw)


def test_nur_normalisierte_werte_zaehlen():
    # Zeitstempel und Zahlen-Schreibweise sind keine Abweichung.
    plan = _plan(saved=1)
    aktiv = _aktiv_wie(_plan(saved=99999))
    assert vergleiche_aktiv(plan, aktiv) == []


# ------------------------------------------------------------ Ablauf


def test_erfolgreicher_ablauf_gibt_den_namen_zurueck():
    plan = _plan()
    adb = Attrappe(aktiv=_aktiv_wie(plan))
    assert uebertragen_und_pruefen(adb, plan) == plan.name
    assert adb.aufrufe == ["push", "activate", "export"]


def test_fehler_beim_aktivieren_bricht_ab_ohne_zuruecklesen():
    plan = _plan()
    adb = Attrappe(activate_fehler=AdbError("FEHLER: kaputt"))
    with pytest.raises(AdbError, match="kaputt"):
        uebertragen_und_pruefen(adb, plan)
    assert "export" not in adb.aufrufe


def test_abweichung_beim_zuruecklesen_ist_ein_fehler_mit_text():
    plan = _plan()
    anders = _plan(settings=_settings(lower_tolerance_watts=7))
    adb = Attrappe(aktiv=_aktiv_wie(anders))
    with pytest.raises(AdbError) as info:
        uebertragen_und_pruefen(adb, plan)
    assert "anderen Stand" in str(info.value)
    assert "lowerToleranceWatts" in str(info.value)


def test_viele_abweichungen_werden_gekuerzt():
    plan = _plan(settings=_settings(segments=[Segment(i, i + 1, 100 + i) for i in range(10)]))
    anders = _plan(settings=_settings(segments=[Segment(i, i + 1, 500 + i) for i in range(10)]))
    adb = Attrappe(aktiv=_aktiv_wie(anders))
    with pytest.raises(AdbError) as info:
        aktivieren_und_pruefen(adb, plan)
    assert "weitere Abweichung" in str(info.value)


def test_unbestaetigte_aktivierung_ist_kein_erfolg():
    # Keine Antwort der App: adb-Attrappe wirft wie device.activate_plan.
    plan = _plan()
    adb = Attrappe(aktiv=_aktiv_wie(plan), activate_fehler=AdbError("nicht geantwortet"))
    with pytest.raises(AdbError, match="nicht geantwortet"):
        uebertragen_und_pruefen(adb, plan)


def test_finde_karoo_plan_nach_id():
    from karoo_plan_tool.device import RemotePlan

    plan = _plan()
    liste = [RemotePlan("x.json", None, "kaputt"), RemotePlan("p.json", plan)]
    assert finde_karoo_plan(liste, "p1") is plan
    assert finde_karoo_plan(liste, "fremd") is None


# ------------------------------------------------------------ H6


def test_neuerer_anderer_stand_wird_erkannt():
    lokal = _plan(saved=ZEIT)
    karoo = _plan(settings=_settings(upper_tolerance_watts=5), saved=ZEIT + 60_000)
    frage = pruefe_ueberschreiben(ZEIT, lokal, karoo)
    assert frage is not None
    assert "neuerer Stand" in frage
    assert frage.endswith("Überschreiben?")


def test_neuerer_gleicher_inhalt_ist_unbedenklich():
    lokal = _plan(saved=ZEIT)
    karoo = _plan(saved=ZEIT + 60_000)
    assert pruefe_ueberschreiben(ZEIT, lokal, karoo) is None


def test_aelterer_karoo_stand_ist_unbedenklich():
    lokal = _plan(saved=ZEIT)
    karoo = _plan(settings=_settings(upper_tolerance_watts=5), saved=ZEIT - 1)
    assert pruefe_ueberschreiben(ZEIT, lokal, karoo) is None


def test_andere_id_ist_unbedenklich():
    lokal = _plan(plan_id="p1")
    karoo = _plan(plan_id="p2", settings=_settings(upper_tolerance_watts=5), saved=ZEIT + 1)
    assert pruefe_ueberschreiben(ZEIT, lokal, karoo) is None


def test_kein_stand_auf_dem_karoo_ist_unbedenklich():
    assert pruefe_ueberschreiben(ZEIT, _plan(), None) is None


# ------------------------------------------------------------ Texte


def test_zusammenfassung_nennt_strecke_segmente_basis_gels_und_trinken():
    plan = _plan(settings=_settings(
        hydration=Hydration(enabled=True, interval_minutes=15),
    ))
    text = zusammenfassung(plan)
    assert "Strecke bis 20 km" in text
    assert "2 Segmente" in text
    assert "Tour (Tacho)" in text
    assert "1 Gel" in text
    assert "Trinken alle 15 min" in text


def test_zusammenfassung_ohne_segmente_und_mit_trinken_aus():
    text = zusammenfassung(Plan(name="Leer", settings=Settings()))
    assert "keine Segmente" in text
    assert "0 Segmente" in text
    assert "Trinken aus" in text


def test_sendedialog_hat_zusammenfassung_oben_und_hinweise_darunter():
    plan = _plan()
    text = sendedialog_text(plan, [Issue("warning", "Lücke zwischen 1 km und 2 km")])
    zeilen = text.splitlines()
    assert zeilen[0] == zusammenfassung(plan)
    assert "Lücke" in text
    assert text.endswith("Trotzdem übertragen?")


def test_sendedialog_ohne_hinweise_fragt_anders():
    text = sendedialog_text(_plan(), [])
    assert "Keine Hinweise." in text
    assert text.endswith("Übertragen und aktivieren?")


def test_fehlertext_fuer_leere_ausnahme_ist_nie_leer():
    assert fehlertext(ValueError()) == "ValueError ohne Meldung"
    assert fehlertext(AdbError("  kaputt ")) == "kaputt"


def test_zeit_im_text_ist_lesbar():
    # Der Zeitstempel im Überschreiben-Dialog ist deutsch formatiert.
    lokal = _plan(saved=ZEIT)
    karoo = _plan(settings=_settings(upper_tolerance_watts=5), saved=ZEIT + 60_000)
    stand = time.strftime("%d.%m.%Y", time.localtime((ZEIT + 60_000) / 1000))
    assert stand in pruefe_ueberschreiben(ZEIT, lokal, karoo)


def test_unplan_id_ist_konstante():
    assert UNLINKED_ID == "active"


# ------------------------------------------------------------ Fester Plan statt Automatik


def test_dialog_sagt_wenn_der_plan_die_automatik_abloest():
    assert STATT_AUTOMATIK in sendedialog_text(_plan(), [], statt_automatik=True)
    assert STATT_AUTOMATIK not in sendedialog_text(_plan(), [])


def test_modus_behalten_wird_bis_zum_broadcast_durchgereicht():
    plan = _plan()
    adb = Attrappe(_aktiv_wie(plan))
    aktivieren_und_pruefen(adb, plan, modus_behalten=True)
    assert adb.aufrufe == ["activate, Modus bleibt", "export"]


# ------------------------------------------------------------ Profil


ALT = Profil(cp=240, w_strich=18_000)
NEU = Profil(cp=250, w_strich=18_000)


@pytest.mark.parametrize(
    ("hier", "bekannt", "karoo", "erwartet"),
    [
        (Profil(), None, ALT, ALT),  # erster Start: Werte vom Karoo
        (ALT, ALT, NEU, NEU),  # auf dem Karoo geändert, hier nichts
        (NEU, ALT, ALT, NEU),  # hier geändert
        (NEU, ALT, Profil(cp=280), NEU),  # beide geändert: die Eingabe geht nie verloren
        (NEU, None, ALT, NEU),  # ohne Karoo eingetippt, dann angesteckt
        (ALT, ALT, Profil(), ALT),  # App neu installiert: die Werte vom PC bleiben
        (Profil(ftp=250), Profil(ftp=250), Profil(rad=8.0), Profil(ftp=250)),
        (Profil(), Profil(), Profil(rad=8.0), Profil(rad=8.0)),
    ],
)
def test_abgleich(hier, bekannt, karoo, erwartet):
    assert abgleich(hier, bekannt, karoo) == erwartet


class ProfilAttrappe:
    def __init__(self, stand: Profil, uebernimmt=lambda p: p):
        self.stand = stand
        self.uebernimmt = uebernimmt
        self.gesendet: list[Profil] = []

    def export_profile(self):
        return self.stand

    def push_profile(self, profil):
        self.gesendet.append(profil)
        self.stand = self.uebernimmt(profil)


def test_profil_wird_uebertragen_und_zurueckgelesen():
    adb = ProfilAttrappe(ALT)
    assert profil_uebertragen_und_pruefen(adb, NEU, bekannt=ALT) == (True, NEU)
    assert adb.gesendet == [NEU]


def test_inzwischen_auf_dem_karoo_geaendert_schickt_nichts():
    adb = ProfilAttrappe(Profil(cp=280))
    assert profil_uebertragen_und_pruefen(adb, NEU, bekannt=ALT) == (False, Profil(cp=280))
    assert adb.gesendet == []
    # Steht dort schon genau das Gewünschte, gibt es nichts zu fragen.
    assert profil_uebertragen_und_pruefen(ProfilAttrappe(NEU), NEU, bekannt=ALT)[0]


def test_profil_kommt_anders_zurueck():
    adb = ProfilAttrappe(ALT, uebernimmt=lambda p: Profil(cp=p.cp, w_strich=15_000))
    with pytest.raises(AdbError) as fehler:
        profil_uebertragen_und_pruefen(adb, NEU, bekannt=ALT)
    assert "W′ 15 kJ" in str(fehler.value)
