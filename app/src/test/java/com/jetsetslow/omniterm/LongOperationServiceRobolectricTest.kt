package com.jetsetslow.omniterm

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * When Android refuses the long-operation foreground service (the dataSync quota on Android 15+),
 * the user is told instead of only a log line being written.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LongOperationServiceRobolectricTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun aRefusedForegroundStartIsShownToTheUser() {
        val controller = Robolectric.buildService(LongOperationService::class.java).create()
        val service = controller.get()
        shadowOf(service).setThrowInStartForeground(IllegalStateException("Foreground service start not allowed"))
        try {
            service.onStartCommand(
                Intent(application, LongOperationService::class.java)
                    .setAction(LongOperationService.ACTION_START_OR_UPDATE)
                    .putExtra(LongOperationService.EXTRA_ID, "op")
                    .putExtra(LongOperationService.EXTRA_LABEL, "Upload: fixture.iso")
                    .putExtra(LongOperationService.EXTRA_TOTAL_BYTES, 100L),
                0,
                1,
            )

            val shown = shadowOf(application.getSystemService(NotificationManager::class.java)).activeNotifications
                .map { it.notification }
                .filter { it.channelId == LongOperationService.CHANNEL_ID }
            assertThat(shown).hasSize(1)
            assertThat(shown.single().extras.getString(Notification.EXTRA_TITLE))
                .isEqualTo(application.getString(R.string.long_operation_not_protected_title))
            assertThat(shown.single().extras.getString(Notification.EXTRA_TEXT))
                .isEqualTo(application.getString(R.string.long_operation_not_protected_text))
            assertThat(shadowOf(service).isStoppedBySelf).isTrue()
        } finally {
            controller.destroy()
        }
    }
}
