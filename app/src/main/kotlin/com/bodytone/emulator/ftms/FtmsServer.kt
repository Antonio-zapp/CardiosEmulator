package com.bodytone.emulator.ftms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import com.bodytone.emulator.data.EmuLog
import java.util.UUID

interface FtmsMachineController {
    fun onStartOrResume(clientCheckedStatus: Boolean): Int
    fun onStop(): Int
    fun onPause(): Int
    fun onReset(): Int
    fun onTargetSpeed(hundredthKmh: Int): Int
    fun onTargetInclination(tenthPercent: Int): Int
    fun onTargetResistance(tenthLevel: Int): Int
    fun onIndoorBikeSimulation(gradeHundredthPercent: Int): Int
}

@SuppressLint("MissingPermission")
class FtmsServer(
    private val context: Context,
    private val controller: FtmsMachineController,
    private val onClientsChanged: (Boolean) -> Unit
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter
    private val handler = Handler(Looper.getMainLooper())

    private var snapshot: FtmsMachineSnapshot? = null
    private var running = false
    private var advertising = false
    private var gattServer: BluetoothGattServer? = null
    private var advertisingSetCallback: AdvertisingSetCallback? = null
    private val connectedDevices = mutableMapOf<String, BluetoothDevice>()
    private val subscriptions = mutableMapOf<String, MutableSet<UUID>>()
    private val statusReaders = mutableSetOf<String>()
    private val pendingNotifications = ArrayDeque<PendingNotification>()
    private var notificationInFlight = false
    private var lastStatusCode = -1
    private var lastState: FtmsWorkoutState? = null
    private var receiverRegistered = false

    @Volatile
    var hasClients = false
        private set
    private var acceptingConnections = true

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                onAdapterState(intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR))
            }
        }
    }

    fun update(newSnapshot: FtmsMachineSnapshot) = handler.post {
        val previousType = snapshot?.type
        snapshot = newSnapshot
        when {
            !running -> start()
            previousType != newSnapshot.type -> {
                close()
                openServer()
            }
            else -> publish()
        }
    }

    fun disconnectAll(reason: String) = handler.post {
        val devices = connectedDevices.values.toList()
        if (devices.isEmpty()) return@post
        devices.forEach { device ->
            EmuLog.i("FtmsServer: desconectando ${device.address} ($reason)")
            sendNow(device, MACHINE_STATUS, FtmsEncoder.machineStatusControlLost())
        }
        handler.postDelayed({
            devices.forEach { device -> dropLink(device) }
            devices.forEach { forget(it.address) }
            startAdvertisingIfAllowed()
        }, CONTROL_LOST_NOTIFY_DELAY_MS)
    }

    fun setAcceptingConnections(accepting: Boolean) = handler.post {
        if (acceptingConnections == accepting) return@post
        acceptingConnections = accepting
        EmuLog.i("FtmsServer: ${if (accepting) "se aceptan conexiones FTMS" else "no se aceptan conexiones FTMS"}")
        if (accepting) startAdvertisingIfAllowed() else if (connectedDevices.isEmpty()) stopAdvertising()
    }

    fun restartAdvertising() = handler.post {
        stopAdvertising()
        handler.postDelayed({ startAdvertisingIfAllowed() }, 500)
    }

    private fun forget(address: String) {
        connectedDevices -= address
        subscriptions -= address
        statusReaders -= address
        pendingNotifications.removeAll { it.device.address == address }
        if (pendingNotifications.isEmpty()) notificationInFlight = false
        setHasClients(connectedDevices.isNotEmpty())
    }

    private fun startAdvertisingIfAllowed() {
        if (running && gattServer != null && acceptingConnections && connectedDevices.isEmpty()) startAdvertising()
    }

    private fun setHasClients(value: Boolean) {
        if (hasClients == value) return
        hasClients = value
        onClientsChanged(value)
    }

    fun release() = handler.post {
        running = false
        close()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
    }

    private fun start() {
        running = true
        if (!receiverRegistered) {
            context.registerReceiver(receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), Context.RECEIVER_EXPORTED)
            receiverRegistered = true
        }
        openServer()
    }

    private fun publish() {
        val current = snapshot ?: return
        if (gattServer == null) return
        notifyAll(dataCharacteristic(current.type), FtmsEncoder.machineData(current))
        val statusCode = FtmsEncoder.trainingStatusCode(current.state)
        if (statusCode != lastStatusCode) {
            lastStatusCode = statusCode
            notifyAll(TRAINING_STATUS, FtmsEncoder.trainingStatus(statusCode))
        }
        if (current.state != lastState) {
            if (lastState != null) FtmsEncoder.machineStatusFor(current.state)?.let {
                EmuLog.i("FtmsServer: estado ${lastState} → ${current.state}, aviso Machine Status ${it.hex()} y Training Status %02X".format(statusCode))
                notifyAll(MACHINE_STATUS, it)
            }
            lastState = current.state
        }
    }

    private fun onAdapterState(state: Int) {
        when (state) {
            BluetoothAdapter.STATE_ON -> if (running && gattServer == null) openServer()
            BluetoothAdapter.STATE_TURNING_OFF -> close()
        }
    }

    private fun openServer() {
        val current = snapshot ?: return
        val adapter = adapter ?: return
        if (!adapter.isEnabled) {
            EmuLog.w("FtmsServer: Bluetooth apagado, se abrirá al encenderse")
            return
        }
        val server = bluetoothManager.openGattServer(context, gattCallback) ?: run {
            EmuLog.e("FtmsServer: openGattServer devolvió null")
            return
        }
        gattServer = server
        lastStatusCode = -1
        lastState = null
        if (!server.addService(buildService(current.type))) EmuLog.e("FtmsServer: addService devolvió false")
    }

    private fun close() {
        stopAdvertising()
        connectedDevices.clear()
        setHasClients(false)
        subscriptions.clear()
        pendingNotifications.clear()
        notificationInFlight = false
        gattServer?.let { runCatching { it.close() } }
        gattServer = null
    }

    private fun buildService(type: FtmsMachineType): BluetoothGattService =
        BluetoothGattService(FTMS_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(readable(FEATURE))
            addCharacteristic(notifiable(dataCharacteristic(type), readable = false))
            addCharacteristic(notifiable(TRAINING_STATUS, readable = true))
            if (type == FtmsMachineType.TREADMILL) {
                addCharacteristic(readable(SPEED_RANGE))
                addCharacteristic(readable(INCLINATION_RANGE))
            } else {
                addCharacteristic(readable(RESISTANCE_RANGE))
                addCharacteristic(readable(POWER_RANGE))
            }
            addCharacteristic(
                BluetoothGattCharacteristic(
                    CONTROL_POINT,
                    BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_INDICATE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE
                ).apply { addDescriptor(cccd()) }
            )
            addCharacteristic(notifiable(MACHINE_STATUS, readable = false))
        }

    private fun readable(uuid: UUID) = BluetoothGattCharacteristic(
        uuid,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    )

    private fun notifiable(uuid: UUID, readable: Boolean): BluetoothGattCharacteristic {
        val properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY or
            (if (readable) BluetoothGattCharacteristic.PROPERTY_READ else 0)
        val permissions = if (readable) BluetoothGattCharacteristic.PERMISSION_READ else 0
        return BluetoothGattCharacteristic(uuid, properties, permissions).apply { addDescriptor(cccd()) }
    }

    private fun cccd() = BluetoothGattDescriptor(
        CCCD,
        BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
    )

    private fun startAdvertising() {
        val type = snapshot?.type ?: return
        val advertiser = adapter?.bluetoothLeAdvertiser ?: run {
            EmuLog.e("FtmsServer: no hay advertiser BLE")
            return
        }
        if (advertising || advertisingSetCallback != null) return
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(true)
            .setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(FTMS_SERVICE))
            .addServiceData(ParcelUuid(FTMS_SERVICE), FtmsEncoder.serviceData(type))
            .build()
        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(true).build()
        val callback = advertisingCallback()
        try {
            advertiser.startAdvertisingSet(parameters, data, scanResponse, null, null, callback)
            advertisingSetCallback = callback
        } catch (e: Exception) {
            EmuLog.e("FtmsServer: startAdvertisingSet falló: ${e.message}")
        }
    }

    private fun stopAdvertising() {
        advertisingSetCallback?.let { callback ->
            runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(callback) }
        }
        advertisingSetCallback = null
        advertising = false
    }

    private fun advertisingCallback() = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            handler.post {
                advertising = status == ADVERTISE_SUCCESS
                if (advertising) {
                    EmuLog.i("FtmsServer: anunciando FTMS como \"${adapter?.name}\"")
                } else {
                    advertisingSetCallback = null
                    EmuLog.e("FtmsServer: advertising falló, status $status")
                }
            }
        }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
            handler.post { advertising = false }
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                if (status == BluetoothGatt.GATT_SUCCESS) startAdvertisingIfAllowed()
                else EmuLog.e("FtmsServer: no se pudo añadir el servicio, status $status")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                val address = device.address
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    val rejection = when {
                        !acceptingConnections -> "la consola está en uso"
                        connectedDevices.isNotEmpty() && address !in connectedDevices -> "ya hay otro cliente conectado"
                        else -> null
                    }
                    if (rejection != null) {
                        EmuLog.i("FtmsServer: conexión rechazada de $address: $rejection")
                        dropLink(device)
                        return@post
                    }
                    connectedDevices[address] = device
                    stopAdvertising()
                    setHasClients(true)
                    EmuLog.i("FtmsServer: cliente conectado $address")
                    handler.postDelayed({ adoptIfNotSubscribed(device) }, SUBSCRIBE_TIMEOUT_MS)
                } else {
                    if (address !in connectedDevices) return@post
                    forget(address)
                    EmuLog.i("FtmsServer: cliente desconectado $address")
                    startAdvertisingIfAllowed()
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            handler.post {
                if (!knownClient(device)) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                    return@post
                }
                val value = readValue(characteristic.uuid)
                if (characteristic.uuid == TRAINING_STATUS) statusReaders += device.address
                EmuLog.i("FtmsServer: lectura ${characteristic.uuid.short()} → ${value?.hex() ?: "no permitida"}")
                if (value == null) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                } else {
                    val slice = if (offset in value.indices) value.copyOfRange(offset, value.size) else ByteArray(0)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            handler.post {
                if (!knownClient(device)) {
                    if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null)
                    return@post
                }
                if (characteristic.uuid != CONTROL_POINT || value == null || value.isEmpty()) {
                    EmuLog.w("FtmsServer: escritura rechazada en ${characteristic.uuid.short()}")
                    if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null)
                    return@post
                }
                if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                val opCode = value[0].toInt() and 0xFF
                val result = runCatching { handleControlPoint(opCode, value, device.address in statusReaders) }
                    .onFailure { EmuLog.e("FtmsServer: error en Control Point 0x%02X".format(opCode), it) }
                    .getOrDefault(FtmsEncoder.RESULT_OPERATION_FAILED)
                EmuLog.i("FtmsServer: Control Point ${value.hex()} → resultado $result")
                notify(device, CONTROL_POINT, FtmsEncoder.controlPointResponse(opCode, result))
                publish()
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            handler.post {
                val uuid = descriptor.characteristic.uuid
                val subscribed = subscriptions[device.address]?.contains(uuid) == true
                val value = when {
                    !subscribed -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    uuid == CONTROL_POINT -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    else -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                }
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            handler.post {
                if (!knownClient(device)) {
                    if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null)
                    return@post
                }
                if (descriptor.uuid == CCCD) {
                    val uuid = descriptor.characteristic.uuid
                    val enabled = value != null && value.isNotEmpty() && value[0].toInt() != 0
                    val set = subscriptions.getOrPut(device.address) { mutableSetOf() }
                    if (enabled) set += uuid else set -= uuid
                    EmuLog.i("FtmsServer: ${if (enabled) "suscrito a" else "desuscrito de"} ${uuid.short()}")
                    if (enabled && uuid == TRAINING_STATUS) {
                        snapshot?.let { notify(device, TRAINING_STATUS, FtmsEncoder.trainingStatus(FtmsEncoder.trainingStatusCode(it.state))) }
                    }
                }
                if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post {
                notificationInFlight = false
                drainNotifications()
            }
        }
    }

    private fun handleControlPoint(opCode: Int, value: ByteArray, clientCheckedStatus: Boolean): Int = when (opCode) {
        FtmsEncoder.OP_REQUEST_CONTROL -> FtmsEncoder.RESULT_SUCCESS
        FtmsEncoder.OP_RESET -> controller.onReset().also {
            if (it == FtmsEncoder.RESULT_SUCCESS) notifyAll(MACHINE_STATUS, FtmsEncoder.machineStatusReset())
        }
        FtmsEncoder.OP_START_OR_RESUME -> controller.onStartOrResume(clientCheckedStatus).also {
            if (it == FtmsEncoder.RESULT_SUCCESS) notifyMachineStatus(FtmsWorkoutState.RUNNING)
        }
        FtmsEncoder.OP_STOP_OR_PAUSE -> {
            val pause = value.getOrNull(1)?.toInt() == STOP_OR_PAUSE_PAUSE
            (if (pause) controller.onPause() else controller.onStop()).also {
                if (it == FtmsEncoder.RESULT_SUCCESS) {
                    notifyMachineStatus(if (pause) FtmsWorkoutState.PAUSED else FtmsWorkoutState.STOPPED)
                }
            }
        }
        FtmsEncoder.OP_SET_TARGET_SPEED -> value.uint16(1)?.let(controller::onTargetSpeed)
            ?: FtmsEncoder.RESULT_INVALID_PARAMETER
        FtmsEncoder.OP_SET_TARGET_INCLINATION -> value.sint16(1)?.let(controller::onTargetInclination)
            ?: FtmsEncoder.RESULT_INVALID_PARAMETER
        FtmsEncoder.OP_SET_TARGET_RESISTANCE -> (value.sint16(1) ?: value.getOrNull(1)?.let { it.toInt() and 0xFF })
            ?.let(controller::onTargetResistance)
            ?: FtmsEncoder.RESULT_INVALID_PARAMETER
        FtmsEncoder.OP_SET_INDOOR_BIKE_SIMULATION -> value.sint16(3)?.let(controller::onIndoorBikeSimulation)
            ?: FtmsEncoder.RESULT_INVALID_PARAMETER
        else -> FtmsEncoder.RESULT_NOT_SUPPORTED
    }

    private fun notifyMachineStatus(state: FtmsWorkoutState) {
        FtmsEncoder.machineStatusFor(state)?.let { notifyAll(MACHINE_STATUS, it) }
        notifyAll(TRAINING_STATUS, FtmsEncoder.trainingStatus(FtmsEncoder.trainingStatusCode(state)))
        lastStatusCode = FtmsEncoder.trainingStatusCode(state)
        lastState = state
    }

    private fun adoptIfNotSubscribed(device: BluetoothDevice) {
        val address = device.address
        val type = snapshot?.type ?: return
        if (address !in connectedDevices || !subscriptions[address].isNullOrEmpty()) return
        EmuLog.w("FtmsServer: $address lleva ${SUBSCRIBE_TIMEOUT_MS / 1000} s conectado sin suscribirse; es un enlace heredado, se asume que sigue suscrito")
        subscriptions[address] = mutableSetOf(dataCharacteristic(type), TRAINING_STATUS, CONTROL_POINT, MACHINE_STATUS)
        lastStatusCode = -1
        publish()
    }

    private fun dropLink(device: BluetoothDevice) {
        gattServer?.cancelConnection(device)
    }

    private fun knownClient(device: BluetoothDevice): Boolean {
        if (device.address in connectedDevices) return true
        if (acceptingConnections && connectedDevices.isEmpty()) {
            EmuLog.i("FtmsServer: ${device.address} vuelve a usar el enlace que seguía abierto, se acepta de nuevo como cliente")
            connectedDevices[device.address] = device
            stopAdvertising()
            setHasClients(true)
            return true
        }
        EmuLog.w("FtmsServer: petición de ${device.address} rechazada, la consola está en uso o ya hay otro cliente")
        dropLink(device)
        return false
    }

    private fun sendNow(device: BluetoothDevice, uuid: UUID, value: ByteArray) {
        if (subscriptions[device.address]?.contains(uuid) != true) return
        val characteristic = gattServer?.getService(FTMS_SERVICE)?.getCharacteristic(uuid) ?: return
        runCatching { gattServer?.let { notifyCompat(it, device, characteristic, false, value) } }
    }

    private fun readValue(uuid: UUID): ByteArray? {
        val current = snapshot ?: return null
        return when (uuid) {
            FEATURE -> FtmsEncoder.feature(current.type)
            TRAINING_STATUS -> FtmsEncoder.trainingStatus(FtmsEncoder.trainingStatusCode(current.state))
            SPEED_RANGE -> FtmsEncoder.speedRange(current)
            INCLINATION_RANGE -> FtmsEncoder.inclinationRange(current)
            RESISTANCE_RANGE -> FtmsEncoder.resistanceRange(current)
            POWER_RANGE -> FtmsEncoder.powerRange()
            else -> null
        }
    }

    private fun notifyAll(uuid: UUID, value: ByteArray) {
        connectedDevices.values.forEach { device -> notify(device, uuid, value) }
    }

    private fun notify(device: BluetoothDevice, uuid: UUID, value: ByteArray) {
        if (subscriptions[device.address]?.contains(uuid) != true) return
        pendingNotifications.removeAll { it.device.address == device.address && it.uuid == uuid && uuid != CONTROL_POINT }
        pendingNotifications.addLast(PendingNotification(device, uuid, value))
        drainNotifications()
    }

    private fun drainNotifications() {
        if (notificationInFlight) return
        val server = gattServer ?: return
        while (pendingNotifications.isNotEmpty()) {
            val next = pendingNotifications.removeFirst()
            val characteristic = server.getService(FTMS_SERVICE)?.getCharacteristic(next.uuid) ?: continue
            val status = notifyCompat(server, next.device, characteristic, next.uuid == CONTROL_POINT, next.value)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                notificationInFlight = true
                return
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun notifyCompat(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        confirm: Boolean,
        value: ByteArray
    ): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            server.notifyCharacteristicChanged(device, characteristic, confirm, value)
        } else {
            characteristic.value = value
            if (server.notifyCharacteristicChanged(device, characteristic, confirm)) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
        }

    private fun dataCharacteristic(type: FtmsMachineType): UUID =
        if (type == FtmsMachineType.TREADMILL) TREADMILL_DATA else INDOOR_BIKE_DATA

    private fun UUID.short(): String = toString().substring(4, 8)

    private fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it) }

    private fun ByteArray.uint16(index: Int): Int? =
        if (size >= index + 2) (this[index].toInt() and 0xFF) or ((this[index + 1].toInt() and 0xFF) shl 8) else null

    private fun ByteArray.sint16(index: Int): Int? = uint16(index)?.toShort()?.toInt()

    private data class PendingNotification(val device: BluetoothDevice, val uuid: UUID, val value: ByteArray)

    companion object {
        private const val STOP_OR_PAUSE_PAUSE = 0x02
        private const val ADDRESS_TYPE_PUBLIC = 0
        private const val CONTROL_LOST_NOTIFY_DELAY_MS = 300L
        private const val SUBSCRIBE_TIMEOUT_MS = 5_000L

        private fun uuid16(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

        val FTMS_SERVICE: UUID = uuid16("1826")
        val FEATURE: UUID = uuid16("2acc")
        val TREADMILL_DATA: UUID = uuid16("2acd")
        val INDOOR_BIKE_DATA: UUID = uuid16("2ad2")
        val TRAINING_STATUS: UUID = uuid16("2ad3")
        val SPEED_RANGE: UUID = uuid16("2ad4")
        val INCLINATION_RANGE: UUID = uuid16("2ad5")
        val RESISTANCE_RANGE: UUID = uuid16("2ad6")
        val POWER_RANGE: UUID = uuid16("2ad8")
        val CONTROL_POINT: UUID = uuid16("2ad9")
        val MACHINE_STATUS: UUID = uuid16("2ada")
        val CCCD: UUID = uuid16("2902")
    }
}
