package com.screenlingua.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.screenlingua.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class ReleaseInfo(
    val versionName: String,
    val tagName: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val expectedSha256: String?,
    val publishedAt: String
)

data class DownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes > 0L) {
            (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val percent: Int
        get() = (fraction * 100f).toInt().coerceIn(0, 100)
}

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface UpdateDownloadResult {
    data class Ready(val apkFile: File, val sha256: String) : UpdateDownloadResult
    data class Error(val message: String) : UpdateDownloadResult
}

/**
 * Pure semantic-version (`Major.Minor.Patch`) parser & comparator plus GitHub release JSON parser.
 */
object SemanticVersion {

    private val SEMVER_REGEX = Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?")
    private val SHA256_REGEX = Regex("(?i)(?:sha-?256[:=\\s]+)?([0-9a-f]{64})")

    data class ParsedVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ParsedVersion> {
        override fun compareTo(other: ParsedVersion): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            return patch.compareTo(other.patch)
        }

        override fun toString(): String = "$major.$minor.$patch"
    }

    fun parse(raw: String?): ParsedVersion? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val match = SEMVER_REGEX.find(cleaned) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: 0
        return ParsedVersion(major, minor, patch)
    }

    fun isRemoteNewer(remoteVersion: String?, currentVersion: String?): Boolean {
        val remote = parse(remoteVersion) ?: return false
        val current = parse(currentVersion) ?: return false
        return remote > current
    }

    fun extractSha256(digestField: String?, releaseBody: String?): String? {
        if (!digestField.isNullOrBlank()) {
            val cleaned = digestField.trim().removePrefix("sha256:").removePrefix("SHA256:")
            if (cleaned.length == 64 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return cleaned.lowercase()
            }
        }
        if (!releaseBody.isNullOrBlank()) {
            val match = SHA256_REGEX.find(releaseBody)
            if (match != null) {
                return match.groupValues[1].lowercase()
            }
        }
        return null
    }
}

/**
 * Lightweight, zero-dependency GitHub Releases in-app self-updater:
 * - Queries the public GitHub Releases API (`releases/latest`) with no embedded tokens.
 * - Compares Semantic Versions (`Major.Minor.Patch`).
 * - Downloads the `.apk` cleanly in the background with real-time progress reporting.
 * - Verifies APK ZIP header, size, package match, and SHA-256 digest before triggering
 *   Android's native package installer via `FileProvider` (never redirecting to a browser).
 */
class AppUpdater(private val context: Context) {

    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { mkdirs() }

    suspend fun checkForUpdate(
        repo: String = BuildConfig.GITHUB_REPO,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "ScreenLingua/$currentVersion")
            }

            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return@withContext UpdateCheckResult.UpToDate(currentVersion)
            }
            if (code !in 200..299) {
                val hint = if (code == 403) "GitHub rate limit reached. Try again later." else "Server returned HTTP $code."
                return@withContext UpdateCheckResult.Error(hint)
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val release = parseReleaseJson(body)
                ?: return@withContext UpdateCheckResult.Error("No installable APK found in latest release.")

            if (SemanticVersion.isRemoteNewer(release.versionName, currentVersion)) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(currentVersion)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(
                e.localizedMessage?.take(120) ?: "Unable to reach GitHub. Check your internet connection."
            )
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun downloadAndVerifyApk(
        release: ReleaseInfo,
        onProgress: (DownloadProgress) -> Unit
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        // Clean up any stale cached APKs before downloading the new package.
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = "ScreenLingua-${release.versionName}.apk"
        val tempFile = File(updatesDir, "$safeName.part")
        val targetFile = File(updatesDir, safeName)
        var connection: HttpURLConnection? = null

        try {
            connection = openFollowingRedirects(release.apkDownloadUrl)
            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext UpdateDownloadResult.Error("Download failed (HTTP $code).")
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            val sha256Digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReportedPct = -1

            BufferedInputStream(connection.inputStream, 32 * 1024).use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        sha256Digest.update(buffer, 0, read)
                        downloaded += read

                        val progress = DownloadProgress(downloaded, totalBytes)
                        if (progress.percent != lastReportedPct || read < buffer.size) {
                            lastReportedPct = progress.percent
                            onProgress(progress)
                        }
                    }
                    output.flush()
                }
            }

            // 1. Verify file size
            if (downloaded < MIN_VALID_APK_BYTES) {
                tempFile.delete()
                return@withContext UpdateDownloadResult.Error("Downloaded update file appears incomplete.")
            }
            if (release.apkSizeBytes > 0L && downloaded != release.apkSizeBytes) {
                tempFile.delete()
                return@withContext UpdateDownloadResult.Error("Downloaded size mismatch. Please try again.")
            }

            // 2. Verify ZIP/APK magic header ("PK\x03\x04")
            if (!hasValidApkZipHeader(tempFile)) {
                tempFile.delete()
                return@withContext UpdateDownloadResult.Error("Downloaded file is not a valid Android APK.")
            }

            // 3. Verify SHA-256 checksum when supplied by GitHub Releases
            val actualSha256 = sha256Digest.digest().joinToString("") { "%02x".format(it) }
            if (!release.expectedSha256.isNullOrBlank() &&
                !actualSha256.equals(release.expectedSha256, ignoreCase = true)
            ) {
                tempFile.delete()
                return@withContext UpdateDownloadResult.Error("Integrity check failed (SHA-256 mismatch).")
            }

            // 4. Verify Android recognizes the archive for this package ID
            val archiveInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageArchiveInfo(
                        tempFile.absolutePath,
                        android.content.pm.PackageManager.PackageInfoFlags.of(0L)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageArchiveInfo(tempFile.absolutePath, 0)
                }
            }.getOrNull()

            if (archiveInfo == null || archiveInfo.packageName != context.packageName) {
                tempFile.delete()
                return@withContext UpdateDownloadResult.Error("Update package signature or application ID did not match.")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            onProgress(DownloadProgress(downloaded, downloaded))
            UpdateDownloadResult.Ready(apkFile = targetFile, sha256 = actualSha256)
        } catch (e: Exception) {
            tempFile.delete()
            UpdateDownloadResult.Error(
                e.localizedMessage?.take(120) ?: "Failed to download update."
            )
        } finally {
            connection?.disconnect()
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun createInstallUnknownAppsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Triggers Android's native in-app APK installer directly via FileProvider content URI.
     */
    fun launchInAppInstall(apkFile: File): Boolean {
        if (!apkFile.exists()) return false
        return runCatching {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            true
        }.getOrDefault(false)
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "ScreenLingua/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 || code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) return conn
                currentUrl = location
            } else {
                return conn
            }
        }
        return (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
        }
    }

    private fun hasValidApkZipHeader(file: File): Boolean {
        return runCatching {
            file.inputStream().use { stream ->
                val header = ByteArray(4)
                val count = stream.read(header)
                count == 4 &&
                    header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val MIN_VALID_APK_BYTES = 100 * 1024L

        internal fun parseReleaseJson(rawJson: String): ReleaseInfo? {
            return runCatching {
                val root = JSONObject(rawJson)
                if (root.optBoolean("draft", false)) return null

                val tagName = root.optString("tag_name").trim()
                val parsed = SemanticVersion.parse(tagName) ?: return null
                val releaseTitle = root.optString("name").trim().ifBlank { "v$parsed" }
                val releaseNotes = root.optString("body").trim()
                val publishedAt = root.optString("published_at").trim()

                val assets = root.optJSONArray("assets") ?: return null
                var bestApk: JSONObject? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        bestApk = asset
                        break
                    }
                }
                val apkAsset = bestApk ?: return null
                val downloadUrl = apkAsset.optString("browser_download_url").trim()
                if (!downloadUrl.startsWith("https://")) return null

                val digest = SemanticVersion.extractSha256(
                    digestField = apkAsset.optString("digest", "").takeIf { it.isNotBlank() },
                    releaseBody = releaseNotes
                )

                ReleaseInfo(
                    versionName = parsed.toString(),
                    tagName = tagName,
                    releaseTitle = releaseTitle,
                    releaseNotes = releaseNotes,
                    apkDownloadUrl = downloadUrl,
                    apkFileName = apkAsset.optString("name"),
                    apkSizeBytes = apkAsset.optLong("size", 0L),
                    expectedSha256 = digest,
                    publishedAt = publishedAt
                )
            }.getOrNull()
        }
    }
}
