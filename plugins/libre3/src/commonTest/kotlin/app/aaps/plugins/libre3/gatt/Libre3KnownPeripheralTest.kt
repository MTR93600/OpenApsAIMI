package app.aaps.plugins.libre3.gatt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The order after a stored peripheral id is not retrieved: the stored id if it is already
 * connected, otherwise the connected peripheral whose name is the sensor address. A scan is what
 * the caller does when this returns null.
 */
class Libre3KnownPeripheralTest {

    private val mac = "AA:BB:CC:DD:EE:FF"
    private val storedId = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
    private val namedId = "11111111-2222-3333-4444-555555555555"
    private val neighbourId = "22222222-3333-4444-5555-666666666666"

    @Test
    fun theStoredIdWinsWhenItIsAlreadyConnected() {
        val picked = Libre3KnownPeripheral.pickConnected(
            storedId = storedId,
            mac = mac,
            connectedIds = listOf(neighbourId, storedId),
            nameOf = { null },
        )

        assertEquals(storedId, picked)
    }

    @Test
    fun aDifferentPeripheralIsUsedWhenItsNameIsTheStoredAddress() {
        val picked = Libre3KnownPeripheral.pickConnected(
            storedId = storedId,
            mac = mac,
            connectedIds = listOf(neighbourId, namedId),
            nameOf = { id -> if (id == namedId) "aabbccddeeff" else "112233445566" },
        )

        assertEquals(namedId, picked)
    }

    @Test
    fun aNeighbourAndAMissingNameAreNotUsed() {
        assertNull(
            Libre3KnownPeripheral.pickConnected(
                storedId = storedId,
                mac = mac,
                connectedIds = listOf(neighbourId),
                nameOf = { "112233445566" },
            ),
        )
        assertNull(
            Libre3KnownPeripheral.pickConnected(
                storedId = storedId,
                mac = mac,
                connectedIds = listOf(namedId),
                nameOf = { null },
            ),
        )
        assertNull(
            Libre3KnownPeripheral.pickConnected(
                storedId = storedId,
                mac = mac,
                connectedIds = emptyList(),
                nameOf = { "AABBCCDDEEFF" },
            ),
        )
    }
}
