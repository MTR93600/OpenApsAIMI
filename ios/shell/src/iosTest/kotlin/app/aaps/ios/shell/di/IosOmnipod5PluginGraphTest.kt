package app.aaps.ios.shell.di

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.pump.OmnipodDash
import app.aaps.core.ui.compose.icons.IcPluginOmnipod
import app.aaps.ios.shell.prefs.TestStorage
import app.aaps.plugins.sync.nsclientV3.ws.NsSocket
import app.aaps.plugins.sync.nsclientV3.ws.NsSocketFactory
import app.aaps.pump.omnipod.dashctl.ios.plugin.IosOmnipodDashPlugin
import app.aaps.pump.omnipod.dashctl.ios.store.DashKeychainStateStore
import app.aaps.pump.omnipod.dashctl.ui.DashOverviewContent
import app.aaps.pump.omnipod.o5ctl.O5Strings
import app.aaps.pump.omnipod.o5ctl.ios.plugin.CoreBluetoothO5Platform
import app.aaps.pump.omnipod.o5ctl.ios.plugin.IosOmnipod5Plugin
import app.aaps.pump.omnipod.o5ctl.ios.plugin.OMNIPOD_5_IOS_PLUGIN_NAME
import app.aaps.pump.omnipod.o5ctl.ios.plugin.omnipod5IosPluginDescription
import dev.zacsweers.metro.createGraphFactory
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * That the iOS graph can really build the Omnipod 5 pump plugin, and that the user can choose it in
 * the config builder, next to Omnipod Dash. The same reasons as [IosOmnipodDashPluginGraphTest].
 */
class IosOmnipod5PluginGraphTest {

    /** A factory that makes no sockets: nothing here connects. */
    private object NoSockets : NsSocketFactory {

        override fun create(url: String): NsSocket? = null
    }

    @BeforeTest
    fun noPodStored() {
        // The host reads the real Keychain. A pod left by another run would make it look running.
        DashKeychainStateStore(service = CoreBluetoothO5Platform.KEYCHAIN_SERVICE).clear()
    }

    private fun graph() = createGraphFactory<IosProbeGraph.Factory>().create(NoCrashReporter)

    @Test
    fun `the graph builds the Omnipod 5 pump plugin`() {
        val plugin = graph().omnipod5Pump

        assertEquals(PluginType.PUMP, plugin.getType())
        assertEquals(OMNIPOD_5_IOS_PLUGIN_NAME, plugin.name)
        assertNotEquals(EnforcedState.Disabled, plugin.enforcedState())
    }

    @Test
    fun `the O5 plugin and the Dash plugin are two plugins with two pods`() {
        val g = graph()

        assertNotSame<Any>(g.omnipodDashPump, g.omnipod5Pump)
        assertSame(g.omnipod5Pump, g.omnipod5Pump)
    }

    @Test
    fun `the app graph offers Omnipod 5 in the pump driver bucket under the upstream key`() {
        TestStorage.install()
        val app = createGraphFactory<IosAppGraph.Factory>().create(NoSockets, NoCrashReporter)

        val plugins = app.contributedPumpDriverPlugins
        assertIs<IosOmnipod5Plugin>(plugins[1085], "O5 under the key of upstream O5PumpPlugin, 1085")
        assertIs<IosOmnipodDashPlugin>(plugins[1080])
        assertTrue(app.contributedPlugins.values.none { it is IosOmnipod5Plugin }, "no driver in the plain bucket")
    }

    @Test
    fun `with no pod the plugin is not initialized and reports the upstream serial`() {
        val plugin = graph().omnipod5Pump

        assertFalse(plugin.isInitialized(), "no pod runs, the loop must not use this pump")
        assertEquals("O5-unpaired", plugin.serialNumber(), "milos/o5 UNPAIRED_SERIAL")
    }

    @Test
    fun `the plugin answers as Omnipod 5`() {
        val plugin = graph().omnipod5Pump

        assertEquals(PumpType.OMNIPOD_5, plugin.model())
        assertEquals(ManufacturerType.Insulet, plugin.manufacturer())
        assertEquals(PumpType.OMNIPOD_5, plugin.pumpDescription.pumpType)
        assertEquals(0.05, plugin.pumpDescription.bolusStep)
        assertFalse(plugin.canHandleDST())
        assertIs<OmnipodDash>(plugin, "the setup wizard lets the user pass with no pod, as for Dash")
    }

    @Test
    fun `the config builder shows the O5 description and icon and the plugin has a pump screen`() {
        val description = omnipod5IosPluginDescription()

        assertEquals(O5Strings.omnipod_5_pump_description, description.description)
        assertSame(IcPluginOmnipod, description.icon)
        val plugin = graph().omnipod5Pump
        assertIs<DashOverviewContent>(plugin.pluginDescription.composeContentProvider?.invoke(plugin))
    }
}
