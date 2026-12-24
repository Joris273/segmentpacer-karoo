"""Farben, Schrift und Bedienelemente der Oberfläche, im Look der Karoo-App."""

from __future__ import annotations

import tkinter as tk
from typing import Callable

import customtkinter as ctk

# Angelehnt an die Karoo-App (colors.xml) und die Karoo-Oberfläche.
BG = "#121212"
SIDEBAR = "#181818"
CARD = "#1E1E1E"
CARD_2 = "#2A2A2A"
CARD_3 = "#383838"
CARD_4 = "#474747"
LINE = "#3A3A3A"
TEXT = "#FFFFFF"
TEXT_2 = "#A8A8A8"
TEXT_3 = "#6E6E6E"
YELLOW = "#FFE600"
YELLOW_HOVER = "#E6CF00"
GREEN = "#00E676"
ORANGE = "#FF9100"
RED = "#C62828"
RED_HOVER = "#9E1F1F"
#: Für Schrift und Rahmen: Das Rot der Knöpfe ist auf dunklem Grund zu schwach zum Lesen.
RED_TEXT = "#FF7070"

FONT = "Segoe UI"


def F(size: int, bold: bool = False) -> tuple:
    return (FONT, size, "bold") if bold else (FONT, size)


_BUTTON_STYLES = {
    "primary": (YELLOW, YELLOW_HOVER, "#000000"),
    "secondary": (CARD_3, CARD_4, TEXT),
    "danger": (RED, RED_HOVER, TEXT),
    "ghost": ("transparent", CARD_2, TEXT_2),
}


def make_button(
    master,
    text: str,
    command: Callable[[], None],
    kind: str = "secondary",
    width: int = 110,
    height: int = 34,
    font: tuple | None = None,
) -> ctk.CTkButton:
    fg, hover, fg_text = _BUTTON_STYLES[kind]
    return ctk.CTkButton(
        master,
        text=text,
        command=command,
        width=width,
        height=height,
        corner_radius=10,
        fg_color=fg,
        hover_color=hover,
        text_color=fg_text,
        text_color_disabled=TEXT_3,
        font=font or F(13, kind == "primary"),
    )


def make_entry(master, variable: tk.Variable, width: int = 72) -> ctk.CTkEntry:
    return ctk.CTkEntry(
        master,
        textvariable=variable,
        width=width,
        height=34,
        corner_radius=8,
        font=F(14),
        fg_color=CARD_2,
        border_color=LINE,
        border_width=1,
        text_color=TEXT,
        justify="right",
    )


def make_switch(master, text: str, variable: tk.BooleanVar) -> ctk.CTkSwitch:
    return ctk.CTkSwitch(
        master,
        text=text,
        variable=variable,
        onvalue=True,
        offvalue=False,
        font=F(13),
        text_color=TEXT,
        progress_color=YELLOW,
        button_color=TEXT,
        button_hover_color="#E0E0E0",
        fg_color=CARD_3,
    )


def make_label(master, text: str = "", size: int = 13, color: str = TEXT, bold: bool = False, **kw):
    return ctk.CTkLabel(master, text=text, font=F(size, bold), text_color=color, **kw)


def make_card(
    master, title: str | None = None, action: tuple[str, Callable[[], None]] | None = None
) -> tuple[ctk.CTkFrame, ctk.CTkFrame]:
    """Abgerundete Karte mit optionalem Titel und einer Aktion rechts im Titel (``card.head``)."""
    card = ctk.CTkFrame(master, fg_color=CARD, corner_radius=16)
    if title or action:
        head = ctk.CTkFrame(card, fg_color="transparent")
        head.pack(fill="x", padx=18, pady=(14, 0))
        card.head = head  # type: ignore[attr-defined]
        if title:
            make_label(head, title.upper(), 11, TEXT_2, bold=True).pack(side="left")
        if action:
            make_button(head, action[0], action[1], "secondary", width=120, height=30).pack(
                side="right"
            )
    body = ctk.CTkFrame(card, fg_color="transparent")
    body.pack(fill="both", expand=True, padx=18, pady=(8, 16))
    return card, body


def labeled(master, label: str) -> ctk.CTkFrame:
    """Kleines Feld mit Beschriftung darüber; der Inhalt kommt in den zurückgegebenen Rahmen."""
    box = ctk.CTkFrame(master, fg_color="transparent")
    make_label(box, label, 12, TEXT_2).pack(anchor="w")
    inner = ctk.CTkFrame(box, fg_color="transparent")
    inner.pack(anchor="w", pady=(4, 0))
    box.inner = inner  # type: ignore[attr-defined]
    return box


def round_rect(canvas: tk.Canvas, x0, y0, x1, y1, r, **kw):
    r = max(0, min(r, (x1 - x0) / 2, (y1 - y0) / 2))
    points = [
        x0 + r, y0, x1 - r, y0, x1, y0, x1, y0 + r, x1, y1 - r, x1, y1,
        x1 - r, y1, x0 + r, y1, x0, y1, x0, y1 - r, x0, y0 + r, x0, y0,
    ]
    return canvas.create_polygon(points, smooth=True, **kw)


class Choice(ctk.CTkFrame):
    """Umschalter aus mehreren Knöpfen, der gewählte gelb wie am Karoo.

    Eigenbau statt ``CTkSegmentedButton``: Der kennt nur eine Textfarbe — schwarz auf gelb
    und weiß auf dunkelgrau gleichzeitig geht damit nicht.
    """

    def __init__(
        self,
        master,
        options: list[tuple[str, str]],
        command: Callable[[str], None] | None = None,
        width: int = 130,
    ) -> None:
        super().__init__(master, fg_color=CARD_2, corner_radius=10)
        self._command = command
        self._value = options[0][0]
        self._buttons: dict[str, ctk.CTkButton] = {}
        for column, (key, label) in enumerate(options):
            button = ctk.CTkButton(
                self,
                text=label,
                width=width,
                height=30,
                corner_radius=8,
                font=F(13, True),
                command=lambda k=key: self.set(k, notify=True),
            )
            button.grid(row=0, column=column, padx=3, pady=3)
            self._buttons[key] = button
        self._paint()

    def get(self) -> str:
        return self._value

    def set(self, key: str, notify: bool = False) -> None:
        if key not in self._buttons:
            return
        self._value = key
        self._paint()
        if notify and self._command:
            self._command(key)

    def _paint(self) -> None:
        for key, button in self._buttons.items():
            selected = key == self._value
            button.configure(
                fg_color=YELLOW if selected else CARD_2,
                hover_color=YELLOW_HOVER if selected else CARD_3,
                text_color="#000000" if selected else TEXT_2,
            )
