package app.aaps.pump.omnipod.o5ctl.ios.plugin

import app.aaps.pump.omnipod.dashctl.ios.plugin.IosDashPlatform
import app.aaps.pump.omnipod.o5ctl.store.O5RegistrationVault

/**
 * What the Omnipod 5 driver host ([IosO5DriverHost]) takes from the phone: the same parts as
 * [IosDashPlatform], with the O5 radio and with stores of its own, and where the certificates are kept.
 * Its own type, so the graph binds the Dash platform and this one apart, and a test graph can replace
 * this one alone.
 *
 * Shared by the two phones (the name stays from the iPhone, where it was written first): on the iPhone
 * `CoreBluetoothO5Platform` (CoreBluetooth and the Keychain), on Android `AndroidO5Platform`
 * (`BluetoothGatt` and the Android Keystore).
 */
interface IosO5Platform : IosDashPlatform {

    /**
     * Where the certificates of the user are kept, on this phone only. Called once, when the host is
     * built; reading it does not touch the store (the plugin reads the certificates when it starts).
     */
    fun registrationVault(): O5RegistrationVault
}

