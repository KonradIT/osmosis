package dev.konraditurbe.osmosis.ble

import dev.konraditurbe.osmosis.camera.OffloadStartup
import dev.konraditurbe.osmosis.net.DatalinkProfile

/** A product's capabilities and the preferred connection for the detected brand. */
data class CameraModel(
    val name: String,
    val datalink: DatalinkProfile = DatalinkProfile.DJI_CAMERA,
    val verified: Boolean = false,
    val recognized: Boolean = true,
    val wpa3: Boolean = false,
    /** A single SD store is always served at /v2?storage=0. Other devices resolve it per file. */
    val singleSdStorage: Boolean = false,
    /** The battery push includes the dock, voltage and current fields understood by the status UI. */
    val powerTelemetry: Boolean = false,
    val livestream: Boolean = false,
    /** RTMP configuration and stabilization commands use djictl's device type. */
    val djiStreamType: Int = DJI_TYPE_NONE,
    /** Only devices supported by the DJI GPS controller protocol have an R-SDK id. */
    val rsdkDeviceId: Int? = null,
    val startup: OffloadStartup = OffloadStartup.STANDARD,
) {
    val gpsSync: Boolean get() = rsdkDeviceId != null
    val isDrone: Boolean get() = datalink.isDrone
    val pairingToken: String get() = datalink.pairingToken
    val datalinkPort: Int get() = datalink.port
    val tcpPoke: Boolean get() = datalink.tcpPoke

    companion object {
        val DEFAULT = CameraModel("DJI Osmo camera", recognized = false)
        const val ID_OSMO_NANO = 0x0019
        const val ID_MAVIC_3 = 0x0070

        const val DJI_TYPE_NONE = 0
        const val DJI_TYPE_ACTION4 = 4
        const val DJI_TYPE_ACTION5_PRO = 5

        /** Shared BLE id and hardware features. Verification is independent for each brand. */
        private class Product(
            val dji: CameraModel,
            val alias: String? = null,
            xtraName: String? = null,
            xtraVerified: Boolean = false,
            xtraStartup: OffloadStartup = OffloadStartup.STANDARD,
        ) {
            val xtraAlias = xtraName?.let(::normalize)
            val xtra = if (dji.isDrone) null else dji.copy(
                name = "Xtra ${xtraName ?: dji.name}",
                datalink = DatalinkProfile.XTRA_CAMERA,
                verified = xtraVerified,
                rsdkDeviceId = null,
                startup = xtraStartup,
            )
        }

        // Keys are the classic ids returned by BleAdvert for both advertisement formats.
        private val byId = mapOf(
            0x0006 to Product(CameraModel("Osmo Action", livestream = true)),
            0x0010 to Product(CameraModel("Osmo Action 2", livestream = true), "action2"),
            0x0012 to Product(CameraModel("Osmo Action 3", livestream = true), "action3"),
            0x0014 to Product(
                CameraModel("Osmo Action 4", verified = true, livestream = true,
                    djiStreamType = DJI_TYPE_ACTION4, rsdkDeviceId = 0xFF33),
                "action4", xtraName = "Edge",
            ),
            0x0015 to Product(
                CameraModel("Osmo Action 5 Pro", verified = true, livestream = true,
                    djiStreamType = DJI_TYPE_ACTION5_PRO, rsdkDeviceId = 0xFF44),
                "action5", xtraName = "Edge Pro", xtraVerified = true,
                xtraStartup = OffloadStartup.FAST_CONTROL_FIRST,
            ),
            0x0017 to Product(CameraModel("Osmo 360", wpa3 = true, rsdkDeviceId = 0xFF66), "360"),
            0x0018 to Product(
                CameraModel("Osmo Action 6", verified = true, livestream = true, rsdkDeviceId = 0xFF55),
                "action6",
            ),
            ID_OSMO_NANO to Product(
                CameraModel("Osmo Nano", verified = true, powerTelemetry = true,
                    startup = OffloadStartup.FAST_INTERNAL_FIRST),
                "nano", xtraName = "Atto",
            ),
            0x0020 to Product(
                CameraModel("Osmo Pocket 3", verified = true, singleSdStorage = true, livestream = true),
                "pocket3", xtraName = "Muse", xtraVerified = true,
            ),
            0x0021 to Product(CameraModel("Osmo Pocket 4", verified = true, livestream = true), "pocket4"),
            0x0022 to Product(CameraModel("Osmo Pocket 4 Pro", verified = true, livestream = true), "pocket4p"),
            // Only a confirmed aircraft id may select QuickTransfer and the DJI FLY pairing token.
            ID_MAVIC_3 to Product(CameraModel("Mavic 3", DatalinkProfile.DJI_DRONE, verified = true)),
        )

        private fun normalize(name: String) = name.lowercase().replace(" ", "")

        // Longer aliases win over their prefixes, e.g. Pocket4P and Pocket4, Edge Pro and Edge.
        private val aliases = byId.values.flatMap { product ->
            listOfNotNull(product.alias, product.xtraAlias).map { it to product }
        }.sortedByDescending { it.first.length }

        private val xtraAliases = byId.values.mapNotNull { it.xtraAlias }.toSet()

        /** Match bare product names with the optional BLE suffix, without matching e.g. "Ledger". */
        internal fun hasXtraName(name: String): Boolean =
            normalize(name.substringBefore('-')) in xtraAliases

        private fun byName(name: String): Product? {
            val key = normalize(name)
            return aliases.firstOrNull { (alias, _) -> alias in key }?.second
        }

        internal val scanNames = byId.mapValues { (_, product) -> product.dji.name.replace(" ", "") }

        /** A known id wins even on a renamed camera. Name-only hits use the exact same product. */
        fun resolve(modelId: Int?, name: String?, brand: Brand = Brand.of(null, name)): CameraModel {
            val product = byId[modelId] ?: name?.let(::byName)
            if (brand == Brand.XTRA) {
                return product?.xtra ?: DEFAULT.copy(
                    name = name?.takeIf { it.isNotBlank() } ?: "Xtra camera",
                    datalink = DatalinkProfile.XTRA_CAMERA,
                )
            }
            return product?.dji ?: DEFAULT.copy(name = name?.takeIf { it.isNotBlank() } ?: DEFAULT.name)
        }
    }
}
