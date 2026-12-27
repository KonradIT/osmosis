package dev.konraditurbe.osmosis.ble

/** The brand selects the camera datalink. A BLE model id can be shared by both brands. */
enum class Brand {
    DJI, XTRA, UNKNOWN;

    companion object {
        const val XTRA_OUI = "EC:9E:EA"

        /** Both brands use the accepted company ids. The Xtra OUI survives a user rename. */
        fun of(address: String?, name: String?, djiCid: Boolean = false): Brand {
            if (address?.startsWith(XTRA_OUI, ignoreCase = true) == true) return XTRA
            val n = name?.lowercase().orEmpty()
            return when {
                n.contains("xtra") || CameraModel.hasXtraName(n) -> XTRA
                djiCid -> DJI
                n.contains("osmo") || n.contains("nano") || n.contains("dji") ||
                    n.contains("pocket") || n.contains("action") -> DJI
                else -> UNKNOWN
            }
        }
    }
}
