package com.jetsetslow.omniterm

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.rememberTextFilePicker
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowToast

/** A picked file the provider hands over no stream for is reported, not silently ignored. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TextFilePickerRobolectricTest {

    @get:Rule val compose = createComposeRule()

    /** A provider with no stream for any file, as a cloud or work-profile picker can be. */
    private class NoStreamProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = null
    }

    private class CapturingRegistry : ActivityResultRegistry() {
        var launchedRequest = -1
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launchedRequest = requestCode
        }
    }

    @Test
    fun aPickedFileWithNoStreamIsReportedAsUnreadable() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val provider = NoStreamProvider().apply {
            attachInfo(context, ProviderInfo().apply { authority = "no-stream" })
        }
        ShadowContentResolver.registerProviderInternal("no-stream", provider)
        val registry = CapturingRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = registry
        }
        var pick: (() -> Unit)? = null
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val launch = rememberTextFilePicker { }
                SideEffect { pick = launch }
            }
        }
        compose.waitForIdle()
        pick!!.invoke()
        compose.waitForIdle()

        registry.dispatchResult(registry.launchedRequest, Uri.parse("content://no-stream/missing.txt"))
        compose.waitForIdle()

        assertEquals(
            context.getString(R.string.could_not_read_file, "missing.txt"),
            ShadowToast.getTextOfLatestToast(),
        )
    }
}
