package com.bodytone.emulator.ftms

enum class FtmsMachineType { TREADMILL, INDOOR_BIKE }

enum class FtmsWorkoutState { IDLE, STARTING, RUNNING, PAUSED, STOPPED }

data class FtmsMachineSnapshot(
    val type: FtmsMachineType,
    val state: FtmsWorkoutState = FtmsWorkoutState.IDLE,
    val speedHundredthKmh: Int = 0,
    val distanceMeters: Int = 0,
    val inclineTenthPercent: Int = 0,
    val resistanceLevel: Int = 0,
    val powerWatts: Int = 0,
    val cadenceRpm: Int = 0,
    val heartRate: Int = 0,
    val calories: Int = 0,
    val elapsedSeconds: Int = 0,
    val minSpeedHundredthKmh: Int = 100,
    val maxSpeedHundredthKmh: Int = 2000,
    val minInclineTenthPercent: Int = 0,
    val maxInclineTenthPercent: Int = 150,
    val minResistanceLevel: Int = 1,
    val maxResistanceLevel: Int = 32
)
