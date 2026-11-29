package com.madgooze.fityoub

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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID

class ScaleBluetooth(private val context: Context) {
    var onPacket: ((ByteArray) -> Unit)? = null
    var onStatus: ((String, Boolean) -> Unit)? = null
    var onDevice: ((String) -> Unit)? = null
    var onDisconnect: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = manager.adapter
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val queue = ArrayDeque<ByteArray>()
    private var writing = false
    private var scanning = false

    private val serviceId = UUID.fromString("0000fee0-0000-1000-8000-00805f9b34fb")
    private val writeId = UUID.fromString("0000fee2-0000-1000-8000-00805f9b34fb")
    private val notifyId = UUID.fromString("0000fee4-0000-1000-8000-00805f9b34fb")
    private val cccdId = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val stopScan = Runnable {
        if (writeChar == null && gatt == null) {
            stopScanner()
            status("No scale yet. Stay on it.", true)
        }
    }

    @SuppressLint("MissingPermission")
    fun connect() {
        val radio = adapter
        if (radio == null || !radio.isEnabled) {
            status("Turn Bluetooth on to find the scale.", true)
            return
        }
        stopScanner()
        gatt?.close()
        gatt = null
        writeChar = null
        queue.clear()
        writing = false
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceId)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        radio.bluetoothLeScanner?.startScan(listOf(filter), settings, scanCallback)
        scanning = true
        status("Looking for the scale. Stay on it if the screen is still blank.", false)
        main.removeCallbacks(stopScan)
        main.postDelayed(stopScan, 25_000)
    }

    @SuppressLint("MissingPermission")
    fun close() {
        main.removeCallbacksAndMessages(null)
        stopScanner()
        gatt?.close()
        gatt = null
        writeChar = null
        queue.clear()
        writing = false
    }

    @SuppressLint("MissingPermission")
    fun write(bytes: ByteArray) {
        queue.add(bytes)
        pump()
    }

    @SuppressLint("MissingPermission")
    private fun pump() {
        if (writing) return
        val gatt = gatt ?: return
        val characteristic = writeChar ?: return
        val next = queue.firstOrNull() ?: return
        writing = true
        val type = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val started = if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(characteristic, next, type) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = type
            @Suppress("DEPRECATION")
            characteristic.value = next
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
        if (!started) {
            writing = false
            status("The scale did not accept a command.", false)
        } else if (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
            writing = false
            queue.removeFirstOrNull()
            pump()
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.device.name ?: result.scanRecord?.deviceName ?: ""
            if (name.isNotEmpty() && !name.startsWith("IVC")) return
            stopScanner()
            main.removeCallbacks(stopScan)
            main.post { onDevice?.invoke(name) }
            status("Connecting to the scale.", false)
            gatt = result.device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }

        override fun onScanFailed(errorCode: Int) {
            status("The scan failed ($errorCode).", true)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, statusCode: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                status("Connected. Step on when the scale is awake.", false)
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                writeChar = null
                writing = false
                queue.clear()
                main.post { onDisconnect?.invoke() }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, statusCode: Int) {
            val service = gatt.getService(serviceId)
            val notify = service?.getCharacteristic(notifyId)
            writeChar = service?.getCharacteristic(writeId)
            if (service == null || notify == null || writeChar == null) {
                status("The scale did not offer the expected characteristics.", true)
                return
            }
            gatt.setCharacteristicNotification(notify, true)
            val descriptor = notify.getDescriptor(cccdId)
            if (descriptor == null) {
                status("The scale did not offer notifications.", true)
                return
            }
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(descriptor)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, statusCode: Int) {
            pump()
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            main.post { onPacket?.invoke(value) }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                main.post { onPacket?.invoke(value) }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, statusCode: Int) {
            writing = false
            queue.removeFirstOrNull()
            pump()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanner() {
        if (!scanning) return
        adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        scanning = false
    }

    private fun status(text: String, failed: Boolean) {
        main.post { onStatus?.invoke(text, failed) }
    }
}
