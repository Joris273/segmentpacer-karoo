"""Seite „Profil & Verpflegung“: Leistungswerte, Vorrat und Modus eingeben.

Sie zeigt und liest nur Werte. Grenzen, Texte und Rechnung stehen in ``profil.py``, den Abgleich
mit dem Karoo und das Merken auf dem PC macht ``app.py``.
"""

from __future__ import annotations

import tkinter as tk
from dataclasses import replace
from typing import Callable

import customtkinter as ctk

from .bausteine import (
    CARD_3,
    CARD_4,
    LINE,
    RED_TEXT,
    TEXT_2,
    TEXT_3,
    Choice,
    labeled,
    make_card,
    make_entry,
    make_label,
    make_switch,
)
from .profil import (
    FELDER,
    MODI,
    SCHALTER,
    Profil,
    ProfilFehler,
    dauer_pruefung,
    lies_dauer,
    profil_hinweise,
    vorrat_text,
)

#: Felder je Zeile.
_FAHRER = (("cp", "w_strich", "ftp", "gewicht", "rad"),)
_VORRAT = (("flaschen", "flasche_ml", "flasche_kh"), ("gels", "koffein_gels", "gel_kh", "kh_je_stunde"))


class ProfilSeite(ctk.CTkScrollableFrame):
    """Formular über alle Werte eines :class:`Profil`. ``geaendert`` läuft bei jeder Eingabe."""

    def __init__(self, master, geaendert: Callable[[], None]) -> None:
        super().__init__(
            master, fg_color="transparent", corner_radius=0,
            scrollbar_button_color=CARD_3, scrollbar_button_hover_color=CARD_4,
        )
        self._geaendert = geaendert
        self._laedt = False
        self._gueltig = Profil()  # für Felder, in denen gerade etwas Unlesbares steht
        self._rot: set[str] = set()

        self._werte = {name: tk.StringVar() for name in FELDER}
        self._schalter = {name: tk.BooleanVar() for name in SCHALTER}
        self._eingaben: dict[str, ctk.CTkEntry] = {}
        self._texte: list[ctk.CTkLabel] = []
        #: Nicht Teil des Profils: nur für die Vorratsprüfung hier am PC.
        self.var_dauer = tk.StringVar()

        self.grid_columnconfigure(0, weight=1)
        self._karte_fahrer().grid(row=0, column=0, sticky="ew", pady=(0, 12))
        self._karte_vorrat().grid(row=1, column=0, sticky="ew", pady=(0, 12))
        self._karte_modus().grid(row=2, column=0, sticky="ew")

        for name, var in self._werte.items():
            var.trace_add("write", lambda *_, n=name: self._eingetippt(n))
        for var in (*self._schalter.values(), self.var_dauer):
            var.trace_add("write", lambda *_: self._eingetippt())
        self._parent_canvas.bind("<Configure>", lambda _e: self._passe_an(), add="+")
        self.bind("<Configure>", lambda _e: self._passe_an(), add="+")
        self.zeige(self._gueltig)

    # ------------------------------------------------------------------
    # Aufbau
    # ------------------------------------------------------------------

    def _karte_fahrer(self) -> ctk.CTkFrame:
        card, body = make_card(self, "Profil")
        self._hinweis(
            body,
            "CP ist die Leistung, die du dauerhaft halten kannst, W′ der Vorrat darüber. "
            "Die FTP zählt nur ohne CP.",
        )
        self._raster(body, _FAHRER)
        self.lbl_fahrer = self._ergebnis(body)
        return card

    def _karte_vorrat(self) -> ctk.CTkFrame:
        card, body = make_card(self, "Verpflegung")
        self._hinweis(
            body,
            "Alles, was du auf der Fahrt dabei hast, auch Flaschen, die dir unterwegs gereicht werden.",
        )
        for name, (_, text) in reversed(SCHALTER.items()):
            make_switch(card.head, text, self._schalter[name]).pack(side="right", padx=(24, 0))
        self._raster(body, _VORRAT)
        self.lbl_vorrat = self._ergebnis(body)

        reihe = ctk.CTkFrame(body, fg_color="transparent")
        reihe.pack(fill="x", pady=(10, 0))
        make_label(reihe, "Reicht das für", 13, TEXT_2).pack(side="left")
        make_entry(reihe, self.var_dauer, 64).pack(side="left", padx=8)
        make_label(reihe, "h?", 13, TEXT_2).pack(side="left")
        self.lbl_dauer = make_label(
            reihe, "", 13, TEXT_2, anchor="w", justify="left", wraplength=480
        )
        self.lbl_dauer.pack(side="left", padx=(14, 0))
        return card

    def _karte_modus(self) -> ctk.CTkFrame:
        card, body = make_card(self, "Woher kommt die Wattvorgabe?")
        self.wahl_modus = Choice(
            body, [(key, name) for key, (name, _) in MODI.items()],
            lambda _k: self._eingetippt(), width=140,
        )
        self.wahl_modus.pack(anchor="w")
        self.lbl_modus = self._ergebnis(body)
        return card

    def _hinweis(self, master, text: str) -> None:
        self._textzeile(master, text, 12, TEXT_3).pack(fill="x", pady=(0, 10))

    def _ergebnis(self, master) -> ctk.CTkLabel:
        label = self._textzeile(master, "", 13, TEXT_2)
        label.pack(fill="x", pady=(12, 0))
        return label

    def _textzeile(self, master, text: str, groesse: int, farbe: str) -> ctk.CTkLabel:
        label = make_label(master, text, groesse, farbe, anchor="w", justify="left", wraplength=640)
        self._texte.append(label)
        return label

    def _raster(self, master, zeilen) -> None:
        raster = ctk.CTkFrame(master, fg_color="transparent")
        raster.pack(fill="x")
        raster.grid_columnconfigure(tuple(range(max(map(len, zeilen)))), weight=1, uniform="feld")
        for zeile, namen in enumerate(zeilen):
            for spalte, name in enumerate(namen):
                feld = FELDER[name]
                box = labeled(raster, feld.name)
                box.grid(row=zeile, column=spalte, sticky="w", pady=(12 if zeile else 0, 0))
                eingabe = make_entry(box.inner, self._werte[name], 84)
                eingabe.pack(side="left")
                eingabe.bind("<FocusOut>", lambda _e, n=name: self._verlassen(n))
                self._eingaben[name] = eingabe
                if feld.einheit:
                    make_label(box.inner, feld.einheit, 13, TEXT_2).pack(side="left", padx=(6, 0))

    def _passe_an(self) -> None:
        """Texte so breit wie die Karte, Rollbalken nur, wenn die Seite nicht ins Fenster passt."""
        breite = max(int(self._parent_canvas.winfo_width() / self._get_widget_scaling()) - 40, 200)
        for label in self._texte:
            if label.cget("wraplength") != breite:
                label.configure(wraplength=breite)
        if self.winfo_reqheight() > self._parent_canvas.winfo_height() + 2:
            self._scrollbar.grid()
        else:
            self._scrollbar.grid_remove()

    # ------------------------------------------------------------------
    # Werte
    # ------------------------------------------------------------------

    def zeige(self, profil: Profil) -> None:
        self._laedt = True
        try:
            for name, feld in FELDER.items():
                self._werte[name].set(feld.zeige(getattr(profil, name)))
            for name, var in self._schalter.items():
                var.set(getattr(profil, name))
            self.wahl_modus.set(profil.modus)
        finally:
            self._laedt = False
        self._rot.clear()
        self._male()

    def lies(self) -> tuple[Profil, list[str]]:
        """Die Werte des Formulars und was daran nicht stimmt.

        Für ein unlesbares Feld steht im Profil der letzte gültige Wert.
        """
        werte: dict = {name: var.get() for name, var in self._schalter.items()}
        fehler = []
        for name, feld in FELDER.items():
            try:
                werte[name] = feld.lies(self._werte[name].get())
            except ProfilFehler as exc:
                fehler.append(str(exc))
        self._gueltig = replace(self._gueltig, modus=self.wahl_modus.get(), **werte)
        return self._gueltig, fehler

    def markiere_fehler(self) -> None:
        """Alle ungültigen Felder rot, auch die noch nicht verlassenen."""
        self._rot = {name for name in FELDER if self._fehler(name)}
        self._male()

    # ------------------------------------------------------------------
    # Während der Eingabe
    # ------------------------------------------------------------------

    def _fehler(self, name: str) -> str | None:
        try:
            FELDER[name].lies(self._werte[name].get())
        except ProfilFehler as exc:
            return str(exc)
        return None

    def _eingetippt(self, name: str | None = None) -> None:
        if self._laedt:
            return
        # Rot wird ein Feld erst beim Verlassen: „2“ ist auf dem Weg zu „250“ kein Fehler.
        if name in self._rot and not self._fehler(name):
            self._rot.discard(name)
        self._male()
        self._geaendert()

    def _verlassen(self, name: str) -> None:
        if self._fehler(name):
            self._rot.add(name)
            self._male()

    def _male(self) -> None:
        profil, _ = self.lies()
        for name, eingabe in self._eingaben.items():
            farbe = RED_TEXT if name in self._rot else LINE
            if eingabe.cget("border_color") != farbe:
                eingabe.configure(border_color=farbe)
        self._text(self.lbl_fahrer, _FAHRER, profil_hinweise(profil))
        self._text(self.lbl_vorrat, _VORRAT, [vorrat_text(profil)])
        stunden = lies_dauer(self.var_dauer.get())
        self.lbl_dauer.configure(
            text=dauer_pruefung(profil, stunden) if stunden else "Trag die geplante Dauer ein, etwa 2:30."
        )
        self.lbl_modus.configure(text=MODI[profil.modus][1])

    def _text(self, label: ctk.CTkLabel, zeilen, sonst: list[str]) -> None:
        fehler = [self._fehler(name) for namen in zeilen for name in namen if name in self._rot]
        label.configure(text="\n".join(fehler or sonst), text_color=RED_TEXT if fehler else TEXT_2)
