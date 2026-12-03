package com.bodytone.emulator.data

import android.content.Context
import androidx.core.content.edit

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("emulator", Context.MODE_PRIVATE)

    var adminLogged: Boolean
        get() = sp.getBoolean(KEY_ADMIN, false)
        set(value) = sp.edit { putBoolean(KEY_ADMIN, value) }

    var deviceId: String?
        get() = sp.getString(KEY_DEVICE_ID, null)
        set(value) = sp.edit { putString(KEY_DEVICE_ID, value) }

    var integrationToken: String?
        get() = sp.getString(KEY_INTEGRATION_TOKEN, null)
        set(value) = sp.edit { putString(KEY_INTEGRATION_TOKEN, value) }

    var typeName: String?
        get() = sp.getString(KEY_TYPE_NAME, null)
        set(value) = sp.edit { putString(KEY_TYPE_NAME, value) }

    var modelName: String?
        get() = sp.getString(KEY_MODEL_NAME, null)
        set(value) = sp.edit { putString(KEY_MODEL_NAME, value) }

    var centreName: String?
        get() = sp.getString(KEY_CENTRE_NAME, null)
        set(value) = sp.edit { putString(KEY_CENTRE_NAME, value) }

    var centreCode: String?
        get() = sp.getString(KEY_CENTRE_CODE, null)
        set(value) = sp.edit { putString(KEY_CENTRE_CODE, value) }

    var machineKind: String?
        get() = sp.getString(KEY_KIND, null)
        set(value) = sp.edit { putString(KEY_KIND, value) }

    var userToken: String?
        get() = sp.getString(KEY_USER_TOKEN, null)
        set(value) = sp.edit { putString(KEY_USER_TOKEN, value) }

    var userName: String?
        get() = sp.getString(KEY_USER_NAME, null)
        set(value) = sp.edit { putString(KEY_USER_NAME, value) }

    var userEmail: String?
        get() = sp.getString(KEY_USER_EMAIL, null)
        set(value) = sp.edit { putString(KEY_USER_EMAIL, value) }

    var userId: String?
        get() = sp.getString(KEY_USER_ID, null)
        set(value) = sp.edit { putString(KEY_USER_ID, value) }

    var originalBluetoothName: String?
        get() = sp.getString(KEY_ORIGINAL_BT_NAME, null)
        set(value) = sp.edit { putString(KEY_ORIGINAL_BT_NAME, value) }

    fun clearUser() = sp.edit {
        remove(KEY_USER_TOKEN)
        remove(KEY_USER_NAME)
        remove(KEY_USER_EMAIL)
        remove(KEY_USER_ID)
    }

    fun clearRegistration() = sp.edit {
        remove(KEY_DEVICE_ID)
        remove(KEY_INTEGRATION_TOKEN)
        remove(KEY_TYPE_NAME)
        remove(KEY_MODEL_NAME)
        remove(KEY_CENTRE_NAME)
        remove(KEY_CENTRE_CODE)
        remove(KEY_USER_TOKEN)
        remove(KEY_USER_NAME)
        remove(KEY_USER_EMAIL)
        remove(KEY_USER_ID)
    }

    private companion object {
        const val KEY_ADMIN = "admin_logged"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_INTEGRATION_TOKEN = "integration_token"
        const val KEY_TYPE_NAME = "type_name"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_CENTRE_NAME = "centre_name"
        const val KEY_CENTRE_CODE = "centre_code"
        const val KEY_KIND = "machine_kind"
        const val KEY_USER_TOKEN = "user_token"
        const val KEY_USER_NAME = "user_name"
        const val KEY_USER_EMAIL = "user_email"
        const val KEY_USER_ID = "user_id"
        const val KEY_ORIGINAL_BT_NAME = "original_bt_name"
    }
}
