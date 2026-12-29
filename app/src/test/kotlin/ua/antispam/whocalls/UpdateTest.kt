package ua.antispam.whocalls

import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest

/** In-app updates: reading GitHub's answer, the checks, the download rules and the screen. No test touches the network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdateTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val base = UpdateChecker.DOWNLOAD_PREFIX

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val hex64 = "a".repeat(64)

    /** What GitHub's "latest release" endpoint answers (only the fields we read). */
    private fun releaseJson(
        tag: String = "v0.9.1",
        asset: String = "AntiSpam-Android-v0.9.1.apk",
        url: String = "${base}v0.9.1/AntiSpam-Android-v0.9.1.apk",
        size: Long = 275_000,
        digest: String? = "sha256:$hex64",
        body: String = "- Faster things\n- Fewer bugs\nSHA-256: ${"b".repeat(64)}",
        draft: Boolean = false,
        prerelease: Boolean = false,
    ): String {
        val a = JSONObject().put("name", asset).put("browser_download_url", url).put("size", size)
        if (digest != null) a.put("digest", digest)
        return JSONObject().put("tag_name", tag).put("draft", draft).put("prerelease", prerelease)
            .put("published_at", "2026-10-17T12:00:00Z").put("body", body)
            .put("assets", org.json.JSONArray().put(JSONObject().put("name", "notes.txt").put("browser_download_url", "${base}v0.9.1/notes.txt").put("size", 5)).put(a))
            .toString()
    }

    // ---- reading the answer ---------------------------------------------------------------------

    @Test
    fun aNormalReleaseIsRead() {
        val r = UpdateChecker.parseRelease(releaseJson())!!
        assertEquals("0.9.1", r.version)
        assertEquals("AntiSpam-Android-v0.9.1.apk", r.apkName)
        assertEquals("${base}v0.9.1/AntiSpam-Android-v0.9.1.apk", r.apkUrl)
        assertEquals(275_000L, r.size)
        assertEquals(hex64, r.sha256) // GitHub's own digest of the file wins
        assertTrue(r.notes.startsWith("- Faster things"))
    }

    @Test
    fun aReleaseIsAcceptedUnderEveryNameOfThisRepositoryAndUnderNoOther() {
        fun at(repo: String) = UpdateChecker.parseRelease(releaseJson(url = "https://github.com/$repo/releases/download/v0.9.1/AntiSpam-Android-v0.9.1.apk"))
        assertNotNull(at("eclectique/WhosCalling"))
        assertNotNull(at("eclectique/whoscalling-releases")) // the name before the rename
        assertNull(at("eclectique/another-app"))
        assertNull(at("someone/WhosCalling"))
    }

    @Test
    fun withoutGitHubsDigestTheHashFromTheNotesIsUsed() {
        assertEquals("b".repeat(64), UpdateChecker.parseRelease(releaseJson(digest = null))!!.sha256)
        assertEquals("b".repeat(64), UpdateChecker.parseRelease(releaseJson(digest = "md5:123"))!!.sha256)
        assertNull(UpdateChecker.parseRelease(releaseJson(digest = null, body = "- nothing published"))!!.sha256)
    }

    @Test
    fun anythingThatIsNotAnInstallableReleaseOfThisAppIsRefused() {
        assertNull(UpdateChecker.parseRelease("not json"))
        assertNull(UpdateChecker.parseRelease("{}"))
        assertNull(UpdateChecker.parseRelease(releaseJson(draft = true)))
        assertNull(UpdateChecker.parseRelease(releaseJson(prerelease = true)))
        assertNull(UpdateChecker.parseRelease(releaseJson(tag = "0.9.1"))) // the tag must be vX.Y.Z
        assertNull(UpdateChecker.parseRelease(releaseJson(tag = "v0.9")))
        assertNull(UpdateChecker.parseRelease(releaseJson(asset = "other.apk", url = "${base}v0.9.1/other.apk")))
        assertNull(UpdateChecker.parseRelease(releaseJson(asset = "AntiSpam-Android-v0.8.0.apk", url = "${base}v0.9.1/AntiSpam-Android-v0.8.0.apk"))) // file of another version
        assertNull(UpdateChecker.parseRelease(releaseJson(url = "https://evil.example/v0.9.1/AntiSpam-Android-v0.9.1.apk")))
        assertNull(UpdateChecker.parseRelease(releaseJson(url = "https://github.com/someone/else/releases/download/v0.9.1/AntiSpam-Android-v0.9.1.apk")))
        assertNull(UpdateChecker.parseRelease(releaseJson(size = 0)))
    }

    @Test
    fun versionsCompareNumerically() {
        assertEquals(0, UpdateChecker.compareVersions("0.8.2", "0.8.2"))
        assertTrue(UpdateChecker.compareVersions("0.9.0", "0.8.2") > 0)
        assertTrue(UpdateChecker.compareVersions("0.10.0", "0.9.9") > 0) // not a text comparison
        assertTrue(UpdateChecker.compareVersions("1.0.0", "0.99.99") > 0)
        assertTrue(UpdateChecker.compareVersions("0.8.1", "0.8.2") < 0)
        assertEquals(0, UpdateChecker.compareVersions("1.0", "1.0.0"))
    }

    // ---- the check ------------------------------------------------------------------------------

    private fun answer(code: Int, body: String = "") = { _: String -> UpdateChecker.Http(code, body) }

    @Test
    fun theCheckSaysAvailableUpToDateOrWhyNot() {
        val newer = UpdateChecker.check("0.9.0", answer(200, releaseJson()))
        assertEquals("0.9.1", (newer as UpdateOutcome.Available).release.version)
        assertEquals(UpdateOutcome.UpToDate("0.9.1"), UpdateChecker.check("0.9.1", answer(200, releaseJson())))
        assertEquals(UpdateOutcome.UpToDate("0.9.1"), UpdateChecker.check("1.0.0", answer(200, releaseJson()))) // never a downgrade
        val reason = { o: UpdateOutcome -> (o as UpdateOutcome.Failure).reason }
        assertEquals(UpdateOutcome.Failure.Reason.NOT_PUBLISHED, reason(UpdateChecker.check("0.9.0", answer(404))))
        assertEquals(UpdateOutcome.Failure.Reason.RATE_LIMITED, reason(UpdateChecker.check("0.9.0", answer(403))))
        assertEquals(UpdateOutcome.Failure.Reason.RATE_LIMITED, reason(UpdateChecker.check("0.9.0", answer(429))))
        assertEquals(UpdateOutcome.Failure.Reason.BAD_ANSWER, reason(UpdateChecker.check("0.9.0", answer(500))))
        assertEquals(UpdateOutcome.Failure.Reason.BAD_ANSWER, reason(UpdateChecker.check("0.9.0", answer(200, "<html>"))))
        assertEquals(UpdateOutcome.Failure.Reason.BAD_ANSWER, reason(UpdateChecker.check("0.9.0", answer(200, releaseJson(prerelease = true)))))
        assertEquals(UpdateOutcome.Failure.Reason.NO_CONNECTION, reason(UpdateChecker.check("0.9.0") { throw IOException("down") }))
    }

    @Test
    fun theCheckAsksTheReleasesRepositoryOnly() {
        var asked = ""
        UpdateChecker.check("0.9.0") { url -> asked = url; UpdateChecker.Http(404, "") }
        assertEquals("https://api.github.com/repositories/1423340157/releases/latest", asked) // by number: survives a rename
    }

    @Test
    fun unitTestsCannotReachTheNetworkByAccident() {
        assertTrue(UpdateChecker.networkBlocked)
        val outcome = UpdateChecker.check("0.9.0") // the real fetcher, blocked
        assertEquals(UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.NO_CONNECTION), outcome)
    }

    // ---- what is remembered -------------------------------------------------------------------------------

    @Test
    fun aReleaseSurvivesItsJsonForm() {
        val r = UpdateChecker.parseRelease(releaseJson())!!
        assertEquals(r, ReleaseInfo.fromJson(r.toJson()))
        val noHash = r.copy(sha256 = null)
        assertNull(ReleaseInfo.fromJson(noHash.toJson())!!.sha256)
        assertNull(ReleaseInfo.fromJson("garbage"))
    }

    @Test
    fun theLastCheckIsRemembered() {
        val release = UpdateChecker.parseRelease(releaseJson())!!
        assertEquals(0L, AppPrefs.updateLastCheck(app))
        AppPrefs.recordUpdateOutcome(app, UpdateOutcome.Available(release), now = 1_000)
        assertEquals(1_000L, AppPrefs.updateLastCheck(app))
        assertEquals(release, AppPrefs.updateRelease(app))
        assertEquals("", AppPrefs.updateLastError(app))

        AppPrefs.recordUpdateOutcome(app, UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.NO_CONNECTION), now = 2_000)
        assertEquals(release, AppPrefs.updateRelease(app)) // an offline check does not forget what was known
        assertEquals("NO_CONNECTION", AppPrefs.updateLastError(app))

        AppPrefs.recordUpdateOutcome(app, UpdateOutcome.UpToDate("0.9.1"), now = 3_000)
        assertNull(AppPrefs.updateRelease(app))
        assertEquals("", AppPrefs.updateLastError(app))
    }

    // ---- the download ---------------------------------------------------------------------------------------

    private val payload = ByteArray(10_000) { (it % 251).toByte() }
    private fun release(size: Long = payload.size.toLong(), sha: String? = sha(payload)) =
        ReleaseInfo("0.9.1", "AntiSpam-Android-v0.9.1.apk", "${base}v0.9.1/AntiSpam-Android-v0.9.1.apk", size, sha, "- x", "")

    private fun source(bytes: ByteArray, host: String = "release-assets.githubusercontent.com") =
        { _: String -> UpdateInstaller.Source(ByteArrayInputStream(bytes), bytes.size.toLong(), host, null) }

    @Test
    fun theFileIsDownloadedWithItsHash() {
        val progress = ArrayList<Long>()
        val result = UpdateInstaller.download(app, release(), { done, _ -> progress += done }, source(payload)) as UpdateInstaller.Download.Ok
        assertEquals(sha(payload), result.sha256)
        assertEquals(payload.size.toLong(), result.file.length())
        assertEquals("AntiSpam-Android-v0.9.1.apk", result.file.name)
        assertEquals(payload.size.toLong(), progress.last())
        result.close()
        assertFalse(result.file.exists())
    }

    @Test
    fun retryingAnUpdateKeepsTheFirstAttemptsFileUntilItsOwnerFinishes() {
        val first = UpdateInstaller.download(app, release(), opener = source(payload)) as UpdateInstaller.Download.Ok
        val secondPayload = payload.reversedArray()
        val second = UpdateInstaller.download(app, release(sha = sha(secondPayload)), opener = source(secondPayload)) as UpdateInstaller.Download.Ok
        assertTrue(first.file.readBytes().contentEquals(payload))
        assertTrue(second.file.readBytes().contentEquals(secondPayload))
        first.close()
        assertFalse(first.file.exists())
        assertTrue(second.file.exists())
        second.close()
    }

    @Test
    fun aStagingFailureReleasesTheInstallerSession() {
        val installer = app.packageManager.packageInstaller
        val previous = installer.mySessions.map { it.sessionId }
        val missing = java.io.File(app.cacheDir, "absent.apk")
        org.junit.Assert.assertThrows(IOException::class.java) { UpdateInstaller.install(app, missing) }
        assertEquals(previous, installer.mySessions.map { it.sessionId })
    }

    @Test
    fun aFileOfTheWrongSizeIsRejectedAndNothingIsKept() {
        val dir = java.io.File(app.cacheDir, "updates")
        val short = UpdateInstaller.download(app, release(), opener = source(payload.copyOf(5_000)))
        assertEquals(UpdateInstaller.Download.Failed.Reason.BAD_FILE, (short as UpdateInstaller.Download.Failed).reason)
        val long = UpdateInstaller.download(app, release(), opener = source(payload + ByteArray(10)))
        assertEquals(UpdateInstaller.Download.Failed.Reason.BAD_FILE, (long as UpdateInstaller.Download.Failed).reason)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun onlyGitHubHostsAndOurOwnAddressAreAccepted() {
        assertTrue(UpdateInstaller.hostAllowed("github.com"))
        assertTrue(UpdateInstaller.hostAllowed("objects.githubusercontent.com"))
        assertTrue(UpdateInstaller.hostAllowed("release-assets.githubusercontent.com"))
        assertFalse(UpdateInstaller.hostAllowed("evil.example"))
        assertFalse(UpdateInstaller.hostAllowed("githubusercontent.com.evil.example"))
        assertFalse(UpdateInstaller.hostAllowed("notgithub.com"))
        val wrongHost = UpdateInstaller.download(app, release(), opener = source(payload, host = "evil.example"))
        assertEquals(UpdateInstaller.Download.Failed.Reason.UNEXPECTED_HOST, (wrongHost as UpdateInstaller.Download.Failed).reason)
        val wrongUrl = UpdateInstaller.download(app, release().copy(apkUrl = "https://evil.example/a.apk"), opener = source(payload))
        assertEquals(UpdateInstaller.Download.Failed.Reason.UNEXPECTED_HOST, (wrongUrl as UpdateInstaller.Download.Failed).reason)
    }

    @Test
    fun hugeOrBrokenDownloadsFailCleanly() {
        val huge = UpdateInstaller.download(app, release(size = UpdateInstaller.MAX_BYTES + 1), opener = source(payload))
        assertEquals(UpdateInstaller.Download.Failed.Reason.TOO_BIG, (huge as UpdateInstaller.Download.Failed).reason)
        val cut = UpdateInstaller.download(app, release(), opener = { throw IOException("reset") })
        assertEquals(UpdateInstaller.Download.Failed.Reason.NO_CONNECTION, (cut as UpdateInstaller.Download.Failed).reason)
        val offline = UpdateInstaller.download(app, release()) // the real opener, blocked in tests
        assertEquals(UpdateInstaller.Download.Failed.Reason.NO_CONNECTION, (offline as UpdateInstaller.Download.Failed).reason)
    }

    // ---- the checks before installing ----------------------------------------------------------------------

    private val me = setOf("d3".repeat(32))
    private fun facts(
        release: ReleaseInfo = release(),
        downloaded: String = sha(payload),
        pkg: String? = "ua.antispam.whocalls",
        code: Long = 20,
        name: String? = "0.9.1",
        archiveSigners: Set<String> = me,
        ownSigners: Set<String> = me,
    ) = UpdateInstaller.checkFacts(release, downloaded, pkg, code, name, archiveSigners, "ua.antispam.whocalls", 15, ownSigners)

    @Test
    fun aGenuineNewerReleaseOfThisAppPasses() {
        assertNull(facts())
    }

    @Test
    fun everyKindOfWrongFileIsNamed() {
        assertEquals(UpdateInstaller.Problem.NO_HASH, facts(release = release(sha = null)))
        assertEquals(UpdateInstaller.Problem.HASH_MISMATCH, facts(downloaded = sha(byteArrayOf(1))))
        assertEquals(UpdateInstaller.Problem.NOT_AN_APK, facts(pkg = null))
        assertEquals(UpdateInstaller.Problem.WRONG_PACKAGE, facts(pkg = "com.other.app"))
        assertEquals(UpdateInstaller.Problem.NOT_NEWER, facts(code = 15))
        assertEquals(UpdateInstaller.Problem.NOT_NEWER, facts(code = 3))
        assertEquals(UpdateInstaller.Problem.WRONG_VERSION, facts(name = "0.9.2"))
        assertEquals(UpdateInstaller.Problem.WRONG_SIGNER, facts(archiveSigners = setOf("ab".repeat(32))))
        assertEquals(UpdateInstaller.Problem.WRONG_SIGNER, facts(archiveSigners = emptySet()))
        assertEquals(UpdateInstaller.Problem.WRONG_SIGNER, facts(ownSigners = emptySet()))
    }

    @Test
    fun theHashComparisonIgnoresCase() {
        assertNull(facts(downloaded = sha(payload).uppercase()))
    }

    @Test
    fun aFileThatIsNotAnApkFailsTheArchiveCheck() {
        val junk = java.io.File(app.cacheDir, "junk.apk").apply { writeBytes(payload) }
        assertEquals(UpdateInstaller.Problem.NOT_AN_APK, UpdateInstaller.verify(app, junk, sha(payload), release()))
    }

    @Test
    @Suppress("DEPRECATION")
    fun android9And10AlsoAskForTheOldSignatureFlag() {
        // Without GET_SIGNATURES those versions return no certificates for an archive: every update was WRONG_SIGNER.
        val q = UpdateInstaller.archiveFlags(29)
        assertEquals(android.content.pm.PackageManager.GET_SIGNATURES, q and android.content.pm.PackageManager.GET_SIGNATURES)
        assertEquals(android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES, q and android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        assertEquals(android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES, UpdateInstaller.archiveFlags(30))
    }

    /** Opt-in (WHOCALLS_LIVE=1): the real releases repository, read through the real network code. */
    @Test
    fun theReleasesRepositoryAnswersTheUpdateCheck() {
        org.junit.Assume.assumeTrue("WHOCALLS_LIVE not set", System.getenv("WHOCALLS_LIVE") == "1")
        // Asks as if version 0.0.1 were installed: any published release must then count as an update.
        val outcome = UpdateChecker.check("0.0.1", UpdateChecker::httpGetNetwork)
        println("LIVE update check -> ${(outcome as? UpdateOutcome.Available)?.release?.version ?: outcome}")
        assertTrue("expected a published release, got $outcome", outcome is UpdateOutcome.Available)
        val r = (outcome as UpdateOutcome.Available).release
        assertTrue(r.apkUrl.startsWith(UpdateChecker.DOWNLOAD_PREFIX))
        assertTrue(r.size in 1..UpdateInstaller.MAX_BYTES)
        assertNotNull("the release must publish a SHA-256 (GitHub digest or the notes line)", r.sha256)
        assertEquals(64, r.sha256!!.length)
    }

    // ---- the screen ----------------------------------------------------------------------------------------------

    private fun views(root: View, into: MutableList<View> = ArrayList()): List<View> {
        into += root
        if (root is ViewGroup) for (i in 0 until root.childCount) views(root.getChildAt(i), into)
        return into
    }

    /** Only what the user can actually see: a hidden button is still in the view tree. */
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    /** The update section is on the "App" page; the banner about a new version is on the home screen. */
    private fun screen(page: MainActivity.Page = MainActivity.Page.APP): MainActivity {
        AppPrefs.setLanguage(app, AppPrefs.LANG_EN)
        return Robolectric.buildActivity(MainActivity::class.java, MainActivity.pageIntent(app, page)).setup().get()
    }

    @Test
    fun withNothingKnownTheScreenOffersACheck() {
        val shown = texts(screen().window.decorView)
        assertTrue(shown.contains("Updates"))
        assertTrue(shown.any { it.startsWith("Current version: ") })
        assertTrue(shown.contains("Not checked yet"))
        assertTrue(shown.contains("Check"))
        assertFalse(shown.contains("Download and update"))
    }

    @Test
    fun aNewerReleaseShowsTheBannerNotesAndTheInstallButton() {
        AppPrefs.recordUpdateOutcome(app, UpdateOutcome.Available(UpdateChecker.parseRelease(releaseJson(tag = "v9.9.9", asset = "AntiSpam-Android-v9.9.9.apk", url = "${base}v9.9.9/AntiSpam-Android-v9.9.9.apk"))!!))
        val home = texts(screen(MainActivity.Page.HOME).window.decorView)
        assertTrue(home.contains("New version 9.9.9 is available")) // the banner
        assertTrue(home.contains("Update")) // the banner's button
        val shown = texts(screen().window.decorView)
        assertTrue(shown.contains("New version 9.9.9 is available")) // the status line
        assertTrue(shown.contains("Download and update"))
        assertTrue(shown.any { it.startsWith("What's new") && it.contains("Faster things") })
    }

    @Test
    fun aKnownReleaseThatIsAlreadyInstalledShowsNothing() {
        AppPrefs.recordUpdateOutcome(app, UpdateOutcome.Available(UpdateChecker.parseRelease(releaseJson(tag = "v0.0.1", asset = "AntiSpam-Android-v0.0.1.apk", url = "${base}v0.0.1/AntiSpam-Android-v0.0.1.apk"))!!))
        val shown = texts(screen().window.decorView) + texts(screen(MainActivity.Page.HOME).window.decorView)
        assertFalse(shown.contains("Download and update"))
        assertFalse(shown.any { it.startsWith("New version") })
    }

    @Test
    fun theDailyCheckSwitchIsOnByDefaultAndStored() {
        val activity = screen()
        val sw = views(activity.window.decorView).filterIsInstance<Switch>().first { it.contentDescription == "Check once a day" }
        assertTrue(sw.isChecked)
        sw.performClick()
        assertFalse(AppPrefs.autoUpdateCheck(app))
    }

    @Test
    fun aFailedCheckIsExplainedOnScreen() {
        val activity = screen()
        views(activity.window.decorView).first { it is TextView && it.text.toString() == "Check" }.performClick()
        val deadline = System.currentTimeMillis() + 3_000
        while (AppPrefs.updateLastError(app).isEmpty() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("NO_CONNECTION", AppPrefs.updateLastError(app)) // the network is blocked in unit tests
        assertTrue(texts(activity.window.decorView).contains("Could not check: no connection"))
        assertNotNull(AppPrefs.updateLastCheck(app))
    }

    @Test
    fun noCheckRunsOnItsOwnInUnitTests() {
        screen(MainActivity.Page.HOME) // the daily check starts from the home screen
        Thread.sleep(150)
        assertEquals(0L, AppPrefs.updateLastCheck(app)) // the daily check is skipped while the network is blocked
    }
}
