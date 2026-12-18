package com.example.carwithin

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal object AndroidUpdates {
    const val REPO = "https://github.com/LuoJuly/Carwithin_NIU"
    private const val API = "https://api.github.com/repos/LuoJuly/Carwithin_NIU/releases"
    private const val MANIFEST = "update.json"
    private const val PREFS = "android_updates_niu"
    private const val DAY = 24 * 60 * 60 * 1000L
    private val androidTag = Regex("android-v[0-9]+(?:\\.[0-9]+){1,2}(?:-niu\\.[0-9]+)?")
    private val safeVersion = Regex("[0-9]+(?:\\.[0-9]+){1,2}")
    private val safeApk = Regex("[a-zA-Z0-9._-]+\\.apk")
    private val digest = Regex("[a-fA-F0-9]{64}")

    internal fun isAndroidTag(tag: String) = androidTag.matches(tag)

    internal fun androidVersion(tag: String): String? =
        if (isAndroidTag(tag)) tag.removePrefix("android-v").substringBefore("-niu.") else null

    data class Release(
        val tag: String, val name: String, val notes: String, val published: String,
        val apkSize: Long?, val hasManifest: Boolean,
    ) {
        val url get() = "$REPO/releases/tag/$tag"
    }

    data class Update(
        val release: Release,
        val version: String,
        val build: Int,
        val minSdk: Int,
        val notes: String,
        val download: String,
        val size: Long,
        val sha256: String,
    )

    /// A published Android release plus its strict manifest, when the release has one.
    data class Check(val release: Release, val update: Update?)

    private data class Candidate(val release: Release, val assets: JSONArray, val published: String)

    internal fun due(now: Long, previous: Long, failed: Boolean, snoozedUntil: Long): Boolean {
        val interval = if (failed) 15 * 60_000L else DAY
        return now >= snoozedUntil && (previous == 0L || now < previous || now - previous >= interval)
    }

    fun isDue(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getLong("last_check", 0)
        val now = System.currentTimeMillis()
        return due(now, previous, prefs.getBoolean("last_failed", false), prefs.getLong("snoozed_until", 0))
    }

    fun markChecked(context: Context, failed: Boolean = false) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("last_failed", failed).putLong("last_check", System.currentTimeMillis())
            .apply()
    }

    fun isIgnored(context: Context, build: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("ignored_build", -1) == build

    fun ignore(context: Context, build: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("ignored_build", build).apply()

    fun snooze(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("snoozed_until", System.currentTimeMillis() + DAY).apply()

    suspend fun history(): List<Release> = withContext(Dispatchers.IO) {
        candidates().map { it.release }
    }

    suspend fun details(release: Release): Update = withContext(Dispatchers.IO) {
        val entry = JSONObject(read("$API/tags/${release.tag}", 1024 * 1024))
        val candidate = checkNotNull(candidate(entry)) { "此版本没有可校验的 Android 安装包" }
        check(candidate.release.tag == release.tag) { "发布标签不一致" }
        metadata(candidate)
    }

    suspend fun inspect(): Check? = withContext(Dispatchers.IO) {
        inspectWith(::read)
    }

    // Android releases use monotonically increasing version tags. Never hide a failed
    // latest manifest behind a successful check of an older release.
    internal fun inspectWith(fetch: (String, Int) -> String): Check? {
        val newest = candidates(fetch).maxWithOrNull(
            compareBy<Candidate> { part(it, 0) }.thenBy { part(it, 1) }.thenBy { part(it, 2) }
                .thenBy { niuSuffix(it) }.thenBy { it.published }
        ) ?: return null
        // A present manifest must validate; only a genuinely absent manifest falls back to GitHub.
        return Check(newest.release, if (newest.release.hasManifest) metadata(newest, fetch) else null)
    }

    private fun part(candidate: Candidate, index: Int): Int =
        androidVersion(candidate.release.tag)?.split('.')?.getOrNull(index)?.toIntOrNull() ?: 0

    /** Fork builds share a numeric base, so compare {@code -niu.N} numerically instead of lexically. */
    private fun niuSuffix(candidate: Candidate): Int =
        candidate.release.tag.substringAfter("-niu.", "0").toIntOrNull() ?: 0

    private fun candidates(fetch: (String, Int) -> String = ::read): List<Candidate> {
        val result = mutableListOf<Candidate>()
        for (page in 1..5) {
            val values = JSONArray(fetch("$API?per_page=30&page=$page", 4 * 1024 * 1024))
            for (index in 0 until values.length()) {
                candidate(values.getJSONObject(index))?.let(result::add)
            }
            if (values.length() < 30) break
        }
        return result.sortedByDescending { it.published }
    }

    private fun candidate(entry: JSONObject): Candidate? {
        val tag = entry.optString("tag_name")
        if (entry.optBoolean("draft") || entry.optBoolean("prerelease") || !isAndroidTag(tag)) return null
        val published = entry.optString("published_at").takeUnless { it.isBlank() || it == "null" } ?: return null
        val assets = entry.optJSONArray("assets") ?: JSONArray()
        val title = entry.optString("name").takeUnless { it.isBlank() || it == "null" } ?: tag
        val notes = entry.optString("body").takeUnless { it == "null" }.orEmpty()
        val hasManifest = (0 until assets.length()).any { assets.getJSONObject(it).optString("name") == MANIFEST }
        return Candidate(Release(tag, title, notes, published, null, hasManifest), assets, published)
    }

    private fun metadata(candidate: Candidate, fetch: (String, Int) -> String = ::read): Update {
        val tag = candidate.release.tag
        val manifest = checkNotNull(candidate.assets.asset(MANIFEST))
        val manifestUrl = "$REPO/releases/download/$tag/$MANIFEST"
        check(manifest.getString("browser_download_url") == manifestUrl && manifest.getLong("size") in 1..131_072) {
            "Android 更新清单地址或大小无效"
        }
        val json = JSONObject(fetch(manifestUrl, 131_072))
        val version = json.getString("versionName")
        val build = json.getInt("versionCode")
        val minSdk = json.optInt("minSdk", 26)
        val apk = json.getString("apkName")
        val sha256 = json.getString("sha256")
        val declaredTag = json.optString("releaseTag")
        val tagVersion = androidVersion(tag)
        check(safeVersion.matches(version) && tagVersion == version &&
            (declaredTag.isEmpty() || declaredTag == tag) &&
            build > 0 && minSdk >= 26 && safeApk.matches(apk) && digest.matches(sha256)
        ) { "Android 更新清单内容无效" }
        val download = "$REPO/releases/download/$tag/$apk"
        val asset = checkNotNull(candidate.assets.asset(apk)) { "发布中缺少 APK 附件" }
        val assetDigest = asset.optString("digest")
        val size = asset.getLong("size")
        check(asset.getString("browser_download_url") == download && size > 0 && (!json.has("size") || json.getLong("size") == size) &&
            (assetDigest.isBlank() || assetDigest == "null" || assetDigest.equals("sha256:$sha256", true))
        ) { "APK 附件与更新清单不一致" }
        return Update(candidate.release, version, build, minSdk, json.optString("notes"), download, size, sha256)
    }

    private fun JSONArray.asset(name: String): JSONObject? =
        (0 until length()).map { getJSONObject(it) }.singleOrNull { it.optString("name") == name }

    private fun read(address: String, limit: Int): String {
        val connection = URL(address).openConnection() as HttpsURLConnection
        connection.connectTimeout = 7000
        connection.readTimeout = 7000
        connection.setRequestProperty("User-Agent", "CarWithin-Android/" + BuildConfig.VERSION_NAME)
        try {
            check(connection.responseCode == 200) { "GitHub 返回 HTTP " + connection.responseCode }
            val bytes = connection.inputStream.use { stream ->
                val result = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    check(result.size() + read <= limit) { "GitHub 响应超出大小限制" }
                    result.write(buffer, 0, read)
                }
                result.toByteArray()
            }
            return bytes.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }
}
