package app.aaps.pump.omnipod.o5ctl.ui

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypePlainText
import platform.darwin.NSObject

/**
 * Lets the user pick a certificate file (the `.o5keypair` JSON, or a text file with the packed form)
 * in the iOS Files app, and gives its text to [onText]. A file that cannot be read as UTF-8 text gives
 * [onFailure]; a cancel gives nothing.
 *
 * The picker copies the file into the app (`asCopy`), so no security scoped access is needed. Not
 * tested on a phone.
 */
class O5CertificateFilePicker(
    private val onText: (String) -> Unit,
    private val onFailure: () -> Unit,
) {

    /** Kept while the picker is open: UIKit holds its delegate weakly. */
    private var delegate: PickerDelegate? = null

    /** Shows the picker over the screen in front. Call on the main thread. */
    fun show() {
        val host = topViewController() ?: return onFailure()
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf(UTTypeJSON, UTTypePlainText, UTTypeData),
            asCopy = true
        )
        val pickerDelegate = PickerDelegate()
        delegate = pickerDelegate
        picker.delegate = pickerDelegate
        picker.allowsMultipleSelection = false
        host.presentViewController(picker, animated = true, completion = null)
    }

    private fun topViewController(): UIViewController? {
        var controller = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
        while (true) {
            controller = controller.presentedViewController ?: return controller
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private inner class PickerDelegate : NSObject(), UIDocumentPickerDelegateProtocol {

        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
            delegate = null
            val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL ?: return onFailure()
            val text = NSString.stringWithContentsOfURL(url, encoding = NSUTF8StringEncoding, error = null)
            if (text == null) onFailure() else onText(text)
        }

        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
            delegate = null
        }
    }
}
