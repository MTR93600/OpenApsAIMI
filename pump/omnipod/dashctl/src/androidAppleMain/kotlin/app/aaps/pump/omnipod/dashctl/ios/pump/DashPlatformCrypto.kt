package app.aaps.pump.omnipod.dashctl.ios.pump

import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.AesEcbBlockCipher
import app.aaps.pump.omnipod.dashctl.crypto.DashKeyExchange
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore

/*
 * The crypto of the pod link and the default pod state store, per phone. The same algorithms on both:
 * iPhone CommonCrypto and pure Kotlin (`IosDashCrypto`), Android the JVM classes the old Android Dash
 * driver uses (SpongyCastle, Tink, javax, SecureRandom), which the JVM tests check against the same
 * vectors.
 */

/** A new key exchange (X25519, AES-CMAC, random bytes) for one pairing. */
expect fun newDashKeyExchange(): DashKeyExchange

/** AES-CCM of the session messages. */
expect fun dashAesCcmCipher(): AesCcmCipher

/** AES-ECB of the EAP-AKA milenage. */
expect fun dashAesEcbBlockCipher(): AesEcbBlockCipher

/** Random bytes of the session nonces. */
expect fun dashSecureRandomBytes(): SecureRandomBytes

/**
 * The pod state store of a pump built without one. iPhone: the Keychain item of Dash (the tests of
 * `IosDashPump` rely on it). Android: none, it throws: the host always gives its own store, and a
 * forgotten store must fail at once rather than keep a pod in the wrong place.
 */
expect fun defaultDashPodStateStore(): DashPodStateStore
