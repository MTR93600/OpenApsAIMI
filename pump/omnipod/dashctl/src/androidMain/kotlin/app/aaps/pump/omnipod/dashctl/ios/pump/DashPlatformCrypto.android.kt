package app.aaps.pump.omnipod.dashctl.ios.pump

import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.AesEcbBlockCipher
import app.aaps.pump.omnipod.dashctl.crypto.DashKeyExchange
import app.aaps.pump.omnipod.dashctl.crypto.JavaxAesEcbBlockCipher
import app.aaps.pump.omnipod.dashctl.crypto.JvmSecureRandomBytes
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.dashctl.crypto.SpongyCastleAesCcm
import app.aaps.pump.omnipod.dashctl.crypto.SpongyCastleAesCmac
import app.aaps.pump.omnipod.dashctl.crypto.TinkX25519Dh
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore

actual fun newDashKeyExchange(): DashKeyExchange =
    DashKeyExchange(x25519 = TinkX25519Dh(), aesCmac = SpongyCastleAesCmac(), randomBytes = JvmSecureRandomBytes())

actual fun dashAesCcmCipher(): AesCcmCipher = SpongyCastleAesCcm()

actual fun dashAesEcbBlockCipher(): AesEcbBlockCipher = JavaxAesEcbBlockCipher()

actual fun dashSecureRandomBytes(): SecureRandomBytes = JvmSecureRandomBytes()

actual fun defaultDashPodStateStore(): DashPodStateStore =
    error("Android has no default pod state store: the driver host gives its own")
