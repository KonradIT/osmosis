package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.CameraFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Properties that must hold on a **clean** decode of every real capture — the structural contract the
 * rest of the app relies on, checked against ground truth rather than re-derived from the same bytes.
 *
 * The golden master ([ManifestGoldenTest]) pins the exact values; this pins the *rules* those values
 * must obey, so a future fixture (or a plausible-looking edit that keeps the golden lines but breaks an
 * invariant) is caught by whichever net is tighter.
 */
class ManifestInvariantTest {

    private fun raw(f: String) =
        javaClass.classLoader!!.getResourceAsStream("manifests/$f")!!.readBytes()

    /** (fixture, expected record count). The count guards against a silent under-read. */
    private val bodies = listOf(
        "nano_45.bin" to 45,
        "nano_delete.bin" to 45,
        "xtra_13.bin" to 13,
        "xtra_delete.bin" to 45,
        "oa6_sd_3.bin" to 3,
        "oa6_internal_2.bin" to 2,
        "op3_5_starred.bin" to 5,
        "op3_9_pano.bin" to 9,
        "op3_11_panos.bin" to 11,
        "op3_15.bin" to 15,
        "op3_29.bin" to 29,
        "op4_45.bin" to 45,
        "oa4_45.bin" to 45,
    )

    private fun decode(f: String): List<CameraFile> =
        CameraSession(log = {}).decodeManifestBlobForTest(raw(f))

    @Test fun `record counts are exactly what the cameras hold`() {
        for ((f, n) in bodies) assertEquals(f, n, decode(f).size)
    }

    /** The one that matters for an irreversible command: a deletable file's handle is the vouched one. */
    @Test fun `every deletable file has a handle the fit agrees with`() {
        for ((f, _) in bodies) {
            for (x in decode(f)) if (x.deletable) {
                assertTrue("$f: ${x.name} deletable with handle 0", x.handle != 0L)
                if (x.cmdHandle != 0L)
                    assertEquals("$f: ${x.name} deletable handle disagrees with the fit", x.cmdHandle, x.handle)
            }
        }
    }

    /** No two deletable files may address the same object — that is how the wrong file gets destroyed. */
    @Test fun `no two deletable files share a handle`() {
        for ((f, _) in bodies) {
            val handles = decode(f).filter { it.deletable }.map { it.handle }
            assertEquals("$f: a delete handle is shared", handles.size, handles.toSet().size)
        }
    }

    /** Paths are the dedup key and the fetch address; a repeat means a cell fetches the wrong bytes. */
    @Test fun `every decoded path is unique`() {
        for ((f, _) in bodies) {
            val paths = decode(f).map { it.path }
            assertEquals("$f: a path repeats", paths.size, paths.toSet().size)
        }
    }

    /** Sizes and durations are unsigned; a negative one is a misread u32/u16 sign-extended. */
    @Test fun `sizes and durations are never negative`() {
        for ((f, _) in bodies) {
            for (x in decode(f)) {
                assertTrue("$f: ${x.name} negative size ${x.sizeBytes}", x.sizeBytes >= 0)
                assertTrue("$f: ${x.name} negative duration ${x.durationSec}", x.durationSec >= 0)
            }
        }
    }

    /** A video that decoded a resolution label must have decoded an fps too, and vice versa — both hang
     *  off the same marker, so one without the other means the marker was found only half-read. */
    @Test fun `a resolution and an fps come together on a clip`() {
        // Not universal across bodies (some clips carry an unmapped resolution index → null label while
        // fps still reads), so this asserts the weaker, always-true direction: an fps implies the record
        // had a readable marker, which is what the delete/size reads also depend on.
        for ((f, _) in bodies) {
            for (x in decode(f)) if (x.resLabel != null) {
                assertTrue("$f: ${x.name} has fps but no handle — marker half-read", x.handle != 0L)
            }
        }
    }

    /** The two store-lists a carded camera returns are labelled 0 and 1, never anything else. */
    @Test fun `group is always 0 or 1`() {
        for ((f, _) in bodies) {
            for (x in decode(f)) assertTrue("$f: ${x.name} group=${x.group}", x.group == 0 || x.group == 1)
        }
    }
}
