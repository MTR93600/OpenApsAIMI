package app.aaps.plugins.sync.nsclientV3.ws

import app.aaps.core.interfaces.ios.IosKeepAwake
import app.aaps.plugins.sync.nsclientV3.keys.NsclientIosBooleanKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When AAPSClient asks iOS to keep it running in the background.
 */
class NsKeepAwakeRuleTest {

    private val calls = mutableListOf<Pair<String, Boolean>>()
    private val keepAwake = object : IosKeepAwake {
        override fun setWanted(owner: String, wanted: Boolean) {
            calls += owner to wanted
        }
    }
    private val logs = mutableListOf<String>()

    private fun rule(isClient: Boolean) = NsKeepAwakeRule(isClient, keepAwake) { logs += it }

    @Test
    fun `a client with the switch on asks to stay awake`() {
        rule(isClient = true).apply(switchOn = true)
        assertEquals(listOf(NsKeepAwakeRule.OWNER to true), calls)
        assertEquals(1, logs.size)
    }

    @Test
    fun `turning the switch off withdraws the wish`() {
        val rule = rule(isClient = true)
        rule.apply(switchOn = true)
        rule.apply(switchOn = false)
        assertEquals(listOf(NsKeepAwakeRule.OWNER to true, NsKeepAwakeRule.OWNER to false), calls)
    }

    @Test
    fun `the same value twice asks only once`() {
        val rule = rule(isClient = true)
        rule.apply(switchOn = true)
        rule.apply(switchOn = true)
        assertEquals(1, calls.size)
    }

    @Test
    fun `a master never asks to stay awake`() {
        rule(isClient = false).apply(switchOn = true)
        assertEquals(listOf(NsKeepAwakeRule.OWNER to false), calls)
    }

    @Test
    fun `the switch is on by default and hidden on a master and not exported`() {
        val key = NsclientIosBooleanKey.KeepAwake
        assertTrue(key.defaultValue)
        assertTrue(key.showInNsClientMode)
        assertFalse(key.showInApsMode)
        assertFalse(key.showInPumpControlMode)
        assertFalse(key.exportable)
    }
}
