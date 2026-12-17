package app.aaps.plugins.source

import app.aaps.core.data.plugin.PluginType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone Libre 3 source is listed and not selected. Runs on the JVM host and on the iOS simulator.
 *
 * The gate is [libre3IosPluginDescription]: `setDefault(false)`, no enforcement, still shown in
 * the list. A person opts in with the switch. Nothing here turns the source on.
 */
class Libre3IosRegistrationTest {

    @Test
    fun theSourceIsNotTheDefaultAndNothingLocksItOff() {
        val description = libre3IosPluginDescription(
            SourceStrings.libre3_ios_caution,
            defaultSource = false,
        ) { _ -> "content" }
        assertEquals(PluginType.BGSOURCE, description.mainType)
        assertFalse(description.defaultPlugin)
        assertTrue(
            libre3IosPluginDescription(SourceStrings.libre3_ios_caution, defaultSource = true) { _ -> "content" }
                .defaultPlugin,
        )
        assertTrue(description.enforcements.isEmpty())
        assertTrue(description.showInList())
        assertEquals(SourceStrings.libre3_ios_caution, description.description)
        assertEquals(SourceStrings.libre3_native, description.pluginName)
        assertFalse(description.preferencesVisibleInSimpleMode)
        assertNotNull(description.composeContentProvider)
    }
}
