"""Unabhängige Referenz für die Live-Rechnung der Karoo-App (Paket `io.hammerhead.rollingpower.live`).

Bewusst ohne numpy und ohne Tricks: Jede Zeile soll sich mit den Quellen in `docs/Rechengrundlagen.md` vergleichen lassen.
Die Kotlin-Fassung wird mit `goldwerte.py` gegen diese Datei geprüft. Wer hier etwas ändert, ändert dort dasselbe.

Einheiten: Watt, Sekunden, Meter, Joule, Gramm. `q` ist eine Leistung als Anteil der eingetragenen CP.
"""
from math import exp, floor, sqrt

# --- Reserve (W') ---------------------------------------------------------------------------------------------------------
FAST_SHARE, TAU_FAST, TAU_SLOW, RECOVERY_REFERENCE = .507, 21.5, 388.0, 250.0   # Chorley 2022: gemessen bei CP - 250 W
TAU_OXYGEN = 25.0                # Nachlauf der Sauerstoffaufnahme
CP_LOSS, W_LOSS = .07, .20       # Ermüdung je Stunde an der CP
CP_REFERENCE_HOURS = 1 / 3       # die eingetragene CP gilt für rund 20 Minuten
MIN_W_SHARE = .3
ALTITUDE = ((250.0, 1.0), (1250.0, 1 - 13.0 / 269.9), (2250.0, 1 - 34.9 / 269.9), (3250.0, 1 - 52.3 / 269.9), (4250.0, 1 - 74.0 / 269.9))

# --- Einteilung -------------------------------------------------------------------------------------------------------------
GRAVITY, DRIVETRAIN = 9.81, .975
SPREAD_EXPONENT = 12             # je höher, desto gleichmäßiger wird die Leistung verteilt
Q_MAX, Q_STEP = 1.6, .025
GRADE_MIN, GRADE_MAX, GRADE_STEP = -.20, .25, .005
CLIMB_GRADE = .025               # ab hier zählt ein Abschnitt als bergauf
TT_FLOOR, TT_GOAL = .10, .02     # Zeitfahren: unterwegs nie unter 10 %, im Ziel 2 %
CLIMB_SHARE, CLIMB_RESERVE = .95, .30   # Rennen: 95 % des Möglichen, oben 30 % übrig
SMOOTH_METERS, SMOOTH_POINTS = 300.0, 6
STEADY_TAU = 10.0                # Glättung der eigenen Leistung, wo sie zum gefahrenen Tempo passen muss

# --- Zeit bis oben ----------------------------------------------------------------------------------------------------------
EXPECT_TAU, EXPECT_PRIOR, EXPECT_START = 180.0, 120.0, .80   # erwartete Leistung: Zeitkonstante, Gewicht und Höhe des Startwerts
EXPECT_MIN = .30                              # darunter wäre es schneller zu schieben
# Leistung nach Steigung im Verhältnis zum Schnitt der steilen Stücke: Flach tritt man leichter, steil fester (64 eigene Anstiege).
GRADE_SHARE = ((-.03, .35), (.0075, .65), (.02, .77), (.0325, .90), (.05, .96), (.07, 1.0), (.09, 1.06), (.12, 1.10))
GUIDED_SPREAD = .35                           # wer einer Vorgabe folgt, tritt gleichmäßiger: gemessen in einem Bergzeitfahren
PACE_PRIOR, PACE_RANGE = 900.0, (.7, 1.4)     # Eichung auf den Bergen dieser Fahrt: Gewicht der 1, Grenzen
BLIND_PRIOR, BLIND_RANGE = 120.0, (.6, 1.6)   # dasselbe ohne Leistungsmesser
COUNTDOWN_TAU, COUNTDOWN_CHANGE = 10.0, .6    # Anzeige: Zeitkonstante, Wechsel erst ab diesem Teil eines Schritts
FINE_ON_CLIMB, FINE_BETWEEN = 595.0, 175.0    # darunter in Schritten von 5 s, sonst ganze Minuten; bis zum nächsten Berg ist es ungenauer

# --- Verpflegung ------------------------------------------------------------------------------------------------------------
NEED = ((.75, 0.0), (1.0, 30.0), (1.5, 45.0), (2.0, 60.0), (2.5, 75.0), (3.0, 90.0))   # g/h nach Gesamtdauer in h
PORTION_ML, SIP_ML = 200.0, 50.0
LAST_DRINK, LAST_GEL = 600.0, 1200.0          # Sekunden vor dem Ziel
WAIT_DRINK, WAIT_GEL = 180.0, 300.0           # so lange auf einen günstigen Moment warten
CAFFEINE_FROM, CAFFEINE_LATEST = 4500.0, 2700.0
ML_MIN, ML_MAX, ML_UNKNOWN = 400.0, 800.0, 500.0
BURN_SHARE = .60                              # höchstens dieser Teil des Verbrauchs
STOMACH = 1.15                                # der Magen puffert: in 60 min etwas mehr als die Verträglichkeit
PRIOR_SECONDS, PRIOR_Q = 1200.0, .65


def clamp(x, a, b):
    return min(max(x, a), b)


def linear(table, x):
    if x <= table[0][0]:
        return table[0][1]
    for (a, u), (b, v) in zip(table, table[1:]):
        if x <= b:
            return u + (v - u) * (x - a) / (b - a)
    return table[-1][1]


def altitude_factor(h, strength=1.0):
    return 1 - strength * (1 - linear(ALTITUDE, h))


class Rider:
    def __init__(self, cp=250.0, w_prime=18_000.0, rider_kg=72.0, bike_kg=10.0, cda=.35, crr=.005, altitude=1.0):
        self.cp, self.w_prime, self.rider_kg, self.mass = cp, w_prime, rider_kg, rider_kg + bike_kg
        self.cda, self.crr, self.altitude = cda, crr, altitude
        self.fresh_cp = cp * (1 + CP_LOSS * CP_REFERENCE_HOURS / 2)


class Energy:
    """Energiezustand: verbrauchte Reserve (schneller und langsamer Teil), Sauerstoffaufnahme, Ermüdung."""

    def __init__(self, fast=0.0, slow=0.0, oxygen=0.0, fatigue=0.0):
        self.fast, self.slow, self.oxygen, self.fatigue = fast, slow, oxygen, fatigue

    def copy(self):
        return Energy(self.fast, self.slow, self.oxygen, self.fatigue)

    def cp(self, r, hf):
        return r.fresh_cp * hf * (1 - CP_LOSS * self.fatigue)

    def capacity(self, r):
        return r.w_prime * max(1 - W_LOSS * self.fatigue, MIN_W_SHARE)

    def reserve(self, r):
        return (self.capacity(r) - self.fast - self.slow) / r.w_prime

    def step(self, r, watts, dt, hf, limit=True):
        """Ein Zeitschritt. Rückgabe: Joule, die es laut Rechnung gar nicht mehr gab (dann ist die CP zu niedrig eingetragen)."""
        self.oxygen += (1 - exp(-dt / TAU_OXYGEN)) * (watts - self.oxygen)
        x = max(self.oxygen, 0.0) / r.cp
        self.fatigue += x * x * x * dt / 3600
        cp = self.cp(r, hf); d = watts - cp
        if d > 0:
            self.fast += FAST_SHARE * d * dt
            self.slow += (1 - FAST_SHARE) * d * dt
        elif self.fast + self.slow > 0:
            f = self.fast * exp(d * dt / (RECOVERY_REFERENCE * TAU_FAST))
            s = self.slow * exp(d * dt / (RECOVERY_REFERENCE * TAU_SLOW))
            # Was die noch hohe Sauerstoffaufnahme nach einer Spitze zusätzlich deckt.
            extra = (min(self.oxygen, cp) - watts) * dt - (self.fast + self.slow - f - s)
            if extra > 0:
                g = min(extra, f); f -= g
                s = max(s - (extra - g), 0.0)
            self.fast, self.slow = f, s
        if limit:
            over = self.fast + self.slow - self.capacity(r)
            if over > 0:
                k = self.capacity(r) / (self.fast + self.slow)
                self.fast *= k; self.slow *= k
                return over
        return 0.0


def steady_power(before, now, dt):
    """Eigene Leistung, gerade so weit geglättet, dass sie zum Tempo passt; beginnt beim ersten Wert. Nur beim Fahren aufrufen."""
    return now if before is None else before + (now - before) * (1 - exp(-dt / STEADY_TAU))


def speed(watts, grade, air, r):
    a, b, c = .5 * air * r.cda, r.mass * GRAVITY * (r.crr + grade), DRIVETRAIN * max(watts, 0.0)
    v = 5.0 if grade > .02 else 14.0 if grade < -.02 else 9.0
    for _ in range(30):
        n = v - (a * v * v * v + b * v - c) / max(3 * a * v * v + b, 2.0)
        n = clamp(n, .8, 20.0)
        if abs(n - v) < 1e-4:
            return n
        v = n
    return v


class SpeedTable:
    """Sekunden je Meter nach Steigung und Leistung. Einmal je Profil gerechnet."""

    def __init__(self, r, altitude=400.0):
        self.nq = floor(Q_MAX / Q_STEP + .5) + 1
        self.ng = floor((GRADE_MAX - GRADE_MIN) / GRADE_STEP + .5) + 1
        self.r, self.air = r, 1.225 * exp(-altitude / 8500)
        self.t = [[1 / speed(i * Q_STEP * r.cp, GRADE_MIN + j * GRADE_STEP, self.air, r) for i in range(self.nq)] for j in range(self.ng)]
        self.effort = [(i * Q_STEP) ** SPREAD_EXPONENT for i in range(self.nq)]

    def row(self, grade):
        return clamp((grade - GRADE_MIN) / GRADE_STEP, 0.0, self.ng - 1.0)

    def seconds_per_meter(self, q, grade):
        x = clamp(q / Q_STEP, 0.0, self.nq - 1.001); i = int(x); u = x - i
        y = min(self.row(grade), self.ng - 1.001); j = int(y); w = y - j
        a, b = self.t[j], self.t[j + 1]
        return (1 - w) * (a[i] * (1 - u) + a[i + 1] * u) + w * (b[i] * (1 - u) + b[i + 1] * u)

    def roll(self, v, q, grade, meters):
        """`meters` weit mit gleicher Leistung, ab dem Tempo `v`. Rückgabe: Sekunden und Tempo am Ende.

        Antrieb minus Widerstand ändert die Bewegungsenergie: du/dx = 2/m * (P/v - F - k*u) mit u = v², Hangabtrieb und Rollwiderstand F.
        Ein Schritt ändert u um höchstens ein Viertel und ist nie länger als die Strecke, auf der sich der Unterschied zum Endtempo auf
        ein Drittel verringert. Innerhalb eines Schritts gilt die Kraft als gleichmäßig. Schneller oder langsamer als das Endtempo der
        Tafel wird es nicht.
        """
        end = 1 / self.seconds_per_meter(q, grade); p = DRIVETRAIN * q * self.r.cp; k = .5 * self.air * self.r.cda
        force = self.r.mass * GRAVITY * (self.r.crr + grade)
        v = max(v, 1.0); t = 0.0
        while meters > 0:
            if abs(v - end) < .01 * end:
                return t + meters / end, end
            slope = 2 / self.r.mass * (p / v - force - k * v * v)
            reach = self.r.mass / (p / v ** 3 + 2 * k); h = min(meters, reach, .25 * v * v / max(abs(slope), 1e-9))
            u = v * v + slope * reach * (1 - exp(-h / reach))
            n = max(sqrt(u), end) if v > end else min(sqrt(u), end)
            t += 2 * h / (v + n); v = n; meters -= h
        return t, v

    def levels(self, lam):
        """Leistung je Steigung, die Zeit und Anstrengung im Verhältnis `lam` abwägt."""
        out = []
        for t in self.t:
            bi, bk = 0, 1e18
            for i in range(self.nq):
                k = t[i] * (1 + lam * self.effort[i])
                if k < bk:
                    bi, bk = i, k
            v = 0.0
            if 0 < bi < self.nq - 1:
                a = t[bi - 1] * (1 + lam * self.effort[bi - 1]); c = t[bi + 1] * (1 + lam * self.effort[bi + 1])
                d = a - 2 * bk + c
                if d > 1e-12:
                    v = clamp(.5 * (a - c) / d, -.5, .5)
            out.append((bi + v) * Q_STEP)
        return out


class Course:
    """Höhenprofil auf einem gleichmäßigen Raster, geglättet."""
    FINE, SIGMA = 10.0, 60.0

    def __init__(self, dist, elev):
        self.length = dist[-1]
        step = 50.0 if self.length <= 40_000 else 100.0
        self.n = max(2, floor(self.length / step + .5)); self.ds = self.length / self.n
        m = int(self.length / self.FINE) + 2
        raw = []; k = 0
        for i in range(m):
            x = min(i * self.FINE, self.length)
            while k < len(dist) - 2 and dist[k + 1] < x:
                k += 1
            d = dist[k + 1] - dist[k]
            raw.append(elev[k] if d <= 0 else elev[k] + (elev[k + 1] - elev[k]) * clamp((x - dist[k]) / d, 0.0, 1.0))
        w = int(4 * self.SIGMA / self.FINE)
        kernel = [exp(-.5 * (j * self.FINE / self.SIGMA) ** 2) for j in range(-w, w + 1)]; total = sum(kernel)
        self.edge = []
        for i in range(self.n + 1):
            c = min(floor(i * self.ds / self.FINE + .5), m - 1)
            self.edge.append(sum(kernel[j + w] * raw[int(clamp(c + j, 0, m - 1))] for j in range(-w, w + 1)) / total)
        self.mid = [(a + b) / 2 for a, b in zip(self.edge, self.edge[1:])]
        self.grade = [(b - a) / self.ds for a, b in zip(self.edge, self.edge[1:])]

    def cell(self, x):
        return int(clamp(int(x / self.ds), 0, self.n - 1))

    def climbs(self, min_gain=25.0, min_length=400.0, min_grade=.03, dip=12.0, dip_share=.12, flat=1200.0):
        """Anstiege als (Beginn, Ende, Höhenmeter)."""
        h, ds, out, i = self.edge, self.ds, [], 0
        while i < self.n:
            low = top = j = i
            while j < self.n:
                j += 1
                if h[j] < h[low] and h[top] - h[low] < min_gain / 2:
                    low = top = j
                elif h[j] > h[top] + .5:
                    top = j
                elif h[top] - h[j] > max(dip, dip_share * (h[top] - h[low])) or (j - top) * ds > flat:
                    break
            if h[top] - h[low] >= min_gain:
                a, b, w = low, top, max(1, int(300 / ds))
                while b - a > 2 * w and (h[a + w] - h[a]) / (w * ds) < .02:
                    a += 1
                while b - a > 2 * w and (h[b] - h[b - w]) / (w * ds) < .02:
                    b -= 1
                length, gain = (b - a) * ds, h[b] - h[a]
                if length >= min_length and gain >= min_gain and gain / length >= min_grade:
                    out.append((a * ds, b * ds, gain))
            i = max(top, i + 1)
        return out

    def is_hill_climb(self):
        gain = sum(max(b - a, 0.0) for a, b in zip(self.edge, self.edge[1:])); net = self.edge[-1] - self.edge[0]
        return net >= 100 and net >= .8 * gain and net / self.length >= .025


class Plan:
    """Ergebnis der Suche: Leistung je Steigungsstufe, Zeit, mittlere Leistung."""

    def __init__(self, levels, seconds, watts, end):
        self.levels, self.seconds, self.watts, self.end = levels, seconds, watts, end


def ride(course, table, r, energy, x0, x1, levels, pace=(1.0, 1.0)):
    """Fährt gedanklich von x0 bis x1. Rückgabe: tiefste Reserve unterwegs, Reserve am Ende, Zeit, mittlere Leistung, Endzustand."""
    z = energy.copy(); i = course.cell(x0)
    x, t, work, low = x0, 0.0, 0.0, 1.0
    while x < x1 - .5 and i < course.n:
        e = min((i + 1) * course.ds, x1); hf = altitude_factor(course.mid[i], r.altitude); grade = course.grade[i]
        q = levels[int(table.row(grade) + .5)] * hf
        dt = (e - x) * table.seconds_per_meter(q, grade) * pace[1 if grade > CLIMB_GRADE else 0]
        if dt > 0:
            n = int(dt / 20) + 1                      # lange Schritte teilen, damit der Nachlauf stimmt
            for _ in range(n):
                z.step(r, q * r.cp, dt / n, hf, limit=False)
        if e < x1 - .5:
            low = min(low, z.reserve(r))
        t += dt; work += q * r.cp * dt; x = e; i += 1
    return low, z.reserve(r), t, work / max(t, 1e-9), z


def solve(course, table, r, energy, x0, x1, goal=0.0, floor_=0.0, pace=(1.0, 1.0)):
    """Höchstes Niveau von x0 bis x1, bei dem die Reserve unterwegs nie unter `floor_` und am Ende nicht unter `goal` liegt."""
    a, b, best = -14.0, 14.0, None
    limit = min(floor_, energy.reserve(r) - .02)
    for _ in range(20):
        m = (a + b) / 2; levels = table.levels(exp(m))
        low, end, t, watts, z = ride(course, table, r, energy, x0, x1, levels, pace)
        if end >= goal and low >= limit:
            b = m; best = Plan(levels, t, watts, z)
        else:
            a = m
    if best is None:
        levels = table.levels(exp(b)); _, _, t, watts, z = ride(course, table, r, energy, x0, x1, levels, pace)
        best = Plan(levels, t, watts, z)
    return best


def target_at(course, table, r, plan, x):
    """Vorgabe im Zeitfahren: über die nächsten 300 m gemittelt."""
    e = min(x + SMOOTH_METERS, course.length); total = 0.0
    for k in range(SMOOTH_POINTS):
        i = course.cell(x + (k + .5) * (e - x) / SMOOTH_POINTS)
        total += plan.levels[int(table.row(course.grade[i]) + .5)] * altitude_factor(course.mid[i], r.altitude) * r.cp
    return total / SMOOTH_POINTS


def tt_cap(start_watts, plan_watts, seconds):
    """Faktor auf die Vorgabe: höchstens 8 % über dem Startniveau, auf den letzten Minuten bis 20 %."""
    share = 1.08 + .12 * clamp((360 - seconds) / 300, 0.0, 1.0)
    return min(1.0, share * start_watts / max(plan_watts, 1.0))


def climb_limit(course, table, r, energy, x0, x1, pace=(1.0, 1.0)):
    """Rennen: was bis oben dauerhaft geht, und die Zeit dafür."""
    most = solve(course, table, r, energy, x0, x1, 0.0, 0.0, pace)
    keep = solve(course, table, r, energy, x0, x1, CLIMB_RESERVE, 0.0, pace)
    watts = min(CLIMB_SHARE * most.watts, keep.watts)
    return watts, most.seconds * most.watts / max(watts, 1.0)


class Arrival:
    """Zeit bis ins Ziel aus Streckenprofil und eigenem Tempo, getrennt nach Rest (0) und bergauf (1)."""
    Q_REST, Q_CLIMB, MEMORY, PRIOR = .62, .80, 2400.0, 600.0

    def __init__(self, course, table, prior=1.0):
        self.c, self.table = course, table
        self.kind = [1 if g > CLIMB_GRADE else 0 for g in course.grade]
        self.t = [table.seconds_per_meter(self.Q_CLIMB if k else self.Q_REST, g) * course.ds for k, g in zip(self.kind, course.grade)]
        self.left = [[0.0] * (course.n + 1) for _ in range(2)]
        for i in range(course.n - 1, -1, -1):
            for k in (0, 1):
                self.left[k][i] = self.left[k][i + 1] + (self.t[i] if self.kind[i] == k else 0.0)
        self.real, self.model, self.byPower = [self.PRIOR * prior, self.PRIOR], [self.PRIOR] * 2, [self.PRIOR * prior, self.PRIOR]
        self.x = 0.0

    def advance(self, x, dt, q):
        """Gefahrene Strecke seit dem letzten Aufruf. `q` = eigene Leistung (`steady_power`), None ohne Leistungsmesser: Dann gilt sie als passend zum Tempo."""
        d = x - self.x
        if d <= 0:
            return
        i = self.c.cell(x); k = self.kind[i]; keep = 1 - dt / self.MEMORY
        self.real[k] = self.real[k] * keep + dt
        self.model[k] = self.model[k] * keep + d / self.c.ds * self.t[i]
        self.byPower[k] = self.byPower[k] * keep + (dt if q is None else d * self.table.seconds_per_meter(q, self.c.grade[i]))
        self.x = x

    def seconds_left(self, x):
        i = self.c.cell(x); u = clamp((x - i * self.c.ds) / self.c.ds, 0.0, 1.0)
        return sum(self.real[k] / self.model[k] * (self.left[k][i] + (self.left[k][i + 1] - self.left[k][i]) * u) for k in (0, 1))

    def pace(self, k):
        """Gefahrene Zeit im Verhältnis zur Zeit, die bei dieser Leistung zu erwarten war."""
        return clamp(self.real[k] / self.byPower[k], .7, 1.3)


def grade_share(grade, spread=1.0):
    return 1 + spread * (linear(GRADE_SHARE, grade) - 1)


def mean_share(table, course, a, b, q, spread=1.0):
    """Mittel von `grade_share` über die steilen Stücke von `a` bis `b`, nach der Zeit darauf. Auf diesen Schnitt bezieht sich der Startwert."""
    top = seconds = 0.0
    for i in range(course.cell(a), course.cell(b - 1) + 1):
        if course.grade[i] > CLIMB_GRADE:
            s = table.seconds_per_meter(q, course.grade[i]); top += s * grade_share(course.grade[i], spread); seconds += s
    return top / seconds if seconds else 1.0


class ClimbMemory:
    """Was die bisherigen Anstiege dieser Fahrt gelehrt haben. Ein Anstieg zählt ab einer Minute."""
    MIN_SECONDS = 60.0

    def __init__(self):
        self.work = self.seconds = 0.0        # Leistung mal Zeit und Zeit auf steilen Stücken
        self.real = self.model = 0.0          # gefahrene und gerechnete Zeit
        self.blind_real = self.blind_model = 0.0   # dasselbe ohne Leistungsmesser

    def power(self):
        """Mittlere Leistung an den Bergen, Startwert für den nächsten. None vor dem ersten."""
        return self.work / self.seconds if self.seconds else None

    def add(self, timer, work, seconds):
        if seconds >= self.MIN_SECONDS:
            self.work += work; self.seconds += seconds
        low, high = BLIND_RANGE if timer.power is None else PACE_RANGE
        if timer.real < self.MIN_SECONDS or not low <= timer.real / timer.model <= high:   # sonst war es wohl eine andere Straße
            return
        if timer.power is None:
            self.blind_real += timer.real; self.blind_model += timer.model
        else:                                 # ab jetzt gilt ein anderer Startwert, dazu passt das blind Gelernte nicht mehr
            self.real += timer.real; self.model += timer.model; self.blind_real = self.blind_model = 0.0


class ClimbTimer:
    """Zeit bis zur Kuppe des Anstiegs, auf dem man gerade fährt.

    Erwartet wird die Leistung, die bisher auf diesem Anstieg getreten wurde, auf den Rest verteilt nach seiner Steigung. Daneben fährt
    ein gedachter Vergleichsfahrer mit: gleiches Tempo am Fuß, gleiche Leistung, gleiche Strecke. Wind, Windschatten und ein falsches
    Gewicht zeigen sich darin, dass die gefahrene Zeit von seiner abweicht; um dieses Verhältnis wird der Rest gestreckt.

    `mean` = Mittel von `grade_share` auf diesem Anstieg, auf ihn bezieht sich `start`. `before` = bisherige Anstiege dieser Fahrt.
    """

    def __init__(self, table, start=EXPECT_START, v=0.0, mean=1.0, spread=1.0, before=None):
        self.table, self.v = table, v         # v = Tempo des Vergleichsfahrers
        self.mean, self.spread, self.before = mean, spread, before or ClimbMemory()
        self.power = None                     # seine Leistung: die eigene, leicht geglättet; None = noch kein Wert vom Leistungsmesser
        self.work, self.weight = start * EXPECT_PRIOR, mean * EXPECT_PRIOR
        self.real = self.model = self.waiting = 0.0

    def expected(self):
        """Erwarteter Schnitt auf den steilen Stücken."""
        return self.expected_at(None)

    def expected_at(self, grade):
        return max(self.work / self.weight, EXPECT_MIN) * (self.mean if grade is None else grade_share(grade, self.spread))

    def advance(self, meters, dt, grade, q):
        """Gefahrene Strecke. `q` = eigene Leistung als Anteil der CP, None ohne Wert. Im Stand nicht aufrufen."""
        if q is not None:
            self.power = steady_power(self.power, q, dt)
            if grade > CLIMB_GRADE:           # Rollen im flachen Zwischenstück sagt nichts über die Leistung am Berg
                k = exp(-dt / EXPECT_TAU)
                self.work = self.work * k + q * EXPECT_TAU * (1 - k)
                self.weight = self.weight * k + grade_share(grade, self.spread) * EXPECT_TAU * (1 - k)
        self.waiting += dt                    # steht die Position kurz fest, zählt die Zeit erst mit dem nächsten Meter
        if meters > 0:
            t, self.v = self.table.roll(self.v, self.expected_at(grade) if q is None else self.power, grade, meters)
            self.model += t; self.real += self.waiting; self.waiting = 0.0

    def pace(self):
        b = self.before
        if self.power is not None:
            return clamp((b.real + self.real + PACE_PRIOR) / (b.model + self.model + PACE_PRIOR), *PACE_RANGE)
        known = (b.real + PACE_PRIOR) / (b.model + PACE_PRIOR)       # von Anstiegen mit Leistungsmesser
        return clamp((b.blind_real + self.real + BLIND_PRIOR * known) / (b.blind_model + self.model + BLIND_PRIOR), *BLIND_RANGE)

    def seconds_left(self, course, x, end, v):
        """Vom Ort `x` bis zur Kuppe `end`, ab dem Tempo `v`."""
        t, i = 0.0, course.cell(x)
        while x < end and i < course.n:
            e = min((i + 1) * course.ds, end)
            if e > x:
                dt, v = self.table.roll(v, self.expected_at(course.grade[i]), course.grade[i], e - x); t += dt
            x = e; i += 1
        return t * self.pace()

    def seconds_left_free(self, meters, gain, v):
        """Ohne Höhenprofil: Strecke und Höhenmeter bis oben genügen, gerechnet mit der mittleren Steigung."""
        grade = gain / max(meters, 1.0)
        return self.table.roll(v, self.expected_at(grade), grade, meters)[0] * self.pace()


class Countdown:
    """Ruhige Anzeige: zählt mit der Uhr herunter und zieht sich sanft auf den gerechneten Wert."""

    def __init__(self, fine_below=FINE_ON_CLIMB):
        self.value = self.shown = None; self.fine_below = fine_below

    def update(self, seconds, dt, follow=True):
        """`dt` = gefahrene Sekunden, 0 im Stand. Ohne `follow` läuft nur die Uhr weiter. Rückgabe: Sekunden für die Anzeige."""
        if self.value is None:
            self.value = seconds
        else:
            v = max(self.value - dt, 0.0)
            self.value = v + (seconds - v) * (1 - exp(-dt / COUNTDOWN_TAU)) if follow else v
        step = 5 if self.value < self.fine_below else 60
        if self.shown is None or abs(self.value - self.shown) > COUNTDOWN_CHANGE * step or (step == 5 and self.shown > self.fine_below):
            self.shown = floor(self.value / step + .5) * step
        return self.shown


def burn(watts, cp, kg):
    """Kohlenhydratverbrauch in g/min: Sauerstoffaufnahme (ACSM), Energie, Kohlenhydratanteil nach Intensität."""
    kj = (10.8 * max(watts, 0.0) + 7 * kg) / 1000 * 20.9
    return kj * clamp(.135 + .91 * watts / cp, .3, 1.0) / 16.7


class Supply:
    def __init__(self, bottles=2, bottle_ml=750.0, bottle_carbs=60.0, gels=2, gel_carbs=40.0, caffeine_gels=1, max_carbs=90.0):
        self.bottles, self.bottle_ml, self.bottle_carbs = bottles, bottle_ml, bottle_carbs
        self.gels, self.gel_carbs, self.caffeine_gels, self.max_carbs = gels, gel_carbs, caffeine_gels, max_carbs
        self.per_bottle = max(1, floor(bottle_ml / PORTION_ML + .5))
        self.portion = bottle_ml / self.per_bottle
        self.portion_carbs = bottle_carbs / self.per_bottle
        self.sips = max(2, floor(self.portion / SIP_ML + .5))


class Fuel:
    """Zwei laufende Konten, eins für die Flasche (ml) und eins für Gels (g), gefüllt nach dem laufenden Verbrauch."""

    def __init__(self, supply, cp, kg):
        self.s, self.cp, self.kg = supply, cp, kg
        self.portions = supply.bottles * supply.per_bottle
        self.gels, self.caffeine = supply.gels, supply.caffeine_gels
        self.ml, self.g = .5 * supply.portion, None
        self.burned = self.t = self.eaten = self.drunk = 0.0
        self.due_drink = self.due_gel = None
        self.hour = []

    def mean_burn(self):
        return (PRIOR_SECONDS / 60 * burn(PRIOR_Q * self.cp, self.cp, self.kg) + self.burned) / ((PRIOR_SECONDS + self.t) / 60)

    def need(self, left):
        """Gramm je Stunde, die über die ganze Fahrt sinnvoll sind."""
        hours = (self.t + (3600.0 if left is None else left)) / 3600
        return min(linear(NEED, hours), self.s.max_carbs, BURN_SHARE * self.mean_burn() * 60)

    def rates(self, left):
        """ml je Stunde aus der Flasche, Gramm je Stunde aus Gels."""
        need = self.need(left)
        hours = (self.t + (3600.0 if left is None else left)) / 3600
        density = self.s.bottle_carbs / self.s.bottle_ml if self.s.bottle_ml > 0 else 0.0
        cap = 0.0 if hours <= .75 else clamp(ML_MIN + (ML_MAX - ML_MIN) * (hours - 1), ML_MIN, ML_MAX)
        if density > 0:
            cap = min(cap, self.s.max_carbs / density)
        ml = 0.0
        if self.portions > 0:
            if left is None:
                ml = min(ML_UNKNOWN, cap)
            else:
                ml = min(max(self.portions * self.s.portion - self.ml, 0.0) / (max(left - LAST_DRINK, 300.0) / 3600), cap)
        stock = (self.gels + self.caffeine) * self.s.gel_carbs
        g = 0.0
        if stock > 0 and (left is None or left > LAST_GEL):
            g = max(need - ml * density, 0.0)
            if left is not None:
                g = min(g, stock / (max(left - LAST_GEL, 300.0) / 3600))
        return ml, g

    def tick(self, dt, watts, left, good, danger=False, climb_in=None, climb_seconds=0.0):
        """`left` = Sekunden bis ins Ziel oder None, `good` = jetzt lässt sich essen, `climb_in` = Sekunden bis zum nächsten Anstieg."""
        b = burn(watts, self.cp, self.kg); mean = self.mean_burn()
        self.burned += b * dt / 60; self.t += dt
        m = clamp(b / mean, .5, 1.6)
        ml_rate, g_rate = self.rates(left)
        if self.g is None and g_rate > 0:
            self.g = .5 * self.s.gel_carbs
        self.ml += ml_rate * m * dt / 3600
        if self.g is not None:
            self.g += g_rate * m * dt / 3600
        out = []
        if danger:
            return out
        near = climb_in is not None and 20 < climb_in <= 90
        ahead = climb_in + climb_seconds if near else 0.0
        size = self.s.gel_carbs
        if left is not None and left <= LAST_GEL:
            self.due_gel = None
        elif self.gels + self.caffeine > 0:
            # Nur das erste Koffein-Gel hat einen spätesten Zeitpunkt, sonst kämen mehrere auf einmal.
            late = 0 < self.caffeine == self.s.caffeine_gels and left is not None and left <= CAFFEINE_LATEST and self.t > 1800
            if ((self.g is not None and self.g >= size) or late) and self.due_gel is None:
                self.due_gel = self.t
            early = near and self.g is not None and self.g >= .6 * size and (size - self.g) / max(g_rate, 1.0) * 3600 < ahead
            ready = self.due_gel is not None and (good or self.t - self.due_gel >= WAIT_GEL)
            if (early or ready) and self.fits(size, late):
                strong = self.caffeine > 0 and (self.gels == 0 or (left is not None and left <= CAFFEINE_FROM))
                if strong:
                    self.caffeine -= 1
                else:
                    self.gels -= 1
                self.g = (self.g or 0.0) - size; self.due_gel = None; self.eat(size)
                drink = self.portions > 0 and self.ml >= .4 * self.s.portion and self.fits(self.s.portion_carbs)
                if drink:
                    self.drink()
                return [("CAFFEINE" if strong else "GEL") + ("+DRINK" if drink else "")]
        if left is not None and left <= LAST_DRINK:
            self.due_drink = None
        elif self.portions > 0:
            size = self.s.portion
            closing = left is not None and left <= LAST_DRINK + 300 and self.ml >= .6 * size
            if (self.ml >= size or closing) and self.due_drink is None:
                self.due_drink = self.t
            early = near and self.ml >= .6 * size and (size - self.ml) / max(ml_rate, 1.0) * 3600 < ahead
            ready = self.due_drink is not None and (good or self.t - self.due_drink >= WAIT_DRINK)
            if (early or ready) and self.fits(self.s.portion_carbs):
                self.drink(); out.append("DRINK")
        return out

    def drink(self):
        self.portions -= 1; self.ml -= self.s.portion; self.due_drink = None
        self.drunk += self.s.portion; self.eat(self.s.portion_carbs)

    def eat(self, grams):
        self.eaten += grams; self.hour.append((self.t, grams))

    def fits(self, grams, caffeine=False):
        """Verträglichkeit über die letzten 60 min. Gels sind groß, deshalb zählt ihre Mitte. Das späte Koffein-Gel geht vor."""
        self.hour = [(t, g) for t, g in self.hour if self.t - t < 3600]
        return sum(g for _, g in self.hour) + (0.0 if caffeine else grams / 2) <= STOMACH * self.s.max_carbs


def minimum_cp(r, history, dt):
    """Kleinste CP, mit der die Fahrt überhaupt möglich war. `history` = (Watt, Höhenfaktor) je Zeitschritt."""
    def possible(cp):
        x = Rider(cp, r.w_prime, r.rider_kg, r.mass - r.rider_kg, r.cda, r.crr, r.altitude); z = Energy()
        for watts, hf in history:
            z.step(x, watts, dt, hf, limit=False)
            if z.reserve(x) < 0:
                return False
        return True
    a, b = .5 * r.cp, 1.5 * r.cp
    for _ in range(14):
        m = (a + b) / 2
        if possible(m):
            b = m
        else:
            a = m
    return b
