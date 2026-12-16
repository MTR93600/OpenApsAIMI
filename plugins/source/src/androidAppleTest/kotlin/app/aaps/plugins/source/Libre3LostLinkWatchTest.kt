package app.aaps.plugins.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The five minute lost-link net. Runs on the JVM host and on the iOS simulator.
 * No test name may contain a comma.
 */
class Libre3LostLinkWatchTest {

    @Test
    fun theWaitIsFiveMinutes() {
        assertEquals(5L * 60L * 1000L, Libre3LostLinkWatch.WAIT_MS)
    }

    @Test
    fun onlyALinkThatDiedArmsTheWait() {
        assertEquals(Libre3LostLinkWatch.Order.CANCEL, Libre3LostLinkWatch.onSession(up = true, linkLost = true))
        assertEquals(Libre3LostLinkWatch.Order.CANCEL, Libre3LostLinkWatch.onSession(up = true, linkLost = false))
        assertEquals(Libre3LostLinkWatch.Order.CANCEL, Libre3LostLinkWatch.onSession(up = false, linkLost = false))
        assertEquals(Libre3LostLinkWatch.Order.ARM, Libre3LostLinkWatch.onSession(up = false, linkLost = true))
    }

    @Test
    fun afterTheWaitAskAgainOnlyWhenTheSessionIsStillDown() {
        assertTrue(Libre3LostLinkWatch.shouldAskAgain(sessionUp = false, hasStoredSensor = true))
        assertFalse(Libre3LostLinkWatch.shouldAskAgain(sessionUp = true, hasStoredSensor = true))
        assertFalse(Libre3LostLinkWatch.shouldAskAgain(sessionUp = false, hasStoredSensor = false))
    }
}
