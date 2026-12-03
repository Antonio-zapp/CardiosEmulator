package com.bodytone.emulator.data

import com.bodytone.emulator.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class BodytoneApi(private val prefs: Prefs) {

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        encodeDefaults = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun deviceOptions(): List<DeviceTypeDto> =
        json.decodeFromString<DeviceOptionsResponse>(call("GET", "api/device/options", null, Target.MDM)).types

    suspend fun company(installationCode: String): CompanyDto =
        json.decodeFromString(call("GET", "api/company/$installationCode", null, Target.MDM))

    suspend fun registerDevice(request: RegisterDeviceRequest): String {
        val body = call("POST", "api/device/register", json.encodeToString(request), Target.MDM)
        val token = json.parseToJsonElement(body).jsonObject["integration_token"]?.jsonPrimitive?.contentOrNull
        return token ?: throw IllegalStateException("El registro no devolvió integration_token")
    }

    suspend fun heartbeat(request: HeartbeatRequest): String =
        call("POST", "machine/device", json.encodeToString(request), Target.MACHINE)

    suspend fun company(): String = call("GET", "machine/me/company", null, Target.MACHINE)

    suspend fun requestQr(): QrResponse =
        json.decodeFromString(call("POST", "machine/user/qr", json.encodeToString(MachineQrRequest(1)), Target.MACHINE))

    suspend fun checkQr(qr: String): LoggedUser {
        val body = call("PATCH", "machine/user/qr", json.encodeToString(CheckQrRequest(qr)), Target.MACHINE)
        val root = json.parseToJsonElement(body).jsonObject
        val token = root["token"]?.jsonPrimitive?.contentOrNull ?: throw IllegalStateException("La sesión no trae token")
        val user = root["user"] as? JsonObject
        return LoggedUser(
            token = token,
            name = user?.string("name", "firstName", "fullName"),
            email = user?.string("email"),
            id = user?.string("id", "uuid")
        )
    }

    suspend fun postWorkout(request: WorkoutRequest): String =
        call("POST", "machine/workouts", json.encodeToString(request), Target.MACHINE)

    private fun JsonObject.string(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { key -> (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }

    private suspend fun call(method: String, path: String, body: String?, target: Target): String = withContext(Dispatchers.IO) {
        val requestBody: RequestBody? = body?.toRequestBody(JSON)
            ?: if (method == "POST" || method == "PATCH") "".toRequestBody(JSON) else null
        val builder = Request.Builder()
            .url(BuildConfig.BASE_URL + path)
            .method(method, requestBody)
            .header("Accept", "application/json")
            .header("locale", Locale.getDefault().language)
        prefs.deviceId?.let { builder.header("deviceId", it) }
        if (target == Target.MACHINE) {
            val token = prefs.integrationToken ?: throw IllegalStateException("La máquina no está registrada: falta integrationtoken")
            builder.header("integrationtoken", token)
            builder.header("datetime", LocalDateTime.now().format(DATE_TIME))
            builder.header("timezone", TimeZone.getDefault().id)
            builder.header("User-Agent", userAgent())
            prefs.userToken?.let { builder.header("token", it) }
        }
        val started = System.currentTimeMillis()
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val elapsed = System.currentTimeMillis() - started
            EmuLog.i("$method /$path → ${response.code} (${elapsed} ms)")
            if (!response.isSuccessful) throw ApiException(response.code, path, text)
            unwrap(text)
        }
    }

    private fun unwrap(text: String): String {
        if (text.isBlank()) return text
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return text
        val data = root["data"] ?: return text
        return if (data is kotlinx.serialization.json.JsonNull) "" else data.toString()
    }

    private fun userAgent(): String {
        val parts = mutableListOf("Android", "version:${BuildConfig.VERSION_NAME}")
        prefs.userEmail?.let { parts += "email:$it" }
        prefs.userId?.let { parts += "userId:$it" }
        return parts.joinToString(",")
    }

    private enum class Target { MDM, MACHINE }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
