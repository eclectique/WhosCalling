package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One request per call: a second lookup of a number that is still being asked for joins the first one. */
class LookupSharingTest {
    @Before
    fun freshCache() = LookupClient.clearCache()

    @Test
    fun ordinaryCallerLookupsStayOfflineEvenWhenLiveTestsAreEnabled() {
        val result = LookupClient.lookup("+380950001463")
        assertEquals(LookupOutcome.Failure.Reason.NO_CONNECTION, (result as LookupOutcome.Failure).reason)
    }

    @Test
    fun aSecondAskerWaitsForTheRequestUnderWayInsteadOfSendingAnother() {
        val requests = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val answer = LookupOutcome.NotFound("https://example.invalid/nomer/0501112233")
        val slowSite: (List<String>) -> LookupOutcome = {
            requests.incrementAndGet()
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            answer
        }
        val pool = Executors.newFixedThreadPool(3)
        try {
            val first = pool.submit<LookupOutcome> { LookupClient.lookup("+380501112233", slowSite) } // the screening service
            started.await(5, TimeUnit.SECONDS)
            val others = (1..2).map { pool.submit<LookupOutcome> { LookupClient.lookup("0501112233", slowSite) } } // the card
            Thread.sleep(100)
            release.countDown()
            assertSame(answer, first.get(5, TimeUnit.SECONDS))
            others.forEach { assertSame(answer, it.get(5, TimeUnit.SECONDS)) }
            assertEquals(1, requests.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun aFinishedFailureIsNotRememberedSoTheNextCallAsksAgain() {
        val requests = AtomicInteger()
        val offline: (List<String>) -> LookupOutcome = {
            requests.incrementAndGet()
            LookupOutcome.Failure(LookupOutcome.Failure.Reason.NO_CONNECTION, null)
        }
        LookupClient.lookup("0501112244", offline)
        LookupClient.lookup("0501112244", offline)
        assertEquals(2, requests.get())
    }

    @Test
    fun aFoundAnswerIsReusedFromMemory() {
        val requests = AtomicInteger()
        val site: (List<String>) -> LookupOutcome = { requests.incrementAndGet(); LookupOutcome.NotFound("u") }
        LookupClient.lookup("0501112255", site)
        LookupClient.lookup("+380501112255", site)
        assertEquals(1, requests.get())
    }
}
