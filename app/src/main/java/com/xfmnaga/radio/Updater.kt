package com.xfmnaga.radio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update against the permanent download link.
 *
 * There is no release API to query: the site always publishes the newest signed build as
 * android-latest.apk, so the app fetches that file, reads its versionCode out of the archive and
 * compares it with the installed one. The request is conditional (ETag / Last-Modified), so a check
 * where nothing changed costs one 304 instead of the whole APK.
 *
 * Android always shows its own installer confirmation for a self-update of a sideloaded app; the
 * prompt this class backs only decides when to hand the file over.
 */
object Updater {

    const val DOWNLOAD_URL = "https://xfmnaga.impnlee.com/android-latest.apk"

    private const val PREFS = "updater"
    private const val KEY_ETAG = "etag"
    private const val KEY_LAST_MODIFIED = "last_modified"
    private const val APK_NAME = "android-latest.apk"

    data class Update(
        val versionName: String,
        val versionCode: Long,
        val apk: File,
    )

    /** The published build when it is newer than the installed one, otherwise null. */
    suspend fun check(context: Context): Update? =
        withContext(Dispatchers.IO) { runCatching { fetchUpdate(context) }.getOrNull() }

    private fun fetchUpdate(context: Context): Update? {
        val apk = File(context.cacheDir, APK_NAME)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val connection = (URL(DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("Cache-Control", "no-cache")
            prefs.getString(KEY_ETAG, null)?.let { setRequestProperty("If-None-Match", it) }
            prefs.getString(KEY_LAST_MODIFIED, null)?.let { setRequestProperty("If-Modified-Since", it) }
        }

        try {
            when (connection.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    // Unchanged since the last check. The copy already on disk is still the newest
                    // build, so keep offering it instead of going quiet after one dismissed prompt.
                    if (!apk.isFile) return null
                }

                HttpURLConnection.HTTP_OK -> {
                    download(connection, apk)
                    connection.getHeaderField("ETag")?.let {
                        prefs.edit().putString(KEY_ETAG, it).apply()
                    }
                    connection.getHeaderField("Last-Modified")?.let {
                        prefs.edit().putString(KEY_LAST_MODIFIED, it).apply()
                    }
                }

                // 404 until the first upload, or a transient server problem: nothing to offer.
                else -> return null
            }
        } finally {
            connection.disconnect()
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

    /** Streams the body to a temp file first, so an interrupted download never replaces a good APK. */
    private fun download(connection: HttpURLConnection, target: File) {
        val temp = File(target.parentFile, "$APK_NAME.part")
        connection.inputStream.use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        if (target.exists() && !target.delete()) return
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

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
