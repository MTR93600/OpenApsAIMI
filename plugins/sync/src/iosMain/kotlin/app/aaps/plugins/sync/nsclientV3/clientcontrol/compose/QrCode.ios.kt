package app.aaps.plugins.sync.nsclientV3.clientcontrol.compose

/**
 * The QR code the iOS master shows when it adds a client, made by the pure Kotlin [QrCodeEncoder].
 *
 * It used Core Image (`CIQRCodeGenerator`) before. Core Image could not render the code inside the
 * simulator test binary, so the code was never really tested on iOS. The Kotlin encoder runs the
 * same everywhere, and the JVM tests check that ZXing reads back every code it makes.
 *
 * Same error correction level (M) and same UTF-8 header as the ZXing version on Android and the
 * desktop, so a text gives a code of the same size on every platform. No border: `QrCodeImage`
 * draws it. Returns null only when the text is too long for any QR code, which hides the QR options.
 */
internal actual fun qrModules(text: String): QrModules? = QrCodeEncoder.encode(text)
