package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.AppViewModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Built here as MainActivity builds it: on the main thread, with the real Main dispatcher, where a
 * launch from the constructor runs inline (viewModelScope is Main.immediate). The work the
 * ViewModel runs off the main thread must still wait until construction is over, or it reaches
 * properties not yet initialised (the forwarding resume's delivery lock, the poll loop's check
 * rounds). A test that swaps Main for a plain executor cannot see this: there every launch queues.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelStartupOrderRobolectricTest {
    @Test
    fun theBackgroundWorkStartsOnlyOnceConstructionIsOver() {
        val store = ViewModelStore()
        try {
            val model = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            store.put("startup", model)
            assertFalse("started while the constructor was still running", model.backgroundWorkStarted)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(model.backgroundWorkStarted)
        } finally {
            store.clear()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
