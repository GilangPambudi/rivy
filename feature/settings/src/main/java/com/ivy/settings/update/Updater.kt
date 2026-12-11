package com.ivy.settings.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * A GitHub Release of Rivy. Tags look like `v2026.12.12-1650`: the build
 * date, then the version code (git commit count) after the last dash.
 */
data class Release(
    val tag: String,
    val versionName: String,
    val versionCode: Long?,
    val notes: String,
    val apkUrl: String,
    val shaUrl: String?,
)

/**
 * Updates Rivy from this repository's GitHub Releases with platform APIs
 * only: HttpURLConnection, org.json, MessageDigest and PackageInstaller.
 * Every function blocks; call them off the main thread.
 */
object Updater {
    const val REPO = "GilangPambudi/rivy"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 64 * 1024

    /** The latest published release, or null when it has no APK. */
    fun latest(): Release? {
        val json = JSONObject(get("https://api.github.com/repos/$REPO/releases/latest").readText())
        val tag = json.getString("tag_name")
        val assets = json.getJSONArray("assets")
        var apk: String? = null
        var sha: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.getString("name")
            when {
                name.endsWith(".apk.sha256") -> sha = asset.getString("browser_download_url")
                name.endsWith(".apk") -> apk = asset.getString("browser_download_url")
            }
        }
        return apk?.let {
            Release(
                tag = tag,
                versionName = versionName(tag),
                versionCode = versionCode(tag),
                notes = json.optString("body").trim(),
                apkUrl = it,
                shaUrl = sha,
            )
        }
    }

    /** `v2026.12.12-1650` -> 1650. */
    fun versionCode(tag: String): Long? = tag.substringAfterLast('-', "").toLongOrNull()

    /** `v2026.12.12-1650` -> `2026.12.12 (1650)`. */
    fun versionName(tag: String): String {
        val name = tag.removePrefix("v")
        val code = versionCode(tag) ?: return name
        return "${name.substringBeforeLast('-')} ($code)"
    }

    /** True when the release's version code is higher than [currentCode]. */
    fun isNewer(release: Release, currentCode: Long): Boolean =
        (release.versionCode ?: 0L) > currentCode

    /** Downloads the APK with progress 0..100, then checks its SHA-256. */
    fun download(context: Context, release: Release, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply {
            deleteRecursively()
            mkdirs()
        }
        val file = File(dir, "update.apk")
        val conn = get(release.apkUrl)
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(BUFFER_SIZE)
                var done = 0L
                var n = input.read(buf)
                while (n >= 0) {
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                    n = input.read(buf)
                }
            }
        }
        val shaUrl = release.shaUrl
        if (shaUrl == null) {
            file.delete()
            error("the release has no .apk.sha256 file")
        }
        val expected = get(shaUrl).readText().trim().substringBefore(' ').lowercase()
        if (expected != sha256(file)) {
            file.delete()
            error("checksum mismatch")
        }
        return file
    }

    /** Hands the APK to Android; [UpdateReceiver] opens the confirm screen. */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, UpdateReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val pending = PendingIntent.getBroadcast(context, id, intent, flags)
            session.commit(pending.intentSender)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER_SIZE)
            var n = input.read(buf)
            while (n >= 0) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun get(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/vnd.github+json")
            // Release assets redirect to objects.githubusercontent.com.
            instanceFollowRedirects = true
        }

    private fun HttpURLConnection.readText(): String =
        inputStream.bufferedReader().use { it.readText() }
}
