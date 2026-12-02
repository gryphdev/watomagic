package com.parishod.watomagic.model.adapters

import com.parishod.watomagic.model.data.AppItem
import com.parishod.watomagic.model.data.DialogListItem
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

    private fun createAdapter(items: List<DialogListItem>): AppsAdapter {
        return AppsAdapter(items) { _, _ -> }
    }

    private fun app(appItem: AppItem): DialogListItem = DialogListItem.AppItemWrapper(appItem)

    // --- Item count ---

    @Test
    fun `empty list has zero items`() {
        val adapter = createAdapter(emptyList())
        assertEquals(0, adapter.itemCount)
    }

    @Test
    fun `item count matches list size`() {
        val items = listOf(
            app(AppItem(0, "WhatsApp", "com.whatsapp")),
            app(AppItem(0, "Telegram", "org.telegram.messenger"))
        )
        val adapter = createAdapter(items)
        assertEquals(2, adapter.itemCount)
    }

    @Test
    fun `section headers are counted as items`() {
        val items = listOf(
            app(AppItem(0, "WhatsApp", "com.whatsapp")),
            DialogListItem.SectionHeader("Experimental"),
            app(AppItem(0, "LinkedIn", "com.linkedin.android", isExperimental = true))
        )
        val adapter = createAdapter(items)
        assertEquals(3, adapter.itemCount)
    }

    // --- View types ---

    @Test
    fun `app items use the app view type`() {
        val items = listOf(app(AppItem(0, "WhatsApp", "com.whatsapp")))
        val adapter = createAdapter(items)
        assertEquals(1, adapter.getItemViewType(0))
    }

    @Test
    fun `section header uses the section view type`() {
        val items = listOf(DialogListItem.SectionHeader("Experimental"))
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
