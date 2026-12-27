package dev.konraditurbe.osmosis.ble

/**
 * The local name and manufacturer data can arrive in separate reports for the same address.
 * In btsnoop_nano_xtra.log the names arrived first. Keep a name-only hit usable immediately
 * and let a later advert supply the authoritative id.
 */
internal class CameraScanResults {
    data class Hit(val name: String?, val brand: Brand, val modelId: Int?)

    private val devices = mutableMapOf<String, Hit?>()
    val otherCount get() = devices.values.count { it == null }

    fun complete(address: String): Boolean {
        val hit = devices[address] ?: return false
        return hit.name != null && hit.modelId != null
    }

    /** Return only new or more complete hits. Never retain the names of non-camera devices. */
    fun record(address: String, name: String?, manufacturer: BleAdvert.Decoded?): Hit? {
        val previous = devices[address]
        val localName = previous?.name ?: name?.takeIf { it.isNotBlank() }
        val modelId = previous?.modelId ?: manufacturer?.modelId
        if (previous != null && previous.name == localName && previous.modelId == modelId) return null

        val brand = Brand.of(address, localName, djiCid = manufacturer != null || previous?.brand == Brand.DJI)
        if (brand == Brand.UNKNOWN) {
            devices[address] = null
            return null
        }
        return Hit(localName, brand, modelId).also { devices[address] = it }
    }
}
