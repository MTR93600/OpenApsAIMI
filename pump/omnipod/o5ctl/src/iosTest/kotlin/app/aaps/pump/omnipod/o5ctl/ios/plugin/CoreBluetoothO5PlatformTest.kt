package app.aaps.pump.omnipod.o5ctl.ios.plugin

import app.aaps.pump.omnipod.dashctl.history.DashPodHistory
import app.aaps.pump.omnipod.dashctl.ios.store.IosDashHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashActiveCommand
import app.aaps.pump.omnipod.dashctl.session.DashCommandKind
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/**
 * The iPhone side of the Omnipod 5 plugin ([CoreBluetoothO5Platform]): its pod history is kept apart
 * from the Dash one, and its radio needs the O5 rules. The Keychain store is not tested here: a
 * simulator test binary has no Keychain access.
 */
class CoreBluetoothO5PlatformTest {

    private val dashStore = IosDashHistoryStore()
    private val o5Store = IosDashHistoryStore(key = CoreBluetoothO5Platform.HISTORY_KEY)

    @AfterTest
    fun clear() {
        o5Store.clear()
    }

    @Test
    fun `the O5 history has its own key and never writes the Dash history`() {
        val dashBefore = dashStore.load()
        val platform = CoreBluetoothO5Platform(NoLogger)
        val history = DashPodHistory(platform.historyStore()) { NOW }

        history.onCommandSent(
            DashActiveCommand(
                sequence = 1, kind = DashCommandKind.BOLUS, historyId = 0L, statusCountAtCreation = 0L, sent = true,
                requestedBolusUnits = 0.5, createdAtMs = NOW - 1_000
            )
        )

        assertEquals(1, DashPodHistory(o5Store) { NOW }.recentRecords().size, "read back from the O5 key")
        assertEquals(dashBefore?.toList(), dashStore.load()?.toList(), "the Dash history is untouched")
        assertNotEquals(CoreBluetoothO5Platform.HISTORY_KEY, "app.aaps.pump.omnipod.dash.history")
    }

    @Test
    fun `the O5 pod state has its own Keychain service`() {
        assertNotEquals("app.aaps.pump.omnipod.dash", CoreBluetoothO5Platform.KEYCHAIN_SERVICE)
    }

    @Test
    fun `the radio is not made without the O5 rules`() {
        val platform = CoreBluetoothO5Platform(NoLogger)

        assertFailsWith<IllegalStateException> { platform.connectorFactory(null) }
        assertFailsWith<IllegalStateException> { platform.connectorFactory(null, null) }
        // Nothing to open yet: opening does nothing and does not throw.
        platform.openRadio()
    }

    private companion object {

        const val NOW = 1_800_000_000_000L
    }
}
