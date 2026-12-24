"""Anbindung des Karoo über adb.

Der Übertragungsweg wurde am Gerät verifiziert: Per ``adb push`` abgelegte Dateien in
``/sdcard/Android/data/<paket>/files/plans`` bekommen automatisch die UID der App und sind
damit für sie les- und schreibbar.

Aktiviert wird ein Plan über einen Broadcast an ``PlanActivationReceiver`` — dadurch muss
am Karoo nach dem Übertragen nichts mehr angetippt werden. Das Profil geht denselben Weg.
"""

from __future__ import annotations

import hashlib
import os
import re
import shlex
import shutil
import subprocess
import tempfile
from dataclasses import dataclass, replace
from pathlib import Path

from .geraete import AppStand, GeraetStatus
from .plan import Plan, PlanFormatError
from .profil import Profil, ProfilFehler

#: Installationskennung der App (``applicationId``) — bestimmt Datenordner und Actions.
PACKAGE = "de.segmentpacer.karoo"
#: Kotlin-Paket der App-Klassen. Weicht bewusst von der Kennung ab (der Code blieb beim
#: Umbenennen in SegmentPacer unverändert), deshalb nennt die Komponente die volle Klasse.
CODE_PACKAGE = "io.hammerhead.rollingpower"
FILES_DIR = f"/sdcard/Android/data/{PACKAGE}/files"
PLANS_DIR = f"{FILES_DIR}/plans"
ACTIVE_FILE = f"{FILES_DIR}/active.json"
PROFILE_FILE = f"{FILES_DIR}/profil.json"
LOG_DIR = f"{FILES_DIR}/logs"
#: Ältere Datei zuerst, damit das Protokoll durchgehend von vorn nach hinten liest
#: (Namen wie in ``DiagnosticsLog.kt`` der App).
LOG_FILES = ("pacing.1.log", "pacing.log")
#: Sekundenprotokoll des Testmodus (Audit M6).
TRACE_LOG_FILES = ("diagnostics.1.log", "diagnostics.log")
ACTIVATE_ACTION = f"{PACKAGE}.ACTIVATE_PLAN"
EXPORT_ACTION = f"{PACKAGE}.EXPORT_ACTIVE"
SET_PROFILE_ACTION = f"{PACKAGE}.SET_PROFILE"
EXPORT_PROFILE_ACTION = f"{PACKAGE}.EXPORT_PROFILE"
ACTIVATE_COMPONENT = f"{PACKAGE}/{CODE_PACKAGE}.data.PlanActivationReceiver"

#: Id im Abbild, wenn die aktive Konfiguration zu keinem Plan gehört
#: (``PlanActivationReceiver.UNLINKED_ID`` der App).
UNLINKED_ID = "active"

#: Zwischendatei beim Übertragen. Endet bewusst nicht auf ``.json``: Die App und die
#: Planliste sehen nur ``*.json``, eine halbe Datei kann also nie als Plan erscheinen.
PART_SUFFIX = ".part"

#: Ohne Fenster starten — sonst blitzt unter Windows bei jedem Aufruf eine Konsole auf.
_NO_WINDOW = 0x08000000 if os.name == "nt" else 0

_OHNE_PROFIL = (
    "Die Karoo-App hat nicht geantwortet. Profil und Verpflegung gibt es ab Version 2.0 der App."
)

_SHA256_RE = re.compile(r"\b([0-9a-fA-F]{64})\b")
_VERSION_RE = re.compile(r"versionName=(\S+)")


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


def _quote(text: str) -> str:
    return shlex.quote(text)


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
            # adb schreibt auf Windows je nach Meldung in UTF-8; ein unbekanntes Zeichen
            # darf nie den Aufruf abbrechen (Audit K6).
            result = subprocess.run(
                cmd,
                capture_output=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout,
                creationflags=_NO_WINDOW,
            )
        except FileNotFoundError as exc:
            raise AdbError(f"adb nicht ausführbar: {self.adb_path}") from exc
        except subprocess.TimeoutExpired as exc:
            raise AdbError("adb antwortet nicht (Zeitüberschreitung)") from exc
        except OSError as exc:
            raise AdbError(f"adb konnte nicht gestartet werden: {exc}") from exc
        stdout = result.stdout or ""
        stderr = result.stderr or ""
        if result.returncode != 0:
            message = (stderr or stdout).strip()
            raise AdbError(message or f"adb endete mit Code {result.returncode}")
        return stdout

    def device_entries(self) -> list[tuple[str, str, str]]:
        """Alle Geräte aus ``adb devices -l`` als (Seriennummer, Status, Modell).

        Status ist ``device``, ``unauthorized`` (USB-Debugging nicht freigegeben),
        ``offline`` oder etwas anderes, das roh durchgereicht wird.
        """
        out = self._run(["devices", "-l"])
        entries: list[tuple[str, str, str]] = []
        for line in out.splitlines():
            parts = line.split()
            if len(parts) < 2 or line.startswith(("List of", "*")):
                continue
            match = re.search(r"model:(\S+)", line)
            entries.append((parts[0], parts[1], match.group(1) if match else "unbekannt"))
        return entries

    def devices(self) -> list[Device]:
        """Nur die betriebsbereiten Geräte (Status ``device``)."""
        return [
            Device(serial, model)
            for serial, state, model in self.device_entries()
            if state == "device"
        ]

    def app_stand(self) -> AppStand | None:
        """Prüft, ob die SegmentPacer-App auf dem verbundenen Gerät installiert ist.

        ``None``, wenn sie fehlt. Ein Fehler von adb selbst wird weitergereicht, damit
        ein weggezogenes Kabel nicht als „App fehlt“ erscheint.
        """
        # „; true“ macht den Exitcode egal: fehlt das Paket, ist die Ausgabe einfach leer.
        out = self._run(["shell", f"pm path {PACKAGE} 2>/dev/null; true"])
        if "package:" not in out:
            return None
        info = self._run(["shell", f"dumpsys package {PACKAGE} 2>/dev/null; true"])
        match = _VERSION_RE.search(info)
        return AppStand(match.group(1) if match else None)

    # ------------------------------------------------------------------
    # Pläne
    # ------------------------------------------------------------------

    def list_plans(self) -> list[RemotePlan]:
        # 2>/dev/null unterdrueckt die Meldung, wenn der Ordner noch nicht existiert.
        out = self._run(["shell", f"ls -1 {_quote(PLANS_DIR)} 2>/dev/null"])
        names = [n.strip() for n in out.splitlines() if n.strip().endswith(".json")]
        plans: list[RemotePlan] = []
        for name in names:
            # Jede Datei einzeln: Eine defekte Datei darf nie die ganze Liste blockieren (H4).
            try:
                raw = self._read_remote(f"{PLANS_DIR}/{name}")
                plans.append(RemotePlan(name, Plan.from_json(raw)))
            except Exception as exc:  # noqa: BLE001 - jede Datei für sich
                # Defekte Dateien werden angezeigt statt verschwiegen, damit ein
                # beschaedigter Plan nicht kommentarlos aus der Liste verschwindet.
                plans.append(RemotePlan(name, None, str(exc) or type(exc).__name__))
        plans.sort(key=lambda p: p.plan.saved_at_millis if p.plan else 0, reverse=True)
        return plans

    def _read_remote_bytes(self, remote_path: str) -> bytes:
        with tempfile.TemporaryDirectory() as tmp:
            local = Path(tmp) / "plan.json"
            self._run(["pull", remote_path, str(local)])
            return local.read_bytes()

    def _read_remote(self, remote_path: str) -> str:
        data = self._read_remote_bytes(remote_path)
        try:
            # utf-8-sig entfernt ein Byte-Order-Mark, falls eines vorhanden ist.
            return data.decode("utf-8-sig")
        except UnicodeDecodeError as exc:
            raise PlanFormatError("Datei ist nicht UTF-8 kodiert") from exc

    def push_plan(self, plan: Plan, filename: str | None = None) -> str:
        """Überträgt einen Plan und gibt den entfernten Dateinamen zurück.

        Ohne ``filename`` wird der Name aus der Plan-Id gebildet — wie in der App.
        """
        self._run(["shell", f"mkdir -p {_quote(PLANS_DIR)}"])
        filename = (
            _sanitize_filename(filename) if filename else f"{_sanitize(plan.id)}.json"
        )
        self._uebertrage(plan.to_json().encode("utf-8"), f"{PLANS_DIR}/{filename}")
        return filename

    def _uebertrage(self, data: bytes, remote: str) -> None:
        """Schreibt Daten sicher auf den Karoo (Audit M6).

        Ablauf: unter einem Zwischennamen ablegen, Prüfsumme auf dem Gerät mit der lokalen
        vergleichen, erst dann per ``mv`` an den richtigen Namen. Gibt es ``sha256sum``
        auf dem Gerät nicht, wird die Datei zurückgelesen und verglichen.
        """
        part = remote + PART_SUFFIX
        digest = hashlib.sha256(data).hexdigest()
        try:
            with tempfile.TemporaryDirectory() as tmp:
                local = Path(tmp) / "upload.part"
                local.write_bytes(data)  # Bytes, nicht Text: sonst stimmt die Prüfsumme nicht
                self._run(["push", str(local), part])
            remote_digest = self._remote_sha256(part)
            if remote_digest is None:
                ok = self._read_remote_bytes(part) == data
            else:
                ok = remote_digest == digest
            if not ok:
                raise AdbError(
                    "Übertragung unvollständig: Die Prüfsumme auf dem Karoo stimmt nicht. "
                    "Bitte erneut übertragen."
                )
            self._run(["shell", f"mv -f {_quote(part)} {_quote(remote)}"])
        except AdbError:
            self._entferne_still(part)
            raise

    def _remote_sha256(self, remote: str) -> str | None:
        """SHA-256 auf dem Gerät oder ``None``, wenn es ``sha256sum`` dort nicht gibt."""
        try:
            out = self._run(["shell", f"sha256sum {_quote(remote)}"])
        except AdbError:
            return None
        match = _SHA256_RE.search(out)
        return match.group(1).lower() if match else None

    def _entferne_still(self, remote: str) -> None:
        try:
            self._run(["shell", f"rm -f {_quote(remote)}"])
        except AdbError:
            pass  # Aufräumen ist Komfort; der eigentliche Fehler wird weitergereicht

    def delete_plan(self, filename: str) -> None:
        safe = _sanitize_filename(filename)
        remote = f"{PLANS_DIR}/{safe}"
        self._run(["shell", f"rm -f {_quote(remote)}"])

    def rename_plan(self, filename: str, new_name: str) -> Plan:
        """Benennt einen Plan auf dem Karoo um. Id und Dateiname bleiben gleich."""
        safe = _sanitize_filename(filename)
        plan = Plan.from_json(self._read_remote(f"{PLANS_DIR}/{safe}"))
        renamed = replace(plan, name=new_name.strip()).with_timestamp_now()
        self.push_plan(renamed, filename=safe)
        return renamed

    def activate_plan(self, plan_id: str, modus_behalten: bool = False) -> str:
        """Aktiviert einen bereits übertragenen Plan.

        Die App fährt danach nach diesem festen Plan, außer mit ``modus_behalten``. Nur eine Antwort, die mit ``OK:`` beginnt, ist Erfolg. Gibt den Namen aus der
        Antwort zurück. Alles andere wirft :class:`AdbError` mit einem Text für den Nutzer.
        """
        return self._anfrage(
            ACTIVATE_ACTION,
            ["--es", "planId", plan_id, *(["--ez", "keepMode", "true"] if modus_behalten else [])],
            "Die Karoo-App hat nicht geantwortet. Ist die SegmentPacer-App installiert, "
            "aktuell und nicht abgestürzt? Der Plan liegt auf dem Karoo, ist aber "
            "nicht aktiviert.",
        )

    def export_active(self) -> ActiveState:
        """Liest den auf dem Karoo aktiven Stand.

        Die aktive Konfiguration liegt in den Preferences der App, die in der
        Release-Version per adb nicht lesbar sind. Die App schreibt deshalb auf Anfrage
        ein Abbild im Planformat, das hier geholt wird.
        """
        linked = self._anfrage(
            EXPORT_ACTION,
            [],
            "Die Karoo-App hat nicht geantwortet — ist die aktuelle Version installiert?",
        )
        try:
            plan = Plan.from_json(self._read_remote(ACTIVE_FILE))
        except PlanFormatError as exc:
            raise AdbError(f"Aktiver Stand nicht lesbar: {exc}") from exc
        return ActiveState(plan, linked or None)

    # ------------------------------------------------------------------
    # Profil und Verpflegung (ab App 2.0)
    # ------------------------------------------------------------------

    def push_profile(self, profil: Profil) -> None:
        """Überträgt das Profil und lässt es die App übernehmen. Sie prüft alle Werte selbst."""
        self._run(["shell", f"mkdir -p {_quote(FILES_DIR)}"])
        self._uebertrage(profil.to_json().encode("utf-8"), PROFILE_FILE)
        self._anfrage(SET_PROFILE_ACTION, [], _OHNE_PROFIL)

    def export_profile(self) -> Profil:
        """Liest Profil, Verpflegung und Modus, wie sie auf dem Karoo gerade gelten."""
        self._anfrage(EXPORT_PROFILE_ACTION, [], _OHNE_PROFIL)
        try:
            return Profil.from_json(self._read_remote(PROFILE_FILE))
        except (ProfilFehler, PlanFormatError) as exc:
            raise AdbError(f"Das Profil auf dem Karoo ist nicht lesbar: {exc}") from exc

    # ------------------------------------------------------------------
    # Protokolle
    # ------------------------------------------------------------------

    def fetch_log(self) -> str:
        """Holt das Fahrtprotokoll der App.

        Die App schreibt es selbst in eine Datei, weil der Ringpuffer des Karoo im
        Fahrbetrieb nur Minuten hält und bei jedem Neustart des Geräts schrumpft.

        @raise AdbError wenn noch kein Protokoll vorliegt.
        """
        return self._fetch_log_pair(
            LOG_FILES,
            "Auf dem Karoo liegt noch kein Protokoll. Es entsteht, sobald die "
            "Extension während einer Fahrt läuft.",
        )

    def fetch_trace_log(self) -> str:
        """Holt das Sekundenprotokoll des Testmodus (`diagnostics.log`, Audit M6).

        @raise AdbError wenn noch kein Diagnoseprotokoll vorliegt.
        """
        return self._fetch_log_pair(
            TRACE_LOG_FILES,
            "Auf dem Karoo liegt noch kein Diagnoseprotokoll. Es entsteht, wenn "
            "in den Karoo-Einstellungen der Testmodus aktiviert ist.",
        )

    def _fetch_log_pair(self, files: tuple[str, ...], empty_message: str) -> str:
        parts: list[str] = []
        for name in files:
            try:
                parts.append(self._read_remote(f"{LOG_DIR}/{name}"))
            except AdbError:
                continue  # Datei gibt es (noch) nicht — die andere reicht
        if not parts:
            raise AdbError(empty_message)
        return "".join(parts)

    def clear_log(self) -> None:
        self._run(["shell", f"rm -f {_quote(LOG_DIR)}/pacing*.log"])

    def _anfrage(self, action: str, extras: list[str], ohne_antwort: str) -> str:
        """Broadcast mit Pflichtantwort: der Text hinter ``OK:``, alles andere ist ein Fehler."""
        answer = self._broadcast(action, extras)
        if answer is None:
            raise AdbError(ohne_antwort)
        if answer.startswith("OK:"):
            return answer[len("OK:"):].strip()
        if answer.startswith("FEHLER"):
            raise AdbError(answer)
        raise AdbError(f"Unerwartete Antwort der Karoo-App: {answer}")

    def _broadcast(self, action: str, extras: list[str]) -> str | None:
        """Schickt einen Broadcast an den Receiver der App und liefert dessen Antwort.

        Audit M6: `adb shell` verbindet Argumente mit Leerzeichen und übergibt sie an `/bin/sh`.
        Jedes Argument wird per `shlex.quote` geschützt, damit Leerzeichen oder Sonderzeichen
        (z. B. in einer `planId`) niemals von der Android-Shell interpretiert werden.

        Die Antwort steht in ``data="…"``. Sie darf selbst Anführungszeichen enthalten
        (Plannamen), deshalb wird bis zum LETZTEN Anführungszeichen der Zeile gelesen.
        Leer oder fehlend heißt ``None``.
        """
        quoted_extras = [_quote(arg) for arg in extras]
        out = self._run(
            [
                "shell",
                "am",
                "broadcast",
                "-n",
                _quote(ACTIVATE_COMPONENT),
                "-a",
                _quote(action),
                *quoted_extras,
            ]
        )
        for line in out.splitlines():
            start = line.find('data="')
            if start < 0:
                continue
            end = line.rfind('"')
            if end < start + len('data="'):
                return None
            return line[start + len('data="') : end] or None
        return None


def scan_geraete(adb_path: str, cache: dict[str, AppStand], refresh: bool) -> list[GeraetStatus]:
    """Fragt alle angesteckten Geräte ab und prüft, wo die App installiert ist.

    ``cache`` enthält nur Geräte, auf denen die App gefunden wurde (Seriennummer →
    Stand). Ein fehlendes App-Paket wird bei jeder Abfrage neu geprüft; ``refresh=True``
    (manuelles Aktualisieren) verwirft den Cache. Die Funktion ändert ``cache`` — der
    Aufrufer reicht eine Kopie hinein, wenn sie aus einem Hintergrundthread kommt.
    """
    entries = Adb(adb_path).device_entries()
    statuses: list[GeraetStatus] = []
    for serial, state, model in entries:
        app: AppStand | None = None
        if state == "device":
            if not refresh and serial in cache:
                app = cache[serial]
            else:
                try:
                    app = Adb(adb_path, serial).app_stand()
                except AdbError:
                    state = "offline"  # Gerät antwortet nicht mehr — nicht „App fehlt“
                if app is not None:
                    cache[serial] = app
                else:
                    cache.pop(serial, None)
        statuses.append(GeraetStatus(serial, model, state, app))
    return statuses


def _sanitize(raw: str) -> str:
    """Dateinamen wie in ``PlanLibrary.sanitize`` bilden, damit beide Seiten übereinstimmen."""
    cleaned = re.sub(r"[^A-Za-z0-9_-]", "_", raw)[:64]
    return cleaned or "plan"


def _sanitize_filename(raw: str) -> str:
    """Verhindert Pfadausbruch und Steuerzeichen; Leerzeichen/Klammern sind per shlex sicher."""
    if (
        not raw
        or "/" in raw
        or "\\" in raw
        or ".." in raw
        or any(ord(ch) < 32 for ch in raw)
        or not raw.endswith(".json")
    ):
        raise AdbError(f"Unerwarteter Dateiname: {raw}")
    return raw
