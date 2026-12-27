package dev.konraditurbe.osmosis.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings

/**
 * Classify in software so a scan without manufacturer data can still match by OUI or name.
 *
 * **Non-matching devices are never logged.** A scan with no hardware filter sees the whole room, and
 * this log is a file we ask testers to send us: one real run came back listing a neighbour's TV, a
 * named phone, smart bulbs and room names, each with its MAC. None of that is ours to collect, and
 * the diagnostic it was there for — "is BLE actually working?" — is answered just as well by a
 * count. If an unexpectedly-named camera ever needs finding, the count says the radio saw devices
 * and the fix belongs in [Brand]/[CameraModel] name matching, not in a log of the tester's home.
 */
@SuppressLint("MissingPermission")
class OsmoScanner(
    private val adapter: BluetoothAdapter,
    private val listener: Listener,
) {
    interface Listener {
        fun onLog(s: String)
        fun onHit(device: BluetoothDevice, rssi: Int, name: String?, brand: Brand, modelId: Int?)
    }

    private var scanning = false
    private var results = CameraScanResults()

    fun isScanning() = scanning

    fun start() {
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            listener.onLog("Scan: no LE scanner (is Bluetooth on?)")
            return
        }
        results = CameraScanResults()
        scanning = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, cb)
        listener.onLog("Scan: started")
    }

    fun stop() {
        if (!scanning) return
        scanning = false
        try {
            adapter.bluetoothLeScanner?.stopScan(cb)
        } catch (_: Exception) {
        }
        listener.onLog("Scan: stopped (${results.otherCount} other BLE device(s) seen, not logged)")
    }

    private val cb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device
            val address = dev.address
            if (results.complete(address)) return

            val rec = result.scanRecord
            val msd = rec?.manufacturerSpecificData
            var cid: Int? = null
            var payload: ByteArray? = null
            if (msd != null) {
                for (i in 0 until msd.size()) {
                    if (!BleConstants.isDjiCompanyId(msd.keyAt(i))) continue
                    payload = msd.valueAt(i) ?: continue
                    cid = msd.keyAt(i)
                }
            }

            val decoded = payload?.let(BleAdvert::decode)
            val hit = results.record(address, rec?.deviceName ?: safeName(dev), decoded) ?: return
            val modelGuess = when {
                hit.modelId != null -> BleConstants.MODEL_NAMES[hit.modelId] ?: "unknown(0x%04x)".format(hit.modelId)
                decoded?.newFormat == true -> "unknown(productType=${decoded.rawProductType})"
                else -> "?"
            }
            val mfr = payload?.let { data ->
                "  mfr[cid=%04x %s]".format(cid, data.joinToString("") { "%02x".format(it) })
            }.orEmpty()
            listener.onLog(
                "HIT [${hit.brand}] $address rssi=${result.rssi} name=${hit.name ?: "?"} model=$modelGuess$mfr"
            )
            listener.onHit(dev, result.rssi, hit.name, hit.brand, hit.modelId)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            listener.onLog("Scan: FAILED code=$errorCode")
        }
    }

    private fun safeName(dev: BluetoothDevice): String? = try {
        dev.name
    } catch (_: SecurityException) {
        null
    }
}
