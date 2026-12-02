package app.aaps.pump.omnipod.dashctl.comm.pair

/**
 * Signs a command payload for the session. Only an Omnipod 5 connection passes a signer; Dash
 * never signs. The O5 module gives the real implementation (`O5CertificateStore` in
 * `:pump:omnipod:o5ctl`), so this module knows no Omnipod 5 type.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../comm/pair/CommandSigner.kt`, unchanged.
 * Nothing in this module uses it yet; the session gets it in step 2 of the O5 port.
 */
interface CommandSigner {

    /** Signs [data] with the secondary key and returns the raw signature (r || s, 64 bytes). */
    fun signRaw(data: ByteArray): ByteArray
}
