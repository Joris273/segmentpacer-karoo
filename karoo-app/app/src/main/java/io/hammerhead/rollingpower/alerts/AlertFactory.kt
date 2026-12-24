package io.hammerhead.rollingpower.alerts

import android.content.Context
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.rollingpower.R
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.pacing.PacingEngine
import io.hammerhead.rollingpower.pacing.UnitFormatter
import kotlin.math.roundToInt

/**
 * Baut die In-Ride-Meldungen für Trinken und Verpflegung.
 *
 * Liegt bewusst außerhalb des Extension-Service, weil die Einstell-Screens dieselben
 * Meldungen zum Ausprobieren erzeugen. Würde jede Seite ihre eigene Variante bauen, wichen
 * Testmeldung und echte Meldung früher oder später voneinander ab.
 *
 * Wichtig: `backgroundColor` und `textColor` von [InRideAlert] sind im SDK mit `@ColorRes`
 * annotiert — hier gehören Ressourcen-IDs hin, keine ARGB-Werte.
 */
object AlertFactory {

    /*
     * Tonmuster.
     *
     * Die erste Fassung (zweimal 880 Hz und ein 420 ms langer 1046-Hz-Ton) war im Fahrtest
     * schlicht unangenehm: hohe Frequenzen, gleicher Ton wiederholt, zu lang. Ersetzt durch
     * musikalische Intervalle im C-Dur-Dreiklang, tiefer und kürzer:
     *
     *   Trinken  C5 -> G5   (Quinte aufwärts, zwei Töne)
     *   Gel      C5 -> E5 -> G5  (aufsteigend)
     *   Koffein  G5 -> E5 -> C5  (dieselben Töne absteigend)
     *
     * Aufsteigend gegen absteigend ist beim Fahren wesentlich sicherer zu unterscheiden als
     * "drei Töne gegen vier" — man muss nicht zählen, sondern hört die Richtung.
     * Lautstärke lässt sich über PlayBeepPattern nicht steuern, nur Tonhöhe und Dauer.
     */
    private const val C5 = 523
    private const val E5 = 659
    private const val G5 = 784

    val BEEP_DRINK = listOf(
        PlayBeepPattern.Tone(C5, 140),
        PlayBeepPattern.Tone(null, 60),
        PlayBeepPattern.Tone(G5, 200)
    )

    private val BEEP_GEL_NORMAL = listOf(
        PlayBeepPattern.Tone(C5, 120),
        PlayBeepPattern.Tone(null, 50),
        PlayBeepPattern.Tone(E5, 120),
        PlayBeepPattern.Tone(null, 50),
        PlayBeepPattern.Tone(G5, 180)
    )

    private val BEEP_GEL_CAFFEINE = listOf(
        PlayBeepPattern.Tone(G5, 120),
        PlayBeepPattern.Tone(null, 50),
        PlayBeepPattern.Tone(E5, 120),
        PlayBeepPattern.Tone(null, 50),
        PlayBeepPattern.Tone(C5, 180)
    )

    /**
     * W′-Warnung: zwei tiefe, gleiche Töne.
     *
     * Bewusst anders als Trinken (aufwärts) und Gel (auf-/absteigend): Diese Meldung sagt
     * „nimm Tempo raus“ und soll beim Fahren ohne Hinsehen unterscheidbar sein.
     */
    private const val G4 = 392

    val BEEP_W_PRIME = listOf(
        PlayBeepPattern.Tone(G4, 180),
        PlayBeepPattern.Tone(null, 70),
        PlayBeepPattern.Tone(G4, 180)
    )

    /** Start, Anstieg, Finale: ein einzelner Ton, denn hier ist nichts sofort zu tun. */
    val BEEP_INFO = listOf(PlayBeepPattern.Tone(E5, 200))

    /**
     * Feste Anzeigedauer für W′-Warnungen (Audit M2), entkoppelt von den
     * Verpflegungs-Einstellungen (`nutrition.alertSeconds`).
     */
    const val DEFAULT_WPRIME_ALERT_SECONDS = PacingEngine.W_PRIME_ALERT_SECONDS

    fun beepForGel(type: GelType): List<PlayBeepPattern.Tone> =
        if (type == GelType.CAFFEINE) BEEP_GEL_CAFFEINE else BEEP_GEL_NORMAL

    fun wPrimeLow(
        context: Context,
        id: String,
        floorPercent: Int,
        actualPercent: Double,
        alertSeconds: Int
    ): InRideAlert = InRideAlert(
        id = id,
        icon = R.drawable.ic_alert_wprime,
        title = context.getString(R.string.alert_wprime_title),
        detail = context.getString(
            R.string.alert_wprime_detail_fmt,
            actualPercent.roundToInt().coerceIn(0, 100),
            floorPercent
        ),
        autoDismissMs = alertSeconds.toLong() * 1000L,
        backgroundColor = R.color.alert_wprime_bg,
        textColor = R.color.alert_text
    )

    fun drink(
        context: Context,
        id: String,
        rideMinutes: Int,
        alertSeconds: Int
    ): InRideAlert = InRideAlert(
        id = id,
        icon = R.drawable.ic_alert_drink,
        title = context.getString(R.string.alert_drink_title),
        detail = context.getString(R.string.alert_drink_detail_fmt, rideMinutes),
        autoDismissMs = alertSeconds.toLong() * 1000L,
        backgroundColor = R.color.alert_drink_bg,
        textColor = R.color.alert_text
    )

    fun gel(
        context: Context,
        id: String,
        type: GelType,
        where: String,
        skippedCount: Int,
        alertSeconds: Int,
        /** Zweite Erinnerung an dasselbe Gel. */
        repeat: Boolean = false
    ): InRideAlert {
        val caffeine = type == GelType.CAFFEINE
        return InRideAlert(
            id = id,
            icon = if (caffeine) R.drawable.ic_alert_gel_caffeine else R.drawable.ic_alert_gel_normal,
            title = context.getString(
                if (caffeine) R.string.alert_gel_caffeine_title else R.string.alert_gel_normal_title
            ),
            detail = when {
                repeat -> context.getString(R.string.alert_gel_detail_repeat_fmt, where)
                skippedCount > 0 ->
                    context.getString(R.string.alert_gel_detail_skipped_fmt, where, skippedCount)
                else -> context.getString(R.string.alert_gel_detail_fmt, where)
            },
            autoDismissMs = alertSeconds.toLong() * 1000L,
            backgroundColor = if (caffeine) {
                R.color.alert_gel_caffeine_bg
            } else {
                R.color.alert_gel_normal_bg
            },
            textColor = R.color.alert_text
        )
    }

    /** Meldung der Live-Rechnung. */
    fun live(
        context: Context,
        id: String,
        event: LiveEvent,
        units: UnitFormatter,
        repeat: Boolean = false
    ): InRideAlert {
        val (title, detail) = LiveTexts(context, units).alert(event, repeat)
        val (icon, background) = when (event) {
            is LiveEvent.Fuel -> when {
                event.event.caffeine -> R.drawable.ic_alert_gel_caffeine to R.color.alert_gel_caffeine_bg
                event.event.gel -> R.drawable.ic_alert_gel_normal to R.color.alert_gel_normal_bg
                else -> R.drawable.ic_alert_drink to R.color.alert_drink_bg
            }
            is LiveEvent.ReserveLow -> R.drawable.ic_alert_wprime to R.color.alert_wprime_bg
            is LiveEvent.ClimbAhead -> R.drawable.ic_alert_climb to R.color.alert_info_bg
            is LiveEvent.Started, is LiveEvent.Finale -> R.drawable.ic_alert_flag to R.color.alert_info_bg
        }
        return InRideAlert(
            id = id,
            icon = icon,
            title = title,
            detail = detail,
            autoDismissMs = PacingEngine.LIVE_ALERT_SECONDS * 1000L,
            backgroundColor = background,
            textColor = R.color.alert_text
        )
    }
}
