package app.aaps.di.metro

import app.aaps.plugins.source.libre3.Libre3SourcePlugin
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * The Libre 3 BG source is under its order key in the full flavour. It is not in `ContributedPluginsTest`, because that
 * test runs for every flavour, and an AAPSClient does not link the Libre 3 module.
 */
class Libre3PluginKeyTest {

    @Test
    fun libre3IsUnderItsOrderKey() {
        assertThat(testRoot().contributedPlugins[447]).isInstanceOf(Libre3SourcePlugin::class.java)
    }
}
