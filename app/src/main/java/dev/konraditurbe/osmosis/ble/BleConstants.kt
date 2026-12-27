package dev.konraditurbe.osmosis.ble

import java.util.UUID

object BleConstants {
    val SERVICE_FFF0: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val CHAR_FFF4: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")
    val CHAR_FFF5: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // DJI BLE manufacturer company IDs. On the wire the id is little-endian (AA 08 / AA F7),
    // so Android's SparseArray key is 0x08AA / 0xF7AA.
    const val DJI_COMPANY_ID = 0x08AA
    const val DJI_COMPANY_ID_ALT = 0xF7AA
    // A second DJI id (wire C0 E5), used by the older Osmo Pocket generation — a public teardown of
    // that dock logs it as "Reserved ID <0xE5C0>", and it is not a Bluetooth SIG assignment at all
    // (the registry tops out around 0x10F4). No device we've scanned uses it; matching it costs
    // nothing and stops one showing up as an unnamed "other".
    const val DJI_COMPANY_ID_E5C0 = 0xE5C0

    fun isDjiCompanyId(cid: Int): Boolean =
        cid == DJI_COMPANY_ID || cid == DJI_COMPANY_ID_ALT || cid == DJI_COMPANY_ID_E5C0

    // The scan log can name unsupported devices without enabling a connection profile for them.
    val MODEL_NAMES = CameraModel.scanNames + (0x007e to "Neo2")
}
