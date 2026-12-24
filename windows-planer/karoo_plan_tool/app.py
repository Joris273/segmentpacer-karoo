"""Hauptfenster des Planers (CustomTkinter, im Look der Karoo-App).

Hier leben Fenster, Planeditor und der Ablauf mit dem Karoo. Getrennt und einzeln getestet sind
das Profil (``profil.py``, Seite in ``profilseite.py``), das Planformat (``plan.py``), die
Prüfung (``validation.py``), adb (``device.py``) und die rechnende Hilfslogik (``ui_logic.py``).
"""

from __future__ import annotations

import copy
import json
import threading
import time
import tkinter as tk
import uuid
from dataclasses import replace
from pathlib import Path
from tkinter import filedialog
from typing import Callable

import customtkinter as ctk

from . import __version__
from .ablauf import (
    STATT_AUTOMATIK,
    abgleich,
    aktivieren_und_pruefen,
    fehlertext,
    finde_karoo_plan,
    profil_uebertragen_und_pruefen,
    pruefe_ueberschreiben,
    sendedialog_text,
    uebertragen_und_pruefen,
)
from .bausteine import (
    BG,
    CARD,
    CARD_2,
    CARD_3,
    CARD_4,
    F,
    GREEN,
    LINE,
    ORANGE,
    RED,
    RED_TEXT,
    SIDEBAR,
    TEXT,
    TEXT_2,
    TEXT_3,
    YELLOW,
    Choice,
    labeled,
    make_button,
    make_card,
    make_entry,
    make_label,
    make_switch,
    round_rect,
)
from .device import ActiveState, Adb, AdbError, RemotePlan, find_adb, scan_geraete
from .geraete import (
    EMPFOHLENE_APP_VERSION,
    AppStand,
    GeraetStatus,
    app_hinweis,
    ist_aktuell,
    waehle,
)
from .plan import (
    MAX_ALERT_SECONDS,
    MAX_INTERVAL_MINUTES,
    MAX_WINDOW_SECONDS,
    MIN_ALERT_SECONDS,
    MIN_INTERVAL_MINUTES,
    MIN_WINDOW_SECONDS,
    Hydration,
    Nutrition,
    NutritionPoint,
    Plan,
    PlanFormatError,
    Segment,
    Settings,
)
from .profil import MODI, Profil, ProfilFehler, unterschiede
from .profilseite import ProfilSeite
from .protokoll import schreibe_fehler
from .ui_logic import (
    format_km,
    layout_bar,
    parse_int,
    resolve_edited,
    tick_step,
    watts_color,
)
from .validation import has_errors, validate, validate_plan

SETTINGS_FILE = Path.home() / ".segmentpacer-planer.json"

GEL_COLORS = {"NORMAL": "#00897B", "CAFFEINE": "#8E24AA"}
GEL_LABELS = {"NORMAL": "Normal", "CAFFEINE": "Koffein"}

#: Abfrageintervall für angesteckte Geräte (ms) — ohne Gerät öfter, damit ein frisch
#: angesteckter Karoo schnell erscheint.
POLL_DISCONNECTED_MS = 3000
POLL_CONNECTED_MS = 8000


# ----------------------------------------------------------------------
# Hauptfenster
# ----------------------------------------------------------------------


class PlanToolApp(ctk.CTk):
    def __init__(self) -> None:
        ctk.set_appearance_mode("dark")
        super().__init__(fg_color=BG)
        self.title(f"SegmentPacer Planer {__version__}")
        height = max(740, min(960, self.winfo_screenheight() - 90))
        self.geometry(f"1280x{height}")
        self.minsize(1120, 740)

        self.plan = Plan(name="Neuer Plan", settings=Settings())
        self.origin = "default"  # default | new | file | karoo-plan | karoo-active
        self.current_file: Path | None = None
        self.adb_path: str | None = None
        self.devices: dict[str, str] = {}  # Anzeige -> Seriennummer (nur Ziele)
        self.device_models: dict[str, str] = {}  # Seriennummer -> Modell
        self.app_cache: dict[str, AppStand] = {}  # Geräte mit gefundener App
        self.serial: str | None = None
        #: Zähler: erhöht sich bei jedem Gerätewechsel. Antworten aus Hintergrundabfragen
        #: mit einem älteren Zähler werden verworfen.
        self._geraet_gen = 0
        self.remote_plans: list[RemotePlan] = []
        self.active: ActiveState | None = None
        self.active_error: str | None = None
        #: Profil, wie es zuletzt auf dem Karoo stand. Bleibt auch ohne Karoo bekannt.
        self.profil_karoo: Profil | None = None
        #: Vom gerade verbundenen Karoo gelesen, nicht nur erinnert.
        self.profil_gelesen = False
        self._profil_laeuft = False
        #: Zeitstempel des Standes, auf dem die Bearbeitung im Editor beruht (H6).
        self.basis_millis = 0
        self._baseline = ""
        self._loading = False
        self._polling = False
        self._upload_busy = False

        self._build_ui()
        self._load_tool_settings()
        self._show_plan(self.plan, "default", "Neuer Plan — oder Karoo anschließen")
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self.after(300, self._poll_devices)

    # ==================================================================
    # Aufbau
    # ==================================================================

    def _build_ui(self) -> None:
        self.grid_columnconfigure(1, weight=1)
        self.grid_rowconfigure(0, weight=1)
        self._build_sidebar().grid(row=0, column=0, sticky="nsw")

        main = ctk.CTkFrame(self, fg_color=BG, corner_radius=0)
        main.grid(row=0, column=1, sticky="nsew")
        main.grid_columnconfigure(0, weight=1)
        main.grid_rowconfigure(2, weight=1)

        self.head_profile = self._build_profile_header(main)
        self.head_plan = self._build_plan_header(main)
        for head in (self.head_profile, self.head_plan):
            head.grid(row=0, column=0, sticky="ew", padx=28, pady=(22, 6))
        self.tabs = Choice(
            main,
            [
                ("profile", "Profil & Verpflegung"),
                ("pacing", "Fester Plan: Pacing"),
                ("nutrition", "Fester Plan: Trinken & Gels"),
            ],
            self._show_page,
            205,
        )
        self.tabs.grid(row=1, column=0, sticky="w", padx=28, pady=(4, 14))

        pages = ctk.CTkFrame(main, fg_color="transparent")
        pages.grid(row=2, column=0, sticky="nsew", padx=28)
        pages.grid_columnconfigure(0, weight=1)
        pages.grid_rowconfigure(0, weight=1)
        self.page_profile = ProfilSeite(pages, self._update_profile_state)
        self.page_pacing = self._build_pacing_page(pages)
        self.page_nutrition = self._build_nutrition_page(pages)
        for page in (self.page_profile, self.page_pacing, self.page_nutrition):
            page.grid(row=0, column=0, sticky="nsew")

        self._build_footer(main).grid(row=3, column=0, sticky="ew", padx=28, pady=(12, 20))
        self._show_page("profile")

    # ---------------------------- Seitenleiste ----------------------------

    def _build_sidebar(self) -> ctk.CTkFrame:
        side = ctk.CTkFrame(self, fg_color=SIDEBAR, corner_radius=0, width=360)
        side.grid_propagate(False)
        side.grid_columnconfigure(0, weight=1)
        side.grid_rowconfigure(4, weight=1)

        brand = ctk.CTkFrame(side, fg_color="transparent")
        brand.grid(row=0, column=0, sticky="w", padx=22, pady=(24, 16))
        make_label(brand, "KAROO", 13, YELLOW, bold=True).pack(anchor="w")
        make_label(brand, "SegmentPacer", 26, TEXT, bold=True).pack(anchor="w")

        # Verbindung
        conn = ctk.CTkFrame(side, fg_color=CARD, corner_radius=16)
        conn.grid(row=1, column=0, sticky="ew", padx=14, pady=(0, 10))
        row = ctk.CTkFrame(conn, fg_color="transparent")
        row.pack(fill="x", padx=16, pady=(14, 0))
        self.lbl_dot = make_label(row, "●", 18, TEXT_3)
        self.lbl_dot.pack(side="left")
        self.lbl_conn = make_label(row, "Suche Karoo …", 15, TEXT, bold=True)
        self.lbl_conn.pack(side="left", padx=(8, 0))
        self.lbl_conn_sub = make_label(
            conn, "", 12, TEXT_2, justify="left", anchor="w", wraplength=300
        )
        self.lbl_conn_sub.pack(fill="x", padx=16, pady=(2, 0))
        self.menu_device = ctk.CTkOptionMenu(
            conn,
            values=["—"],
            command=self._on_device_chosen,
            width=300,
            height=30,
            font=F(12),
            fg_color=CARD_2,
            button_color=CARD_3,
            button_hover_color=CARD_4,
            dropdown_fg_color=CARD_2,
            text_color=TEXT,
        )
        buttons = ctk.CTkFrame(conn, fg_color="transparent")
        buttons.pack(fill="x", padx=12, pady=(8, 12))
        self._conn_buttons = buttons
        make_button(buttons, "↻  Aktualisieren", self._manual_refresh, "secondary", 150, 30).pack(
            side="left", padx=4
        )
        make_button(buttons, "adb wählen …", self._choose_adb, "ghost", 120, 30).pack(
            side="left", padx=4
        )
        make_button(
            conn, "⤓  Fahrtprotokoll speichern …", self._save_ride_log, "secondary", 300, 30
        ).pack(padx=16, pady=(0, 6))
        make_button(
            conn, "⤓  Diagnoseprotokoll speichern …", self._save_trace_log, "ghost", 300, 28
        ).pack(padx=16, pady=(0, 10))

        # Aktiv
        act = ctk.CTkFrame(side, fg_color=CARD, corner_radius=16)
        act.grid(row=2, column=0, sticky="ew", padx=14, pady=(0, 14))
        make_label(act, "AKTIV AUF DEM KAROO", 11, TEXT_2, bold=True).pack(
            anchor="w", padx=16, pady=(14, 0)
        )
        self.lbl_active_name = make_label(
            act, "—", 19, TEXT, bold=True, anchor="w", justify="left", wraplength=300
        )
        self.lbl_active_name.pack(fill="x", padx=16, pady=(2, 0))
        self.lbl_active_info = make_label(
            act, "Kein Karoo verbunden", 12, TEXT_2, anchor="w", justify="left", wraplength=300
        )
        self.lbl_active_info.pack(fill="x", padx=16)
        self.btn_active_load = make_button(
            act, "In den Editor laden", self._load_active_clicked, "secondary", 180, 30
        )
        self.btn_active_load.pack(anchor="w", padx=16, pady=(10, 14))

        head = ctk.CTkFrame(side, fg_color="transparent")
        head.grid(row=3, column=0, sticky="ew", padx=24, pady=(0, 4))
        make_label(head, "PLÄNE AUF DEM KAROO", 11, TEXT_2, bold=True).pack(side="left")
        self.lbl_plan_count = make_label(head, "", 11, TEXT_3, bold=True)
        self.lbl_plan_count.pack(side="right")

        self.plan_list = ctk.CTkScrollableFrame(
            side,
            fg_color="transparent",
            scrollbar_button_color=CARD_3,
            scrollbar_button_hover_color=CARD_4,
        )
        self.plan_list.grid(row=4, column=0, sticky="nsew", padx=8, pady=(0, 12))
        return side

    # ------------------------------- Kopf -------------------------------

    def _build_profile_header(self, master) -> ctk.CTkFrame:
        head = ctk.CTkFrame(master, fg_color="transparent")
        head.grid_columnconfigure(0, weight=1)
        make_label(head, "Profil & Verpflegung", 28, TEXT, bold=True, height=50).grid(
            row=0, column=0, sticky="w", padx=(11, 0)
        )
        self.lbl_profile_state = make_label(head, "", 12, TEXT_2, anchor="w", justify="left")
        self.lbl_profile_state.grid(row=1, column=0, sticky="w", padx=(6, 0))
        self.btn_profile_load = make_button(
            head, "Werte vom Karoo holen", self._take_profile, "ghost", 180
        )
        self.btn_profile_load.grid(row=0, column=1, rowspan=2, sticky="e")
        return head

    def _build_plan_header(self, master) -> ctk.CTkFrame:
        head = ctk.CTkFrame(master, fg_color="transparent")
        head.grid_columnconfigure(0, weight=1)

        self.var_name = tk.StringVar()
        self.var_name.trace_add("write", lambda *_: self._on_form_changed())
        # Der Name ist direkt editierbar. Ohne Rahmen wirkt er wie eine Überschrift; beim
        # Überfahren und im Fokus zeigt ein Rahmen, dass man hineinschreiben kann.
        name = ctk.CTkEntry(
            head,
            textvariable=self.var_name,
            height=50,
            font=F(28, True),
            fg_color=BG,
            border_width=2,
            border_color=BG,
            corner_radius=10,
            text_color=TEXT,
        )
        name.grid(row=0, column=0, sticky="ew", padx=(0, 16))
        state = {"focus": False}

        def paint(hover: bool) -> None:
            color = YELLOW if state["focus"] else (CARD_3 if hover else BG)
            name.configure(border_color=color)

        def focus(on: bool) -> None:
            state["focus"] = on
            paint(False)

        name.bind("<Enter>", lambda _e: paint(True))
        name.bind("<Leave>", lambda _e: paint(False))
        name.bind("<FocusIn>", lambda _e: focus(True))
        name.bind("<FocusOut>", lambda _e: focus(False))

        info = ctk.CTkFrame(head, fg_color="transparent")
        info.grid(row=1, column=0, sticky="w", padx=(6, 0))
        self.lbl_origin = make_label(info, "", 12, TEXT_2)
        self.lbl_origin.pack(side="left")
        self.lbl_dirty = make_label(info, "", 12, ORANGE, bold=True)
        self.lbl_dirty.pack(side="left", padx=(12, 0))

        files = ctk.CTkFrame(head, fg_color="transparent")
        files.grid(row=0, column=1, rowspan=2, sticky="e")
        make_button(files, "Neu", self._new_plan, "ghost", 70).pack(side="left", padx=3)
        make_button(files, "Öffnen …", self._open_plan, "ghost", 96).pack(side="left", padx=3)
        make_button(files, "Speichern unter …", self._save_plan, "ghost", 150).pack(
            side="left", padx=3
        )
        return head

    # ------------------------------ Pacing ------------------------------

    def _build_pacing_page(self, master) -> ctk.CTkFrame:
        page = ctk.CTkFrame(master, fg_color="transparent")
        page.grid_columnconfigure(0, weight=1)
        page.grid_rowconfigure(2, weight=1)

        card, body = make_card(page, "Einstellungen")
        card.grid(row=0, column=0, sticky="ew", pady=(0, 12))

        self.var_window = tk.StringVar()
        self.var_upper = tk.StringVar()
        self.var_lower = tk.StringVar()
        self.var_debounce = tk.StringVar()
        for var in (self.var_window, self.var_upper, self.var_lower, self.var_debounce):
            var.trace_add("write", lambda *_: self._on_form_changed())

        top = ctk.CTkFrame(body, fg_color="transparent")
        top.pack(fill="x")
        box = labeled(top, "Vergleich der Vorgabe mit")
        box.pack(side="left", padx=(0, 28))
        self.choice_metric = Choice(
            box.inner,
            [
                ("SMOOTHED_3S", "3s Power"),
                ("ROLLING_POWER", "Rolling Power"),
                ("SEGMENT_ROLLING", "Ab Segmentbeginn"),
            ],
            lambda _k: self._on_form_changed(),
            width=120,
        )
        self.choice_metric.pack()
        box = labeled(top, "Distanz-Basis")
        box.pack(side="left")
        self.choice_basis = Choice(
            box.inner,
            [("RIDE_DISTANCE", "Tour (Tacho)"), ("ROUTE_DISTANCE", "Route")],
            lambda _k: self._on_form_changed(),
        )
        self.choice_basis.pack()

        bottom = ctk.CTkFrame(body, fg_color="transparent")
        bottom.pack(fill="x", pady=(14, 0))
        box = labeled(bottom, f"Rolling-Fenster ({MIN_WINDOW_SECONDS}–{MAX_WINDOW_SECONDS} s)")
        box.pack(side="left", padx=(0, 28))
        make_entry(box.inner, self.var_window).pack(side="left")
        make_label(box.inner, "s", 13, TEXT_2).pack(side="left", padx=(6, 10))
        for seconds in (60, 180, 300):
            make_button(
                box.inner, str(seconds), lambda s=seconds: self.var_window.set(str(s)),
                "secondary", 46, 30,
            ).pack(side="left", padx=2)

        box = labeled(bottom, "Toleranz")
        box.pack(side="left", padx=(0, 28))
        make_label(box.inner, "+", 15, TEXT_2, bold=True).pack(side="left", padx=(0, 4))
        make_entry(box.inner, self.var_upper, 60).pack(side="left")
        make_label(box.inner, "W", 13, TEXT_2).pack(side="left", padx=(4, 14))
        make_label(box.inner, "−", 15, TEXT_2, bold=True).pack(side="left", padx=(0, 4))
        make_entry(box.inner, self.var_lower, 60).pack(side="left")
        make_label(box.inner, "W", 13, TEXT_2).pack(side="left", padx=(4, 0))

        box = labeled(bottom, "Debounce")
        box.pack(side="left")
        make_entry(box.inner, self.var_debounce, 60).pack(side="left")
        make_label(box.inner, "s", 13, TEXT_2).pack(side="left", padx=(6, 0))

        card, body = make_card(page, "Streckenprofil")
        card.grid(row=1, column=0, sticky="ew", pady=(0, 12))
        self.canvas_segments = tk.Canvas(body, height=88, bg=CARD, highlightthickness=0)
        self.canvas_segments.pack(fill="x")
        self.canvas_segments.bind("<Configure>", lambda _e: self._draw_segment_bar())

        card, body = make_card(page, "Segmente", ("+  Segment", self._add_segment))
        card.grid(row=2, column=0, sticky="nsew")
        self.list_segments = ctk.CTkScrollableFrame(
            body, fg_color="transparent", scrollbar_button_color=CARD_3
        )
        self.list_segments.pack(fill="both", expand=True)
        self.lbl_segment_issues = make_label(
            body, "", 12, ORANGE, anchor="w", justify="left", wraplength=760
        )
        self.lbl_segment_issues.pack(fill="x", pady=(6, 0))
        return page

    # ---------------------------- Verpflegung ----------------------------

    def _build_nutrition_page(self, master) -> ctk.CTkFrame:
        page = ctk.CTkFrame(master, fg_color="transparent")
        page.grid_columnconfigure(0, weight=1)
        page.grid_rowconfigure(1, weight=1)

        self.var_hyd_enabled = tk.BooleanVar()
        self.var_hyd_interval = tk.StringVar()
        self.var_hyd_seconds = tk.StringVar()
        self.var_hyd_sound = tk.BooleanVar()
        self.var_nut_enabled = tk.BooleanVar()
        self.var_nut_seconds = tk.StringVar()
        self.var_nut_sound = tk.BooleanVar()
        for var in (
            self.var_hyd_enabled, self.var_hyd_interval, self.var_hyd_seconds,
            self.var_hyd_sound, self.var_nut_enabled, self.var_nut_seconds, self.var_nut_sound,
        ):
            var.trace_add("write", lambda *_: self._on_form_changed())

        card, body = make_card(page, "Trink-Erinnerung")
        card.grid(row=0, column=0, sticky="ew", pady=(0, 12))
        row = ctk.CTkFrame(body, fg_color="transparent")
        row.pack(fill="x")
        make_switch(row, "Aktiv", self.var_hyd_enabled).pack(side="left", padx=(0, 28), pady=(18, 0))
        box = labeled(row, f"Intervall ({MIN_INTERVAL_MINUTES}–{MAX_INTERVAL_MINUTES} min)")
        box.pack(side="left", padx=(0, 28))
        make_entry(box.inner, self.var_hyd_interval, 64).pack(side="left")
        make_label(box.inner, "min Fahrzeit", 13, TEXT_2).pack(side="left", padx=(6, 0))
        box = labeled(row, f"Meldung ({MIN_ALERT_SECONDS}–{MAX_ALERT_SECONDS} s)")
        box.pack(side="left", padx=(0, 28))
        make_entry(box.inner, self.var_hyd_seconds, 64).pack(side="left")
        make_label(box.inner, "s", 13, TEXT_2).pack(side="left", padx=(6, 0))
        make_switch(row, "Ton", self.var_hyd_sound).pack(side="left", pady=(18, 0))
        make_label(
            body,
            "Gezählt wird die reine Fahrzeit — Pausen und Auto-Pause zählen nicht mit.",
            12, TEXT_3,
        ).pack(anchor="w", pady=(10, 0))

        card, body = make_card(page, "Gels nach Strecke", ("+  Gel", self._add_point))
        card.grid(row=1, column=0, sticky="nsew")
        row = ctk.CTkFrame(body, fg_color="transparent")
        row.pack(fill="x")
        make_switch(row, "Aktiv", self.var_nut_enabled).pack(side="left", padx=(0, 28), pady=(18, 0))
        box = labeled(row, f"Meldung ({MIN_ALERT_SECONDS}–{MAX_ALERT_SECONDS} s)")
        box.pack(side="left", padx=(0, 28))
        make_entry(box.inner, self.var_nut_seconds, 64).pack(side="left")
        make_label(box.inner, "s", 13, TEXT_2).pack(side="left", padx=(6, 0))
        make_switch(row, "Ton", self.var_nut_sound).pack(side="left", pady=(18, 0))
        legend = ctk.CTkFrame(row, fg_color="transparent")
        legend.pack(side="right", pady=(18, 0))
        for key in ("NORMAL", "CAFFEINE"):
            make_label(legend, "●", 16, GEL_COLORS[key]).pack(side="left", padx=(12, 4))
            make_label(legend, GEL_LABELS[key], 12, TEXT_2).pack(side="left")

        self.canvas_points = tk.Canvas(body, height=70, bg=CARD, highlightthickness=0)
        self.canvas_points.pack(fill="x", pady=(12, 4))
        self.canvas_points.bind("<Configure>", lambda _e: self._draw_point_bar())
        self.list_points = ctk.CTkScrollableFrame(
            body, fg_color="transparent", scrollbar_button_color=CARD_3
        )
        self.list_points.pack(fill="both", expand=True)
        self.lbl_point_issues = make_label(
            body, "", 12, ORANGE, anchor="w", justify="left", wraplength=760
        )
        self.lbl_point_issues.pack(fill="x", pady=(6, 0))
        return page

    # ------------------------------- Fuß -------------------------------

    def _build_footer(self, master) -> ctk.CTkFrame:
        foot = ctk.CTkFrame(master, fg_color="transparent")
        foot.grid_columnconfigure(0, weight=1)
        self.lbl_status = make_label(foot, "Bereit", 12, TEXT_2, anchor="w")
        self.lbl_status.grid(row=0, column=0, sticky="w")
        self.btn_upload = make_button(
            foot,
            "▲   Auf Karoo übertragen und aktivieren",
            self._upload_and_activate,
            "primary",
            width=360,
            height=50,
            font=F(15, True),
        )
        self.btn_profile = make_button(
            foot, "▲   Profil auf den Karoo übertragen", self._send_profile, "primary",
            width=360, height=50, font=F(15, True),
        )
        for button in (self.btn_upload, self.btn_profile):
            button.grid(row=0, column=1, sticky="e")
        return foot

    def _show_page(self, key: str) -> None:
        """Zeigt eine Seite samt Kopf und Knopf. Die übrigen sind auch mit Tab nicht erreichbar."""
        self.tabs.set(key)
        profile = key == "profile"
        for widget, visible in (
            (self.page_profile, profile),
            (self.page_pacing, key == "pacing"),
            (self.page_nutrition, key == "nutrition"),
            (self.head_profile, profile),
            (self.head_plan, not profile),
            (self.btn_profile, profile),
            (self.btn_upload, not profile),
        ):
            if visible:
                widget.grid()
            else:
                widget.grid_remove()

    # ==================================================================
    # Formular <-> Plan
    # ==================================================================

    def _show_plan(self, plan: Plan, origin: str, origin_text: str) -> None:
        """Lädt einen Plan in den Editor und merkt ihn als unveränderten Stand."""
        self.plan = copy.deepcopy(plan)
        self.origin = origin
        self.basis_millis = plan.saved_at_millis
        self.lbl_origin.configure(text=origin_text)
        self._plan_to_form()
        self._baseline = self._snapshot()
        self._update_dirty()

    def _plan_to_form(self) -> None:
        s = self.plan.settings
        self._loading = True
        try:
            self.var_name.set(self.plan.name)
            self.var_window.set(str(s.rolling_window_seconds))
            self.var_upper.set(str(s.upper_tolerance_watts))
            self.var_lower.set(str(s.lower_tolerance_watts))
            self.var_debounce.set(str(s.debounce_seconds))
            self.choice_metric.set(s.reference_metric)
            self.choice_basis.set(s.distance_basis)
            self.var_hyd_enabled.set(s.hydration.enabled)
            self.var_hyd_interval.set(str(s.hydration.interval_minutes))
            self.var_hyd_seconds.set(str(s.hydration.alert_seconds))
            self.var_hyd_sound.set(s.hydration.sound_enabled)
            self.var_nut_enabled.set(s.nutrition.enabled)
            self.var_nut_seconds.set(str(s.nutrition.alert_seconds))
            self.var_nut_sound.set(s.nutrition.sound_enabled)
        finally:
            self._loading = False
        self._refresh_segments()
        self._refresh_points()

    def _collect(self) -> tuple[Plan, list[str]]:
        """Liest das Formular.

        Ungültige Zahlen werden als Fehler gemeldet und behalten bis dahin den bisherigen
        Wert — beim Übertragen führt ein Fehler zum Abbruch, nie zu einem stillen Default.
        """
        errors: list[str] = []
        s = self.plan.settings

        def number(var: tk.StringVar, label: str, low: int, high: int, fallback: int) -> int:
            value = parse_int(var.get())
            if value is None or not low <= value <= high:
                errors.append(f"{label}: bitte eine ganze Zahl von {low} bis {high}")
                return fallback
            return value

        settings = Settings(
            rolling_window_seconds=number(
                self.var_window, "Rolling-Fenster", MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS,
                s.rolling_window_seconds,
            ),
            reference_metric=self.choice_metric.get(),
            distance_basis=self.choice_basis.get(),
            upper_tolerance_watts=number(
                self.var_upper, "Obere Toleranz", 0, 1000, s.upper_tolerance_watts
            ),
            lower_tolerance_watts=number(
                self.var_lower, "Untere Toleranz", 0, 1000, s.lower_tolerance_watts
            ),
            debounce_seconds=number(self.var_debounce, "Debounce", 0, 600, s.debounce_seconds),
            segments=copy.deepcopy(s.segments),
            hydration=Hydration(
                enabled=self.var_hyd_enabled.get(),
                interval_minutes=number(
                    self.var_hyd_interval, "Trink-Intervall", MIN_INTERVAL_MINUTES,
                    MAX_INTERVAL_MINUTES, s.hydration.interval_minutes,
                ),
                alert_seconds=number(
                    self.var_hyd_seconds, "Trink-Meldung", MIN_ALERT_SECONDS,
                    MAX_ALERT_SECONDS, s.hydration.alert_seconds,
                ),
                sound_enabled=self.var_hyd_sound.get(),
            ),
            nutrition=Nutrition(
                enabled=self.var_nut_enabled.get(),
                alert_seconds=number(
                    self.var_nut_seconds, "Gel-Meldung", MIN_ALERT_SECONDS,
                    MAX_ALERT_SECONDS, s.nutrition.alert_seconds,
                ),
                sound_enabled=self.var_nut_sound.get(),
                points=copy.deepcopy(s.nutrition.points),
            ),
        )
        plan = replace(self.plan, name=self.var_name.get().strip(), settings=settings)
        return plan, errors

    def _snapshot(self) -> str:
        plan, _ = self._collect()
        return json.dumps({"name": plan.name, "settings": plan.settings.to_dict()}, sort_keys=True)

    def _is_dirty(self) -> bool:
        return self._snapshot() != self._baseline

    def _update_dirty(self) -> None:
        self.lbl_dirty.configure(text="●  geändert" if self._is_dirty() else "")

    def _on_form_changed(self) -> None:
        if not self._loading:
            self._update_dirty()

    def _confirm_discard(self) -> bool:
        if not self._is_dirty():
            return True
        return ConfirmDialog(
            self,
            "Änderungen verwerfen?",
            "Der Plan im Editor hat Änderungen, die weder gespeichert noch übertragen sind.",
            "Verwerfen",
            danger=True,
        ).ask()

    # ==================================================================
    # Segmente
    # ==================================================================

    def _refresh_segments(self) -> None:
        for child in self.list_segments.winfo_children():
            child.destroy()
        segments = sorted(self.plan.settings.segments, key=lambda s: s.start_km)
        if not segments:
            make_label(
                self.list_segments,
                "Noch keine Segmente. Mit „+ Segment“ legst du das erste an.",
                13, TEXT_3,
            ).pack(anchor="w", pady=8)
        watts = [s.target_watts for s in segments] or [0]
        low, high = min(watts), max(watts)
        for seg in segments:
            row = ctk.CTkFrame(self.list_segments, fg_color=CARD_2, corner_radius=12)
            row.pack(fill="x", pady=3, padx=(0, 6))
            ctk.CTkFrame(
                row, width=8, height=30, corner_radius=4,
                fg_color=watts_color(seg.target_watts, low, high),
            ).pack(side="left", padx=(10, 14), pady=9)
            make_label(
                row, f"{format_km(seg.start_km)} – {format_km(seg.end_km)} km", 14, TEXT,
                width=190, anchor="w",
            ).pack(side="left")
            make_label(
                row, f"{format_km(seg.end_km - seg.start_km)} km", 12, TEXT_2, width=90, anchor="w"
            ).pack(side="left")
            make_label(row, f"{seg.target_watts} W", 17, TEXT, bold=True, width=90, anchor="e").pack(
                side="left"
            )
            # Die W′-Untergrenze steht nur dort, wo eine gesetzt ist — sonst wäre die Liste
            # voller Leerstellen.
            if seg.w_prime_floor_percent is not None:
                ctk.CTkLabel(
                    row,
                    text=f"W′ ≥ {seg.w_prime_floor_percent} %",
                    width=92, height=24, corner_radius=12,
                    fg_color=CARD_3, text_color=TEXT_2, font=F(11, True),
                ).pack(side="left", padx=(12, 0))
            make_button(row, "✕", lambda i=seg.id: self._remove_segment(i), "ghost", 36, 30).pack(
                side="right", padx=(2, 10)
            )
            make_button(row, "Bearbeiten", lambda i=seg.id: self._edit_segment(i), "secondary", 100, 30).pack(
                side="right", padx=2
            )
            row.bind("<Double-Button-1>", lambda _e, i=seg.id: self._edit_segment(i))
        self._draw_segment_bar()
        self._show_issues()

    def _draw_segment_bar(self) -> None:
        c = self.canvas_segments
        c.delete("all")
        width = c.winfo_width()
        if width < 60:
            return
        segments = self.plan.settings.segments
        if not segments:
            c.create_text(
                width / 2, 44, text="Das Streckenprofil erscheint, sobald Segmente angelegt sind.",
                fill=TEXT_3, font=F(12),
            )
            return
        pad, top, height = 4, 10, 48
        usable = width - 2 * pad
        blocks, marks, scale = layout_bar(segments, usable)
        watts = [s.target_watts for s in segments]
        low, high = min(watts), max(watts)
        for block in blocks:
            x0, x1 = pad + block.x0 + 1, pad + block.x1 - 1
            if x1 - x0 < 2:
                continue
            color = watts_color(block.segment.target_watts, low, high)
            round_rect(c, x0, top, x1, top + height, 8, fill=color, outline="")
            if x1 - x0 > 52:
                c.create_text(
                    (x0 + x1) / 2, top + height / 2, text=f"{block.segment.target_watts} W",
                    fill="#000000", font=F(12, True),
                )
        for mark in marks:
            x0, x1 = pad + mark.x0, pad + max(mark.x1, mark.x0 + 3)
            if mark.kind == "gap":
                c.create_rectangle(
                    x0, top, x1, top + height, outline=ORANGE, dash=(4, 3), width=2
                )
            else:
                c.create_rectangle(x0, top - 6, x1, top - 2, fill=RED, outline="")
                c.create_rectangle(x0, top, x1, top + height, outline=RED, width=2)
        axis = top + height + 8
        step = tick_step(scale, usable)
        km = 0.0
        while km <= scale + 1e-9:
            x = pad + usable * km / scale
            c.create_line(x, axis, x, axis + 4, fill=TEXT_3)
            # Kurz vor dem Ende steht die Gesamtlänge — dort keine zweite Zahl.
            if x < width - pad - 48:
                anchor = "nw" if km == 0 else "n"
                c.create_text(x, axis + 6, text=format_km(km), fill=TEXT_2, font=F(10), anchor=anchor)
            km += step
        c.create_text(
            width - pad, axis + 6, text=f"{format_km(scale)} km", fill=TEXT, font=F(10, True),
            anchor="ne",
        )

    def _add_segment(self) -> None:
        last = max((s.end_km for s in self.plan.settings.segments), default=0.0)
        result = SegmentDialog(self, "Segment hinzufügen", last, last + 10.0, 220).ask()
        if result:
            start_km, end_km, watts, floor = result
            self.plan.settings.segments.append(
                Segment(
                    start_km=start_km,
                    end_km=end_km,
                    target_watts=watts,
                    w_prime_floor_percent=floor,
                )
            )
            self._after_list_change()

    def _edit_segment(self, segment_id: str) -> None:
        seg = next((s for s in self.plan.settings.segments if s.id == segment_id), None)
        if seg is None:
            return
        result = SegmentDialog(
            self,
            "Segment bearbeiten",
            seg.start_km,
            seg.end_km,
            seg.target_watts,
            seg.w_prime_floor_percent,
        ).ask()
        if result:
            seg.start_km, seg.end_km, seg.target_watts, seg.w_prime_floor_percent = result
            self._after_list_change()

    def _remove_segment(self, segment_id: str) -> None:
        self.plan.settings.segments = [
            s for s in self.plan.settings.segments if s.id != segment_id
        ]
        self._after_list_change()

    # ==================================================================
    # Verpflegungspunkte
    # ==================================================================

    def _refresh_points(self) -> None:
        for child in self.list_points.winfo_children():
            child.destroy()
        points = sorted(self.plan.settings.nutrition.points, key=lambda p: p.at_km)
        if not points:
            make_label(
                self.list_points, "Noch keine Gels geplant. Mit „+ Gel“ legst du den ersten an.",
                13, TEXT_3,
            ).pack(anchor="w", pady=8)
        for point in points:
            row = ctk.CTkFrame(self.list_points, fg_color=CARD_2, corner_radius=12)
            row.pack(fill="x", pady=3, padx=(0, 6))
            chip = ctk.CTkLabel(
                row, text=GEL_LABELS[point.type], width=84, height=26, corner_radius=13,
                fg_color=GEL_COLORS[point.type], text_color=TEXT, font=F(12, True),
            )
            chip.pack(side="left", padx=(10, 16), pady=9)
            make_label(row, f"bei {format_km(point.at_km)} km", 15, TEXT, bold=True).pack(side="left")
            make_button(row, "✕", lambda i=point.id: self._remove_point(i), "ghost", 36, 30).pack(
                side="right", padx=(2, 10)
            )
            make_button(row, "Bearbeiten", lambda i=point.id: self._edit_point(i), "secondary", 100, 30).pack(
                side="right", padx=2
            )
            row.bind("<Double-Button-1>", lambda _e, i=point.id: self._edit_point(i))
        self._draw_point_bar()
        self._show_issues()

    def _draw_point_bar(self) -> None:
        c = self.canvas_points
        c.delete("all")
        width = c.winfo_width()
        if width < 60:
            return
        points = self.plan.settings.nutrition.points
        ends = [s.end_km for s in self.plan.settings.segments] + [p.at_km for p in points]
        scale = max(ends, default=0.0)
        if not points or scale <= 0:
            c.create_text(
                width / 2, 32, text="Hier erscheinen die Gels auf der Strecke.",
                fill=TEXT_3, font=F(12),
            )
            return
        pad = 14
        usable = width - 2 * pad
        line_y = 26
        round_rect(c, pad, line_y - 3, width - pad, line_y + 3, 3, fill=CARD_3, outline="")
        for point in sorted(points, key=lambda p: p.at_km):
            x = pad + usable * min(point.at_km, scale) / scale
            c.create_oval(
                x - 9, line_y - 9, x + 9, line_y + 9,
                fill=GEL_COLORS[point.type], outline=TEXT, width=2,
            )
            c.create_text(x, line_y + 16, text=format_km(point.at_km), fill=TEXT_2, font=F(10), anchor="n")
        c.create_text(
            width - pad, 4, text=f"{format_km(scale)} km", fill=TEXT, font=F(10, True), anchor="ne"
        )

    def _add_point(self) -> None:
        last = max((p.at_km for p in self.plan.settings.nutrition.points), default=0.0)
        result = PointDialog(self, "Gel hinzufügen", last + 20.0, "NORMAL").ask()
        if result:
            self.plan.settings.nutrition.points.append(NutritionPoint(*result))
            self._after_list_change()

    def _edit_point(self, point_id: str) -> None:
        point = next((p for p in self.plan.settings.nutrition.points if p.id == point_id), None)
        if point is None:
            return
        result = PointDialog(self, "Gel bearbeiten", point.at_km, point.type).ask()
        if result:
            point.at_km, point.type = result
            self._after_list_change()

    def _remove_point(self, point_id: str) -> None:
        self.plan.settings.nutrition.points = [
            p for p in self.plan.settings.nutrition.points if p.id != point_id
        ]
        self._after_list_change()

    def _after_list_change(self) -> None:
        self._refresh_segments()
        self._refresh_points()
        self._update_dirty()

    def _show_issues(self) -> None:
        if not hasattr(self, "lbl_point_issues"):
            return  # Seiten werden noch aufgebaut
        issues = validate(self.plan.settings)
        pacing = [i for i in issues if i.category != "nutrition"]
        food = [i for i in issues if i.category == "nutrition"]
        for label, found in ((self.lbl_segment_issues, pacing), (self.lbl_point_issues, food)):
            text = "\n".join(f"{'✕' if i.is_error else '!'}  {i.message}" for i in found)
            label.configure(text=text, text_color=RED_TEXT if has_errors(found) else ORANGE)

    # ==================================================================
    # Dateien
    # ==================================================================

    def _new_plan(self) -> None:
        if not self._confirm_discard():
            return
        self.current_file = None
        self._show_plan(Plan(name="Neuer Plan", settings=Settings()), "new", "Neuer Plan")
        self._status("Neuer, leerer Plan")

    def _open_plan(self) -> None:
        if not self._confirm_discard():
            return
        path = filedialog.askopenfilename(
            title="Plan öffnen", filetypes=[("Karoo-Plan", "*.json"), ("Alle Dateien", "*.*")]
        )
        if not path:
            return
        try:
            plan = Plan.from_json(Path(path).read_text(encoding="utf-8"))
        except (OSError, PlanFormatError) as exc:
            AlertDialog(self, "Öffnen fehlgeschlagen", str(exc)).ask()
            return
        self.current_file = Path(path)
        self._show_plan(plan, "file", f"Datei: {Path(path).name}")
        self._status(f"Geladen: {Path(path).name}")

    def _save_plan(self) -> None:
        plan, errors = self._collect()
        if errors:
            AlertDialog(self, "Eingaben prüfen", "\n".join(errors)).ask()
            return
        path = filedialog.asksaveasfilename(
            title="Plan speichern",
            defaultextension=".json",
            initialfile=f"{plan.name or 'Plan'}.json",
            filetypes=[("Karoo-Plan", "*.json")],
        )
        if not path:
            return
        try:
            Path(path).write_text(plan.with_timestamp_now().to_json(), encoding="utf-8")
        except OSError as exc:
            AlertDialog(self, "Speichern fehlgeschlagen", str(exc)).ask()
            return
        self.current_file = Path(path)
        self.plan = plan
        self._baseline = self._snapshot()
        self.lbl_origin.configure(text=f"Datei: {Path(path).name}")
        self._update_dirty()
        self._status(f"Gespeichert: {Path(path).name}")

    # ==================================================================
    # Gerät
    # ==================================================================

    def _ensure_adb(self, quiet: bool) -> bool:
        if self.adb_path:
            return True
        try:
            self.adb_path = find_adb()
            return True
        except AdbError as exc:
            self._set_connection(None, str(exc))
            if not quiet:
                AlertDialog(self, "adb fehlt", str(exc)).ask()
            return False

    def _adb(self) -> Adb:
        return Adb(self.adb_path or "adb", self.serial)

    def _safe_after(self, callback: Callable[[], None]) -> None:
        """Audit M6: Verhindert TclError, wenn das Fenster während eines ADB-Threads schließt."""

        def invoke() -> None:
            try:
                if self.winfo_exists():
                    callback()
            except tk.TclError:
                pass

        try:
            if self.winfo_exists():
                self.after(0, invoke)
        except tk.TclError:
            pass

    def _fehlerprotokoll(self) -> Path:
        return SETTINGS_FILE.with_name(".segmentpacer-planer-fehler.log")

    def _background(
        self,
        work: Callable[[], object],
        done: Callable[[object], None],
        error_title: str | None,
        failed: Callable[[str], None] | None = None,
        aufraeumen: Callable[[], None] | None = None,
    ) -> None:
        """Führt adb-Arbeit im Hintergrund aus; Ergebnis und Fehler kommen im UI-Thread an.

        Jede Ausnahme wird gemeldet und mit Traceback ins Fehlerprotokoll geschrieben
        (Audit K6). ``aufraeumen`` läuft am Ende in JEDEM Fall, auch wenn ``done`` selbst
        scheitert — so bleibt etwa der Übertragen-Knopf bedienbar.
        """

        def run() -> None:
            try:
                result = work()
                ok, message = True, ""
            except Exception as exc:  # noqa: BLE001 - jede Ausnahme wird gemeldet
                ok = False
                message = fehlertext(exc)
                if isinstance(exc, (AdbError, PlanFormatError, OSError)):
                    erwartet = message
                else:
                    erwartet = f"Unerwarteter Fehler: {message}\nDetails: {self._fehlerprotokoll()}"
                    schreibe_fehler(self._fehlerprotokoll(), error_title or "Hintergrund", exc)
                message = erwartet

            def ui() -> None:
                try:
                    if ok:
                        done(result)
                        return
                    if failed:
                        failed(message)
                    if error_title:
                        AlertDialog(self, error_title, message).ask()
                except Exception as exc:  # noqa: BLE001 - Oberfläche darf nie stumm abbrechen
                    schreibe_fehler(self._fehlerprotokoll(), "Rückruf", exc)
                    try:
                        AlertDialog(self, error_title or "Fehler", fehlertext(exc)).ask()
                    except Exception:  # noqa: BLE001
                        pass
                finally:
                    if aufraeumen:
                        try:
                            aufraeumen()
                        except Exception as exc:  # noqa: BLE001
                            schreibe_fehler(self._fehlerprotokoll(), "Aufräumen", exc)

            self._safe_after(ui)

        threading.Thread(target=run, daemon=True).start()

    def _poll_devices(self) -> None:
        self._refresh_devices(quiet=True)
        self.after(POLL_CONNECTED_MS if self.serial else POLL_DISCONNECTED_MS, self._poll_devices)

    def _manual_refresh(self) -> None:
        self._refresh_devices(quiet=False, force_reload=True)

    def _refresh_devices(self, quiet: bool, force_reload: bool = False) -> None:
        if self._polling or not self._ensure_adb(quiet):
            return
        self._polling = True
        path = self.adb_path or "adb"
        # Die Hintergrundarbeit bekommt eine Kopie des Caches; übernommen wird im UI-Thread.
        cache = dict(self.app_cache)

        def work():
            return scan_geraete(path, cache, force_reload), cache

        def done(result) -> None:
            statuses, neuer_cache = result
            present = {s.serial for s in statuses if s.state == "device"}
            self.app_cache = {k: v for k, v in neuer_cache.items() if k in present}
            self._apply_devices(statuses, force_reload)

        def failed(message: str) -> None:
            self._set_connection(None, f"adb: {message}")

        def aufraeumen() -> None:
            self._polling = False

        self._background(work, done, None if quiet else "adb", failed, aufraeumen)

    def _apply_devices(self, statuses: list[GeraetStatus], force_reload: bool) -> None:
        """Übernimmt das Ergebnis einer Geräteabfrage. Gewählt wird nur, was die App hat."""
        previous = self.serial
        self.device_models = {s.serial: s.model for s in statuses}
        auswahl = waehle(statuses, previous)
        self.serial = auswahl.serial
        if self.serial != previous:
            self._geraet_gen += 1
            self.profil_gelesen = False
        self.devices = {s.label: s.serial for s in auswahl.waehlbar}
        if len(auswahl.waehlbar) > 1:
            # Mehrere passende Karoos: der Nutzer wählt; keine stille Auswahl.
            labels = list(self.devices)
            self.menu_device.configure(values=labels)
            current = next((k for k, v in self.devices.items() if v == self.serial), None)
            self.menu_device.set(current or "Karoo wählen …")
            self.menu_device.pack(padx=16, pady=(8, 0), before=self._conn_buttons)
        else:
            self.menu_device.pack_forget()
        chosen = next((s for s in statuses if s.serial == self.serial), None)
        model = chosen.model if chosen else None
        problem = None if self.serial else auswahl.meldung
        self._set_connection(model, problem, app=chosen.app if chosen else None)
        if self.serial and (self.serial != previous or force_reload):
            self._reload_device_state()
        elif not self.serial and previous:
            self.remote_plans = []
            self.active = None
            self._render_remote()
            self._render_active()

    def _on_device_chosen(self, label: str) -> None:
        serial = self.devices.get(label)
        if not serial or serial == self.serial:
            return
        # Sofort alles Alte verwerfen: Die Anzeige darf nie den vorherigen Karoo zeigen.
        self.serial = serial
        self._geraet_gen += 1
        self.remote_plans = []
        self.active = None
        self.active_error = None
        self.profil_gelesen = False
        model = self.device_models.get(serial)
        self._set_connection(model, app=self.app_cache.get(serial))
        self._render_remote()
        self._render_active()
        self._reload_device_state()

    def _set_connection(
        self,
        model: str | None,
        problem: str | None = None,
        app: AppStand | None = None,
    ) -> None:
        if model:
            self.lbl_dot.configure(text_color=GREEN)
            self.lbl_conn.configure(text=f"Verbunden · {model}")
            zeilen = [self.serial or ""]
            if app and app.version:
                zeilen[0] += f" · App {app.version}"
            hinweis = app_hinweis(app)
            if hinweis:
                zeilen.append(hinweis)
            self.lbl_conn_sub.configure(text="\n".join(z for z in zeilen if z))
            self.btn_upload.configure(state="normal", fg_color=YELLOW)
        else:
            self.lbl_dot.configure(text_color=ORANGE if problem else TEXT_3)
            self.lbl_conn.configure(text="Kein Karoo verbunden")
            self.lbl_conn_sub.configure(
                text=problem or "Karoo per USB anschließen, USB-Debugging muss an sein."
            )
            self.btn_upload.configure(state="disabled", fg_color=CARD_3)
            self._render_remote()
            self._render_active()
        self._update_profile_state()

    def _reload_device_state(self) -> None:
        self._refresh_remote()
        self._refresh_active()
        self._refresh_profile()

    def _save_ride_log(self) -> None:
        """Holt das Fahrtprotokoll der Extension vom Karoo und legt es am PC ab.

        Es stammt aus der App selbst, nicht aus dem Ringpuffer des Karoo — der hält im
        Fahrbetrieb nur Minuten und schrumpft bei jedem Neustart des Geräts zurück.
        """
        self._save_log(
            fetch=lambda adb: adb.fetch_log(),
            titel="Fahrtprotokoll",
            dateiname=f"segmentpacer-{time.strftime('%Y-%m-%d')}.log",
            fehler="Protokoll konnte nicht geholt werden",
            status="Fahrtprotokoll",
        )

    def _save_trace_log(self) -> None:
        """Holt das Sekundenprotokoll des Testmodus (`diagnostics.log`, Audit M6)."""
        self._save_log(
            fetch=lambda adb: adb.fetch_trace_log(),
            titel="Diagnoseprotokoll",
            dateiname=f"segmentpacer-diagnostics-{time.strftime('%Y-%m-%d')}.log",
            fehler="Diagnoseprotokoll konnte nicht geholt werden",
            status="Diagnoseprotokoll",
        )

    def _save_log(
        self,
        fetch: Callable[[Adb], str],
        titel: str,
        dateiname: str,
        fehler: str,
        status: str,
    ) -> None:
        """Gemeinsamer Ablauf für beide Protokolle: holen, Speicherort wählen, schreiben."""
        if not self.serial:
            AlertDialog(self, "Kein Karoo", "Bitte den Karoo per USB anschließen.").ask()
            return
        adb = self._adb()
        self._status(f"Hole {status} …")

        def done(text) -> None:
            path = filedialog.asksaveasfilename(
                title=f"{titel} speichern",
                defaultextension=".log",
                initialfile=dateiname,
                filetypes=[("Protokoll", "*.log"), ("Alle Dateien", "*.*")],
            )
            if not path:
                self._status("Bereit")
                return
            try:
                Path(path).write_text(str(text), encoding="utf-8")
            except OSError as exc:
                AlertDialog(self, "Speichern fehlgeschlagen", str(exc)).ask()
                return
            lines = str(text).count("\n")
            self._status(f"{status} gespeichert: {Path(path).name} ({lines} Zeilen)")

        self._background(lambda: fetch(adb), done, fehler)

    def _choose_adb(self) -> None:
        path = filedialog.askopenfilename(
            title="adb.exe auswählen", filetypes=[("adb", "adb.exe"), ("Alle", "*.*")]
        )
        if path:
            self.adb_path = path
            self._save_tool_settings()
            self._refresh_devices(quiet=False, force_reload=True)

    # ---------------------------- Plan-Liste ----------------------------

    def _refresh_remote(self) -> None:
        if not self.serial:
            return
        adb = self._adb()
        gen = self._geraet_gen

        def done(plans) -> None:
            if gen != self._geraet_gen:
                return  # inzwischen ein anderer Karoo gewählt
            self.remote_plans = plans
            self._render_remote()

        def failed(m: str) -> None:
            if gen == self._geraet_gen:
                self._status(f"Lesen fehlgeschlagen: {m}")

        self._background(adb.list_plans, done, None, failed)

    def _render_remote(self) -> None:
        for child in self.plan_list.winfo_children():
            child.destroy()
        if not self.serial:
            self.lbl_plan_count.configure(text="")
            make_label(
                self.plan_list, "Sobald ein Karoo verbunden ist, erscheinen hier seine Pläne.",
                12, TEXT_3, wraplength=300, justify="left",
            ).pack(anchor="w", padx=12, pady=8)
            return
        self.lbl_plan_count.configure(text=str(len(self.remote_plans)))
        if not self.remote_plans:
            make_label(
                self.plan_list, "Noch keine Pläne auf dem Karoo.", 12, TEXT_3
            ).pack(anchor="w", padx=12, pady=8)
        # Rechnet der Karoo live, ist auch der verknüpfte Plan nicht aktiv, sondern nur gespeichert.
        active_id = self.active.linked_id if self.active and not self._live_mode() else None
        for entry in self.remote_plans:
            self._plan_card(entry, entry.plan is not None and entry.plan.id == active_id)

    def _plan_card(self, entry: RemotePlan, is_active: bool) -> None:
        card = ctk.CTkFrame(
            self.plan_list, fg_color=CARD, corner_radius=14,
            border_width=2 if is_active else 0, border_color=GREEN,
        )
        card.pack(fill="x", padx=6, pady=5)
        head = ctk.CTkFrame(card, fg_color="transparent")
        head.pack(fill="x", padx=14, pady=(12, 0))
        plan = entry.plan
        make_label(
            head, plan.name if plan else entry.filename, 15, TEXT, bold=True,
            anchor="w", justify="left", wraplength=210,
        ).pack(side="left")
        if is_active:
            make_label(head, "●  aktiv", 12, GREEN, bold=True).pack(side="right")
        if plan is None:
            make_label(
                card, f"Nicht lesbar: {entry.error}", 12, RED_TEXT, anchor="w",
                justify="left", wraplength=290,
            ).pack(fill="x", padx=14)
        else:
            segments = len(plan.settings.segments)
            gels = len(plan.settings.nutrition.points)
            stamp = time.strftime("%d.%m.%Y  %H:%M", time.localtime(plan.saved_at_millis / 1000))
            make_label(
                card, f"{segments} Segmente · {gels} Gels", 12, TEXT_2, anchor="w"
            ).pack(fill="x", padx=14)
            make_label(card, stamp, 11, TEXT_3, anchor="w").pack(fill="x", padx=14)
        buttons = ctk.CTkFrame(card, fg_color="transparent")
        buttons.pack(fill="x", padx=10, pady=(8, 12))
        if plan is not None:
            make_button(buttons, "Laden", lambda: self._load_remote(entry), "secondary", 70, 30).pack(
                side="left", padx=3
            )
            activate = make_button(
                buttons, "Aktivieren", lambda: self._activate_remote(entry), "secondary", 96, 30
            )
            activate.pack(side="left", padx=3)
            if is_active:
                activate.configure(state="disabled")
            make_button(
                buttons, "✎", lambda: self._rename_remote(entry), "secondary", 36, 30, F(16)
            ).pack(
                side="left", padx=3
            )
        make_button(buttons, "✕", lambda: self._delete_remote(entry), "danger", 36, 30).pack(
            side="right", padx=3
        )

    def _load_remote(self, entry: RemotePlan) -> None:
        if entry.plan is None or not self._confirm_discard():
            return
        self.current_file = None
        self._show_plan(entry.plan, "karoo-plan", f"Vom Karoo geladen · {entry.filename}")
        self._show_plan_page()
        self._status(f"„{entry.plan.name}“ vom Karoo geladen")

    def _activate_remote(self, entry: RemotePlan) -> None:
        plan = entry.plan
        if plan is None:
            return
        if not ConfirmDialog(
            self, "Plan aktivieren?",
            f"„{plan.name}“ ersetzt den bisher aktiven Plan auf dem Karoo."
            + (f"\n\n{STATT_AUTOMATIK}" if self._live_mode() else ""),
            "Aktivieren",
        ).ask():
            return
        adb = self._adb()

        def done(name) -> None:
            self._status(f"„{plan.name}“ ist aktiv und geprüft")
            self._reload_device_state()

        self._background(
            lambda: aktivieren_und_pruefen(adb, plan),
            done,
            "Aktivierung fehlgeschlagen",
            lambda _m: self._reload_device_state(),
        )

    def _rename_remote(self, entry: RemotePlan) -> None:
        plan = entry.plan
        if plan is None:
            return
        name = NameDialog(self, "Plan umbenennen", plan.name).ask()
        if not name or name == plan.name:
            return
        if self._name_taken(name, except_id=plan.id):
            AlertDialog(self, "Name vergeben", f"Auf dem Karoo gibt es schon einen Plan „{name}“.").ask()
            return
        adb = self._adb()
        is_active = self.active is not None and self.active.linked_id == plan.id

        def work():
            renamed = adb.rename_plan(entry.filename, name)
            if is_active:
                # Die App führt den Namen des aktiven Plans zusätzlich in ihren
                # Einstellungen; erneutes Aktivieren bringt ihn dort auf Stand und wird
                # zurückgelesen, damit ein Fehlschlag nicht still bleibt. Der Modus bleibt.
                aktivieren_und_pruefen(adb, renamed, modus_behalten=True)
            return renamed

        def done(renamed) -> None:
            if self.plan.id == plan.id:
                was_dirty = self._is_dirty()
                self.plan.name = renamed.name
                self.var_name.set(renamed.name)
                if not was_dirty:
                    self._baseline = self._snapshot()
                self._update_dirty()
            self._status(f"Umbenannt in „{renamed.name}“")
            self._reload_device_state()

        self._background(work, done, "Umbenennen fehlgeschlagen")

    def _delete_remote(self, entry: RemotePlan) -> None:
        label = entry.plan.name if entry.plan else entry.filename
        if not ConfirmDialog(
            self, "Plan löschen?", f"„{label}“ wird unwiderruflich vom Karoo entfernt.",
            "Löschen", danger=True,
        ).ask():
            return
        adb = self._adb()

        def done(_result) -> None:
            self._status(f"„{label}“ gelöscht")
            self._reload_device_state()

        self._background(lambda: adb.delete_plan(entry.filename), done, "Löschen fehlgeschlagen")

    def _name_taken(self, name: str, except_id: str | None) -> bool:
        wanted = name.strip().casefold()
        return any(
            p.plan is not None and p.plan.id != except_id and p.plan.name.strip().casefold() == wanted
            for p in self.remote_plans
        )

    # ---------------------------- Aktiver Stand ----------------------------

    def _refresh_active(self) -> None:
        if not self.serial:
            return
        adb = self._adb()
        gen = self._geraet_gen
        self.lbl_active_info.configure(text="Lese aktiven Stand …")

        def done(state) -> None:
            if gen != self._geraet_gen:
                return  # inzwischen ein anderer Karoo gewählt
            self.active = state
            self.active_error = None
            self._render_active()
            self._render_remote()
            # Automatisch in den Editor — aber nur, wenn dort nichts Eigenes liegt. Eine
            # Meldung nur beim ersten Laden und nur, wenn der Editor offen ist; sonst
            # überschriebe sie etwa „übertragen“.
            if self.origin in ("default", "karoo-active") and not self._is_dirty():
                self._load_active(
                    announce=self.origin == "default" and self.tabs.get() != "profile"
                )

        def failed(message: str) -> None:
            if gen != self._geraet_gen:
                return
            self.active = None
            self.active_error = message
            self._render_active()

        self._background(adb.export_active, done, None, failed)

    def _render_active(self) -> None:
        state = self.active
        if not self.serial:
            self.lbl_active_name.configure(text="—")
            self.lbl_active_info.configure(text="Kein Karoo verbunden")
            self.btn_active_load.configure(state="disabled")
            return
        if state is None:
            self.lbl_active_name.configure(text="—")
            self.lbl_active_info.configure(text=self.active_error or "Lese aktiven Stand …")
            self.btn_active_load.configure(state="disabled")
            return
        settings = state.plan.settings
        summary = f"{len(settings.segments)} Segmente · {len(settings.nutrition.points)} Gels"
        if self._live_mode():
            self.lbl_active_name.configure(text=MODI[self.profil_karoo.modus][0])
            text = "Die Wattvorgabe kommt live aus der Strecke."
            if state.linked_id:
                text += f"\n„{state.plan.name}“ ist gespeichert, wird aber nicht benutzt."
            self.lbl_active_info.configure(text=text)
        elif state.linked_id:
            self.lbl_active_name.configure(text=state.plan.name)
            self.lbl_active_info.configure(text=summary)
        else:
            self.lbl_active_name.configure(text="Kein Plan aktiv")
            self.lbl_active_info.configure(
                text=f"{summary}\nDie Einstellungen gehören zu keinem gespeicherten Plan."
            )
        self.btn_active_load.configure(state="normal")

    def _load_active_clicked(self) -> None:
        if self.active and self._confirm_discard():
            self._load_active()
            self._show_plan_page()

    def _show_plan_page(self) -> None:
        if self.tabs.get() == "profile":
            self._show_page("pacing")

    def _load_active(self, announce: bool = True) -> None:
        state = self.active
        if state is None:
            return
        plan = copy.deepcopy(state.plan)
        if state.linked_id:
            text = "Aktiv auf dem Karoo"
        else:
            # Beim Übertragen wird daraus ein neuer Plan — mit eigener Id statt „active".
            plan = replace(plan, id=str(uuid.uuid4()), name="Aktueller Stand")
            text = "Aktiv auf dem Karoo · gehört zu keinem Plan, wird beim Übertragen ein neuer"
        self.current_file = None
        self._show_plan(plan, "karoo-active", text)
        if announce:
            self._status(f"Aktiven Stand geladen: {plan.name}")

    # ------------------------------ Profil ------------------------------

    def _live_mode(self) -> bool:
        """Der verbundene Karoo rechnet live und fährt nicht nach einem festen Plan."""
        return self.profil_gelesen and self.profil_karoo.modus != "PLAN"

    def _profile_possible(self) -> bool:
        return bool(self.serial) and ist_aktuell(self.app_cache.get(self.serial) or AppStand(None))

    def _update_profile_state(self) -> None:
        """Sagt, ob die Werte im Formular die des Karoo sind, und stellt die Knöpfe danach."""
        profil, _ = self.page_profile.lies()
        anders = unterschiede(self.profil_karoo, profil) if self.profil_karoo else []
        farbe = TEXT_2
        if self.serial and not self._profile_possible():
            text, farbe = f"Profil und Verpflegung braucht die Karoo-App {EMPFOHLENE_APP_VERSION}", ORANGE
        elif self.profil_karoo is None:
            text = "Noch nie übertragen. Die Werte bleiben auf diesem PC gespeichert."
        elif anders:
            liste = ", ".join(anders[:3]) + (f" und {len(anders) - 3} mehr" if len(anders) > 3 else "")
            text, farbe = f"●  Noch nicht übertragen. Auf dem Karoo steht: {liste}", ORANGE
        elif self.profil_gelesen:
            text = "Stimmt mit dem Karoo überein"
        else:
            text = "So steht es seit dem letzten Verbinden auf dem Karoo"
        self.lbl_profile_state.configure(text=text, text_color=farbe)

        bereit = self._profile_possible() and not self._profil_laeuft
        self.btn_profile.configure(
            state="normal" if bereit else "disabled", fg_color=YELLOW if bereit else CARD_3,
            text="Übertrage …" if self._profil_laeuft else "▲   Profil auf den Karoo übertragen",
        )
        self.btn_profile_load.configure(state="normal" if self.profil_gelesen and anders else "disabled")

    def _refresh_profile(self) -> None:
        if not self._profile_possible() or self._profil_laeuft:
            return
        adb = self._adb()
        gen = self._geraet_gen

        def done(karoo) -> None:
            # Läuft inzwischen eine Übertragung, liest sie selbst zurück.
            if gen == self._geraet_gen and not self._profil_laeuft:
                self._apply_profile(karoo)

        def failed(message: str) -> None:
            if gen == self._geraet_gen:
                self._status(f"Profil nicht gelesen: {message}")

        self._background(adb.export_profile, done, None, failed)

    def _apply_profile(self, karoo: Profil) -> None:
        """Der Stand des Karoo ist da. Ins Formular kommt er nur, wenn dort nichts Eigenes steht."""
        hier, fehler = self.page_profile.lies()
        neu = hier if fehler else abgleich(hier, self.profil_karoo, karoo)
        if neu != hier:
            self.page_profile.zeige(neu)
        self.profil_karoo = karoo
        self.profil_gelesen = True
        self._save_tool_settings()
        self._update_profile_state()
        self._render_active()
        self._render_remote()

    def _take_profile(self) -> None:
        if self.profil_karoo:
            self.page_profile.zeige(self.profil_karoo)
            self._save_tool_settings()
            self._update_profile_state()

    def _send_profile(self) -> None:
        if self._profil_laeuft or not self._profile_possible():
            return
        profil, fehler = self.page_profile.lies()
        if fehler:
            self.page_profile.markiere_fehler()
            AlertDialog(self, "Eingaben prüfen", "\n".join(fehler)).ask()
            return
        adb = self._adb()
        gen = self._geraet_gen
        bekannt = self.profil_karoo
        nochmal = {"senden": False}

        def done(ergebnis) -> None:
            gesendet, karoo = ergebnis
            if gen != self._geraet_gen:
                return
            self._apply_profile(karoo)
            if gesendet:
                self._status("Profil und Verpflegung übertragen und geprüft")
                return
            nochmal["senden"] = ConfirmDialog(
                self, "Überschreiben?",
                "Auf dem Karoo wurde inzwischen etwas geändert. Dort steht jetzt: "
                + ", ".join(unterschiede(karoo, profil)),
                "Überschreiben", danger=True,
            ).ask()

        def finish() -> None:
            self._profil_laeuft = False
            self._update_profile_state()
            if nochmal["senden"]:
                self._send_profile()

        def failed(_message: str) -> None:
            self._profil_laeuft = False
            self._refresh_profile()

        self._profil_laeuft = True
        self._update_profile_state()
        self._background(
            lambda: profil_uebertragen_und_pruefen(adb, profil, bekannt),
            done, "Übertragung fehlgeschlagen", failed, finish,
        )

    # ---------------------------- Übertragen ----------------------------

    def _upload_and_activate(self) -> None:
        if self._upload_busy:
            return
        if not self.serial:
            AlertDialog(self, "Kein Karoo", "Bitte den Karoo per USB anschließen.").ask()
            return
        plan, errors = self._collect()
        if errors:
            AlertDialog(self, "Eingaben prüfen", "\n".join(errors)).ask()
            return
        plan = plan.with_timestamp_now()
        issues = validate_plan(plan)
        if has_errors(issues):
            AlertDialog(
                self, "Plan unvollständig",
                "Der Plan wird so nicht übertragen:\n\n"
                + "\n".join(f"•  {i.message}" for i in issues if i.is_error),
            ).ask()
            return
        warnings = [i for i in issues if not i.is_error]
        # Immer zeigen, nicht nur bei Warnungen: Die Zusammenfassung oben verhindert,
        # dass der falsche Plan an den Karoo geht.
        if not ConfirmDialog(
            self,
            "Hinweise vor dem Übertragen" if warnings else "Übertragen?",
            sendedialog_text(plan, warnings, statt_automatik=self._live_mode()),
            "Übertragen",
        ).ask():
            return
        if self._name_taken(plan.name, except_id=plan.id):
            AlertDialog(
                self, "Name vergeben",
                f"Auf dem Karoo gibt es schon einen anderen Plan „{plan.name}“. "
                "Bitte den Plan umbenennen.",
            ).ask()
            return

        adb = self._adb()
        self._upload_busy = True
        self.btn_upload.configure(state="disabled", text="Prüfe Karoo …")
        gestartet = {"senden": False}

        def finish() -> None:
            self._upload_busy = False
            self.btn_upload.configure(
                state="normal" if self.serial else "disabled",
                text="▲   Auf Karoo übertragen und aktivieren",
            )

        def finish_und_neu_lesen() -> None:
            finish()
            self._reload_device_state()

        def sent(_name) -> None:
            self.current_file = None
            self._show_plan(plan, "karoo-active", "Aktiv auf dem Karoo")
            self._status(f"„{plan.name}“ übertragen, aktiviert und geprüft")

        def send() -> None:
            # Zweite Stufe: Übertragen, aktivieren, zurücklesen. Danach gibt der Knopf frei.
            gestartet["senden"] = True
            self.btn_upload.configure(text="Übertrage …")
            self._background(
                lambda: uebertragen_und_pruefen(adb, plan),
                sent,
                "Übertragung fehlgeschlagen",
                None,
                aufraeumen=finish_und_neu_lesen,
            )

        def checked(karoo_plan) -> None:
            # H6: ein neuerer, anderer Stand auf dem Karoo wird nicht still überschrieben.
            frage = pruefe_ueberschreiben(self.basis_millis, plan, karoo_plan)
            if frage and not ConfirmDialog(
                self, "Überschreiben?", frage, "Überschreiben", danger=True
            ).ask():
                self._status("Übertragung abgebrochen")
                return
            send()

        # Erste Stufe: den Stand auf dem Karoo frisch lesen. Schlägt sie fehl oder wird
        # abgebrochen, gibt der Knopf hier frei; sonst übernimmt die zweite Stufe.
        self._background(
            lambda: finde_karoo_plan(adb.list_plans(), plan.id),
            checked,
            "Übertragung fehlgeschlagen",
            None,
            aufraeumen=lambda: None if gestartet["senden"] else finish(),
        )

    # ==================================================================
    # Kleinkram
    # ==================================================================

    def _status(self, text: str) -> None:
        self.lbl_status.configure(text=text)

    def _on_close(self) -> None:
        if self._is_dirty() and not ConfirmDialog(
            self, "Tool beenden?",
            "Der Plan im Editor hat Änderungen, die weder gespeichert noch übertragen sind.",
            "Beenden", danger=True,
        ).ask():
            return
        self._save_tool_settings()
        self.destroy()

    def _load_tool_settings(self) -> None:
        """Pfad zu adb und das Profil vom letzten Mal, auch wenn kein Karoo dranhängt."""
        try:
            data = json.loads(SETTINGS_FILE.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            data = None
        if not isinstance(data, dict):
            data = {}
        self.adb_path = data.get("adbPath") or None
        self.profil_karoo = _gemerktes_profil(data.get("profilKaroo"))
        self.page_profile.zeige(_gemerktes_profil(data.get("profil")) or Profil())
        self.page_profile.var_dauer.set(str(data.get("dauer") or ""))
        self._update_profile_state()

    def _save_tool_settings(self) -> None:
        profil, _ = self.page_profile.lies()
        data = {
            "adbPath": self.adb_path,
            "profil": json.loads(profil.to_json()),
            "profilKaroo": json.loads(self.profil_karoo.to_json()) if self.profil_karoo else None,
            "dauer": self.page_profile.var_dauer.get().strip(),
        }
        neben = SETTINGS_FILE.with_name(SETTINGS_FILE.name + ".tmp")
        try:
            neben.write_text(json.dumps(data, indent=1, ensure_ascii=False), encoding="utf-8")
            neben.replace(SETTINGS_FILE)
        except OSError as exc:
            self._status(f"Die Werte konnten auf diesem PC nicht gespeichert werden: {exc}")


def _gemerktes_profil(daten) -> Profil | None:
    try:
        return Profil.from_json(json.dumps(daten))
    except ProfilFehler:
        return None


# ----------------------------------------------------------------------
# Dialoge
# ----------------------------------------------------------------------


class _Modal(ctk.CTkToplevel):
    """Gemeinsamer Rahmen der Dialoge: dunkel, zentriert, modal."""

    def __init__(self, parent: ctk.CTk, title: str) -> None:
        super().__init__(parent, fg_color=CARD)
        self.parent = parent
        self.title(title)
        self.resizable(False, False)
        self.transient(parent)
        self.result = None
        make_label(self, title, 19, TEXT, bold=True).pack(anchor="w", padx=24, pady=(20, 2))
        self.body = ctk.CTkFrame(self, fg_color="transparent")
        self.body.pack(fill="both", expand=True, padx=24, pady=(8, 6))
        self.lbl_error = make_label(self, "", 12, RED_TEXT, anchor="w", justify="left", wraplength=380)

    def _run(self, ok_text: str, kind: str = "primary", cancel: bool = True, focus=None):
        self.lbl_error.pack(fill="x", padx=24)
        bar = ctk.CTkFrame(self, fg_color="transparent")
        bar.pack(fill="x", padx=24, pady=(8, 20))
        make_button(bar, ok_text, self._ok, kind, 120, 36).pack(side="right")
        if cancel:
            make_button(bar, "Abbrechen", self.destroy, "ghost", 110, 36).pack(
                side="right", padx=(0, 8)
            )
        self.bind("<Return>", lambda _e: self._ok())
        self.bind("<Escape>", lambda _e: self.destroy())

        self.update_idletasks()
        width, height = self.winfo_reqwidth(), self.winfo_reqheight()
        x = self.parent.winfo_rootx() + (self.parent.winfo_width() - width) // 2
        y = self.parent.winfo_rooty() + (self.parent.winfo_height() - height) // 3
        self.geometry(f"+{max(0, x)}+{max(0, y)}")
        self.lift()
        # grab_set scheitert unter Windows, solange das Fenster noch nicht sichtbar ist.
        self.after(120, self._grab)
        if focus is not None:
            self.after(220, focus.focus_set)
        self.wait_window()
        return self.result

    def _grab(self) -> None:
        try:
            self.grab_set()
            self.focus_force()
        except tk.TclError:
            pass

    def _ok(self) -> None:
        self.result = True
        self.destroy()

    def _fail(self, message: str) -> None:
        self.lbl_error.configure(text=message)


class AlertDialog(_Modal):
    def __init__(self, parent, title: str, text: str) -> None:
        super().__init__(parent, title)
        make_label(self.body, text, 13, TEXT_2, justify="left", wraplength=420, anchor="w").pack(
            fill="x"
        )

    def ask(self) -> None:
        self._run("OK", cancel=False)


class ConfirmDialog(_Modal):
    def __init__(self, parent, title: str, text: str, ok_text: str, danger: bool = False) -> None:
        super().__init__(parent, title)
        self._ok_text = ok_text
        self._kind = "danger" if danger else "primary"
        make_label(self.body, text, 13, TEXT_2, justify="left", wraplength=420, anchor="w").pack(
            fill="x"
        )

    def ask(self) -> bool:
        return bool(self._run(self._ok_text, self._kind))


class NameDialog(_Modal):
    def __init__(self, parent, title: str, initial: str) -> None:
        super().__init__(parent, title)
        self.var = tk.StringVar(value=initial)
        self.entry = ctk.CTkEntry(
            self.body, textvariable=self.var, width=360, height=38, font=F(15),
            fg_color=CARD_2, border_color=LINE, text_color=TEXT,
        )
        self.entry.pack(fill="x")

    def ask(self) -> str | None:
        return self._run("Übernehmen", focus=self.entry)

    def _ok(self) -> None:
        name = self.var.get().strip()
        if not name:
            self._fail("Bitte einen Namen eingeben.")
            return
        self.result = name
        self.destroy()


class SegmentDialog(_Modal):
    def __init__(
        self,
        parent,
        title: str,
        start: float,
        end: float,
        watts: int,
        floor_percent: int | None = None,
    ) -> None:
        super().__init__(parent, title)
        self._original = (start, end)
        self._shown = (format_km(start), format_km(end))
        self.var_start = tk.StringVar(value=self._shown[0])
        self.var_end = tk.StringVar(value=self._shown[1])
        self.var_watts = tk.StringVar(value=str(watts))
        self.var_floor = tk.StringVar(value="" if floor_percent is None else str(floor_percent))
        row = ctk.CTkFrame(self.body, fg_color="transparent")
        row.pack(fill="x")
        entries = []
        for label, var, unit in (
            ("Start", self.var_start, "km"), ("Ende", self.var_end, "km"),
            ("Ziel", self.var_watts, "W"),
        ):
            box = labeled(row, label)
            box.pack(side="left", padx=(0, 18))
            entry = make_entry(box.inner, var, 96)
            entry.pack(side="left")
            make_label(box.inner, unit, 13, TEXT_2).pack(side="left", padx=(6, 0))
            entries.append(entry)
        self._first = entries[0]

        box = labeled(self.body, "W′ mindestens (optional)")
        box.pack(anchor="w", pady=(14, 0))
        make_entry(box.inner, self.var_floor, 96).pack(side="left")
        make_label(box.inner, "%", 13, TEXT_2).pack(side="left", padx=(6, 12))
        make_label(
            box.inner, "leer = keine Warnung in diesem Segment", 12, TEXT_3
        ).pack(side="left")

    def ask(self) -> tuple[float, float, int, int | None] | None:
        return self._run("Übernehmen", focus=self._first)

    def _ok(self) -> None:
        # Unverändert gelassene Felder behalten ihren genauen Wert (siehe resolve_edited).
        start = resolve_edited(self._original[0], self._shown[0], self.var_start.get())
        end = resolve_edited(self._original[1], self._shown[1], self.var_end.get())
        watts = parse_int(self.var_watts.get())
        if start is None or end is None or watts is None:
            self._fail("Bitte Zahlen eingeben — Komma oder Punkt sind beide in Ordnung.")
            return
        if start < 0:
            self._fail("Der Start darf nicht negativ sein.")
            return
        if end <= start:
            self._fail("Das Ende muss hinter dem Start liegen.")
            return
        if watts < 0:
            self._fail("Die Zielleistung darf nicht negativ sein.")
            return

        floor_text = self.var_floor.get().strip()
        floor = None
        if floor_text:
            floor = parse_int(floor_text)
            if floor is None or not 1 <= floor <= 100:
                self._fail("Die W′-Untergrenze muss zwischen 1 und 100 % liegen.")
                return

        self.result = (start, end, watts, floor)
        self.destroy()


class PointDialog(_Modal):
    def __init__(self, parent, title: str, km: float, gel_type: str) -> None:
        super().__init__(parent, title)
        self._original = km
        self._shown = format_km(km)
        self.var_km = tk.StringVar(value=self._shown)
        box = labeled(self.body, "Distanz")
        box.pack(anchor="w")
        self._entry = make_entry(box.inner, self.var_km, 110)
        self._entry.pack(side="left")
        make_label(box.inner, "km", 13, TEXT_2).pack(side="left", padx=(6, 0))
        box = labeled(self.body, "Gel")
        box.pack(anchor="w", pady=(14, 0))
        self.choice = Choice(box.inner, [("NORMAL", "Normal"), ("CAFFEINE", "Koffein")], width=120)
        self.choice.pack()
        self.choice.set(gel_type)

    def ask(self) -> tuple[float, str] | None:
        return self._run("Übernehmen", focus=self._entry)

    def _ok(self) -> None:
        km = resolve_edited(self._original, self._shown, self.var_km.get())
        if km is None:
            self._fail("Bitte eine Zahl eingeben.")
            return
        if km < 0:
            self._fail("Die Distanz darf nicht negativ sein.")
            return
        self.result = (km, self.choice.get())
        self.destroy()


def main() -> None:
    PlanToolApp().mainloop()
