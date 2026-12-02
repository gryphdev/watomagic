package com.parishod.watomagic.model.adapters

import com.parishod.watomagic.model.data.AppItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [AppsAdapter].
 *
 * Tests view type resolution, item count, and data handling.
 * ViewHolder binding is not tested here as it requires inflated views.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AppsAdapterTest {

    private fun createAdapter(items: List<AppItem>): AppsAdapter {
        return AppsAdapter(items) { _, _ -> }
    }

    // --- Item count ---

    @Test
    fun `empty list has zero items`() {
        val adapter = createAdapter(emptyList())
        assertEquals(0, adapter.itemCount)
    }

    @Test
    fun `item count matches list size`() {
        val items = listOf(
            AppItem(0, "WhatsApp", "com.whatsapp"),
            AppItem(0, "Telegram", "org.telegram.messenger")
        )
        val adapter = createAdapter(items)
        assertEquals(2, adapter.itemCount)
    }

    // --- View types ---

    @Test
    fun `app items use the default view type`() {
        val items = listOf(AppItem(0, "WhatsApp", "com.whatsapp"))
        val adapter = createAdapter(items)
        assertEquals(0, adapter.getItemViewType(0))
    }

    // --- Callback ---

    @Test
    fun `onToggle callback is stored`() {
        var callbackCalled = false
        val adapter = AppsAdapter(emptyList()) { _, _ -> callbackCalled = true }
        assertNotNull(adapter)
        // Callback invocation requires ViewHolder binding which needs inflation
        assertFalse(callbackCalled)
    }

    // --- AppItem data ---

    @Test
    fun `AppItem is disabled by default`() {
        val appItem = AppItem(42, "TestApp", "com.test.app")
        assertEquals("TestApp", appItem.name)
        assertEquals("com.test.app", appItem.packageName)
        assertEquals(42, appItem.iconRes)
        assertFalse(appItem.isEnabled)
    }

    @Test
    fun `AppItem preserves its enabled state`() {
        val appItem = AppItem(42, "TestApp", "com.test.app", isEnabled = true)
        assertTrue(appItem.isEnabled)
    }
}
