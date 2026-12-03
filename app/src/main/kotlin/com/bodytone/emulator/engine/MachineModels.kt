package com.bodytone.emulator.engine

import com.bodytone.emulator.ftms.FtmsMachineType

enum class MachineKind(
    val label: String,
    val workoutType: String,
    val ftmsType: FtmsMachineType?,
    val namePrefix: String
) {
    TREADMILL("Cinta", "TREADMILL", FtmsMachineType.TREADMILL, "EMU-T"),
    BIKE("Bicicleta", "BIKE", FtmsMachineType.INDOOR_BIKE, "EMU-B"),
    ELLIPTICAL("Elíptica", "ELLIPTICAL", FtmsMachineType.INDOOR_BIKE, "EMU-E"),
    CLIMBER("Climber", "CLIMBER", null, "EMU-C");

    val usesSpeed: Boolean get() = this == TREADMILL
    val usesIncline: Boolean get() = this == TREADMILL
    val usesResistance: Boolean get() = this != TREADMILL
    val usesCadence: Boolean get() = this != TREADMILL
    val cadenceLabel: String get() = if (this == CLIMBER) "Pasos/min" else "Cadencia (rpm)"

    companion object {
        fun guess(typeName: String?): MachineKind {
            val name = typeName.orEmpty().lowercase()
            return when {
                "cinta" in name || "tread" in name || "run" in name -> TREADMILL
                "elip" in name || "ellip" in name -> ELLIPTICAL
                "climb" in name || "escal" in name || "step" in name -> CLIMBER
                else -> BIKE
            }
        }
    }
}

enum class DataMode(val label: String) {
    SIMULATED("Simulado"),
    MANUAL("Manual")
}

enum class WorkoutPhase { IDLE, RUNNING, PAUSED }

data class MachineValues(
    val speedKmh: Double = 0.0,
    val inclinePercent: Double = 0.0,
    val resistance: Int = 0,
    val cadence: Int = 0,
    val powerWatts: Int = 0,
    val heartRate: Int = 0
)

data class ManualValues(
    val speedKmh: Double = 8.0,
    val inclinePercent: Double = 1.0,
    val resistance: Int = 8,
    val cadence: Int = 75,
    val powerWatts: Int = 120,
    val heartRate: Int = 120
)

data class WorkoutSummary(
    val kind: MachineKind,
    val startedAt: String,
    val durationSeconds: Int,
    val distanceMeters: Double,
    val calories: Double,
    val uploaded: Boolean,
    val message: String
)

data class UserState(
    val name: String?,
    val email: String?
)

data class QrState(
    val qr: String,
    val qrData: String,
    val requestedAt: Long
)

data class EmulatorState(
    val adminLogged: Boolean = false,
    val deviceId: String? = null,
    val typeName: String? = null,
    val modelName: String? = null,
    val centreName: String? = null,
    val kind: MachineKind = MachineKind.BIKE,
    val mode: DataMode = DataMode.SIMULATED,
    val manual: ManualValues = ManualValues(),
    val live: MachineValues = MachineValues(),
    val phase: WorkoutPhase = WorkoutPhase.IDLE,
    val elapsedSeconds: Int = 0,
    val distanceMeters: Double = 0.0,
    val calories: Double = 0.0,
    val ftmsEnabled: Boolean = false,
    val renameBluetooth: Boolean = true,
    val ftmsClientConnected: Boolean = false,
    val advertisedName: String? = null,
    val ftmsMessage: String? = null,
    val user: UserState? = null,
    val qr: QrState? = null,
    val qrStatus: String? = null,
    val lastSummary: WorkoutSummary? = null,
    val lastHeartbeat: String? = null,
    val busy: Boolean = false
)
