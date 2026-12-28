package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.live.ClimbView
import io.hammerhead.rollingpower.live.Course
import io.hammerhead.rollingpower.live.FreeClimb
import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.LiveCoach
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.live.LiveInput
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.live.LiveStyle
import io.hammerhead.rollingpower.live.Rider
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.PacingMode
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import io.hammerhead.rollingpower.model.TargetStatusColor
import kotlin.math.roundToInt

/**
 * Reine, Android-freie Pacing-Engine, die sämtliche Rechen- und Zustandsautomaten eines
 * 1-Hz-Ticks koordiniert.
 *
 * Entkoppelt die Kernlogik von `KarooExtension`, `RemoteViews` und Android-APIs, sodass
 * vollständige Langzeit- und Mehr-Fahrten-Szenarien deterministisch als JVM-Unit-Tests
 * geprüft werden können.
 *
 * Zwei Wege führen zur Vorgabe: der feste Plan mit seinen Segmenten und die Live-Rechnung
 * ([LiveCoach]). Welcher gilt, sagt [TickInput.mode]; der jeweils andere ruht.
 *
 * Nicht thread-sicher — gehört wie zuvor ausschließlich dem Tick-Thread.
 *
 * @param worker führt die Suche nach der Live-Vorgabe aus, im Service auf einem eigenen Thread.
 */
class PacingEngine(worker: (() -> Unit) -> Unit = { it() }) {

    /** Ereignis einer fälligen In-Ride-Meldung (UI-neutral; Mapping auf `InRideAlert` im Service). */
    sealed class AlertEvent {
        data class WPrimeLow(val segmentId: String?, val floorPercent: Int, val actualPercent: Double) : AlertEvent()
        data class Hydration(val rideTimeSeconds: Long) : AlertEvent()

        /** @param repeat zweite und letzte Erinnerung an dasselbe Gel. */
        data class Nutrition(val trigger: NutritionTrigger, val repeat: Boolean = false) : AlertEvent()

        /** Meldung der Live-Rechnung. @param repeat zweite Erinnerung an dasselbe Gel. */
        data class Live(val event: LiveEvent, val repeat: Boolean = false) : AlertEvent()
    }

    /**
     * Erinnerung, die zusätzlich zur Meldung noch eine Weile in der Zielkachel steht. Die
     * Einblendung des Karoo ist nach Sekunden weg — wer da gerade auf die Straße schaut, findet
     * sie so trotzdem noch.
     */
    data class OpenReminder(val gel: GelType?, val drink: Boolean)

    /** Alle Roh-Eingaben eines Ticks (bereits aus den Binder-Schnappschüssen extrahiert). */
    data class TickInput(
        val nowMillis: Long,
        val settings: AppSettings,
        val athlete: AthleteSettings,
        val rideActive: Boolean,
        val ridePaused: Boolean,
        val autoPaused: Boolean,
        val nav: NavSnapshot,
        val rideDistanceMeters: Double,
        val distanceReceived: Boolean,
        /** Wanduhr — nur für die Zuordnung einer gesicherten Fahrt nach einem Neustart. */
        val wallMillis: Long = 0L,
        /** Zeit seit Fahrtbeginn einschließlich Pausen, `null` solange unbekannt. */
        val totalTimeSeconds: Long? = null,
        /** Aktuelle Geschwindigkeit, `null` wenn der Karoo gerade keine kennt (ohne GPS und Sensor). */
        val speedMetersPerSecond: Double? = null,
        /** An jedes Gel nach kurzer Zeit ein zweites Mal erinnern. */
        val gelRepeatEnabled: Boolean = true,
        val mode: PacingMode = PacingMode.PLAN,
        /** Werte des Fahrers für die Live-Rechnung, `null` ohne CP und FTP. */
        val rider: Rider? = null,
        val supply: FuelSupply? = null,
        /** Höhenprofil der geladenen Route. */
        val course: Course? = null,
        /** Anstieg, den der Karoo gerade selbst erkennt. Er zählt nur ohne Höhenprofil. */
        val freeClimb: FreeClimb? = null
    )

    /** Vollständiges Ergebnis eines Ticks für Broadcasts, Views, Logs und Trace. */
    data class TickOutput(
        val progress: ProgressResult,
        val activeSegment: PacingSegment?,
        val targetWatts: Int?,
        val windowNowMillis: Long,
        val windowRestarted: Boolean,
        val lastPauseMillis: Long,
        val rollingAverage: Double?,
        val rollingSampleCount: Int,
        val segmentAverage: Double?,
        val referencePower: Double?,
        val candidateColor: TargetStatusColor,
        val color: TargetStatusColor,
        val wPrimePercent: Double?,
        val wPrimeJoule: Double?,
        val wPrimeDepleting: Boolean,
        val wPrimeInputWatts: Double?,
        val wPrimeDeltaSeconds: Double?,
        val wPrimeNegativeJustCrossed: Boolean,
        val rideTimeSeconds: Long,
        val rideTimeSource: RideTimeSource.Source,
        val bufferSample: Double?,
        val powerRaw: Double?,
        val power3s: Double?,
        val sensorOnline: Boolean,
        /**
         * Während der Fahrt kommt seit Sekunden keine Leistung mehr. Die Schnitte darüber sind
         * dann alte Werte und dürfen nirgends mehr als aktuelle erscheinen.
         */
        val powerMissing: Boolean,
        /** Auch die 3-s-Leistung fehlt: W′ steht still. */
        val wPrimeSignalMissing: Boolean,
        val skipOffset: Int,
        val hydrationIndex: Long?,
        val nutritionFired: Int,
        val openReminder: OpenReminder?,
        /** Ohne GPS selbst gezählte Meter seit Fahrtbeginn, und ob es gerade mehr werden. */
        val bridgedMeters: Double,
        val bridgingDistance: Boolean,
        /** Ergebnis der Prüfung, ob nach einem Neustart dieselbe Fahrt weiterläuft. */
        val resume: RideResume.Decision,
        val dueAlert: AlertEvent?,
        /** Ergebnis der Live-Rechnung, `null` mit festem Plan. */
        val live: LiveOutput? = null,
        /** Inhalt des Bergfelds, in jedem Modus. */
        val climb: ClimbView? = null
    )

    private class PendingRepeat(val alert: AlertEvent, val dueAtMillis: Long)

    val powerBuffer = RollingPowerBuffer()
    val livePower = PowerSampleSource()
    val smoothed3sPower = PowerSampleSource()
    val segmentRolling = SegmentRollingAverage()
    val windowClock = WindowClock()
    val distanceBridge = DistanceBridge()
    val routeProgress = RouteProgressTracker()

    /** Position auf der Route fürs Bergfeld, wenn der feste Plan selbst nach Tacho-Distanz läuft. */
    private val climbProgress = RouteProgressTracker()
    val segmentResolver = SegmentResolver()
    val colorMachine = ColorStateMachine()
    val rideTime = RideTimeSource()
    val hydrationTimer = HydrationTimer()
    val nutritionScheduler = NutritionScheduler()
    val wPrime = WPrimeBalance()
    val wPrimeAlarm = WPrimeAlarm()
    val alertQueue = AlertQueue<AlertEvent>()
    val live = LiveCoach(worker)
    private val resume = RideResume()

    var lastProgressKm: Double = 0.0
        private set
    private var lastBufferSampleAt: Long = 0L
    private var lastWPrimeTickMillis: Long = 0L
    private var wPrimeNegativeLogged: Boolean = false

    private var lastLiveTickMillis: Long = 0L

    /** Abschnitt der Live-Rechnung; an jedem Anstieg beginnt der Abschnittsschnitt neu. */
    private var liveSection: String? = null

    private var gelRepeat: PendingRepeat? = null
    private var openGel: GelType? = null
    private var openGelUntilMillis: Long = 0L
    private var openDrinkUntilMillis: Long = 0L

    fun onPowerSample(value: Double?, alive: Boolean, atMillis: Long) {
        if (alive && value != null) {
            livePower.onStreaming(value, atMillis)
        } else if (!alive) {
            livePower.onSignalLost()
        }
    }

    fun onSmoothed3sSample(value: Double?, alive: Boolean, atMillis: Long) {
        if (alive && value != null) {
            smoothed3sPower.onStreaming(value, atMillis)
        } else if (!alive) {
            smoothed3sPower.onSignalLost()
        }
    }

    fun onRideTimeSample(value: Double?, alive: Boolean) {
        if (alive && value != null) {
            rideTime.onStreamValue(value)
        } else if (!alive) {
            rideTime.onStreamLost()
        }
    }

    fun shiftSegment(delta: Int, segments: List<PacingSegment>) {
        segmentResolver.shift(delta, lastProgressKm, segments)
    }

    fun clearSegmentPin() {
        segmentResolver.clearPin()
    }

    /** Die gelieferte Meldung hat den Karoo nicht erreicht — im nächsten Tick erneut versuchen. */
    fun onAlertDispatchFailed() {
        alertQueue.dispatchFailed()
    }

    /**
     * Audit C2: Sauberer Fahrtbeginn (`!isRideActive -> Recording/Paused`).
     *
     * @param saved zuletzt gesicherter Stand. Läuft tatsächlich noch dieselbe Fahrt — App-Absturz,
     *   Neustart des Karoo —, wird er nach kurzer Prüfung übernommen (siehe [RideResume]).
     */
    fun prepareForRideStart(saved: RideSnapshot? = null, nowMillis: Long = 0L, wallMillis: Long = 0L) {
        clearRideState()
        resume.begin(saved, nowMillis, wallMillis)
    }

    /** Vollständiger Reset beim Übergang in `RideState.Idle`. */
    fun reset() {
        clearRideState()
        livePower.reset()
        smoothed3sPower.reset()
        segmentResolver.reset()
        lastProgressKm = 0.0
    }

    private fun clearRideState() {
        powerBuffer.reset()
        segmentRolling.reset()
        windowClock.reset()
        lastBufferSampleAt = 0L
        distanceBridge.reset()
        routeProgress.reset()
        climbProgress.reset()
        colorMachine.reset()
        rideTime.reset()
        hydrationTimer.reset()
        nutritionScheduler.reset()
        alertQueue.reset()
        wPrime.reset()
        wPrimeAlarm.reset()
        live.reset()
        lastLiveTickMillis = 0L
        liveSection = null
        lastWPrimeTickMillis = 0L
        wPrimeNegativeLogged = false
        gelRepeat = null
        openGel = null
        openGelUntilMillis = 0L
        openDrinkUntilMillis = 0L
        resume.reset()
    }

    /**
     * Stand zum Sichern, oder `null`, solange noch geprüft wird, ob ein früherer Stand gilt — der
     * darf bis dahin nicht überschrieben werden.
     */
    fun snapshot(input: TickInput, rideTimeSeconds: Long): RideSnapshot? {
        if (!input.rideActive || resume.pending) return null
        return RideSnapshot(
            savedAtWallMillis = input.wallMillis,
            rideTimeSeconds = rideTimeSeconds,
            rideMeters = input.rideDistanceMeters,
            bridgedMeters = distanceBridge.meters,
            rideStartWallMillis = input.totalTimeSeconds?.let { input.wallMillis - it * 1000L },
            wPrime = wPrime.state(),
            route = routeProgress.state(),
            nutrition = nutritionScheduler.state(),
            hydrationIndex = hydrationTimer.currentIndex,
            hydrationIntervalMinutes = input.settings.hydration.intervalMinutes,
            segmentPin = segmentResolver.state(),
            wPrimeAlarm = wPrimeAlarm.state(),
            live = live.state()
        )
    }

    fun tick(input: TickInput): TickOutput {
        val now = input.nowMillis
        val settings = input.settings
        val rideActive = input.rideActive
        val ridePaused = input.ridePaused
        val rideRecording = rideActive && !ridePaused
        val automatic = input.mode != PacingMode.PLAN

        // 0) Fahrzeit und — nach einem Neustart — die Frage, ob dieselbe Fahrt weiterläuft
        var rideTimeSeconds = rideTime.tick(now, rideRecording)
        val resumeDecision = if (rideActive) checkResume(input, rideTimeSeconds) else RideResume.Decision.NONE
        // Mit dem Stand kam eben auch die Fahrzeit zurück; der alte Wert brächte den Trink-Takt
        // durcheinander.
        if (resumeDecision == RideResume.Decision.RESUME) rideTimeSeconds = rideTime.tick(now, rideRecording)
        val undecided = resume.pending

        // 1) Routenfortschritt, Off-Route & Re-Anchor
        val bridgedMeters = distanceBridge.update(
            nowMillis = now,
            rideMeters = input.rideDistanceMeters.takeIf { input.distanceReceived },
            recording = rideRecording,
            speed = input.speedMetersPerSecond,
            watts = livePower.latestValue(now)
        )
        // Die Live-Rechnung hängt am Streckenprofil und braucht deshalb immer den Routen-km.
        val byRoute = automatic || settings.distanceBasis == DistanceBasis.ROUTE_DISTANCE
        val progress = routeProgress.update(input.nav, input.rideDistanceMeters, preferRoute = byRoute, bridgedMeters)
        val onCourse = if (byRoute) {
            progress
        } else {
            climbProgress.update(input.nav, input.rideDistanceMeters, preferRoute = true, bridgedMeters)
        }
        lastProgressKm = progress.km
        if (progress.reanchored || progress.routeChanged) {
            segmentResolver.reanchor()
            if (progress.routeChanged) segmentResolver.clearPin()
        }

        // 2) Segment
        val activeSegment = if (automatic || progress.reversed) {
            null
        } else {
            segmentResolver.resolve(progress.km, settings.segments)
        }

        // 3) Fensteruhr & Leistungsmittelung (im Idle inaktiv -> Audit C2)
        val windowNow = if (rideActive) {
            windowClock.advance(now, ridePaused)
        } else {
            0L
        }
        val windowRestarted = rideActive && windowClock.restartWindow
        if (windowRestarted) {
            powerBuffer.reset()
            segmentRolling.reset()
        }

        var bufferSample: Double? = null
        val rollingAverage: Double? = when {
            !rideActive -> null
            ridePaused -> powerBuffer.average
            else -> {
                val window = settings.rollingWindowSeconds
                val live = livePower.sampleFor(now)
                val sample = live?.takeIf { now - lastBufferSampleAt >= MIN_SAMPLE_SPACING_MS }
                bufferSample = sample
                if (sample != null) {
                    powerBuffer.add(sample, windowNow, window)
                    lastBufferSampleAt = now
                } else {
                    powerBuffer.trim(windowNow, window)
                }
                segmentRolling.add(sample, windowNow, window, activeSegment?.id ?: liveSection)
                powerBuffer.average
            }
        }
        val powerMissing = rideRecording && livePower.isMissing(now)
        val smoothed3sMissing = rideRecording && smoothed3sPower.isMissing(now)

        // 4a) Live-Rechnung. Mit festem Plan laufen nur Reserve und Ankunft mit, damit sie nach einem
        // Wechsel des Modus unterwegs stimmen, und das Bergfeld.
        val liveTick = if (undecided) null else tickLive(input, onCourse, activeSegment, automatic)
        val liveOutput = liveTick.takeIf { automatic }
        val targetWatts = if (automatic) liveOutput?.targetWatts else activeSegment?.targetWatts

        // 4b) W′-Bilanz für feste Pläne. Zielfeld und W′-Feld müssen dieselbe Reserve meinen.
        val planReserve = tickPlanReserve(input, undecided)
        val wPrimePercent = if (automatic) liveOutput?.reservePercent else planReserve.percent

        // 5) Referenzleistung & Farbe
        val referenceMissing = when {
            automatic -> powerMissing && smoothed3sMissing
            settings.referenceMetric == ReferenceMetric.SMOOTHED_3S -> smoothed3sMissing
            else -> powerMissing
        }
        val referencePower = if (referenceMissing) {
            // Der Schnitt besteht dann nur noch aus alten Werten.
            null
        } else if (automatic) {
            // Die Vorgabe berücksichtigt schon, was war. Es zählt, was gerade getreten wird.
            liveOutput?.comparedWatts
        } else {
            when (settings.referenceMetric) {
                ReferenceMetric.ROLLING_POWER -> rollingAverage?.takeIf {
                    powerBuffer.sampleCount >= minOf(MIN_SAMPLES_FOR_COLOR, settings.rollingWindowSeconds)
                }
                ReferenceMetric.SMOOTHED_3S -> smoothed3sPower.latestValue(now)
                ReferenceMetric.SEGMENT_ROLLING -> segmentRolling.average?.takeIf {
                    segmentRolling.sampleCount >=
                        minOf(MIN_SAMPLES_FOR_SEGMENT_COLOR, settings.rollingWindowSeconds)
                }
            }
        }
        // Der Spielraum des festen Plans gilt nur für ihn.
        val liveTolerance = ((targetWatts ?: 0) * (liveOutput?.tolerance ?: 0.0)).roundToInt()
        val candidate = colorMachine.evaluate(
            actualPower = referencePower,
            targetWatts = targetWatts,
            upperToleranceWatts = when {
                !automatic -> settings.upperToleranceWatts
                liveOutput?.allOut == true -> NO_LIMIT
                else -> liveTolerance
            },
            lowerToleranceWatts = when {
                !automatic -> settings.lowerToleranceWatts
                // Im Rennen ist die Zahl eine Obergrenze: Weniger ist nie falsch.
                liveOutput?.style == LiveStyle.RACE -> NO_LIMIT
                else -> liveTolerance
            },
            rideActive = rideActive,
            ridePaused = ridePaused
        )
        val color = if (referenceMissing) {
            colorMachine.forceGray()
        } else {
            colorMachine.update(
                candidate,
                now,
                if (automatic) {
                    LIVE_DEBOUNCE_SECONDS
                } else {
                    ColorStateMachine.effectiveDebounceSeconds(activeSegment, settings.debounceSeconds)
                }
            )
        }

        // 6) Erinnerungen & Alarme — solange offen ist, welche Fahrt läuft, ruht alles
        if (rideRecording && !undecided) {
            if (automatic) {
                liveOutput?.events?.forEach { enqueueLive(it, input) }
            } else {
                updateReminders(input, progress, activeSegment, wPrimePercent, rideTimeSeconds)
            }
            repeatGel(input)
        }
        val dueAlert = if (rideRecording) alertQueue.pollDue(now) else null
        repeatOf(dueAlert)?.let { repeat ->
            gelRepeat = if (input.gelRepeatEnabled) PendingRepeat(repeat, now + GEL_REPEAT_AFTER_MS) else null
        }

        return TickOutput(
            progress = progress,
            activeSegment = activeSegment,
            targetWatts = targetWatts,
            windowNowMillis = windowNow,
            windowRestarted = windowRestarted,
            lastPauseMillis = windowClock.lastPauseMillis,
            rollingAverage = rollingAverage,
            rollingSampleCount = powerBuffer.sampleCount,
            segmentAverage = if (rideActive) segmentRolling.average else null,
            referencePower = referencePower,
            candidateColor = candidate,
            color = color,
            wPrimePercent = wPrimePercent,
            wPrimeJoule = if (automatic) {
                wPrimePercent?.let { percent -> input.rider?.let { it.wPrime * percent / 100 } }
            } else {
                wPrime.joule
            },
            wPrimeDepleting = wPrime.depleting,
            wPrimeInputWatts = if (automatic) measuredPower(now) else planReserve.inputWatts,
            wPrimeDeltaSeconds = planReserve.deltaSeconds.takeIf { !automatic },
            wPrimeNegativeJustCrossed = planReserve.justNegative && !automatic,
            rideTimeSeconds = rideTimeSeconds,
            rideTimeSource = rideTime.currentSource,
            bufferSample = bufferSample,
            powerRaw = livePower.latestValue(now),
            power3s = smoothed3sPower.latestValue(now),
            sensorOnline = livePower.online,
            powerMissing = powerMissing,
            wPrimeSignalMissing = powerMissing && smoothed3sMissing,
            skipOffset = segmentResolver.currentSkipOffset,
            hydrationIndex = hydrationTimer.currentIndex,
            nutritionFired = nutritionScheduler.firedCount,
            openReminder = openReminder(now),
            bridgedMeters = bridgedMeters,
            bridgingDistance = distanceBridge.active,
            resume = resumeDecision,
            dueAlert = dueAlert,
            live = liveOutput,
            climb = liveTick?.climb
        )
    }

    /** 3-s-Leistung des Karoo, notfalls der einzelne Messwert. */
    private fun measuredPower(now: Long): Double? = smoothed3sPower.latestValue(now) ?: livePower.sampleFor(now)

    private class PlanReserve(
        val inputWatts: Double? = null,
        val deltaSeconds: Double? = null,
        val percent: Double? = null,
        val justNegative: Boolean = false
    )

    /**
     * W′-Bilanz für feste Pläne. Sie läuft in jedem Modus mit: Nach einem Wechsel unterwegs finge sie
     * sonst bei 100 % an oder rechnete die ganze Zwischenzeit auf einmal nach.
     */
    private fun tickPlanReserve(input: TickInput, undecided: Boolean): PlanReserve {
        val now = input.nowMillis
        val athlete = input.athlete
        if (!athlete.isConfigured) {
            wPrime.reset()
            lastWPrimeTickMillis = 0L
            return PlanReserve()
        }
        val measured = measuredPower(now)
        if (!input.rideActive || undecided) {
            lastWPrimeTickMillis = 0L
            // Solange offen ist, welcher Stand gilt, lieber keine Zahl als kurz 100 %.
            return PlanReserve(measured, percent = if (undecided) null else wPrime.percent ?: 100.0)
        }
        val watts = measured ?: if (input.ridePaused) 0.0 else null
        val dt = if (lastWPrimeTickMillis == 0L) 0.0 else (now - lastWPrimeTickMillis) / 1000.0
        lastWPrimeTickMillis = now
        wPrime.update(
            powerWatts = watts,
            deltaSeconds = dt,
            criticalPowerWatts = athlete.criticalPowerWatts.toDouble(),
            capacityJoule = athlete.wPrimeJoule.toDouble(),
            model = athlete.model,
            accumulateSubCp = !input.ridePaused
        )
        val percent = wPrime.percent
        val justNegative = percent != null && percent.isFinite() && percent < 0.0 && !wPrimeNegativeLogged
        if (justNegative) wPrimeNegativeLogged = true
        return PlanReserve(watts, dt, percent, justNegative)
    }

    // ------------------------------------------------------------------
    // Live-Rechnung
    // ------------------------------------------------------------------

    private fun tickLive(
        input: TickInput,
        progress: ProgressResult,
        segment: PacingSegment?,
        automatic: Boolean
    ): LiveOutput {
        val now = input.nowMillis
        val seconds = if (lastLiveTickMillis == 0L) 0.0 else (now - lastLiveTickMillis) / 1000.0
        lastLiveTickMillis = if (input.rideActive) now else 0L
        val onRoute = input.nav.navigatingRoute && !progress.reversed
        val out = live.tick(
            LiveInput(
                nowMillis = now,
                seconds = seconds,
                rideActive = input.rideActive,
                paused = input.ridePaused,
                watts = measuredPower(now),
                rider = input.rider,
                supply = input.supply,
                style = when (input.mode) {
                    PacingMode.TIME_TRIAL -> LiveStyle.TIME_TRIAL
                    PacingMode.RACE -> LiveStyle.RACE
                    PacingMode.AUTO, PacingMode.PLAN -> null
                },
                course = input.course.takeIf { onRoute },
                meters = when (progress.source) {
                    ProgressSource.RIDE -> null
                    else -> progress.km * 1000
                }.takeIf { onRoute },
                speed = input.speedMetersPerSecond,
                anchored = progress.source != ProgressSource.ROUTE_PENDING,
                offRoute = progress.offRoute || progress.uncertain,
                pacing = automatic,
                planWatts = segment?.targetWatts?.toDouble(),
                freeClimb = input.freeClimb
            )
        )
        liveSection = out.section.takeIf { automatic }
        return out
    }

    private fun enqueueLive(event: LiveEvent, input: TickInput) {
        val now = input.nowMillis
        val (priority, seconds) = when (event) {
            is LiveEvent.ReserveLow -> {
                if (!input.athlete.alertsEnabled) return
                PRIORITY_W_PRIME to W_PRIME_ALERT_SECONDS
            }
            is LiveEvent.Fuel -> {
                if (event.event.gel) {
                    gelRepeat = null
                    openGel = if (event.event.caffeine) GelType.CAFFEINE else GelType.NORMAL
                    openGelUntilMillis = now + GEL_OPEN_MS
                }
                if (event.event.drink) openDrinkUntilMillis = now + DRINK_OPEN_MS
                (if (event.event.gel) PRIORITY_GEL else PRIORITY_DRINK) to LIVE_ALERT_SECONDS
            }
            is LiveEvent.ClimbAhead -> PRIORITY_CLIMB to LIVE_ALERT_SECONDS
            is LiveEvent.Started, is LiveEvent.Finale -> PRIORITY_INFO to LIVE_ALERT_SECONDS
        }
        alertQueue.enqueue(
            AlertEvent.Live(event),
            priority = priority,
            displayMillis = seconds * 1000L,
            // Zwei Trinkmeldungen oder zwei Anstiege hintereinander helfen niemandem.
            replaceKey = when (event) {
                is LiveEvent.ClimbAhead -> "climb"
                is LiveEvent.Fuel -> if (event.event.gel) null else "drink"
                else -> null
            }
        )
    }

    /** Dieselbe Meldung als zweite Erinnerung, oder `null`, wenn sie nicht wiederholt wird. */
    private fun repeatOf(alert: AlertEvent?): AlertEvent? = when (alert) {
        is AlertEvent.Nutrition -> alert.copy(repeat = true).takeIf { !alert.repeat }
        is AlertEvent.Live -> alert.copy(repeat = true)
            .takeIf { !alert.repeat && (alert.event as? LiveEvent.Fuel)?.event?.gel == true }
        else -> null
    }

    // ------------------------------------------------------------------
    // Fortsetzung nach einem Neustart
    // ------------------------------------------------------------------

    private fun checkResume(input: TickInput, rideTimeSeconds: Long): RideResume.Decision {
        val decision = resume.update(
            nowMillis = input.nowMillis,
            wallMillis = input.wallMillis,
            rideTimeSeconds = rideTimeSeconds.takeIf { rideTime.currentSource == RideTimeSource.Source.STREAM },
            rideMeters = input.rideDistanceMeters.takeIf { input.distanceReceived },
            totalSeconds = input.totalTimeSeconds
        )
        val saved = resume.snapshot
        when (decision) {
            RideResume.Decision.RESUME -> {
                resume.reset()
                if (saved != null) restore(saved, input)
            }
            RideResume.Decision.NEW -> resume.reset()
            RideResume.Decision.NONE, RideResume.Decision.WAIT -> Unit
        }
        return decision
    }

    private fun restore(saved: RideSnapshot, input: TickInput) {
        // In einer kurzen Lücke wurde vermutlich weitergefahren. Was darüber hinausgeht, war sehr
        // wahrscheinlich eine Pause.
        val gapSeconds = ((input.wallMillis - saved.savedAtWallMillis) / 1000.0).coerceAtLeast(0.0)
        val riddenSeconds = gapSeconds.coerceAtMost(RIDDEN_GAP_SECONDS)
        // Startet das ganze Gerät neu, fehlt dem Karoo bis zu eine Minute. Diese Strecke zählt wie
        // ein Stück ohne GPS, damit alle gesicherten Bezugspunkte weiter stimmen.
        val lostMeters = if (input.distanceReceived) {
            (saved.rideMeters - input.rideDistanceMeters).coerceAtLeast(0.0)
        } else {
            0.0
        }

        distanceBridge.restore(saved.bridgedMeters + lostMeters)
        routeProgress.restore(saved.route, uncountedMeters = riddenSeconds * RIDDEN_GAP_MAX_SPEED)
        nutritionScheduler.restore(saved.nutrition)
        segmentResolver.restore(saved.segmentPin)
        wPrimeAlarm.restore(saved.wPrimeAlarm)
        saved.live?.let { live.restore(it, restSeconds = gapSeconds - riddenSeconds, rider = input.rider) }
        // Der Index zählt Intervalle; mit einem anderen Intervall sagt er nichts mehr.
        if (saved.hydrationIntervalMinutes == input.settings.hydration.intervalMinutes) {
            hydrationTimer.restore(saved.hydrationIndex)
        }
        if (rideTime.currentSource != RideTimeSource.Source.STREAM) rideTime.restore(saved.rideTimeSeconds)

        saved.wPrime?.let { state ->
            wPrime.restore(state)
            wPrime.recoverAtRest(
                seconds = gapSeconds - riddenSeconds,
                criticalPowerWatts = input.athlete.criticalPowerWatts.toDouble(),
                model = input.athlete.model
            )
        }
    }

    // ------------------------------------------------------------------
    // Erinnerungen
    // ------------------------------------------------------------------

    private fun updateReminders(
        input: TickInput,
        progress: ProgressResult,
        activeSegment: PacingSegment?,
        wPrimePercent: Double?,
        rideTimeSeconds: Long
    ) {
        val now = input.nowMillis
        val hydration = input.settings.hydration
        val nutrition = input.settings.nutrition

        wPrimeAlarm.update(activeSegment, wPrimePercent, input.athlete.alertsEnabled, now)?.let { floor ->
            alertQueue.enqueue(
                AlertEvent.WPrimeLow(activeSegment?.id, floor, wPrimePercent ?: 0.0),
                priority = PRIORITY_W_PRIME,
                displayMillis = W_PRIME_ALERT_SECONDS * 1000L,
                replaceKey = "wprime"
            )
        }

        if (hydrationTimer.update(rideTimeSeconds, hydration.intervalMinutes, hydration.enabled)) {
            openDrinkUntilMillis = now + DRINK_OPEN_MS
            alertQueue.enqueue(
                AlertEvent.Hydration(rideTimeSeconds),
                priority = PRIORITY_DRINK,
                displayMillis = hydration.alertSeconds * 1000L,
                replaceKey = "drink"
            )
        }

        // In Gegenrichtung zählen die Kilometer des Plans von hinten — dann lieber gar keine Gels.
        val reliable = progress.settled && !progress.reversed &&
            (progress.source != ProgressSource.RIDE || input.distanceReceived)
        nutritionScheduler.update(
            km = progress.km,
            points = nutrition.points,
            enabled = nutrition.enabled,
            progressReliable = reliable,
            rideMeters = (input.rideDistanceMeters + distanceBridge.meters).takeIf { input.distanceReceived }
        )?.let { trigger ->
            gelRepeat = null
            openGel = trigger.point.type
            openGelUntilMillis = now + GEL_OPEN_MS
            alertQueue.enqueue(
                AlertEvent.Nutrition(trigger),
                priority = PRIORITY_GEL,
                displayMillis = nutrition.alertSeconds * 1000L
            )
        }

    }

    private fun repeatGel(input: TickInput) {
        val repeat = gelRepeat ?: return
        val now = input.nowMillis
        if (now < repeat.dueAtMillis) return
        gelRepeat = null
        val planned = repeat.alert is AlertEvent.Nutrition
        val wanted = if (planned) input.settings.nutrition.enabled else input.supply != null
        // Nach einer langen Pause ist die Wiederholung überholt.
        if (!wanted || now - repeat.dueAtMillis > GEL_REPEAT_STALE_MS) return
        alertQueue.enqueue(
            repeat.alert,
            priority = PRIORITY_GEL_REPEAT,
            displayMillis = (if (planned) input.settings.nutrition.alertSeconds else LIVE_ALERT_SECONDS) * 1000L
        )
    }

    private fun openReminder(now: Long): OpenReminder? {
        val gel = openGel?.takeIf { now < openGelUntilMillis }
        val drink = now < openDrinkUntilMillis
        return if (gel != null || drink) OpenReminder(gel, drink) else null
    }

    companion object {
        const val MIN_SAMPLE_SPACING_MS = 900L
        const val MIN_SAMPLES_FOR_COLOR = 15
        const val MIN_SAMPLES_FOR_SEGMENT_COLOR = 5

        /** Feste Anzeigedauer der W′-Warnung, unabhängig von den Verpflegungs-Einstellungen (Audit M2). */
        const val W_PRIME_ALERT_SECONDS = 10

        /** Zweite Erinnerung an ein Gel — spät genug, um beim Kauen nicht zu nerven. */
        const val GEL_REPEAT_AFTER_MS = 75_000L
        private const val GEL_REPEAT_STALE_MS = 180_000L

        /** So lange steht die Erinnerung zusätzlich in der Zielkachel. */
        const val GEL_OPEN_MS = 120_000L
        const val DRINK_OPEN_MS = 60_000L

        /**
         * So lange nach dem letzten gesicherten Stand gilt die Lücke bis zum Neustart als gefahren:
         * W′ erholt sich in dieser Zeit nicht, und die Position darf weiter vorn liegen.
         */
        const val RIDDEN_GAP_SECONDS = 300.0

        /** Höchstens so schnell (m/s) kam der Fahrer in dieser Lücke voran. */
        private const val RIDDEN_GAP_MAX_SPEED = 20.0

        /** Anzeigedauer der Meldungen aus der Live-Rechnung. */
        const val LIVE_ALERT_SECONDS = 12

        private const val PRIORITY_CLIMB = 4
        private const val PRIORITY_W_PRIME = 3
        private const val PRIORITY_GEL = 2
        private const val PRIORITY_GEL_REPEAT = 1
        private const val PRIORITY_INFO = 1
        private const val PRIORITY_DRINK = 0

        private const val LIVE_DEBOUNCE_SECONDS = 3
        private const val NO_LIMIT = 100_000
    }
}
