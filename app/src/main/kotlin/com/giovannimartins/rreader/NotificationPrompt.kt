package com.giovannimartins.rreader

import android.os.Build

/**
 * When the app asks to show notifications (ADR 0025): once, the first time it opens, on Android 13 and later (where
 * notifications need the listener's permission) and only when they are not allowed yet. The answer is the listener's:
 * the app never asks again, and works the same without them.
 */
internal object NotificationPrompt {
    fun shouldAsk(
        sdkInt: Int,
        granted: Boolean,
        askedBefore: Boolean,
    ): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !granted && !askedBefore
}
