package dev.konraditurbe.osmosis.net

/** The UDP endpoint and its setup travel together, including on a handshake retry. */
enum class DatalinkProfile(val port: Int, val tcpPokePort: Int? = null) {
    DJI_CAMERA(9004, tcpPokePort = 7001),
    XTRA_CAMERA(10004),
    DJI_DRONE(9003);

    val tcpPoke: Boolean get() = tcpPokePort != null
    val isDrone: Boolean get() = this == DJI_DRONE
    val pairingToken: String get() = if (isDrone) "DJI FLY" else "osmo"

    /** Only cameras share a protocol across two ports. QuickTransfer binds 9003 at both ends. */
    val alternate: DatalinkProfile?
        get() = when (this) {
            DJI_CAMERA -> XTRA_CAMERA
            XTRA_CAMERA -> DJI_CAMERA
            DJI_DRONE -> null
        }
}
