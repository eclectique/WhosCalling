package ua.antispam.whocalls

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.xmlpull.v1.XmlPullParser

/** One pause for everything: the app button, the quick-settings tile, the home-screen widget and the launcher shortcut. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProtectionTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }

    // ---- the toggle ----------------------------------------------------------------------------------------

    @Test
    fun theToggleAlternatesBetweenPausedAndActive() {
        assertFalse(AppPrefs.isPaused(app))
        assertTrue(Protection.toggle(app))
        assertTrue(AppPrefs.isPaused(app))
        assertFalse(Protection.toggle(app))
        assertFalse(AppPrefs.isPaused(app))
    }

    @Test
    fun theOwnBlocklistIsNotPausedByIt() {
        AppPrefs.addBlockedNumber(app, "0670001122")
        Protection.toggle(app)
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, CallPolicy.verdict(app, "+380670001122"))
    }

    @Test
    fun theStatusSaysActiveOrUntilWhen() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val en = AppConfig.wrap(app)
        assertEquals("Active", Protection.statusText(en, app))
        Protection.toggle(app)
        assertTrue(Protection.statusText(en, app).matches(Regex("""Paused until \d\d:\d\d""")))
    }

    // ---- the widget ----------------------------------------------------------------------------------------

    private fun widgetView(): View = ProtectionWidget.build(app).apply(app, FrameLayout(app))

    @Test
    fun theWidgetShowsTheStatusAndReactsToATap() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val active = widgetView()
        assertTrue(texts(active).contains("Shield"))
        assertTrue(texts(active).contains("Active"))
        assertTrue(active.findViewById<View>(R.id.widget_root).hasOnClickListeners())

        AppPrefs.pauseFor(app)
        assertTrue(texts(widgetView()).any { it.startsWith("Paused until ") })
    }

    @Test
    fun aPlacedWidgetIsRedrawnWhenTheStateChanges() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(ProtectionWidget::class.java, R.layout.widget_protection)
        ProtectionWidget().onUpdate(app, manager, intArrayOf(id))
        assertTrue(texts(shadowOf(manager).getViewFor(id)).contains("Active"))

        Protection.toggle(app) // from the tile, the app or the shortcut
        assertTrue(texts(shadowOf(manager).getViewFor(id)).any { it.startsWith("Paused until ") })
        Protection.toggle(app)
        assertTrue(texts(shadowOf(manager).getViewFor(id)).contains("Active"))
    }

    @Test
    @Config(sdk = [29, 35])
    fun aPlacedWidgetIsRedrawnWhenTheAppLanguageChanges() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(ProtectionWidget::class.java, R.layout.widget_protection)
        ProtectionWidget().onUpdate(app, manager, intArrayOf(id))
        assertTrue(texts(shadowOf(manager).getViewFor(id)).contains("Shield"))

        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            // Android sends this to the package when its selection changes in either picker.
            ProtectionWidget().onReceive(app, Intent(Intent.ACTION_LOCALE_CHANGED))
        }
        assertTrue(texts(shadowOf(manager).getViewFor(id)).contains(AppConfig.wrap(app).getString(R.string.tile_label)))
    }

    @Test
    fun theTapOnTheWidgetTogglesThePause() {
        ProtectionToggleReceiver().onReceive(app, Intent())
        assertTrue(AppPrefs.isPaused(app))
        ProtectionToggleReceiver().onReceive(app, Intent())
        assertFalse(AppPrefs.isPaused(app))
    }

    @Test
    fun theWidgetIsDeclaredAndBothItsReceiversArePrivate() {
        // The system delivers the widget broadcasts itself; no other app needs to reach the provider.
        val widget = app.packageManager.getReceiverInfo(ComponentName(app, ProtectionWidget::class.java), 0)
        assertFalse(widget.exported)
        val tap = app.packageManager.getReceiverInfo(ComponentName(app, ProtectionToggleReceiver::class.java), 0)
        assertFalse(tap.exported)
    }

    // ---- the launcher shortcuts ----------------------------------------------------------------------------

    @Test
    fun thePauseShortcutTogglesAndSaysSo() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        val first = Robolectric.buildActivity(QuickActionActivity::class.java).create()
        assertTrue(AppPrefs.isPaused(app))
        assertEquals("Automatic blocking paused for an hour", ShadowToast.getTextOfLatestToast())
        assertTrue(first.get().isFinishing) // no screen: it closes at once

        Robolectric.buildActivity(QuickActionActivity::class.java).create()
        assertFalse(AppPrefs.isPaused(app))
        assertEquals("Automatic blocking resumed", ShadowToast.getTextOfLatestToast())
    }

    private class Shortcut(val id: String, val target: String, val longLabel: Boolean)

    private fun declaredShortcuts(): List<Shortcut> {
        val parser = app.resources.getXml(R.xml.shortcuts)
        val found = ArrayList<Shortcut>()
        var id = ""
        var long = false
        val android = "http://schemas.android.com/apk/res/android"
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "shortcut" -> {
                    id = parser.getAttributeValue(android, "shortcutId")
                    long = parser.getAttributeValue(android, "shortcutLongLabel") != null
                }
                "intent" -> found += Shortcut(id, parser.getAttributeValue(android, "targetClass"), long)
            }
        }
        return found
    }

    @Test
    fun fourShortcutsPointAtScreensThatExist() {
        val shortcuts = declaredShortcuts()
        assertEquals(listOf("pause", "scan", "stats", "diagnostics"), shortcuts.map { it.id })
        for (s in shortcuts) assertNotNull(s.id, app.packageManager.getActivityInfo(ComponentName(app.packageName, s.target), 0))
        assertEquals(QuickActionActivity::class.java.name, shortcuts.first { it.id == "pause" }.target)
        assertTrue(shortcuts.first { it.id == "pause" }.longLabel)
    }

    @Test
    fun theLauncherActivityPointsAtTheShortcuts() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
        val activity = app.packageManager.queryIntentActivities(launcher, android.content.pm.PackageManager.GET_META_DATA).single().activityInfo
        assertEquals(MainActivity::class.java.name, activity.name)
        assertEquals(R.xml.shortcuts, activity.metaData.getInt("android.app.shortcuts"))
    }

    @Test
    fun theShortcutLabelsAreShortEnoughForTheLauncher() {
        for (language in listOf(AppPrefs.LANG_UK, AppPrefs.LANG_EN)) {
            AppPrefs.setLanguage(app, language)
            val localized = AppConfig.wrap(app)
            for (id in listOf(R.string.shortcut_pause, R.string.shortcut_scan, R.string.shortcut_stats, R.string.shortcut_diag)) {
                val label = localized.getString(id)
                assertTrue("$language: $label", label.length <= 12)
            }
        }
    }
}
