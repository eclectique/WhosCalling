package ua.antispam.whocalls

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Downloads a published release, checks it thoroughly and hands it to Android's own installer. Nothing is ever installed
 * silently: the system asks the user to confirm, and Android itself refuses a package signed with a different key.
 * Before the installer sees the file we check that it is the file that was published (SHA-256, exact size) and that it is
 * this app, newer, the announced version and signed with the same certificate as the installed app.
 */
internal object UpdateInstaller {
    const val MAX_BYTES = 50L * 1024 * 1024
    const val RESULT_ACTION = "ua.antispam.whocalls.action.UPDATE_INSTALL_RESULT"
    private const val DIR = "updates"
    private var preparedRoot: File? = null

    /** Each attempt owns its APK until it has been copied into Android's installer. */
    @Synchronized
    private fun newDownloadFile(context: Context, name: String): File {
        val root = File(context.cacheDir, DIR)
        if (preparedRoot != root) {
            // No download in this process owns files left by an earlier process or app version.
            root.listFiles()?.forEach { it.deleteRecursively() }
            preparedRoot = root
        }
        Files.createDirectories(root.toPath())
        return Files.createTempDirectory(root.toPath(), "download-").resolve(name).toFile()
    }

    private fun discard(file: File) {
        file.delete()
        file.parentFile?.delete() // Each attempt has its own directory.
    }

    /** A download in progress: the bytes, their announced length and the host they really came from (after redirects). */
    class Source(val input: InputStream, val length: Long, val host: String, private val connection: HttpURLConnection?) : Closeable {
        override fun close() {
            try { input.close() } finally { connection?.disconnect() }
        }
    }

    sealed interface Download {
        class Ok(val file: File, val sha256: String) : Download, Closeable {
            override fun close() = discard(file)
        }
        class Failed(val reason: Reason) : Download {
            enum class Reason { NO_CONNECTION, BAD_FILE, TOO_BIG, UNEXPECTED_HOST }
        }
    }

    enum class Problem { NO_HASH, HASH_MISMATCH, NOT_AN_APK, WRONG_PACKAGE, NOT_NEWER, WRONG_VERSION, WRONG_SIGNER }

    /** Where the file may come from: GitHub itself or the host GitHub serves release files from. */
    fun hostAllowed(host: String): Boolean = host == "github.com" || host == "githubusercontent.com" || host.endsWith(".githubusercontent.com")

    fun open(url: String): Source {
        if (UpdateChecker.networkBlocked) throw IOException("network is blocked in unit tests")
        val conn = SafeHttp.open(url, ::hostAllowed, 10_000, 20_000,
            mapOf("User-Agent" to "AntiSpamAndroid-update-download"))
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            return Source(conn.inputStream, conn.contentLengthLong, conn.url.host, conn)
        } catch (e: IOException) {
            conn.disconnect()
            throw e
        }
    }

    /** Blocking; call from a background thread. [opener] is replaceable for tests. */
    fun download(context: Context, release: ReleaseInfo, onProgress: (Long, Long) -> Unit = { _, _ -> }, opener: (String) -> Source = ::open): Download {
        if (release.size <= 0 || release.size > MAX_BYTES) return Download.Failed(Download.Failed.Reason.TOO_BIG)
        if (!UpdateChecker.validArtifact(release.version, release.apkName, release.apkUrl)) return Download.Failed(Download.Failed.Reason.UNEXPECTED_HOST)
        val file = try { newDownloadFile(context, release.apkName) } catch (_: IOException) {
            return Download.Failed(Download.Failed.Reason.BAD_FILE)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var complete = false
        try {
            val started = System.nanoTime()
            opener(release.apkUrl).use { source ->
                if (!hostAllowed(source.host)) return Download.Failed(Download.Failed.Reason.UNEXPECTED_HOST)
                var total = 0L
                file.outputStream().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted || System.nanoTime() - started >= 300_000_000_000L)
                            throw IOException("Download cancelled or timed out")
                        val n = source.input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > release.size) return Download.Failed(Download.Failed.Reason.BAD_FILE)
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        onProgress(total, release.size)
                    }
                }
                if (total != release.size) return Download.Failed(Download.Failed.Reason.BAD_FILE)
            }
            val result = Download.Ok(file, digest.digest().joinToString("") { "%02x".format(it) })
            complete = true
            return result
        } catch (_: SafeHttp.UntrustedUrl) {
            return Download.Failed(Download.Failed.Reason.UNEXPECTED_HOST)
        } catch (_: IOException) {
            return Download.Failed(Download.Failed.Reason.NO_CONNECTION)
        } finally {
            if (!complete) discard(file)
        }
    }

    /** SHA-256 hex of a certificate (or any bytes). */
    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The pure part of the check, on facts read from the archive and from the installed app. Null = all good. */
    fun checkFacts(
        release: ReleaseInfo,
        downloadedSha256: String,
        archivePackage: String?,
        archiveVersionCode: Long,
        archiveVersionName: String?,
        archiveSigners: Set<String>,
        ownPackage: String,
        ownVersionCode: Long,
        ownSigners: Set<String>,
    ): Problem? = when {
        release.sha256 == null -> Problem.NO_HASH // nothing to compare the file with: refuse
        !release.sha256.equals(downloadedSha256, ignoreCase = true) -> Problem.HASH_MISMATCH
        archivePackage == null -> Problem.NOT_AN_APK
        archivePackage != ownPackage -> Problem.WRONG_PACKAGE
        archiveVersionCode <= ownVersionCode -> Problem.NOT_NEWER
        archiveVersionName != release.version -> Problem.WRONG_VERSION
        archiveSigners.isEmpty() || ownSigners.isEmpty() || archiveSigners != ownSigners -> Problem.WRONG_SIGNER
        else -> null
    }

    /**
     * Flags for reading a downloaded archive. Android 9 and 10 collect an archive's certificates only when the old
     * GET_SIGNATURES flag is set; with GET_SIGNING_CERTIFICATES alone their signingInfo stays empty and every update
     * failed as WRONG_SIGNER (seen on a Galaxy S9, Android 10). Android 11+ reads them with the new flag alone.
     */
    @Suppress("DEPRECATION")
    internal fun archiveFlags(sdk: Int): Int =
        if (sdk < Build.VERSION_CODES.R) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        else PackageManager.GET_SIGNING_CERTIFICATES

    private fun signers(info: PackageInfo?): Set<String> =
        info?.signingInfo?.apkContentsSigners?.map { sha256Hex(it.toByteArray()) }?.toSet().orEmpty()

    /** Reads the downloaded archive and the installed app and runs [checkFacts]. Null = the file may be installed. */
    fun verify(context: Context, file: File, downloadedSha256: String, release: ReleaseInfo): Problem? {
        val pm = context.packageManager
        val archive = try {
            pm.getPackageArchiveInfo(file.path, archiveFlags(Build.VERSION.SDK_INT))
        } catch (_: Exception) {
            null
        }
        val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return checkFacts(
            release, downloadedSha256, archive?.packageName, archive?.longVersionCode ?: 0, archive?.versionName, signers(archive),
            context.packageName, own.longVersionCode, signers(own),
        )
    }

    /** May this app ask Android to install packages? (The user switches "Install unknown apps" on for it once.) */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Streams the checked file into an installer session; Android then asks the user to confirm (see [UpdateInstallReceiver]). */
    fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val result = Intent(context, UpdateInstallReceiver::class.java).setAction(RESULT_ACTION).setPackage(context.packageName)
                // Mutable: the installer adds the status and the confirmation screen to this intent.
                val pending = PendingIntent.getBroadcast(context, id, result, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
        } catch (failure: Exception) {
            try { installer.abandonSession(id) } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
}
