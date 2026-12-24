"""Fehlerprotokoll (Audit K6): Traceback in eine kleine, begrenzte Datei."""

from karoo_plan_tool.protokoll import schreibe_fehler


def _fehler():
    try:
        raise ValueError("Ö 🏁 kaputt")
    except ValueError as exc:
        return exc


def test_eintrag_enthaelt_titel_und_traceback(tmp_path):
    pfad = tmp_path / "fehler.log"
    assert schreibe_fehler(pfad, "Übertragung", _fehler()) is True
    text = pfad.read_text(encoding="utf-8")
    assert "Übertragung" in text
    assert "Traceback" in text
    assert "Ö 🏁 kaputt" in text


def test_mehrere_eintraege_werden_angehaengt(tmp_path):
    pfad = tmp_path / "fehler.log"
    schreibe_fehler(pfad, "eins", _fehler())
    schreibe_fehler(pfad, "zwei", _fehler())
    text = pfad.read_text(encoding="utf-8")
    assert text.count("=== ") == 2
    assert text.index("eins") < text.index("zwei")


def test_datei_bleibt_begrenzt_und_behaelt_das_ende(tmp_path):
    pfad = tmp_path / "fehler.log"
    for i in range(50):
        schreibe_fehler(pfad, f"lauf-{i:03d}", _fehler(), max_bytes=4000)
    groesse = pfad.stat().st_size
    assert groesse <= 4000
    text = pfad.read_text(encoding="utf-8")
    assert "lauf-049" in text
    assert "lauf-000" not in text


def test_schreiben_darf_nie_selbst_fehlschlagen(tmp_path):
    # Ein Pfad, der ein Verzeichnis ist, kann nicht beschrieben werden: False, kein Absturz.
    assert schreibe_fehler(tmp_path, "x", _fehler()) is False
