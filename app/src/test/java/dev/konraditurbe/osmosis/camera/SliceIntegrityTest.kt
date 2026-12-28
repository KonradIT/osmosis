package dev.konraditurbe.osmosis.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chunk-seq integrity check — the detector for the 2026-12-19 Action 5 Pro failure where one UDP
 * datagram was lost and the SD slice came back missing its head: the reassembled manifest opened
 * mid-record, its u32 "count" read as garbage (`hdr=-1982433955`), [CameraSession.SliceInfo.incomplete]
 * stayed false because the garbage fell outside `1..COUNT_MAX`, and the three newest records were gone
 * with the page passing as complete. A second connection listed everything — a wire race, not a
 * deterministic camera state.
 *
 * The seq semantics are pinned to the raw captures: nano_45.bin carries ctr2 data chunks with seq
 * 0..16 (last one flagged 0x10), xtra_13.bin seq 0..3 — both start at 0, and the counter restarts
 * per answer (see [CameraSession.seqDamage]).
 */
class SliceIntegrityTest {

    // Store ids as [CameraSession] keeps them (private there): 0 = SD, 1 = internal.
    private val INTERNAL = 1

    private fun session() = CameraSession(log = {})

    private fun raw(fixture: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("manifests/$fixture")!!.readBytes()

    /** A `0x00/0x27` `4A 01` data frame: [ctr] echoed at sub-header byte 4, [seq] at bytes 6-7. */
    private fun dataFrame(ctr: Int, seq: Int, bodySize: Int = 20): ByteArray {
        val sub = ByteArray(10).also {
            it[0] = 0x4A; it[1] = 0x01; it[4] = ctr.toByte()
            it[6] = (seq and 0xFF).toByte(); it[7] = ((seq shr 8) and 0xFF).toByte()
        }
        val payload = sub + ByteArray(bodySize)
        val len = payload.size + 13
        return byteArrayOf(0x55, (len and 0xFF).toByte(), ((len shr 8) and 0x03).toByte(), 0) +
            ByteArray(4) + byteArrayOf(0x00, 0x00, 0x27) + payload + byteArrayOf(0, 0)
    }

    /** Remove the frame that starts at [at] from [blob], keeping the byte stream frame-aligned. */
    private fun dropFrameAt(blob: ByteArray, at: Int): ByteArray {
        var i = 0
        while (i < blob.size) {
            if (blob[i] == 0x55.toByte()) {
                val len = ((blob[i + 1].toInt() and 0xFF) or ((blob[i + 2].toInt() and 0x03) shl 8)) and 0x3FF
                if (len >= 13 && i + len <= blob.size) {
                    if (i == at) return blob.copyOfRange(0, i) + blob.copyOfRange(i + len, blob.size)
                    i += len; continue
                }
            }
            i++
        }
        error("no frame at $at")
    }

    /** Offset of the [n]th `4A 01` data frame for [ctr] in a raw capture, by the same walk manifestBytes does. */
    private fun nthDataFrameAt(blob: ByteArray, ctr: Int, n: Int): Int {
        var i = 0; var seen = 0
        while (i + 13 <= blob.size) {
            if ((blob[i].toInt() and 0xFF) != 0x55) { i++; continue }
            val len = ((blob[i + 1].toInt() and 0xFF) or ((blob[i + 2].toInt() and 0x03) shl 8)) and 0x3FF
            if (len < 13 || i + len > blob.size) { i++; continue }
            val pl = i + 11
            if ((blob[i + 9].toInt() and 0xFF) == 0x00 && (blob[i + 10].toInt() and 0xFF) == 0x27 &&
                len - 13 >= 10 && (blob[pl].toInt() and 0xFF) == 0x4A && (blob[pl + 1].toInt() and 0xFF) == 0x01 &&
                (blob[pl + 4].toInt() and 0xFF) == ctr
            ) {
                if (seen == n) return i
                seen++
            }
            i += len
        }
        error("fewer than ${n + 1} data frames for ctr $ctr")
    }

    @Test fun `a clean 0-based run has no defect`() {
        val blob = dataFrame(1, 0) + dataFrame(1, 1) + dataFrame(1, 2)
        assertNull(session().seqDamage(blob, ctr = 1))
    }

    @Test fun `a run that starts above 0 is a lost head`() {
        val blob = dataFrame(1, 1) + dataFrame(1, 2) + dataFrame(1, 3)
        val defect = session().seqDamage(blob, ctr = 1)
        assertNotNull("head loss must be detected", defect)
        assertTrue("defect must name the head: $defect", defect!!.contains("head"))
    }

    @Test fun `a skipped seq is a mid-stream gap`() {
        val blob = dataFrame(1, 0) + dataFrame(1, 1) + dataFrame(1, 3)
        val defect = session().seqDamage(blob, ctr = 1)
        assertNotNull("a gap must be detected", defect)
        assertTrue("defect must name the gap: $defect", defect!!.contains("gap"))
    }

    @Test fun `a restarted answer is not a defect`() {
        // Two answers under one counter in one blob (the retry appends to it): each starts at 0.
        val blob = dataFrame(1, 0) + dataFrame(1, 1) + dataFrame(1, 0) + dataFrame(1, 1)
        assertNull(session().seqDamage(blob, ctr = 1))
    }

    @Test fun `only the asked counter is scanned`() {
        val blob = dataFrame(2, 5) + dataFrame(1, 0) + dataFrame(1, 1)
        assertNull("ctr1's own run is clean", session().seqDamage(blob, ctr = 1))
        assertNotNull("ctr2's run starts at 5", session().seqDamage(blob, ctr = 2))
    }

    @Test fun `a damaged scan window ignores earlier answers`() {
        val damaged = dataFrame(1, 3) + dataFrame(1, 4)
        val clean = dataFrame(1, 0) + dataFrame(1, 1)
        val blob = damaged + clean
        val s = session()
        assertNotNull(s.seqDamage(blob, ctr = 1))
        assertNull("the retry's own frames are clean", s.seqDamage(blob, ctr = 1, from = damaged.size))
    }

    /**
     * The real capture, with its first ctr2 chunk removed — the exact wire loss from the log. The
     * slice must be flagged corrupt (and the clean capture must not be), whatever it decodes to.
     */
    @Test fun `nano capture with its first chunk dropped is flagged corrupt`() {
        val clean = raw("nano_45.bin")
        val firstAt = nthDataFrameAt(clean, ctr = 2, n = 0)
        val mutated = dropFrameAt(clean, firstAt)

        val s = session()
        val files = s.collectStoresForTest(clean)
        assertFalse("the clean capture must not be flagged",
            s.lastSliceForTest(INTERNAL)!!.corrupt)
        assertEquals(45, files.size)

        assertFalse("a lost head cannot complete early", s.hasCompleteList(mutated, ctr = 2))
        val damaged = s.collectStoresForTest(mutated)
        val info = s.lastSliceForTest(INTERNAL)!!
        assertTrue("head loss must be flagged corrupt: $info", info.corrupt)
        assertNotNull(info.seqDefect)
        assertTrue("fewer records must have decoded: ${damaged.size}", damaged.size < 45)
    }

    @Test fun `nano capture with a middle chunk dropped is flagged corrupt`() {
        val clean = raw("nano_45.bin")
        val mutated = dropFrameAt(clean, nthDataFrameAt(clean, ctr = 2, n = 8))
        val s = session()
        assertFalse("the last chunk alone cannot close a gap", s.hasCompleteList(mutated, ctr = 2))
        s.collectStoresForTest(mutated)
        val info = s.lastSliceForTest(INTERNAL)!!
        assertTrue("a mid-stream gap must be flagged corrupt: $info", info.corrupt)
        assertTrue("defect must name the gap: ${info.seqDefect}", info.seqDefect!!.contains("gap"))
    }

    @Test fun `an intact manifest with a damaged frame checksum cannot complete early`() {
        val raw = raw("nano_45.bin")
        val at = nthDataFrameAt(raw, ctr = 2, n = 8)
        val len = (raw[at + 1].toInt() and 0xff) or ((raw[at + 2].toInt() and 3) shl 8)
        val crc = at + len - 1
        raw[crc] = (raw[crc].toInt() xor 1).toByte()
        assertFalse(session().hasCompleteList(raw, ctr = 2))
    }

    @Test fun `both stores can replace damaged answers without shifting either retry boundary`() {
        val bad = dataFrame(1, 3) + dataFrame(2, 5)
        val sd = dataFrame(1, 0)
        val internal = dataFrame(2, 0)
        val tail = byteArrayOf(1, 2, 3)
        val blob = bad + sd + internal + tail
        val offsets = mapOf(1 to bad.size, 2 to bad.size + sd.size)
        assertArrayEquals(sd + internal + tail, session().stripDamagedChunks(blob, offsets))
    }

    @Test fun `stripping the damaged answer leaves the retry's bytes alone`() {
        val s = session()
        val bad = dataFrame(1, 3, bodySize = 30)          // the damaged answer's chunk
        val other = dataFrame(2, 0, bodySize = 30)        // the other store's chunk — must survive
        val retry = dataFrame(1, 0, bodySize = 30)        // the retry's own chunk — must survive
        val blob = bad + other + retry
        val stripped = s.stripDamagedChunks(blob, mapOf(1 to bad.size))
        assertNull("the stripped slice must be clean", s.seqDamage(stripped, ctr = 1))
        assertEquals("only the damaged chunk goes", blob.size - bad.size, stripped.size)
        // The surviving ctr2 chunk and the retry chunk are still there, in order.
        assertTrue(s.seqDamage(stripped, ctr = 2) == null)
    }
}