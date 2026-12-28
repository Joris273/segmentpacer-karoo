package io.hammerhead.rollingpower

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.ActiveRideProfile
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.OnStreamState
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.TurnScreenOn
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.UpdateNumericConfig
import io.hammerhead.karooext.models.UserProfile
import io.hammerhead.karooext.models.ViewConfig
import io.hammerhead.rollingpower.alerts.AlertFactory
import io.hammerhead.rollingpower.alerts.LiveTexts
import io.hammerhead.rollingpower.data.DiagnosticsLog
import io.hammerhead.rollingpower.data.SettingsManager
import io.hammerhead.rollingpower.live.ClimbView
import io.hammerhead.rollingpower.live.Course
import io.hammerhead.rollingpower.live.FreeClimb
import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.live.LiveStyle
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.PacingMode
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import io.hammerhead.rollingpower.model.TargetStatusColor
import io.hammerhead.rollingpower.model.WPrimeZone
import io.hammerhead.rollingpower.pacing.Clock
import io.hammerhead.rollingpower.pacing.DistanceUnit
import io.hammerhead.rollingpower.pacing.NavSnapshot
import io.hammerhead.rollingpower.pacing.PacingEngine
import io.hammerhead.rollingpower.pacing.PowerSampleSource
import io.hammerhead.rollingpower.pacing.ProgressResult
import io.hammerhead.rollingpower.pacing.ProgressSource
import io.hammerhead.rollingpower.pacing.RideResume
import io.hammerhead.rollingpower.pacing.RideTimeSource
import io.hammerhead.rollingpower.pacing.TargetViewLayout
import io.hammerhead.rollingpower.pacing.TargetViewState
import io.hammerhead.rollingpower.pacing.TickTrace
import io.hammerhead.rollingpower.pacing.UnitFormatter
import io.hammerhead.rollingpower.pacing.ViewRenderCoordinator
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.lang.reflect.Field
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ## Thread-Invariante — beim Ändern unbedingt einhalten
 *
 * Es gibt hier genau zwei Arten von Threads:
 *
 *  - **Binder-Threads** liefern die Stream- und Event-Callbacks des Karoo-Systems an. Sie
 *    dürfen ausschließlich `@Volatile`-Rohwerte schreiben — einzelne Zahlen oder
 *    unveränderliche Schnappschüsse wie [StreamSample]. Alles andere, was länger als eine
 *    Zuweisung dauert, gehört auf den Tick-Thread ([serviceScope]).
 *  - **Der Tick-Thread** besitzt [engine] allein. Sämtliche Logikobjekte liegen gekapselt in
 *    [PacingEngine] (rein, Android-frei, ohne Synchronisation).
 *  - **Der Rechen-Thread** ([solverExecutor]) bekommt fertige Aufgaben mit eigenen Kopien und legt
 *    ein unveränderliches Ergebnis ab. Er fasst weder [engine] noch Felder dieser Klasse an.
 */
class RollingPowerExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_NAME) {

    private data class StreamSample(
        val value: Double?,
        val alive: Boolean,
        val atMillis: Long,
        val epoch: Long = 0L
    )

    private data class DistanceSample(
        val meters: Double,
        val epoch: Long
    )

    // Schnappschüsse für die gezeichneten Felder, siehe [DrawnDataType].

    private data class TargetRenderSnapshot(
        val color: TargetStatusColor,
        val segment: PacingSegment?,
        val actualPower: Double?,
        val progress: ProgressResult,
        val settings: AppSettings,
        val skipOffset: Int,
        val sensorOnline: Boolean,
        val openReminder: PacingEngine.OpenReminder?,
        val diagnosticsActive: Boolean,
        /** `null` mit festem Plan. */
        val live: LiveOutput?,
        val automatic: Boolean
    )

    private data class WPrimeRenderSnapshot(
        val percent: Double?,
        val inputWatts: Double?,
        val signalMissing: Boolean,
        val diagnosticsActive: Boolean,
        val live: LiveOutput?,
        val automatic: Boolean
    )

    private data class ClimbRenderSnapshot(val climb: ClimbView, val diagnosticsActive: Boolean)

    /** Höhenprofil der Route, wie der Karoo es liefert. */
    private data class RouteProfile(val meters: Double, val elevation: String)

    /** Kompakte Live-Übersicht für `SettingsActivity` (In-Prozess-Brücke ohne zusätzliches IPC). */
    data class LiveStatus(
        val rideActive: Boolean,
        val progressKm: Double,
        val progressSource: ProgressSource,
        val offRoute: Boolean,
        val activeSegment: PacingSegment?,
        val skipOffset: Int,
        val wPrimePercent: Double?,
        val mode: PacingMode,
        val live: LiveOutput?
    )

    companion object {
        const val EXTENSION_ID = "rolling_power"
        const val ROLLING_POWER_TYPE_ID = "custom_rolling_power"
        const val SEGMENT_POWER_TYPE_ID = "custom_segment_power"
        const val TARGET_POWER_TYPE_ID = "custom_target_power"
        const val WPRIME_TYPE_ID = "custom_wprime"
        const val CLIMB_TIME_TYPE_ID = "custom_climb_time"

        const val ACTION_SEGMENT_NEXT = "segment_next"
        const val ACTION_SEGMENT_PREVIOUS = "segment_previous"
        const val ACTION_SEGMENT_REANCHOR = "segment_reanchor"
        const val ACTION_OPEN_SETTINGS = "open_settings"

        private const val TICK_INTERVAL_MILLIS = 1000L

        /** Der Karoo meldet das Tempo im Sekundentakt; ohne GPS und Sensor bleibt es aus. */
        private const val SPEED_FRESH_MILLIS = 3_000L

        /** m/s. Darüber ist es ein Messfehler. */
        private const val MAX_PLAUSIBLE_SPEED = 40.0

        /**
         * Abstand der Zeilen zur Routenposition im Fahrtprotokoll.
         * 10 s sind fein genug für die Nachauswertung und kosten ~12 KB/h (INFO -> nur Datei).
         */
        private const val ROUTE_LOG_INTERVAL_MS = 10_000L

        /**
         * Abstand der Fahrt-Sicherungen; zusätzlich wird bei jeder Meldung, Pause und jedem
         * Segmentwechsel von Hand gesichert. Rund 1 KB je Sicherung.
         */
        private const val SNAPSHOT_INTERVAL_MS = 5_000L

        /** Unveränderte Zahlenfelder werden in diesem Abstand trotzdem erneut gesendet. */
        private const val NUMERIC_REPUBLISH_MS = 10_000L

        /** Ab dieser Dauer steht eine Live-Rechnung im Protokoll. */
        private const val SLOW_SOLVE_MS = 250L

        /** Verbrauch eines großen Antritts, für die Anzeige im W′-Feld. */
        private const val ATTACK_JOULE = 2_300.0

        /** Vorlauf der Testmeldung: Zeit, um von den Einstellungen auf die Fahrtseite zu wechseln. */
        const val TEST_ALERT_DELAY_MS = 5_000L

        @Volatile
        var liveStatus: LiveStatus? = null
            private set

        @Volatile
        private var activeExtension: RollingPowerExtension? = null

        private val openScreens = AtomicInteger(0)

        /**
         * Solange ein Einstell-Screen offen ist, läuft der Sekundentakt auch ohne Fahrt und ohne
         * sichtbares Feld: Das Menü zeigt, was zur geladenen Strecke herauskommt.
         */
        fun onSettingsScreen(open: Boolean) {
            openScreens.addAndGet(if (open) 1 else -1)
            if (open) activeExtension?.requestTick()
        }

        /** Löst eine Segment-Aktion aus `SettingsActivity` direkt auf dem laufenden Service aus. */
        fun dispatchLiveAction(actionId: String): Boolean {
            val ext = activeExtension ?: return false
            ext.onBonusAction(actionId)
            return true
        }

        /**
         * Schickt eine Testmeldung mit Vorlauf über die Verbindung des laufenden Service — die
         * des Einstell-Screens ist getrennt, sobald man ihn verlässt.
         *
         * @return `false`, wenn der Service gerade nicht läuft.
         */
        fun scheduleTestAlert(alert: InRideAlert, tones: List<PlayBeepPattern.Tone>?): Boolean {
            val ext = activeExtension ?: return false
            ext.serviceScope.launch {
                delay(TEST_ALERT_DELAY_MS)
                ext.deliver(alert, tones)
            }
            return true
        }
    }

    /** A2: monoton, damit GPS-/NTP-Zeitsprünge Fenster und Timeouts nicht zerstören. */
    private val clock = Clock { SystemClock.elapsedRealtime() }

    /**
     * D7: Tick-Loop und Binder-IPC laufen auf einem eigenen Thread statt auf
     * `Dispatchers.Default`.
     */
    private val tickExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pacing-tick").apply { isDaemon = true }
    }
    private val tickDispatcher = tickExecutor.asCoroutineDispatcher()

    /** Ein Fehler in einer einzelnen Aufgabe darf nicht die App und damit alle Felder beenden. */
    private val serviceScope = CoroutineScope(
        tickDispatcher + SupervisorJob() + CoroutineExceptionHandler { _, error ->
            Timber.e(error, "Unerwarteter Fehler im Service")
        }
    )

    /** D4: weckt den Tick-Loop, wenn er wegen Leerlauf schläft. */
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    /** Sucht die Live-Vorgabe, damit der Sekundentakt nie darauf wartet. */
    private val solverExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "live-solver").apply { isDaemon = true }
    }

    // --- Reine, Android-freie Pacing-Engine (gehört ausschließlich dem Tick-Thread) ---
    private val engine = PacingEngine(worker = ::solveInBackground)

    /**
     * Fahrtstatus aus Sicht des Tick-Threads. Wechselt erst zusammen mit dem Zustand der Engine —
     * über [isRideActive] sähe ein Tick die neue Fahrt schon, bevor sie vorbereitet ist, und
     * überschriebe den gesicherten Stand mit einem leeren.
     */
    private var rideActiveOnTick: Boolean = false

    private var lastRouteLogMillis: Long = 0L
    private var lastEndReportRejected: Boolean = false
    private var lastLoggedSegmentId: String? = null
    private var lastPowerMissing: Boolean = false

    // Selbst gezählte Strecke ohne GPS: nur für die beiden Protokollzeilen.
    private var lastBridging: Boolean = false
    private var bridgedMetersBefore: Double = 0.0

    private var lastSnapshotMillis: Long = 0L
    private var lastSnapshotSkipOffset: Int = 0
    private var lastSnapshotPaused: Boolean = false

    private val rollingField = NumericField(ROLLING_POWER_TYPE_ID)
    private val segmentPowerField = NumericField(SEGMENT_POWER_TYPE_ID)
    private val targetField = NumericField(TARGET_POWER_TYPE_ID)

    /**
     * Zeitstempel, mit dem das SDK zu schnelle Kachel-Updates verwirft. Er läuft auf der Wanduhr;
     * wird die zurückgestellt, hilft nur, ihn zu löschen (siehe [ViewRenderCoordinator]).
     */
    private val sdkViewStamp: Field? by lazy {
        runCatching { ViewEmitter::class.java.getDeclaredField("lastViewUpdate").apply { isAccessible = true } }
            .onFailure { Timber.w(it, "Zeitstempel im SDK nicht erreichbar") }
            .getOrNull()
    }

    private fun resetSdkViewLock(emitter: ViewEmitter): Boolean {
        val field = sdkViewStamp ?: return false
        return runCatching { field.setLong(emitter, 0L) }
            .onSuccess { Timber.w("Uhr wurde zurückgestellt — Kachel-Sperre des SDK gelöst") }
            .isSuccess
    }

    private lateinit var karooSystem: KarooSystemService
    private lateinit var settingsManager: SettingsManager
    private var settingsPendingIntent: PendingIntent? = null

    /** A1: verhindert doppelte Subscriptions, wenn der Connect-Callback erneut feuert. */
    private val streamsSubscribed = AtomicBoolean(false)

    /** Audit C2: Monotone Fahrt-Epoche gegen nachlaufende Events einer beendeten Fahrt. */
    private val rideEpoch = AtomicLong(0L)

    // T3: befüllt im Connect-Callback (Binder-Thread), geleert in onDestroy (Main-Thread).
    private val consumerIds = CopyOnWriteArrayList<String>()

    // T1: Übergabepunkte Binder-Thread -> Tick-Thread.
    @Volatile private var powerSample: StreamSample? = null
    @Volatile private var smoothed3sSample: StreamSample? = null
    @Volatile private var rideTimeSample: StreamSample? = null
    @Volatile private var totalTimeSample: StreamSample? = null
    @Volatile private var distanceSample: DistanceSample? = null
    @Volatile private var speedSample: StreamSample? = null

    // Der Karoo erkennt Anstiege auch ohne Route, siehe [karooClimb].
    @Volatile private var topDistanceSample: StreamSample? = null
    @Volatile private var topElevationSample: StreamSample? = null

    @Volatile private var cachedAthlete: AthleteSettings = AthleteSettings()
    @Volatile private var cachedSettings: AppSettings = AppSettings()
    @Volatile private var gelRepeatEnabled: Boolean = true
    @Volatile private var cachedMode: PacingMode = PacingMode.AUTO
    @Volatile private var cachedSupply: FuelSupply? = null
    @Volatile private var fuelSoundEnabled: Boolean = true

    /** Gewicht aus dem Karoo-Profil, falls in der App keines eingetragen ist. */
    @Volatile private var karooWeightKg: Double? = null

    /** Das aktive Fahrprofil ist für drinnen: Die Höhe der Strecke senkt die CP dann nicht. */
    @Volatile private var indoorProfile: Boolean = false
    @Volatile private var unitFormatter: UnitFormatter = UnitFormatter.METRIC

    /** Bündelt schnelle Multi-Key-Änderungen der SharedPreferences auf dem Tick-Thread (Audit H4). */
    private val prefsReloadPending = AtomicBoolean(false)

    /** D2: starke Referenz nötig, da SharedPreferences Listener nur schwach hält. */
    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (prefsReloadPending.compareAndSet(false, true)) {
                serviceScope.launch {
                    prefsReloadPending.set(false)
                    reloadSettingsFromPrefs()
                }
            }
        }

    private fun reloadSettingsFromPrefs() {
        cachedSettings = settingsManager.loadSettings()
        cachedAthlete = settingsManager.loadAthlete()
        loadLiveSettings()
        val diagnostics = settingsManager.diagnosticsEnabled
        if (diagnostics != diagnosticsEnabled) {
            diagnosticsEnabled = diagnostics
            Timber.i("Diagnosemodus %s", if (diagnostics) "an" else "aus")
        }
        if (diagnostics) writeTraceHeader("settings")
        requestTick()
    }

    private fun loadLiveSettings() {
        gelRepeatEnabled = settingsManager.gelRepeatEnabled
        cachedMode = settingsManager.pacingMode
        val fuel = settingsManager.loadFuel()
        fuelSoundEnabled = fuel.soundEnabled
        cachedSupply = fuel.supply()
    }

    private fun solveInBackground(job: () -> Unit) {
        val requested = clock.elapsedMillis()
        solverExecutor.execute {
            runCatching(job).onFailure { Timber.e(it, "Live-Rechnung fehlgeschlagen") }
            val millis = clock.elapsedMillis() - requested
            if (millis > SLOW_SOLVE_MS) Timber.w("Live-Rechnung dauerte %d ms", millis)
        }
    }

    // --- Testmodus (nur Protokoll, ändert keine Rechnung) ---
    private var traceLog: DiagnosticsLog? = null
    @Volatile private var diagnosticsEnabled: Boolean = false

    @Volatile private var navigatingRoute: Boolean = false
    @Volatile private var routeTotalDistanceMeters: Double? = null
    @Volatile private var routeName: String? = null
    @Volatile private var routeProfile: RouteProfile? = null

    /** Strecke zur Live-Rechnung; gebaut auf dem Rechen-Thread, gelesen vom Tick-Thread. */
    @Volatile private var builtCourse: Pair<RouteProfile, Course?>? = null
    private var courseRequested: RouteProfile? = null
    @Volatile private var rejoinDistanceMeters: Double? = null
    @Volatile private var distanceToDestinationMeters: Double? = null
    @Volatile private var currentDistanceMeters: Double = 0.0
    @Volatile private var routeReversed: Boolean = false
    @Volatile private var distanceReceived: Boolean = false

    @Volatile private var isRideActive: Boolean = false
    @Volatile private var isRidePaused: Boolean = false
    @Volatile private var isAutoPaused: Boolean = false

    @Volatile private var rideTimeLogged: Boolean = false

    private val rollingPowerDataType = RollingPowerDataType()
    private val segmentPowerDataType = SegmentPowerDataType()
    private val targetPowerDataType = TargetPowerDataType()
    private val wPrimeDataType = WPrimeDataType()
    private val climbTimeDataType = ClimbTimeDataType()
    private val drawnTypes = listOf(targetPowerDataType, wPrimeDataType, climbTimeDataType)

    // D8: einmalig statt bei jedem getTypes()-Aufruf neu allokieren.
    override val types: List<DataTypeImpl> by lazy {
        listOf(rollingPowerDataType, segmentPowerDataType) + drawnTypes
    }

    override fun onCreate() {
        super.onCreate()
        activeExtension = this
        settingsManager = SettingsManager.getInstance(this)
        cachedSettings = settingsManager.loadSettings()
        cachedAthlete = settingsManager.loadAthlete()
        loadLiveSettings()
        settingsManager.registerChangeListener(prefsListener)
        traceLog = DiagnosticsLog.traceInFilesDir(getExternalFilesDir(null))
        diagnosticsEnabled = settingsManager.diagnosticsEnabled
        if (diagnosticsEnabled) {
            Timber.i("Diagnosemodus an")
            writeTraceHeader("start")
        }

        val settingsIntent = Intent(this, SettingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        settingsPendingIntent = PendingIntent.getActivity(
            this,
            0,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        karooSystem = KarooSystemService(applicationContext)
        karooSystem.connect { connected ->
            // A1: Streams werden genau EINMAL pro Service-Lebensdauer abonniert (SDK-Invariante).
            if (connected) {
                if (streamsSubscribed.compareAndSet(false, true)) {
                    Timber.i("KarooSystem verbunden, abonniere Streams")
                    subscribeToStreams()
                } else {
                    Timber.i("Reconnect — das SDK hat die bestehenden Consumer neu angemeldet")
                }
            } else {
                Timber.w("KarooSystem getrennt — Consumer bleiben im SDK erhalten")
            }
        }
        startSamplingLoop()
    }

    override fun onDestroy() {
        if (activeExtension === this) {
            activeExtension = null
            liveStatus = null
        }
        serviceScope.cancel()
        if (::settingsManager.isInitialized) {
            settingsManager.unregisterChangeListener(prefsListener)
        }
        if (::karooSystem.isInitialized) {
            consumerIds.forEach { id ->
                runCatching { karooSystem.removeConsumer(id) }
                    .onFailure { Timber.w(it, "removeConsumer fehlgeschlagen") }
            }
            consumerIds.clear()
            runCatching { karooSystem.disconnect() }
        }
        rollingField.clear()
        segmentPowerField.clear()
        targetField.clear()
        drawnTypes.forEach { it.clear() }
        traceLog?.close()
        tickDispatcher.close()
        tickExecutor.shutdown()
        solverExecutor.shutdownNow()
        super.onDestroy()
    }

    /** F3: kommt vom Binder-Thread, wird deshalb auf den Tick-Dispatcher serialisiert. */
    override fun onBonusAction(actionId: String) {
        if (actionId == ACTION_OPEN_SETTINGS) {
            runCatching { settingsPendingIntent?.send() }
                .onFailure { Timber.w(it, "Einstellungen konnten nicht geöffnet werden") }
            return
        }

        // Ohne festen Plan gibt es keine Segmente zum Umschalten.
        if (cachedMode != PacingMode.PLAN) return

        serviceScope.launch {
            val segments = cachedSettings.segments
            when (actionId) {
                ACTION_SEGMENT_NEXT -> engine.shiftSegment(1, segments)
                ACTION_SEGMENT_PREVIOUS -> engine.shiftSegment(-1, segments)
                ACTION_SEGMENT_REANCHOR -> engine.clearSegmentPin()
                else -> {
                    Timber.w("Unbekannte Bonus-Action: %s", actionId)
                    return@launch
                }
            }
            tickOnce()
            // Audit L2: Erst NACH tickOnce loggen, damit der aktualisierte Offset sichtbar ist.
            Timber.d(
                "Bonus-Action %s -> Offset %d",
                actionId,
                engine.segmentResolver.currentSkipOffset
            )
        }
    }

    // ------------------------------------------------------------------
    // Streams
    // ------------------------------------------------------------------

    private fun subscribeToStreams() {
        // Audit C2: RideState zuerst abonnieren, damit der initiale Fahrstatus vor
        // DISTANCE und der Fahrzeit ankommt und die Epoche korrekt steht.
        consumerIds += karooSystem.addConsumer<RideState>(
            onError = { error -> Timber.e("RideState-Fehler: %s", error) }
        ) { rideState -> guarded("RideState") { onRideState(rideState) } }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.POWER),
            onError = { error -> Timber.e("Power-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("POWER") {
                powerSample = toSample(event.state, DataType.Field.POWER, isPower = true)
            }
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.SMOOTHED_3S_AVERAGE_POWER),
            onError = { error -> Timber.e("3s-Power-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("3s-POWER") {
                smoothed3sSample = toSample(
                    event.state,
                    DataType.Field.SMOOTHED_3S_AVERAGE_POWER,
                    isPower = true
                )
            }
        }

        // Aufzeichnungszeit OHNE Pausen — Grundlage des Trink-Takts. RIDE_TIME (unten) heißt im
        // SDK zwar „Ride Time“, zählt Pausen aber mit.
        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.ELAPSED_TIME),
            onError = { error -> Timber.e("Fahrzeit-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("ELAPSED_TIME") {
                rideSample(event.state, DataType.Field.ELAPSED_TIME)?.let { sample ->
                    if (sample.value != null && !rideTimeLogged) {
                        rideTimeLogged = true
                        Timber.i("Fahrzeit-Rohwert (erster Empfang): %.1f", sample.value)
                    }
                    rideTimeSample = sample
                }
            }
        }

        // Zeit seit Fahrtbeginn einschließlich Pausen — nur um nach einem Neustart zu erkennen, ob
        // noch dieselbe Fahrt läuft.
        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.RIDE_TIME),
            onError = { error -> Timber.e("Gesamtzeit-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("RIDE_TIME") {
                rideSample(event.state, DataType.Field.RIDE_TIME)?.let { totalTimeSample = it }
            }
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.DISTANCE),
            onError = { error -> Timber.e("Distanz-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("DISTANCE") {
                val sample = rideSample(event.state, DataType.Field.DISTANCE)
                val meters = sample?.value?.takeIf { it >= 0.0 }
                if (meters != null) distanceSample = DistanceSample(meters, sample.epoch)
            }
        }

        // Sagt im Tunnel, ob noch gefahren wird: Die Distanz bleibt ohne GPS stehen (DistanceBridge).
        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.SPEED),
            onError = { error -> Timber.e("Tempo-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("SPEED") { speedSample = toSample(event.state, DataType.Field.SPEED) }
        }

        consumerIds += karooSystem.addConsumer<OnNavigationState>(
            onError = { error -> Timber.e("Navigations-Stream-Fehler: %s", error) }
        ) { event -> guarded("Navigation") { onNavigationState(event.state) } }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.DISTANCE_TO_DESTINATION),
            onError = { error -> Timber.e("Rest-Distanz-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("DISTANCE_TO_DESTINATION") {
                distanceToDestinationMeters =
                    toSample(event.state, DataType.Field.DISTANCE_TO_DESTINATION).value
                        ?.takeIf { it >= 0.0 }
            }
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.DISTANCE_TO_TOP),
            onError = { error -> Timber.e("Strecke-bis-oben-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("DISTANCE_TO_TOP") { topDistanceSample = toSample(event.state, DataType.Field.DISTANCE_TO_TOP) }
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.ELEVATION_TO_TOP),
            onError = { error -> Timber.e("Höhe-bis-oben-Stream-Fehler: %s", error) }
        ) { event ->
            guarded("ELEVATION_TO_TOP") { topElevationSample = toSample(event.state, DataType.Field.ELEVATION_TO_TOP) }
        }

        consumerIds += karooSystem.addConsumer<UserProfile>(
            onError = { error -> Timber.e("UserProfile-Fehler: %s", error) }
        ) { profile ->
            guarded("UserProfile") {
                val unit = when (profile.preferredUnit.distance) {
                    UserProfile.PreferredUnit.UnitType.IMPERIAL -> DistanceUnit.IMPERIAL
                    else -> DistanceUnit.METRIC
                }
                karooWeightKg = profile.weight.toDouble().takeIf { it.isFinite() && it > 0 }
                if (unit != unitFormatter.unit) {
                    unitFormatter = UnitFormatter(unit)
                    requestTick()
                }
            }
        }

        consumerIds += karooSystem.addConsumer<ActiveRideProfile>(
            onError = { error -> Timber.e("Fahrprofil-Fehler: %s", error) }
        ) { event ->
            guarded("Fahrprofil") {
                if (event.profile.indoor != indoorProfile) {
                    indoorProfile = event.profile.indoor
                    Timber.i("Fahrprofil %s", if (event.profile.indoor) "drinnen: ohne Höhenkorrektur" else "draußen")
                    requestTick()
                }
            }
        }
    }

    /**
     * Führt einen Binder-Callback aus, ohne dass ein Fehler darin den Prozess beendet: Ein
     * unerwarteter Wert des Karoo kostet dann eine Sekunde statt aller Felder.
     */
    private inline fun guarded(source: String, block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            Timber.e(error, "Fehler beim Verarbeiten von %s", source)
        }
    }

    private fun onRideState(rideState: RideState) {
        Timber.i("RideState: %s", rideState)
        if (diagnosticsEnabled) writeTraceHeader("ride=$rideState")
        when (rideState) {
            is RideState.Recording -> onRideRunning(paused = false, auto = false)
            is RideState.Paused -> onRideRunning(paused = true, auto = rideState.auto)
            is RideState.Idle -> {
                val wasActive = isRideActive
                rideEpoch.incrementAndGet()
                isRideActive = false
                isRidePaused = false
                isAutoPaused = false
                clearRideSamples()
                // Audit H4: Vergessenen Testmodus nach Abschluss einer echten Fahrt beenden.
                if (wasActive && diagnosticsEnabled) {
                    diagnosticsEnabled = false
                    settingsManager.diagnosticsEnabled = false
                    Timber.i("Diagnosemodus nach Fahrtende automatisch beendet")
                }
                serviceScope.launch {
                    // „Keine Fahrt“ direkt nach dem Start der App heißt nicht, dass die Fahrt vorbei
                    // ist: Nach einem Neustart meldet der Karoo das, bevor er sie fortsetzt.
                    if (wasActive) {
                        settingsManager.markRideEnded()
                        checkProfileAfterRide()
                    }
                    resetOwnedState()
                }
            }
        }
        requestTick()
    }

    private fun onRideRunning(paused: Boolean, auto: Boolean) {
        val wasActive = isRideActive
        if (!wasActive) {
            rideEpoch.incrementAndGet()
            clearRideSamples()
        }
        isRideActive = true
        isRidePaused = paused
        isAutoPaused = auto
        if (!wasActive) serviceScope.launch { prepareForRideStart() }
    }

    private fun clearRideSamples() {
        distanceSample = null
        rideTimeSample = null
        totalTimeSample = null
    }

    private fun onNavigationState(state: OnNavigationState.NavigationState) {
        if (state is OnNavigationState.NavigationState.NavigatingRoute) {
            routeTotalDistanceMeters = state.routeDistance.takeIf { it.isFinite() && it > 0.0 }
            rejoinDistanceMeters = state.rejoinDistance?.takeIf { it.isFinite() && it >= 0.0 }
            routeReversed = state.reversed
            routeName = state.name
            val meters = state.routeDistance.takeIf { it.isFinite() && it > 0.0 }
            val elevation = state.routeElevationPolyline
            val profile = if (meters != null && !elevation.isNullOrEmpty()) RouteProfile(meters, elevation) else null
            // Dieselbe Route kommt bei jeder Navigationsmeldung erneut.
            if (profile != routeProfile) routeProfile = profile
            navigatingRoute = true
        } else {
            navigatingRoute = false
            routeTotalDistanceMeters = null
            rejoinDistanceMeters = null
            distanceToDestinationMeters = null
            routeReversed = false
            routeName = null
            routeProfile = null
        }
    }

    /** Strecke zur geladenen Route, oder `null`, solange sie noch gebaut wird oder keine Höhe hat. */
    private fun currentCourse(): Course? {
        val wanted = routeProfile
        if (wanted == null) {
            courseRequested = null
            return null
        }
        if (courseRequested != wanted) {
            courseRequested = wanted
            solveInBackground {
                val course = Course.fromPolyline(wanted.elevation, wanted.meters)
                builtCourse = wanted to course
                if (course == null) {
                    Timber.w("Höhenprofil der Route nicht nutzbar (%.0f m, %d Zeichen)", wanted.meters, wanted.elevation.length)
                } else {
                    Timber.i(
                        "Strecke: %.1f km, %.0f Hm, %d Anstiege, %s",
                        course.length / 1000, course.totalGain, course.climbs.size,
                        if (course.isHillClimb) "Bergzeitfahren" else "Rennen"
                    )
                }
            }
        }
        return builtCourse?.takeIf { it.first == wanted }?.second
    }

    /** Anstieg, auf dem der Karoo gerade fährt. Er kennt auch ohne Route, wie weit es noch hinaufgeht. */
    private fun karooClimb(): FreeClimb? {
        val meters = topDistanceSample?.value?.takeIf { it > 0 } ?: return null
        val gain = topElevationSample?.value?.takeIf { it > 0 } ?: return null
        return FreeClimb(meters, gain)
    }

    /** Wert eines Streams, der zu einer Fahrt gehört — `null`, wenn gerade keine läuft. */
    private fun rideSample(state: StreamState, field: String): StreamSample? {
        if (!isRideActive) return null
        val epoch = rideEpoch.get()
        val sample = toSample(state, field, epoch = epoch)
        // Während der Auswertung beendete oder neu begonnene Fahrt: Wert gehört nicht mehr dazu.
        return sample.takeIf { isRideActive && rideEpoch.get() == epoch }
    }

    private fun toSample(
        state: StreamState,
        field: String,
        isPower: Boolean = false,
        epoch: Long = 0L
    ): StreamSample = when (state) {
        is StreamState.Streaming -> {
            val raw = state.dataPoint.values[field] ?: state.dataPoint.singleValue
            val sanitized = if (isPower) {
                PowerSampleSource.sanitizePower(raw)
            } else {
                raw?.takeIf { it.isFinite() }
            }
            StreamSample(
                value = sanitized,
                alive = true,
                atMillis = clock.elapsedMillis(),
                epoch = epoch
            )
        }
        StreamState.Searching,
        StreamState.NotAvailable,
        StreamState.Idle -> StreamSample(
            value = null,
            alive = false,
            atMillis = clock.elapsedMillis(),
            epoch = epoch
        )
    }

    private fun prepareForRideStart() {
        engine.prepareForRideStart(
            saved = settingsManager.loadRideSnapshot(),
            nowMillis = clock.elapsedMillis(),
            wallMillis = System.currentTimeMillis()
        )
        rideActiveOnTick = true
        lastSnapshotMillis = 0L
        lastLoggedSegmentId = null
        lastEndReportRejected = false
        lastPowerMissing = false
        lastBridging = false
        rideTimeLogged = false
        val currentEpoch = rideEpoch.get()
        if (distanceSample?.epoch != currentEpoch) {
            currentDistanceMeters = 0.0
            distanceReceived = false
        }
    }

    /** Wurde mehr geleistet, als CP und W′ erlauben, steht danach ein Hinweis im Profil. */
    private fun checkProfileAfterRide() {
        if (cachedMode == PacingMode.PLAN) return
        val rider = cachedAthlete.liveRider(karooWeightKg, indoorProfile) ?: return
        engine.live.checkProfile(rider) { cp ->
            Timber.i("Fahrt nur mit CP ab %.0f W möglich, eingetragen sind %.0f W", cp, rider.cp)
            // Der höchste Wert zählt: Eine ruhigere Fahrt danach widerlegt ihn nicht.
            settingsManager.minimumCpHint = maxOf(cp.roundToInt(), settingsManager.minimumCpHint)
        }
    }

    private fun resetOwnedState() {
        engine.reset()
        rideActiveOnTick = false
        lastSnapshotMillis = 0L
        rideTimeLogged = false
        lastLoggedSegmentId = null
        lastEndReportRejected = false
        lastPowerMissing = false
        lastBridging = false
        lastRouteLogMillis = 0L
        rollingField.reset()
        segmentPowerField.reset()
        targetField.reset()
        drawnTypes.forEach { it.reset() }
        currentDistanceMeters = 0.0
        distanceReceived = false
        powerSample = null
        smoothed3sSample = null
        speedSample = null
        topDistanceSample = null
        topElevationSample = null
        clearRideSamples()
        liveStatus = null
    }

    // ------------------------------------------------------------------
    // Tick-Loop
    // ------------------------------------------------------------------

    private fun startSamplingLoop() {
        serviceScope.launch {
            // Audit H2: Fixed-Rate-Takt statt starrem `delay(1000L)`.
            var nextTickAt = 0L
            while (isActive) {
                if (shouldTick()) {
                    val tickStart = clock.elapsedMillis()
                    if (nextTickAt == 0L || tickStart - nextTickAt > TICK_INTERVAL_MILLIS * 2) {
                        nextTickAt = tickStart
                    }
                    runCatching { tickOnce() }
                        .onFailure { Timber.e(it, "Tick fehlgeschlagen") }
                    nextTickAt += TICK_INTERVAL_MILLIS
                    val waitMs = (nextTickAt - clock.elapsedMillis()).coerceAtLeast(0L)
                    if (waitMs > 0L) delay(waitMs)
                } else {
                    nextTickAt = 0L
                    wakeSignal.receive()
                }
            }
        }
    }

    private fun shouldTick(): Boolean =
        isRideActive ||
            openScreens.get() > 0 ||
            !rollingField.isEmpty ||
            !segmentPowerField.isEmpty ||
            !targetField.isEmpty ||
            drawnTypes.any { it.isVisible }

    private fun requestTick() {
        wakeSignal.trySend(Unit)
    }

    private fun tickOnce() {
        val now = clock.elapsedMillis()
        val settings = cachedSettings
        val athlete = cachedAthlete
        val rideActive = rideActiveOnTick
        val ridePaused = isRidePaused
        val autoPaused = isAutoPaused
        val currentEpoch = rideEpoch.get()
        val mode = cachedMode
        val automatic = mode != PacingMode.PLAN

        // 0) Binder-Schnappschüsse in die Engine übernehmen.
        powerSample?.let { engine.onPowerSample(it.value, it.alive, it.atMillis) }
        smoothed3sSample?.let { engine.onSmoothed3sSample(it.value, it.alive, it.atMillis) }
        if (rideActive) {
            val ds = distanceSample
            if (ds != null && ds.epoch == currentEpoch) {
                currentDistanceMeters = ds.meters
                distanceReceived = true
            }
            rideTimeSample?.takeIf { it.epoch == currentEpoch }?.let { sample ->
                engine.onRideTimeSample(sample.value, sample.alive)
            }
        }

        // 1) Reinen Pacing-Tick ausführen.
        val input = PacingEngine.TickInput(
            nowMillis = now,
            settings = settings,
            athlete = athlete,
            rideActive = rideActive,
            ridePaused = ridePaused,
            autoPaused = autoPaused,
            nav = NavSnapshot(
                navigatingRoute = navigatingRoute,
                routeDistanceMeters = routeTotalDistanceMeters,
                rejoinDistanceMeters = rejoinDistanceMeters,
                distanceToDestinationMeters = distanceToDestinationMeters,
                reversed = routeReversed,
                routeName = routeName
            ),
            rideDistanceMeters = currentDistanceMeters,
            distanceReceived = distanceReceived,
            wallMillis = System.currentTimeMillis(),
            totalTimeSeconds = totalTimeSample?.takeIf { it.epoch == currentEpoch }?.value
                ?.let { (it / RideTimeSource.DEFAULT_DIVISOR).toLong() },
            speedMetersPerSecond = speedSample
                ?.takeIf { it.alive && now - it.atMillis <= SPEED_FRESH_MILLIS }
                ?.value?.takeIf { it in 0.0..MAX_PLAUSIBLE_SPEED },
            gelRepeatEnabled = gelRepeatEnabled,
            mode = mode,
            rider = athlete.liveRider(karooWeightKg, indoorProfile),
            supply = cachedSupply,
            course = currentCourse(),
            freeClimb = karooClimb()
        )
        val out = engine.tick(input)
        persistRide(input, out)

        // 2) Diagnose-Logs (Übergänge & 10-s-Route-Stand)
        logRouteDiagnostics(now, out, input.freeClimb)
        if (out.progress.endReportRejected != lastEndReportRejected) {
            lastEndReportRejected = out.progress.endReportRejected
            if (out.progress.endReportRejected) {
                Timber.w(
                    "Restdistanz %s ohne gefahrene Strecke verworfen (bei %.3f km, Tacho %.0f m) — Tacho-Schätzung",
                    distanceToDestinationMeters?.let { String.format(Locale.GERMANY, "%.0f m", it) } ?: "-",
                    out.progress.km,
                    currentDistanceMeters
                )
            } else {
                Timber.i("Restdistanz wieder glaubhaft (bei %.3f km)", out.progress.km)
            }
        }
        if (out.progress.reanchored || out.progress.routeChanged) {
            Timber.i(
                "Re-Anchor bei %.3f km (routeChanged=%b)",
                out.progress.km,
                out.progress.routeChanged
            )
        }
        if (out.windowRestarted) {
            Timber.i(
                "Rolling-Fenster nach Pause von %d s neu gestartet",
                out.lastPauseMillis / 1000L
            )
        }
        if (out.bridgingDistance != lastBridging) {
            lastBridging = out.bridgingDistance
            if (out.bridgingDistance) {
                Timber.w("Distanz steht, obwohl gefahren wird (kein GPS?) — zähle selbst weiter ab %.3f km", out.progress.km)
            } else {
                Timber.w(
                    "Distanz läuft wieder: %.0f m selbst gezählt, jetzt %.3f km",
                    out.bridgedMeters - bridgedMetersBefore,
                    out.progress.km
                )
            }
        }
        if (!out.bridgingDistance) bridgedMetersBefore = out.bridgedMeters
        logSegmentChange(out.activeSegment, out.progress, out.referencePower, settings)
        if (out.powerMissing != lastPowerMissing) {
            lastPowerMissing = out.powerMissing
            Timber.w(if (out.powerMissing) "Leistungsmesser: kein Signal" else "Leistungsmesser: Signal wieder da")
        }
        if (out.wPrimeNegativeJustCrossed) {
            Timber.w(
                "W′ unter 0 (%.0f %%) — CP %d W / W′ %d J vermutlich zu niedrig angesetzt",
                out.wPrimePercent ?: 0.0,
                athlete.criticalPowerWatts,
                athlete.wPrimeJoule
            )
        }

        // 3) Zahlenfelder. Ohne Leistungsmesser sind die Schnitte nur noch alte Werte.
        rollingField.publish(now, out.rollingAverage, searching = out.powerMissing)
        segmentPowerField.publish(now, out.segmentAverage, searching = out.powerMissing)
        targetField.publish(now, out.targetWatts?.toDouble())

        // 4) Fällige In-Ride-Meldung versenden (bereits über AlertQueue entzerrt)
        out.dueAlert?.let { event ->
            if (!handleAlertEvent(event, settings, athlete)) engine.onAlertDispatchFailed()
        }

        // 5) Live-Brücke für SettingsActivity aktualisieren
        liveStatus = LiveStatus(
            rideActive = rideActive,
            progressKm = out.progress.km,
            progressSource = out.progress.source,
            offRoute = out.progress.offRoute,
            activeSegment = out.activeSegment,
            skipOffset = out.skipOffset,
            wPrimePercent = out.wPrimePercent,
            mode = mode,
            live = out.live
        )

        // 6) Gezeichnete Felder
        val diagActive = diagnosticsEnabled
        targetPowerDataType.publish(
            TargetRenderSnapshot(
                color = out.color,
                segment = out.activeSegment,
                actualPower = out.referencePower,
                progress = out.progress,
                settings = settings,
                skipOffset = out.skipOffset,
                sensorOnline = out.sensorOnline,
                openReminder = out.openReminder,
                diagnosticsActive = diagActive,
                live = out.live,
                automatic = automatic
            ),
            now
        )
        wPrimeDataType.publish(
            WPrimeRenderSnapshot(
                percent = out.wPrimePercent,
                inputWatts = out.wPrimeInputWatts,
                signalMissing = out.wPrimeSignalMissing,
                diagnosticsActive = diagActive,
                live = out.live,
                automatic = automatic
            ),
            now
        )
        // Solange nach einem Neustart noch geprüft wird, ob es dieselbe Fahrt ist, bleibt der alte Stand stehen.
        out.climb?.let { climbTimeDataType.publish(ClimbRenderSnapshot(it, diagActive), now) }

        // 7) Testmodus-Sekundenzeile
        if (diagActive) {
            writeTraceLine(settings, out, input.freeClimb)
        }
    }

    private fun writeTraceLine(settings: AppSettings, out: PacingEngine.TickOutput, karooClimb: FreeClimb?) {
        val log = traceLog ?: return
        runCatching {
            val ride = when {
                !rideActiveOnTick -> 'I'
                isRidePaused -> if (isAutoPaused) 'A' else 'P'
                else -> 'R'
            }
            val trace = TickTrace(
                ride = ride,
                rideTimeSeconds = out.rideTimeSeconds,
                rideTimeSource = out.rideTimeSource.name,
                totalTimeRaw = totalTimeSample?.value,
                powerRaw = out.powerRaw,
                power3s = out.power3s,
                bufferSample = out.bufferSample,
                powerMissing = out.powerMissing,
                windowClockMillis = out.windowNowMillis,
                rolling = out.rollingAverage,
                rollingCount = out.rollingSampleCount,
                segmentRolling = out.segmentAverage,
                windowRestart = out.windowRestarted,
                km = out.progress.km,
                source = out.progress.source.name,
                settled = out.progress.settled,
                offRoute = out.progress.offRoute,
                tachoMeters = currentDistanceMeters,
                bridgedMeters = out.bridgedMeters,
                speed = speedSample?.takeIf { it.alive }?.value,
                distanceToDestination = distanceToDestinationMeters,
                rejoin = rejoinDistanceMeters,
                segmentIndex = out.activeSegment?.let { s ->
                    settings.segments.indexOfFirst { it.id == s.id }
                },
                targetWatts = out.targetWatts,
                skipOffset = out.skipOffset,
                reference = out.referencePower,
                candidate = out.candidateColor.name,
                color = out.color.name,
                wPrimeInput = out.wPrimeInputWatts,
                wPrimeDeltaSeconds = out.wPrimeDeltaSeconds,
                wPrimeJoule = out.wPrimeJoule,
                wPrimePercent = out.wPrimePercent,
                depleting = out.wPrimeDepleting,
                hydrationIndex = out.hydrationIndex,
                nutritionFired = out.nutritionFired,
                live = out.live,
                climb = out.climb,
                karooClimb = karooClimb
            )
            log.append("T", "Trace", trace.toLine())
        }
    }

    private fun writeTraceHeader(reason: String) {
        val log = traceLog ?: return
        runCatching {
            log.append(
                "H",
                "Trace",
                TickTrace.header(BuildConfig.VERSION_NAME, cachedAthlete, cachedSettings, cachedMode, cachedSupply) +
                    " reason=" + reason.replace(' ', '_')
            )
        }
    }

    // ------------------------------------------------------------------
    // Fahrt sichern & Meldungen
    // ------------------------------------------------------------------

    /**
     * Sichert den Stand der Fahrt, damit sie einen Absturz der App oder einen Neustart des Karoo
     * übersteht. Solange nach einem Neustart noch geprüft wird, ob der gesicherte Stand zu dieser
     * Fahrt gehört, liefert die Engine keinen neuen — er würde ihn überschreiben.
     */
    private fun persistRide(input: PacingEngine.TickInput, out: PacingEngine.TickOutput) {
        if (!input.rideActive) return
        when (out.resume) {
            RideResume.Decision.RESUME -> Timber.w(
                "Fahrt nach Neustart fortgesetzt bei %d s, Tacho %.0f m, %.3f km (W′ %.0f %%, %d Punkte erledigt)",
                out.rideTimeSeconds,
                input.rideDistanceMeters,
                out.progress.km,
                out.wPrimePercent ?: -1.0,
                out.nutritionFired
            )
            RideResume.Decision.NEW -> {
                Timber.i("Gesicherter Stand gehört zu einer anderen Fahrt und wird verworfen")
                settingsManager.clearRideSnapshot()
            }
            RideResume.Decision.NONE, RideResume.Decision.WAIT -> Unit
        }

        val important = out.dueAlert != null || out.resume == RideResume.Decision.RESUME ||
            out.skipOffset != lastSnapshotSkipOffset || input.ridePaused != lastSnapshotPaused
        val due = lastSnapshotMillis == 0L || input.nowMillis - lastSnapshotMillis >= SNAPSHOT_INTERVAL_MS
        if (!important && !due) return
        val snapshot = engine.snapshot(input, out.rideTimeSeconds) ?: return
        lastSnapshotMillis = input.nowMillis
        lastSnapshotSkipOffset = out.skipOffset
        lastSnapshotPaused = input.ridePaused
        settingsManager.saveRideSnapshot(snapshot)
    }

    /** @return `false`, wenn der Karoo die Meldung nicht angenommen hat. */
    private fun handleAlertEvent(
        event: PacingEngine.AlertEvent,
        settings: AppSettings,
        athlete: AthleteSettings
    ): Boolean = when (event) {
        is PacingEngine.AlertEvent.WPrimeLow -> {
            Timber.w("W′-Warnung: unter %d %% (Stand %.0f %%)", event.floorPercent, event.actualPercent)
            deliver(
                AlertFactory.wPrimeLow(
                    context = this,
                    // Eindeutig je Meldung: Im selben Segment kann mehrfach gewarnt werden.
                    id = "wprime_${event.segmentId}_${clock.elapsedMillis()}",
                    floorPercent = event.floorPercent,
                    actualPercent = event.actualPercent,
                    alertSeconds = AlertFactory.DEFAULT_WPRIME_ALERT_SECONDS
                ),
                AlertFactory.BEEP_W_PRIME.takeIf { athlete.soundEnabled }
            )
        }
        is PacingEngine.AlertEvent.Hydration -> {
            Timber.w("Trink-Erinnerung nach %d s Fahrzeit", event.rideTimeSeconds)
            deliver(
                AlertFactory.drink(
                    context = this,
                    id = "hydration_${event.rideTimeSeconds}",
                    rideMinutes = (event.rideTimeSeconds / 60L).toInt(),
                    alertSeconds = settings.hydration.alertSeconds
                ),
                AlertFactory.BEEP_DRINK.takeIf { settings.hydration.soundEnabled }
            )
        }
        is PacingEngine.AlertEvent.Nutrition -> {
            val trigger = event.trigger
            val where = unitFormatter.formatDistance(trigger.point.atKm)
            Timber.w(
                "Verpflegung %s bei %s (%d übersprungen%s)",
                trigger.point.type,
                where,
                trigger.skippedCount,
                if (event.repeat) ", Wiederholung" else ""
            )
            deliver(
                AlertFactory.gel(
                    context = this,
                    id = "nutrition_${trigger.point.id}_${clock.elapsedMillis()}",
                    type = trigger.point.type,
                    where = where,
                    skippedCount = trigger.skippedCount,
                    alertSeconds = settings.nutrition.alertSeconds,
                    repeat = event.repeat
                ),
                AlertFactory.beepForGel(trigger.point.type).takeIf { settings.nutrition.soundEnabled }
            )
        }
        is PacingEngine.AlertEvent.Live -> handleLiveEvent(event, athlete)
    }

    private fun handleLiveEvent(alert: PacingEngine.AlertEvent.Live, athlete: AthleteSettings): Boolean {
        val event = alert.event
        Timber.w("Live-Meldung%s: %s", if (alert.repeat) " (Wiederholung)" else "", event)
        val tones = when (event) {
            is LiveEvent.Fuel -> when {
                !fuelSoundEnabled -> null
                event.event.caffeine -> AlertFactory.beepForGel(GelType.CAFFEINE)
                event.event.gel -> AlertFactory.beepForGel(GelType.NORMAL)
                else -> AlertFactory.BEEP_DRINK
            }
            is LiveEvent.ReserveLow -> AlertFactory.BEEP_W_PRIME.takeIf { athlete.soundEnabled }
            is LiveEvent.ClimbAhead, is LiveEvent.Finale, is LiveEvent.Started ->
                AlertFactory.BEEP_INFO.takeIf { athlete.soundEnabled }
        }
        return deliver(
            AlertFactory.live(this, "live_${clock.elapsedMillis()}", event, unitFormatter, alert.repeat),
            tones
        )
    }

    /**
     * Weckt das Display, zeigt die Meldung und spielt den Ton dazu.
     *
     * Der Ton kommt nur mit einer angenommenen Meldung — sonst piepste es bei einer getrennten
     * Verbindung im Sekundentakt, bis die Meldung endlich durchgeht.
     */
    private fun deliver(alert: InRideAlert, tones: List<PlayBeepPattern.Tone>?): Boolean {
        dispatch(TurnScreenOn)
        val shown = dispatch(alert)
        if (!shown) {
            Timber.w("InRideAlert nicht angenommen, neuer Versuch folgt: %s", alert.id)
            return false
        }
        tones?.let { dispatch(PlayBeepPattern(it)) }
        return true
    }

    private fun dispatch(effect: KarooEffect): Boolean {
        if (!::karooSystem.isInitialized) return false
        return runCatching { karooSystem.dispatch(effect) }
            .onFailure { Timber.e(it, "%s konnte nicht gesendet werden", effect.javaClass.simpleName) }
            .getOrDefault(false)
    }

    // ------------------------------------------------------------------
    // Protokoll
    // ------------------------------------------------------------------

    /** Protokolliert jeden Segmentwechsel ins Fahrtprotokoll. */
    private fun logSegmentChange(
        segment: PacingSegment?,
        progress: ProgressResult,
        actualPower: Double?,
        settings: AppSettings
    ) {
        val id = segment?.id
        if (id == lastLoggedSegmentId) return
        lastLoggedSegmentId = id
        if (segment == null) {
            Timber.i("Segment: keines mehr bei %.3f km", progress.km)
            return
        }
        Timber.i(
            "Segment: %.3f-%.3f km -> %d W (bei %.3f km, ist=%s, %s)",
            segment.startKm,
            segment.endKm,
            segment.targetWatts,
            progress.km,
            actualPower?.let { String.format("%.0f W", it) } ?: "-",
            settings.referenceMetric
        )
    }

    private fun logRouteDiagnostics(now: Long, out: PacingEngine.TickOutput, karooClimb: FreeClimb?) {
        val progress = out.progress
        val live = out.live
        if (!rideActiveOnTick) {
            lastRouteLogMillis = 0L
            return
        }
        if (lastRouteLogMillis != 0L && now - lastRouteLogMillis < ROUTE_LOG_INTERVAL_MS) return
        lastRouteLogMillis = now
        Timber.i(
            "Route: laenge=%.0fm rest=%s rejoin=%s tacho=%.0fm -> %.3fkm (%s, settled=%b) W'=%s",
            routeTotalDistanceMeters ?: -1.0,
            distanceToDestinationMeters?.let { String.format("%.0fm", it) } ?: "-",
            rejoinDistanceMeters?.let { String.format("%.0fm", it) } ?: "-",
            currentDistanceMeters,
            progress.km,
            progress.source,
            progress.settled,
            out.wPrimePercent?.takeIf { it.isFinite() }
                ?.let { String.format(Locale.GERMANY, "%.0f%%", it) } ?: "-"
        )
        if (live != null) {
            Timber.i(
                "Live: %s %s %s soll=%s ist=%s Rest=%s Ermüdung=%.2f",
                live.status,
                live.style ?: "-",
                live.section ?: "-",
                live.targetWatts?.let { "${it}W" } ?: "-",
                live.smoothedWatts?.let { "${it.roundToInt()}W" } ?: "-",
                live.secondsLeft?.let { "${(it / 60).roundToInt()}min" } ?: "-",
                live.fatigue
            )
        }
        val climb = out.climb
        if (climb?.seconds != null || karooClimb != null) {
            Timber.i(
                "Berg: %s %s noch=%.0fm/%.0fm zeigt=%s gerechnet=%.0fs erwartet=%.2f Eichung=%.2f Karoo=%s",
                climb?.kind ?: "-",
                climb?.number?.let { "$it/${climb.count}" } ?: "-",
                climb?.meters ?: -1.0,
                climb?.gain ?: -1.0,
                climb?.seconds?.let { "${it}s" } ?: "-",
                climb?.estimate ?: -1.0,
                climb?.expected ?: -1.0,
                climb?.pace ?: -1.0,
                karooClimb?.let { String.format(Locale.GERMANY, "%.0fm/%.0fm", it.metersLeft, it.gainLeft) } ?: "-"
            )
        }
    }

    // ------------------------------------------------------------------
    // Zahlenfelder (immer nur DataType.Field.SINGLE!)
    // ------------------------------------------------------------------

    /**
     * Verteilt den Wert eines Zahlenfelds an alle sichtbaren Kacheln — nur bei Änderung, denn
     * jede Übergabe ist ein Binder-Aufruf (Audit H4), und zur Sicherheit alle zehn Sekunden.
     */
    private inner class NumericField(private val typeId: String) {
        private val emitters = CopyOnWriteArraySet<Emitter<StreamState>>()

        /** Ohne Wert `Idle`: Bei `NotAvailable` stünde vor dem Start „Kein Sensor“ im Feld. */
        @Volatile private var latest: StreamState = StreamState.Idle

        /**
         * Neue Kachel: Sie bekommt den bekannten Wert sofort, der nächste Tick sendet ihn erneut.
         * Ohne das könnte sie einen gerade überholten Wert behalten, bis er sich wieder ändert.
         */
        @Volatile private var resend: Boolean = false
        private var lastPublishedAt: Long = 0L

        val isEmpty: Boolean get() = emitters.isEmpty()

        fun attach(emitter: Emitter<StreamState>) {
            emitters.add(emitter)
            emitter.setCancellable { emitters.remove(emitter) }
            emitter.onNext(latest)
            resend = true
            requestTick()
        }

        /** @param searching der Sensor fehlt — das Feld zeigt dann keinen Wert mehr. */
        fun publish(now: Long, value: Double?, searching: Boolean = false) {
            val valid = value?.takeIf { it.isFinite() }
            val changed = when (val previous = latest) {
                is StreamState.Streaming -> {
                    val before = previous.dataPoint.values[DataType.Field.SINGLE]
                    searching || valid == null || before == null || abs(valid - before) >= 0.1
                }
                StreamState.Searching -> !searching
                else -> searching || valid != null
            }
            if (changed) {
                latest = when {
                    searching -> StreamState.Searching
                    valid == null -> StreamState.Idle
                    else -> StreamState.Streaming(
                        DataPoint(
                            dataTypeId = DataType.dataTypeId(EXTENSION_ID, typeId),
                            values = mapOf(DataType.Field.SINGLE to valid)
                        )
                    )
                }
            } else if (!resend && now - lastPublishedAt < NUMERIC_REPUBLISH_MS) {
                return
            }
            resend = false
            lastPublishedAt = now
            val state = latest
            for (emitter in emitters) {
                runCatching { emitter.onNext(state) }
                    .onFailure { Timber.e(it, "Emit fehlgeschlagen") }
            }
        }

        fun reset() {
            latest = StreamState.Idle
            resend = true
        }

        fun clear() = emitters.clear()
    }

    // ------------------------------------------------------------------
    // Views
    // ------------------------------------------------------------------

    private fun buildTargetHeader(snap: TargetRenderSnapshot): String {
        // Audit H5: Richtungszeichen (Farbenblindheit/Sonnenlicht) + kompakte Status-/Skip-Badges
        // direkt in der Kopfzeile, damit sie auch auf halben Kacheln (238x126 px) sichtbar sind.
        val badges = mutableListOf<String>()
        when (snap.color) {
            TargetStatusColor.RED -> badges += "▲"
            TargetStatusColor.YELLOW -> badges += "▼"
            else -> Unit
        }
        when {
            snap.progress.reversed -> badges += "⟲"
            // Mit ≈ läuft der Kilometer abseits der Route über den Tacho weiter.
            snap.progress.offRoute ->
                badges += if (snap.progress.source == ProgressSource.ROUTE_ESTIMATED) "OFF≈" else "OFF"
            snap.progress.source == ProgressSource.ROUTE_FROZEN -> badges += "⏸"
            snap.progress.source == ProgressSource.ROUTE_ESTIMATED -> badges += "≈"
            snap.progress.source == ProgressSource.ROUTE_PENDING -> badges += "⌛"
            !snap.automatic && snap.settings.distanceBasis == DistanceBasis.ROUTE_DISTANCE &&
                snap.progress.source == ProgressSource.RIDE -> badges += "TOUR"
        }
        if (snap.skipOffset != 0 && !snap.automatic) {
            val signed = if (snap.skipOffset > 0) "+${snap.skipOffset}" else snap.skipOffset.toString()
            badges += "[$signed]"
        }
        if (snap.diagnosticsActive) {
            badges += "●"
        }
        val live = snap.live
        if (snap.automatic) {
            // Der Kopf sagt, wie die Zahl zu lesen ist: Vorgabe oder Obergrenze.
            val title = when {
                live?.targetWatts == null || live.style == LiveStyle.TIME_TRIAL -> R.string.live_header_time_trial
                live.toTop -> R.string.live_header_to_top
                else -> R.string.live_header_to_finish
            }
            return (listOf(getString(title)) + badges).joinToString(" ")
        }
        return if (badges.isEmpty()) {
            getString(R.string.field_header_target)
        } else {
            getString(R.string.field_header_target_compact) + " " + badges.joinToString(" ")
        }
    }

    private fun pausedText(): String? = when {
        !isRidePaused -> null
        isAutoPaused -> getString(R.string.field_auto_paused)
        else -> getString(R.string.field_paused)
    }

    /** Offene Erinnerung für die Unterzeile, z. B. „Gel + Trinken“. */
    private fun reminderText(reminder: PacingEngine.OpenReminder): String {
        val gel = when (reminder.gel) {
            GelType.NORMAL -> R.string.reminder_gel_normal
            GelType.CAFFEINE -> R.string.reminder_gel_caffeine
            null -> null
        }?.let { getString(it) }
        val drink = getString(R.string.reminder_drink)
        return when {
            gel == null -> getString(R.string.reminder_now_fmt, drink)
            reminder.drink -> "$gel + $drink"
            else -> getString(R.string.reminder_now_fmt, gel)
        }
    }

    private fun buildViewState(snap: TargetRenderSnapshot): TargetViewState {
        val color = snap.color
        val segment = snap.segment
        val actualPower = snap.actualPower
        val progress = snap.progress
        val settings = snap.settings
        // Audit L1: Farben zentral aus colors.xml statt duplizierter Hex-Konstanten.
        val background = getColor(
            when (color) {
                TargetStatusColor.GRAY -> R.color.status_gray
                TargetStatusColor.GREEN -> R.color.status_green
                TargetStatusColor.RED -> R.color.status_red
                TargetStatusColor.YELLOW -> R.color.status_yellow
            }
        )
        val header = buildTargetHeader(snap)

        val basisLabel = when {
            progress.reversed -> getString(R.string.basis_route_reversed)
            progress.routeChanged -> getString(R.string.basis_route_changed)
            progress.offRoute -> getString(R.string.basis_off_route)
            progress.source == ProgressSource.ROUTE -> getString(R.string.basis_route)
            progress.source == ProgressSource.ROUTE_FROZEN -> getString(R.string.basis_route_hold)
            progress.source == ProgressSource.ROUTE_ESTIMATED ->
                getString(R.string.basis_route_estimated)
            progress.source == ProgressSource.ROUTE_PENDING ->
                getString(R.string.basis_route_pending)
            settings.distanceBasis == DistanceBasis.ROUTE_DISTANCE ->
                getString(R.string.basis_ride_fallback)
            else -> getString(R.string.basis_ride)
        }

        val skipOffset = snap.skipOffset
        val skipSuffix = if (skipOffset != 0) {
            " " + getString(
                R.string.field_skip_offset,
                if (skipOffset > 0) "+$skipOffset" else skipOffset.toString()
            )
        } else {
            ""
        }

        val reminder = snap.openReminder?.let { reminderText(it) }
        if (snap.automatic) return buildLiveViewState(snap, background, header, basisLabel, reminder)

        if (segment == null) {
            return TargetViewState(
                backgroundColor = background,
                bigText = getString(R.string.field_no_value),
                subText = when {
                    progress.reversed -> getString(R.string.field_route_reversed)
                    reminder != null -> reminder
                    isRideActive -> getString(R.string.field_no_segment)
                    else -> getString(R.string.field_ride_inactive)
                },
                infoText = getString(
                    R.string.field_distance_fmt,
                    unitFormatter.formatDistance(progress.km),
                    basisLabel
                ),
                headerText = header
            )
        }

        val target = segment.targetWatts
        val actual = actualPower?.takeIf { it.isFinite() }?.roundToInt()
        val isRollingMetric = settings.referenceMetric == ReferenceMetric.ROLLING_POWER ||
            settings.referenceMetric == ReferenceMetric.SEGMENT_ROLLING
        val status = pausedText() ?: when {
            // Weicht einer Erinnerung: Beides zusammen passt nicht auf ein halbes Feld.
            actual == null && isRollingMetric && snap.sensorOnline ->
                if (reminder == null) getString(R.string.field_collecting) else null
            actual == null -> getString(R.string.field_no_sensor)
            else -> null
        }
        val subText = listOfNotNull(reminder, status).joinToString(" · ")

        return TargetViewState(
            backgroundColor = background,
            bigText = getString(R.string.field_watts_fmt, target),
            subText = subText,
            infoText = getString(
                R.string.field_segment_fmt,
                unitFormatter.formatRange(segment.startKm, segment.endKm),
                basisLabel
            ) + skipSuffix,
            headerText = header
        )
    }

    private fun buildLiveViewState(
        snap: TargetRenderSnapshot,
        background: Int,
        header: String,
        basisLabel: String,
        reminder: String?
    ): TargetViewState {
        val live = snap.live
        val texts = LiveTexts(this, unitFormatter)
        val status = when {
            // Im Ziel steht man meistens. Dann ist „Im Ziel“ die bessere Auskunft als „Auto-Pause“.
            live?.status == LiveOutput.Status.FINISHED -> null
            isRidePaused -> pausedText()
            isRideActive && !snap.sensorOnline && live?.targetWatts != null -> getString(R.string.field_no_sensor)
            else -> null
        }
        return TargetViewState(
            backgroundColor = background,
            bigText = live?.targetWatts?.let { getString(R.string.field_watts_fmt, it) }
                ?: getString(R.string.field_no_value),
            subText = listOfNotNull(reminder, status).joinToString(" · ")
                .ifEmpty { texts.targetSubText(live, isRideActive) },
            infoText = getString(
                R.string.field_distance_fmt,
                unitFormatter.formatDistance(snap.progress.km),
                live?.style?.let { texts.styleName(it) } ?: basisLabel
            ),
            headerText = header
        )
    }

    private fun buildWPrimeViewState(snap: WPrimeRenderSnapshot): TargetViewState {
        val percent = snap.percent
        val athlete = cachedAthlete
        val baseHeader = getString(R.string.field_header_wprime)
        val header = if (snap.diagnosticsActive) "$baseHeader ●" else baseHeader

        if (if (snap.automatic) snap.live?.status == LiveOutput.Status.NO_PROFILE else !athlete.isConfigured) {
            return TargetViewState(
                backgroundColor = getColor(R.color.status_gray),
                bigText = getString(R.string.field_no_value),
                subText = getString(R.string.field_wprime_missing_setup),
                infoText = "",
                headerText = header
            )
        }
        if (percent == null || !percent.isFinite()) {
            return TargetViewState(
                backgroundColor = getColor(R.color.status_gray),
                bigText = getString(R.string.field_no_value),
                subText = getString(R.string.field_no_sensor),
                infoText = "",
                headerText = header
            )
        }

        val shownPercent = percent.coerceIn(0.0, 100.0)
        val background = getColor(
            when {
                // Der Wert steht, seit der Leistungsmesser fehlt: Zahl behalten, Bewertung nicht.
                snap.signalMissing -> R.color.status_gray
                else -> when (WPrimeZone.of(shownPercent)) {
                    WPrimeZone.GREEN -> R.color.wprime_green
                    WPrimeZone.YELLOW -> R.color.wprime_yellow
                    WPrimeZone.RED -> R.color.wprime_red
                    WPrimeZone.CRITICAL -> R.color.wprime_critical
                }
            }
        )
        // Ohne CP oder W′ rechnet die Automatik mit der FTP und einem üblichen Wert. Hier steht, womit.
        val rider = if (snap.automatic) athlete.liveRider(karooWeightKg, indoorProfile) else null
        val cp = rider?.cp?.roundToInt() ?: athlete.criticalPowerWatts
        val wPrimeJoule = rider?.wPrime?.roundToInt() ?: athlete.wPrimeJoule
        val subText = pausedText() ?: when {
            snap.inputWatts == null -> getString(R.string.field_no_sensor)
            snap.live?.style == LiveStyle.RACE && isRideActive ->
                (shownPercent / 100 * wPrimeJoule / ATTACK_JOULE).toInt().let {
                    resources.getQuantityString(R.plurals.live_attacks_fmt, it, it)
                }
            else -> ""
        }
        return TargetViewState(
            backgroundColor = background,
            bigText = shownPercent.roundToInt().toString(),
            subText = subText,
            infoText = getString(R.string.field_wprime_model_fmt, formatKj(wPrimeJoule), cp),
            headerText = header
        )
    }

    private fun formatKj(joule: Int): String =
        String.format(Locale.GERMANY, "%.1f", joule / 1000.0).removeSuffix(",0")

    private fun buildClimbViewState(snap: ClimbRenderSnapshot): TargetViewState {
        val climb = snap.climb
        val texts = LiveTexts(this, unitFormatter)
        val header = texts.climbHeader(climb)
        return TargetViewState(
            backgroundColor = getColor(if (climb.kind == ClimbView.Kind.TO_TOP) R.color.climb_blue else R.color.status_gray),
            bigText = texts.climbNumber(climb),
            // Im Ziel steht man meistens, siehe Zielfeld.
            subText = pausedText()?.takeIf { climb.kind != ClimbView.Kind.FINISHED } ?: texts.climbSubText(climb),
            infoText = "",
            headerText = if (snap.diagnosticsActive) "$header ●" else header
        )
    }

    /**
     * Baut die Ansicht passend zur tatsächlichen Feldgröße.
     *
     * SDK-Invarianten:
     *  - Tap-PendingIntent **nur** auf `tv_header` (nicht auf Container -> Long-Press bleibt frei).
     *  - Schriftgrößen, Sichtbarkeiten und PendingIntent bei **jedem** Update mitgeben
     *    (Karoo baut RemoteViews bei jedem `updateView` komplett aus dem XML neu auf).
     */
    private fun buildRemoteViews(state: TargetViewState, config: ViewConfig?, clickable: Boolean): RemoteViews {
        val size = TargetViewLayout.forSize(
            widthPx = config?.viewSize?.first ?: 0,
            heightPx = config?.viewSize?.second ?: 0,
            density = resources.displayMetrics.density,
            wantsSub = state.subText.isNotEmpty(),
            wantsInfo = state.infoText.isNotEmpty(),
            primaryChars = state.bigText.length
        )
        return RemoteViews(packageName, R.layout.view_target_power).apply {
            setInt(R.id.iv_background, "setColorFilter", state.backgroundColor)

            setTextViewText(R.id.tv_header, state.headerText)
            setTextViewTextSize(R.id.tv_header, TypedValue.COMPLEX_UNIT_PX, size.headerPx)
            if (clickable) {
                settingsPendingIntent?.let { setOnClickPendingIntent(R.id.tv_header, it) }
            }

            setTextViewText(R.id.tv_target_watts, state.bigText)
            setTextViewTextSize(R.id.tv_target_watts, TypedValue.COMPLEX_UNIT_PX, size.primaryPx)

            setViewVisibility(R.id.tv_sub_info, if (size.showSub) View.VISIBLE else View.GONE)
            if (size.showSub) {
                setTextViewText(R.id.tv_sub_info, state.subText)
                setTextViewTextSize(R.id.tv_sub_info, TypedValue.COMPLEX_UNIT_PX, size.subPx)
            }

            setViewVisibility(R.id.tv_segment_info, if (size.showInfo) View.VISIBLE else View.GONE)
            if (size.showInfo) {
                setTextViewText(R.id.tv_segment_info, state.infoText)
                setTextViewTextSize(R.id.tv_segment_info, TypedValue.COMPLEX_UNIT_PX, size.infoPx)
            }
        }
    }

    // ------------------------------------------------------------------
    // Datentypen
    // ------------------------------------------------------------------

    private inner class RollingPowerDataType : DataTypeImpl(
        extension = EXTENSION_ID,
        typeId = ROLLING_POWER_TYPE_ID
    ) {
        override fun startStream(emitter: Emitter<StreamState>) = rollingField.attach(emitter)

        override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
            emitter.onNext(UpdateNumericConfig(DataType.Type.POWER))
        }
    }

    /** Audit M5: Macht „Rolling ab Segmentbeginn“ direkt als eigenes Zahlenfeld sichtbar. */
    private inner class SegmentPowerDataType : DataTypeImpl(
        extension = EXTENSION_ID,
        typeId = SEGMENT_POWER_TYPE_ID
    ) {
        override fun startStream(emitter: Emitter<StreamState>) = segmentPowerField.attach(emitter)

        override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
            emitter.onNext(UpdateNumericConfig(DataType.Type.POWER))
        }
    }

    /**
     * Ein selbst gezeichnetes Feld. Der Takt legt je Sekunde einen unveränderlichen Schnappschuss ab;
     * Texte entstehen erst, wenn eine Kachel sichtbar ist (Audit H4). Öffnet der Karoo eine neue,
     * liest auch der Binder-Thread nur diesen Schnappschuss.
     */
    private abstract inner class DrawnDataType<S : Any>(typeId: String, private val headerId: Int) :
        DataTypeImpl(extension = EXTENSION_ID, typeId = typeId) {

        /** Audit H1: Eigener Render-Slot (Config, Diff, 900-ms-Sperre) pro Emitter. */
        private val coordinator = ViewRenderCoordinator<ViewEmitter, ViewConfig>(
            supportsInfo = { it.viewSize.second >= TargetViewLayout.MIN_HEIGHT_FOR_INFO },
            resetSdkLock = ::resetSdkViewLock
        )

        @Volatile private var latest: S? = null

        val isVisible: Boolean get() = !coordinator.isEmpty

        protected abstract fun build(snapshot: S): TargetViewState

        /** Beispiel für die Feldauswahl des Karoo. */
        protected abstract fun preview(): TargetViewState

        fun publish(snapshot: S, now: Long) {
            latest = snapshot
            if (!isVisible) return
            coordinator.renderIfDue(build(snapshot), now, System.currentTimeMillis()) { emitter, config, state ->
                draw(emitter, config, state)
            }
        }

        fun reset() {
            latest = null
            coordinator.clearCachedState()
        }

        fun clear() = coordinator.clearAll()

        override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
            Timber.i("%s: viewSize=%s gridSize=%s preview=%b", typeId, config.viewSize, config.gridSize, config.preview)
            emitter.onNext(UpdateGraphicConfig(showHeader = false))
            if (config.preview) {
                draw(emitter, config, preview(), clickable = false)
                return
            }

            val current = latest?.let { build(it) } ?: coordinator.currentOr(waiting())
            val drawn = draw(emitter, config, current)
            coordinator.registerAfterInitialRender(
                emitter = emitter,
                config = config,
                renderedState = if (drawn) current else null,
                renderedAtMillis = clock.elapsedMillis(),
                renderedWallMillis = System.currentTimeMillis()
            )
            emitter.setCancellable { coordinator.unregister(emitter) }
            requestTick()
        }

        /** @return `false`, wenn der Karoo die Ansicht nicht angenommen hat. */
        private fun draw(emitter: ViewEmitter, config: ViewConfig, state: TargetViewState, clickable: Boolean = true): Boolean =
            runCatching { emitter.updateView(buildRemoteViews(state, config, clickable)) }
                .onFailure { Timber.w(it, "%s: Zeichnen fehlgeschlagen", typeId) }
                .isSuccess

        /** Bis zum ersten Takt. */
        private fun waiting() = TargetViewState(
            backgroundColor = getColor(R.color.status_gray),
            bigText = getString(R.string.field_no_value),
            subText = getString(R.string.field_waiting),
            infoText = "",
            headerText = getString(headerId)
        )
    }

    private inner class TargetPowerDataType :
        DrawnDataType<TargetRenderSnapshot>(TARGET_POWER_TYPE_ID, R.string.field_header_target) {

        override fun startStream(emitter: Emitter<StreamState>) = targetField.attach(emitter)

        override fun build(snapshot: TargetRenderSnapshot) = buildViewState(snapshot)

        override fun preview() = TargetViewState(
            backgroundColor = getColor(R.color.status_green),
            bigText = getString(R.string.field_watts_fmt, 220),
            subText = "",
            infoText = getString(
                R.string.field_segment_fmt,
                unitFormatter.formatRange(10.0, 25.0),
                getString(R.string.basis_route)
            ),
            headerText = getString(R.string.field_header_target)
        )
    }

    private inner class WPrimeDataType :
        DrawnDataType<WPrimeRenderSnapshot>(WPRIME_TYPE_ID, R.string.field_header_wprime) {

        override fun build(snapshot: WPrimeRenderSnapshot) = buildWPrimeViewState(snapshot)

        override fun preview() = TargetViewState(
            backgroundColor = getColor(R.color.wprime_green),
            bigText = "78",
            subText = "",
            infoText = getString(R.string.field_wprime_model_fmt, "17,5", 250),
            headerText = getString(R.string.field_header_wprime)
        )
    }

    /** Zeit bis oben, sonst bis zum nächsten Berg oder ins Ziel. */
    private inner class ClimbTimeDataType :
        DrawnDataType<ClimbRenderSnapshot>(CLIMB_TIME_TYPE_ID, R.string.climb_header) {

        override fun build(snapshot: ClimbRenderSnapshot) = buildClimbViewState(snapshot)

        override fun preview() = buildClimbViewState(
            ClimbRenderSnapshot(
                ClimbView(
                    ClimbView.Kind.TO_TOP, seconds = 275, fine = true, number = 3, count = 4,
                    meters = 1_200.0, gain = 84.0, grade = 0.07
                ),
                diagnosticsActive = false
            )
        )
    }
}
