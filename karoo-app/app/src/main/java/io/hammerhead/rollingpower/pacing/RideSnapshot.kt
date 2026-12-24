package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.live.LiveCoach

/**
 * Stand einer laufenden Fahrt, wie er alle paar Sekunden gesichert wird.
 *
 * Damit überlebt die Fahrt einen Absturz der App ebenso wie einen Neustart des Karoo: Routen-
 * kilometer, erledigte Gels, Trink-Takt, W′ und ein von Hand gewähltes Segment gehen weiter, statt
 * mitten im Rennen bei null zu beginnen. Gespeichert wird sie als JSON, siehe `RideSnapshotJson`.
 */
data class RideSnapshot(
    /** Wanduhr beim Sichern. */
    val savedAtWallMillis: Long,
    /** Reine Aufzeichnungszeit. */
    val rideTimeSeconds: Long,
    /** Tacho-Distanz der Fahrt. */
    val rideMeters: Double,
    /** Ohne GPS zusätzlich selbst gezählte Strecke; [route] und [nutrition] rechnen damit. */
    val bridgedMeters: Double = 0.0,
    /** Wanduhr beim Fahrtbeginn, aus der Gesamtzeit einschließlich Pausen; `null` = unbekannt. */
    val rideStartWallMillis: Long?,
    /** Der Karoo hat diese Fahrt ordentlich beendet. */
    val ended: Boolean = false,
    val wPrime: WPrimeBalance.State?,
    val route: RouteProgressTracker.State,
    val nutrition: NutritionScheduler.State,
    val hydrationIndex: Long?,
    /** Intervall, auf das sich [hydrationIndex] bezieht. */
    val hydrationIntervalMinutes: Int,
    val segmentPin: SegmentResolver.State?,
    val wPrimeAlarm: WPrimeAlarm.State,
    /** Reserve, Ermüdung und Verpflegung der Live-Rechnung; `null` mit festem Plan. */
    val live: LiveCoach.State? = null
)
