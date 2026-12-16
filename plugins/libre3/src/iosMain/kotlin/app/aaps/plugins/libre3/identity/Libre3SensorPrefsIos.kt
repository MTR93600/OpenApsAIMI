package app.aaps.plugins.libre3.identity

import platform.Foundation.NSUserDefaults

/**
 * iOS [Libre3SensorPrefs] in the Keychain, one item per slot.
 *
 * [editAndWait] returns the Keychain result. A suite left in `NSUserDefaults` is deleted and not
 * read: this class is not on a shipped branch, and a restored suite cannot be told from a local one.
 */
internal class Libre3SensorPrefsIos private constructor(
    private val memory: Libre3PrefsMemory,
) : Libre3SensorPrefs by memory {

    constructor(suiteName: String) : this(
        Libre3PrefsMemory(
            vault = Libre3KeychainVault(suiteName),
            gate = Libre3PrefsGates.of(suiteName),
            discardLegacy = {
                NSUserDefaults(suiteName = suiteName).removePersistentDomainForName(suiteName)
            },
        ),
    )

    /**
     * Every string in this slot.
     *
     * The peripheral-id store uses this to see an identifier another address already holds.
     * A value that is not a string is skipped. Empty when the record cannot be read.
     */
    fun stringEntries(): Map<String, String> = memory.stringEntries()
}
