package dev.konraditurbe.osmosis.dcf

import dev.konraditurbe.osmosis.core.AlbumJpeg
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.duml.DjiCrc
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ActionFileTransferTest {
    private val session = 0x9dea
    private val transferId = 0x12
    private val original = ByteArray(1200) { it.toByte() }.also { "ftyp".toByteArray().copyInto(it, 4) }
    private val file = CameraFile("DCIM/100MEDIA/DJI_0540.MP4", "", fileIndex = 0x64021c,
        sizeBytes = original.size.toLong(), mediaType = 3)
    private val out = ByteArrayOutputStream()
    private val sent = mutableListOf<ByteArray>()

    private fun little(n: Int): ByteBuffer = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun frame(kind: Int, seq: Int, body: ByteArray, last: Boolean = false,
                      id: Int = transferId): ByteArray {
        val length = body.size + 23
        val b = little(length)
        b.put(0x55).putShort((0x400 or length).toShort())
        b.put(DjiCrc.computeCrc8(b.array().copyOf(3)).toByte()).putShort(0x0201).putShort(1)
        b.put(0).put(0).put(0x27).put(0x4a).put(kind.toByte())
        b.putShort((body.size + 10 or if (last) 0x1000 else 0).toShort())
        b.putShort(id.toShort()).putInt(seq).put(body)
        b.putShort(DjiCrc.computeCrc16(b.array().copyOf(length - 2)).toShort())
        return b.array()
    }

    private fun packet(seq: Int, body: ByteArray, sid: Int = session): ByteArray {
        val b = little(20 + body.size)
        b.putShort((0x8000 or b.capacity()).toShort()).putShort(sid.toShort()).putShort(seq.toShort()).put(3)
        b.put(b.array().take(7).fold(0) { a, v -> a xor v.toInt() }.toByte())
        b.position(20)
        b.put(body)
        return b.array()
    }

    private fun first(data: ByteArray, index: Long = file.fileIndex, size: Int = original.size) =
        little(13 + data.size).putInt(0).putInt(size + 13).putInt(index.toInt()).put(0).put(data).array()

    private fun run(vararg packets: ByteArray, offset: Long = 0, jpeg: AlbumJpeg? = null): Boolean {
        var received = false
        return ActionFileTransfer(file, offset, transferId, out, jpeg) {}.run(session, { sent.add(it) },
            receive = { received = true; packets.toList() }, ackWindow = {}, connected = { !received }, log = {})
    }

    @Test fun `original query matches the captured shape and addresses the listed segment and resume offset`() {
        val request = ActionFileTransfer(file.copy(segmentIndex = 3, sizeBytes = 0xf0001111L), 0x81234567L, transferId, out) {}.request()
        assertArrayEquals(bytes("4a2030101200000000001c0264000100000067452381ffffffff000000000300" +
            "00000000000000000000000000000000"), request)
    }

    @Test fun `JPEG requests keep the segment and use the returned rendition length for a video`() {
        val jpeg = bytes("ffd8ffe000104a4649460001ffd9")
        for (kind in AlbumJpeg.values()) {
            out.reset()
            val request = ActionFileTransfer(file.copy(segmentIndex = 3), 0, transferId, out, kind) {}.request()
            assertEquals(kind.subtype, request[16].toInt())
            assertEquals(3, request[30].toInt())
            assertEquals(-1, ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN).getInt(22))
            assertTrue(run(packet(8, frame(0x21, 0, first(jpeg.copyOf(6), size = jpeg.size))),
                packet(16, frame(0x21, 1, jpeg.copyOfRange(6, jpeg.size), last = true)), jpeg = kind))
            assertArrayEquals(jpeg, out.toByteArray())
        }
    }

    @Test fun `a JPEG request rejects a returned MP4 or excessive or incomplete JPEG`() {
        val kind = AlbumJpeg.SCREEN
        val jpeg = bytes("ffd8ffe0ffd9")
        assertFalse(run(packet(8, frame(0x21, 0, first(original.take(64).toByteArray()))), jpeg = kind))
        assertFalse(run(packet(8, frame(0x21, 0, first(jpeg, size = kind.maxBytes.toInt() + 1))), jpeg = kind))
        assertFalse(run(packet(8, frame(0x21, 0, first(jpeg, size = 7), last = true)), jpeg = kind))
        assertEquals(0, out.size())
    }

    @Test fun `the thirteen-byte reply header cannot overflow the camera's range length`() {
        val huge = file.copy(sizeBytes = 0xffffffffL)
        val first = ActionFileTransfer(huge, 0, transferId, out) {}
        assertEquals(0xfffffff2L, first.endOffset)
        assertEquals(-14, ByteBuffer.wrap(first.request()).order(ByteOrder.LITTLE_ENDIAN).getInt(22))
        val tail = ActionFileTransfer(huge, first.endOffset, transferId + 1, out) {}
        assertEquals(huge.sizeBytes, tail.endOffset)
        assertEquals(-1, ByteBuffer.wrap(tail.request()).order(ByteOrder.LITTLE_ENDIAN).getInt(22))
    }

    @Test fun `a state frame requests only the missing chunk before releasing the transfer`() {
        val opening = frame(0x21, 0, first(original.copyOf(600)))
        val middle = frame(0x21, 1, original.copyOfRange(600, 900))
        val end = frame(0x21, 2, original.copyOfRange(900, 1200), last = true)
        var receives = 0
        val done = ActionFileTransfer(file, 0, transferId, out) {}.run(session, { sent.add(it) },
            receive = {
                if (receives++ == 0) {
                    Thread.sleep(275) // the camera's state arrives after the ACK rate limit
                    listOf(packet(8, opening + end + frame(0x23, 0, byteArrayOf())))
                } else listOf(packet(16, middle))
            }, ackWindow = {}, connected = { receives < 2 }, log = {})
        assertTrue(done)
        assertArrayEquals(bytes("4a02171012000000000001000000010100000001000000"), sent[1])
        assertArrayEquals(original, out.toByteArray())
    }

    @Test fun `split and reordered frames are written exactly once and released`() {
        val opening = frame(0x21, 0, first(original.copyOf(600)))
        val middle = frame(0x21, 1, original.copyOfRange(600, 900))
        val end = frame(0x21, 2, original.copyOfRange(900, 1200), last = true)
        val corrupt = middle.copyOf().apply { this[40] = 99 }
        // A frame crosses an envelope boundary at the sequence-number wrap. Two envelopes share UDP.
        assertTrue(run(packet(0xfff8, opening.copyOf(56)) + packet(0, opening.copyOfRange(56, opening.size)),
            packet(8, end + corrupt), packet(16, end), packet(24, middle)))
        assertArrayEquals(original, out.toByteArray())
        assertArrayEquals(bytes("4a240e1012000000000001000000"), sent.last())
    }

    @Test fun `a frame split across two envelopes is rebuilt once and marked as carried`() {
        val opening = frame(0x21, 0, first(original.copyOf(600)))
        val small = frame(0x21, 1, original.copyOfRange(600, 700))
        val stream = opening + small
        val seen = mutableListOf<Pair<Int, Boolean>>()
        val frames = AlbumFrames(session)
        frames.frames(packet(8, stream.copyOf(opening.size + 40))) { f, carried -> seen += f.size to carried }
        frames.frames(packet(16, stream.copyOfRange(opening.size + 40, stream.size))) { f, carried -> seen += f.size to carried }
        assertEquals(listOf(opening.size to false, small.size to true), seen)
    }

    @Test fun `a resumed response must describe the remaining range`() {
        val tail = original.copyOfRange(900, 1200)
        assertFalse(run(packet(8, frame(0x21, 0, first(tail), last = true)), offset = 900))
        assertEquals(0, out.size())
        assertTrue(run(packet(8, frame(0x21, 0, first(tail, size = 300), last = true)), offset = 900))
        assertArrayEquals(tail, out.toByteArray())
    }

    @Test fun `wrong session transfer id index or signature cannot publish bytes`() {
        val data = original.copyOf(100)
        val valid = frame(0x21, 0, first(data))
        assertFalse(run(packet(8, valid, sid = session - 1), packet(16, frame(0x21, 0, first(data), id = 9)),
            packet(24, frame(0x21, 0, first(data, index = file.fileIndex + 1)))))
        assertFalse(run(packet(8, frame(0x21, 0, first(ByteArray(100))))))
        assertEquals(0, out.size())
        assertEquals(2, sent.count { it[1] == 0x24.toByte() })
    }

    @Test fun `a premature final fragment leaves only the validated contiguous prefix for resume`() {
        assertFalse(run(packet(8, frame(0x21, 0, first(original.copyOf(100)))),
            packet(16, frame(0x21, 1, original.copyOfRange(100, 150), last = true))))
        assertArrayEquals(original.copyOf(100), out.toByteArray())
    }

    /** Deliver [packets] once, then silence, with short timeouts so a stall ends the run quickly. */
    private fun ActionFileTransfer.runOnce(packets: List<ByteArray>, afterRelease: List<ByteArray> = emptyList(),
                                           later: List<ByteArray> = emptyList(),
                                           log: (String) -> Unit = {}): Boolean {
        startTimeoutNs = 50_000_000L
        stallTimeoutNs = 50_000_000L
        settleQuietNs = 30_000_000L
        var receives = 0
        var lateSent = false
        var releaseSeen = false
        return run(session, { sent.add(it); if (it[1] == 0x24.toByte()) releaseSeen = true },
            receive = {
                when {
                    receives++ == 0 -> packets
                    receives == 2 -> later
                    releaseSeen && !lateSent -> { lateSent = true; afterRelease }
                    else -> emptyList()
                }
            }, ackWindow = {}, connected = { true }, log = log)
    }

    // Chunk 1 never arrives: the hardware failure in issue #32, where the camera never resent it.
    private val holed = listOf(packet(8, frame(0x21, 0, first(original.copyOf(600))) +
        frame(0x21, 2, original.copyOfRange(900, 1200), last = true)))

    @Test fun `an unfilled hole stops the transfer as stalled at the contiguous end`() {
        val t = ActionFileTransfer(file, 0, transferId, out) {}
        assertFalse(t.runOnce(holed))
        assertTrue(t.stalled)
        assertEquals(600L, t.contiguousEnd)
        assertArrayEquals(original.copyOf(600), out.toByteArray())
    }

    @Test fun `a stall reports what the camera sent while it waited`() {
        val logs = mutableListOf<String>()
        val stray = packet(16, frame(0x21, 7, ByteArray(20), id = transferId + 5))
        assertFalse(ActionFileTransfer(file, 0, transferId, out) {}.runOnce(holed, later = listOf(stray),
            log = { logs += it }))
        val stop = logs.single { "stopped at 600/1200" in it }
        assertTrue(stop, "since chunk 0: 1 datagram, 1 frame of transfer ${transferId + 5}" in stop)
    }

    @Test fun `a released transfer is waited out and a late copy of its missing chunk is reported`() {
        val logs = mutableListOf<String>()
        val late = packet(16, frame(0x21, 1, original.copyOfRange(600, 900)))
        assertFalse(ActionFileTransfer(file, 0, transferId, out) {}.runOnce(holed, afterRelease = listOf(late),
            log = { logs += it }))
        val settled = logs.single { it.startsWith("datalink: released transfer $transferId:") }
        assertTrue(settled, "1 more frame for it" in settled)
        assertTrue(settled, "chunk 1 arrived after the transfer had given up on it" in settled)
        // Released, not resumed: the late chunk is not written, so the restart offset stays put.
        assertArrayEquals(original.copyOf(600), out.toByteArray())
    }

    @Test fun `an unanswered request is released and logged as silent`() {
        val logs = mutableListOf<String>()
        assertFalse(ActionFileTransfer(file, 0, transferId, out) {}.runOnce(emptyList(), log = { logs += it }))
        assertTrue(logs.joinToString("\n"), logs.any { "since the request: 0 datagrams" in it })
        assertTrue(logs.joinToString("\n"), logs.any { "released transfer $transferId: none of its frames" in it })
    }

    @Test fun `a silent camera is a stall but a bad frame is not`() {
        val silent = ActionFileTransfer(file, 0, transferId, out) {}
        assertFalse(silent.runOnce(emptyList()))
        assertTrue(silent.stalled)
        assertEquals(0L, silent.contiguousEnd)
        val bad = ActionFileTransfer(file, 0, transferId, out) {}
        assertFalse(bad.runOnce(listOf(packet(8, frame(0x21, 0, first(ByteArray(100)))))))
        assertFalse(bad.stalled)
    }

    @Test fun `a stalled original is re-requested from its contiguous end and completes`() {
        val logs = mutableListOf<String>()
        var id = transferId
        var attempts = 0
        val replies = listOf(holed,
            listOf(packet(8, frame(0x21, 0, first(original.copyOfRange(600, 1200), size = 600), last = true,
                id = transferId + 1))))
        val ok = ActionFileTransfer.fetchOriginal(file, 0, out, {}, nextId = { id++ }, connected = { true },
            log = { logs += it }) { t -> t.runOnce(replies[attempts++]) }
        assertTrue(ok)
        assertEquals(2, attempts)
        assertArrayEquals(original, out.toByteArray())
        val requests = sent.filter { it[1] == 0x20.toByte() }
        assertEquals(600, ByteBuffer.wrap(requests[1]).order(ByteOrder.LITTLE_ENDIAN).getInt(18))
        assertTrue(logs.any { "auto-resume 1" in it })
    }

    @Test fun `restarts that bring no new bytes give up`() {
        var id = transferId
        var attempts = 0
        assertFalse(ActionFileTransfer.fetchOriginal(file, 0, out, {}, { id++ }, { true }, {}) { t ->
            attempts++; t.runOnce(emptyList()) })
        assertEquals(ActionFileTransfer.MAX_IDLE_RESTARTS + 1, attempts)
    }

    @Test fun `a bad frame or a lost connection is not retried`() {
        var id = transferId
        var attempts = 0
        assertFalse(ActionFileTransfer.fetchOriginal(file, 0, out, {}, { id++ }, { true }, {}) { t ->
            attempts++; t.runOnce(listOf(packet(8, frame(0x21, 0, first(ByteArray(100)))))) })
        assertEquals(1, attempts)
        attempts = 0
        assertFalse(ActionFileTransfer.fetchOriginal(file, 0, out, {}, { id++ }, { false }, {}) { t ->
            attempts++; t.runOnce(holed) })
        assertEquals(1, attempts)
    }
}
