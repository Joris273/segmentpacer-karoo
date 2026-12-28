package io.hammerhead.rollingpower.live

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Ein Anstieg auf der Strecke, in Metern ab dem Start. */
data class Climb(val start: Double, val end: Double, val gain: Double) {
    val length: Double get() = end - start
}

/**
 * Höhenprofil der geladenen Route auf einem gleichmäßigen Raster.
 *
 * Bis 40 km sind die Abschnitte 50 m lang, sonst 100 m. Die Höhe ist geglättet, damit einzelne
 * Messfehler keine Rampe vortäuschen.
 *
 * Unveränderlich und damit zwischen Rechen- und Tick-Thread teilbar.
 */
class Course(distances: DoubleArray, elevations: DoubleArray) {

    val length: Double = distances.last()

    /** Anzahl und Länge der Abschnitte. */
    val cells: Int
    val cellLength: Double

    /** Höhe an den Rändern, Höhe in der Mitte und Steigung je Abschnitt. */
    val edges: DoubleArray
    val middles: DoubleArray
    val grades: DoubleArray

    init {
        require(distances.size == elevations.size && distances.size >= 2) { "Höhenprofil unvollständig" }
        require(length >= MIN_LENGTH) { "Strecke zu kurz" }
        val step = if (length <= FINE_UP_TO) 50.0 else 100.0
        cells = max(2, floor(length / step + 0.5).toInt())
        cellLength = length / cells
        val raw = resample(distances, elevations)
        val reach = (4 * SIGMA / FINE_STEP).toInt()
        val kernel = DoubleArray(2 * reach + 1) { exp(-0.5 * ((it - reach) * FINE_STEP / SIGMA).let { x -> x * x }) }
        val total = kernel.sum()
        edges = DoubleArray(cells + 1) { i ->
            val center = min(floor(i * cellLength / FINE_STEP + 0.5).toInt(), raw.size - 1)
            var sum = 0.0
            for (j in -reach..reach) sum += kernel[j + reach] * raw[(center + j).coerceIn(0, raw.size - 1)]
            sum / total
        }
        middles = DoubleArray(cells) { (edges[it] + edges[it + 1]) / 2 }
        grades = DoubleArray(cells) { (edges[it + 1] - edges[it]) / cellLength }
    }

    /** Alle Höhenmeter bergauf. */
    val totalGain: Double = (0 until cells).sumOf { max(edges[it + 1] - edges[it], 0.0) }

    val climbs: List<Climb> = findClimbs()

    /** Fast alles geht hinauf zum Ziel: ein Bergzeitfahren. */
    val isHillClimb: Boolean = (edges[cells] - edges[0]).let { net ->
        net >= 100 && net >= 0.8 * totalGain && net / length >= 0.025
    }

    /** Abschnitt, in dem [meters] liegt. */
    fun cell(meters: Double): Int = (meters / cellLength).toInt().coerceIn(0, cells - 1)

    /** Geglättete Höhe bei [meters]. */
    fun heightAt(meters: Double): Double {
        val i = cell(meters)
        val share = ((meters - i * cellLength) / cellLength).coerceIn(0.0, 1.0)
        return edges[i] + (edges[i + 1] - edges[i]) * share
    }

    private fun resample(distances: DoubleArray, elevations: DoubleArray): DoubleArray {
        var k = 0
        return DoubleArray((length / FINE_STEP).toInt() + 2) { i ->
            val x = min(i * FINE_STEP, length)
            while (k < distances.size - 2 && distances[k + 1] < x) k++
            val d = distances[k + 1] - distances[k]
            if (d <= 0) {
                elevations[k]
            } else {
                elevations[k] + (elevations[k + 1] - elevations[k]) * ((x - distances[k]) / d).coerceIn(0.0, 1.0)
            }
        }
    }

    /**
     * Ein Anstieg beginnt am Tal und endet am Gipfel. Kleine Gegengefälle und kurze flache Stücke
     * gehören dazu, sonst zerfiele ein Pass in viele Teile. Flache Enden werden abgeschnitten.
     */
    private fun findClimbs(): List<Climb> {
        val h = edges
        val ds = cellLength
        val out = mutableListOf<Climb>()
        var i = 0
        while (i < cells) {
            var low = i
            var top = i
            var j = i
            while (j < cells) {
                j++
                if (h[j] < h[low] && h[top] - h[low] < MIN_GAIN / 2) {
                    low = j
                    top = j
                } else if (h[j] > h[top] + 0.5) {
                    top = j
                } else if (h[top] - h[j] > max(MAX_DIP, MAX_DIP_SHARE * (h[top] - h[low])) || (j - top) * ds > MAX_FLAT) {
                    break
                }
            }
            if (h[top] - h[low] >= MIN_GAIN) {
                var a = low
                var b = top
                val w = max(1, (TRIM_METERS / ds).toInt())
                while (b - a > 2 * w && (h[a + w] - h[a]) / (w * ds) < TRIM_GRADE) a++
                while (b - a > 2 * w && (h[b] - h[b - w]) / (w * ds) < TRIM_GRADE) b--
                val climb = Climb(a * ds, b * ds, h[b] - h[a])
                if (climb.length >= MIN_CLIMB_LENGTH && climb.gain >= MIN_GAIN && climb.gain / climb.length >= MIN_GRADE) {
                    out += climb
                }
            }
            i = max(top, i + 1)
        }
        return out
    }

    companion object {
        const val MIN_LENGTH = 500.0
        private const val FINE_UP_TO = 40_000.0
        private const val FINE_STEP = 10.0
        private const val SIGMA = 60.0

        private const val MIN_GAIN = 25.0
        private const val MIN_CLIMB_LENGTH = 400.0
        private const val MIN_GRADE = 0.03
        private const val MAX_DIP = 12.0
        private const val MAX_DIP_SHARE = 0.12
        private const val MAX_FLAT = 1200.0
        private const val TRIM_METERS = 300.0
        private const val TRIM_GRADE = 0.02

        /**
         * Strecke aus dem Höhenprofil des Karoo (`NavigatingRoute.routeElevationPolyline`).
         *
         * @param routeLength Länge laut Karoo; das Profil wird darauf gestreckt, wenn es leicht abweicht.
         * @return `null`, wenn sich daraus keine brauchbare Strecke ergibt.
         */
        fun fromPolyline(encoded: String, routeLength: Double?): Course? {
            val points = ElevationPolyline.decode(encoded) ?: return null
            val (distances, elevations) = points
            if (distances.size < 2 || distances.last() < MIN_LENGTH) return null
            if (routeLength != null && routeLength >= MIN_LENGTH) {
                val scale = routeLength / distances.last()
                // Weicht es stärker ab, gehört das Profil nicht zu dieser Route.
                if (scale !in 0.9..1.1) return null
                for (i in distances.indices) distances[i] *= scale
            }
            return Course(distances, elevations)
        }
    }
}

/**
 * Höhenprofil des Karoo: das Polyline-Format von Google mit einer Nachkommastelle, als Paare aus
 * Distanz und Höhe in Metern. Am Gerät geprüft (Karoo 3, karoo-ext 1.1.9), Punktabstand rund 30 m.
 */
object ElevationPolyline {
    private const val SCALE = 10.0

    /** @return Distanzen (aufsteigend) und Höhen, oder `null` bei unlesbarem Text. */
    fun decode(encoded: String): Pair<DoubleArray, DoubleArray>? {
        val distances = ArrayList<Double>()
        val elevations = ArrayList<Double>()
        var position = 0
        var distance = 0L
        var elevation = 0L

        fun next(): Long? {
            var value = 0L
            var shift = 0
            while (true) {
                if (position >= encoded.length || shift > 40) return null
                val c = encoded[position++].code - 63
                if (c !in 0..63) return null
                value = value or ((c and 31).toLong() shl shift)
                shift += 5
                if (c < 32) break
            }
            return if (value and 1L != 0L) (value shr 1).inv() else value shr 1
        }

        while (position < encoded.length) {
            distance += next() ?: return null
            elevation += next() ?: return null
            val meters = distance / SCALE
            // Rückwärts laufende Distanzen wären ein anderes Format.
            if (meters < 0 || (distances.isNotEmpty() && meters < distances.last())) return null
            distances += meters
            elevations += elevation / SCALE
        }
        return distances.toDoubleArray() to elevations.toDoubleArray()
    }
}
