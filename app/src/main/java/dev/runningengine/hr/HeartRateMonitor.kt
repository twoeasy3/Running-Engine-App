package dev.runningengine.hr

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class FoundDevice(val address: String, val name: String, val rssi: Int)

enum class HrStatus { OFF, SCANNING, CONNECTING, CONNECTED, RECONNECTING, NO_PERMISSION, NO_BLUETOOTH }

/**
 * Standard Bluetooth LE Heart Rate Service client (works with chest straps such as HRM-Pro /
 * HRM-Dual / Polar H10, and with watches that "broadcast heart rate" over BLE).
 */
@SuppressLint("MissingPermission")
class HeartRateMonitor(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val _status = MutableStateFlow(HrStatus.OFF)
    val status: StateFlow<HrStatus> = _status.asStateFlow()
    private val _bpm = MutableStateFlow<Int?>(null)
    val bpm: StateFlow<Int?> = _bpm.asStateFlow()
    private val _found = MutableStateFlow<List<FoundDevice>>(emptyList())
    val found: StateFlow<List<FoundDevice>> = _found.asStateFlow()
    @Volatile var lastBeatAt: Long = 0L
        private set

    private var gatt: BluetoothGatt? = null
    private var wantedAddress: String? = null
    private var scanning = false

    /** Latest heart rate if it arrived within the last few seconds. */
    fun freshBpm(maxAgeMs: Long = 5000): Int? =
        if (SystemClock.elapsedRealtime() - lastBeatAt <= maxAgeMs) _bpm.value else null

    fun hasPermissions(): Boolean {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun ready(): Boolean {
        if (adapter == null || !adapter.isEnabled) {
            _status.value = HrStatus.NO_BLUETOOTH
            return false
        }
        if (!hasPermissions()) {
            _status.value = HrStatus.NO_PERMISSION
            return false
        }
        return true
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device
            val name = result.scanRecord?.deviceName ?: runCatching { dev.name }.getOrNull() ?: "Unknown sensor"
            val list = _found.value.filterNot { it.address == dev.address } +
                FoundDevice(dev.address, name, result.rssi)
            _found.value = list.sortedByDescending { it.rssi }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            if (_status.value == HrStatus.SCANNING) _status.value = HrStatus.OFF
        }
    }

    fun startScan() {
        if (!ready() || scanning) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        _found.value = emptyList()
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(HR_SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        scanning = true
        if (gatt == null) _status.value = HrStatus.SCANNING
        handler.postDelayed({ stopScan() }, 20_000)
    }

    fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        if (_status.value == HrStatus.SCANNING) _status.value = HrStatus.OFF
    }

    fun connect(address: String) {
        if (!ready()) return
        stopScan()
        if (wantedAddress == address && gatt != null) return
        closeGatt()
        wantedAddress = address
        val device: BluetoothDevice = try {
            adapter!!.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            return
        }
        _status.value = HrStatus.CONNECTING
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        wantedAddress = null
        handler.removeCallbacksAndMessages(null)
        stopScan()
        closeGatt()
        _bpm.value = null
        _status.value = HrStatus.OFF
    }

    private fun closeGatt() {
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
    }

    private fun scheduleReconnect() {
        val addr = wantedAddress ?: return
        _status.value = HrStatus.RECONNECTING
        handler.postDelayed({
            if (wantedAddress == addr) {
                closeGatt()
                wantedAddress = null
                connect(addr)
                if (_status.value == HrStatus.CONNECTING) _status.value = HrStatus.RECONNECTING
            }
        }, 3000)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> g.discoverServices()
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        _bpm.value = null
                        if (wantedAddress != null) scheduleReconnect() else _status.value = HrStatus.OFF
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                val ch = g.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
                if (ch == null) {
                    g.disconnect()
                    return@post
                }
                g.setCharacteristicNotification(ch, true)
                val cccd = ch.getDescriptor(CCCD) ?: return@post
                val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, value)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = value
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
                _status.value = HrStatus.CONNECTED
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            onMeasurement(value)
        }

        @Deprecated("Used on Android 12 and lower")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                characteristic.value?.let { onMeasurement(it) }
            }
        }
    }

    private fun onMeasurement(v: ByteArray) {
        val bpm = parseHeartRate(v) ?: return
        if (bpm in 25..250) {
            lastBeatAt = SystemClock.elapsedRealtime()
            _bpm.value = bpm
        }
    }

    companion object {
        val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Parses a Heart Rate Measurement characteristic value. */
        fun parseHeartRate(v: ByteArray): Int? {
            if (v.size < 2) return null
            val flags = v[0].toInt()
            return if (flags and 0x01 != 0) {
                if (v.size < 3) null else (v[1].toInt() and 0xff) or ((v[2].toInt() and 0xff) shl 8)
            } else {
                v[1].toInt() and 0xff
            }
        }
    }
}
