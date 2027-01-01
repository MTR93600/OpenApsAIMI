package app.aaps.plugins.source.libre3.alerts

import app.aaps.core.interfaces.alerts.AlertKind
import app.aaps.core.interfaces.alerts.AlertKindCatalogue
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.libre3.Libre3SourcePlugin
import app.aaps.plugins.source.libre3.Libre3Strings
import dev.zacsweers.metro.Inject

/** The Libre 3 kinds in the alert settings, shown while Libre 3 is the BG source (acceptance A8). */
@Inject
class Libre3AlertCatalogue(private val activePlugin: ActivePlugin) : AlertKindCatalogue {

    override val title: TextRef = Libre3Strings.libre3_name
    override val kinds: List<AlertKind> = Libre3AlertKind.all
    override fun inUse(): Boolean = runCatching { activePlugin.activeBgSource }.getOrNull() is Libre3SourcePlugin
}
