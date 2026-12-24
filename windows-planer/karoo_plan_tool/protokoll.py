"""Fehlerprotokoll des PC-Tools: unerwartete Fehler landen als Traceback in einer kleinen Datei.

Die Datei liegt neben der Einstellungsdatei. Sie wächst nicht endlos: Ist sie größer als
das Limit, bleibt nur der hintere Teil erhalten. Schreiben darf nie selbst einen Fehler
auslösen, sonst würde die Fehlermeldung des Nutzers verschluckt.
"""

from __future__ import annotations

import time
import traceback
from pathlib import Path

#: Obergrenze der Protokolldatei in Bytes.
MAX_BYTES = 200_000


def schreibe_fehler(pfad: Path, titel: str, exc: BaseException, max_bytes: int = MAX_BYTES) -> bool:
    """Hängt einen Eintrag mit Zeitstempel, Titel und Traceback an. ``False`` bei Fehlschlag."""
    try:
        eintrag = (
            f"\n=== {time.strftime('%Y-%m-%d %H:%M:%S')} · {titel}\n"
            + "".join(traceback.format_exception(type(exc), exc, exc.__traceback__))
        )
        pfad.parent.mkdir(parents=True, exist_ok=True)
        vorhanden = pfad.read_bytes() if pfad.exists() else b""
        neu = eintrag.encode("utf-8", errors="replace")
        gesamt = vorhanden + neu
        if len(gesamt) > max_bytes:
            # Nur das Ende behalten; am ersten Zeilenanfang schneiden, damit nichts halb steht.
            gesamt = gesamt[-max_bytes:]
            erste_zeile = gesamt.find(b"\n")
            if 0 <= erste_zeile < len(gesamt) - 1:
                gesamt = gesamt[erste_zeile + 1 :]
        pfad.write_bytes(gesamt)
        return True
    except (OSError, ValueError):
        return False
