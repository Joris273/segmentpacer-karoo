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
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.OnStreamState
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.UpdateNumericConfig
import io.hammerhead.karooext.models.UserProfile
import io.hammerhead.karooext.models.ViewConfig
import io.hammerhead.rollingpower.alerts.AlertFactory
import io.hammerhead.rollingpower.data.DiagnosticsLog
import io.hammerhead.rollingpower.data.SettingsManager
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.ReferenceMetric
import io.hammerhead.rollingpower.model.TargetStatusColor
import io.hammerhead.rollingpower.model.WPrimeZone
import io.hammerhead.rollingpower.pacing.Clock
import io.hammerhead.rollingpower.pacing.ColorStateMachine
import io.hammerhead.rollingpower.pacing.DistanceUnit
import io.hammerhead.rollingpower.pacing.HydrationTimer
import io.hammerhead.rollingpower.pacing.NavSnapshot
import io.hammerhead.rollingpower.pacing.NutritionScheduler
import io.hammerhead.rollingpower.pacing.NutritionTrigger
import io.hammerhead.rollingpower.pacing.PowerSampleSource
import io.hammerhead.rollingpower.pacing.ProgressResult
import io.hammerhead.rollingpower.pacing.ProgressSource
import io.hammerhead.rollingpower.pacing.RideTimeSource
import io.hammerhead.rollingpower.pacing.RollingPowerBuffer
import io.hammerhead.rollingpower.pacing.RouteProgressTracker
import io.hammerhead.rollingpower.pacing.SegmentResolver
import io.hammerhead.rollingpower.pacing.SegmentRollingAverage
import io.hammerhead.rollingpower.pacing.WPrimeAlarm
import io.hammerhead.rollingpower.pacing.WPrimeBalance
import io.hammerhead.rollingpower.pacing.WindowClock
import io.hammerhead.rollingpower.pacing.TargetViewLayout
import io.hammerhead.rollingpower.pacing.TargetViewState
import io.hammerhead.rollingpower.pacing.TickTrace
import io.hammerhead.rollingpower.pacing.UnitFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
 *  - **Der Tick-Thread** besitzt sämtliche Logikobjekte allein: [powerBuffer], [livePower],
 *    [smoothed3sPower], [segmentRolling], [windowClock], [rideTime], [routeProgress],
 *    [segmentResolver], [colorMachine], [wPrime], [wPrimeAlarm],
 *    [hydrationTimer], [nutritionScheduler]. Keines davon ist thread-sicher, und keines
 *    braucht es zu sein, solange diese Regel gilt.
 *
 * Genau diese Regel war beim ersten Umbau stillschweigend gebrochen: `resetRideState()`
 * lief vom Binder-Thread und leerte Puffer und Mengen, während der Tick-Thread sie befüllte.
 * Das ergab keinen Absturz, sondern einen falschen gleitenden Mittelwert — also genau die
 * Zahl, auf die im Rennen getreten wird. Deshalb steht diese Notiz hier.
 */
class RollingPowerExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_NAME) {

    /**
     * Unveränderlicher Schnappschuss eines Stream-Werts.
     *
     * Hinter einer `@Volatile`-Referenz ist eine unveränderliche Instanz atomar sichtbar:
     * Der Tick-Thread sieht entweder den alten oder den neuen Stand, niemals eine Mischung
     * aus Wert und Zeitstempel zweier Ereignisse.
     */
    private data class StreamSample(
        val value: Double?,
        val alive: Boolean,
        val atMillis: Long
    )

    companion object {
        const val EXTENSION_ID = "rolling_power"
        const val ROLLING_POWER_TYPE_ID = "custom_rolling_power"
        const val TARGET_POWER_TYPE_ID = "custom_target_power"
        const val WPRIME_TYPE_ID = "custom_wprime"

        const val ACTION_SEGMENT_NEXT = "segment_next"
        const val ACTION_SEGMENT_PREVIOUS = "segment_previous"
        const val ACTION_SEGMENT_REANCHOR = "segment_reanchor"
        const val ACTION_OPEN_SETTINGS = "open_settings"

        private const val TICK_INTERVAL_MILLIS = 1000L

        /**
         * Mindestabstand zweier Werte im Rolling-Puffer. Neben dem Sekundentakt ruft auch
         * `onBonusAction` einen Tick auf; ohne diese Sperre zählte der Wert dann doppelt.
         */
        private const val MIN_SAMPLE_SPACING_MS = 900L

        /**
         * So viele Sekunden muss der Rolling-Schnitt umfassen, bevor die Farbe ihn wertet.
         * Sonst färbt ein Schnitt aus einer Sekunde — etwa die 0 W beim Einklicken nach einer
         * Pause oder beim Fahrtstart — das Feld nach der Entprellung gelb.
         */
        private const val MIN_SAMPLES_FOR_COLOR = 15

        /**
         * Mindestabstand zweier `updateView`-Aufrufe. Im AAR von karoo-ext nachgesehen:
         * `ViewEmitter` verwirft alles unter 900 ms. 1000 ms lassen etwas Luft und passen
         * zum Tick-Takt.
         */
        private const val VIEW_UPDATE_MIN_INTERVAL_MS = 1000L

        /**
         * Abstand der Zeilen zur Routenposition im Fahrtprotokoll.
         *
         * 10 s sind fein genug, um Segmentgrenzen und Erinnerungen hinterher auf wenige
         * Meter genau einzuordnen, und kosten in der Datei rund 12 KB je Stunde. Sie gehen
         * auf INFO und landen damit **nur** in der Protokolldatei, nicht im Gerätelog.
         */
        private const val ROUTE_LOG_INTERVAL_MS = 10_000L

        // Farben
        private const val COLOR_GRAY = 0xFF37474F.toInt()
        private const val COLOR_GREEN = 0xFF1B5E20.toInt()
        private const val COLOR_RED = 0xFFB71C1C.toInt()
        private const val COLOR_YELLOW = 0xFFE65100.toInt()

        // Farbzonen der W′-Reserve (Spezifikation 4.2). Statt Blinken unter 10 % eine
        // eigene, sehr dunkle Stufe — das SDK verwirft Updates unter 900 ms Abstand.
        private const val COLOR_WPRIME_GREEN = 0xFF1B5E20.toInt()
        private const val COLOR_WPRIME_YELLOW = 0xFFE65100.toInt()
        private const val COLOR_WPRIME_RED = 0xFFB71C1C.toInt()
        private const val COLOR_WPRIME_CRITICAL = 0xFF4A0000.toInt()

        /** Abstand der Sicherungen des W′-Stands. */
        private const val WPRIME_SAVE_INTERVAL_MS = 10_000L

        /**
         * So alt darf ein gesicherter W′-Stand höchstens sein, um nach einem Neustart noch
         * zu gelten. Alles darüber gehört zu einer anderen Fahrt.
         */
        private const val WPRIME_STATE_MAX_AGE_MS = 5 * 60_000L
    }

    /** A2: monoton, damit GPS-/NTP-Zeitsprünge Fenster und Timeouts nicht zerstören. */
    private val clock = Clock { SystemClock.elapsedRealtime() }

    /**
     * D7: Tick-Loop und Binder-IPC laufen auf einem eigenen Thread statt auf
     * `Dispatchers.Default` — dessen Pool hat nur #Cores Threads und der Karoo-SoC ist
     * schwach. `updateView` ist ein blockierender Binder-Call.
     */
    private val tickExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pacing-tick").apply { isDaemon = true }
    }
    private val tickDispatcher = tickExecutor.asCoroutineDispatcher()
    private val serviceScope = CoroutineScope(tickDispatcher + SupervisorJob())

    /** D4: weckt den Tick-Loop, wenn er wegen Leerlauf schläft. */
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    /**
     * Kilometerstand des letzten Ticks — für den manuellen Segmentwechsel, der ihn als
     * Ausgangspunkt braucht. Gehört dem Tick-Thread; `onBonusAction` wird auf diesen
     * serialisiert.
     */
    private var lastProgressKm: Double = 0.0

    /** Zeitpunkt der letzten Diagnosezeile zur Route; gehört ebenfalls dem Tick-Thread. */
    private var lastRouteLogMillis: Long = 0L

    /** Ob im vorigen Tick eine Zielmeldung verworfen wurde — nur Übergänge werden protokolliert. */
    private var lastEndReportRejected: Boolean = false

    /** Zuletzt protokolliertes Segment, damit nur Wechsel eine Zeile erzeugen. */
    private var lastLoggedSegmentId: String? = null

    // --- Pacing-Kernlogik (rein, testbar) ---
    // ACHTUNG: gehört dem Tick-Thread. Siehe Thread-Invariante am Kopf der Klasse.
    private val powerBuffer = RollingPowerBuffer()
    private val livePower = PowerSampleSource()
    private val smoothed3sPower = PowerSampleSource()
    private val segmentRolling = SegmentRollingAverage()
    private val windowClock = WindowClock()
    private val routeProgress = RouteProgressTracker()
    private val segmentResolver = SegmentResolver()
    private val colorMachine = ColorStateMachine()
    private val rideTime = RideTimeSource()
    private val hydrationTimer = HydrationTimer()
    private val nutritionScheduler = NutritionScheduler()
    private val wPrime = WPrimeBalance()
    private val wPrimeAlarm = WPrimeAlarm()

    /** Zeitpunkt des vorigen W′-Schritts; daraus kommt dt. Gehört dem Tick-Thread. */
    private var lastWPrimeTickMillis: Long = 0L

    /** Zeitpunkt der letzten Sicherung des W′-Stands. */
    private var lastWPrimeSaveMillis: Long = 0L

    /**
     * Die Leistung, mit der W′ in diesem Tick gerechnet wurde (`null` = kein Messwert). Die
     * Zeile „Kein Signal“ im W′-Feld richtet sich danach, damit Anzeige und Rechnung
     * übereinstimmen. Gehört dem Tick-Thread.
     */
    private var lastWPrimeInputWatts: Double? = null

    /** Damit „W′ unter 0“ nur einmal je Fahrt im Protokoll landet. */
    private var wPrimeNegativeLogged: Boolean = false

    /** Zeitpunkt des letzten Werts im Rolling-Puffer, siehe [MIN_SAMPLE_SPACING_MS]. */
    private var lastBufferSampleAt: Long = 0L

    // D9: keine manuelle Synchronisation mehr nötig.
    private val activeRollingEmitters = CopyOnWriteArraySet<Emitter<StreamState>>()
    private val activeTargetStreamEmitters = CopyOnWriteArraySet<Emitter<StreamState>>()
    /**
     * Die Feldgröße kommt je Emitter aus [ViewConfig] und entscheidet darüber, wie groß die
     * Schrift sein darf und wie viele Zeilen hineinpassen — deshalb wird sie mitgeführt.
     */
    private val activeTargetViewEmitters = ConcurrentHashMap<ViewEmitter, ViewConfig>()
    private val activeWPrimeViewEmitters = ConcurrentHashMap<ViewEmitter, ViewConfig>()

    private lateinit var karooSystem: KarooSystemService
    private lateinit var settingsManager: SettingsManager
    private var settingsPendingIntent: PendingIntent? = null

    /** A1: verhindert doppelte Subscriptions, wenn der Connect-Callback erneut feuert. */
    private val streamsSubscribed = AtomicBoolean(false)

    // T3: befüllt im Connect-Callback (Binder-Thread), geleert in onDestroy (Main-Thread).
    private val consumerIds = CopyOnWriteArrayList<String>()

    // T1: Übergabepunkte Binder-Thread -> Tick-Thread. Nur diese Felder werden von den
    // Stream-Callbacks geschrieben; ausgewertet werden sie ausschließlich im Tick.
    @Volatile private var powerSample: StreamSample? = null
    @Volatile private var smoothed3sSample: StreamSample? = null
    @Volatile private var rideTimeSample: StreamSample? = null

    /**
     * Athletenwerte (CP, W′). Eigener Zwischenspeicher, weil sie **nicht** in [AppSettings]
     * stecken — ein Planwechsel darf sie nicht anfassen.
     */
    @Volatile private var cachedAthlete: AthleteSettings = AthleteSettings()

    /**
     * D2: SharedPreferences hält Listener nur schwach — diese starke Referenz ist
     * zwingend, sonst wird der Listener still eingesammelt.
     */
    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            cachedSettings = settingsManager.loadSettings()
            cachedAthlete = settingsManager.loadAthlete()
            val diagnostics = settingsManager.diagnosticsEnabled
            if (diagnostics != diagnosticsEnabled) {
                diagnosticsEnabled = diagnostics
                // Im normalen Fahrtprotokoll, damit später sichtbar ist, ob der Testmodus
                // während einer Fahrt lief.
                Timber.i("Diagnosemodus %s", if (diagnostics) "an" else "aus")
            }
            // Jede Änderung von Plan oder Athletenwerten bekommt eine neue Kopfzeile, damit die
            // folgenden Sekundenzeilen mit den richtigen Werten nachgerechnet werden.
            if (diagnostics) writeTraceHeader("settings")
            requestTick()
        }

    // ------------------------------------------------------------------
    // Testmodus (nur Protokoll, ändert keine Rechnung)
    // ------------------------------------------------------------------

    /** Sekundenprotokoll des Testmodus; `null`, wenn kein Speicher verfügbar ist. */
    private var traceLog: DiagnosticsLog? = null

    /** Schalter des Testmodus, siehe [SettingsManager.diagnosticsEnabled]. */
    @Volatile private var diagnosticsEnabled: Boolean = false

    // Werte, die nur für die Sekundenzeile gebraucht werden. Gehören dem Tick-Thread.
    private var lastBufferSample: Double? = null
    private var lastWPrimeDeltaSeconds: Double? = null
    private var lastRideTimeSeconds: Long? = null

    @Volatile private var navigatingRoute: Boolean = false
    @Volatile private var routeTotalDistanceMeters: Double? = null
    @Volatile private var rejoinDistanceMeters: Double? = null
    @Volatile private var distanceToDestinationMeters: Double? = null
    @Volatile private var currentDistanceMeters: Double = 0.0
    @Volatile private var routeReversed: Boolean = false

    /**
     * 3.2: `true`, sobald der DISTANCE-Stream in dieser Fahrt einen Wert geliefert hat.
     * Vorher ist [currentDistanceMeters] nur der Startwert 0 und nicht der echte Stand.
     */
    @Volatile private var distanceReceived: Boolean = false

    @Volatile private var isRideActive: Boolean = false
    @Volatile private var isRidePaused: Boolean = false
    @Volatile private var isAutoPaused: Boolean = false

    @Volatile private var latestRollingDataPoint: DataPoint? = null
    @Volatile private var latestTargetDataPoint: DataPoint? = null

    /** Letzter gezeichneter Zustand des W′-Feldes — eigener Diff, eigene Sperre. */
    @Volatile private var lastWPrimeViewState: TargetViewState? = null
    @Volatile private var forceWPrimeRender: Boolean = false
    @Volatile private var lastWPrimeViewUpdateAt: Long = 0L

    @Volatile private var cachedSettings: AppSettings = AppSettings()
    @Volatile private var unitFormatter: UnitFormatter = UnitFormatter.METRIC

    /** D1: letzter gezeichneter Zustand — Grundlage für den Render-Diff. */
    @Volatile private var lastViewState: TargetViewState? = null

    /**
     * Erzwingt ein Zeichnen, unabhängig vom Render-Diff — bis es tatsächlich gesendet wurde.
     *
     * Gesetzt vom Binder-Thread, sobald sich ein Feld anmeldet: Der Platzhalter aus
     * `startView` und der erste echte Zustand liegen nur Millisekunden auseinander, und das
     * SDK verwirft das zweite Update (siehe [VIEW_UPDATE_MIN_INTERVAL_MS]). Ohne dieses
     * Flag hielte der Diff den Zustand danach für gesendet und das Feld bliebe dauerhaft auf
     * „Warte auf Daten“ stehen — am Gerät nach jeder Neuinstallation reproduziert.
     */
    @Volatile private var forceViewRender: Boolean = false

    /**
     * Zeitpunkt des letzten abgeschickten `updateView`, auch aus `startView` heraus.
     *
     * Im AAR von karoo-ext nachgesehen: `ViewEmitter.updateView` verwirft stillschweigend
     * alles, was weniger als 900 ms nach dem vorigen Update kommt („ignoring updateView,
     * too soon“). Wir müssen diese Sperre kennen, sonst verbuchen wir einen verworfenen
     * Zustand als gezeichnet.
     */
    @Volatile private var lastViewUpdateAt: Long = 0L

    /** Damit der RIDE_TIME-Rohwert genau einmal pro Fahrt im Log landet. */
    @Volatile private var rideTimeLogged: Boolean = false
    private val rollingPowerDataType = RollingPowerDataType()
    private val targetPowerDataType = TargetPowerDataType()
    private val wPrimeDataType = WPrimeDataType()

    // D8: einmalig statt bei jedem getTypes()-Aufruf neu allokieren.
    override val types: List<DataTypeImpl> by lazy {
        listOf(rollingPowerDataType, targetPowerDataType, wPrimeDataType)
    }

    override fun onCreate() {
        super.onCreate()
        settingsManager = SettingsManager.getInstance(this)
        cachedSettings = settingsManager.loadSettings()
        cachedAthlete = settingsManager.loadAthlete()
        settingsManager.registerChangeListener(prefsListener)
        traceLog = DiagnosticsLog.traceInFilesDir(getExternalFilesDir(null))
        diagnosticsEnabled = settingsManager.diagnosticsEnabled
        if (diagnosticsEnabled) {
            Timber.i("Diagnosemodus an")
            writeTraceHeader("start")
        }
        restoreWPrimeState()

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
            // A1: Streams werden genau EINMAL pro Service-Lebensdauer abonniert.
            //
            // Per Bytecode verifiziert: Bei einem Disconnect leert das SDK seine
            // Listener-Map nicht (`clearController` ruft nur `register(null)`), und beim
            // Reconnect meldet `onServiceConnected` alle vorhandenen Consumer selbst neu
            // an. Der Callback hier feuert dabei erneut mit `true`.
            //
            // Deshalb im `false`-Zweig NICHTS zurücksetzen. Eine frühere Fassung hat dort
            // den Guard gelöst und die IDs verworfen — beim nächsten `true` kam dann ein
            // zweiter Satz Consumer dazu, der erste lief unentfernbar weiter, und jeder
            // Reconnect vervielfachte den IPC-Traffic. Die IDs bleiben für
            // `removeConsumer` in onDestroy erhalten.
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
        serviceScope.cancel()
        // A6: onCreate kann vor der Initialisierung abgebrochen sein.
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
        activeRollingEmitters.clear()
        activeTargetStreamEmitters.clear()
        activeTargetViewEmitters.clear()
        activeWPrimeViewEmitters.clear()
        tickDispatcher.close()
        tickExecutor.shutdown()
        super.onDestroy()
    }

    /**
     * F3: kommt vom Binder-Thread, wird deshalb auf den Tick-Dispatcher serialisiert.
     */
    override fun onBonusAction(actionId: String) {
        // Der schnelle Weg in die Einstellungen. Das Datenfeld selbst hat bewusst keinen
        // Tap-Handler mehr, weil der auf dem Karoo den langen Druck zum Feldwechsel
        // verschluckt hat.
        if (actionId == ACTION_OPEN_SETTINGS) {
            runCatching { settingsPendingIntent?.send() }
                .onFailure { Timber.w(it, "Einstellungen konnten nicht geöffnet werden") }
            return
        }

        serviceScope.launch {
            val segments = cachedSettings.segments
            when (actionId) {
                ACTION_SEGMENT_NEXT -> segmentResolver.shift(1, lastProgressKm, segments)
                ACTION_SEGMENT_PREVIOUS -> segmentResolver.shift(-1, lastProgressKm, segments)
                ACTION_SEGMENT_REANCHOR -> segmentResolver.clearPin()
                else -> {
                    Timber.w("Unbekannte Bonus-Action: %s", actionId)
                    return@launch
                }
            }
            Timber.d("Bonus-Action %s -> Offset %d", actionId, segmentResolver.currentSkipOffset)
            tickOnce()
        }
    }

    // ------------------------------------------------------------------
    // Streams
    // ------------------------------------------------------------------

    private fun subscribeToStreams() {
        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.POWER),
            onError = { error -> Timber.e("Power-Stream-Fehler: %s", error) }
        ) { event ->
            // A3: Signalverlust wird als solcher behandelt statt als 0 Watt.
            powerSample = toSample(event.state, DataType.Field.POWER)
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.SMOOTHED_3S_AVERAGE_POWER),
            onError = { error -> Timber.e("3s-Power-Stream-Fehler: %s", error) }
        ) { event ->
            smoothed3sSample = toSample(event.state, DataType.Field.SMOOTHED_3S_AVERAGE_POWER)
        }

        // I1: Fahrzeit für die Trink-Erinnerung. Die Skalierung (s oder ms) wird im
        // RideTimeSource gemessen statt angenommen.
        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.RIDE_TIME),
            onError = { error -> Timber.e("RIDE_TIME-Stream-Fehler: %s", error) }
        ) { event ->
            val sample = toSample(event.state, DataType.Field.RIDE_TIME)
            if (sample.value != null && !rideTimeLogged) {
                rideTimeLogged = true
                Timber.i("RIDE_TIME Rohwert (erster Empfang): %.1f", sample.value)
            }
            rideTimeSample = sample
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.DISTANCE),
            onError = { error -> Timber.e("Distanz-Stream-Fehler: %s", error) }
        ) { event ->
            val state = event.state
            if (state is StreamState.Streaming) {
                val meters = state.dataPoint.values[DataType.Field.DISTANCE]
                    ?: state.dataPoint.singleValue
                if (meters != null) {
                    currentDistanceMeters = meters
                    distanceReceived = true
                }
            }
        }

        consumerIds += karooSystem.addConsumer<OnNavigationState>(
            onError = { error -> Timber.e("Navigations-Stream-Fehler: %s", error) }
        ) { event ->
            when (val state = event.state) {
                is OnNavigationState.NavigationState.NavigatingRoute -> {
                    navigatingRoute = true
                    routeTotalDistanceMeters = state.routeDistance
                    // B1: der kanonische Off-Route-Indikator des SDK.
                    rejoinDistanceMeters = state.rejoinDistance
                    // 3.4: Route in Gegenrichtung — der Pacing-Plan passt dann nicht.
                    routeReversed = state.reversed
                }
                else -> {
                    navigatingRoute = false
                    routeTotalDistanceMeters = null
                    rejoinDistanceMeters = null
                    distanceToDestinationMeters = null
                    routeReversed = false
                }
            }
        }

        consumerIds += karooSystem.addConsumer<OnStreamState>(
            OnStreamState.StartStreaming(DataType.Type.DISTANCE_TO_DESTINATION),
            onError = { error -> Timber.e("Rest-Distanz-Stream-Fehler: %s", error) }
        ) { event ->
            val state = event.state
            distanceToDestinationMeters = if (state is StreamState.Streaming) {
                state.dataPoint.values[DataType.Field.DISTANCE_TO_DESTINATION]
                    ?: state.dataPoint.singleValue
            } else {
                // B2: kein gültiger Wert -> der Tracker friert ein, statt für einen
                // einzelnen Tick auf die Tour-Distanz zu kippen und zurückzuspringen.
                null
            }
        }

        consumerIds += karooSystem.addConsumer<RideState>(
            onError = { error -> Timber.e("RideState-Fehler: %s", error) }
        ) { rideState ->
            // Bewusst geloggt: Ob Auto-Pause zuschlaegt, entscheidet darueber, ob die
            // Fahrzeit weiterlaeuft — und damit, ob die Trink-Erinnerung ueberhaupt
            // ausloest. Ohne diese Zeile ist das im Feld nicht nachvollziehbar.
            Timber.i("RideState: %s", rideState)
            if (diagnosticsEnabled) writeTraceHeader("ride=$rideState")
            when (rideState) {
                is RideState.Recording -> {
                    isRideActive = true
                    isRidePaused = false
                    isAutoPaused = false
                }
                is RideState.Paused -> {
                    // 1.7: Eine Pause setzt eine laufende Fahrt voraus. Startet die
                    // Extension mitten in einer Pause neu, ist Paused das erste Event —
                    // ohne diese Zeile gälte die Fahrt dann als nicht gestartet.
                    isRideActive = true
                    isRidePaused = true
                    // A4: das SDK unterscheidet Auto-Pause von manueller Pause.
                    isAutoPaused = rideState.auto
                }
                is RideState.Idle -> {
                    // Die Flags sofort setzen — sie steuern, ob überhaupt noch etwas
                    // ausgelöst wird, und das darf keinen Tick lang nachhängen.
                    isRideActive = false
                    isRidePaused = false
                    isAutoPaused = false
                    // T2: Der eigentliche Reset fasst Puffer und Mengen an, die dem
                    // Tick-Thread gehören. Direkt hier ausgeführt liefe er mitten in
                    // einen laufenden Tick hinein.
                    serviceScope.launch { resetOwnedState() }
                }
            }
            requestTick()
        }

        consumerIds += karooSystem.addConsumer<UserProfile>(
            onError = { error -> Timber.e("UserProfile-Fehler: %s", error) }
        ) { profile ->
            // E1: Anzeigeeinheit folgt dem Karoo-Profil. Die interne Rechnung bleibt
            // metrisch, weil die SDK-Streams immer SI-Meter liefern.
            val unit = when (profile.preferredUnit.distance) {
                UserProfile.PreferredUnit.UnitType.IMPERIAL -> DistanceUnit.IMPERIAL
                else -> DistanceUnit.METRIC
            }
            if (unit != unitFormatter.unit) {
                unitFormatter = UnitFormatter(unit)
                requestTick()
            }
        }
    }

    /**
     * T1: Wandelt ein Stream-Ereignis in einen unveränderlichen Schnappschuss um.
     *
     * Läuft auf dem Binder-Thread und fasst deshalb bewusst **kein** Logikobjekt an — der
     * Zeitstempel wird hier genommen, weil nur hier bekannt ist, wann der Wert eintraf.
     */
    private fun toSample(state: StreamState, field: String): StreamSample = when (state) {
        is StreamState.Streaming -> StreamSample(
            value = state.dataPoint.values[field] ?: state.dataPoint.singleValue,
            alive = true,
            atMillis = clock.elapsedMillis()
        )
        // Ein lebender Stream mit 0 W bedeutet Rollen; DIESE Zustände bedeuten dagegen
        // "kein Sensor" und dürfen niemals als 0 Watt gewertet werden.
        StreamState.Searching,
        StreamState.NotAvailable,
        StreamState.Idle -> StreamSample(
            value = null,
            alive = false,
            atMillis = clock.elapsedMillis()
        )
    }

    /**
     * Überträgt einen Schnappschuss in eine [PowerSampleSource]. Ausschließlich vom
     * Tick-Thread aufzurufen.
     */
    private fun applySample(sample: StreamSample?, sink: PowerSampleSource) {
        if (sample == null) return
        if (sample.alive && sample.value != null) {
            sink.onStreaming(sample.value, sample.atMillis)
        } else if (!sample.alive) {
            sink.onSignalLost()
        }
    }

    /**
     * A4: v1 ließ Leistung, Distanz und Sensorzustand über Fahrtgrenzen hinweg stehen.
     *
     * T2: Läuft ausschließlich auf dem Tick-Thread — siehe Thread-Invariante am Kopf der
     * Klasse. Die reinen Ride-Flags werden bereits im Callback gesetzt.
     */
    private fun resetOwnedState() {
        powerBuffer.reset()
        livePower.reset()
        smoothed3sPower.reset()
        segmentRolling.reset()
        windowClock.reset()
        lastBufferSampleAt = 0L
        routeProgress.reset()
        segmentResolver.reset()
        colorMachine.reset()
        // K3: Erinnerungen fangen mit jeder Fahrt neu an.
        rideTime.reset()
        hydrationTimer.reset()
        nutritionScheduler.reset()
        // Mit der Fahrt endet auch die anaerobe Bilanz: Die nächste beginnt mit voller
        // Reserve, und der gesicherte Stand darf nicht in sie hineinwirken.
        wPrime.reset()
        wPrimeAlarm.reset()
        lastWPrimeTickMillis = 0L
        lastWPrimeSaveMillis = 0L
        lastWPrimeInputWatts = null
        wPrimeNegativeLogged = false
        settingsManager.clearWPrimeState()
        rideTimeLogged = false
        latestRollingDataPoint = null
        latestTargetDataPoint = null
        currentDistanceMeters = 0.0
        distanceReceived = false
        // Bewusst NICHT zurückgesetzt: navigatingRoute, routeTotalDistanceMeters,
        // rejoinDistanceMeters, routeReversed und distanceToDestinationMeters. Sie spiegeln den
        // aktuellen Navigationszustand des Karoo, und der wird nur bei einer Änderung neu
        // gemeldet — auch DISTANCE_TO_DESTINATION sendet im Stand nicht von selbst (am Gerät
        // gesehen: nach einem Neustart blieb die Restdistanz leer). Eine frühere Fassung löschte
        // sie hier — startete die Extension bei geladener Route neu, lief der Reset des ersten
        // Idle oft NACH dem Navigationsereignis, und die folgende Fahrt rechnete auf
        // Tacho-Distanz, obwohl die Route aktiv war. Den Routenfortschritt selbst setzt
        // routeProgress.reset() zurück; wird die Route entladen, leeren die Consumer die
        // Spiegel selbst.
        lastViewState = null
        // Auch die Übergabepunkte leeren, sonst würde der nächste Tick den letzten
        // Messwert der beendeten Fahrt noch einmal einspeisen.
        powerSample = null
        smoothed3sSample = null
        rideTimeSample = null
    }

    // ------------------------------------------------------------------
    // Tick-Loop
    // ------------------------------------------------------------------

    private fun startSamplingLoop() {
        serviceScope.launch {
            while (isActive) {
                if (shouldTick()) {
                    runCatching { tickOnce() }
                        .onFailure { Timber.e(it, "Tick fehlgeschlagen") }
                    delay(TICK_INTERVAL_MILLIS)
                } else {
                    // D4: Im Leerlauf (kein Datenfeld platziert, keine Aufzeichnung)
                    // schläft der Loop, statt sekündlich CPU zu verbrennen.
                    wakeSignal.receive()
                }
            }
        }
    }

    private fun shouldTick(): Boolean =
        isRideActive ||
            activeRollingEmitters.isNotEmpty() ||
            activeTargetStreamEmitters.isNotEmpty() ||
            activeTargetViewEmitters.isNotEmpty() ||
            activeWPrimeViewEmitters.isNotEmpty()
    // Bewusst KEINE Bedingung auf aktivierte Erinnerungen: Die feuern nur bei laufender
    // Aufzeichnung, und dann hält bereits `isRideActive` den Loop wach (der
    // RideState-Consumer weckt ihn per requestTick). Eine frühere Fassung prüfte die
    // Einstellungen zusätzlich — damit lief der Loop bei aktivierter Erinnerung den ganzen
    // Tag im Sekundentakt, auch mit dem Gerät im Standby auf dem Schreibtisch.

    private fun requestTick() {
        wakeSignal.trySend(Unit)
    }

    private fun tickOnce() {
        val now = clock.elapsedMillis()
        val settings = cachedSettings
        val rideRecording = isRideActive && !isRidePaused

        // 0) T1: Schnappschüsse der Binder-Threads übernehmen. Ab hier fasst nur noch
        // dieser Thread die Logikobjekte an.
        applySample(powerSample, livePower)
        applySample(smoothed3sSample, smoothed3sPower)
        rideTimeSample?.let { sample ->
            if (sample.alive && sample.value != null) {
                rideTime.onStreamValue(sample.value)
            } else if (!sample.alive) {
                rideTime.onStreamLost()
            }
        }

        // 1) Fortschritt, Off-Route und Re-Anchor
        //
        // Steht bewusst VOR der Leistungsberechnung: Der Schnitt ab Segmentbeginn braucht
        // das Segment dieses Ticks. Eine Sekunde Versatz wäre gerade an der Segmentgrenze
        // der einzige Moment, in dem es zählt.
        val progress = routeProgress.update(
            nav = NavSnapshot(
                navigatingRoute = navigatingRoute,
                routeDistanceMeters = routeTotalDistanceMeters,
                rejoinDistanceMeters = rejoinDistanceMeters,
                distanceToDestinationMeters = distanceToDestinationMeters,
                reversed = routeReversed
            ),
            rideDistanceMeters = currentDistanceMeters,
            preferRoute = settings.distanceBasis == DistanceBasis.ROUTE_DISTANCE
        )
        lastProgressKm = progress.km
        logRouteDiagnostics(now, progress)
        if (progress.endReportRejected != lastEndReportRejected) {
            lastEndReportRejected = progress.endReportRejected
            if (progress.endReportRejected) {
                Timber.w(
                    "Restdistanz %s ohne gefahrene Strecke verworfen (bei %.3f km, Tacho %.0f m) — Tacho-Schätzung",
                    distanceToDestinationMeters?.let { String.format(Locale.GERMANY, "%.0f m", it) } ?: "-",
                    progress.km,
                    currentDistanceMeters
                )
            } else {
                Timber.i("Restdistanz wieder glaubhaft (bei %.3f km)", progress.km)
            }
        }
        if (progress.reanchored || progress.routeChanged) {
            Timber.i(
                "Re-Anchor bei %.3f km (routeChanged=%b)",
                progress.km,
                progress.routeChanged
            )
            // C1/B3: Die Grenz-Hysterese darf den Sprung auf den neuen Routenpunkt nicht
            // blockieren. Ein manuell gewählter Segmentwechsel bleibt dabei bestehen —
            // er zeigt auf ein bestimmtes Segment und verliert nur bei einer wirklich
            // neuen Route seinen Bezug.
            segmentResolver.reanchor()
            if (progress.routeChanged) segmentResolver.clearPin()
        }

        // 2) Segment
        // 3.4: Bei einer rückwärts gefahrenen Route passt der Plan nicht — aus einem
        // Anstieg wird eine Abfahrt. Keine Vorgabe ist dann besser als eine falsche.
        val pacingSuspended = progress.reversed
        val activeSegment = if (pacingSuspended) {
            null
        } else {
            segmentResolver.resolve(progress.km, settings.segments)
        }
        val targetWatts = activeSegment?.targetWatts

        // 3) Leistung mitteln — beides, weil das Rolling-Datenfeld unabhängig von der
        // gewählten Referenz-Metrik immer den vollen Schnitt zeigt.
        //
        // Die Fenster laufen auf einer eigenen Uhr, die in der Pause steht. Nach einer langen
        // Pause beginnen sie neu — siehe WindowClock.
        val windowNow = windowClock.advance(now, isRidePaused)
        if (windowClock.restartWindow) {
            powerBuffer.reset()
            segmentRolling.reset()
            Timber.i(
                "Rolling-Fenster nach Pause von %d s neu gestartet",
                windowClock.lastPauseMillis / 1000L
            )
        }
        val rollingAverage = updateRollingPower(now, windowNow, settings, activeSegment)

        // 4) Anaerobe Reserve
        val wPrimePercent = updateWPrime(now)

        // 5) Broadcasts — A5: NotAvailable statt Einfrieren auf dem letzten Wert.
        broadcastRolling(rollingAverage)
        broadcastTarget(targetWatts)

        // 6) Farbe
        val actualPower = referencePower(settings, now, rollingAverage)
        logSegmentChange(activeSegment, progress, actualPower, settings)
        val candidate = colorMachine.evaluate(
            actualPower = actualPower,
            targetWatts = targetWatts,
            upperToleranceWatts = settings.upperToleranceWatts,
            lowerToleranceWatts = settings.lowerToleranceWatts,
            rideActive = isRideActive,
            ridePaused = isRidePaused
        )
        val color = colorMachine.update(
            candidate,
            now,
            ColorStateMachine.effectiveDebounceSeconds(activeSegment, settings.debounceSeconds)
        )

        // 7) Erinnerungen — nur während echter Aufzeichnung.
        updateReminders(now, rideRecording, progress, settings)
        if (rideRecording) fireWPrimeAlarmIfNeeded(activeSegment, wPrimePercent)

        // 8) Views
        renderTargetView(
            buildViewState(color, activeSegment, actualPower, progress, settings),
            now
        )
        renderWPrimeView(buildWPrimeViewState(wPrimePercent), now)

        // 9) Testmodus — nur Protokoll, liest die Werte dieses Ticks, ändert nichts.
        if (diagnosticsEnabled) {
            writeTraceLine(
                now, windowNow, settings, progress, activeSegment,
                rollingAverage, actualPower, candidate, color, wPrimePercent
            )
        }
    }

    private fun writeTraceLine(
        now: Long,
        windowNow: Long,
        settings: AppSettings,
        progress: ProgressResult,
        segment: PacingSegment?,
        rollingAverage: Double?,
        reference: Double?,
        candidate: TargetStatusColor,
        color: TargetStatusColor,
        wPrimePercent: Double?
    ) {
        val log = traceLog ?: return
        // Das Protokoll darf den Tick nie stören.
        runCatching {
            val ride = when {
                !isRideActive -> 'I'
                isRidePaused -> if (isAutoPaused) 'A' else 'P'
                else -> 'R'
            }
            val trace = TickTrace(
                ride = ride,
                rideTimeSeconds = lastRideTimeSeconds,
                rideTimeSource = rideTime.currentSource.name,
                powerRaw = livePower.latestValue(now),
                power3s = smoothed3sPower.latestValue(now),
                bufferSample = lastBufferSample,
                windowClockMillis = windowNow,
                rolling = rollingAverage,
                rollingCount = powerBuffer.sampleCount,
                segmentRolling = segmentRolling.average,
                windowRestart = windowClock.restartWindow,
                km = progress.km,
                source = progress.source.name,
                settled = progress.settled,
                offRoute = progress.offRoute,
                tachoMeters = currentDistanceMeters,
                distanceToDestination = distanceToDestinationMeters,
                rejoin = rejoinDistanceMeters,
                segmentIndex = segment?.let { s -> settings.segments.indexOfFirst { it.id == s.id } },
                targetWatts = segment?.targetWatts,
                skipOffset = segmentResolver.currentSkipOffset,
                reference = reference,
                candidate = candidate.name,
                color = color.name,
                wPrimeInput = lastWPrimeInputWatts,
                wPrimeDeltaSeconds = lastWPrimeDeltaSeconds,
                wPrimeJoule = wPrime.joule,
                wPrimePercent = wPrimePercent,
                depleting = wPrime.depleting,
                hydrationIndex = hydrationTimer.currentIndex,
                nutritionFired = nutritionScheduler.firedCount
            )
            log.append("T", "Trace", trace.toLine())
        }
    }

    /** Kopfzeile des Testmodus: womit ab jetzt gerechnet wird. Auch von Binder-/Main-Thread. */
    private fun writeTraceHeader(reason: String) {
        val log = traceLog ?: return
        runCatching {
            log.append(
                "H",
                "Trace",
                TickTrace.header(BuildConfig.VERSION_NAME, cachedAthlete, cachedSettings) +
                    " reason=" + reason.replace(' ', '_')
            )
        }
    }

    // ------------------------------------------------------------------
    // Anaerobe Reserve (W′)
    // ------------------------------------------------------------------

    /**
     * Rechnet die Reserve fort und gibt den Stand in Prozent zurück (`null`, solange keine
     * Athletenwerte hinterlegt sind).
     *
     * Eingang ist der 3-s-Wert (Empfehlung der Spezifikation gegen Rauschen); fehlt er,
     * greift der Rohwert. Liegt gar kein Messwert an, friert [WPrimeBalance] ein.
     */
    private fun updateWPrime(now: Long): Double? {
        val athlete = cachedAthlete
        if (!athlete.isConfigured) {
            wPrime.reset()
            lastWPrimeTickMillis = 0L
            lastWPrimeInputWatts = null
            lastWPrimeDeltaSeconds = null
            return null
        }

        // Vorrang hat immer der Messwert — auch in der Pause: Wer in einer manuellen Pause
        // weiterfährt (neutralisierte Strecke, vergessenes Fortsetzen), erholt sich nicht wie
        // im Stand. Nur wenn in der Pause gar kein Wert anliegt (Powermeter schläft), zählt
        // 0 W: Der Fahrer steht und erholt sich. Einfrieren wäre hier, anders als beim
        // Rolling-Schnitt, physiologisch falsch.
        val measured = smoothed3sPower.latestValue(now) ?: livePower.sampleFor(now)
        val watts = measured ?: if (isRidePaused) 0.0 else null
        lastWPrimeInputWatts = watts

        val deltaSeconds = if (lastWPrimeTickMillis == 0L) {
            0.0
        } else {
            (now - lastWPrimeTickMillis) / 1000.0
        }
        lastWPrimeTickMillis = now
        lastWPrimeDeltaSeconds = deltaSeconds

        wPrime.update(
            powerWatts = watts,
            deltaSeconds = deltaSeconds,
            criticalPowerWatts = athlete.criticalPowerWatts.toDouble(),
            capacityJoule = athlete.wPrimeJoule.toDouble(),
            model = athlete.model
        )
        saveWPrimeStateIfDue(now)
        val percent = wPrime.percent
        if (percent != null && percent < 0.0 && isRideActive && !wPrimeNegativeLogged) {
            // Rechnerisch unter 0 heißt: CP oder W′ sind zu niedrig angesetzt.
            wPrimeNegativeLogged = true
            Timber.w(
                "W′ unter 0 (%.0f %%) — CP %d W / W′ %d J vermutlich zu niedrig angesetzt",
                percent,
                athlete.criticalPowerWatts,
                athlete.wPrimeJoule
            )
        }
        return percent
    }

    /** Sichert den Stand regelmäßig, damit er einen Neustart mitten in der Fahrt übersteht. */
    private fun saveWPrimeStateIfDue(now: Long) {
        if (!isRideActive) return
        val joule = wPrime.joule ?: return
        if (lastWPrimeSaveMillis != 0L && now - lastWPrimeSaveMillis < WPRIME_SAVE_INTERVAL_MS) return
        lastWPrimeSaveMillis = now
        settingsManager.saveWPrimeState(
            joule = joule,
            capacity = cachedAthlete.wPrimeJoule.toDouble(),
            atMillis = System.currentTimeMillis()
        )
    }

    /**
     * Holt einen gesicherten Stand zurück, wenn die Extension mitten in einer Fahrt neu
     * gestartet ist. Ohne das stünde die Reserve plötzlich wieder auf 100 %.
     */
    private fun restoreWPrimeState() {
        val athlete = cachedAthlete
        if (!athlete.isConfigured) return
        val snapshot = settingsManager.loadWPrimeState(
            nowMillis = System.currentTimeMillis(),
            maxAgeMillis = WPRIME_STATE_MAX_AGE_MS
        ) ?: return
        if (snapshot.capacityJoule.toInt() != athlete.wPrimeJoule) {
            // Der Stand gehört zu einer anderen Kapazität und ist damit wertlos.
            settingsManager.clearWPrimeState()
            return
        }
        wPrime.restore(snapshot.joule, snapshot.capacityJoule)
        Timber.i(
            "W′-Stand übernommen: %.0f J (%.0f %%)",
            snapshot.joule,
            wPrime.percent ?: 0.0
        )
    }

    private fun fireWPrimeAlarmIfNeeded(segment: PacingSegment?, percent: Double?) {
        val athlete = cachedAthlete
        val floor = wPrimeAlarm.update(segment, percent, athlete.alertsEnabled) ?: return
        Timber.w("W′-Warnung: unter %d %% (Stand %.0f %%)", floor, percent ?: 0.0)
        dispatchAlert(
            AlertFactory.wPrimeLow(
                context = this,
                id = "wprime_${segment?.id}_$floor",
                floorPercent = floor,
                alertSeconds = cachedSettings.nutrition.alertSeconds
            )
        )
        if (athlete.soundEnabled) playPattern(AlertFactory.BEEP_W_PRIME)
    }

    /**
     * Alle 30 s eine Zeile zur Routenposition, solange eine Route aktiv ist.
     *
     * Bewusst auf WARN, weil der Release nur ab dieser Stufe loggt (siehe
     * [PacingApplication]) — sonst wäre nach einer Fahrt nicht nachvollziehbar, was der
     * Karoo gemeldet hat. Offene Frage aus dem Rundkurs-Test: Korrigiert er die Restdistanz
     * nach den ersten Metern, oder bleibt sie am Start-/Zielpunkt kleben?
     */
    /**
     * Protokolliert jeden Segmentwechsel ins Fahrtprotokoll.
     *
     * Zeigt, ob die Grenzen dort liegen, wo der Plan sie vorsieht, und mit welchem
     * Vergleichswert die Farbe im neuen Segment startet.
     */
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

    private fun logRouteDiagnostics(now: Long, progress: ProgressResult) {
        // Auch ohne Route mitschreiben, sobald eine Fahrt läuft: Sonst stünde bei einer
        // Fahrt auf Tour-Distanz nichts im Protokoll — auch nicht die W′-Reserve.
        if (!navigatingRoute && !isRideActive) {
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
            // Gehört in dieselbe Zeile: Beim Auswerten einer Fahrt will man Kilometer und
            // Reserve nebeneinander sehen.
            wPrime.percent?.let { String.format(Locale.GERMANY, "%.0f%%", it) } ?: "-"
        )
    }

    // ------------------------------------------------------------------
    // Trinken & Ernährung
    // ------------------------------------------------------------------

    private fun updateReminders(
        now: Long,
        rideRecording: Boolean,
        progress: ProgressResult,
        settings: AppSettings
    ) {
        // Der Zähler muss auch bei Pause getickt werden, damit er die Pause korrekt
        // aussitzt statt sie beim Fortsetzen nachzuholen.
        val rideTimeSeconds = rideTime.tick(now, rideRecording)
        lastRideTimeSeconds = rideTimeSeconds
        if (!rideRecording) return

        if (hydrationTimer.update(
                rideTimeSeconds,
                settings.hydration.intervalMinutes,
                settings.hydration.enabled
            )
        ) {
            fireHydrationAlert(rideTimeSeconds, settings.hydration)
        }

        // Nutzt denselben Kilometerstand wie das Pacing: bei Off-Route ist er eingefroren,
        // sodass hier nichts ausgelöst wird, und nach einem Re-Anchor greift die
        // Nachhol-Regel von selbst.
        // 3.2: Verlässlich ist der Stand erst, wenn er aus der geltenden Quelle stammt UND
        // — bei Tacho-Distanz — der Distanz-Stream überhaupt schon einen Wert geliefert hat.
        // Vorher steht er nach einem Neustart auf 0 und springt erst im nächsten Tick.
        val reliable = progress.settled &&
            (progress.source != ProgressSource.RIDE || distanceReceived)
        nutritionScheduler.update(
            progress.km,
            settings.nutrition.points,
            settings.nutrition.enabled,
            progressReliable = reliable
        )?.let { trigger -> fireNutritionAlert(trigger, settings.nutrition) }
    }

    private fun fireHydrationAlert(rideTimeSeconds: Long, settings: HydrationSettings) {
        // Bewusst WARN: Erinnerungen sind wenige Zeilen pro Fahrt, aber ohne sie ist im
        // Feld nicht nachvollziehbar, ob und wann eine Meldung kam.
        Timber.w("Trink-Erinnerung nach %d s Fahrzeit", rideTimeSeconds)
        dispatchAlert(
            AlertFactory.drink(
                context = this,
                id = "hydration_$rideTimeSeconds",
                rideMinutes = (rideTimeSeconds / 60L).toInt(),
                alertSeconds = settings.alertSeconds
            )
        )
        if (settings.soundEnabled) playPattern(AlertFactory.BEEP_DRINK)
    }

    private fun fireNutritionAlert(trigger: NutritionTrigger, settings: NutritionSettings) {
        val where = unitFormatter.formatDistance(trigger.point.atKm)
        Timber.w(
            "Verpflegung %s bei %s (%d übersprungen)",
            trigger.point.type,
            where,
            trigger.skippedCount
        )
        dispatchAlert(
            AlertFactory.gel(
                context = this,
                id = "nutrition_${trigger.point.id}",
                type = trigger.point.type,
                where = where,
                skippedCount = trigger.skippedCount,
                alertSeconds = settings.alertSeconds
            )
        )
        if (settings.soundEnabled) playPattern(AlertFactory.beepForGel(trigger.point.type))
    }

    private fun dispatchAlert(alert: InRideAlert) {
        if (!::karooSystem.isInitialized) return
        val ok = runCatching { karooSystem.dispatch(alert) }
            .getOrElse { error ->
                Timber.e(error, "InRideAlert konnte nicht gesendet werden")
                false
            }
        if (!ok) Timber.w("InRideAlert wurde vom System abgelehnt: %s", alert.id)
    }

    private fun playPattern(tones: List<PlayBeepPattern.Tone>) {
        if (!::karooSystem.isInitialized) return
        runCatching { karooSystem.dispatch(PlayBeepPattern(tones)) }
            .onFailure { Timber.w(it, "Signalton konnte nicht gespielt werden") }
    }

    /**
     * @param now echte Zeit — für die Frage, ob der Sensorwert noch frisch ist.
     * @param windowNow Stand der [WindowClock] — Zeitbasis der Fenster, steht in der Pause.
     */
    private fun updateRollingPower(
        now: Long,
        windowNow: Long,
        settings: AppSettings,
        activeSegment: PacingSegment?
    ): Double? {
        if (isRidePaused) {
            // Während der Pause weder aufnehmen noch trimmen: der Schnitt friert ein. Weil die
            // Fenster-Uhr in der Pause steht, läuft er danach auch nahtlos weiter.
            lastBufferSample = null
            return powerBuffer.average
        }
        val window = settings.rollingWindowSeconds
        val live = livePower.sampleFor(now)
        // Höchstens ein Wert je Sekunde: Ein zusätzlicher Tick (Bonus-Action) darf den
        // aktuellen Wert nicht doppelt gewichten.
        val sample = live?.takeIf { now - lastBufferSampleAt >= MIN_SAMPLE_SPACING_MS }
        lastBufferSample = sample
        if (sample != null) {
            powerBuffer.add(sample, windowNow, window)
            lastBufferSampleAt = now
        } else {
            // Kein Signal: nicht 0 W einspeisen (das war der v1-Bug), aber das Fenster
            // weiterlaufen lassen — nach Fensterlänge ohne Sensor gibt es korrekterweise
            // keinen Schnitt mehr.
            powerBuffer.trim(windowNow, window)
        }
        // Derselbe Messwert, aber ab jeder Segmentgrenze neu gemittelt.
        segmentRolling.add(sample, windowNow, window, activeSegment?.id)
        return powerBuffer.average
    }

    private fun referencePower(
        settings: AppSettings,
        now: Long,
        rollingAverage: Double?
    ): Double? = when (settings.referenceMetric) {
        // Erst werten, wenn der Schnitt genug Daten umfasst — beim Fahrtstart, nach einer
        // langen Pause und nach Sensorausfall. Das Rolling-Feld zeigt den Wert trotzdem.
        ReferenceMetric.ROLLING_POWER -> rollingAverage?.takeIf {
            powerBuffer.sampleCount >= minOf(MIN_SAMPLES_FOR_COLOR, settings.rollingWindowSeconds)
        }
        // K3: bei Sensorverlust null statt eines eingefrorenen Altwerts.
        ReferenceMetric.SMOOTHED_3S -> smoothed3sPower.latestValue(now)
        ReferenceMetric.SEGMENT_ROLLING -> segmentRolling.average
    }

    private fun broadcastRolling(average: Double?) {
        // 2.2: Ohne Empfänger nichts bauen. Den Startwert dabei verwerfen statt veralten
        // zu lassen — ein später hinzukommendes Feld bekäme sonst einen alten Wert;
        // startStream weckt ohnehin sofort einen frischen Tick.
        if (activeRollingEmitters.isEmpty()) {
            latestRollingDataPoint = null
            return
        }
        val state = if (average != null) {
            val dp = DataPoint(
                dataTypeId = rollingPowerDataType.dataTypeId,
                // NUR das SINGLE-Feld. Wird zusätzlich POWER mitgeschickt, verwirft Karoo
                // den kompletten Datenpunkt ("Filtering invalid datapoint … noExtraFields=
                // false") — der Wert erreicht dann weder die Anzeige noch die Aufzeichnung.
                // Das Feld zeigte deshalb dauerhaft 0.
                values = mapOf(DataType.Field.SINGLE to average)
            )
            latestRollingDataPoint = dp
            StreamState.Streaming(dp)
        } else {
            latestRollingDataPoint = null
            StreamState.NotAvailable
        }
        broadcast(activeRollingEmitters, state)
    }

    private fun broadcastTarget(targetWatts: Int?) {
        // 2.2: siehe broadcastRolling.
        if (activeTargetStreamEmitters.isEmpty()) {
            latestTargetDataPoint = null
            return
        }
        val state = if (targetWatts != null) {
            val dp = DataPoint(
                dataTypeId = targetPowerDataType.dataTypeId,
                // Siehe broadcastRolling: nur SINGLE, sonst filtert Karoo den Punkt weg.
                values = mapOf(DataType.Field.SINGLE to targetWatts.toDouble())
            )
            latestTargetDataPoint = dp
            StreamState.Streaming(dp)
        } else {
            latestTargetDataPoint = null
            StreamState.NotAvailable
        }
        broadcast(activeTargetStreamEmitters, state)
    }

    private fun <T> broadcast(emitters: Collection<Emitter<T>>, item: T) {
        for (emitter in emitters) {
            runCatching { emitter.onNext(item) }
                .onFailure { Timber.e(it, "Emit fehlgeschlagen") }
        }
    }

    // ------------------------------------------------------------------
    // View
    // ------------------------------------------------------------------

    private fun buildViewState(
        color: TargetStatusColor,
        segment: PacingSegment?,
        actualPower: Double?,
        progress: ProgressResult,
        settings: AppSettings
    ): TargetViewState {
        val background = when (color) {
            TargetStatusColor.GRAY -> COLOR_GRAY
            TargetStatusColor.GREEN -> COLOR_GREEN
            TargetStatusColor.RED -> COLOR_RED
            TargetStatusColor.YELLOW -> COLOR_YELLOW
        }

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

        val skipOffset = segmentResolver.currentSkipOffset
        val skipSuffix = if (skipOffset != 0) {
            " " + getString(
                R.string.field_skip_offset,
                if (skipOffset > 0) "+$skipOffset" else skipOffset.toString()
            )
        } else {
            ""
        }

        if (segment == null) {
            return TargetViewState(
                backgroundColor = background,
                bigText = getString(R.string.field_no_value),
                subText = when {
                    // Die Ist-Zeile ist auch in kleinen Feldern sichtbar, die Infozeile
                    // nicht — deshalb steht der Grund für die fehlende Vorgabe hier.
                    progress.reversed -> getString(R.string.field_route_reversed)
                    isRideActive -> getString(R.string.field_no_segment)
                    else -> getString(R.string.field_ride_inactive)
                },
                infoText = getString(
                    R.string.field_distance_fmt,
                    unitFormatter.formatDistance(progress.km),
                    basisLabel
                )
            )
        }

        val target = segment.targetWatts
        val actual = actualPower?.roundToInt()
        // Im Normalbetrieb bleibt die Zeile leer, damit die Zielzahl so groß wird wie in
        // den nativen Karoo-Feldern. Dass du im Fenster liegst, sagt die Farbe; deine
        // Leistung steht im Leistungsfeld daneben. Nur Ausnahmen bekommen eine Zeile.
        val subText = when {
            isRidePaused -> if (isAutoPaused) {
                getString(R.string.field_auto_paused)
            } else {
                getString(R.string.field_paused)
            }
            // Der Sensor liefert, aber der Rolling-Schnitt ist noch zu kurz zum Werten
            // (MIN_SAMPLES_FOR_COLOR) — das ist kein Signalverlust.
            actual == null &&
                settings.referenceMetric == ReferenceMetric.ROLLING_POWER &&
                livePower.online -> getString(R.string.field_collecting)
            // K2/K3: ohne Sensorsignal explizit sagen, dass nichts anliegt, statt eine
            // 0 als Messwert auszugeben.
            actual == null -> getString(R.string.field_no_sensor)
            else -> ""
        }

        return TargetViewState(
            backgroundColor = background,
            bigText = getString(R.string.field_watts_fmt, target),
            subText = subText,
            infoText = getString(
                R.string.field_segment_fmt,
                unitFormatter.formatRange(segment.startKm, segment.endKm),
                basisLabel
            ) + skipSuffix
        )
    }

    /**
     * Zustand des W′-Feldes: große Prozentzahl, Hintergrund nach Zone.
     *
     * Bewusst schlank gehalten — kJ, Trendpfeil und Hochrechnungen wurden weggelassen. Auf
     * einem halben Karoo-Feld bleibt nach der großen Zahl kaum Platz, und im Fahren zählt
     * die eine Aussage: Wie viel Reserve ist noch da?
     */
    private fun buildWPrimeViewState(percent: Double?): TargetViewState {
        val athlete = cachedAthlete
        if (!athlete.isConfigured) {
            return TargetViewState(
                backgroundColor = COLOR_GRAY,
                bigText = getString(R.string.field_no_value),
                subText = getString(R.string.field_wprime_missing_setup),
                infoText = ""
            )
        }
        if (percent == null) {
            return TargetViewState(
                backgroundColor = COLOR_GRAY,
                bigText = getString(R.string.field_no_value),
                subText = getString(R.string.field_no_sensor),
                infoText = ""
            )
        }

        // Intern darf W′ unter 0 fallen (siehe WPrimeBalance); angezeigt wird 0–100 %.
        val shownPercent = percent.coerceIn(0.0, 100.0)
        val zone = WPrimeZone.of(shownPercent)
        val background = when (zone) {
            WPrimeZone.GREEN -> COLOR_WPRIME_GREEN
            WPrimeZone.YELLOW -> COLOR_WPRIME_YELLOW
            WPrimeZone.RED -> COLOR_WPRIME_RED
            WPrimeZone.CRITICAL -> COLOR_WPRIME_CRITICAL
        }
        val cp = athlete.criticalPowerWatts
        // Wie beim Target-Feld: im Normalbetrieb nichts unter der Zahl. Wie viele Watt über
        // oder unter CP gefahren werden, steht im Leistungsfeld.
        val subText = when {
            isRidePaused -> if (isAutoPaused) {
                getString(R.string.field_auto_paused)
            } else {
                getString(R.string.field_paused)
            }
            // Dieselbe Leistung, mit der W′ gerechnet wurde — sonst meldete das Feld „Kein
            // Signal“, während die Rechnung auf dem Rohwert weiterlief.
            lastWPrimeInputWatts == null -> getString(R.string.field_no_sensor)
            else -> ""
        }
        return TargetViewState(
            backgroundColor = background,
            // Das Prozentzeichen steht in der Kopfzeile — so bleibt die Zahl allein und
            // wird so groß wie im nativen Leistungsfeld.
            bigText = shownPercent.roundToInt().toString(),
            subText = subText,
            // Bewusst NICHT über den UnitFormatter: der rechnet Distanzen in Meilen um,
            // Kilojoule bleiben Kilojoule.
            infoText = getString(R.string.field_wprime_model_fmt, formatKj(athlete.wPrimeJoule), cp)
        )
    }

    /** Kilojoule mit höchstens einer Nachkommastelle, deutsches Komma. */
    private fun formatKj(joule: Int): String =
        String.format(Locale.GERMANY, "%.1f", joule / 1000.0).removeSuffix(",0")

    /** Eigener Diff und eigene Sperre; sonst wie [renderTargetView]. */
    private fun renderWPrimeView(state: TargetViewState, now: Long) {
        if (activeWPrimeViewEmitters.isEmpty()) {
            lastWPrimeViewState = state
            return
        }
        if (!forceWPrimeRender && state == lastWPrimeViewState) return
        if (now - lastWPrimeViewUpdateAt < VIEW_UPDATE_MIN_INTERVAL_MS) return

        lastWPrimeViewState = state
        lastWPrimeViewUpdateAt = now
        forceWPrimeRender = false

        for ((emitter, config) in activeWPrimeViewEmitters) {
            runCatching {
                emitter.updateView(
                    buildRemoteViews(state, config, headerText = getString(R.string.field_header_wprime))
                )
            }.onFailure { Timber.w(it, "updateView (W′) fehlgeschlagen") }
        }
    }

    /**
     * D1: Der größte Akku-Hebel. v1 inflatete den kompletten RemoteViews-Baum sekündlich
     * und marshallte ihn über den Binder — auch wenn sich nichts geändert hatte.
     */
    private fun renderTargetView(state: TargetViewState, now: Long) {
        if (activeTargetViewEmitters.isEmpty()) {
            lastViewState = state
            return
        }
        // Ein frisch angemeldetes Feld wird gezeichnet, auch wenn sich der Zustand nicht
        // geändert hat — siehe [forceViewRender].
        if (!forceViewRender && state == lastViewState) return

        // Zu früh: Das SDK würde das Update verwerfen. Dann lieber im nächsten Tick erneut
        // versuchen, statt den Zustand als gezeichnet zu verbuchen — genau daran blieb das
        // Feld sonst hängen.
        if (now - lastViewUpdateAt < VIEW_UPDATE_MIN_INTERVAL_MS) return

        lastViewState = state
        lastViewUpdateAt = now
        forceViewRender = false

        for ((emitter, config) in activeTargetViewEmitters) {
            runCatching { emitter.updateView(buildRemoteViews(state, config)) }
                .onFailure { Timber.w(it, "updateView fehlgeschlagen") }
        }
    }

    /**
     * Baut die Ansicht passend zur tatsächlichen Feldgröße.
     *
     * Der Tap auf die Einstellungen hängt **nur an der Kopfzeile**, nicht am Container:
     * Ein Tap-Handler über das ganze Feld verschluckt den langen Druck, mit dem sich jedes
     * Karoo-Datenfeld austauschen lässt. So bleibt beides möglich — oben antippen öffnet
     * die App, überall sonst wechselt ein langer Druck das Feld.
     */
    /**
     * Wichtig für jede künftige Optimierung: Schriftgrößen, Sichtbarkeiten und der
     * Tap-Handler müssen in **jedem** Update mitgeschickt werden. Am Gerät gemessen: Karoo
     * baut die RemoteViews bei jedem `updateView` komplett aus dem XML neu auf. Wird eine
     * Größe nur einmalig gesetzt, springt sie beim nächsten Update auf den XML-Rückfall —
     * die Zielwatt sind dann wieder unten abgeschnitten und die Ist-Zeile fällt aus dem
     * Feld. (Ein externes Review hatte genau diese „Optimierung“ vorgeschlagen.)
     */
    private fun buildRemoteViews(
        state: TargetViewState,
        config: ViewConfig?,
        clickable: Boolean = true,
        /** Kopfzeile; dasselbe Layout trägt Zielwatt und W′-Reserve. */
        headerText: String = getString(R.string.field_header_target)
    ): RemoteViews {
        val size = TargetViewLayout.forSize(
            widthPx = config?.viewSize?.first ?: 0,
            heightPx = config?.viewSize?.second ?: 0,
            // Der Innenabstand der Kopfzeile steht im Layout in dp; die Rechnung braucht
            // ihn in Pixeln und damit die Dichte des konkreten Geräts.
            density = resources.displayMetrics.density,
            // Zeilen nur einplanen, wenn sie auch Inhalt haben — sonst bliebe die Zahl
            // dauerhaft klein, nur damit im Ausnahmefall Platz wäre.
            wantsSub = state.subText.isNotEmpty(),
            wantsInfo = state.infoText.isNotEmpty(),
            primaryChars = state.bigText.length
        )
        return RemoteViews(packageName, R.layout.view_target_power).apply {
            setInt(R.id.container_target_power, "setBackgroundColor", state.backgroundColor)

            setTextViewText(R.id.tv_header, headerText)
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

    inner class RollingPowerDataType : DataTypeImpl(
        extension = EXTENSION_ID,
        typeId = ROLLING_POWER_TYPE_ID
    ) {
        override fun startStream(emitter: Emitter<StreamState>) {
            activeRollingEmitters.add(emitter)
            emitter.setCancellable { activeRollingEmitters.remove(emitter) }
            emitter.onNext(
                latestRollingDataPoint?.let { StreamState.Streaming(it) }
                    // T5: NotAvailable statt Searching — "Searching" hiesse, wir suchen
                    // einen Sensor; tatsaechlich liegt nur noch kein berechneter Wert vor.
                    // Ob Karoo dadurch "--" statt "0" zeigt, ist im Fahrtest zu pruefen.
                    ?: StreamState.NotAvailable
            )
            requestTick()
        }

        override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
            // Numerische Darstellung im nativen Power-Format (Font, Einheit, Layout).
            emitter.onNext(UpdateNumericConfig(DataType.Type.POWER))
        }
    }

    inner class TargetPowerDataType : DataTypeImpl(
        extension = EXTENSION_ID,
        typeId = TARGET_POWER_TYPE_ID
    ) {
        override fun startStream(emitter: Emitter<StreamState>) {
            activeTargetStreamEmitters.add(emitter)
            emitter.setCancellable { activeTargetStreamEmitters.remove(emitter) }
            emitter.onNext(
                latestTargetDataPoint?.let { StreamState.Streaming(it) }
                    // T5: NotAvailable statt Searching — "Searching" hiesse, wir suchen
                    // einen Sensor; tatsaechlich liegt nur noch kein berechneter Wert vor.
                    // Ob Karoo dadurch "--" statt "0" zeigt, ist im Fahrtest zu pruefen.
                    ?: StreamState.NotAvailable
            )
            requestTick()
        }

        override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
            Timber.w(
                "TargetView: viewSize=%s gridSize=%s textSize=%d preview=%b",
                config.viewSize,
                config.gridSize,
                config.textSize,
                config.preview
            )

            // Eigener Header: `viewSize` meldet die Feldgröße inklusive des Karoo-Headers,
            // ohne preiszugeben, wie viel davon er belegt. Nur mit eigenem Header lässt
            // sich die Höhe verlässlich aufteilen.
            emitter.onNext(UpdateGraphicConfig(showHeader = false))

            if (config.preview) {
                // D5: Im Datenfeld-Picker nur ein statisches Beispiel rendern. v1 hängte
                // den Preview-Emitter ins Live-Set und fütterte ihn mit 1 Hz.
                runCatching {
                    // In der Vorschau kein Tap-Ziel — die Kachel im Feld-Picker soll keine
                    // Activity starten.
                    emitter.updateView(buildRemoteViews(previewState(), config, clickable = false))
                }.onFailure { Timber.w(it, "Preview-Render fehlgeschlagen") }
                return
            }

            activeTargetViewEmitters[emitter] = config
            emitter.setCancellable { activeTargetViewEmitters.remove(emitter) }

            // Neu hinzugekommener Emitter bekommt sofort den aktuellen Stand, damit der
            // Render-Diff ihn nicht bis zur nächsten echten Änderung leer lässt.
            val current = lastViewState ?: initialState()
            runCatching { emitter.updateView(buildRemoteViews(current, config)) }
                .onFailure { Timber.w(it, "Initiales Render fehlgeschlagen") }
            // Dieses Update zählt für die 900-ms-Sperre des SDK; der Tick muss sie kennen.
            lastViewUpdateAt = clock.elapsedMillis()
            // Beides VOR requestTick, damit der geweckte Tick es sieht.
            forceViewRender = true
            requestTick()
        }

        private fun previewState(): TargetViewState = TargetViewState(
            backgroundColor = COLOR_GREEN,
            bigText = getString(R.string.field_watts_fmt, 220),
            // Wie im Fahrbetrieb: keine Zeile unter der Zahl.
            subText = "",
            infoText = getString(
                R.string.field_segment_fmt,
                unitFormatter.formatRange(10.0, 25.0),
                getString(R.string.basis_route)
            )
        )

        private fun initialState(): TargetViewState = TargetViewState(
            backgroundColor = COLOR_GRAY,
            bigText = getString(R.string.field_no_value),
            subText = getString(R.string.field_waiting),
            infoText = ""
        )
    }

    /**
     * Das W′-Feld: große Prozentzahl, Hintergrund nach Zone.
     *
     * Bewusst **nur** grafisch. Eine numerische Variante gab es kurzzeitig für die
     * Aufzeichnung — sie bringt nichts, weil Karoo die Werte einer Extension ohnehin nicht
     * in die FIT-Datei schreibt (am Gerät geprüft), und sie verdoppelte nur den Eintrag im
     * Feld-Picker.
     */
    inner class WPrimeDataType : DataTypeImpl(
        extension = EXTENSION_ID,
        typeId = WPRIME_TYPE_ID
    ) {
        override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
            Timber.i(
                "WPrimeView: viewSize=%s gridSize=%s preview=%b",
                config.viewSize,
                config.gridSize,
                config.preview
            )
            // Eigener Header wie beim Target-Feld, siehe dort.
            emitter.onNext(UpdateGraphicConfig(showHeader = false))

            if (config.preview) {
                runCatching {
                    emitter.updateView(
                        buildRemoteViews(
                            previewState(),
                            config,
                            clickable = false,
                            headerText = getString(R.string.field_header_wprime)
                        )
                    )
                }.onFailure { Timber.w(it, "Preview-Render (W′) fehlgeschlagen") }
                return
            }

            activeWPrimeViewEmitters[emitter] = config
            emitter.setCancellable { activeWPrimeViewEmitters.remove(emitter) }

            val current = lastWPrimeViewState ?: initialState()
            runCatching {
                emitter.updateView(
                    buildRemoteViews(
                        current,
                        config,
                        headerText = getString(R.string.field_header_wprime)
                    )
                )
            }.onFailure { Timber.w(it, "Initiales Render (W′) fehlgeschlagen") }
            // Siehe TargetPowerDataType: Das SDK verwirft Updates unter 900 ms Abstand.
            lastWPrimeViewUpdateAt = clock.elapsedMillis()
            forceWPrimeRender = true
            requestTick()
        }

        private fun previewState(): TargetViewState = TargetViewState(
            backgroundColor = COLOR_WPRIME_GREEN,
            bigText = "78",
            subText = "",
            infoText = getString(R.string.field_wprime_model_fmt, "18,5", 295)
        )

        private fun initialState(): TargetViewState = TargetViewState(
            backgroundColor = COLOR_GRAY,
            bigText = getString(R.string.field_no_value),
            subText = getString(R.string.field_waiting),
            infoText = ""
        )
    }
}
