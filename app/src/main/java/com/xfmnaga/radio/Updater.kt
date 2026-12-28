package com.xfmnaga.radio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update against the latest GitHub Release.
 *
 * The latest release tag is read from the GitHub API. When it is newer than the installed
 * versionName, the release's APK asset is downloaded and its versionCode is checked before the
 * app offers the install.
 *
 * Android always shows its own installer confirmation for a self-update of a sideloaded app; the
 * prompt this class backs only decides when to hand the file over.
 */
object Updater {

    private const val RELEASE_API =
        "https://api.github.com/repos/impnlee/xfmnaga-android-app/releases/latest"
    private const val APK_NAME = "android-latest.apk"
    private const val USER_AGENT = "XFM-Naga-Android"

    data class Update(
        val versionName: String,
        val versionCode: Long,
        val apk: File,
    )

    private data class Release(val version: String, val downloadUrl: String)

    /** The latest published build when it is newer than the installed one, otherwise null. */
    suspend fun check(context: Context): Update? =
        withContext(Dispatchers.IO) { runCatching { fetchUpdate(context) }.getOrNull() }

    private fun fetchUpdate(context: Context): Update? {
        val release = fetchRelease() ?: return null
        if (compareVersions(release.version, installedVersionName(context)) <= 0) return null

        val apk = File(context.cacheDir, APK_NAME)
        val cached = cachedApk(context, apk)
        if (cached?.versionName.orEmpty() != release.version) {
            downloadAsset(release.downloadUrl, apk)
        }

        val archive = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0) ?: return null
        // Never install something that is not this app.
        if (archive.packageName != context.packageName) return null

        val publishedCode = versionCodeOf(archive)
        if (publishedCode <= installedVersionCode(context)) return null
        return Update(
            versionName = archive.versionName.orEmpty(),
            versionCode = publishedCode,
            apk = apk,
        )
    }

    /** Reads the latest release tag and the download link of its APK asset. */
    private fun fetchRelease(): Release? {
        val connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val version = json.optString("tag_name").trim().removePrefix("v").trim()
            val assets = json.optJSONArray("assets") ?: return null
            val asset = (0 until assets.length())
                .mapNotNull { assets.optJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
                ?: return null
            val downloadUrl = asset.optString("browser_download_url").trim()
            if (version.isEmpty() || downloadUrl.isEmpty()) return null
            return Release(version, downloadUrl)
        } finally {
            connection.disconnect()
        }
    }

    /** Streams the asset to a temp file first, so an interrupted download never replaces a good APK. */
    private fun downloadAsset(url: String, target: File) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                error("APK download failed: HTTP ${connection.responseCode}")
            }
            val temp = File(target.parentFile, "$APK_NAME.part")
            connection.inputStream.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            if (target.exists() && !target.delete()) return
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } finally {
            connection.disconnect()
        }
    }

    /** The cached APK when it belongs to this app, so a dismissed prompt keeps offering it. */
    private fun cachedApk(context: Context, apk: File) =
        if (apk.isFile) {
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                ?.takeIf { it.packageName == context.packageName }
        } else {
            null
        }

    /** Compares dotted version strings numerically, so 1.2.0 is newer than 1.1.9. */
    private fun compareVersions(a: String, b: String): Int {
        val left = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val right = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(left.size, right.size)) {
            val diff = left.getOrElse(i) { 0 }.compareTo(right.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    private fun installedVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private fun installedVersionCode(context: Context): Long =
        versionCodeOf(context.packageManager.getPackageInfo(context.packageName, 0))

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    /** False when the user has not allowed this app to install packages yet. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Hands the downloaded APK to the system installer. */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Opens the "install unknown apps" screen for this app, the prerequisite of an update. */
    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
