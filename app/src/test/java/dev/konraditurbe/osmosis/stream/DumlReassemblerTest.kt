package dev.konraditurbe.osmosis.stream

import dev.konraditurbe.osmosis.duml.DjiMessage
import dev.konraditurbe.osmosis.duml.OsmoCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera's BLE notifications are not one-frame-each: a frame can be split across two, or two
 * can share one. Reading payloads out of a frame the reassembler had to stitch is the only way
 * to tell this works without hardware.
 */
class DumlReassemblerTest {

    private val frame = OsmoCommands.startStream()

    @Test
    fun `one complete frame passes through untouched`() {
        val out = DumlReassembler().feed(frame)
        assertEquals(1, out.size)
        assertEquals(frame.toList(), (out[0].encode()).toList())
    }

    @Test
    fun `a frame split across two notifications is stitched back together`() {
        val r = DumlReassembler()
        val cut = frame.size / 2
        assertTrue(r.feed(frame.copyOfRange(0, cut)).isEmpty())
        val out = r.feed(frame.copyOfRange(cut, frame.size))
        assertEquals(1, out.size)
        assertEquals(frame.toList(), out[0].encode().toList())
    }

    @Test
    fun `two frames in one notification both come out`() {
        val r = DumlReassembler()
        val out = r.feed(OsmoCommands.prepareLiveStreamStage1() + OsmoCommands.stopStream())
        assertEquals(2, out.size)
        assertEquals(0xE1, out[0].cmdId)
        assertEquals(listOf(0x01, 0x01, 0x1A, 0x00, 0x01, 0x02), out[1].payload.map { it.toInt() and 0xFF })
    }

    @Test
    fun `leading garbage is skipped up to the next start-of-frame byte`() {
        val out = DumlReassembler().feed(byteArrayOf(0x00, 0x11, 0x22) + frame)
        assertEquals(1, out.size)
        assertEquals(frame.toList(), out[0].encode().toList())
    }

    @Test
    fun `noise alone yields nothing and does not grow without bound`() {
        val r = DumlReassembler()
        repeat(10) { assertTrue(r.feed(ByteArray(100) { 0x11.toByte() }).isEmpty()) }
        assertTrue(r.feed(frame).isNotEmpty())
    }

    // An Osmo Action 1 notifies in 20-byte pieces after agreeing to MTU 517 (#32). Its first
    // notification after pairing was the head of a 53-byte frame from the camera to the app.
    @Test
    fun `a 53-byte frame in Action 1 sized pieces comes out once the last piece lands`() {
        val push = DjiMessage(target = 0x0201, id = 0x0410, type = 0x060500, payload = ByteArray(40) { it.toByte() }).encode()
        assertEquals(53, push.size)
        val r = DumlReassembler()
        assertTrue(r.feed(push.copyOfRange(0, 20)).isEmpty())
        assertTrue(r.holding)
        assertTrue(r.feed(push.copyOfRange(20, 40)).isEmpty())
        val out = r.feed(push.copyOfRange(40, 53))
        assertEquals(1, out.size)
        assertEquals(push.toList(), out[0].encode().toList())
        assertFalse(r.holding)
    }

    @Test
    fun `a start byte inside garbage does not hold back the frame after it`() {
        // 0x55 0x40 claims a 64-byte frame, longer than everything fed here. Waiting on that length
        // used to sit on the real frame until 512 bytes had piled up.
        val r = DumlReassembler()
        val out = r.feed(byteArrayOf(0x55, 0x40, 0x00, 0x00) + frame)
        assertEquals(1, out.size)
        assertEquals(frame.toList(), out[0].encode().toList())
        assertFalse(r.holding)
    }

    @Test
    fun `a frame that fails its CRC does not block the next one`() {
        val broken = OsmoCommands.prepareLiveStreamStage1().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val out = DumlReassembler().feed(broken + OsmoCommands.stopStream())
        assertEquals(1, out.size)
        assertEquals(OsmoCommands.stopStream().toList(), out[0].encode().toList())
    }

    @Test
    fun `nothing is held after noise without a start byte`() {
        val r = DumlReassembler()
        assertTrue(r.feed(byteArrayOf(0x01, 0x02, 0x03)).isEmpty())
        assertFalse(r.holding)
    }
}
