package com.bodytone.emulator.ftms

import java.io.ByteArrayOutputStream

object FtmsEncoder {

    const val STATUS_OTHER = 0x00
    const val STATUS_IDLE = 0x01
    const val STATUS_MANUAL_MODE = 0x0D
    const val STATUS_PRE_WORKOUT = 0x0E
    const val STATUS_POST_WORKOUT = 0x0F

    const val OP_REQUEST_CONTROL = 0x00
    const val OP_RESET = 0x01
    const val OP_SET_TARGET_SPEED = 0x02
    const val OP_SET_TARGET_INCLINATION = 0x03
    const val OP_SET_TARGET_RESISTANCE = 0x04
    const val OP_SET_TARGET_POWER = 0x05
    const val OP_START_OR_RESUME = 0x07
    const val OP_STOP_OR_PAUSE = 0x08
    const val OP_SET_INDOOR_BIKE_SIMULATION = 0x11

    const val RESULT_SUCCESS = 0x01
    const val RESULT_NOT_SUPPORTED = 0x02
    const val RESULT_INVALID_PARAMETER = 0x03
    const val RESULT_OPERATION_FAILED = 0x04

    private const val CONTROL_POINT_RESPONSE_CODE = 0x80
    private const val MACHINE_STATUS_RESET = 0x01
    private const val MACHINE_STATUS_STOPPED_OR_PAUSED = 0x02
    private const val MACHINE_STATUS_STARTED_OR_RESUMED = 0x04
    private const val MACHINE_STATUS_CONTROL_PERMISSION_LOST = 0xFF

    private const val MACHINE_TYPE_TREADMILL = 1 shl 0
    private const val MACHINE_TYPE_INDOOR_BIKE = 1 shl 5

    private const val TREADMILL_TOTAL_DISTANCE = 1 shl 2
    private const val TREADMILL_INCLINATION = 1 shl 3
    private const val TREADMILL_EXPENDED_ENERGY = 1 shl 7
    private const val TREADMILL_HEART_RATE = 1 shl 8
    private const val TREADMILL_ELAPSED_TIME = 1 shl 10

    private const val BIKE_INSTANTANEOUS_CADENCE = 1 shl 2
    private const val BIKE_TOTAL_DISTANCE = 1 shl 4
    private const val BIKE_RESISTANCE_LEVEL = 1 shl 5
    private const val BIKE_INSTANTANEOUS_POWER = 1 shl 6
    private const val BIKE_EXPENDED_ENERGY = 1 shl 8
    private const val BIKE_HEART_RATE = 1 shl 9
    private const val BIKE_ELAPSED_TIME = 1 shl 11

    private const val FEATURE_CADENCE = 1 shl 1
    private const val FEATURE_TOTAL_DISTANCE = 1 shl 2
    private const val FEATURE_INCLINATION = 1 shl 3
    private const val FEATURE_RESISTANCE_LEVEL = 1 shl 7
    private const val FEATURE_EXPENDED_ENERGY = 1 shl 9
    private const val FEATURE_HEART_RATE = 1 shl 10
    private const val FEATURE_ELAPSED_TIME = 1 shl 12
    private const val FEATURE_POWER_MEASUREMENT = 1 shl 14

    private const val TARGET_SPEED = 1 shl 0
    private const val TARGET_INCLINATION = 1 shl 1
    private const val TARGET_RESISTANCE = 1 shl 2
    private const val TARGET_INDOOR_BIKE_SIMULATION = 1 shl 13

    fun trainingStatusCode(state: FtmsWorkoutState): Int = when (state) {
        FtmsWorkoutState.IDLE -> STATUS_IDLE
        FtmsWorkoutState.STARTING -> STATUS_PRE_WORKOUT
        FtmsWorkoutState.RUNNING -> STATUS_MANUAL_MODE
        FtmsWorkoutState.PAUSED -> STATUS_OTHER
        FtmsWorkoutState.STOPPED -> STATUS_POST_WORKOUT
    }

    fun trainingStatus(statusCode: Int): ByteArray = byteArrayOf(0x00, statusCode.toByte())

    fun machineData(snapshot: FtmsMachineSnapshot): ByteArray =
        if (snapshot.type == FtmsMachineType.TREADMILL) treadmillData(snapshot) else indoorBikeData(snapshot)

    private fun treadmillData(snapshot: FtmsMachineSnapshot): ByteArray {
        val out = ByteArrayOutputStream()
        var flags = TREADMILL_TOTAL_DISTANCE or TREADMILL_INCLINATION or TREADMILL_EXPENDED_ENERGY or TREADMILL_ELAPSED_TIME
        if (snapshot.heartRate > 0) flags = flags or TREADMILL_HEART_RATE
        out.uint16(flags)
        out.uint16(snapshot.speedHundredthKmh)
        out.uint24(snapshot.distanceMeters)
        out.sint16(snapshot.inclineTenthPercent)
        out.sint16(0)
        out.expendedEnergy(snapshot.calories)
        if (snapshot.heartRate > 0) out.uint8(snapshot.heartRate)
        out.uint16(snapshot.elapsedSeconds)
        return out.toByteArray()
    }

    private fun indoorBikeData(snapshot: FtmsMachineSnapshot): ByteArray {
        val out = ByteArrayOutputStream()
        var flags = BIKE_INSTANTANEOUS_CADENCE or BIKE_TOTAL_DISTANCE or BIKE_RESISTANCE_LEVEL or
            BIKE_INSTANTANEOUS_POWER or BIKE_EXPENDED_ENERGY or BIKE_ELAPSED_TIME
        if (snapshot.heartRate > 0) flags = flags or BIKE_HEART_RATE
        out.uint16(flags)
        out.uint16(snapshot.speedHundredthKmh)
        out.uint16(snapshot.cadenceRpm * 2)
        out.uint24(snapshot.distanceMeters)
        out.sint16(snapshot.resistanceLevel * 10)
        out.sint16(snapshot.powerWatts)
        out.expendedEnergy(snapshot.calories)
        if (snapshot.heartRate > 0) out.uint8(snapshot.heartRate)
        out.uint16(snapshot.elapsedSeconds)
        return out.toByteArray()
    }

    fun feature(type: FtmsMachineType): ByteArray {
        val features: Int
        val targets: Int
        if (type == FtmsMachineType.TREADMILL) {
            features = FEATURE_TOTAL_DISTANCE or FEATURE_INCLINATION or FEATURE_EXPENDED_ENERGY or
                FEATURE_HEART_RATE or FEATURE_ELAPSED_TIME
            targets = TARGET_SPEED or TARGET_INCLINATION
        } else {
            features = FEATURE_CADENCE or FEATURE_TOTAL_DISTANCE or FEATURE_RESISTANCE_LEVEL or FEATURE_EXPENDED_ENERGY or
                FEATURE_HEART_RATE or FEATURE_ELAPSED_TIME or FEATURE_POWER_MEASUREMENT
            targets = TARGET_RESISTANCE or TARGET_INDOOR_BIKE_SIMULATION
        }
        val out = ByteArrayOutputStream()
        out.uint32(features)
        out.uint32(targets)
        return out.toByteArray()
    }

    fun speedRange(snapshot: FtmsMachineSnapshot): ByteArray =
        range(uint = true, min = snapshot.minSpeedHundredthKmh, max = snapshot.maxSpeedHundredthKmh, step = 10)

    fun inclinationRange(snapshot: FtmsMachineSnapshot): ByteArray =
        range(uint = false, min = snapshot.minInclineTenthPercent, max = snapshot.maxInclineTenthPercent, step = 10)

    fun resistanceRange(snapshot: FtmsMachineSnapshot): ByteArray =
        range(uint = false, min = snapshot.minResistanceLevel * 10, max = snapshot.maxResistanceLevel * 10, step = 10)

    fun powerRange(): ByteArray = range(uint = false, min = 0, max = 1000, step = 1)

    private fun range(uint: Boolean, min: Int, max: Int, step: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (uint) {
            out.uint16(min)
            out.uint16(max)
        } else {
            out.sint16(min)
            out.sint16(max)
        }
        out.uint16(step)
        return out.toByteArray()
    }

    fun controlPointResponse(opCode: Int, result: Int): ByteArray =
        byteArrayOf(CONTROL_POINT_RESPONSE_CODE.toByte(), opCode.toByte(), result.toByte())

    fun machineStatusReset(): ByteArray = byteArrayOf(MACHINE_STATUS_RESET.toByte())

    fun machineStatusControlLost(): ByteArray = byteArrayOf(MACHINE_STATUS_CONTROL_PERMISSION_LOST.toByte())

    fun machineStatusFor(state: FtmsWorkoutState): ByteArray? = when (state) {
        FtmsWorkoutState.RUNNING -> byteArrayOf(MACHINE_STATUS_STARTED_OR_RESUMED.toByte())
        FtmsWorkoutState.PAUSED -> byteArrayOf(MACHINE_STATUS_STOPPED_OR_PAUSED.toByte(), 0x02)
        FtmsWorkoutState.STOPPED -> byteArrayOf(MACHINE_STATUS_STOPPED_OR_PAUSED.toByte(), 0x01)
        FtmsWorkoutState.IDLE, FtmsWorkoutState.STARTING -> null
    }

    fun serviceData(type: FtmsMachineType): ByteArray {
        val machineType = if (type == FtmsMachineType.TREADMILL) MACHINE_TYPE_TREADMILL else MACHINE_TYPE_INDOOR_BIKE
        return byteArrayOf(0x01, (machineType and 0xFF).toByte(), ((machineType shr 8) and 0xFF).toByte())
    }

    private fun ByteArrayOutputStream.expendedEnergy(calories: Int) {
        uint16(calories.coerceIn(0, 0xFFFE))
        uint16(0xFFFF)
        uint8(0xFF)
    }

    private fun ByteArrayOutputStream.uint8(value: Int) {
        write(value.coerceIn(0, 0xFF))
    }

    private fun ByteArrayOutputStream.uint16(value: Int) {
        val v = value.coerceIn(0, 0xFFFF)
        write(v and 0xFF)
        write((v shr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.sint16(value: Int) {
        val v = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        write(v and 0xFF)
        write((v shr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.uint24(value: Int) {
        val v = value.coerceIn(0, 0xFFFFFF)
        write(v and 0xFF)
        write((v shr 8) and 0xFF)
        write((v shr 16) and 0xFF)
    }

    private fun ByteArrayOutputStream.uint32(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
        write((value shr 16) and 0xFF)
        write((value shr 24) and 0xFF)
    }
}
