package org.bikeble.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.bikeble.discovery.BikeScanner
import org.bikeble.discovery.DeviceIdentity
import org.bikeble.discovery.DiscoveredDevice
import org.bikeble.model.HardwareType
import org.bikeble.session.BikeException
import org.bikeble.session.BlePermissionException
import java.util.UUID

/**
 * [BikeScanner] over [android.bluetooth.le.BluetoothLeScanner].
 *
 * Needs `BLUETOOTH_SCAN` on Android 12+, and `ACCESS_FINE_LOCATION` on Android 11 and below. Apps that
 * associate devices through `CompanionDeviceManager` do not need this class; they receive a
 * `BluetoothDevice` directly (use [identityOf] to read the device identifier from the scan result).
 * The emitted [DiscoveredDevice.platformHandle] is the [android.bluetooth.BluetoothDevice].
 */
@SuppressLint("MissingPermission")
public class AndroidBikeScanner(context: Context) : BikeScanner {
    private val appContext = context.applicationContext

    override fun scan(): Flow<DiscoveredDevice> = callbackFlow {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_SCAN
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (appContext.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            close(BlePermissionException("$permission has not been granted"))
            return@callbackFlow
        }
        val scanner = appContext.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(BikeException("Bluetooth is off or unavailable"))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val identity = identityOf(result) ?: return
                trySend(DiscoveredDevice(identity, result.scanRecord?.deviceName ?: result.device.name, result.rssi, result.device))
            }

            override fun onScanFailed(errorCode: Int) {
                close(BikeException("BLE scan failed with error $errorCode"))
            }
        }
        val filters = HardwareType.entries.map { hw ->
            ScanFilter.Builder().setServiceData(ParcelUuid(UUID.fromString(hw.advertisedUuid)), ByteArray(0)).build()
        }
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    public companion object {
        /** Extracts the device identity from a scan result, or `null` if it is not a bike computer. */
        public fun identityOf(result: ScanResult): DeviceIdentity? {
            val data = result.scanRecord?.serviceData ?: return null
            return DeviceIdentity.fromServiceData(data.mapKeys { it.key.toString() })
        }
    }
}
