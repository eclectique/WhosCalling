package ua.antispam.whocalls

import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MissedCallNotifierTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val url = "https://example.invalid/nomer/0670001122"

    private fun entry(outcome: LookupOutcome, number: String = "380670001122") =
        HistoryEntry.create(time = 1_000, number = number, outcome = outcome, answered = false)

    private fun found(percent: Int, level: Level, ratings: Int, owner: String? = null) =
        LookupOutcome.Found(NumberInfo(url, percent, level, ratings, "01.10.2026", owner, emptyList()))

    private fun inLanguage(language: String): android.content.Context {
        AppPrefs.setLanguage(app, language)
        return AppConfig.wrap(app)
    }

    // ---- text ------------------------------------------------------------------------------

    @Test
    fun ratedNumberShowsLevelPercentAndRatings() {
        val c = MissedCallNotifier.content(inLanguage(AppPrefs.LANG_UK), entry(found(92, Level.DANGEROUS, 14)))
        assertEquals("Пропущений: +380 67 000 11 22", c.title)
        assertEquals("Небезпечний · 92% · Оцінок: 14 · Мобільний · Київстар", c.text)
        assertEquals(Level.DANGEROUS.color, c.color)
    }

    @Test
    fun englishTextAndOwner() {
        val c = MissedCallNotifier.content(inLanguage(AppPrefs.LANG_EN), entry(found(72, Level.ANNOYING, 6, owner = "Acme Ltd")))
        assertEquals("Missed: +380 67 000 11 22", c.title)
        assertEquals("Annoying · 72% · Ratings: 6 · Acme Ltd · Mobile · Kyivstar", c.text)
    }

    @Test
    fun numberWithoutRatingsOrWithoutPage() {
        val uk = inLanguage(AppPrefs.LANG_UK)
        assertEquals("Оцінок немає · Мобільний · Київстар", MissedCallNotifier.content(uk, entry(found(0, Level.NONE, 0))).text)
        assertEquals("Немає в базі · Мобільний · Київстар", MissedCallNotifier.content(uk, entry(LookupOutcome.NotFound(url))).text)
        assertEquals(
            "Не перевірено · Мобільний · Київстар",
            MissedCallNotifier.content(uk, entry(LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, url))).text,
        )
    }

    @Test
    fun aRepeatCallerShowsHowOftenItHasCalled() {
        val en = inLanguage(AppPrefs.LANG_EN)
        assertEquals("Annoying · 72% · Ratings: 6 · Mobile · Kyivstar", MissedCallNotifier.content(en, entry(found(72, Level.ANNOYING, 6)), calls = 1).text)
        assertEquals(
            "Annoying · 72% · Ratings: 6 · Mobile · Kyivstar · calls: 3",
            MissedCallNotifier.content(en, entry(found(72, Level.ANNOYING, 6)), calls = 3).text,
        )
        val uk = inLanguage(AppPrefs.LANG_UK)
        assertEquals("Небезпечний · 92% · Оцінок: 14 · Мобільний · Київстар · дзвінків: 2", MissedCallNotifier.content(uk, entry(found(92, Level.DANGEROUS, 14)), calls = 2).text)
    }

    @Test
    fun theKindOfNumberIsLeftOutWhenNothingIsKnownAboutIt() {
        val c = MissedCallNotifier.content(inLanguage(AppPrefs.LANG_EN), entry(found(72, Level.ANNOYING, 6), number = "999999999999"))
        assertEquals("Annoying · 72% · Ratings: 6", c.text)
    }

    @Test
    fun hiddenNumberHasItsOwnTitle() {
        val c = MissedCallNotifier.content(inLanguage(AppPrefs.LANG_EN), HistoryEntry.hidden(1_000))
        assertEquals("Missed: number hidden", c.title)
        assertEquals("No answer", c.text)
    }

    // ---- posting ---------------------------------------------------------------------------

    @Test
    fun postedNotificationCarriesTheSameText() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_UK)
        val manager = app.getSystemService(NotificationManager::class.java)
        MissedCallNotifier.post(app, entry(found(92, Level.DANGEROUS, 14)))

        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Пропущений: +380 67 000 11 22", posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Небезпечний · 92% · Оцінок: 14 · Мобільний · Київстар", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(shadowOf(manager).notificationChannels.any { it.id == "missed_calls" })
    }

    @Test
    fun nothingIsPostedWhileNotificationsAreOff() {
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(false)
        MissedCallNotifier.post(app, entry(found(92, Level.DANGEROUS, 14)))
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    // ---- blocked calls ---------------------------------------------------------------------

    private fun blocked(number: String = "380670001122") = HistoryEntry.autoBlocked(2_000, number)

    @Test
    fun blockedCallNamesTheNumberAndSaysItWasRejected() {
        val uk = MissedCallNotifier.blockedContent(inLanguage(AppPrefs.LANG_UK), blocked(), known = null)
        assertEquals("Заблоковано: +380 67 000 11 22", uk.title)
        assertEquals("Дзвінок відхилено автоматично", uk.text)
        val en = MissedCallNotifier.blockedContent(inLanguage(AppPrefs.LANG_EN), blocked(), known = null)
        assertEquals("Blocked: +380 67 000 11 22", en.title)
        assertEquals("Call rejected automatically", en.text)
    }

    @Test
    fun blockedCallAddsTheLevelWhenTheNumberWasRatedBefore() {
        val earlier = entry(found(92, Level.DANGEROUS, 14, owner = "Acme Ltd"))
        val c = MissedCallNotifier.blockedContent(inLanguage(AppPrefs.LANG_EN), blocked(), earlier)
        assertEquals("Call rejected automatically · Dangerous · 92% · Acme Ltd", c.text)
        assertEquals(Level.DANGEROUS.color, c.color)
    }

    @Test
    fun postedBlockedNotificationUsesItsOwnChannelAndRemembersEarlierVerdicts() {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        HistoryStore.add(app, entry(found(92, Level.DANGEROUS, 14)))
        val manager = app.getSystemService(NotificationManager::class.java)
        MissedCallNotifier.postBlocked(app, blocked())

        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("Blocked: +380 67 000 11 22", posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Call rejected automatically · Dangerous · 92%", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(shadowOf(manager).notificationChannels.any { it.id == "blocked_calls" })
    }

    @Test
    fun nothingIsPostedForABlockedCallWhileNotificationsAreOff() {
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(false)
        MissedCallNotifier.postBlocked(app, blocked())
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    private fun waitForNotifications(count: Int): Int {
        val manager = app.getSystemService(NotificationManager::class.java)
        val deadline = System.currentTimeMillis() + 3_000
        while (shadowOf(manager).allNotifications.size < count && System.currentTimeMillis() < deadline) Thread.sleep(25)
        return shadowOf(manager).allNotifications.size
    }

    @Test
    fun theMonitorNotifiesAboutABlockedCallOnlyWhileTheSettingIsOn() {
        CallMonitor.onBlocked(app, "+380 67 000 11 22")
        assertEquals(1, waitForNotifications(1))

        AppPrefs.setBlockedNotifications(app, false)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        CallMonitor.onBlocked(app, "+380 67 000 11 22")
        val deadline = System.currentTimeMillis() + 3_000
        while (HistoryStore.list(app).count { it.blocked } < 2 && System.currentTimeMillis() < deadline) Thread.sleep(25)
        Thread.sleep(150) // the notification decision comes right after the history write
        assertEquals(2, HistoryStore.list(app).count { it.blocked }) // both calls are in the history regardless
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun twoMissedCallsGiveTwoNotifications() {
        val manager = app.getSystemService(NotificationManager::class.java)
        MissedCallNotifier.post(app, entry(found(92, Level.DANGEROUS, 14)))
        MissedCallNotifier.post(app, entry(LookupOutcome.NotFound(url), number = "48600000000"))
        assertEquals(2, shadowOf(manager).allNotifications.size)
    }
}
