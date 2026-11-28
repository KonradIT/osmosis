package dev.konraditurbe.osmosis.ble

/**
 * Per-model camera capabilities, keyed on the BLE manufacturer model id (payload bytes [0:1], LE).
 *
 * Only the datalink UDP port and WiFi security actually vary across the Osmo line — pairing (the
 * "osmo" PIN), the `/v2` HTTP media API, and DJI_/CAM_ file naming are shared. Cells marked
 * [verified] were confirmed on real hardware: **Nano, Action 4, Action 5 Pro, Action 6 and Pocket 3** all
 * browse + download on 9004 (tester-confirmed). Everything else falls back to the most common config
 * (9004 + TCP-7001 poke + WPA2) so an unrecognized DJI Osmo is still *attempted* rather than refused.
 * Still open: the 360 (parked — 360-format files need Mimo anyway).
 */
data class CameraModel(
    val name: String,
    val datalinkPort: Int = 9004,
    val tcpPoke: Boolean = true,
    val wpa3: Boolean = false,
    val verified: Boolean = false,
    // The Pocket 3 has exactly one store — its microSD, always served at `/v2?storage=0`. Pin it there
    // instead of running the handle/HEAD storage resolution (tester-confirmed storage=0 across every
    // session). Other models can carry SD + internal, so they still resolve per file.
    val singleSdStorage: Boolean = false,
    // DJI drones (Mavic, Neo, …) speak the same BLE DUML but differ downstream: their WiFi creds only
    // unlock for the official pairing token ("DJI FLY", not "osmo"), pairing is confirmed by a ~2 s
    // power-button press, and their media API is NOT the camera datalink (see DroneSession, and
    // MEDIA_PROTOCOL.md § "DJI Drone QuickTransfer media offload").
    val isDrone: Boolean = false,
    // djictl's DeviceType where it changes the RTMP livestream frames (pkg/duml/device_type.go):
    // the Action 4 and Action 5 Pro alone get a SetImageStabilization step, and the 5 Pro uses a
    // different device byte in the stream configuration. [DJI_TYPE_NONE] = the shared default layout.
    val djiStreamType: Int = DJI_TYPE_NONE,
    // The camera's device id in DJI's R-SDK, the Osmo GPS Controller protocol GpsService speaks. Only
    // the models that SDK supports have one (https://github.com/dji-sdk/Osmo-GPS-Controller-Demo);
    // null means no GPS sync, and the camera row's swipe menu leaves the GPS tile out.
    val rsdkDeviceId: Int? = null,
    // RTMP livestream over BLE (djictl's flow, see RtmpStreamer) is offered on this model: the Osmo
    // Action 1 through 6, the Pocket 3, 4 and 4 Pro, and their Xtra rebadges, which inherit it from the
    // DJI twin in resolve(). Not the Nano (so not the Atto either), the 360 or the drones.
    val livestream: Boolean = false,
    val legacyAlbum: LegacyActionAlbum? = null,
) {
    enum class LegacyActionAlbum { ACTION_1, ACTION_2, ACTION_3 }

    /** The SetPairingPIN token this device expects: a drone only releases WiFi creds to "DJI FLY". */
    val pairingToken: String get() = if (isDrone) "DJI FLY" else "osmo"

    /** GPS sync over the R-SDK works on this model (see [rsdkDeviceId]). */
    val gpsSync: Boolean get() = rsdkDeviceId != null

    /**
     * The other datalink config to try when [datalinkPort] never answers: the whole line is either
     * 9004 + TCP-7001 poke or 10004 with no poke, so one retry covers the unknown.
     */
    fun alternate(): CameraModel =
        if (datalinkPort == 9004) copy(datalinkPort = 10004, tcpPoke = false, verified = false)
        else copy(datalinkPort = 9004, tcpPoke = true, verified = false)

    companion object {
        val DEFAULT = CameraModel("DJI Osmo camera")
        const val ID_OSMO_NANO = 0x0019
        const val ID_MAVIC_3 = 0x0070  // drone (confirmed on hardware, mfr 7000…)
        const val ID_NEO_2 = 0x007e    // drone (tester scan, mfr 7e00…)

        /** [djiStreamType] for any model whose RTMP frames are djictl's default layout. */
        const val DJI_TYPE_NONE = 0
        const val DJI_TYPE_ACTION4 = 4
        const val DJI_TYPE_ACTION5_PRO = 5

        /**
         * The first Osmo Action. DJI's table folds three classic advert ids into its one product type
         * (40): `0x06`, `0x07` and `0x82`. [BleAdvert] maps the product type to `0x06`; a tester's unit
         * (issue #32, 2026-11-22) advertises the classic `0x82` under company id `0xE5C0`.
         *
         * `0x82` has to be listed: it sits above [DRONE_ID_FLOOR], and unlisted it was taken for an
         * aircraft — `DJI FLY` pairing, no BLE creds, a udp/9003 datalink that never answers. Builds up
         * to 1.3.3 only escaped that because they ignored `0xE5C0` and resolved the camera by name.
         * Offload keeps the camera defaults (9004 + poke, WPA2), which is what those builds listed with.
         *
         * On 1.5.1-action1 the list worked, but `0x02/0x0c` came back `0xe0` on every
         * attempt and `:80` refused connections. Mimo switches this camera's work mode to its
         * TRANSCODE, wire value 7 ([dev.konraditurbe.osmosis.camera.WorkMode.ALBUM_PLAYBACK]).
         */
        private val OSMO_ACTION = CameraModel("Osmo Action", livestream = true, legacyAlbum = LegacyActionAlbum.ACTION_1)

        private val BY_ID: Map<Int, CameraModel> = mapOf(
            0x0006 to OSMO_ACTION,
            0x0007 to OSMO_ACTION,
            0x0082 to OSMO_ACTION,   // hardware-observed: OsmoAction-FB74FD, mfr[cid=e5c0 8200…]
            0x0010 to CameraModel("Osmo Action 2", livestream = true, legacyAlbum = LegacyActionAlbum.ACTION_2),
            0x0012 to CameraModel("Osmo Action 3", livestream = true, legacyAlbum = LegacyActionAlbum.ACTION_3),
            // Tester-confirmed 2026-08-24: pair, BLE creds, a WPA2 AP, datalink on 9004.
            // Thanks to Ave for sending over the golden test files. All verified against the actual hardware.
            // Everything seems to work as expected.
            // PR: https://github.com/KonradIT/osmosis/pull/37
            0x0014 to CameraModel(
                "Osmo Action 4", verified = true, djiStreamType = DJI_TYPE_ACTION4, rsdkDeviceId = 0xFF33,
                livestream = true,
            ),
            // Genuine Action 5 Pro on 9004 — tester-confirmed (grid + download). The Xtra rebrand
            // gets flipped to 10004 by resolve(); see the Xtra note below.
            0x0015 to CameraModel(
                "Osmo Action 5 Pro", verified = true, djiStreamType = DJI_TYPE_ACTION5_PRO, rsdkDeviceId = 0xFF44,
                livestream = true,
            ),
            // 360 stays unverified: only ever scanned, never a successful offload — and its files are
            // 360-format (need Mimo to view), so it's parked regardless of transport.
            0x0017 to CameraModel("Osmo 360", wpa3 = true, rsdkDeviceId = 0xFF66),
            0x0018 to CameraModel("Osmo Action 6", verified = true, rsdkDeviceId = 0xFF55, livestream = true),
            ID_OSMO_NANO to CameraModel("Osmo Nano", verified = true),
            // It DOES broadcast mfr data. This said otherwise, copied from the reverse-engineered
            // Pocket 3 BLE library in reference/, which states it in four places. Our own captures say
            // no: 32 scan hits across TWO different units carry it, every one with model id 0x0020 in
            // the classic field —
            //     58:B8:58:CC:F8:23  mfr[cid=08aa 2000{00,80,c0}58b858ccf823]   31 hits, 5 sessions
            //     E4:7A:2C:78:D1:E9  mfr[cid=08aa 200040e47a2c78d1e9]            2026-08-07
            // (byte 2 cycles 00/40/80/c0 — the top two bits look like a boot counter, and the MAC
            // follows.) Either their macOS BLE stack hid it or older firmware omitted it. Resolving by
            // id works; the name fallback stays for units that genuinely don't advertise.
            // Tester-confirmed on 9004; its _OP3-suffixed
            // naming decodes in full (path + ext + delete handle). Note: rejects 0x53/0x10 (e0) but its
            // AP comes up anyway via the 0x00/0x2b session, so the wake is belt-and-suspenders here.
            0x0020 to CameraModel("Osmo Pocket 3", verified = true, singleSdStorage = true, livestream = true),
            // Tester-confirmed 2026-08-08 on Android 10 (our minSdk): connect, a 45-file internal
            // manifest, playback held, and downloads the tester rated "same or maybe faster than
            // Mimo". Its `0x02/0xdc` reports real capacity, unlike the Nano's. Note it advertises
            // the CLASSIC format while the Pro sibling below uses the newer one — see BleAdvert.
            0x0021 to CameraModel("Osmo Pocket 4", verified = true, livestream = true),
            // Tester-confirmed 2026-08-07 on 9004 + poke: pair, creds, AP, datalink handshake, a
            // 46-file manifest across two stores, playback held, and 43 MB of a clip transferred over
            // /v2. The transfer then died with the AP, not with the protocol — so the datalink config
            // this flag governs really is confirmed, even though no download has yet finished.
            // It advertises the new format (product type 218 / HG224), not a classic model byte.
            0x0022 to CameraModel("Osmo Pocket 4 Pro", verified = true, livestream = true),
            // Drones (MEDIA_PROTOCOL.md §27). The datalink is the SAME handshake as a camera but on
            // **udp/9003** with NO tcp-7001 poke — plus a `0x51/0x02` session-open the cameras don't
            // need, before which the aircraft answers nothing at all.
            //
            // The Mavic 3 is verified end-to-end on hardware: pair, creds, AP, the full paged library
            // with thumbnails, preview and download. The Neo 2 is a tester scan only — never offloaded,
            // port unconfirmed, sharing the drone default until someone tests one.
            ID_MAVIC_3 to CameraModel("Mavic 3", datalinkPort = 9003, tcpPoke = false, isDrone = true, verified = true),
            ID_NEO_2 to CameraModel("DJI Neo 2", datalinkPort = 9003, tcpPoke = false, isDrone = true),
        )

        /**
         * Xtra's shell-company product names for the DJI models they rebadge.
         * Keyed by the shared DJI BLE model id — the Xtra units advertise the *same* id
         * as the DJI original (confirmed on the Edge Pro / `0x0015`).
         */
        private val XTRA_NAMES: Map<Int, String> = mapOf(
            0x0019 to "Xtra Atto",      // rebadged Osmo Nano
            0x0014 to "Xtra Edge",      // rebadged Osmo Action 4
            0x0015 to "Xtra Edge Pro",  // rebadged Osmo Action 5 Pro — the only Xtra we've verified
            0x0020 to "Xtra Muse",      // rebadged Osmo Pocket 3
        )

        /**
         * Resolve by BLE model id, then the local name (the Pocket 3 sends no mfr data), then [brand].
         *
         * **Why brand matters:** the whole Xtra line runs a **10004 / no-poke** datalink, not the
         * DJI-standard 9004 + poke — a rebrand *firmware* change. The Edge Pro advertises the *same*
         * model id `0x0015` as a genuine Action 5 Pro (identical hardware) yet speaks 10004, and
         * decompiling the Xtra app shows its datalink is a **native JNI transport with the port baked
         * in as one global constant** — no per-model logic, no port passed from Java. So *every* Xtra
         * unit (identified hardware-side by its own OUI `EC:9E:EA`) gets 10004/no-poke, while genuine
         * DJI models keep 9004 + poke. If a guess is ever wrong the datalink retries [alternate] and
         * logs which port answered. Only the Edge Pro is hardware-verified; the other Xtra rebadges are
         * attempted-but-untested (no hardware to confirm).
         */
        fun resolve(modelId: Int?, name: String?, brand: Brand = Brand.UNKNOWN): CameraModel {
            val base = byIdOrName(modelId, name)
            if (brand != Brand.XTRA) return base
            val isEdgePro = modelId == 0x0015 || base.name.contains("Action 5")
            // No Xtra is an R-SDK device, even where its DJI twin is: the rebadges get no GPS sync.
            // Livestream carries over from the twin, so every Xtra streams but the Atto (a Nano).
            return base.copy(
                name = XTRA_NAMES[modelId] ?: if (isEdgePro) "Xtra Edge Pro" else "Xtra ${base.name}",
                datalinkPort = 10004, tcpPoke = false, verified = isEdgePro, rsdkDeviceId = null,
            )
        }

        /**
         * Model ids at or above this are treated as aircraft when we don't recognise them.
         *
         * A **guess**, and flagged as one: almost every camera we have seen sits in `0x10`–`0x22`, and
         * both drones we have seen sit at `0x70` and `0x7e`. The exception is the Osmo Action 1 at
         * `0x82`, which is why it is listed in [BY_ID] explicitly — anything listed there wins. It exists because the fallback has to pick
         * *something*, and picking "camera" for an aircraft fails at the very first step — a drone
         * releases its WiFi credentials only for the `DJI FLY` pairing token, so an unknown drone
         * treated as a camera never even gets on its network, and the log says nothing more useful than
         * "no credentials". Guessing "drone" for an unknown id in this range at least gets far enough
         * to be diagnosable.
         *
         * The scan logs the raw manufacturer bytes for every hit, so an unrecognised model can be
         * pinned properly from a single log line and added to [BY_ID].
         */
        private const val DRONE_ID_FLOOR = 0x0040

        private fun byIdOrName(modelId: Int?, name: String?): CameraModel {
            BY_ID[modelId]?.let { return it }
            // An unknown id in the aircraft range: take the drone defaults rather than the camera ones.
            if (modelId != null && modelId >= DRONE_ID_FLOOR) {
                return CameraModel(
                    name = name?.takeIf { it.isNotBlank() }?.let { "DJI drone ($it)" } ?: "DJI drone",
                    datalinkPort = 9003, tcpPoke = false, isDrone = true, verified = false,
                )
            }
            val n = name?.lowercase()?.replace(" ", "").orEmpty()
            // Xtra product names map to their DJI twin (Atto=Nano, Edge=Action 4, Edge Pro=Action 5
            // Pro, Muse=Pocket 3). Matters for the mfr-data-less units (Pocket 3 / Muse) that only
            // resolve by name — a bare "xtra" must NOT fall through to 0x0015 or the Muse reads as an
            // Edge Pro. "edgepro" is tested before "edge" so the Pro isn't swallowed by the Action 4.
            return when {
                n.contains("pocket3") || n.contains("muse") -> BY_ID.getValue(0x0020)
                // "pocket4p" before "pocket4", same reason as "edgepro" before "edge": the Pro's
                // BLE name is OsmoPocket4P-XXXX and would otherwise resolve as a plain Pocket 4.
                n.contains("pocket4p") -> BY_ID.getValue(0x0022)
                n.contains("pocket4") -> BY_ID.getValue(0x0021)
                n.contains("360") -> BY_ID.getValue(0x0017)
                n.contains("nano") || n.contains("atto") -> BY_ID.getValue(0x0019)
                n.contains("action6") -> BY_ID.getValue(0x0018)
                n.contains("action5") || n.contains("edgepro") -> BY_ID.getValue(0x0015)
                n.contains("action4") || n.contains("edge") -> BY_ID.getValue(0x0014)
                n.contains("action3") -> BY_ID.getValue(0x0012)
                n.contains("action2") -> BY_ID.getValue(0x0010)
                n.substringBefore('-') in setOf("osmoaction", "osmoaction1") -> OSMO_ACTION
                else -> DEFAULT.copy(name = name?.takeIf { it.isNotBlank() } ?: DEFAULT.name)
            }
        }
    }
}
