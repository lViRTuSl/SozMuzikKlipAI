package com.virtus.sozklip.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** GitHub'da yayınlanmış bir sürüm; sha256 boşsa GitHub özeti vermemiştir. */
data class Release(val version: String, val apkUrl: String, val sha256: String = "")

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Downloading(val version: String, val percent: Int) : UpdateState
    data class Ready(val version: String, val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Yeni sürümü GitHub sürümlerinden bulur, arka planda indirir; kurulumu Android'in kendi ekranı yapar.
 * İnternet yoksa ya da GitHub cevap vermezse açılıştaki denetim sessizce biter.
 */
class Updater(private val ctx: Context, private val http: OkHttpClient) {
    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    val current: String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()

    private val dir = File(ctx.cacheDir, "guncelleme")
    private val prefs = ctx.getSharedPreferences("guncelleme", Context.MODE_PRIVATE)
    private val running = AtomicBoolean(false)
    private var lastOk = 0L

    /** manual=false: uygulama öne gelince çağrılır, en çok 6 saatte bir bakar ve hatayı göstermez. */
    suspend fun check(manual: Boolean = false) {
        (state as? UpdateState.Ready)?.let { if (it.file.exists() && !manual) return }
        if (!manual && lastOk != 0L && SystemClock.elapsedRealtime() - lastOk < 6 * 3600_000L) return
        if (!running.compareAndSet(false, true)) return
        try {
            if (manual) state = UpdateState.Checking
            val rel = withContext(Dispatchers.IO) { latest() }
            if (rel == null || !isNewer(rel.version, current)) {
                withContext(Dispatchers.IO) { dir.deleteRecursively() }
                state = if (manual) UpdateState.UpToDate else UpdateState.Idle
            } else state = UpdateState.Ready(rel.version, withContext(Dispatchers.IO) { fetch(rel) })
            lastOk = SystemClock.elapsedRealtime()
        } catch (e: CancellationException) {
            state = UpdateState.Idle; throw e
        } catch (e: Exception) {
            state = if (manual) UpdateState.Failed(e.message ?: "bağlantı kurulamadı") else UpdateState.Idle
        } finally { running.set(false) }
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).header("User-Agent", "SozMuzikKlipAI-Android").build()).execute()

    private fun latest(): Release? {
        val api = runCatching { get("https://api.github.com/repos/$REPO/releases/latest").use { r -> if (r.isSuccessful) r.body?.string() else null } }.getOrNull()
        if (api != null) return parse(api)
        // API, operatörlerin ortak IP'lerinde sınıra takılabilir: sürüm sayfasının yönlendirmesinden öğren.
        return get("https://github.com/$REPO/releases/latest").use { r ->
            if (!r.isSuccessful) throw IOException("sürüm bilgisi alınamadı (${r.code})")
            fromPage(r.request.url.toString())
        }
    }

    private fun fetch(rel: Release): File {
        dir.mkdirs()
        val out = File(dir, "SozMuzikKlipAI-${rel.version}.apk")
        dir.listFiles()?.forEach { if (it != out) it.delete() }
        if (out.exists() && usable(out)) return out
        state = UpdateState.Downloading(rel.version, 0)
        val part = File(dir, "indiriliyor.apk")
        val md = MessageDigest.getInstance("SHA-256")
        get(rel.apkUrl).use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) throw IOException("yeni sürüm indirilemedi (${r.code})")
            val total = body.contentLength()
            var read = 0L
            part.outputStream().use { o ->
                val input = body.byteStream(); val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    o.write(buf, 0, n); md.update(buf, 0, n); read += n
                    val pct = if (total > 0) (read * 100 / total).toInt() else 0
                    if (pct != (state as? UpdateState.Downloading)?.percent) state = UpdateState.Downloading(rel.version, pct)
                }
            }
        }
        val sum = md.digest().joinToString("") { "%02x".format(it) }
        if ((rel.sha256.isNotEmpty() && rel.sha256 != sum) || !usable(part) || !part.renameTo(out)) {
            part.delete(); throw IOException("indirilen dosya bozuk, yeniden dene")
        }
        return out
    }

    /** Dosya bu uygulamanın, kurulu olandan yeni bir APK'sı mı? İmzayı kurulumda Android denetler. */
    private fun usable(f: File): Boolean {
        val i = ctx.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false
        return i.packageName == ctx.packageName && isNewer(i.versionName.orEmpty(), current)
    }

    fun canInstall() = ctx.packageManager.canRequestPackageInstalls()

    fun permissionIntent() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))

    fun installIntent(file: File): Intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(ctx, "${ctx.packageName}.guncelleme", file), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    /** Kurulum ekranı her sürüm için yalnız bir kez kendiliğinden açılır; sonrası karttaki düğmeyle. */
    fun takeAutoPrompt(version: String): Boolean {
        if (prefs.getString("soruldu", "") == version) return false
        prefs.edit().putString("soruldu", version).apply()
        return true
    }

    companion object {
        const val REPO = "lViRTuSl/SozMuzikKlipAI"

        /** GitHub'ın "latest" cevabı; APK henüz yüklenmediyse null. */
        fun parse(json: String): Release? {
            val o = JSONObject(json)
            val assets = o.optJSONArray("assets") ?: return null
            val a = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
            val digest = a.optString("digest")
            return Release(o.optString("tag_name").removePrefix("v"), a.getString("browser_download_url"),
                if (digest.startsWith("sha256:")) digest.removePrefix("sha256:").lowercase() else "")
        }

        fun fromPage(url: String): Release? {
            val tag = url.substringAfter("/releases/tag/", "").substringBefore('?').ifBlank { return null }
            val v = tag.removePrefix("v")
            return Release(v, "https://github.com/$REPO/releases/download/$tag/SozMuzikKlipAI-$v.apk")
        }

        fun isNewer(remote: String, local: String): Boolean {
            fun parts(v: String) = v.split('.', '-').mapNotNull { it.toIntOrNull() }
            val r = parts(remote); val l = parts(local)
            if (r.isEmpty() || l.isEmpty()) return false
            for (i in 0 until maxOf(r.size, l.size)) {
                val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
                if (a != b) return a > b
            }
            return false
        }
    }
}
