package app.aaps.pump.omnipod.dashctl.ios.pump

import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.AesEcbBlockCipher
import app.aaps.pump.omnipod.dashctl.crypto.DashKeyExchange
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosAesCcmCipher
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosAesCmac
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosAesEcbBlockCipher
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosSecureRandomBytes
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosX25519Dh
import app.aaps.pump.omnipod.dashctl.ios.store.DashKeychainStateStore
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore

actual fun newDashKeyExchange(): DashKeyExchange =
    DashKeyExchange(x25519 = IosX25519Dh(), aesCmac = IosAesCmac(), randomBytes = IosSecureRandomBytes())

actual fun dashAesCcmCipher(): AesCcmCipher = IosAesCcmCipher()

actual fun dashAesEcbBlockCipher(): AesEcbBlockCipher = IosAesEcbBlockCipher()

actual fun dashSecureRandomBytes(): SecureRandomBytes = IosSecureRandomBytes()

actual fun defaultDashPodStateStore(): DashPodStateStore = DashKeychainStateStore()
