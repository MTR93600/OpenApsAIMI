package app.aaps.plugins.libre3.identity

import platform.Foundation.NSUserDefaults

/**
 * iOS [Libre3SensorPrefs], over the Keychain.
 *
 * One item per slot, with accessibility `AfterFirstUnlockThisDeviceOnly`, so a backup or a new
 * phone does not receive the PIN, the keys, the receiver id or the Bluetooth address. [editAndWait]
 * returns the Keychain write result. There is no `synchronize` call: that method does not report
 * whether the bytes were stored.
 *
 * A suite left in `NSUserDefaults` by an earlier build of this branch is discarded and not read.
 * This class is not on a branch anyone ships, so there is no pairing to keep. Reading the suite
 * would also be wrong on a phone that restored a backup: the leftover and the backup are the same
 * bytes, and copying either one would install a pairing on a phone that did not create it.
 */
internal class Libre3SensorPrefsIos private constructor(
    memory: Libre3PrefsMemory,
) : Libre3SensorPrefs by memory {

    constructor(suiteName: String) : this(
        Libre3PrefsMemory(
            vault = Libre3KeychainVault(suiteName),
            gate = Libre3PrefsGates.of(suiteName),
            legacy = Libre3UserDefaultsSuite(suiteName),
        ),
    )
}

/**
 * The `NSUserDefaults` suite this slot used before the Keychain.
 *
 * [discard] removes the domain. It does not return the values.
 */
internal class Libre3UserDefaultsSuite(private val suiteName: String) : Libre3LegacySuite {

    override fun discard() {
        NSUserDefaults(suiteName = suiteName).removePersistentDomainForName(suiteName)
    }
}
