package com.bodytone.emulator.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.bodytone.emulator.EmulatorApp

class MainActivity : ComponentActivity() {

    private var onBluetoothGranted: (() -> Unit)? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    private val bluetoothPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = onBluetoothGranted
        onBluetoothGranted = null
        if (result.values.all { it }) action?.invoke()
        else EmulatorApp.engine.setFtmsEnabled(true)
    }

    private fun requestBluetooth(onGranted: () -> Unit) {
        if (EmulatorApp.engine.hasBluetoothPermissions()) {
            onGranted()
            return
        }
        onBluetoothGranted = onGranted
        bluetoothPermissions.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initial = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (initial.isNotEmpty()) permissions.launch(initial.toTypedArray())
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFFC8102E),
                    secondary = Color(0xFF3A3A3A),
                    tertiary = Color(0xFF1B7F3B)
                )
            ) {
                EmulatorRoot(EmulatorApp.engine, ::requestBluetooth)
            }
        }
    }
}
