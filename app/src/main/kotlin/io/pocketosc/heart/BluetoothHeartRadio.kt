package io.pocketosc.heart

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.io.Closeable
import java.util.UUID

internal val heartPermissions get() = if (Build.VERSION.SDK_INT >= 31) {
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
} else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private val serviceId = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
private val measurementId = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
private val configurationId = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

/** Permissions are checked before each operation. A mid-session revocation closes the operation. */
@SuppressLint("MissingPermission")
internal class BluetoothHeartRadio(private val context: Context) : HeartRadio {
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    override fun unavailable(): HeartStatus? = try {
        when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) ||
                adapter == null -> HeartStatus.UNSUPPORTED
            heartPermissions.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } ->
                HeartStatus.PERMISSION
            adapter?.isEnabled != true -> HeartStatus.BLUETOOTH_OFF
            Build.VERSION.SDK_INT < 31 && context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true ->
                HeartStatus.LOCATION_OFF
            else -> null
        }
    } catch (_: SecurityException) {
        HeartStatus.PERMISSION
    } catch (_: RuntimeException) {
        HeartStatus.UNSUPPORTED
    }

    override fun scan(found: (HeartRadio.Device) -> Unit, failed: () -> Unit): Closeable {
        val scanner = checkNotNull(adapter?.bluetoothLeScanner)
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceId)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val seen = mutableSetOf<BluetoothDevice>()
        var closed = false
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                if (closed || !result.isConnectable || seen.size >= 24 || !seen.add(device)) return
                val name = result.scanRecord?.deviceName?.filterNot { it.isISOControl() }?.trim()?.take(48)
                val suffix = device.address.takeLast(5)
                found(Sensor(device, listOfNotNull(name?.ifBlank { null }, suffix).joinToString(" · ")))
            }

            override fun onScanFailed(errorCode: Int) {
                main.post { if (!closed) failed() }
            }
        }
        scanner.startScan(listOf(filter), settings, callback)
        return Closeable {
            closed = true
            seen.clear()
            runCatching { scanner.stopScan(callback) }
        }
    }

    private inner class Sensor(private val device: BluetoothDevice, override val label: String) : HeartRadio.Device {
        @Suppress("DEPRECATION")
        override fun connect(measurement: (Int?) -> Unit, lost: () -> Unit): Closeable {
            val callback = Subscription(measurement, lost)
            val gatt = checkNotNull(if (Build.VERSION.SDK_INT >= 37) {
                val settings = BluetoothGattConnectionSettings.Builder().setAutoConnectEnabled(false)
                    .setTransport(BluetoothDevice.TRANSPORT_LE).build()
                device.connectGatt(settings, context.mainExecutor, callback)
            } else device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE))
            return Closeable {
                callback.closed = true
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
            }
        }
    }

    private inner class Subscription(
        private val measurement: (Int?) -> Unit, private val lost: () -> Unit
    ) : BluetoothGattCallback() {
        var closed = false
        private var subscribed = false

        private fun step(action: () -> Boolean) {
            main.post {
                if (!closed && !runCatching(action).getOrDefault(false)) lost()
            }
        }

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            step {
                status == BluetoothGatt.GATT_SUCCESS && when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> gatt.discoverServices()
                    BluetoothProfile.STATE_CONNECTING -> true
                    else -> false
                }
            }
        }

        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            step {
                if (status != BluetoothGatt.GATT_SUCCESS) return@step false
                val rate = gatt.getService(serviceId)?.getCharacteristic(measurementId) ?: return@step false
                val descriptor = rate.getDescriptor(configurationId) ?: return@step false
                if (rate.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 ||
                    !gatt.setCharacteristicNotification(rate, true)) return@step false
                val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
                } else {
                    descriptor.setValue(enable) && gatt.writeDescriptor(descriptor)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            step {
                subscribed = status == BluetoothGatt.GATT_SUCCESS && descriptor.uuid == configurationId &&
                    descriptor.characteristic.uuid == measurementId
                subscribed
            }
        }

        @Deprecated("For Android 12 and earlier")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                onCharacteristicChanged(gatt, characteristic, characteristic.value ?: byteArrayOf())
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) {
            if (characteristic.uuid != measurementId || characteristic.service?.uuid != serviceId) return
            val bpm = heartRate(value)
            main.post { if (!closed && subscribed) measurement(bpm) }
        }
    }
}
