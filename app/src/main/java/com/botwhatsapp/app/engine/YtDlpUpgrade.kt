package com.botwhatsapp.app.engine

import android.content.Context
import com.botwhatsapp.app.core.LogStore
import com.chaquo.python.Python
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Keeps yt-dlp current.
 *
 * The AAR bundles whatever yt-dlp was released when it was built, and
 * `YtDlp.updateYtDlp` is a stub that always reports "In-app yt-dlp update not
 * supported". Since yt-dlp is pure Python, the real fix is to fetch its wheel
 * from PyPI, unpack it into app storage, and put that directory at the front of
 * the interpreter's import path, so it shadows the bundled copy.
 *
 * The path has to be in place before anything imports yt_dlp, so [activate] is
 * called right after the interpreter starts and before the first download.
 */
class YtDlpUpgrade(private val context: Context) {

    private val http = OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.MINUTES)
        .build()

    private val root: File get() = File(context.filesDir, "ytdlp").apply { mkdirs() }
    private val packageDir: File get() = File(root, "pkg")
    private val versionFile: File get() = File(root, "version.txt")

    /** The yt-dlp version currently unpacked, or null if none. */
    fun installedVersion(): String? =
        versionFile.takeIf { it.isFile }?.readText()?.trim()?.ifBlank { null }
            ?.takeIf { packageDir.resolve("yt_dlp").isDirectory }

    /**
     * Downloads the newest yt-dlp wheel if a newer one exists. Returns a short
     * human-readable outcome. Never throws: a failure here must not stop a
     * download that the bundled copy could still handle.
     */
    fun fetchLatest(): String = runCatching {
        val (latest, wheelUrl) = latestRelease()
        if (installedVersion() == latest) return "yt-dlp $latest — כבר מעודכן"

        LogStore.info("yt-dlp: downloading $latest from PyPI")
        val staging = File(root, "pkg.new")
        staging.deleteRecursively()
        staging.mkdirs()

        http.newCall(Request.Builder().url(wheelUrl).build()).execute().use { response ->
            if (!response.isSuccessful) error("PyPI returned HTTP ${response.code}")
            val body = response.body ?: error("empty response")
            unzipInto(body.byteStream(), staging)
        }

        if (!File(staging, "yt_dlp").isDirectory) {
            staging.deleteRecursively()
            error("the wheel did not contain yt_dlp")
        }

        packageDir.deleteRecursively()
        if (!staging.renameTo(packageDir)) {
            staging.deleteRecursively()
            error("could not install the downloaded copy")
        }
        versionFile.writeText(latest)
        LogStore.info("yt-dlp: $latest installed — active after the engine restarts")
        "yt-dlp עודכן ל-$latest"
    }.getOrElse {
        LogStore.warn("yt-dlp: update failed — ${it.message}")
        "העדכון נכשל (${it.message}) — ממשיך עם הגרסה המובנית"
    }

    /**
     * Puts the downloaded copy ahead of the bundled one on the import path.
     * Must run before anything imports yt_dlp, and is harmless afterwards.
     */
    fun activate() {
        val dir = packageDir
        if (!dir.resolve("yt_dlp").isDirectory) return
        runCatching {
            val sys = Python.getInstance().getModule("sys")
            val path = sys.get("path") ?: return
            val entries = path.asList().map { it.toString() }
            if (entries.firstOrNull() != dir.absolutePath) {
                path.callAttr("insert", 0, dir.absolutePath)
            }
        }.onFailure { LogStore.warn("yt-dlp: could not add the updated copy to the import path — ${it.message}") }
    }

    /** Reports the yt-dlp version the interpreter actually loaded. */
    fun activeVersion(): String = runCatching {
        Python.getInstance().getModule("yt_dlp.version").get("__version__").toString()
    }.getOrDefault("unknown")

    private fun latestRelease(): Pair<String, String> {
        val request = Request.Builder().url("https://pypi.org/pypi/yt-dlp/json").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("PyPI returned HTTP ${response.code}")
            val json = JSONObject(response.body?.string().orEmpty())
            val version = json.getJSONObject("info").getString("version")
            val urls = json.getJSONArray("urls")
            for (i in 0 until urls.length()) {
                val entry = urls.getJSONObject(i)
                if (entry.optString("filename").endsWith("py3-none-any.whl")) {
                    return version to entry.getString("url")
                }
            }
            error("no universal wheel published for $version")
        }
    }

    private fun unzipInto(stream: java.io.InputStream, target: File) {
        val targetPath = target.canonicalFile
        ZipInputStream(stream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(target, entry.name).canonicalFile
                // Refuse archive entries that would escape the target directory.
                if (!out.path.startsWith(targetPath.path + File.separator)) {
                    error("unsafe entry in wheel: ${entry.name}")
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
                zip.closeEntry()
            }
        }
    }
}
