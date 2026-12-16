package app.aaps.plugins.source

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSString
import platform.Foundation.create
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController

/**
 * Shows the Libre 3 log text in the iOS share sheet.
 *
 * This is the same sheet **Maintenance, Send logs** uses (`UIActivityViewController`): Mail,
 * Messages, AirDrop, Save to Files. Android shares the driver lines with `ACTION_SEND`. There is
 * no second export path here.
 *
 * Call this from the button. That click is already on the main thread. A sheet with no anchor
 * crashes on iPad, so the popover is anchored to the middle of the screen in front.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object Libre3IosLogShare {

    /** True when the sheet was presented. False when there is no screen to put it on. */
    fun present(text: String): Boolean {
        val host = topViewController() ?: return false
        // A Kotlin String is not an Obj-C object. The sheet needs an NSString or it can crash.
        val item = NSString.create(string = text)
        val sheet = UIActivityViewController(activityItems = listOf(item), applicationActivities = null)
        sheet.popoverPresentationController?.let { popover ->
            val anchor = host.view
            popover.sourceView = anchor
            popover.sourceRect = anchor.bounds.useContents {
                CGRectMake(size.width / 2.0, size.height / 2.0, 0.0, 0.0)
            }
            popover.permittedArrowDirections = NO_ARROW
        }
        host.presentViewController(sheet, animated = true, completion = null)
        return true
    }

    /** The screen in front. Presenting on a controller that is itself covered does nothing. */
    private fun topViewController(): UIViewController? {
        var controller = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
        while (true) {
            controller = controller.presentedViewController ?: return controller
        }
    }

    private const val NO_ARROW: ULong = 0u
}
