package dev.konraditurbe.osmosis.ble

import dev.konraditurbe.osmosis.camera.OffloadStartup
import dev.konraditurbe.osmosis.net.DatalinkProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Xtra Edge Pro is a rebadged Osmo Action 5 Pro and advertises the **same** model id `0x0015`,
 * but 10004/no-poke was only ever confirmed on the Xtra — a rebrand firmware change, not a DJI one.
 * These pin the split so a genuine DJI unit never silently inherits the rebrand's datalink config.
 */
class CameraModelBrandTest {

    @Test
    fun `xtra oui is detected as the xtra brand`() {
        assertEquals(Brand.XTRA, Brand.of("EC:9E:EA:11:22:33", "XtraEdgePro-C2D8"))
        // Even a DJI-looking name loses to the hardware OUI.
        assertEquals(Brand.XTRA, Brand.of("EC:9E:EA:11:22:33", "OsmoAction5Pro-1234"))
    }

    @Test
    fun `dji unit is detected as dji`() {
        assertEquals(Brand.DJI, Brand.of("34:12:78:AA:BB:CC", "OsmoAction5Pro-1234"))
    }

    @Test
    fun `brand detection uses the catalog for bare product names`() {
        for (name in listOf("Muse", "Atto", "Edge", "EdgePro", "Edge Pro")) {
            assertEquals(Brand.XTRA, Brand.of(null, "$name-1234"))
            assertEquals(DatalinkProfile.XTRA_CAMERA, CameraModel.resolve(null, "$name-1234").datalink)
        }
        assertEquals(Brand.UNKNOWN, Brand.of(null, "Ledger"))
        assertEquals(Brand.DJI, Brand.of(null, "OsmoAction5Pro-Edge", djiCid = true))
    }

    @Test
    fun `same model id resolves differently per brand`() {
        val xtra = CameraModel.resolve(0x0015, "XtraEdgePro-C2D8", Brand.XTRA)
        val dji = CameraModel.resolve(0x0015, "OsmoAction5Pro-1234", Brand.DJI)

        // Xtra: the confirmed rebrand quirk.
        assertEquals("Xtra Edge Pro", xtra.name)
        assertEquals(10004, xtra.datalinkPort)
        assertFalse(xtra.tcpPoke)
        assertTrue(xtra.verified)
        assertEquals(OffloadStartup.FAST_CONTROL_FIRST, xtra.startup)

        // Genuine DJI: DJI-standard config, now tester-confirmed on real hardware.
        assertEquals("Osmo Action 5 Pro", dji.name)
        assertEquals(9004, dji.datalinkPort)
        assertTrue(dji.tcpPoke)
        assertEquals(OffloadStartup.STANDARD, dji.startup)
        assertTrue("a real Action 5 Pro browses + downloads on 9004 (tester-confirmed)", dji.verified)
    }

    @Test
    fun `the xtra muse is verified, the untested rebadges are not`() {
        val muse = CameraModel.resolve(0x0020, "XtraMuse-1234", Brand.XTRA)
        assertEquals("Xtra Muse", muse.name)
        assertEquals(OffloadStartup.STANDARD, muse.startup)
        assertEquals(10004, muse.datalinkPort)
        assertTrue("tested on hardware 2026-12-27", muse.verified)

        assertFalse(CameraModel.resolve(0x0019, "XtraAtto-1234", Brand.XTRA).verified)
        assertFalse(CameraModel.resolve(0x0014, "XtraEdge-1234", Brand.XTRA).verified)
    }

    @Test
    fun `alternate changes only the transport in either direction`() {
        val dji = CameraModel.resolve(0x0015, null, Brand.DJI)
        val xtra = CameraModel.resolve(0x0015, null, Brand.XTRA)
        assertEquals(xtra.datalink, dji.datalink.alternate)
        assertEquals(dji.datalink, xtra.datalink.alternate)
        assertTrue(dji.verified)
        assertTrue(dji.gpsSync)
        assertFalse(xtra.gpsSync)
    }

    @Test
    fun `name and id select the same rebadge including verification and hardware features`() {
        for ((id, name) in listOf(
            0x0014 to "Edge", 0x0015 to "Edge Pro", 0x0019 to "Atto", 0x0020 to "Muse",
        )) {
            val byId = CameraModel.resolve(id, "Renamed", Brand.XTRA)
            assertEquals("Xtra $name", byId.name)
            assertEquals(DatalinkProfile.XTRA_CAMERA, byId.datalink)
            assertEquals("osmo", byId.pairingToken)
            assertFalse(byId.gpsSync)
            for (missingId in listOf(null, 0x0099)) {
                assertEquals(byId, CameraModel.resolve(missingId, "Xtra$name-1234", Brand.XTRA))
                assertEquals(byId, CameraModel.resolve(missingId, name.lowercase(), Brand.XTRA))
            }
        }
        assertTrue(CameraModel.resolve(null, "XtraMuse-1234", Brand.XTRA).singleSdStorage)
        assertEquals(CameraModel.DJI_TYPE_ACTION5_PRO,
            CameraModel.resolve(null, "XtraEdgePro-1234", Brand.XTRA).djiStreamType)
    }

    @Test
    fun `a known advert wins over a conflicting name and aliases prefer the longer product`() {
        assertEquals("Xtra Edge", CameraModel.resolve(0x0014, "XtraEdgePro-1234", Brand.XTRA).name)
        assertEquals("Osmo Pocket 4 Pro", CameraModel.resolve(null, "OsmoPocket4P-1234").name)
        assertEquals("Osmo Pocket 4", CameraModel.resolve(null, "Osmo Pocket 4").name)
        assertEquals("Osmo Action 5 Pro", CameraModel.resolve(null, "OsmoAction5-1234").name)
        assertTrue(CameraModel.resolve(null, "Osmo360-1234").wpa3)
        assertTrue(CameraModel.resolve(0x0019, "OsmoPocket3-1234").powerTelemetry)
        assertFalse(CameraModel.resolve(0x0020, "OsmoNano-1234").powerTelemetry)
    }

    @Test
    fun `unknown devices still use their brand connection without gaining capabilities`() {
        val xtra = CameraModel.resolve(null, "Xtra", Brand.XTRA)
        assertEquals("Xtra", xtra.name)
        assertEquals(DatalinkProfile.XTRA_CAMERA, xtra.datalink)
        assertFalse(xtra.recognized)
        assertFalse(xtra.verified)
        assertFalse(xtra.livestream)
        assertEquals(CameraModel.DEFAULT, CameraModel.resolve(null, null))
        assertEquals(DatalinkProfile.DJI_CAMERA, CameraModel.DEFAULT.datalink)
    }

    @Test
    fun `unbranded models keep the dji default`() {
        val nano = CameraModel.resolve(0x0019, "OsmoNano-C2D8", Brand.DJI)
        assertEquals(9004, nano.datalinkPort)
        assertTrue(nano.tcpPoke)
        assertTrue(nano.verified)
        assertEquals(OffloadStartup.FAST_INTERNAL_FIRST, nano.startup)
        val atto = CameraModel.resolve(0x0019, "XtraAtto-C2D8", Brand.XTRA)
        assertEquals(OffloadStartup.STANDARD, atto.startup)
    }

    @Test
    fun `the dji company id makes a renamed drone resolve to DJI, not UNKNOWN`() {
        // A Mavic 3 renamed "1001": no DJI keyword in the name, non-DJI-list OUI — only the cid gives
        // it away. Without the cid it's UNKNOWN; with it, DJI.
        assertEquals(Brand.UNKNOWN, Brand.of("34:D2:62:C4:52:D5", "1001", djiCid = false))
        assertEquals(Brand.DJI, Brand.of("34:D2:62:C4:52:D5", "1001", djiCid = true))
    }

    @Test
    fun `the mavic 3 is the one drone and pairs with the DJI FLY token`() {
        val mavic = CameraModel.resolve(0x0070, "1001", Brand.DJI)
        assertEquals("Mavic 3", mavic.name)
        assertTrue(mavic.isDrone)
        assertTrue(mavic.recognized)
        assertEquals("DJI FLY", mavic.pairingToken)
        assertEquals(9003, mavic.datalinkPort)
        assertFalse(mavic.tcpPoke)
        assertNull(mavic.datalink.alternate)
        assertFalse(CameraModel.resolve(null, "Mavic 3", Brand.DJI).isDrone)
    }

    @Test
    fun `cameras stay cameras and pair with the osmo token`() {
        val nano = CameraModel.resolve(0x0019, "OsmoNano-C2D8", Brand.DJI)
        assertFalse(nano.isDrone)
        assertEquals("osmo", nano.pairingToken)
    }

    @Test
    fun `the xtra rebrand still wins over the dji company id`() {
        // The Xtra carries cid 0x08AA too, but its own OUI must keep it XTRA (it needs port 10004).
        assertEquals(Brand.XTRA, Brand.of("EC:9E:EA:00:00:01", "XtraEdgePro-2DCA", djiCid = true))
    }

    @Test
    fun `no unknown id is guessed into the drone flow`() {
        // The old aircraft-range guess sent an Action 6 on firmware 01.06.01.37 down the drone path.
        // Unknown ids — aircraft included — get the camera defaults, flagged.
        listOf(0x0075 to "Mini 3", 0x007e to "DJI-NEO2-168D", 0x00c3 to "Whatever").forEach { (id, name) ->
            val m = CameraModel.resolve(id, name, Brand.DJI)
            assertFalse("0x%04x is not a drone".format(id), m.isDrone)
            assertEquals("osmo", m.pairingToken)
            assertEquals(9004, m.datalinkPort)
            assertFalse("0x%04x is unrecognized".format(id), m.recognized)
            assertFalse(m.verified)
        }
    }

    @Test
    fun `an unknown id with a known name still resolves by name`() {
        // The aircraft-range guess used to return before the name was ever read.
        val m = CameraModel.resolve(0x0045, "OsmoAction6-cargo", Brand.DJI)
        assertEquals("Osmo Action 6", m.name)
        assertTrue(m.recognized)
        assertFalse(m.isDrone)
    }

    @Test
    fun `an unrecognized xtra stays unrecognized`() {
        assertFalse(CameraModel.resolve(0x0099, "XtraSomething-1234", Brand.XTRA).recognized)
    }

    @Test
    fun `gps sync is offered only on the R-SDK models`() {
        assertEquals(0xFF33, CameraModel.resolve(0x0014, "OsmoAction4-ABCD", Brand.DJI).rsdkDeviceId)
        assertEquals(0xFF44, CameraModel.resolve(0x0015, "OsmoAction5Pro-1234", Brand.DJI).rsdkDeviceId)
        assertEquals(0xFF66, CameraModel.resolve(0x0017, "Osmo360-1234", Brand.DJI).rsdkDeviceId)
        assertEquals(0xFF55, CameraModel.resolve(0x0018, "OsmoAction6-84EA", Brand.DJI).rsdkDeviceId)

        assertFalse(CameraModel.resolve(0x0019, "OsmoNano-C2D8", Brand.DJI).gpsSync)
        assertFalse(CameraModel.resolve(0x0020, "OsmoPocket3-C285", Brand.DJI).gpsSync)
        assertFalse(CameraModel.resolve(0x0070, "1001", Brand.DJI).gpsSync)
    }

    @Test
    fun `an xtra rebadge gets no gps sync even where its dji twin does`() {
        assertFalse(CameraModel.resolve(0x0015, "XtraEdgePro-2DCA16", Brand.XTRA).gpsSync)
        assertFalse(CameraModel.resolve(0x0014, "XtraEdge-1234", Brand.XTRA).gpsSync)
    }

    @Test
    fun `livestream is offered on the Action and Pocket lines only`() {
        // Action 1, 2, 3, 4, 5 Pro and 6; Pocket 3, 4 and 4 Pro.
        listOf(0x0006, 0x0010, 0x0012, 0x0014, 0x0015, 0x0018, 0x0020, 0x0021, 0x0022).forEach { id ->
            assertTrue("model 0x%04x".format(id), CameraModel.resolve(id, null, Brand.DJI).livestream)
        }
        assertFalse(CameraModel.resolve(0x0019, "OsmoNano-C2D8", Brand.DJI).livestream)
        assertFalse(CameraModel.resolve(0x0017, "Osmo360-1234", Brand.DJI).livestream)
        assertFalse(CameraModel.resolve(0x0070, "1001", Brand.DJI).livestream)
    }

    @Test
    fun `every xtra livestreams except the atto`() {
        assertTrue(CameraModel.resolve(0x0014, "XtraEdge-1234", Brand.XTRA).livestream)
        assertTrue(CameraModel.resolve(0x0015, "XtraEdgePro-2DCA16", Brand.XTRA).livestream)
        assertTrue(CameraModel.resolve(0x0020, "XtraMuse-1234", Brand.XTRA).livestream)
        assertFalse(CameraModel.resolve(0x0019, "XtraAtto-1234", Brand.XTRA).livestream)
    }

    @Test
    fun `an unknown model in the camera range still gets camera defaults`() {
        val unknown = CameraModel.resolve(0x0016, "Osmo Whatever", Brand.DJI)
        assertFalse(unknown.isDrone)
        assertEquals("osmo", unknown.pairingToken)
        assertFalse("the fallback is a guess, so the user is warned", unknown.recognized)
    }
}
