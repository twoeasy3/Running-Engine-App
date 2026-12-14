package dev.runningengine.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import dev.runningengine.run.RunController
import dev.runningengine.run.RunMode
import dev.runningengine.run.RunService

class MainActivity : ComponentActivity() {
    private lateinit var controller: RunController
    private var afterBluetooth: (() -> Unit)? = null

    private val runPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine) {
            RunService.start(this)
        } else {
            Toast.makeText(this, "Precise location is needed to measure your speed.", Toast.LENGTH_LONG).show()
        }
    }

    private val btPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) afterBluetooth?.invoke()
        else Toast.makeText(this, "Bluetooth permission is needed for heart-rate sensors.", Toast.LENGTH_LONG).show()
        afterBluetooth = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller = RunController.get(this)

        setContent {
            RunningEngineTheme {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = tab == 0, onClick = { tab = 0 },
                                icon = { Icon(Icons.Filled.DirectionsRun, null) }, label = { Text("Run") },
                            )
                            NavigationBarItem(
                                selected = tab == 1, onClick = { tab = 1 },
                                icon = { Icon(Icons.Filled.GraphicEq, null) }, label = { Text("Engines") },
                            )
                            NavigationBarItem(
                                selected = tab == 2, onClick = { tab = 2 },
                                icon = { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings") },
                            )
                        }
                    },
                ) { padding ->
                    Box(Modifier.padding(padding)) {
                        when (tab) {
                            0 -> RunScreen(controller, onStartRun = ::startRun, onStopRun = { RunService.stop(this@MainActivity) })
                            1 -> EnginesScreen(controller)
                            else -> SettingsScreen(controller, requestBluetooth = ::withBluetooth)
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Test drive is only while the app is on screen; real runs live in the foreground service.
        if (controller.state.value.mode == RunMode.TEST_DRIVE && !isChangingConfigurations) controller.stopTestDrive()
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun startRun() {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) wanted += Manifest.permission.POST_NOTIFICATIONS
        val s = controller.settings.value
        if (s.useHeartRate && s.hrDeviceAddress != null) wanted += bluetoothPermissions()
        val missing = wanted.distinct().filterNot(::granted)
        if (missing.isEmpty()) RunService.start(this) else runPermissions.launch(missing.toTypedArray())
    }

    private fun withBluetooth(action: () -> Unit) {
        val missing = bluetoothPermissions().filterNot(::granted)
        if (missing.isEmpty()) {
            action()
        } else {
            afterBluetooth = action
            btPermissions.launch(missing.toTypedArray())
        }
    }
}
