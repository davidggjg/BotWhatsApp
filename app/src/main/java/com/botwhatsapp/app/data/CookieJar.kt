package com.botwhatsapp.app.data

import android.content.Context
import android.net.Uri
import com.botwhatsapp.app.core.LogStore
import java.io.File

/**
 * Login cookies for the sites we download from, one Netscape-format file per
 * site.
 *
 * Instagram serves almost nothing to a signed-out visitor any more, and
 * YouTube asks the same of anyone it does not recognise ("confirm you're not a
 * bot"). A cookies file is the supported way through both. It is the user's own
 * session, exported from their own browser, so it stays on the phone: it is
 * never uploaded, never logged, and never leaves the device except as a header
 * to the site it belongs to.
 *
 * A cookies file is as good as a password. Deleting it here is enough to cut
 * the bot off from the account.
 */
class CookieJar(context: Context) {

    private val root = File(context.filesDir, "cookies").apply { mkdirs() }

    enum class Site(val id: String, val label: String, val hosts: List<String>) {
        YOUTUBE("youtube", "YouTube", listOf("youtube.com", "youtu.be", "youtube-nocookie.com")),
        INSTAGRAM("instagram", "Instagram", listOf("instagram.com", "instagr.am", "cdninstagram.com")),
        TIKTOK("tiktok", "TikTok", listOf("tiktok.com")),
        FACEBOOK("facebook", "Facebook", listOf("facebook.com", "fb.watch", "fb.com")),
        TWITTER("twitter", "X / Twitter", listOf("twitter.com", "x.com")),
        ;

        companion object {
            /** The site a link belongs to, or null if we hold nothing for it. */
            fun forUrl(url: String): Site? {
                val host = runCatching { Uri.parse(url).host }.getOrNull()
                    ?.lowercase()
                    ?.removePrefix("www.")
                    ?: return null
                return Site.entries.firstOrNull { site ->
                    site.hosts.any { host == it || host.endsWith(".$it") }
                }
            }

            fun byId(id: String): Site? = Site.entries.firstOrNull { it.id == id }

            /** Matches a site by a word the user typed, e.g. "יוטיוב" or "instagram". */
            fun byName(text: String): Site? {
                val t = text.trim().lowercase()
                if (t.isEmpty()) return null
                return Site.entries.firstOrNull { site ->
                    site.id.startsWith(t) ||
                        site.label.lowercase().startsWith(t) ||
                        site.hosts.any { it.startsWith(t) } ||
                        HEBREW[site]?.any { it == t } == true
                }
            }

            private val HEBREW = mapOf(
                YOUTUBE to listOf("יוטיוב", "יוטוב"),
                INSTAGRAM to listOf("אינסטגרם", "אינסטה"),
                TIKTOK to listOf("טיקטוק", "טיק טוק"),
                FACEBOOK to listOf("פייסבוק", "פייס"),
                TWITTER to listOf("טוויטר", "איקס"),
            )
        }
    }

    private fun fileFor(site: Site) = File(root, "${site.id}.txt")

    fun has(site: Site): Boolean = fileFor(site).let { it.isFile && it.length() > 0 }

    /** The cookies file to hand yt-dlp for this link, or null if there is none. */
    fun forUrl(url: String): File? = Site.forUrl(url)?.let { site ->
        fileFor(site).takeIf { it.isFile && it.length() > 0 }
    }

    fun clear(site: Site): Boolean = fileFor(site).delete()

    /** When the stored file was last replaced, or 0 if there is none. */
    fun savedAt(site: Site): Long = fileFor(site).let { if (it.isFile) it.lastModified() else 0L }

    /**
     * Stores a cookies file, after checking it really is one. A file picked by
     * mistake — a photo, an HTML page a browser saved instead of the export —
     * would otherwise fail much later as an unexplained download error.
     */
    fun save(site: Site, bytes: ByteArray): kotlin.Result<Int> {
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull()
            ?: return kotlin.Result.failure(IllegalArgumentException("הקובץ אינו טקסט"))
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        // Netscape format: domain, flag, path, secure, expiry, name, value.
        val cookies = lines.count { it.split('\t').size >= 7 }
        if (cookies == 0) {
            return kotlin.Result.failure(
                IllegalArgumentException(
                    "זה לא נראה כמו קובץ עוגיות בפורמט Netscape (cookies.txt)",
                ),
            )
        }
        return runCatching {
            fileFor(site).writeText(text)
            LogStore.info("cookies saved for ${site.label} ($cookies entries)")
            cookies
        }
    }

    fun save(site: Site, context: Context, uri: Uri): kotlin.Result<Int> = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("לא ניתן לקרוא את הקובץ")
    }.mapCatching { bytes -> save(site, bytes).getOrThrow() }
}
