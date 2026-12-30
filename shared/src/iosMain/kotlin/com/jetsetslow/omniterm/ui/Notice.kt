package com.jetsetslow.omniterm.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSTimer
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.UIAccessibilityAnnouncementNotification
import platform.UIKit.UIAccessibilityPostNotification
import platform.UIKit.UIApplication
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIFontTextStyleFootnote
import platform.UIKit.UILabel
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.isAccessibilityElement

private const val NOTICE_SECONDS = 2.0
private var shown: UILabel? = null

/**
 * [text] in a dark label near the bottom of the window for two seconds, as an Android toast shows
 * it. It lies over Compose's dialogs, which are views of the same window, takes no touches, and
 * VoiceOver reads it. A new notice replaces the one that is showing. Main thread only.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun showNotice(text: String) {
    shown?.removeFromSuperview()
    shown = null
    UIAccessibilityPostNotification(UIAccessibilityAnnouncementNotification, text)
    val window = keyWindow() ?: return
    val label = UILabel().apply {
        this.text = text
        font = UIFont.preferredFontForTextStyle(UIFontTextStyleFootnote)
        textColor = UIColor.whiteColor
        backgroundColor = UIColor.blackColor.colorWithAlphaComponent(0.85)
        textAlignment = NSTextAlignmentCenter
        numberOfLines = 0
        layer.cornerRadius = 12.0
        clipsToBounds = true
        isAccessibilityElement = false
    }
    val bottom = window.safeAreaInsets.useContents { bottom }
    window.bounds.useContents {
        val (width, height) = label.sizeThatFits(CGSizeMake(size.width - 80.0, size.height)).useContents { width + 32.0 to height + 20.0 }
        label.setFrame(CGRectMake((size.width - width) / 2, size.height - bottom - height - 72.0, width, height))
    }
    window.addSubview(label)
    shown = label
    NSTimer.scheduledTimerWithTimeInterval(NOTICE_SECONDS, repeats = false) {
        label.removeFromSuperview()
        if (shown === label) shown = null
    }
}

private fun keyWindow(): UIWindow? = UIApplication.sharedApplication.connectedScenes
    .filterIsInstance<UIWindowScene>()
    .firstNotNullOfOrNull { it.keyWindow }
