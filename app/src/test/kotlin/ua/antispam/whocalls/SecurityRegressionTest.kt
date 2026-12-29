package ua.antispam.whocalls

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class UnavailableContactsProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        if (failWithException) throw IllegalStateException("provider unavailable")
        return null
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    companion object { var failWithException = false }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class SecurityRegressionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val number = "+380501112233"

    @Before fun reset() {
        UnavailableContactsProvider.failWithException = false
        Robolectric.buildContentProvider(UnavailableContactsProvider::class.java).create(ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    @Test fun unavailablePhoneBookCannotTriggerAutomaticBlockingOrLookup() {
        AppPrefs.setBlockUnknown(app, true)
        for (throws in listOf(false, true)) {
            UnavailableContactsProvider.failWithException = throws
            assertEquals(CallPolicy.Verdict.ALLOW, CallPolicy.verdict(app, number))
            assertTrue("Do not send a possible contact to the website", AppPrefs.shouldIgnore(app, number))
        }
    }

    @Test fun unavailablePhoneBookCannotTriggerRatingLookup() {
        AppPrefs.setAutoBlockDangerous(app, true)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val decision = CallPolicy.screen(app, number, lookup = { requests.incrementAndGet(); LookupOutcome.NotFound("") })
        assertEquals(CallPolicy.Verdict.ALLOW, decision.verdict)
        assertEquals(0, requests.get())
    }

    @Test fun explicitBlocklistStillWorksWhilePhoneBookIsUnavailable() {
        AppPrefs.addBlockedNumber(app, number)
        assertEquals(CallPolicy.Verdict.BLOCKLISTED, CallPolicy.verdict(app, number))
    }

    @Test fun releaseUrlMustMatchTheExactVersionAndAsset() {
        val name = "AntiSpam-Android-v0.12.4.apk"
        for (path in listOf("v0.12.3/$name", "../other/$name", "v0.12.4/../$name")) {
            val json = JSONObject().put("tag_name", "v0.12.4").put("assets", JSONArray().put(JSONObject()
                .put("name", name).put("size", 100).put("browser_download_url", UpdateChecker.DOWNLOAD_PREFIX + path)))
            assertNull(path, UpdateChecker.parseRelease(json.toString()))
        }
    }

    @Test fun cachedReleaseCannotSupplyAnArbitraryFileName() {
        val release = ReleaseInfo("0.12.4", "../outside.apk", UpdateChecker.DOWNLOAD_PREFIX + "v0.12.4/../outside.apk", 100, "a".repeat(64), "", "")
        assertNull(ReleaseInfo.fromJson(release.toJson()))
    }

    @Test fun deeplyNestedBackupIsRejectedWithoutChangingSettings() {
        AppPrefs.setOpacityPercent(app, 80)
        val text = "{\"app\":\"ua.antispam.whocalls\",\"format\":1,\"settings\":{\"opacity\":40},\"extra\":" +
            "[".repeat(10_000) + "0" + "]".repeat(10_000) + "}"
        assertSame(SettingsBackup.Result.NotABackup, SettingsBackup.import(app, text))
        assertEquals(80, AppPrefs.opacityPercent(app))
    }

    @Test fun nestedUpdateJsonIsAlsoRejectedAndQuotedBracketsAreHarmless() {
        assertNull(UpdateChecker.parseRelease("{\"extra\":" + "[".repeat(10_000) + "0" + "]".repeat(10_000) + "}"))
        assertNotNull(BoundedJson.objectOrNull("{\"text\":\"" + "[".repeat(100) + "\"}", 1_000))
        assertNull(BoundedJson.objectOrNull("{/* '\" */\"x\":" + "[".repeat(100) + "0" + "]".repeat(100) + "}", 1_000))
    }

    @Test fun invalidDownloadMetadataIsRejectedBeforeNetworkOrFileWrites() {
        val release = ReleaseInfo("0.12.4", "../outside.apk", UpdateChecker.DOWNLOAD_PREFIX + "v0.12.4/../outside.apk", 100, "a".repeat(64), "", "")
        val result = UpdateInstaller.download(app, release, opener = { fail("Must not open an invalid release"); throw java.io.IOException() })
        assertEquals(UpdateInstaller.Download.Failed.Reason.UNEXPECTED_HOST, (result as UpdateInstaller.Download.Failed).reason)
    }
}
