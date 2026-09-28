"""Unabhängige Nachrechnung von W′bal aus dem Testmodus-Protokoll (diagnostics.log).

Aufruf:  python check_wprime.py diagnostics.log

Rechnet jeden Schritt aus dem protokollierten Vorwert, ``wIn`` und ``dt`` nach dem Modell der
Kopfzeile nach (Skiba ODE, Skiba 2012, Bartram) und meldet die größte Abweichung je Schritt.
Prüft zusätzlich, dass als Eingang der 3-s-Wert (sonst der Rohwert) verwendet wurde.
Erwartung: Abweichung im Bereich der Protokollrundung (< 1 J).
"""
import math
import re
import sys

path = sys.argv[1]
cp = w0 = None
model = None
rows = []
for line in open(path, encoding="utf-8"):
    line = line.rstrip("\n")
    m = re.match(r"(\S+ \S+) (\w) Trace: (.*)", line)
    if not m:
        continue
    stamp, level, body = m.groups()
    if body.startswith("HEAD "):
        kv = dict(p.split("=", 1) for p in body[5:].split(" "))
        cp, w0, model = float(kv["cp"]), float(kv["w0"]), kv["model"]
        rows.append(("HEAD", stamp, kv))
        continue
    kv = dict(p.split("=", 1) for p in body.split(" "))
    rows.append(("T", stamp, kv))


def num(v):
    return None if v == "-" else float(v)


def tau(deficit, w0, model):
    if model == "SKIBA_ODE":
        return w0 / deficit
    if model == "SKIBA_2012":
        return 546.0 * math.exp(-0.01 * deficit) + 316.0
    return 2287.2 * deficit ** -0.688


MAX_STEP = 10.0
bal = None
sub_ws = sub_s = 0.0
max_err = 0.0
worst = None
n = 0
p3_mismatch = 0
min_pct = 100.0
depl_s = rec_s = 0
prev_wj = None
for kind, stamp, kv in rows:
    if kind == "HEAD":
        cp, w0, model = float(kv["cp"]), float(kv["w0"]), kv["model"]
        continue
    wj = num(kv["wJ"])
    win, dt = num(kv["wIn"]), num(kv["dt"])
    if wj is None:
        continue
    if bal is None:
        bal = wj  # Startwert übernehmen
        prev_wj = wj
        continue
    # Eingang prüfen: wIn muss 3s-Wert sein, sonst Rohwert (außer Pause: 0)
    p3, p = num(kv["p3"]), num(kv["p"])
    expected_in = p3 if p3 is not None else p
    if kv["ride"] in ("P", "A") and expected_in is None:
        expected_in = 0.0
    if (expected_in is None) != (win is None) or (
        win is not None and abs(win - expected_in) > 0.051
    ):
        p3_mismatch += 1
    # Nachrechnung ausgehend vom GELOGGTEN Vorwert (Schrittfehler, keine Aufsummierung)
    cur = prev_wj
    if win is not None and dt is not None:
        d = min(max(dt, 0.0), MAX_STEP)
        if d > 0:
            if model == "SKIBA_ODE":
                if win > cp:
                    nxt = cur - (win - cp) * d
                elif cp - win > 0:
                    nxt = w0 - (w0 - cur) * math.exp(-d / tau(cp - win, w0, model))
                else:
                    nxt = cur
            else:
                if win < cp:
                    sub_ws += win * d
                    sub_s += d
                decay = math.exp(-d / tau(cp - sub_ws / sub_s, w0, model)) if sub_s > 0 else 1.0
                nxt = w0 - ((w0 - cur) * decay + max(0.0, win - cp) * d)
            cur = max(-w0, min(w0, nxt))
        if win > cp:
            depl_s += 1
        elif win < cp:
            rec_s += 1
    err = abs(cur - wj)
    n += 1
    if err > max_err:
        max_err, worst = err, (stamp, kv["wIn"], kv["dt"], prev_wj, wj, cur)
    min_pct = min(min_pct, num(kv["wPct"]))
    prev_wj = wj

print(f"Modell={model} CP={cp} W0={w0}")
print(f"Schritte geprueft: {n}, davon ueber CP: {depl_s}, unter CP: {rec_s}")
print(f"Max. Abweichung je Schritt: {max_err:.4f} J  (bei {worst})")
print(f"Eingang wIn != 3s/Rohwert: {p3_mismatch} Zeilen")
print(f"Tiefster Stand: {min_pct:.2f} %")
