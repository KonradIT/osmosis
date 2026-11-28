package dev.konraditurbe.osmosis.camera

/**
 * The camera work mode: DUML `0x02/0x10` **SetMode** and `0x02/0x11` **GetMode**.
 *
 * This is how the older Osmo generation switches what the camera is doing. The constants are the
 * one-byte wire values, named after DJI Fly's DataCameraGetMode.MODE.
 *
 * DJI Mimo's album calls `DJICameraAC101ModeInfo.H2(CameraWorkMode.TRANSCODE)` on an Osmo Action 1,
 * not the `0x02/0x0c` playback entry that the newer cameras use. Mimo's own `CameraWorkMode` numbers
 * differ from Fly's names: its TRANSCODE is **7**, Fly's [NEW_PLAYBACK], and its 3 is MEDIA_DOWNLOAD.
 * Retail AC101 V01.10.00.40 agrees. `DjiMsgCameraWorkModeSet` maps wire 7 to the camera's transcoded
 * playback mode (`DjiXcodePbModeBackLCDInUse`, "can't switch to xcodepb"), the mode that starts the
 * task `0x02/0x7b` queues its clip for. Wire 3 maps to the file transcoder instead, where `0x02/0x7b`
 * is acknowledged and nothing plays (issue #32, 2026-11-28). Wire 5 and 6 are acknowledged and ignored.
 * Testers saw the camera refuse HTTP in each tested mode.
 *
 * The camera also reports its mode unprompted, at byte 4 of the `0x02/0x80` status push (Fly's
 * `DataCameraGetPushStateInfo.getMode` reads `get(4, 1)`), so a switch can be confirmed without polling.
 */
object WorkMode {
    const val TAKE_PHOTO = 0
    const val RECORD = 1
    const val PLAYBACK = 2
    const val TRANSCODE = 3
    const val TUNING = 4
    const val SAVE_POWER = 5
    const val DOWNLOAD = 6
    const val NEW_PLAYBACK = 7
    const val BROADCAST = 8

    /** The mode an Action 1 plays an album clip in: Mimo's `CameraWorkMode.TRANSCODE`. */
    const val ALBUM_PLAYBACK = NEW_PLAYBACK

    fun name(mode: Int?): String = when (mode) {
        null -> "unknown"
        TAKE_PHOTO -> "TAKE_PHOTO"
        RECORD -> "RECORD"
        PLAYBACK -> "PLAYBACK"
        TRANSCODE -> "TRANSCODE"
        TUNING -> "TUNING"
        SAVE_POWER -> "SAVE_POWER"
        DOWNLOAD -> "DOWNLOAD"
        NEW_PLAYBACK -> "NEW_PLAYBACK"
        BROADCAST -> "BROADCAST"
        else -> "0x%02x".format(mode)
    }

    /** `0x02/0x10` body: the mode, one byte. */
    fun setPayload(mode: Int): ByteArray = byteArrayOf(mode.toByte())

    /**
     * The mode in a `0x02/0x11` reply, or null when the reply is not a success.
     *
     * The reply is `[status][mode]`. Fly's `DataCameraGetMode.getMode` reads index 0 of its received
     * data, but Fly's `DataBase` has already split the status byte off by then. Our `findReply` hands
     * back the whole payload, status included, the same way `0x02/0x0c`'s reply is read.
     */
    fun parseGetReply(reply: ByteArray?): Int? {
        if (reply == null || reply.size < 2 || reply[0].toInt() != 0) return null
        return reply[1].toInt() and 0xFF
    }
}
