package com.bodytone.emulator.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.bodytone.emulator.data.ApiException
import com.bodytone.emulator.data.BodytoneApi
import com.bodytone.emulator.data.CompanyDto
import com.bodytone.emulator.data.DeviceModelDto
import com.bodytone.emulator.data.DeviceTypeDto
import com.bodytone.emulator.data.EmuLog
import com.bodytone.emulator.data.HeartbeatRequest
import com.bodytone.emulator.data.Prefs
import com.bodytone.emulator.data.RegisterDeviceRequest
import com.bodytone.emulator.data.WorkoutRequest
import com.bodytone.emulator.ftms.FtmsEncoder
import com.bodytone.emulator.ftms.FtmsMachineController
import com.bodytone.emulator.ftms.FtmsMachineSnapshot
import com.bodytone.emulator.ftms.FtmsServer
import com.bodytone.emulator.ftms.FtmsWorkoutState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

class EmulatorEngine(private val context: Context) {

    val prefs = Prefs(context)
    val api = BodytoneApi(prefs)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val random = Random(System.nanoTime())
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<EmulatorState> = _state

    private var ftmsServer: FtmsServer? = null
    private var qrJob: Job? = null
    private var heartbeatJob: Job? = null
    private var pendingStopJob: Job? = null
    private var workoutStart: LocalDateTime? = null
    private val accumulators = mutableMapOf<Metric, Accumulator>()
    private var sim = SimState()

    init {
        scope.launch { tickLoop() }
        if (prefs.integrationToken != null) startHeartbeat()
    }

    private fun initialState() = EmulatorState(
        adminLogged = prefs.adminLogged,
        deviceId = prefs.deviceId,
        typeName = prefs.typeName,
        modelName = prefs.modelName,
        centreName = prefs.centreName,
        kind = prefs.machineKind?.let { runCatching { MachineKind.valueOf(it) }.getOrNull() } ?: MachineKind.guess(prefs.typeName),
        user = prefs.userToken?.let { UserState(prefs.userName, prefs.userEmail) }
    )

    fun adminLogin(user: String, password: String): Boolean {
        val ok = user.trim().equals(com.bodytone.emulator.BuildConfig.ADMIN_USER, true) &&
            password == com.bodytone.emulator.BuildConfig.ADMIN_PASSWORD
        if (ok) {
            prefs.adminLogged = true
            _state.update { it.copy(adminLogged = true) }
            EmuLog.i("Administrador identificado")
        }
        return ok
    }

    fun adminLogout() {
        prefs.adminLogged = false
        _state.update { it.copy(adminLogged = false) }
    }

    suspend fun loadDeviceOptions(): List<DeviceTypeDto> = api.deviceOptions()

    suspend fun checkCompany(code: String): CompanyDto = api.company(code.trim())

    suspend fun register(type: DeviceTypeDto, model: DeviceModelDto, installationCode: String) {
        val code = installationCode.trim()
        val company = api.company(code)
        val centre = normalize(company.name) ?: code
        val modelPart = model.name.trim().ifEmpty { Build.MODEL }
        val deviceId = "${centre}_${modelPart}_${System.currentTimeMillis()}"
        prefs.clearRegistration()
        val token = api.registerDevice(
            RegisterDeviceRequest(
                deviceId = deviceId,
                androidVersion = Build.VERSION.RELEASE,
                model = Build.MODEL,
                cpu = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                compilationNumber = Build.FINGERPRINT,
                machineType = type.id.toString(),
                machineModel = model.id.toString(),
                companyInstallationCode = code
            )
        )
        val kind = MachineKind.guess(type.name)
        prefs.deviceId = deviceId
        prefs.integrationToken = token
        prefs.typeName = type.name
        prefs.modelName = model.name
        prefs.centreName = company.name
        prefs.centreCode = code
        prefs.machineKind = kind.name
        _state.update {
            it.copy(deviceId = deviceId, typeName = type.name, modelName = model.name, centreName = company.name, kind = kind, user = null)
        }
        EmuLog.i("Máquina registrada en ${company.name} como $deviceId (${type.name} / ${model.name})")
        startHeartbeat()
    }

    fun unregisterLocal() {
        stopWorkout("baja local", upload = false)
        setFtmsEnabled(false)
        cancelQr()
        heartbeatJob?.cancel()
        prefs.clearRegistration()
        _state.update { it.copy(deviceId = null, typeName = null, modelName = null, centreName = null, user = null, lastHeartbeat = null) }
        EmuLog.i("Registro local borrado")
    }

    suspend fun testConnection(): String = api.company()

    fun setKind(kind: MachineKind) {
        if (_state.value.kind == kind) return
        if (_state.value.phase != WorkoutPhase.IDLE) stopWorkout("cambio de tipo de máquina")
        prefs.machineKind = kind.name
        _state.update { it.copy(kind = kind, live = MachineValues()) }
        sim = SimState()
        EmuLog.i("Tipo de máquina: ${kind.label}")
        if (_state.value.ftmsEnabled) {
            if (kind.ftmsType == null) {
                EmuLog.w("MyBodytone no conecta por FTMS con el climber; se apaga el FTMS")
                setFtmsEnabled(false)
            } else {
                applyBluetoothName()
                ftmsServer?.update(snapshot())
                ftmsServer?.restartAdvertising()
            }
        }
    }

    fun setMode(mode: DataMode) {
        _state.update { it.copy(mode = mode) }
        EmuLog.i("Modo de datos: ${mode.label}")
    }

    fun updateManual(transform: (ManualValues) -> ManualValues) {
        _state.update { it.copy(manual = sanitize(transform(it.manual))) }
    }

    private fun sanitize(values: ManualValues) = values.copy(
        speedKmh = values.speedKmh.coerceIn(0.0, 25.0),
        inclinePercent = values.inclinePercent.coerceIn(-3.0, 15.0),
        resistance = values.resistance.coerceIn(1, 32),
        cadence = values.cadence.coerceIn(0, 200),
        powerWatts = values.powerWatts.coerceIn(0, 2000),
        heartRate = values.heartRate.coerceIn(0, 230)
    )

    fun startOrResume(source: String = "pantalla") {
        pendingStopJob?.cancel()
        when (_state.value.phase) {
            WorkoutPhase.RUNNING -> return
            WorkoutPhase.PAUSED -> {
                _state.update { it.copy(phase = WorkoutPhase.RUNNING) }
                EmuLog.i("Entreno reanudado ($source)")
            }
            WorkoutPhase.IDLE -> {
                workoutStart = LocalDateTime.now()
                accumulators.clear()
                sim = sim.copy(changeIn = 0)
                _state.update { it.copy(phase = WorkoutPhase.RUNNING, elapsedSeconds = 0, distanceMeters = 0.0, calories = 0.0, lastSummary = null) }
                EmuLog.i("Entreno iniciado ($source)")
            }
        }
        syncService()
    }

    fun pause(source: String = "pantalla") {
        if (_state.value.phase != WorkoutPhase.RUNNING) return
        _state.update { it.copy(phase = WorkoutPhase.PAUSED) }
        EmuLog.i("Entreno en pausa ($source)")
    }

    fun stopWorkout(source: String = "pantalla", upload: Boolean = true) {
        pendingStopJob?.cancel()
        val current = _state.value
        if (current.phase == WorkoutPhase.IDLE) return
        val start = workoutStart ?: LocalDateTime.now()
        val finish = LocalDateTime.now()
        val request = buildWorkout(current, start, finish)
        _state.update { it.copy(phase = WorkoutPhase.IDLE, live = MachineValues()) }
        EmuLog.i("Entreno terminado ($source): ${current.elapsedSeconds} s, ${current.distanceMeters.roundToInt()} m, ${current.calories.roundToInt()} kcal")
        val base = WorkoutSummary(
            kind = current.kind,
            startedAt = start.format(BodytoneApi.DATE_TIME),
            durationSeconds = current.elapsedSeconds,
            distanceMeters = current.distanceMeters,
            calories = current.calories,
            uploaded = false,
            message = ""
        )
        when {
            !upload -> _state.update { it.copy(lastSummary = base.copy(message = "No se sube")) }
            prefs.userToken == null -> _state.update { it.copy(lastSummary = base.copy(message = "Sin usuario identificado: el entreno no se sube a MyBodytone")) }
            else -> {
                _state.update { it.copy(lastSummary = base.copy(message = "Subiendo a MyBodytone…")) }
                scope.launch {
                    val result = runCatching { api.postWorkout(request) }
                    result.onSuccess { body ->
                        EmuLog.i("Entreno subido: ${body.take(200)}")
                        _state.update { it.copy(lastSummary = base.copy(uploaded = true, message = "Subido a MyBodytone")) }
                    }.onFailure { error ->
                        EmuLog.e("No se pudo subir el entreno", error)
                        if (error is ApiException && error.code == 401) logoutUser()
                        _state.update { it.copy(lastSummary = base.copy(message = "Error al subir: ${error.message}")) }
                    }
                }
            }
        }
        syncService()
    }

    private fun buildWorkout(current: EmulatorState, start: LocalDateTime, finish: LocalDateTime): WorkoutRequest {
        val kind = current.kind
        fun avg(metric: Metric) = accumulators[metric]?.average()
        return WorkoutRequest(
            type = kind.workoutType,
            startTime = start.format(BodytoneApi.DATE_TIME),
            finishTime = finish.format(BodytoneApi.DATE_TIME),
            distance = current.distanceMeters.toFloat(),
            calories = current.calories.toFloat(),
            avgHr = avg(Metric.HEART_RATE),
            avgPower = avg(Metric.POWER),
            avgSpeed = if (kind == MachineKind.CLIMBER) null else avg(Metric.SPEED),
            avgCadence = if (kind.usesCadence) avg(Metric.CADENCE) else null,
            avgResistance = if (kind.usesResistance) avg(Metric.RESISTANCE) else null,
            avgInclination = if (kind.usesIncline) avg(Metric.INCLINE) else null
        )
    }

    fun requestQrLogin() {
        qrJob?.cancel()
        qrJob = scope.launch {
            val deadline = System.currentTimeMillis() + QR_SESSION_MS
            while (isActive && System.currentTimeMillis() < deadline) {
                val qr = runCatching { api.requestQr() }.getOrElse { error ->
                    EmuLog.e("No se pudo pedir el QR", error)
                    _state.update { it.copy(qr = null, qrStatus = "Error pidiendo el QR: ${error.message}") }
                    return@launch
                }
                _state.update { it.copy(qr = QrState(qr.qr, qr.qrData, System.currentTimeMillis()), qrStatus = "Escanea el QR con MyBodytone") }
                EmuLog.i("QR de login: ${qr.qrData}")
                while (isActive) {
                    delay(QR_POLL_MS)
                    val result = runCatching { api.checkQr(qr.qr) }
                    val user = result.getOrNull()
                    if (user != null) {
                        prefs.userToken = user.token
                        prefs.userName = user.name
                        prefs.userEmail = user.email
                        prefs.userId = user.id
                        _state.update { it.copy(user = UserState(user.name, user.email), qr = null, qrStatus = null) }
                        EmuLog.i("Usuario identificado: ${user.name ?: user.email ?: user.id}")
                        return@launch
                    }
                    val error = result.exceptionOrNull()
                    if (error is ApiException && error.code == 405) continue
                    if (error is ApiException && (error.code == 404 || error.code == 409)) {
                        EmuLog.i("QR caducado, se pide otro")
                        break
                    }
                    EmuLog.e("Error comprobando el QR", error)
                    _state.update { it.copy(qrStatus = "Error comprobando el QR: ${error?.message}") }
                    delay(QR_ERROR_BACKOFF_MS)
                }
            }
            _state.update { it.copy(qr = null, qrStatus = "Se dejó de esperar el QR") }
        }
    }

    fun cancelQr() {
        qrJob?.cancel()
        _state.update { it.copy(qr = null, qrStatus = null) }
    }

    fun logoutUser() {
        prefs.clearUser()
        _state.update { it.copy(user = null) }
        EmuLog.i("Sesión de usuario cerrada")
    }

    fun hasBluetoothPermissions(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
                .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun ftmsProblem(message: String) {
        EmuLog.w(message)
        _state.update { it.copy(ftmsMessage = message) }
    }

    fun setRenameBluetooth(enabled: Boolean) {
        _state.update { it.copy(renameBluetooth = enabled) }
        if (_state.value.ftmsEnabled) {
            if (enabled) applyBluetoothName() else restoreBluetoothName()
            ftmsServer?.restartAdvertising()
        }
    }

    fun setFtmsEnabled(enabled: Boolean) {
        if (enabled == _state.value.ftmsEnabled && (enabled == (ftmsServer != null))) return
        if (enabled) {
            if (_state.value.kind.ftmsType == null) {
                ftmsProblem("MyBodytone no conecta por FTMS con el climber")
                return
            }
            if (!hasBluetoothPermissions()) {
                ftmsProblem("Falta el permiso de Dispositivos cercanos. Si no te lo pide, actívalo en Ajustes > Aplicaciones > Bodytone Emulator > Permisos")
                return
            }
            val adapter = bluetoothAdapter()
            if (adapter == null || !adapter.isEnabled) {
                ftmsProblem("Enciende el Bluetooth del móvil para anunciar FTMS")
                return
            }
            _state.update { it.copy(ftmsMessage = null) }
            applyBluetoothName()
            val server = FtmsServer(context, ftmsController) { connected ->
                _state.update { it.copy(ftmsClientConnected = connected) }
                EmuLog.i(if (connected) "Cliente FTMS conectado" else "Cliente FTMS desconectado")
            }
            ftmsServer = server
            _state.update { it.copy(ftmsEnabled = true) }
            server.update(snapshot())
        } else {
            ftmsServer?.release()
            ftmsServer = null
            restoreBluetoothName()
            _state.update { it.copy(ftmsEnabled = false, ftmsClientConnected = false, advertisedName = null) }
        }
        syncService()
    }

    @SuppressLint("MissingPermission")
    private fun applyBluetoothName() {
        val adapter = bluetoothAdapter() ?: return
        if (!_state.value.renameBluetooth) {
            _state.update { it.copy(advertisedName = runCatching { adapter.name }.getOrNull()) }
            return
        }
        if (prefs.originalBluetoothName == null) prefs.originalBluetoothName = runCatching { adapter.name }.getOrNull()
        val suffix = "%04X".format(abs((prefs.deviceId ?: Build.MODEL).hashCode()) and 0xFFFF)
        val name = "${_state.value.kind.namePrefix}_$suffix"
        val ok = runCatching { adapter.setName(name) }.getOrDefault(false)
        if (!ok) EmuLog.w("No se pudo cambiar el nombre Bluetooth del móvil")
        _state.update { it.copy(advertisedName = if (ok) name else runCatching { adapter.name }.getOrNull()) }
        EmuLog.i("Nombre Bluetooth: $name")
    }

    @SuppressLint("MissingPermission")
    private fun restoreBluetoothName() {
        val original = prefs.originalBluetoothName ?: return
        val adapter = bluetoothAdapter() ?: return
        if (runCatching { adapter.setName(original) }.getOrDefault(false)) {
            prefs.originalBluetoothName = null
            EmuLog.i("Nombre Bluetooth restaurado: $original")
        }
    }

    private fun bluetoothAdapter() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && prefs.integrationToken != null) {
                val request = HeartbeatRequest(
                    devicePowerOn = System.currentTimeMillis() - SystemClock.elapsedRealtime(),
                    now = System.currentTimeMillis()
                )
                val result = runCatching { api.heartbeat(request) }
                val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                result.onSuccess { body ->
                    _state.update { it.copy(lastHeartbeat = "$time OK") }
                    if (body.isNotBlank()) EmuLog.i("Heartbeat: ${body.take(200)}")
                }.onFailure { error ->
                    _state.update { it.copy(lastHeartbeat = "$time ${error.message}") }
                    EmuLog.e("Heartbeat falló", error)
                }
                delay(HEARTBEAT_MS)
            }
        }
    }

    private suspend fun tickLoop() {
        while (true) {
            delay(TICK_MS)
            tick()
        }
    }

    private fun tick() {
        val current = _state.value
        val values = when (current.phase) {
            WorkoutPhase.IDLE -> MachineValues()
            WorkoutPhase.PAUSED -> MachineValues(heartRate = pausedHeartRate(current))
            WorkoutPhase.RUNNING -> if (current.mode == DataMode.MANUAL) manualValues(current) else simulatedValues(current.kind)
        }
        if (current.phase == WorkoutPhase.RUNNING) {
            accumulate(current.kind, values)
            _state.update {
                it.copy(
                    live = values,
                    elapsedSeconds = it.elapsedSeconds + 1,
                    distanceMeters = it.distanceMeters + values.speedKmh / 3.6,
                    calories = it.calories + values.powerWatts / CALORIE_FACTOR
                )
            }
        } else {
            _state.update { it.copy(live = values) }
        }
        ftmsServer?.update(snapshot())
    }

    private fun pausedHeartRate(current: EmulatorState): Int =
        if (current.mode == DataMode.MANUAL) current.manual.heartRate else {
            sim = sim.copy(heartRate = max(0.0, sim.heartRate - 0.6))
            sim.heartRate.roundToInt()
        }

    private fun manualValues(current: EmulatorState): MachineValues {
        val m = current.manual
        return when (current.kind) {
            MachineKind.TREADMILL -> MachineValues(speedKmh = m.speedKmh, inclinePercent = m.inclinePercent, powerWatts = m.powerWatts, heartRate = m.heartRate)
            MachineKind.BIKE -> MachineValues(speedKmh = m.cadence * BIKE_SPEED_PER_RPM, resistance = m.resistance, cadence = m.cadence, powerWatts = m.powerWatts, heartRate = m.heartRate)
            MachineKind.ELLIPTICAL -> MachineValues(speedKmh = m.cadence * ELLIPTICAL_SPEED_PER_RPM, resistance = m.resistance, cadence = m.cadence, powerWatts = m.powerWatts, heartRate = m.heartRate)
            MachineKind.CLIMBER -> MachineValues(resistance = m.resistance, cadence = m.cadence, powerWatts = m.powerWatts, heartRate = m.heartRate)
        }
    }

    private fun simulatedValues(kind: MachineKind): MachineValues {
        var s = sim
        if (s.changeIn <= 0) {
            s = s.copy(
                speedTarget = s.ftmsSpeed ?: random.nextDouble(6.0, 12.0),
                inclineTarget = s.ftmsIncline ?: random.nextInt(0, 7).toDouble(),
                resistanceTarget = s.ftmsResistance ?: random.nextInt(4, 15),
                cadenceTarget = random.nextDouble(65.0, 92.0),
                changeIn = random.nextInt(15, 45)
            )
        }
        val speed = (s.speed + (s.speedTarget - s.speed) * 0.15 + random.nextDouble(-0.05, 0.05)).coerceIn(0.5, 20.0)
        val incline = s.incline + (s.inclineTarget - s.incline) * 0.2
        val resistance = when {
            s.resistance < s.resistanceTarget -> s.resistance + 1
            s.resistance > s.resistanceTarget -> s.resistance - 1
            else -> s.resistance
        }
        val cadence = (s.cadence + (s.cadenceTarget - s.cadence) * 0.12 + random.nextDouble(-1.5, 1.5)).coerceIn(30.0, 130.0)
        val power = when (kind) {
            MachineKind.TREADMILL -> 50 + speed * 10 + max(0.0, incline) * speed
            MachineKind.BIKE -> cadence * (0.9 + resistance * 0.32) * 0.6
            MachineKind.ELLIPTICAL -> cadence * (0.9 + resistance * 0.3) * 0.55
            MachineKind.CLIMBER -> cadence * (1.0 + resistance * 0.25) * 0.8
        } + random.nextDouble(-4.0, 4.0)
        val hrTarget = 70 + power * 0.35
        val heartRate = (if (s.heartRate < 60) 75.0 else s.heartRate) + (hrTarget - s.heartRate) * 0.03 + random.nextDouble(-0.4, 0.4)
        sim = s.copy(speed = speed, incline = incline, resistance = resistance, cadence = cadence, heartRate = heartRate, changeIn = s.changeIn - 1)
        val roundedIncline = (incline * 2).roundToInt() / 2.0
        return when (kind) {
            MachineKind.TREADMILL -> MachineValues(speedKmh = round1(speed), inclinePercent = roundedIncline, powerWatts = power.roundToInt(), heartRate = heartRate.roundToInt())
            MachineKind.BIKE -> MachineValues(speedKmh = round1(cadence * BIKE_SPEED_PER_RPM), resistance = resistance, cadence = cadence.roundToInt(), powerWatts = power.roundToInt(), heartRate = heartRate.roundToInt())
            MachineKind.ELLIPTICAL -> MachineValues(speedKmh = round1(cadence * ELLIPTICAL_SPEED_PER_RPM), resistance = resistance, cadence = cadence.roundToInt(), powerWatts = power.roundToInt(), heartRate = heartRate.roundToInt())
            MachineKind.CLIMBER -> MachineValues(resistance = resistance, cadence = cadence.roundToInt(), powerWatts = power.roundToInt(), heartRate = heartRate.roundToInt())
        }
    }

    private fun round1(value: Double) = (value * 10).roundToInt() / 10.0

    private fun accumulate(kind: MachineKind, values: MachineValues) {
        fun add(metric: Metric, value: Double) = accumulators.getOrPut(metric) { Accumulator() }.add(value)
        if (kind != MachineKind.CLIMBER) add(Metric.SPEED, values.speedKmh)
        if (kind.usesIncline) add(Metric.INCLINE, values.inclinePercent)
        if (kind.usesResistance) add(Metric.RESISTANCE, values.resistance.toDouble())
        if (kind.usesCadence) add(Metric.CADENCE, values.cadence.toDouble())
        add(Metric.POWER, values.powerWatts.toDouble())
        if (values.heartRate > 0) add(Metric.HEART_RATE, values.heartRate.toDouble())
    }

    private fun snapshot(): FtmsMachineSnapshot {
        val current = _state.value
        val live = current.live
        return FtmsMachineSnapshot(
            type = current.kind.ftmsType ?: com.bodytone.emulator.ftms.FtmsMachineType.INDOOR_BIKE,
            state = when (current.phase) {
                WorkoutPhase.IDLE -> FtmsWorkoutState.IDLE
                WorkoutPhase.RUNNING -> FtmsWorkoutState.RUNNING
                WorkoutPhase.PAUSED -> FtmsWorkoutState.PAUSED
            },
            speedHundredthKmh = (live.speedKmh * 100).roundToInt(),
            distanceMeters = current.distanceMeters.roundToInt(),
            inclineTenthPercent = (live.inclinePercent * 10).roundToInt(),
            resistanceLevel = live.resistance,
            powerWatts = live.powerWatts,
            cadenceRpm = live.cadence,
            heartRate = live.heartRate,
            calories = current.calories.roundToInt(),
            elapsedSeconds = current.elapsedSeconds
        )
    }

    private fun setTarget(transformManual: (ManualValues) -> ManualValues, transformSim: (SimState) -> SimState) {
        if (_state.value.mode == DataMode.MANUAL) updateManual(transformManual) else sim = transformSim(sim).copy(changeIn = 0)
    }

    private val ftmsController = object : FtmsMachineController {
        override fun onStartOrResume(clientCheckedStatus: Boolean): Int {
            startOrResume("cliente FTMS")
            return FtmsEncoder.RESULT_SUCCESS
        }

        override fun onStop(): Int {
            pendingStopJob?.cancel()
            pendingStopJob = scope.launch {
                delay(FTMS_STOP_DEBOUNCE_MS)
                stopWorkout("cliente FTMS")
            }
            return FtmsEncoder.RESULT_SUCCESS
        }

        override fun onPause(): Int {
            pause("cliente FTMS")
            return FtmsEncoder.RESULT_SUCCESS
        }

        override fun onReset(): Int = FtmsEncoder.RESULT_SUCCESS

        override fun onTargetSpeed(hundredthKmh: Int): Int {
            if (!_state.value.kind.usesSpeed) return FtmsEncoder.RESULT_NOT_SUPPORTED
            val kmh = hundredthKmh / 100.0
            EmuLog.i("FTMS pide velocidad $kmh km/h")
            setTarget({ it.copy(speedKmh = kmh) }, { it.copy(ftmsSpeed = kmh) })
            return FtmsEncoder.RESULT_SUCCESS
        }

        override fun onTargetInclination(tenthPercent: Int): Int {
            if (!_state.value.kind.usesIncline) return FtmsEncoder.RESULT_NOT_SUPPORTED
            val percent = tenthPercent / 10.0
            EmuLog.i("FTMS pide inclinación $percent %")
            setTarget({ it.copy(inclinePercent = percent) }, { it.copy(ftmsIncline = percent) })
            return FtmsEncoder.RESULT_SUCCESS
        }

        override fun onTargetResistance(tenthLevel: Int): Int {
            if (!_state.value.kind.usesResistance) return FtmsEncoder.RESULT_NOT_SUPPORTED
            val level = (tenthLevel / 10.0).roundToInt().coerceIn(1, 32)
            EmuLog.i("FTMS pide resistencia $level")
            setTarget({ it.copy(resistance = level) }, { it.copy(ftmsResistance = level) })
            return FtmsEncoder.RESULT_SUCCESS
        }

        override fun onIndoorBikeSimulation(gradeHundredthPercent: Int): Int {
            if (!_state.value.kind.usesResistance) return FtmsEncoder.RESULT_NOT_SUPPORTED
            val level = (8 + gradeHundredthPercent / 100.0).roundToInt().coerceIn(1, 32)
            EmuLog.i("FTMS simulación pendiente ${gradeHundredthPercent / 100.0} % → resistencia $level")
            setTarget({ it.copy(resistance = level) }, { it.copy(ftmsResistance = level) })
            return FtmsEncoder.RESULT_SUCCESS
        }
    }

    private fun syncService() {
        val needed = _state.value.ftmsEnabled || _state.value.phase != WorkoutPhase.IDLE
        val intent = Intent(context, EmulatorService::class.java)
        if (needed) runCatching { context.startForegroundService(intent) }.onFailure { EmuLog.w("No se pudo arrancar el servicio: ${it.message}") }
        else context.stopService(intent)
    }

    private fun normalize(name: String): String? =
        Normalizer.normalize(name.trim(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^A-Za-z0-9]+"), "-")
            .trim('-')
            .takeIf { it.isNotEmpty() }

    private enum class Metric { SPEED, INCLINE, RESISTANCE, CADENCE, POWER, HEART_RATE }

    private class Accumulator {
        private var sum = 0.0
        private var count = 0
        fun add(value: Double) {
            sum += value
            count++
        }
        fun average(): Float? = if (count == 0) null else (sum / count).toFloat()
    }

    private data class SimState(
        val speed: Double = 6.0,
        val incline: Double = 0.0,
        val resistance: Int = 6,
        val cadence: Double = 60.0,
        val heartRate: Double = 0.0,
        val speedTarget: Double = 8.0,
        val inclineTarget: Double = 1.0,
        val resistanceTarget: Int = 8,
        val cadenceTarget: Double = 75.0,
        val ftmsSpeed: Double? = null,
        val ftmsIncline: Double? = null,
        val ftmsResistance: Int? = null,
        val changeIn: Int = 0
    )

    private companion object {
        const val TICK_MS = 1_000L
        const val HEARTBEAT_MS = 10 * 60_000L
        const val QR_POLL_MS = 2_000L
        const val QR_ERROR_BACKOFF_MS = 5_000L
        const val QR_SESSION_MS = 10 * 60_000L
        const val FTMS_STOP_DEBOUNCE_MS = 2_000L
        const val CALORIE_FACTOR = 1004.0
        const val BIKE_SPEED_PER_RPM = 0.38
        const val ELLIPTICAL_SPEED_PER_RPM = 0.16
    }
}
