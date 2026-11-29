package com.giovannimartins.rreader

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NotificationPromptTest {
    @Test
    fun `asks once on Android 13 and later while notifications are not allowed`() {
        assertThat(NotificationPrompt.shouldAsk(sdkInt = 33, granted = false, askedBefore = false)).isTrue()
        assertThat(NotificationPrompt.shouldAsk(sdkInt = 36, granted = false, askedBefore = false)).isTrue()
    }

    @Test
    fun `never asks again, nor when allowed, nor before Android 13`() {
        assertThat(NotificationPrompt.shouldAsk(sdkInt = 36, granted = false, askedBefore = true)).isFalse()
        assertThat(NotificationPrompt.shouldAsk(sdkInt = 36, granted = true, askedBefore = false)).isFalse()
        assertThat(NotificationPrompt.shouldAsk(sdkInt = 32, granted = false, askedBefore = false)).isFalse()
    }
}
