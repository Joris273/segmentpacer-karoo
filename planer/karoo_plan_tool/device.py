"""Anbindung des Karoo über adb.

Der Übertragungsweg wurde am Gerät verifiziert: Per ``adb push`` abgelegte Dateien in
``/sdcard/Android/data/<paket>/files/plans`` bekommen automatisch die UID der App und sind
damit für sie les- und schreibbar.

Aktiviert wird ein Plan über einen Broadcast an ``PlanActivationReceiver`` — dadurch muss
am Karoo nach dem Übertragen nichts mehr angetippt werden.
"""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import tempfile
from dataclasses import dataclass, replace
from pathlib import Path

from .plan import Plan, PlanFormatError

#: Installationskennung der App (``applicationId``) — bestimmt Datenordner und Actions.
PACKAGE = "de.segmentpacer.karoo"
#: Kotlin-Paket der App-Klassen. Weicht bewusst von der Kennung ab (der Code blieb beim
#: Umbenennen in SegmentPacer unverändert), deshalb nennt die Komponente die volle Klasse.
CODE_PACKAGE = "io.hammerhead.rollingpower"
FILES_DIR = f"/sdcard/Android/data/{PACKAGE}/files"
PLANS_DIR = f"{FILES_DIR}/plans"
ACTIVE_FILE = f"{FILES_DIR}/active.json"
LOG_DIR = f"{FILES_DIR}/logs"
#: Ältere Datei zuerst, damit das Protokoll durchgehend von vorn nach hinten liest
#: (Namen wie in ``DiagnosticsLog.kt`` der App).
LOG_FILES = ("pacing.1.log", "pacing.log")
ACTIVATE_ACTION = f"{PACKAGE}.ACTIVATE_PLAN"
EXPORT_ACTION = f"{PACKAGE}.EXPORT_ACTIVE"
ACTIVATE_COMPONENT = f"{PACKAGE}/{CODE_PACKAGE}.data.PlanActivationReceiver"

#: Id im Abbild, wenn die aktive Konfiguration zu keinem Plan gehört
#: (``PlanActivationReceiver.UNLINKED_ID`` der App).
UNLINKED_ID = "active"

#: Ohne Fenster starten — sonst blitzt unter Windows bei jedem Aufruf eine Konsole auf.
_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


class AdbError(Exception):
    """adb fehlt, ist nicht erreichbar oder hat einen Fehler gemeldet."""


@dataclass(frozen=True)
class Device:
    serial: str
    model: str

    def __str__(self) -> str:  # pragma: no cover - reine Anzeige
        return f"{self.model} ({self.serial})"


@dataclass(frozen=True)
class RemotePlan:
    filename: str
    plan: Plan | None
    error: str | None = None

    @property
    def label(self) -> str:  # pragma: no cover - reine Anzeige
        if self.plan is None:
            return f"{self.filename} — nicht lesbar: {self.error}"
        seg = len(self.plan.settings.segments)
        pts = len(self.plan.settings.nutrition.points)
        return f"{self.plan.name} · {seg} Segmente · {pts} Verpflegung"


@dataclass(frozen=True)
class ActiveState:
    """Was auf dem Karoo gerade aktiv ist.

    ``linked_id`` ist die Id des Bibliotheksplans, zu dem die aktive Konfiguration gehört,
    oder ``None``, wenn sie zu keinem Plan gehört (dann hat ``plan`` die Id
    :data:`UNLINKED_ID`).
    """

    plan: Plan
    linked_id: str | None


def find_adb(explicit: str | None = None) -> str:
    """Sucht adb: ausdrücklich angegeben, im PATH, sonst an den üblichen SDK-Orten."""
    candidates: list[str] = []
    if explicit:
        candidates.append(explicit)
    found = shutil.which("adb")
    if found:
        candidates.append(found)
    home = Path.home()
    candidates += [
        str(home / "Android" / "sdk" / "platform-tools" / "adb.exe"),
        str(home / "AppData" / "Local" / "Android" / "Sdk" / "platform-tools" / "adb.exe"),
        r"C:\Android\Sdk\platform-tools\adb.exe",
    ]
    for candidate in candidates:
        if candidate and Path(candidate).exists():
            return candidate
    raise AdbError(
        "adb wurde nicht gefunden. Bitte den Pfad zu platform-tools\\adb.exe angeben."
    )


class Adb:
    def __init__(self, adb_path: str, serial: str | None = None) -> None:
        self.adb_path = adb_path
        self.serial = serial

    # ------------------------------------------------------------------
    # Grundlagen
    # ------------------------------------------------------------------

    def _run(self, args: list[str], timeout: int = 30) -> str:
        cmd = [self.adb_path]
        if self.serial:
            cmd += ["-s", self.serial]
        cmd += args
        try:
            result = subprocess.run(
                cmd,
                capture_output=True,
                text=True,
                timeout=timeout,
                creationflags=_NO_WINDOW,
            )
        except FileNotFoundError as exc:
            raise AdbError(f"adb nicht ausführbar: {self.adb_path}") from exc
        except subprocess.TimeoutExpired as exc:
            raise AdbError("adb antwortet nicht (Zeitüberschreitung)") from exc
        if result.returncode != 0:
            message = (result.stderr or result.stdout or "").strip()
            raise AdbError(message or f"adb endete mit Code {result.returncode}")
        return result.stdout

    def devices(self) -> list[Device]:
        out = self._run(["devices", "-l"])
        devices: list[Device] = []
        for line in out.splitlines()[1:]:
            line = line.strip()
            if not line or "device" not in line.split():
                continue
            serial = line.split()[0]
            match = re.search(r"model:(\S+)", line)
            devices.append(Device(serial, match.group(1) if match else "unbekannt"))
        return devices

    # ------------------------------------------------------------------
    # Pläne
    # ------------------------------------------------------------------

    def list_plans(self) -> list[RemotePlan]:
        # 2>/dev/null unterdrueckt die Meldung, wenn der Ordner noch nicht existiert.
        out = self._run(["shell", f"ls -1 {PLANS_DIR} 2>/dev/null"])
        names = [n.strip() for n in out.splitlines() if n.strip().endswith(".json")]
        plans: list[RemotePlan] = []
        for name in names:
            try:
                raw = self._read_remote(f"{PLANS_DIR}/{name}")
                plans.append(RemotePlan(name, Plan.from_json(raw)))
            except (AdbError, PlanFormatError) as exc:
                # Defekte Dateien werden angezeigt statt verschwiegen, damit ein
                # beschaedigter Plan nicht kommentarlos aus der Liste verschwindet.
                plans.append(RemotePlan(name, None, str(exc)))
        plans.sort(key=lambda p: p.plan.saved_at_millis if p.plan else 0, reverse=True)
        return plans

    def _read_remote(self, remote_path: str) -> str:
        with tempfile.TemporaryDirectory() as tmp:
            local = Path(tmp) / "plan.json"
            self._run(["pull", remote_path, str(local)])
            return local.read_text(encoding="utf-8")

    def push_plan(self, plan: Plan, filename: str | None = None) -> str:
        """Überträgt einen Plan und gibt den entfernten Dateinamen zurück.

        Ohne ``filename`` wird der Name aus der Plan-Id gebildet — wie in der App.
        """
        self._run(["shell", f"mkdir -p {PLANS_DIR}"])
        filename = (
            _sanitize_filename(filename) if filename else f"{_sanitize(plan.id)}.json"
        )
        with tempfile.TemporaryDirectory() as tmp:
            local = Path(tmp) / filename
            local.write_text(plan.to_json(), encoding="utf-8")
            self._run(["push", str(local), f"{PLANS_DIR}/{filename}"])
        return filename

    def delete_plan(self, filename: str) -> None:
        safe = _sanitize_filename(filename)
        self._run(["shell", f"rm -f {PLANS_DIR}/{safe}"])

    def rename_plan(self, filename: str, new_name: str) -> Plan:
        """Benennt einen Plan auf dem Karoo um. Id und Dateiname bleiben gleich."""
        safe = _sanitize_filename(filename)
        plan = Plan.from_json(self._read_remote(f"{PLANS_DIR}/{safe}"))
        renamed = replace(plan, name=new_name.strip()).with_timestamp_now()
        self.push_plan(renamed, filename=safe)
        return renamed

    def activate_plan(self, plan_id: str) -> str:
        """Aktiviert einen bereits übertragenen Plan.

        Gibt die Antwort des Receivers zurück; beginnt sie mit ``FEHLER``, ist etwas
        schiefgegangen.
        """
        answer = self._broadcast(ACTIVATE_ACTION, ["--es", "planId", plan_id])
        # Ohne data-Feld hat der Receiver nichts zurueckgemeldet — das heisst nicht
        # zwingend Misserfolg, ist aber nicht bestaetigt.
        return answer if answer is not None else "unbestätigt"

    def export_active(self) -> ActiveState:
        """Liest den auf dem Karoo aktiven Stand.

        Die aktive Konfiguration liegt in den Preferences der App, die in der
        Release-Version per adb nicht lesbar sind. Die App schreibt deshalb auf Anfrage
        ein Abbild im Planformat, das hier geholt wird.
        """
        answer = self._broadcast(EXPORT_ACTION, [])
        if answer is None:
            raise AdbError(
                "Die Karoo-App hat nicht geantwortet — ist die aktuelle Version installiert?"
            )
        if answer.startswith("FEHLER"):
            raise AdbError(answer)
        linked = answer.removeprefix("OK:").strip() or None
        try:
            plan = Plan.from_json(self._read_remote(ACTIVE_FILE))
        except PlanFormatError as exc:
            raise AdbError(f"Aktiver Stand nicht lesbar: {exc}") from exc
        return ActiveState(plan, linked)

    def fetch_log(self) -> str:
        """Holt das Fahrtprotokoll der App.

        Die App schreibt es selbst in eine Datei, weil der Ringpuffer des Karoo im
        Fahrbetrieb nur Minuten hält und bei jedem Neustart des Geräts schrumpft.

        @raise AdbError wenn noch kein Protokoll vorliegt.
        """
        parts: list[str] = []
        for name in LOG_FILES:
            try:
                parts.append(self._read_remote(f"{LOG_DIR}/{name}"))
            except AdbError:
                continue  # Datei gibt es (noch) nicht — die andere reicht
        if not parts:
            raise AdbError(
                "Auf dem Karoo liegt noch kein Protokoll. Es entsteht, sobald die "
                "Extension während einer Fahrt läuft."
            )
        return "".join(parts)

    def clear_log(self) -> None:
        self._run(["shell", f"rm -f {LOG_DIR}/pacing*.log"])

    def _broadcast(self, action: str, extras: list[str]) -> str | None:
        """Schickt einen Broadcast an den Receiver der App und liefert dessen Antwort."""
        out = self._run(
            ["shell", "am", "broadcast", "-n", ACTIVATE_COMPONENT, "-a", action, *extras]
        )
        match = re.search(r'data="([^"]*)"', out)
        return match.group(1) if match else None


def _sanitize(raw: str) -> str:
    """Dateinamen wie in ``PlanLibrary.sanitize`` bilden, damit beide Seiten übereinstimmen."""
    cleaned = re.sub(r"[^A-Za-z0-9_-]", "_", raw)[:64]
    return cleaned or "plan"


def _sanitize_filename(raw: str) -> str:
    """Verhindert, dass ein manipulierter Name die Shell-Zeile verlässt."""
    if "/" in raw or ".." in raw or not raw.endswith(".json"):
        raise AdbError(f"Unerwarteter Dateiname: {raw}")
    return raw
