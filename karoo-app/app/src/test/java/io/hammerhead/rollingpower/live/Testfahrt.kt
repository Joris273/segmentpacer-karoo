package io.hammerhead.rollingpower.live

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Einzelwerte wie von einem echten Leistungsmesser, als Anteil des Schnitts: Sie streuen um 18 %,
 * springen also auch bei ruhigem Tritt von Sekunde zu Sekunde um 40 W und mehr.
 */
internal fun unruhigerTritt(sekunden: Int): DoubleArray {
    val zufall = java.util.Random(11)
    val roh = DoubleArray(sekunden) { s ->
        max(1 + 0.16 * zufall.nextGaussian() + 0.10 * sin(2 * PI * s / 37) + 0.06 * sin(2 * PI * s / 83), 0.0)
    }
    val schnitt = roh.average()
    return DoubleArray(sekunden) { roh[it] / schnitt }
}

/**
 * Radfahrer mit Schwung, Gewicht und Gegenwind, in Hundertstelsekunden und ohne [SpeedTable] gerechnet:
 * die unabhängige Gegenprobe zum Bergfeld.
 */
internal class Radler(private val rider: Rider, anfangs: Double, private val gegenwind: Double = 0.0) {
    private val luft = SpeedTable.airDensity(SpeedTable.DEFAULT_ALTITUDE)
    var tempo = max(anfangs, 1.0)
        private set

    /** @return Meter in [sekunden]. */
    fun fahre(watts: Double, steigung: Double, sekunden: Double = 1.0): Double {
        var meter = 0.0
        repeat((sekunden * 100).roundToInt()) {
            val wind = tempo + gegenwind
            val widerstand = rider.mass * 9.81 * (rider.crr + steigung) + 0.5 * luft * rider.cda * wind * abs(wind)
            val neu = max(tempo + (0.975 * watts / tempo - widerstand) / rider.mass / 100, 0.8)
            meter += (tempo + neu) / 200
            tempo = neu
        }
        return meter
    }
}

/** Ausgedachte Strecken, dieselben wie in `referenz/goldwerte.py`. */
internal object Teststrecken {

    private fun aus(meter: Int, hoehe: (Double) -> Double): Course {
        val d = DoubleArray(meter / 30 + 1) { it * 30.0 }
        return Course(d, DoubleArray(d.size) { hoehe(d[it]) })
    }

    /** Bergzeitfahren: 9,6 km, rund 600 Hm. */
    fun berg(): Course = aus(9_600) { x -> 650 + .0625 * x + 14 * sin(x / 700) + 5 * sin(x / 260) }

    /** Rundstrecke: 72 km, ein langer und ein kurzer Anstieg. */
    fun runde(): Course {
        fun huegel(x: Double, ab: Double, bis: Double, hm: Double, ende: Double) = when {
            x <= ab || x >= ende -> 0.0
            x <= bis -> hm * (x - ab) / (bis - ab)
            else -> hm * (ende - x) / (ende - bis)
        }
        return aus(72_000) { x ->
            120 + huegel(x, 18_000.0, 27_000.0, 520.0, 36_000.0) + huegel(x, 52_000.0, 55_500.0, 230.0, 59_000.0) +
                6 * sin(x / 1400) + 2 * sin(x / 330)
        }
    }

    /** Zwei Rampen zu je 3 km mit 7 %, dazwischen 700 m eben. Ein Anstieg für Karoo und App. */
    fun mitFlachstueck(): Course = aus(10_000) { x ->
        300 + .07 * ((x - 2_000).coerceIn(0.0, 3_000.0) + (x - 5_700).coerceIn(0.0, 3_000.0))
    }

    /** Topfeben, 30 km. */
    fun flach(): Course = aus(30_000) { 100.0 }

    /** Rennen mit Bergankunft: 40 km fast flach, dann 8 km mit 6 %. */
    fun bergankunft(): Course = aus(48_000) { x -> if (x < 40_000) 200 + 8 * sin(x / 900) else 200 + .06 * (x - 40_000) }
}

/**
 * Fährt eine Strecke Sekunde für Sekunde ab und füttert den [LiveCoach] wie der Karoo.
 *
 * Der Fahrer hat eigene, wahre Werte: Ist seine Reserve leer, bricht er ein und schafft nur noch
 * 92 % seiner CP, bis er sich etwas erholt hat. So lässt sich auch prüfen, was ein falsch
 * ausgefülltes Profil anrichtet.
 */
internal class Testfahrt(
    val course: Course,
    var rider: Rider = Rider(cp = 250.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0),
    val wahr: Rider = rider,
    var coach: LiveCoach = LiveCoach(),
    var style: LiveStyle? = null,
    var supply: FuelSupply? = null,
    /** Schneller als allein, etwa im Feld. */
    private val tempo: Double = 1.0
) {
    private val table = SpeedTable(wahr)
    private val energie = EnergyState()
    private var millis = 5_000_000L

    var meters = 0.0
    var seconds = 0
        private set
    var arbeit = 0.0
        private set
    var einbrueche = 0
        private set
    private var leer = false

    /** Mit festem Plan rechnet nur noch das Bergfeld. */
    var festerPlan = false
    var planWatts: Double? = null

    /** `false` auf der Anfahrt: Die Position steht dann noch auf dem Streckenanfang. */
    var angesetzt = true

    /** Abseits der Route: Die App zählt die Position nur weiter. */
    var abseits = false

    /** Ohne Route weiß die App nur, was der Karoo über den laufenden Anstieg meldet. */
    var ohneRoute = false
    var karooBerg: FreeClimb? = null

    val events = mutableListOf<Pair<Int, LiveEvent>>()
    var out: LiveOutput = melde(watts = null, faehrt = false)
        private set

    val mittel: Double get() = arbeit / seconds
    val reserve: Double get() = energie.reserve(wahr) * 100

    fun melde(
        watts: Double?,
        faehrt: Boolean = true,
        pausiert: Boolean = false,
        strecke: Course? = course.takeUnless { ohneRoute },
        ort: Double? = meters.takeUnless { ohneRoute },
        speed: Double? = null,
        dt: Double = 1.0
    ): LiveOutput {
        millis += (dt * 1000).toLong()
        val neu = coach.tick(
            LiveInput(
                nowMillis = millis, seconds = dt, rideActive = faehrt, paused = pausiert, watts = watts, rider = rider,
                supply = supply, style = style, course = strecke, meters = ort, speed = speed,
                anchored = angesetzt, offRoute = abseits, pacing = !festerPlan, planWatts = planWatts, freeClimb = karooBerg
            )
        )
        events += neu.events.map { seconds to it }
        out = neu
        return neu
    }

    /** Eine Sekunde fahren. [signal] = `false`: Der Leistungsmesser schweigt. */
    fun sekunde(watts: Double, signal: Boolean = true) {
        val zelle = course.cell(meters)
        val hoehe = EnergyModel.altitudeFactor(course.middles[zelle], wahr.altitude)
        if (energie.reserve(wahr) <= .002 && !leer) {
            leer = true
            einbrueche++
        }
        var p = watts
        if (leer) {
            p = min(p, .92 * energie.cp(wahr, hoehe))
            leer = energie.reserve(wahr) <= .06
        }
        energie.step(wahr, p, 1.0, hoehe)
        val v = min(tempo / table.secondsPerMeter(p / wahr.cp, course.grades[zelle]), 20.0)
        meters = min(meters + v, course.length)
        seconds++
        arbeit += p
        melde(p.takeIf { signal }, speed = v)
    }

    /** Bis [ziel] fahren; [leistung] bekommt die Vorgabe von gerade eben. */
    fun bis(ziel: Double = course.length - 40, leistung: (LiveOutput) -> Double) {
        while (meters < ziel) {
            sekunde(leistung(out))
            check(seconds < 40_000) { "kommt nicht an" }
        }
    }

    inline fun <reified T : LiveEvent> meldungen(): List<Pair<Int, T>> =
        events.mapNotNull { (t, e) -> (e as? T)?.let { t to it } }
}
