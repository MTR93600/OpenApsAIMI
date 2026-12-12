package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6Characteristic
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6GattClient
import app.aaps.plugins.dexcomg6.radio.G6Packet
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.G6ScanListener
import app.aaps.plugins.dexcomg6.store.G6Prefs

internal class IdleScanner : G6BleScanner {
    override fun startScan(listener: G6ScanListener) = Unit
    override fun stopScan() = Unit
    override fun isScanning(): Boolean = false
    override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? = null
}

internal class IdleGatt : G6GattClient {
    override fun connect(deviceAddress: String) = Unit
    override fun disconnect() = Unit
    override fun isConnected(): Boolean = false
    override fun lastLinkDownStatus(): Int? = null
    override fun write(characteristic: G6Characteristic, bytes: ByteArray) = Unit
    override fun awaitPacket(timeoutMs: Long): G6Packet? = null
    override fun isBonded(): Boolean = false
    override fun createBond(): Boolean = false
    override fun awaitBondComplete(timeoutMs: Long): Boolean = false
    override fun removeBond(): Boolean = true
}

internal class IdlePrefs : G6Prefs {
    private val strings = HashMap<String, String>()
    private val longs = HashMap<String, Long>()
    private val ints = HashMap<String, Int>()
    private val bools = HashMap<String, Boolean>()

    override fun getString(key: String): String? = strings[key]
    override fun getLong(key: String, defaultValue: Long): Long = longs[key] ?: defaultValue
    override fun getInt(key: String, defaultValue: Int): Int = ints[key] ?: defaultValue
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = bools[key] ?: defaultValue
    override fun contains(key: String): Boolean =
        strings.containsKey(key) || longs.containsKey(key) || ints.containsKey(key) || bools.containsKey(key)

    override fun edit(block: G6Prefs.Editor.() -> Unit) {
        object : G6Prefs.Editor {
            override fun putString(key: String, value: String?) {
                if (value == null) strings.remove(key) else strings[key] = value
            }
            override fun putLong(key: String, value: Long) {
                longs[key] = value
            }
            override fun putInt(key: String, value: Int) {
                ints[key] = value
            }
            override fun putBoolean(key: String, value: Boolean) {
                bools[key] = value
            }
            override fun remove(key: String) {
                strings.remove(key)
                longs.remove(key)
                ints.remove(key)
                bools.remove(key)
            }
            override fun clear() {
                strings.clear()
                longs.clear()
                ints.clear()
                bools.clear()
            }
        }.block()
    }
}
