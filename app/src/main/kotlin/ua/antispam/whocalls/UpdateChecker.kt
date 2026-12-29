package ua.antispam.whocalls

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The newest published release: what to show and what to download. [sha256] is lowercase hex, or null if none was published. */
internal data class ReleaseInfo(
    val version: String,
    val apkName: String,
    val apkUrl: String,
    val size: Long,
    val sha256: String?,
    val notes: String,
    val publishedAt: String,
) {
    fun toJson(): String = JSONObject()
        .put("version", version).put("apkName", apkName).put("apkUrl", apkUrl).put("size", size)
        .put("sha256", sha256 ?: "").put("notes", notes).put("publishedAt", publishedAt).toString()

    companion object {
        fun fromJson(text: String): ReleaseInfo? {
            val o = BoundedJson.objectOrNull(text, 1_000_000) ?: return null
            return try {
                ReleaseInfo(
                    o.getString("version"), o.getString("apkName"), o.getString("apkUrl"), o.getLong("size"),
                    o.optString("sha256").ifEmpty { null }, o.optString("notes"), o.optString("publishedAt"),
                ).takeIf { UpdateChecker.validArtifact(it.version, it.apkName, it.apkUrl) && it.size in 1..UpdateInstaller.MAX_BYTES }
            } catch (_: JSONException) {
                null
            }
        }
    }
}

internal sealed interface UpdateOutcome {
    /** [latest] is the newest published version (equal to or older than the installed one), null if nothing is published. */
    data class UpToDate(val latest: String?) : UpdateOutcome

    data class Available(val release: ReleaseInfo) : UpdateOutcome

    data class Failure(val reason: Reason) : UpdateOutcome {
        enum class Reason { NO_CONNECTION, RATE_LIMITED, NOT_PUBLISHED, BAD_ANSWER }
    }
}

/**
 * Asks GitHub whether a newer release of the app is published in the (public) releases repository. One small request,
 * made at most once a day or when the user taps "Check"; nothing about the user or the phone is sent except an honest
 * User-Agent. The answer is only trusted if the release has the expected tag and APK name and its file lives under this
 * repository's own download address.
 */
internal object UpdateChecker {
    const val REPO = "eclectique/WhosCalling"

    /**
     * The repository by its permanent number, not its name: after a rename GitHub answers the old name with a redirect, which
     * is refused here, so versions up to 0.12.7 stopped seeing updates when the repository was renamed.
     */
    const val API_URL = "https://api.github.com/repositories/1423340157/releases/latest"
    const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

    /** The names this repository has had; its files are listed under the current one. */
    private val DOWNLOAD_PREFIXES = listOf(DOWNLOAD_PREFIX, "https://github.com/eclectique/whoscalling-releases/releases/download/")
    private const val MAX_BODY_BYTES = 1_000_000
    private const val MAX_NOTES_CHARS = 4_000

    private val TAG = Regex("""^v(\d+\.\d+\.\d+)$""")
    private val APK_NAME = Regex("""^AntiSpam-Android-v(\d+\.\d+\.\d+)\.apk$""")
    private val SHA_IN_NOTES = Regex("""SHA-256:\s*([0-9a-fA-F]{64})""")

    class Http(val code: Int, val body: String)

    internal fun validArtifact(version: String, name: String, url: String): Boolean =
        TAG.matches("v$version") && APK_NAME.matchEntire(name)?.groupValues?.get(1) == version &&
            DOWNLOAD_PREFIXES.any { url == "${it}v$version/$name" }

    /** The release described by GitHub's "latest release" answer, or null when it is not an installable release of this app. */
    fun parseRelease(json: String): ReleaseInfo? {
        val o = BoundedJson.objectOrNull(json, MAX_BODY_BYTES) ?: return null
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val version = TAG.matchEntire(o.optString("tag_name"))?.groupValues?.get(1) ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        val notes = o.optString("body").take(MAX_NOTES_CHARS)
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name")
            if (APK_NAME.matchEntire(name)?.groupValues?.get(1) != version) continue
            val url = a.optString("browser_download_url")
            if (!validArtifact(version, name, url)) continue
            val size = a.optLong("size", -1)
            if (size !in 1..UpdateInstaller.MAX_BYTES) continue
            val digest = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
            val sha = (digest ?: SHA_IN_NOTES.find(notes)?.groupValues?.get(1))?.lowercase()
            return ReleaseInfo(version, name, url, size, sha, notes, o.optString("published_at"))
        }
        return null
    }

    /** -1, 0 or 1 for "a is older than / the same as / newer than b" on numeric X.Y.Z versions. */
    fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /** Blocking; call from a background thread. [fetch] is replaceable for tests. */
    fun check(currentVersion: String, fetch: (String) -> Http = ::httpGet): UpdateOutcome {
        val answer = try {
            fetch(API_URL)
        } catch (_: IOException) {
            return UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.NO_CONNECTION)
        }
        return when (answer.code) {
            200 -> {
                val release = parseRelease(answer.body)
                    ?: return UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.BAD_ANSWER)
                if (compareVersions(release.version, currentVersion) > 0) UpdateOutcome.Available(release) else UpdateOutcome.UpToDate(release.version)
            }
            404 -> UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.NOT_PUBLISHED) // no release published yet
            403, 429 -> UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.RATE_LIMITED)
            else -> UpdateOutcome.Failure(UpdateOutcome.Failure.Reason.BAD_ANSWER)
        }
    }

    /** Unit tests set this system property, so that no test can reach the network by accident. */
    val networkBlocked: Boolean get() = System.getProperty("whocalls.noNetwork") == "true"

    private fun httpGet(url: String): Http {
        if (networkBlocked) throw IOException("network is blocked in unit tests")
        return httpGetNetwork(url)
    }

    /** The real request (also used by the opt-in live test). */
    internal fun httpGetNetwork(url: String): Http {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = false // the API answers directly; a redirect would be unexpected
            conn.setRequestProperty("User-Agent", "AntiSpamAndroid-update-check (once a day; no personal data)")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            return Http(code, stream?.use { SafeHttp.readText(it, MAX_BODY_BYTES) }.orEmpty())
        } finally {
            conn.disconnect()
        }
    }
}
