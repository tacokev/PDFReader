package com.example.pdfreader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String?)

data class UpdateState(
    val checking: Boolean = false,
    val upToDate: Boolean = false,
    val release: Release? = null,
    val progress: Float? = null,
    val file: File? = null,
    val error: String? = null,
)

/** Finds newer versions on the project's GitHub releases page and hands them to Android to install. */
object Updater {
    val state = MutableStateFlow(UpdateState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private const val DAY = 24 * 60 * 60 * 1000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)
    fun automatic(ctx: Context) = prefs(ctx).getBoolean("auto", true)
    fun setAutomatic(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("auto", on).apply()

    /** Quiet check, at most once a day. */
    fun checkInBackground(ctx: Context) {
        if (automatic(ctx) && System.currentTimeMillis() - prefs(ctx).getLong("checked", 0) > DAY) check(ctx, quiet = true)
    }

    fun check(ctx: Context, quiet: Boolean = false) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        state.value = UpdateState(checking = !quiet)
        job = scope.launch {
            try {
                val release = latest()
                prefs(app).edit().putLong("checked", System.currentTimeMillis()).apply()
                state.value = if (release != null && isNewer(release.version, BuildConfig.VERSION_NAME)) UpdateState(release = release)
                    else UpdateState(upToDate = true)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Log.w("Updater", "Check failed", e)
                state.value = UpdateState(error = if (quiet) null else explain(e))
            }
        }
    }

    private fun explain(e: Exception) = when (e) {
        is java.net.UnknownHostException, is java.net.SocketException, is java.net.SocketTimeoutException, is javax.net.ssl.SSLException ->
            "Couldn't reach GitHub. Check your connection and try again."
        else -> e.message ?: "Something went wrong."
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 20000
        setRequestProperty("User-Agent", "PDFReader")
    }

    private fun latest(): Release? {
        val c = open(BuildConfig.UPDATE_FEED)
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            when (val code = c.responseCode) {
                200 -> Unit
                404 -> return null
                403, 429 -> throw IOException("GitHub is limiting requests. Try again in an hour.")
                else -> throw IOException("GitHub answered with error $code.")
            }
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val assets = o.getJSONArray("assets")
            val apk = (0 until assets.length()).map(assets::getJSONObject).firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
            return Release(o.getString("tag_name").removePrefix("v"), o.optString("body"), apk.getString("browser_download_url"),
                apk.getLong("size"), apk.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 })
        } finally { c.disconnect() }
    }

    fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
            if (d != 0) return d > 0
        }
        return false
    }

    fun download(ctx: Context) {
        val release = state.value.release ?: return
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        state.update { it.copy(progress = 0f, error = null, file = null) }
        job = scope.launch {
            val dir = File(app.cacheDir, "updates")
            try {
                dir.deleteRecursively(); dir.mkdirs()
                val file = File(dir, "PDFReader-update.apk")
                val digest = MessageDigest.getInstance("SHA-256")
                val c = open(release.url)
                try {
                    if (c.responseCode != 200) throw IOException("The download answered with error ${c.responseCode}.")
                    c.inputStream.use { input -> file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var total = 0L; var shown = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); digest.update(buf, 0, n); total += n
                            if (total - shown > 250_000) { shown = total; state.update { it.copy(progress = (total.toFloat() / release.size).coerceIn(0f, 1f)) } }
                        }
                    } }
                } finally { c.disconnect() }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                if (file.length() != release.size || (release.sha256 != null && sha != release.sha256)) throw IOException("The update arrived damaged. Try again.")
                verify(app, file)
                state.update { it.copy(progress = null, file = file) }
            } catch (e: CancellationException) {
                dir.deleteRecursively(); state.update { it.copy(progress = null) }; throw e
            } catch (e: Exception) {
                Log.w("Updater", "Download failed", e)
                dir.deleteRecursively()
                state.update { it.copy(progress = null, error = explain(e)) }
            }
        }
    }

    fun cancel() { job?.cancel() }

    /** Android makes these checks too, but only reports a vague "App not installed". */
    private fun verify(ctx: Context, file: File) {
        val pm = ctx.packageManager
        val flag = PackageManager.GET_SIGNING_CERTIFICATES
        val update = pm.getPackageArchiveInfo(file.path, flag) ?: throw IOException("The update isn't a valid app file.")
        val mine = pm.getPackageInfo(ctx.packageName, flag)
        if (update.packageName != mine.packageName) throw IOException("The update is for a different app.")
        fun keys(p: android.content.pm.PackageInfo) = p.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()
        if (keys(update) != keys(mine)) throw IOException("This copy is a development build, so it can't be updated in place. Install the release from GitHub instead.")
    }

    fun install(ctx: Context) {
        val file = state.value.file ?: return
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) { state.update { it.copy(error = "This phone has no app installer.") } }
    }
}
