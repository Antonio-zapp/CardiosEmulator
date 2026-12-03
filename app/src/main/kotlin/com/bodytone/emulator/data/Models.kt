package com.bodytone.emulator.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DeviceOptionsResponse(
    @SerialName("types") val types: List<DeviceTypeDto> = emptyList()
)

@Serializable
data class DeviceTypeDto(
    @SerialName("id") val id: Int,
    @SerialName("name") val name: String,
    @SerialName("model") val models: List<DeviceModelDto> = emptyList()
)

@Serializable
data class DeviceModelDto(
    @SerialName("id") val id: Int,
    @SerialName("name") val name: String
)

@Serializable
data class CompanyDto(
    @SerialName("id") val id: String? = null,
    @SerialName("name") val name: String = "",
    @SerialName("installationCode") val installationCode: String? = null
)

@Serializable
data class RegisterDeviceRequest(
    @SerialName("deviceId") val deviceId: String,
    @SerialName("phone") val phone: String = "",
    @SerialName("imei") val imei: String = "",
    @SerialName("deviceOsVersion") val androidVersion: String,
    @SerialName("model") val model: String,
    @SerialName("iccid") val iccid: String = "",
    @SerialName("imsi") val imsi: String = "",
    @SerialName("phone2") val phone2: String = "",
    @SerialName("imei2") val imei2: String = "",
    @SerialName("iccid2") val iccid2: String = "",
    @SerialName("imsi2") val imsi2: String = "",
    @SerialName("cpu") val cpu: String,
    @SerialName("compilationNumber") val compilationNumber: String,
    @SerialName("machineType") val machineType: String,
    @SerialName("machineModel") val machineModel: String,
    @SerialName("companyInstallationCode") val companyInstallationCode: String
)

@Serializable
data class HeartbeatRequest(
    @SerialName("device_power_on") val devicePowerOn: Long,
    @SerialName("now") val now: Long,
    @SerialName("rom_version") val romVersion: String? = null
)

@Serializable
data class MachineQrRequest(
    @SerialName("type") val type: Int
)

@Serializable
data class CheckQrRequest(
    @SerialName("qr") val qr: String
)

@Serializable
data class QrResponse(
    @SerialName("qr") val qr: String,
    @SerialName("qrData") val qrData: String
)

@Serializable
data class WorkoutRequest(
    @SerialName("type") val type: String,
    @SerialName("startTime") val startTime: String,
    @SerialName("finishTime") val finishTime: String,
    @SerialName("distance") val distance: Float? = null,
    @SerialName("calories") val calories: Float? = null,
    @SerialName("avgHr") val avgHr: Float? = null,
    @SerialName("avgPower") val avgPower: Float? = null,
    @SerialName("avgSpeed") val avgSpeed: Float? = null,
    @SerialName("avgCadence") val avgCadence: Float? = null,
    @SerialName("avgResistance") val avgResistance: Float? = null,
    @SerialName("avgInclination") val avgInclination: Float? = null,
    @SerialName("score") val score: Float? = null,
    @SerialName("properties") val properties: List<String> = emptyList()
)

data class LoggedUser(
    val token: String,
    val name: String?,
    val email: String?,
    val id: String?
)

class ApiException(val code: Int, val path: String, val body: String) :
    Exception("HTTP $code en $path${if (body.isNotBlank()) ": ${body.take(300)}" else ""}")
