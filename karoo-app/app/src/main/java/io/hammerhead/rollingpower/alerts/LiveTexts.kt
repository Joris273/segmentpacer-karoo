package io.hammerhead.rollingpower.alerts

import android.content.Context
import io.hammerhead.rollingpower.R
import io.hammerhead.rollingpower.live.ClimbView
import io.hammerhead.rollingpower.live.FuelCheck
import io.hammerhead.rollingpower.live.FuelEvent
import io.hammerhead.rollingpower.live.FuelPlanner
import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.live.LiveStyle
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.FuelSettings
import io.hammerhead.rollingpower.pacing.DistanceUnit
import io.hammerhead.rollingpower.pacing.UnitFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Alle Texte der Live-Rechnung für Felder, Meldungen und Menüs, an einer Stelle.
 *
 * Kurz halten: Auf ein halbes Feld (238 px) passen in die Unterzeile rund 26 Zeichen. Bei Meldungen
 * schneidet der Karoo die Überschrift nach rund 17 Zeichen ab, darunter ist Platz für zwei Zeilen mit
 * ebenso vielen. Deshalb steht das Wichtigste oben.
 *
 * @param text löst eine Ressource auf; im Test ohne Android ersetzbar.
 */
class LiveTexts(private val units: UnitFormatter, private val text: (Int, Array<out Any>) -> String) {

    constructor(context: Context, units: UnitFormatter) :
        this(units, { id, args -> context.getString(id, *args) })

    private fun string(id: Int, vararg args: Any): String = text(id, args)

    fun styleName(style: LiveStyle): String = string(
        if (style == LiveStyle.TIME_TRIAL) R.string.live_style_time_trial else R.string.live_style_race
    )

    /** Zeit in der Genauigkeit, die man im Fahren braucht. */
    fun duration(seconds: Double): String {
        val s = seconds.coerceAtLeast(0.0)
        return when {
            s < 595 -> ((s / 5).roundToInt() * 5).let { string(R.string.live_minutes_seconds_fmt, it / 60, it % 60) }
            s < 3570 -> string(R.string.live_minutes_fmt, (s / 60).roundToInt())
            else -> (s / 60).roundToInt().let { string(R.string.live_hours_fmt, it / 60, it % 60) }
        }
    }

    /** Unter einem Kilometer in Metern, gerundet auf 50. */
    fun distance(meters: Double): String {
        val m = meters.coerceAtLeast(0.0)
        return if (m < 975 && units.unit == DistanceUnit.METRIC) {
            string(R.string.live_meters_fmt, (m / 50).roundToInt() * 50)
        } else {
            units.formatDistance(m / 1000)
        }
    }

    /** Unterzeile im Zielfeld. */
    fun targetSubText(live: LiveOutput?, rideActive: Boolean): String {
        val target = live?.targetWatts
        val meters = live?.goalMeters
        return when {
            live == null -> ""
            live.status == LiveOutput.Status.NO_PROFILE -> string(R.string.live_no_profile)
            live.status == LiveOutput.Status.NO_ROUTE -> string(R.string.live_no_route)
            live.status == LiveOutput.Status.FINISHED -> string(R.string.live_finished)
            target == null -> string(R.string.live_computing)
            !rideActive -> live.secondsLeft?.let { string(R.string.live_before_start_fmt, duration(it)) }.orEmpty()
            live.allOut -> string(R.string.live_all_out)
            live.toTop && meters != null -> {
                val spare = live.smoothedWatts?.let { ((target - it) / 5).roundToInt() * 5 }
                when {
                    spare == null || spare == 0 -> string(R.string.live_left_fmt, distance(meters))
                    spare > 0 -> string(R.string.live_spare_fmt, distance(meters), spare)
                    else -> string(R.string.live_over_fmt, distance(meters), abs(spare))
                }
            }
            live.nextClimb != null && live.nextClimb.metersAhead <= SHOW_CLIMB_WITHIN -> string(
                R.string.live_next_climb_fmt, distance(live.nextClimb.metersAhead), live.nextClimb.watts.roundToInt()
            )
            meters != null -> live.goalSeconds
                ?.let { string(R.string.live_left_time_fmt, distance(meters), duration(it)) }
                ?: string(R.string.live_left_fmt, distance(meters))
            else -> ""
        }
    }

    /** Kopfzeile im Bergfeld: worauf gezählt wird. Bei einem einzigen Anstieg ohne Nummer. */
    fun climbHeader(climb: ClimbView): String {
        val number = climb.number?.takeIf { climb.count > 1 }?.let { "$it/${climb.count}" }
        return when (climb.kind) {
            ClimbView.Kind.TO_TOP ->
                if (number == null) string(R.string.climb_header_top) else string(R.string.climb_header_top_fmt, number)
            ClimbView.Kind.TO_CLIMB ->
                if (number == null) string(R.string.climb_header_next) else string(R.string.climb_header_next_fmt, number)
            ClimbView.Kind.TO_FINISH -> string(R.string.climb_header_finish)
            else -> string(R.string.climb_header)
        }
    }

    /** Die große Zahl im Bergfeld. Sie ist schon ruhig und gerundet, siehe [ClimbView.seconds]. */
    fun climbNumber(climb: ClimbView): String {
        val seconds = climb.seconds ?: return string(R.string.field_no_value)
        val minutes = seconds / 60
        return when {
            climb.fine -> string(R.string.climb_minutes_seconds_fmt, minutes, seconds % 60)
            minutes < 60 -> string(R.string.live_minutes_fmt, minutes)
            else -> string(R.string.live_hours_fmt, minutes / 60, minutes % 60)
        }
    }

    /** Unterzeile im Bergfeld. */
    fun climbSubText(climb: ClimbView): String {
        val meters = climb.meters ?: 0.0
        val percent = ((climb.grade ?: 0.0) * 100).roundToInt()
        return when (climb.kind) {
            ClimbView.Kind.TO_TOP ->
                string(R.string.climb_top_fmt, shortDistance(meters), (climb.gain ?: 0.0).roundToInt(), percent)
            ClimbView.Kind.TO_CLIMB ->
                string(R.string.climb_next_fmt, shortDistance(meters), units.formatDistance((climb.length ?: 0.0) / 1000), percent)
            ClimbView.Kind.TO_FINISH -> string(R.string.live_left_fmt, distance(meters))
            ClimbView.Kind.NO_PROFILE -> string(R.string.live_no_profile)
            ClimbView.Kind.COMPUTING -> string(R.string.live_computing)
            ClimbView.Kind.NO_POSITION -> string(R.string.climb_no_position)
            ClimbView.Kind.FINISHED -> string(R.string.live_finished)
            ClimbView.Kind.NO_ROUTE -> string(R.string.climb_no_route)
        }
    }

    /** Ab zehn Kilometern ohne Nachkommastelle, sonst passt die Zeile nicht auf ein halbes Feld. */
    private fun shortDistance(meters: Double): String =
        if (units.toDisplay(meters / 1000) < 9.95) distance(meters) else units.formatDistance(meters / 1000, decimals = 0)

    /** Überschrift und Text darunter für eine Meldung. */
    fun alert(event: LiveEvent, repeat: Boolean = false): Pair<String, String> = when (event) {
        is LiveEvent.Started -> if (event.style == LiveStyle.TIME_TRIAL) {
            string(R.string.live_alert_start_title_fmt, event.watts.roundToInt()) to
                string(R.string.live_alert_start_detail_fmt, kind(event), duration(event.seconds))
        } else {
            kindAndLength(event) to climbsAndTime(event)
        }
        is LiveEvent.ClimbAhead -> event.preview.let { p ->
            string(R.string.live_alert_climb_title_fmt, p.watts.roundToInt()) to
                string(
                    R.string.live_alert_climb_detail_fmt,
                    units.formatDistance(p.climb.length / 1000), p.climb.gain.roundToInt(), duration(p.seconds)
                )
        }
        is LiveEvent.Fuel -> fuel(event.event, event.supply, repeat)
        is LiveEvent.ReserveLow ->
            string(R.string.live_alert_reserve_title_fmt, event.percent.roundToInt()) to
                string(R.string.live_alert_reserve_detail_fmt, event.recoverBelowWatts.roundToInt())
        is LiveEvent.Finale ->
            string(R.string.live_alert_finale_title_fmt, distance(event.metersLeft)) to
                string(R.string.live_alert_finale_detail_fmt, event.percent.roundToInt(), event.watts.roundToInt())
    }

    private fun kind(event: LiveEvent.Started): String =
        if (event.style == LiveStyle.TIME_TRIAL && event.hillClimb) string(R.string.live_hill_climb) else styleName(event.style)

    private fun kindAndLength(event: LiveEvent.Started): String =
        kind(event) + ", " + units.formatDistance(event.meters / 1000)

    private fun climbsAndTime(event: LiveEvent.Started): String = when (event.climbs) {
        0 -> string(R.string.live_alert_climbs_none_fmt, duration(event.seconds))
        1 -> string(R.string.live_alert_climbs_one_fmt, duration(event.seconds))
        else -> string(R.string.live_alert_climbs_fmt, event.climbs, duration(event.seconds))
    }

    private fun fuel(event: FuelEvent, supply: FuelSupply, repeat: Boolean): Pair<String, String> {
        if (!event.gel) return drink(event, supply)
        val title = string(if (event.caffeine) R.string.live_alert_caffeine_title else R.string.live_alert_gel_title)
        return title to when {
            repeat -> string(R.string.live_alert_gel_repeat)
            event.drink -> string(R.string.live_alert_gel_drink_fmt, supply.sips)
            else -> string(R.string.live_alert_gel_detail_fmt, supply.gelCarbs.roundToInt())
        }
    }

    /** Sagt auch, wie voll die Flasche danach ist. So merkt man, ob die Schlucke groß genug waren. */
    private fun drink(event: FuelEvent, supply: FuelSupply): Pair<String, String> {
        val per = supply.portionsPerBottle
        val drunk = supply.bottles * per - event.portionsLeft
        val left = event.portionsLeft % per
        val divisor = gcd(left, per)
        val level = when {
            left == 0 -> string(R.string.live_bottle_empty)
            left * 2 == per -> string(R.string.live_bottle_half)
            else -> string(R.string.live_bottle_fraction_fmt, left / divisor, per / divisor)
        }
        val bottle = (drunk - 1) / per + 1
        // Eine zweistellige Nummer schnitte der Karoo ab.
        val title = if (supply.bottles > 1 && bottle < 10) {
            string(R.string.live_alert_drink_bottle_title_fmt, bottle)
        } else {
            string(R.string.live_alert_drink_title)
        }
        return title to string(R.string.live_alert_drink_detail_fmt, supply.sips, level)
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a.coerceAtLeast(1) else gcd(b, a % b)

    // ------------------------------------------------------------------
    // Menüs
    // ------------------------------------------------------------------

    /** Was die App zur geladenen Strecke errechnet hat, solange noch nicht gefahren wird. */
    fun course(live: LiveOutput): String {
        val overview = live.overview
        return when {
            overview != null -> {
                val detail = if (overview.style == LiveStyle.TIME_TRIAL) {
                    string(R.string.course_start_fmt, overview.watts.roundToInt(), duration(overview.seconds))
                } else {
                    climbsAndTime(overview)
                }
                val climb = live.nextClimb?.let {
                    string(R.string.course_next_climb_fmt, distance(it.metersAhead), it.watts.roundToInt())
                }
                listOfNotNull(kindAndLength(overview), detail, climb).joinToString("\n")
            }
            live.status == LiveOutput.Status.NO_PROFILE -> string(R.string.course_no_profile)
            live.status == LiveOutput.Status.NO_ROUTE -> string(R.string.course_no_route)
            live.status == LiveOutput.Status.FINISHED -> string(R.string.live_finished)
            else -> string(R.string.live_computing)
        }
    }

    /** Das Profil in einer Zeile. */
    fun athleteSummary(a: AthleteSettings): String = when {
        a.criticalPowerWatts > 0 -> string(R.string.athlete_summary_cp_fmt, a.criticalPowerWatts)
        a.ftpWatts > 0 -> string(R.string.athlete_summary_ftp_fmt, a.ftpWatts)
        else -> null
    }?.let { power ->
        listOfNotNull(
            power,
            a.wPrimeJoule.takeIf { it > 0 }?.let { string(R.string.athlete_summary_w_prime_fmt, kilojoule(it)) },
            a.riderKg.takeIf { it > 0 }?.let { string(R.string.athlete_summary_weight_fmt, plain(it)) }
        ).joinToString(" · ")
    } ?: string(R.string.athlete_summary_empty)

    /** Was aus den Profilwerten folgt und was auffällt. */
    fun athleteHints(a: AthleteSettings): List<String> {
        val cp = a.criticalPowerWatts
        val ftp = a.ftpWatts
        val power = a.usedCpWatts
        if (power == 0) return listOf(string(R.string.athlete_missing))
        val wPrime = if (a.wPrimeJoule > 0) a.wPrimeJoule else AthleteSettings.DEFAULT_W_PRIME_JOULE
        // 50 W über CP: Ohne diesen Bezug sind 18 kJ für die meisten eine abstrakte Größe.
        val seconds = wPrime / 50
        return listOfNotNull(
            if (cp == 0) string(R.string.athlete_uses_ftp_fmt, ftp) else null,
            if (a.wPrimeJoule == 0) string(R.string.athlete_uses_w_prime_fmt, kilojoule(wPrime)) else null,
            string(R.string.athlete_summary_fmt, power + 50, seconds / 60, seconds % 60),
            if (cp > 0 && ftp > 0 && abs(cp - ftp) > CP_FTP_APART * ftp) string(R.string.athlete_cp_ftp_apart) else null
        )
    }

    /** Der Vorrat in einer Zeile. */
    fun fuelSummary(f: FuelSettings): String {
        if (!f.hasSupply) return string(R.string.fuel_nothing_short)
        val gels = f.gels + f.caffeineGels
        val supply = listOfNotNull(
            if (f.bottles > 0) string(R.string.fuel_summary_bottles_fmt, f.bottles, f.bottleMl, f.bottleCarbs) else null,
            when (gels) {
                0 -> null
                1 -> string(R.string.fuel_summary_gel_fmt, f.gelCarbs)
                else -> string(R.string.fuel_summary_gels_fmt, gels, f.gelCarbs)
            }
        ).joinToString(" · ")
        return if (f.enabled) supply else string(R.string.fuel_summary_off_fmt, supply)
    }

    /** Passt der Vorrat? @param courseSeconds Dauer der geladenen Strecke, falls bekannt. */
    fun fuelCheck(f: FuelSettings, courseSeconds: Double?): String {
        if (!f.hasSupply) return string(R.string.fuel_nothing)
        val total = string(R.string.fuel_total_fmt, f.totalCarbs, liters(f.bottles * f.bottleMl.toDouble()))
        val most = f.maxCarbsPerHour.toDouble()
        if (courseSeconds == null) {
            val minutes = FuelCheck.hours(f.totalCarbs.toDouble(), most) * 60
            return total + " " + string(R.string.fuel_lasts_fmt, duration((minutes / 10).roundToInt() * 600.0))
        }
        val hours = courseSeconds / 3600
        val time = duration(courseSeconds)
        if (hours <= FuelPlanner.NO_NEED_HOURS) return total + "\n" + string(R.string.fuel_not_needed_fmt, time)
        val carbs = FuelCheck.carbs(hours, most)
        val fluid = FuelCheck.fluid(hours)
        val missing = ((carbs - f.totalCarbs) / 5).roundToInt() * 5
        val verdict = listOfNotNull(
            if (missing >= MISSING_CARBS) string(R.string.fuel_missing_fmt, missing) else null,
            if (f.bottles * f.bottleMl < MISSING_DRINK * fluid.start) string(R.string.fuel_missing_drink) else null
        ).ifEmpty { listOf(string(R.string.fuel_fits)) }
        val need = string(
            R.string.fuel_need_fmt, time, (carbs / 5).roundToInt() * 5, liters(fluid.start), liters(fluid.endInclusive)
        )
        return total + "\n" + need + " " + verdict.joinToString(" ")
    }

    private fun liters(milliliters: Double): String = plain(milliliters / 1000)

    companion object {
        /** Ab hier steht der nächste Anstieg im Feld statt der Strecke bis ins Ziel. */
        private const val SHOW_CLIMB_WITHIN = 15_000.0

        /** CP und FTP liegen im Mittel gleichauf; mehr Abstand deutet auf einen Tippfehler. */
        private const val CP_FTP_APART = 0.12

        /** Weniger als ein halbes Gel fehlt nicht wirklich. */
        private const val MISSING_CARBS = 15
        private const val MISSING_DRINK = 0.8

        /** Mit deutschem Komma, ohne überflüssige Null. */
        fun plain(value: Double): String = String.format(Locale.GERMANY, "%.1f", value).removeSuffix(",0")

        fun kilojoule(joule: Int): String = plain(joule / 1000.0)

        /** Für Eingabefelder: Was gespeichert ist, muss nach dem Bearbeiten genau so wieder herauskommen. */
        fun exactKilojoule(joule: Int): String =
            String.format(Locale.GERMANY, "%.3f", joule / 1000.0).trimEnd('0').removeSuffix(",")
    }
}
