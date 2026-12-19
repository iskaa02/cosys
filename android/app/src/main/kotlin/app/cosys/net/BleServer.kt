package app.cosys.net

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelUuid
import android.util.Log
import app.cosys.proto.Crypto
import app.cosys.proto.Pipe
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/**
 * BLE transport: an insecure L2CAP channel (encryption comes from our own handshake), with its PSM published in a
 * GATT characteristic so the Mac can find it. Works when the Mac and phone share no network (the hotspot case).
 */
@SuppressLint("MissingPermission")
class BleServer(private val ctx: Context, private val fingerprint: String, private val onPipe: (Pipe) -> Unit) {
    private val bm = ctx.getSystemService(BluetoothManager::class.java)
    private var socket: BluetoothServerSocket? = null
    private var gatt: BluetoothGattServer? = null
    private var psm = 0
    private val adv = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { Log.w(TAG, "advertise failed $errorCode") }
    }

    fun hasPermissions() = listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        .all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun start(): Boolean {
        val adapter = bm?.adapter ?: return false
        if (!hasPermissions() || !adapter.isEnabled) return false
        return try {
            val s = adapter.listenUsingInsecureL2capChannel()
            socket = s
            psm = s.psm
            openGatt()
            adapter.bluetoothLeAdvertiser?.startAdvertising(
                AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).build(),
                AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE)).setIncludeDeviceName(false).build(),
                adv,
            )
            thread(name = "cosys-ble-accept", isDaemon = true) {
                while (true) {
                    val sock = try { s.accept() } catch (_: IOException) { break }
                    onPipe(Pipe(sock.inputStream, sock.outputStream, "Bluetooth") { sock.close() })
                }
            }
            Log.i(TAG, "BLE L2CAP listening on PSM $psm")
            true
        } catch (e: Exception) {
            Log.w(TAG, "BLE start failed", e); stop(); false
        }
    }

    private fun openGatt() {
        val psmValue = byteArrayOf((psm and 0xff).toByte(), (psm shr 8 and 0xff).toByte())
        val fpValue = Crypto.hex(fingerprint)
        val server = bm.openGattServer(ctx, object : BluetoothGattServerCallback() {
            override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, c: BluetoothGattCharacteristic) {
                val v = when (c.uuid) { PSM_CHAR -> psmValue; FP_CHAR -> fpValue; else -> ByteArray(0) }
                gatt?.sendResponse(device, requestId, 0, offset, v.copyOfRange(minOf(offset, v.size), v.size))
            }
        }) ?: return
        gatt = server
        val svc = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        svc.addCharacteristic(BluetoothGattCharacteristic(PSM_CHAR, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        svc.addCharacteristic(BluetoothGattCharacteristic(FP_CHAR, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        server.addService(svc)
    }

    fun stop() {
        runCatching { bm?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(adv) }
        runCatching { gatt?.close() }
        runCatching { socket?.close() }
        gatt = null; socket = null
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("C05E0001-7A1B-4C6E-9D2A-5E0C05C0FFEE")
        val PSM_CHAR: UUID = UUID.fromString("ABDD3056-28FA-441D-A470-55A75A52553A")
        val FP_CHAR: UUID = UUID.fromString("C05E0002-7A1B-4C6E-9D2A-5E0C05C0FFEE")
        private const val TAG = "CosysBle"
    }
}
