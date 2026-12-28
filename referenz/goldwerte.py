"""Schreibt die Goldwerte, gegen die `LiveGoldwerteTest` die Kotlin-Fassung prüft.

    python referenz/goldwerte.py

Strecken und Leistungen sind ausgedacht, es stecken keine Fahrten echter Personen darin.
"""
import json
from math import pi, sin
from pathlib import Path

from rechenkern import (Arrival, CLIMB_GRADE, ClimbMemory, ClimbTimer, Countdown, Course, Energy, FINE_BETWEEN, FINE_ON_CLIMB, Fuel, GUIDED_SPREAD, Rider, SpeedTable, Supply,
                        TT_FLOOR, TT_GOAL, altitude_factor, burn, climb_limit, grade_share, mean_share, minimum_cp, solve, steady_power, target_at, tt_cap)

ZIEL = Path(__file__).resolve().parent.parent / "karoo-app" / "app" / "src" / "test" / "resources" / "goldwerte_live.json"


def berg():
    """Bergzeitfahren, 9,6 km, rund 600 Hm bis auf 1250 m."""
    d = [30.0 * i for i in range(321)]
    return d, [650 + .0625 * x + 14 * sin(x / 700) + 5 * sin(x / 260) for x in d]


def rund():
    """Rundstrecke, 72 km, zwei lange Anstiege und Wellen."""
    d = [30.0 * i for i in range(2401)]

    def hoehe(x):
        def huegel(ab, bis, hm, ende):
            if x <= ab or x >= ende:
                return 0.0
            return hm * (x - ab) / (bis - ab) if x <= bis else hm * (ende - x) / (ende - bis)
        return 120 + huegel(18_000, 27_000, 520, 36_000) + huegel(52_000, 55_500, 230, 59_000) + 6 * sin(x / 1400) + 2 * sin(x / 330)
    return d, [hoehe(x) for x in d]


def leistung(t):
    """Unruhige Rennleistung mit Antritten."""
    p = 205 + 45 * sin(2 * pi * t / 1900) + 25 * sin(2 * pi * t / 140)
    if t % 610 < 12:
        p += 380
    if t % 1500 > 1430:
        p = 0.0
    return max(p, 0.0)


def bergzeit(r, tafel, c, a, b, art, start, spread, merk):
    """Fährt den Anstieg von `a` bis `b` hinauf: schnell hinein, etwas Gegenwind, ein kurzer Halt, ein GPS-Aussetzer. Je Minute ein Stand.

    `merk` = was die Anstiege davor gelehrt haben, dieser kommt am Ende dazu.
    """
    e, x, v, t, ort, arbeit, steil = Energy(), a, 10.0, 0, a, 0.0, 0.0
    mittel = grade_share((c.edge[int(b / c.ds + .5)] - c.edge[c.cell(a)]) / (b - a), spread) if art == "frei" else mean_share(tafel, c, a, b, start, spread)
    uhr, anzeige, zeilen = ClimbTimer(tafel, start, v, mittel, spread, merk), Countdown(), []
    while x < b - 1:
        e.step(r, leistung(t), 1.0, 1.0); q = e.oxygen / r.cp; grade = c.grade[c.cell(x)]
        steht, fest = 300 <= t < 320, 400 <= t < 425
        v = 0.0 if steht else v + .1 * (.94 / tafel.seconds_per_meter(q, grade) - v)
        x += v; t += 1
        if not fest:                          # sonst steht die gemeldete Position, obwohl gefahren wird
            weg, ort = x - ort, x
        if not steht:
            uhr.advance(0.0 if fest else weg, 1.0, grade, None if art == "blind" else leistung(t - 1) / r.cp)
            if art != "blind" and grade > CLIMB_GRADE:
                arbeit += leistung(t - 1) / r.cp; steil += 1.0
        hm = c.edge[int(b / c.ds + .5)] - c.edge[c.cell(ort)]
        rest = uhr.seconds_left_free(b - ort, hm, v) if art == "frei" else uhr.seconds_left(c, ort, b, v)
        zahl = anzeige.update(rest, 0.0 if steht else 1.0, not fest)
        if t % 60 == 0 or b - x < 30:
            zeilen.append([t, runde(x, 3), runde(uhr.expected(), 7), runde(uhr.real, 3), runde(uhr.model, 4), runde(uhr.pace(), 7), runde(rest, 4), zahl])
    merk.add(uhr, arbeit, steil)
    return {"climb": [runde(a, 6), runde(b, 6)], "kind": art, "start": start, "guided": spread < 1, "mean": runde(mittel, 9), "rows": zeilen,
            "after": [runde(z, 5) for z in (merk.work, merk.seconds, merk.real, merk.model, merk.blind_real, merk.blind_model)]}


def runde(x, n=6):
    return round(x, n)


def main():
    r = Rider()
    tafel = SpeedTable(r)
    aus = {"rider": {"cp": r.cp, "wPrime": r.w_prime, "riderKg": r.rider_kg, "bikeKg": r.mass - r.rider_kg}}
    aus["altitude"] = [[h, runde(altitude_factor(h), 9)] for h in (0, 250, 700, 1250, 1800, 2250, 3000, 4250, 5000)]
    aus["burn"] = [[w, runde(burn(w, r.cp, r.rider_kg), 9)] for w in (0, 80, 150, 210, 250, 330)]
    aus["gradeShare"] = [[g, runde(grade_share(g), 9), runde(grade_share(g, GUIDED_SPREAD), 9)] for g in (-.08, -.03, -.01, 0.0, .0075, .015, .025, .0411, .06, .085, .12, .2)]
    aus["speed"] = [[q, g, runde(tafel.seconds_per_meter(q, g), 9)] for q in (0.0, .333, .62, 1.0, 1.59) for g in (-.21, -.043, 0.0, .0137, .08, .26)]

    aus["roll"] = [[v, q, g, m, *(runde(z, 7) for z in tafel.roll(v, q, g, m))] for v, q, g, m in (
        (10.0, .8, .07, 50.0), (10.0, .8, .07, 900.0), (0.0, 1.0, .06, 200.0), (4.0, .8, 0.0, 150.0), (4.2, .8, -.03, 100.0), (5.0, .5, .12, 50.0), (3.0, 0.0, .05, 40.0), (14.0, .0, .0, 300.0), (9.0, .1, .04, 80.0))]

    aus["countdown"] = []
    for ab, von in ((FINE_ON_CLIMB, 700.0), (FINE_BETWEEN, 330.0)):
        z = Countdown(ab)
        aus["countdown"].append([ab, von, [z.update(max(von - .96 * t + 12 * sin(t / 7), 0.0), 0.0 if 100 <= t < 130 else 1.0) for t in range(int(von))][::3]])

    # Reserve über eine unruhige Fahrt, ohne und mit Höhe
    e, folge = Energy(), []
    for t in range(9000):
        over = e.step(r, leistung(t), 1.0, altitude_factor(200 + t / 6))
        if t % 500 == 499:
            folge.append([t, runde(e.fast, 3), runde(e.slow, 3), runde(e.oxygen, 4), runde(e.fatigue, 7), runde(e.reserve(r), 7), runde(over, 3)])
    aus["energy"] = folge
    e = Energy()
    aus["overdraft"] = [runde(e.step(r, 420.0, 5.0, 1.0), 3) for _ in range(30)]

    aus["courses"] = {}
    for name, (d, h) in (("berg", berg()), ("rund", rund())):
        c = Course(d, h)
        aus["courses"][name] = {"distance": [runde(x, 1) for x in d], "elevation": [runde(x, 1) for x in h]}
        c = Course([runde(x, 1) for x in d], [runde(x, 1) for x in h])     # wie vom Karoo: auf 0,1 m gerundet
        g = aus["courses"][name]
        g.update(cells=c.n, cellLength=runde(c.ds, 9), hillClimb=c.is_hill_climb(), climbs=[[runde(a, 3), runde(b, 3), runde(x, 4)] for a, b, x in c.climbs()],
                 edges=[runde(c.edge[i], 5) for i in range(0, c.n + 1, max(1, c.n // 12))], grades=[runde(c.grade[i], 8) for i in range(0, c.n, max(1, c.n // 12))])

        plaene = []
        for x, z, pace in ((0.0, Energy(), (1.0, 1.0)), (.37 * c.length, Energy(3000, 4500, 230, .4), (.95, 1.04)), (.9 * c.length, Energy(500, 1500, 260, 1.1), (1.0, 1.0)), (.6 * c.length, Energy(9000, 8000, 250, .2), (1.0, 1.0))):
            p = solve(c, tafel, r, z, x, c.length, TT_GOAL, TT_FLOOR, pace)
            plaene.append({"x": runde(x, 3), "state": [z.fast, z.slow, z.oxygen, z.fatigue], "pace": list(pace), "seconds": runde(p.seconds, 4), "watts": runde(p.watts, 5),
                           "target": runde(target_at(c, tafel, r, p, x), 5), "target2": runde(target_at(c, tafel, r, p, x + 700), 5), "cap": runde(tt_cap(240.0, p.watts, p.seconds), 7),
                           "levels": [runde(p.levels[j], 7) for j in range(20, 72, 5)]})
        g["plans"] = plaene
        # Im Zeitfahren nach Vorgabe, sonst frei. Auf der Runde lernt der zweite Anstieg vom ersten.
        g["topTimes"] = []
        for art in ("watt", "blind", "frei"):
            merk = ClimbMemory()
            for (a, b, _), start in zip(c.climbs(), (1.05, .8) if name == "berg" else (.8, .7)):
                g["topTimes"].append(bergzeit(r, tafel, c, a, b, art, merk.power() or start, GUIDED_SPREAD if name == "berg" else 1.0, merk))
        g["limits"] = [[runde(v, 4) for v in climb_limit(c, tafel, r, Energy(1500, 3000, 200, .5), a, b, (1.0, .93))] for a, b, _ in c.climbs()]

    # Ankunft vom Start weg: zwei Minuten ohne Wert vom Leistungsmesser, danach mit der geglätteten eigenen Leistung
    c = Course(aus["courses"]["berg"]["distance"], aus["courses"]["berg"]["elevation"])
    ank, p, x, aus["arrivalStart"] = Arrival(c, tafel), None, 0.0, []
    for t in range(900):
        x += .95 / tafel.seconds_per_meter(leistung(t) / r.cp, c.grade[c.cell(x)])
        if t >= 120:
            p = steady_power(p, leistung(t) / r.cp, 1.0)
        ank.advance(x, 1.0, p)
        if t % 60 == 59:
            aus["arrivalStart"].append([t, runde(x, 4), runde(ank.seconds_left(x), 4), runde(ank.pace(1), 8)])

    # Ankunft und Verpflegung auf der Rundstrecke: Das Tempo folgt der Physik, etwas schneller als allein
    c = Course(aus["courses"]["rund"]["distance"], aus["courses"]["rund"]["elevation"])
    aus["fuel"] = []
    for vorrat, bekannt in ((Supply(), True), (Supply(bottle_carbs=0.0, gels=4), True), (Supply(bottles=3, bottle_ml=500.0, bottle_carbs=70.0, gels=1, gel_carbs=30.0, caffeine_gels=0, max_carbs=60.0), True), (Supply(), False),
                            (Supply(bottles=1, gels=0, gel_carbs=30.0, caffeine_gels=3), True)):
        ank, f, e = Arrival(c, tafel, .95), Fuel(vorrat, r.cp, r.rider_kg), Energy()
        an = c.climbs(); x, t, ereignisse, stand = 0.0, 0, [], []
        while x < c.length - 5 and t < 20_000:
            p = leistung(t); i = c.cell(x); hf = altitude_factor(c.mid[i])
            e.step(r, p, 1.0, hf)
            v = min(.93 / tafel.seconds_per_meter(e.oxygen / r.cp, c.grade[i]), 20.0); x += v; t += 1
            ank.advance(x, 1.0, e.oxygen / r.cp)
            rest = ank.seconds_left(x) if bekannt else None
            vorn = next((a for a in an if a[0] > x), None)
            q = c.grade[c.cell(x):c.cell(x + 200) + 1]
            for was in f.tick(1.0, e.oxygen, rest, e.oxygen < .95 * e.cp(r, hf) and max(q) < .05 and min(q) > -.04 and v < 14, v > 14 or min(q) < -.05,
                              (vorn[0] - x) / v if vorn else None, vorn[2] / .28 if vorn else 0.0):
                ereignisse.append([t, was])
            if t % 1200 == 0:
                stand.append([t, runde(x, 2), runde(ank.seconds_left(x), 3), runde(ank.pace(0), 6), runde(ank.pace(1), 6), runde(f.ml, 4), runde(f.g, 4) if f.g is not None else None, runde(f.burned, 4)])
        aus["fuel"].append({"supply": [vorrat.bottles, vorrat.bottle_ml, vorrat.bottle_carbs, vorrat.gels, vorrat.gel_carbs, vorrat.caffeine_gels, vorrat.max_carbs], "known": bekannt,
                            "sips": vorrat.sips, "perBottle": vorrat.per_bottle, "events": ereignisse, "state": stand, "end": [t, runde(f.eaten, 3), runde(f.drunk, 3), f.portions, f.gels, f.caffeine]})

    verlauf = [(leistung(t) * 1.12, 1.0) for t in range(0, 7200, 5)]
    aus["minimumCp"] = runde(minimum_cp(r, verlauf, 5.0), 4)
    ZIEL.parent.mkdir(parents=True, exist_ok=True)
    ZIEL.write_text(json.dumps(aus, separators=(",", ":")), encoding="utf-8", newline="\n")
    print(f"{ZIEL.name}: {ZIEL.stat().st_size / 1024:.0f} KB")
    for name, g in aus["courses"].items():
        print(name, g["cells"], "Zellen, Bergzeitfahren", g["hillClimb"], g["climbs"], [p["watts"] for p in g["plans"]], g["limits"])
        for z in g["topTimes"]:
            print("  bis oben", z["kind"], z["rows"][0], z["rows"][-1])
    for f in aus["fuel"]:
        print(f["supply"], f["end"], f["events"])
    print("Mindest-CP", aus["minimumCp"], "Overdraft", [x for x in aus["overdraft"] if x][:4])


if __name__ == "__main__":
    main()
