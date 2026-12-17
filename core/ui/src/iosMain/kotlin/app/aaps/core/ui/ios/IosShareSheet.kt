package app.aaps.core.ui.ios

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
 * The iOS share sheet. Send logs and the Libre 3 log screen both use this.
 *
 * A sheet with no anchor crashes on iPad, so the popover is anchored to the middle of the screen.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
object IosShareSheet {

    /** Shares [text]. A Kotlin string is not an Obj-C object, so it is wrapped first. */
    fun presentText(text: String): Boolean = present(listOf(NSString.create(string = text)))

    /**
     * Shows [items]. [onComplete] runs when the user finishes, and only if the sheet was shown.
     * Returns false when there is no screen.
     */
    fun present(items: List<*>, onComplete: ((Boolean) -> Unit)? = null): Boolean {
        val host = topViewController() ?: return false
        val sheet = UIActivityViewController(activityItems = items, applicationActivities = null)
        if (onComplete != null) {
            sheet.completionWithItemsHandler = { _, completed, _, _ -> onComplete(completed) }
        }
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
    fun topViewController(): UIViewController? {
        var controller = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
        while (true) {
            controller = controller.presentedViewController ?: return controller
        }
    }

    private const val NO_ARROW: ULong = 0u
}
