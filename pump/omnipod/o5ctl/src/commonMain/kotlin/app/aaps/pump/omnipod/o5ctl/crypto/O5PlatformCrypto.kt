package app.aaps.pump.omnipod.o5ctl.crypto

import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes

/**
 * The AES-CCM cipher of this platform, from `:pump:omnipod:dashctl` (SpongyCastle on android and
 * jvm, as upstream; CommonCrypto on iOS). The O5 pairing encrypts SPS2.1 and SPS2 with it.
 */
internal expect fun platformAesCcmCipher(): AesCcmCipher

/** The secure random bytes of this platform, from `:pump:omnipod:dashctl`. The O5 pairing nonce. */
internal expect fun platformSecureRandomBytes(): SecureRandomBytes
