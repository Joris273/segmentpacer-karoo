"""Rolling-Schnitt aus dem Testmodus-Protokoll (diagnostics.log) unabhängig nachrechnen.

Aufruf:  python check_rolling.py diagnostics.log

Rechnet aus den aufgenommenen Werten (``buf``) und der Fenster-Uhr (``win``) den Schnitt
über das Fenster aus der Kopfzeile nach und vergleicht mit ``roll`` und ``n``. Ausgewertet
wird erst, wenn ein volles Fenster im Protokoll liegt — Werte von vor dem Einschalten des
Testmodus kennt das Protokoll nicht.
"""
import re
import sys

LINE = re.compile(r"(\S+ \S+) (\w) Trace: (.*)")


def main(path: str) -> None:
    window = None
    first_win = None
    samples = []  # (win_ms, value)
    max_err, worst, checked, count_err = 0.0, None, 0, 0

    for line in open(path, encoding="utf-8"):
        m = LINE.match(line.rstrip("\n"))
        if not m:
            continue
        stamp, _, body = m.groups()
        if body.startswith("HEAD "):
            window = int(dict(p.split("=", 1) for p in body[5:].split(" "))["window"])
            continue
        if window is None:
            continue
        kv = dict(p.split("=", 1) for p in body.split(" "))
        if kv["restart"] == "1":
            samples.clear()
        win_ms = round(float(kv["win"]) * 1000)
        if first_win is None:
            first_win = win_ms
        if kv["buf"] != "-":
            samples.append((win_ms, float(kv["buf"])))
        cutoff = win_ms - window * 1000
        samples = [(t, v) for t, v in samples if t >= cutoff]
        if win_ms - first_win < window * 1000 + 1000:
            continue  # Fenster noch nicht vollständig im Protokoll

        roll = None if kv["roll"] == "-" else float(kv["roll"])
        mine = sum(v for _, v in samples) / len(samples) if samples else None
        if (roll is None) != (mine is None):
            count_err += 1
            continue
        if roll is None:
            continue
        checked += 1
        if int(kv["n"]) != len(samples):
            count_err += 1
        err = abs(roll - mine)
        if err > max_err:
            max_err, worst = err, (stamp, roll, round(mine, 3), kv["n"], len(samples))

    print(f"Fenster={window}s, geprueft: {checked}, max. Abweichung: {max_err:.3f} W ({worst})")
    print(f"Abweichende Wertanzahl/Nullfaelle: {count_err}")


if __name__ == "__main__":
    main(sys.argv[1])
