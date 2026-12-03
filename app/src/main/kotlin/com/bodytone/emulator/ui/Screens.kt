package com.bodytone.emulator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bodytone.emulator.BuildConfig
import com.bodytone.emulator.data.CompanyDto
import com.bodytone.emulator.data.DeviceModelDto
import com.bodytone.emulator.data.DeviceTypeDto
import com.bodytone.emulator.data.EmuLog
import com.bodytone.emulator.engine.DataMode
import com.bodytone.emulator.engine.EmulatorEngine
import com.bodytone.emulator.engine.EmulatorState
import com.bodytone.emulator.engine.MachineKind
import com.bodytone.emulator.engine.WorkoutPhase
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmulatorRoot(engine: EmulatorEngine, requestBluetooth: (() -> Unit) -> Unit) {
    val state by engine.state.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Bodytone Emulator")
                        Text("Entorno ${BuildConfig.ENVIRONMENT}", style = MaterialTheme.typography.labelSmall)
                    }
                },
                actions = {
                    if (state.adminLogged && state.deviceId == null) TextButton(onClick = engine::adminLogout) { Text("Salir") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White
                )
            )
        }
    ) { padding ->
        val modifier = Modifier.padding(padding).fillMaxSize()
        when {
            !state.adminLogged -> AdminLoginScreen(engine, modifier)
            state.deviceId == null -> RegisterScreen(engine, modifier)
            else -> MachineScreen(engine, state, requestBluetooth, modifier)
        }
    }
}

@Composable
private fun AdminLoginScreen(engine: EmulatorEngine, modifier: Modifier) {
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Acceso de administrador", style = MaterialTheme.typography.headlineSmall)
        Text("Las mismas credenciales que el MDM para dar de alta la máquina.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(user, { user = it }, label = { Text("Usuario") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            password, { password = it }, label = { Text("Contraseña") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = { if (!engine.adminLogin(user, password)) error = "Usuario o contraseña incorrectos" },
            enabled = user.isNotBlank() && password.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Entrar") }
    }
}

@Composable
private fun RegisterScreen(engine: EmulatorEngine, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var types by remember { mutableStateOf<List<DeviceTypeDto>>(emptyList()) }
    var type by remember { mutableStateOf<DeviceTypeDto?>(null) }
    var model by remember { mutableStateOf<DeviceModelDto?>(null) }
    var code by remember { mutableStateOf("") }
    var company by remember { mutableStateOf<CompanyDto?>(null) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun loadOptions() {
        scope.launch {
            loading = true
            message = null
            runCatching { engine.loadDeviceOptions() }
                .onSuccess { types = it }
                .onFailure { message = "No se pudieron cargar los tipos: ${it.message}"; EmuLog.e("Opciones de dispositivo", it) }
            loading = false
        }
    }

    LaunchedEffect(Unit) { loadOptions() }

    Column(
        modifier.padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Dar de alta la máquina", style = MaterialTheme.typography.headlineSmall)
        Text("Igual que en el MDM: tipo, modelo y código de instalación del centro.", style = MaterialTheme.typography.bodyMedium)
        if (types.isEmpty() && !loading) OutlinedButton(onClick = ::loadOptions) { Text("Reintentar carga de tipos") }
        Picker("Tipo de máquina", types, type, { it.name }) {
            type = it
            model = null
        }
        Picker("Modelo", type?.models.orEmpty(), model, { it.name }) { model = it }
        OutlinedTextField(
            code, { code = it; company = null }, label = { Text("Código de instalación del centro") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(
            onClick = {
                scope.launch {
                    loading = true
                    message = null
                    runCatching { engine.checkCompany(code) }
                        .onSuccess { company = it }
                        .onFailure { message = "Centro no encontrado: ${it.message}" }
                    loading = false
                }
            },
            enabled = code.isNotBlank() && !loading
        ) { Text("Comprobar centro") }
        company?.let { Text("Centro: ${it.name}", color = MaterialTheme.colorScheme.tertiary) }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = {
                val t = type ?: return@Button
                val m = model ?: return@Button
                scope.launch {
                    loading = true
                    message = null
                    runCatching { engine.register(t, m, code) }
                        .onFailure { message = "No se pudo registrar: ${it.message}"; EmuLog.e("Registro", it) }
                    loading = false
                }
            },
            enabled = type != null && model != null && code.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Registrar máquina") }
        if (loading) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
        LogSection()
    }
}

@Composable
private fun MachineScreen(engine: EmulatorEngine, state: EmulatorState, requestBluetooth: (() -> Unit) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var connectionMessage by remember { mutableStateOf<String?>(null) }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(PaddingValues(16.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Section("Máquina") {
            Text("${state.centreName ?: "-"} · ${state.typeName ?: "-"} / ${state.modelName ?: "-"}")
            Text(state.deviceId.orEmpty(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Text("Heartbeat: ${state.lastHeartbeat ?: "pendiente"}", style = MaterialTheme.typography.bodySmall)
            ChoiceRow(MachineKind.entries, state.kind, { it.label }, engine::setKind)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        connectionMessage = runCatching { engine.testConnection() }
                            .fold({ "OK: ${it.take(120)}" }, { "Error: ${it.message}" })
                    }
                }) { Text("Probar conexión") }
                TextButton(onClick = engine::unregisterLocal) { Text("Borrar registro") }
            }
            connectionMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }

        Section("Usuario MyBodytone") {
            val user = state.user
            val qr = state.qr
            when {
                user != null -> {
                    Text("Identificado: ${user.name ?: user.email ?: "usuario"}", color = MaterialTheme.colorScheme.tertiary)
                    user.email?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    OutlinedButton(onClick = engine::logoutUser) { Text("Cerrar sesión") }
                }
                qr != null -> {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        QrImage(qr.qrData)
                        Text(state.qrStatus.orEmpty(), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = engine::cancelQr) { Text("Cancelar") }
                    }
                }
                else -> {
                    Text("Sin usuario. Identifícate con el QR desde MyBodytone para que el entreno se guarde en su cuenta.")
                    state.qrStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = engine::requestQrLogin) { Text("Login con QR") }
                }
            }
        }

        Section("Datos") {
            ChoiceRow(DataMode.entries, state.mode, { it.label }, engine::setMode)
            if (state.mode == DataMode.SIMULATED) {
                Text("Los valores se inventan con variaciones realistas. Lo que pida un cliente FTMS (velocidad, inclinación o resistencia) se respeta.", style = MaterialTheme.typography.bodySmall)
            } else {
                ManualControls(engine, state)
            }
        }

        Section("Entreno") {
            WorkoutPanel(state)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state.phase) {
                    WorkoutPhase.IDLE -> Button(onClick = { engine.startOrResume() }) { Text("Empezar") }
                    WorkoutPhase.RUNNING -> {
                        OutlinedButton(onClick = { engine.pause() }) { Text("Pausar") }
                        Button(onClick = { engine.stopWorkout() }) { Text("Terminar") }
                    }
                    WorkoutPhase.PAUSED -> {
                        Button(onClick = { engine.startOrResume() }) { Text("Reanudar") }
                        OutlinedButton(onClick = { engine.stopWorkout() }) { Text("Terminar") }
                    }
                }
            }
            state.lastSummary?.let { summary ->
                HorizontalDivider()
                Text("Último entreno (${summary.kind.label}): ${formatTime(summary.durationSeconds)} · ${summary.distanceMeters.roundToInt()} m · ${summary.calories.roundToInt()} kcal")
                Text(
                    summary.message,
                    color = if (summary.uploaded) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Section("Bluetooth FTMS") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Anunciar como máquina FTMS", modifier = Modifier.weight(1f))
                Switch(
                    checked = state.ftmsEnabled,
                    onCheckedChange = { on ->
                        if (on) requestBluetooth { engine.setFtmsEnabled(true) } else engine.setFtmsEnabled(false)
                    }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Poner nombre de máquina al Bluetooth del móvil", modifier = Modifier.weight(1f))
                Switch(checked = state.renameBluetooth, onCheckedChange = engine::setRenameBluetooth)
            }
            val status = when {
                state.kind.ftmsType == null -> "MyBodytone no conecta por FTMS con el climber"
                !state.ftmsEnabled -> "Apagado"
                state.ftmsClientConnected -> "Cliente conectado"
                else -> "Anunciando como \"${state.advertisedName ?: "?"}\""
            }
            Text(status, style = MaterialTheme.typography.bodySmall)
            if (!state.ftmsEnabled) state.ftmsMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }

        LogSection()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ManualControls(engine: EmulatorEngine, state: EmulatorState) {
    val manual = state.manual
    val kind = state.kind
    if (kind.usesSpeed) Stepper("Velocidad (km/h)", manual.speedKmh, 0.5, 1) { v -> engine.updateManual { it.copy(speedKmh = v) } }
    if (kind.usesIncline) Stepper("Inclinación (%)", manual.inclinePercent, 0.5, 1) { v -> engine.updateManual { it.copy(inclinePercent = v) } }
    if (kind.usesResistance) Stepper("Resistencia", manual.resistance.toDouble(), 1.0, 0) { v -> engine.updateManual { it.copy(resistance = v.roundToInt()) } }
    if (kind.usesCadence) Stepper(kind.cadenceLabel, manual.cadence.toDouble(), 5.0, 0) { v -> engine.updateManual { it.copy(cadence = v.roundToInt()) } }
    Stepper("Potencia (W)", manual.powerWatts.toDouble(), 10.0, 0) { v -> engine.updateManual { it.copy(powerWatts = v.roundToInt()) } }
    Stepper("Pulso (ppm)", manual.heartRate.toDouble(), 5.0, 0) { v -> engine.updateManual { it.copy(heartRate = v.roundToInt()) } }
}

@Composable
private fun WorkoutPanel(state: EmulatorState) {
    val live = state.live
    val kind = state.kind
    val metrics = buildList {
        add("Tiempo" to formatTime(state.elapsedSeconds))
        add("Distancia" to "${state.distanceMeters.roundToInt()} m")
        add("Calorías" to "${state.calories.roundToInt()} kcal")
        if (kind != MachineKind.CLIMBER) add("Velocidad" to "%.1f km/h".format(live.speedKmh))
        if (kind.usesIncline) add("Inclinación" to "%.1f %%".format(live.inclinePercent))
        if (kind.usesResistance) add("Resistencia" to "${live.resistance}")
        if (kind.usesCadence) add((if (kind == MachineKind.CLIMBER) "Pasos/min" else "Cadencia") to "${live.cadence}")
        add("Potencia" to "${live.powerWatts} W")
        add("Pulso" to if (live.heartRate > 0) "${live.heartRate}" else "-")
    }
    metrics.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEach { (label, value) -> Metric(label, value, Modifier.weight(1f)) }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun LogSection() {
    val lines by EmuLog.lines.collectAsState()
    Section("Registro") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${lines.size} líneas", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = EmuLog::clear) { Text("Limpiar") }
        }
        lines.takeLast(80).asReversed().forEach { line ->
            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
        }
    }
}

private fun formatTime(seconds: Int): String = "%02d:%02d".format(seconds / 60, seconds % 60)
