package com.subaruflugle.mdown

import android.view.LayoutInflater
import android.view.View
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Opens the app the way a phone does. A screen that cannot be inflated - a view with no
 * layout_width or layout_height, a missing resource, a broken theme - fails here in seconds
 * instead of on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MainActivityLaunchTest {

    @Test
    fun mainActivityOpens() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertFalse(activity.isFinishing)
        assertNotNull(activity.findViewById<View>(R.id.urlInput))
        assertNotNull(activity.findViewById<View>(R.id.downloadButton))
        assertNotNull(activity.findViewById<View>(R.id.whatsappStatusButton))
        assertNotNull(activity.findViewById<View>(R.id.downloadsContainer))
        activity.finish()
    }

    @Test
    fun everyLayoutInflates() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val inflater: LayoutInflater = activity.layoutInflater
        R.layout::class.java.fields.forEach { field ->
            val id = field.getInt(null)
            try {
                inflater.inflate(id, null, false)
            } catch (t: Throwable) {
                throw AssertionError("Layout ${field.name} does not inflate: ${t.message}", t)
            }
        }
        activity.finish()
    }
}
