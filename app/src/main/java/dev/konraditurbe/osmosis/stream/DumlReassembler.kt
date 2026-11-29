package dev.konraditurbe.osmosis.stream

import dev.konraditurbe.osmosis.duml.DjiCrc
import dev.konraditurbe.osmosis.duml.DjiMessage

/**
 * Reassembles DUML frames from raw notification bytes. [dev.konraditurbe.osmosis.ble.GattClient]
 * parses one notification at a time, so a frame split across two (or two frames sharing one) is
 * unreadable without this. Feed it everything; it returns the frames that are complete and holds
 * the remainder until the next notification completes them.
 */
internal class DumlReassembler {
    private var carry = ByteArray(0)

    /** True while the start of a frame waits for the notifications that complete it. */
    val holding: Boolean get() = carry.isNotEmpty()

    fun feed(raw: ByteArray): List<DjiMessage> {
        val buf = carry + raw
        val out = mutableListOf<DjiMessage>()
        var off = 0
        while (true) {
            // Resync past any leading byte that is not a start-of-frame.
            while (off < buf.size && (buf[off].toInt() and 0xFF) != 0x55) off++
            if (off + 4 > buf.size) break
            // A 0x55 inside a payload is not a frame start. Check the header before trusting its length:
            // waiting on a false start's length, or stopping at a frame that fails its CRC, held every
            // frame behind it until 512 bytes had piled up.
            val len = buf[off + 1].toInt() and 0xFF
            val headerOk = len >= 13 && buf[off + 2].toInt() == 0x04 &&
                DjiCrc.computeCrc8(buf.copyOfRange(off, off + 3)) == (buf[off + 3].toInt() and 0xFF)
            if (!headerOk) { off++; continue }
            if (off + len > buf.size) break
            val frame = runCatching { DjiMessage.fromBytes(buf.copyOfRange(off, off + len)) }.getOrNull()
            if (frame == null) { off++; continue }
            out += frame
            off += len
        }
        carry = if (off >= buf.size) ByteArray(0) else buf.copyOfRange(off, buf.size)
        // Never grow without a resync: a stream of noise would otherwise pin the buffer forever.
        if (carry.size > 512) carry = ByteArray(0)
        return out
    }
}
