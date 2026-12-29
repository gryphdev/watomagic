package com.parishod.watomagic.model.adapters

import android.app.Application
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.parishod.watomagic.R
import com.parishod.watomagic.model.data.AppItem
import com.parishod.watomagic.model.data.DialogListItem
import com.parishod.watomagic.model.preferences.PreferencesManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [AppsAdapter].
 *
 * Tests view type resolution, item count, data handling and binding of apps that
 * are not installed in the current profile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AppsAdapterTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        PreferencesManager.resetInstance()
        PreferencesManager.getPreferencesInstance(context)
    }

    @After
    fun tearDown() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        PreferencesManager.resetInstance()
    }

    private fun createAdapter(items: List<DialogListItem>): AppsAdapter {
        return AppsAdapter(items) { _, _ -> }
    }

    private fun app(appItem: AppItem): DialogListItem = DialogListItem.AppItemWrapper(appItem)

    private fun bindApp(
        appItem: AppItem,
        onToggle: (Int, Boolean) -> Unit = { _, _ -> }
    ): AppsAdapter.AppViewHolder {
        val adapter = AppsAdapter(listOf(app(appItem)), onToggle)
        val parent = FrameLayout(ContextThemeWrapper(context, R.style.Theme_WaReply))
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        return holder as AppsAdapter.AppViewHolder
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

    // --- Apps not installed in the current profile ---

    @Test
    fun `app not installed in current profile keeps toggle enabled and reflects preference`() {
        val prefs = PreferencesManager.getPreferencesInstance(context)
        prefs.saveEnabledApps("org.telegram.messenger", true)
        prefs.saveEnabledApps("com.whatsapp", false)

        val holder = bindApp(AppItem(0, "WhatsApp", "com.whatsapp"))

        assertTrue(holder.toggle.isEnabled)
        assertFalse(holder.toggle.isChecked)
        assertEquals("WhatsApp", holder.name.text.toString())
        assertNotNull(holder.icon.drawable)
    }

    @Test
    fun `toggling app not installed in current profile updates preferences and callback`() {
        val prefs = PreferencesManager.getPreferencesInstance(context)
        prefs.saveEnabledApps("org.telegram.messenger", true)
        prefs.saveEnabledApps("com.whatsapp", false)
        var toggledPosition = -1
        var toggledValue: Boolean? = null

        val holder = bindApp(AppItem(0, "WhatsApp", "com.whatsapp")) { position, isChecked ->
            toggledPosition = position
            toggledValue = isChecked
        }

        holder.toggle.isChecked = true

        assertTrue(prefs.isAppEnabled("com.whatsapp"))
        assertEquals(0, toggledPosition)
        assertTrue(toggledValue == true)

        holder.toggle.isChecked = false

        assertFalse(prefs.isAppEnabled("com.whatsapp"))
        assertEquals(0, toggledPosition)
        assertTrue(toggledValue == false)
    }

    @Test
    fun `enabled preference is reflected for app not installed in current profile`() {
        val prefs = PreferencesManager.getPreferencesInstance(context)
        prefs.saveEnabledApps("com.whatsapp", true)

        val holder = bindApp(AppItem(0, "WhatsApp", "com.whatsapp"))

        assertTrue(holder.toggle.isEnabled)
        assertTrue(holder.toggle.isChecked)
    }

    @Test
    fun `app name falls back to supported app name or package`() {
        val supportedHolder = bindApp(AppItem(0, "", "com.whatsapp"))
        assertEquals("WhatsApp", supportedHolder.name.text.toString())

        val unknownHolder = bindApp(AppItem(0, "", "com.example.unknown"))
        assertEquals("com.example.unknown", unknownHolder.name.text.toString())
        assertTrue(unknownHolder.toggle.isEnabled)
    }
}
