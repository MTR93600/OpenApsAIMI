package app.aaps.pump.omnipod.o5ctl

import app.aaps.core.interfaces.resources.TextRefValueRegistry

/**
 * Tells the text resolver where the texts of [O5Strings] are. Not in `StringOwnerModules` for the
 * same reason as `registerDashStrings` of `:pump:omnipod:dashctl`: only the iPhone uses this module.
 * The iOS O5 plugin calls it when it is built. Calling it again is harmless.
 */
fun registerO5Strings() {
    TextRefValueRegistry.register(O5_STRINGS_OWNER) { name, locale -> O5StringsValues.textOf(name, locale) }
}

/** The owner name the generator writes into every [O5Strings] entry (`generateO5Strings`). */
const val O5_STRINGS_OWNER: String = "o5ctl"
