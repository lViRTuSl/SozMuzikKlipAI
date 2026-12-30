package com.virtus.sozklip

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.virtus.sozklip.ai.*
import com.virtus.sozklip.data.*
import com.virtus.sozklip.render.AudioTools
import com.virtus.sozklip.render.VideoRenderer
import com.virtus.sozklip.render.VideoFrames
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** START: "devam et / yeni klip" seçimi (kayıtlı proje varsa). Sonrası dört adım: Şarkı, Tarz, Sahneler, Video. */
enum class Screen { START, HOME, STYLE, SCENES, EXPORT }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val prefs = Prefs(app)
    private val http = OkHttpClient.Builder().dns(SafeDns.create()).connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    val ai = CloudAi(http, prefs)
    var quotaTick by mutableStateOf(0)
    val updater = com.virtus.sozklip.update.Updater(app, http)
    fun checkUpdate(manual: Boolean = false) = viewModelScope.launch { updater.check(manual) }

    /** Ana ekrandaki servis listesi için: kalan hak / anahtar durumu sorgusu. */
    fun checkQuotas() = viewModelScope.launch {
        Providers.all.filter { prefs.on(it) && (!it.needsKey || prefs.key(it).isNotBlank()) }
            .map { pr -> async { ai.check(pr) } }.awaitAll()
        quotaTick++
    }
    fun toggle(pr: Provider, on: Boolean) { prefs.setOn(pr, on); if (on) prefs.clearExhausted(pr); quotaTick++ }
    /** Görünen klasöre yazma ve silme sırayla yapılır. */
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val images = ImageGen(ai, prefs) { notice = it }
    private val work = File(app.filesDir, "work").apply { mkdirs() }
    private val projectFile get() = File(work, "project.json")
    private var saveJob: Job? = null

    var screen by mutableStateOf(Screen.HOME)
    var songName by mutableStateOf("")
    var songTitle by mutableStateOf("")
    var songDurationMs by mutableStateOf(0L)
    var lyricsText by mutableStateOf("")
    var extraPrompt by mutableStateOf("")
    var styleIdx by mutableStateOf(0)
    var aspect by mutableStateOf(Aspect.LANDSCAPE)
    var karaoke by mutableStateOf(true)
    var scenes by mutableStateOf(listOf<Scene>())
    var busy by mutableStateOf(false)
    var stage by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var error by mutableStateOf<String?>(null)
    var outputUri by mutableStateOf<Uri?>(null)
    var social by mutableStateOf<String?>(null)
    var engineInfo by mutableStateOf("")
    /** Bir servis hata verip sıradakine geçildiğinde kısa bilgi. */
    var notice by mutableStateOf<String?>(null)

    private var lines: List<LyricLine> = emptyList()
    private var analysis: AudioTools.Analysis? = null
    private var bible = ""
    private var mood: SongMood? = null
    private var job: Job? = null
    private val songFile get() = File(work, "song.mp3")
    /** Yeni seçilen şarkı burada bekler; "Klibi hazırla"ya basılınca song.mp3 olur, o ana kadar son proje bozulmaz. */
    private val nextSong get() = File(work, "next.mp3")
    /** Ekrandaki girişler kayıtlı projeye değil, hazırlanan yeni klibe ait. */
    private var fresh by mutableStateOf(false)
    /** Kayıtlı projenin adı (başlangıç ekranı için). */
    var projectTitle by mutableStateOf("")
    private val style get() = STYLES[styleIdx].desc
    private val gemini get() = Providers.byId("gemini")
    /** Zamanlama (sesi dinleme) yalnız Gemini ile yapılabilir. */
    var canResume by mutableStateOf(false)
    private var opened: List<Any> = emptyList()

    init {
        viewModelScope.launch { snapshotFlow { busy }.collect { if (it) WorkService.start(ctx, stage.ifBlank { "Klip hazırlanıyor…" }) else WorkService.stop(ctx) } }
        viewModelScope.launch { snapshotFlow { stage to (progress * 100).toInt() }.collect { (t, p) -> if (busy && t.isNotBlank()) WorkService.update(ctx, t, p) } }
        nextSong.delete()
        restore()
        if (canResume) screen = Screen.START
        opened = inputs()
    }

    /** Açılıştan beri ana ekranda bir şey yazılmadı/seçilmedi mi (kurulum ekranı yarım işin üstüne açılmasın). */
    fun untouched() = (screen == Screen.START || screen == Screen.HOME) && inputs() == opened
    private fun inputs(): List<Any> = listOf(songName, songTitle, lyricsText, extraPrompt)

    // ---------- proje kaydı (uygulama kapansa da kaldığı yerden devam) ----------

    private fun restore() {
        if (!projectFile.exists() || !songFile.exists()) return
        val snap = runCatching { ProjectJson.read(projectFile.readText()) }.getOrNull() ?: return
        fresh = false; projectTitle = snap.songTitle
        songName = snap.songName; songTitle = snap.songTitle; songDurationMs = snap.durationMs; lyricsText = snap.lyricsText
        extraPrompt = snap.extraPrompt; styleIdx = snap.styleIdx.coerceIn(0, STYLES.lastIndex); aspect = snap.aspect; karaoke = snap.karaoke
        bible = snap.bible; engineInfo = snap.engineInfo; lines = snap.lines; mood = snap.mood
        scenes = snap.scenes.map { sc -> if (sc.imagePath != null && !File(sc.imagePath).exists()) sc.copy(imagePath = null, status = SceneStatus.FAILED, error = "görsel dosyası yok") else sc }
        canResume = scenes.isNotEmpty()
        viewModelScope.launch {
            busy = true; stage = "Son proje açılıyor…"
            try { analysis = withContext(Dispatchers.Default) { AudioTools.analyze(songFile.path) }; songDurationMs = analysis!!.durationMs }
            catch (e: Exception) { canResume = false; songName = ""; songDurationMs = 0; screen = Screen.HOME } finally { busy = false; stage = "" }
        }
    }

    private fun persist() {
        if (scenes.isEmpty()) return
        val snap = Snapshot(songName, songTitle, songDurationMs, lyricsText, extraPrompt, styleIdx, aspect, karaoke, bible, engineInfo, lines, scenes, mood)
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(700)
            runCatching { val t = File(work, "project.tmp"); t.writeText(ProjectJson.write(snap)); t.renameTo(projectFile) }
        }
    }

    /** Kayıtlı projenin sahnelerine döner; arada yeni şarkı seçildiyse girişleri projeden geri yükler. */
    fun resume() {
        if (scenes.isEmpty() || busy) return
        if (fresh) { nextSong.delete(); restore(); if (fresh) { canResume = false; return } }
        if (canResume) screen = Screen.SCENES
    }

    /** Boş girişlerle yeni klip; kayıtlı proje "Klibi hazırla"ya basılana kadar durur. */
    fun newClip() {
        if (busy) return
        if (!fresh) {
            fresh = true; analysis = null; songName = ""; songTitle = ""; songDurationMs = 0; lyricsText = ""; extraPrompt = ""
        }
        screen = Screen.HOME
    }
    /** Sahneler adımına girilebilir mi (girişler o sahnelerin projesine ait mi)? */
    val hasScenes get() = canResume && !fresh

    /** Yeni projede eski görselleri, video karelerini ve kaydı siler (telefon dolmasın). */
    private fun cleanWork() {
        work.listFiles()?.forEach { if (it.name != "song.mp3") it.deleteRecursively() }
        File(ctx.cacheDir, "klip.mp4").delete()
    }

    private fun dropFiles(old: Scene) {
        old.imagePath?.let { p -> if (!old.userPhoto && p.startsWith(work.path)) File(p).delete() }
        old.framesDir?.let { p -> if (p.startsWith(work.path)) { File(p).deleteRecursively(); File("$p.mp4").delete() } }
        if (old.approved) { // artık onaylı değil: klasördeki kopyası da kalkar
            val title = songTitle
            viewModelScope.launch(disk) { listOf("jpg", "mp4").forEach { ProjectStore.remove(ctx, title, fileName(old, it)) } }
        }
    }

    /** Aynı anda tek iş: süren iş varken yenisi başlamaz, hepsi "Durdur" ile iptal edilir. */
    private fun launchWork(block: suspend CoroutineScope.() -> Unit) {
        if (job?.isActive == true) { notice = "Önce süren iş bitsin ya da durdur"; return }
        job = viewModelScope.launch {
            busy = true; error = null
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message } finally { busy = false; stage = "" }
        }
    }

    /** Servislerin tek satırlık durumu; ikinci değer kullanıcının bir şey yapması gerektiğini söyler. */
    fun aiStatus(): Pair<String, Boolean> {
        val cf = Providers.byId("cloudflare")
        return when {
            prefs.active(Kind.IMAGE).isEmpty() -> "Görsel servisi yok ya da hakkı doldu, ayarlamak için dokun" to true
            !prefs.usable(cf) && prefs.active(Kind.IMAGE).all { it.id == "pollinations" && prefs.key(it).isBlank() } ->
                "Görseller için ücretsiz Cloudflare anahtarını ekle" to true
            Providers.all.none { it.kind == Kind.TEXT && prefs.usable(it) } -> "Ücretsiz Gemini anahtarını ekle, sahneler sözlerin anlamına göre yazılsın" to true
            prefs.active(Kind.TEXT).isEmpty() -> "Metin servislerinin hakkı şimdilik dolu, sahneler basit yazılır" to true
            prefs.usable(cf) && !prefs.exhausted(cf) -> "Yapay zekâ hazır · bugün ~${(170 - prefs.usedToday(cf)).coerceAtLeast(0)} görsel hakkı" to false
            else -> "Yapay zekâ hazır" to false
        }
    }

    /** Başlamadan önce: yaklaşık sahne sayısı, süre ve kalan hak. */
    fun estimate(): String? {
        if (songDurationMs <= 0) return null
        val n = (songDurationMs / 6500).toInt().coerceAtLeast(1)
        val img = prefs.active(Kind.IMAGE).firstOrNull() ?: return "Etkin görsel servisi yok; Ayarlar'dan birini aç"
        val perImg = if (img.id == "pollinations" && prefs.key(img).isBlank()) 17 else 8
        val vid = prefs.active(Kind.VIDEO).firstOrNull()
        val sec = n * perImg + (if (vid != null) n * 90 else 0) + songDurationMs / 1000 + 40
        val parts = mutableListOf("Yaklaşık $n sahne", "${(sec + 59) / 60} dk")
        if (img.id == "cloudflare") {
            val left = (170 - prefs.usedToday(img)).coerceAtLeast(0)
            if (left < n) parts += "bugünkü görsel hakkı ~$left, kalanı sıradaki servisle"
        }
        if (vid != null) parts += "AI video: ${vid.name} (~${"%.2f".format(n * 0.15)} $)"
        return parts.joinToString(" · ")
    }

    private fun cloud(): GeminiCloud? = gemini.takeIf { prefs.usable(it) }?.let { GeminiCloud(prefs.key(it), http) }

    /** Etkin metin sağlayıcılarını sırayla dener. */
    private suspend fun askText(prompt: String, json: Boolean = true): Pair<String, String> {
        var last: Exception? = null
        for (round in 0..1) {
            var failed: String? = null
            for (pr in prefs.active(Kind.TEXT)) {
                failed?.let { notice = "$it; ${pr.name} kullanılıyor" }
                try { return ai.text(pr, prompt, json) to pr.name } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    last = e; failed = "${pr.name} hata verdi (${e.message?.take(60)})"
                }
            }
            // hepsi dakikalık sınıra takıldıysa kısa bekleyip bir kez daha dene
            val next = prefs.coolingDown(Kind.TEXT).minOfOrNull { prefs.exhaustedUntil(it) } ?: break
            val ms = (next - System.currentTimeMillis()).coerceIn(1_000, 120_000)
            notice = "Metin servisleri dakikalık sınırda; ${ms / 1000} sn bekleniyor"
            delay(ms + 500)
        }
        throw last ?: Exception("etkin metin servisi yok")
    }

    // ---------- girişler ----------
    fun pickSong(uri: Uri) = viewModelScope.launch {
        if (busy) return@launch
        error = null; busy = true; stage = "Şarkı analiz ediliyor…"
        fresh = true; analysis = null; songDurationMs = 0
        try {
            withContext(Dispatchers.IO) {
                ctx.contentResolver.openInputStream(uri)!!.use { i -> nextSong.outputStream().use { i.copyTo(it) } }
            }
            songName = queryName(uri) ?: "şarkı.mp3"
            songTitle = songName.substringBeforeLast('.').replace('_', ' ')
            analysis = withContext(Dispatchers.Default) { AudioTools.analyze(nextSong.path) }
            songDurationMs = analysis!!.durationMs
        } catch (e: Exception) { songName = ""; songTitle = ""; error = "Ses dosyası okunamadı: ${e.message}" } finally { busy = false; stage = "" }
    }

    fun loadLyricsFile(uri: Uri) = viewModelScope.launch {
        lyricsText = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty() }
    }

    private fun queryName(uri: Uri): String? = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null
    }

    /** Sözleri şarkıya oturtur: 1) Groq Whisper kelime zamanları + hizalama, 2) Gemini sesi dinleyerek, 3) tahmini yayma. */
    private suspend fun alignAuto(parsed: List<LyricLine>, durationMs: Long, cl: GeminiCloud?): List<LyricLine> {
        val groq = Providers.byId("groq"); val stt = Providers.whisper
        val bytes = withContext(Dispatchers.IO) { songFile.readBytes() }
        if (prefs.usable(groq) && !prefs.exhausted(stt) && bytes.size < 25_000_000) {
            stage = "Şarkıdaki sözler dinleniyor (Whisper, kelime kelime)…"
            try {
                val tr = parsed.any { l -> l.text.any { it in "çğıöşüÇĞİÖŞÜ" } }
                val heard = ai.transcribeWords(stt, bytes, if (tr) "tr" else null)
                WordAlign.align(parsed, heard, durationMs)?.let { engineInfo = "Zamanlama: Whisper (kelime kelime)"; return it }
                engineInfo = "Zamanlama: Whisper sözleri yeterince eşleştiremedi"
            } catch (e: CancellationException) { throw e } catch (e: Exception) { engineInfo = "Zamanlama: Whisper olmadı (${e.message?.take(50)})" }
        }
        if (cl != null) {
            stage = "Gemini şarkıyı dinleyip sözleri zamanlıyor…"
            try {
                return Planner.alignWithCloud(cl, prefs.model(gemini), bytes, parsed, durationMs).also { engineInfo = "Zamanlama: Gemini (ses)" }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { engineInfo = "Zamanlama: tahmini (${e.message?.take(60)})" }
        } else if (!engineInfo.startsWith("Zamanlama: Whisper")) engineInfo = "Zamanlama: tahmini (Groq ya da Gemini anahtarıyla kesinleşir)"
        return Lyrics.distribute(parsed, durationMs)
    }

    /** Gemini'ye bağlı ek adımlar (dinleme, denetim) için: hak yoksa ya da hata olursa null döner, klip üretimi durmaz. */
    private suspend fun <T> optionalGemini(what: String, block: suspend (Provider) -> T): T? {
        if (!prefs.usable(gemini)) return null
        for (attempt in 0..1) {
            val wait = prefs.exhaustedUntil(gemini) - System.currentTimeMillis()
            if (wait > 90_000) { notice = "$what atlandı: Gemini hakkı şimdilik dolu"; return null }
            if (wait > 0) delay(wait + 500)
            try { return block(gemini) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val temporary = prefs.exhausted(gemini) || e is java.io.IOException || (e as? GeminiException)?.code in 500..599
                if (attempt == 1 || !temporary) { notice = "$what atlandı (${e.message?.take(60)})"; return null }
                delay(4000)
            }
        }
        return null
    }

    /** Şarkıyı Gemini'ye bir kez dinletir; aynı MP3 için sonuç projede saklanır, yeniden istek gitmez. */
    private suspend fun listenSong(an: AudioTools.Analysis): SongMood? {
        val size = songFile.length()
        mood?.takeIf { it.songBytes == size }?.let { return it }
        if (!prefs.usable(gemini)) return null
        if (size > 14_000_000) { notice = "Şarkı dinleme atlandı: dosya 14 MB'tan büyük"; return null } // istek sınırı 20 MB (base64 ile büyür)
        stage = "Gemini şarkıyı dinliyor: duygu, tempo, nakarat…"
        val bytes = withContext(Dispatchers.IO) { songFile.readBytes() }
        return optionalGemini("Şarkı dinleme") { pr ->
            SongMood.read(org.json.JSONObject(GeminiCloud.cleanJson(ai.listen(pr, bytes, Planner.listenPrompt(an.durationMs, an.bpm)))), an.durationMs)
                ?: throw Exception("anlaşılır yanıt gelmedi")
        }?.copy(songBytes = size)
    }

    // ---------- sahneleri oluştur ----------
    fun buildScenes() {
        val an = analysis ?: run { error = "Önce MP3 seç"; return }
        job?.cancel()
        job = viewModelScope.launch {
            busy = true; error = null; progress = 0f; screen = Screen.SCENES; scenes = emptyList(); engineInfo = ""; notice = null; bible = ""; outputUri = null
            withContext(Dispatchers.IO) {
                if (nextSong.exists()) { songFile.delete(); nextSong.renameTo(songFile) }
                cleanWork()
            }
            fresh = false; projectTitle = songTitle
            canResume = false
            try {
                val cl = cloud()
                val parsed = Lyrics.parse(lyricsText)
                // 1) zamanlama
                lines = when {
                    parsed.isEmpty() -> emptyList()
                    parsed.first().startMs >= 0 -> parsed.also { engineInfo = "Zamanlama: LRC" }
                    else -> alignAuto(parsed, an.durationMs, cl)
                }
                // 2) şarkının duygusu, temposu ve bölümleri (olmazsa atlanır), sonra ritme oturan sahneler
                mood = listenSong(an)
                if (mood != null) engineInfo += " · Gemini şarkıyı dinledi"
                stage = "Sahneler ritme göre bölünüyor…"
                var sc = Planner.segment(lines, an.durationMs, an.beatsMs)
                scenes = sc
                // 3) yönetmen promptları: etkin metin servisleri sırayla (Gemini → Groq → …), olmazsa yedek
                stage = "Sözlerin anlamı ve duygusu sahnelere çevriliyor…"
                val plan = try {
                    var who = ""
                    Planner.writeWithLlm({ p -> askText(p).let { who = it.second; it.first } }, songTitle, style, extraPrompt, aspect, lines, sc, mood)
                        .also { engineInfo += " · Metin: $who" }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    engineInfo += " · Metin: yedek (${e.message?.take(60)})"
                    Planner.Plan("", sc.map { it.copy(prompt = Planner.fallbackPrompt(it, style, extraPrompt)) })
                }
                bible = plan.bible; sc = plan.scenes; scenes = sc; persist(); canResume = true
                // 4) görseller
                generateImages(sc.map { it.id })
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message } finally { busy = false; stage = "" }
        }
    }

    private suspend fun generateImages(ids: List<Int>, retriesLeft: Int = 1, withVideo: Boolean = true, audit: Boolean = true): Unit = coroutineScope {
        images.reset()
        var down: String? = null; var done = 0
        for (id in ids) {
            if (down != null) { update(id) { it.copy(status = SceneStatus.FAILED, error = "atlandı") }; continue }
            stage = "Sahne ${done + 1}/${ids.size} görseli üretiliyor…"
            val s = scenes.firstOrNull { it.id == id } ?: continue
            if (s.userPhoto) { done++; continue }
            update(id) { it.copy(status = SceneStatus.WORKING, error = null) }
            try {
                makeImage(s, s.prompt, seed = 1000 + id)
            } catch (e: CancellationException) { throw e
            } catch (e: ProviderDown) {
                down = e.message; update(id) { it.copy(status = SceneStatus.FAILED, error = "servis yok") }
            } catch (e: Exception) {
                update(id) { it.copy(status = SceneStatus.FAILED, error = e.message) }
            }
            done++; progress = done / ids.size.toFloat()
        }
        down?.let { error = "${it.replace(Regex("https?://\\S+"), "").take(180)}\n\nAyarlar'dan bir görsel servisi etkinleştirip \"Eksik sahneleri tamamla\"ya bas."; return@coroutineScope }
        val again = RetryPolicy.targets(scenes.filter { it.id in ids && it.status == SceneStatus.FAILED }.map { it.id }, retriesLeft)
        if (again.isNotEmpty()) { stage = "Başarısız sahneler bir kez daha deneniyor…"; generateImages(again, retriesLeft - 1, withVideo = false) }
        if (withVideo) { if (audit) auditImages(); makeVideos(ids) }
    }

    /** Sahnenin görselini üretir; yeni görsel gelmeden eskisi silinmez. */
    private suspend fun makeImage(s: Scene, prompt: String, seed: Int, freeOnly: Boolean = false) {
        val f = File(work, "scene_${s.id}_${System.currentTimeMillis()}.jpg")
        val src = images.generate(Planner.finalPrompt(s.copy(prompt = prompt), bible, style, aspect), aspect.w, aspect.h, seed, f, freeOnly)
        dropFiles(s)
        update(s.id) { it.copy(imagePath = f.path, status = SceneStatus.DONE, source = src, framesDir = null, error = null, checked = false, approved = false) }
    }

    /** Gemini görsellere bakar; yazı çıkan ya da başı kesilen sahneler sınırlı sayıda yeniden üretilir. Gemini yoksa atlanır. */
    private suspend fun auditImages() {
        val ids = scenes.filter { it.imagePath != null && it.status == SceneStatus.DONE && !it.userPhoto && !it.checked && !it.approved }.map { it.id }
        if (ids.isEmpty() || !prefs.usable(gemini)) return
        val bad = LinkedHashMap(lookAt(ids))
        var budget = SceneAudit.budget(ids.size); var renewed = 0
        for (round in 1..SceneAudit.ROUNDS) {
            val redo = bad.entries.take(budget).map { it.key to it.value }
            if (redo.isEmpty()) break
            val made = mutableListOf<Int>()
            for ((k, r) in redo.withIndex()) {
                val (id, issue) = r
                val s = scenes.firstOrNull { it.id == id } ?: continue
                stage = "Kusurlu sahne ${k + 1}/${redo.size} yenileniyor (${issue.label})…"
                try { makeImage(s, issue.hint + s.prompt, seed = 1000 + id + round * 7919, freeOnly = true); made += id }
                catch (e: CancellationException) { throw e } catch (e: ProviderDown) { break } catch (e: Exception) { /* eski görsel kalır */ }
            }
            if (made.isEmpty()) break
            budget -= made.size; renewed += made.size
            made.forEach { bad.remove(it) }
            bad.putAll(lookAt(made))
        }
        bad.forEach { (id, issue) -> update(id) { it.copy(checked = true, error = "Denetim: ${issue.label}; istersen yenile") } }
        val looked = scenes.count { it.id in ids && it.checked }
        if (looked > 0) notice = "Görsel denetimi: $looked sahneye bakıldı" + (if (renewed > 0) ", $renewed yenileme yapıldı" else ", sorun yok".takeIf { bad.isEmpty() }.orEmpty()) +
            (if (bad.isNotEmpty()) ", ${bad.size} sahne kusurlu kaldı" else "") + (if (looked < ids.size) ", ${ids.size - looked} sahneye bakılamadı" else "")
    }

    /** Görselleri toplu denetler: temizleri işaretler, kusurluları döndürür; Gemini durursa kalanlar bakılmadan geçilir. */
    private suspend fun lookAt(ids: List<Int>): Map<Int, SceneAudit.Issue> {
        val bad = LinkedHashMap<Int, SceneAudit.Issue>()
        var n = 0
        for (chunk in ids.chunked(SceneAudit.BATCH)) {
            stage = "Gemini görselleri denetliyor (${n + chunk.size}/${ids.size})…"; n += chunk.size
            val res = optionalGemini("Görsel denetimi") { pr ->
                val imgs = withContext(Dispatchers.IO) { chunk.mapNotNull { id -> scenes.firstOrNull { it.id == id }?.imagePath?.let { id to smallJpeg(it, 768) } } }
                SceneAudit.parse(ai.look(pr, imgs, SceneAudit.PROMPT.trim()), chunk)
            } ?: break
            res.forEach { (id, issue) -> if (issue == null) update(id) { it.copy(checked = true) } else bad[id] = issue }
        }
        return bad
    }

    /** Video sağlayıcısı etkinse her sahnenin görselini kısa AI videoya çevirir; olmazsa sahne hareketli görsel kalır. */
    private suspend fun makeVideos(ids: List<Int>) {
        val pr = prefs.active(Kind.VIDEO).firstOrNull() ?: return
        val ratio = if (aspect.w == aspect.h) "1:1" else if (aspect.w > aspect.h) "16:9" else "9:16"
        var n = 0; var fails = 0
        for (id in ids) {
            val s = scenes.firstOrNull { it.id == id } ?: continue
            val img = s.imagePath ?: continue
            if (s.framesDir != null) continue // zaten videosu var
            n++
            stage = "Sahne $n/${ids.size} videosu (${pr.name})…"
            try {
                val mp4 = ai.video(pr, withContext(Dispatchers.IO) { smallJpeg(img) }, Planner.finalPrompt(s, bible, style, aspect), ratio) {
                    stage = "Sahne $n/${ids.size} videosu (${pr.name}): $it"
                }
                val dir = withContext(Dispatchers.Default) { VideoFrames.extract(mp4, File(work, "frames_${id}_${System.currentTimeMillis()}"), aspect.w) }
                withContext(Dispatchers.IO) { File(dir.path + ".mp4").writeBytes(mp4) } // onaylanınca klasöre kopyalanır
                update(id) { it.copy(framesDir = dir.path, approved = false, source = "${it.source} + ${pr.name}") }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                fails++; update(id) { it.copy(error = "video: ${e.message?.take(80)}") }
                if (fails >= 3 && fails == n) { error = "Video servisi çalışmadı (${e.message?.take(120)}). Sahneler hareketli görsel olarak kalacak."; return }
            }
        }
    }

    /** Servise giden görseli küçültür (uzun kenar en az [side] px kalır, JPEG): istek hızlı gider, sınıra takılmaz. */
    private fun smallJpeg(path: String, side: Int = 1280): ByteArray {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(path, o)
        var k = 1; while (maxOf(o.outWidth, o.outHeight) / (k * 2) >= side) k *= 2
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = k }) ?: return File(path).readBytes()
        return java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it); b.recycle() }.toByteArray()
    }

    fun retryFailed() = launchWork {
        generateImages(scenes.filter { it.status == SceneStatus.FAILED || it.imagePath == null }.map { it.id })
    }

    private fun update(id: Int, f: (Scene) -> Scene) { scenes = scenes.map { if (it.id == id) f(it) else it }; persist() }

    // ---------- sahne düzenleme ----------
    fun regenerate(id: Int) = launchWork {
        update(id) { it.copy(userPhoto = false) }
        generateImages(listOf(id), retriesLeft = 0, audit = false) // kullanıcı sonucu kendisi görüyor
        update(id) { it.copy(checked = true) }
    }
    fun editPrompt(id: Int, p: String) {
        if (job?.isActive == true) { notice = "Önce süren iş bitsin ya da durdur"; return }
        update(id) { it.copy(prompt = p) }; regenerate(id)
    }
    fun setPhoto(id: Int, uri: Uri) = launchWork {
        val f = File(work, "photo_${id}_${System.currentTimeMillis()}.jpg")
        try { withContext(Dispatchers.IO) { PhotoImport.toJpeg(ctx, uri, f) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
            f.delete(); throw Exception("Bu görsel açılamadı, başka bir görsel seç.") // eski görsel yerinde kalır
        }
        scenes.firstOrNull { it.id == id }?.let { dropFiles(it) }
        update(id) { it.copy(imagePath = f.path, framesDir = null, userPhoto = true, status = SceneStatus.DONE, source = "Senin görselin", error = null, approved = false) }
    }

    // ---------- onay: yalnız onaylanan görseller telefonun görünen klasörüne yazılır ----------
    private fun fileName(s: Scene, ext: String) = "sahne_%02d.%s".format(s.id + 1, ext)
    val folderLabel get() = "Download/SozMuzikKlipAI/${ProjectStore.folder(songTitle)}"
    fun approve(id: Int) = approve(listOf(id))
    fun approveAll() = approve(scenes.map { it.id })
    private fun approve(ids: List<Int>) {
        if (busy || running) { notice = "Önce süren iş bitsin ya da durdur"; return }
        val list = scenes.filter { it.id in ids && it.imagePath != null && !it.approved }
        if (list.isEmpty()) return
        val chosen = list.map { it.id }
        scenes = scenes.map { if (it.id in chosen) it.copy(approved = true, checked = true, error = null, status = SceneStatus.DONE) else it }
        persist()
        val title = songTitle; val notes = sceneNotes()
        viewModelScope.launch {
            val lost = withContext(disk) {
                ProjectStore.save(ctx, title, "sahneler.txt", notes.toByteArray(), "text/plain")
                list.count { s ->
                    val clip = s.framesDir?.let { File("$it.mp4") }?.takeIf { it.exists() }
                    val img = runCatching { File(s.imagePath!!).readBytes() }.getOrNull()
                    if (clip != null) ProjectStore.save(ctx, title, fileName(s, "mp4"), clip.readBytes(), "video/mp4")
                    img == null || ProjectStore.save(ctx, title, fileName(s, "jpg"), img, "image/jpeg").isFailure
                }
            }
            notice = if (lost > 0) "$lost görsel telefondaki klasöre yazılamadı; video yine de oluşturulabilir" else null
        }
    }

    private fun sceneNotes() = buildString {
        appendLine("$songTitle — ${STYLES[styleIdx].label}"); appendLine(engineInfo); appendLine("Hikâye: $bible")
        mood?.let { m ->
            appendLine("Müzik: ${m.summary} (${m.tempo})")
            m.sections.forEach { appendLine("  ${Lyrics.fmt(it.startMs)}–${Lyrics.fmt(it.endMs)} ${it.type}, enerji ${it.energy}/10, ${it.mood}") }
        }
        appendLine()
        scenes.forEach { appendLine("Sahne ${it.id + 1}  ${Lyrics.fmt(it.startMs)}–${Lyrics.fmt(it.endMs)}\nSöz: ${it.lyrics}\nİstem: ${it.prompt}\n") }
    }
    fun deleteScene(id: Int) {
        if (job?.isActive == true) { notice = "Önce süren iş bitsin ya da durdur"; return }
        val list = scenes.toMutableList(); val i = list.indexOfFirst { it.id == id }
        if (i < 0 || list.size <= 1) return
        val s = list.removeAt(i)
        if (i > 0) list[i - 1] = list[i - 1].copy(endMs = s.endMs) else list[0] = list[0].copy(startMs = 0)
        dropFiles(s); scenes = list; persist()
    }

    // ---------- video ----------
    fun render() {
        val an = analysis ?: return
        if (scenes.any { it.imagePath == null }) { error = "Görseli olmayan sahneler var, yenile ya da fotoğraf ekle"; return }
        if (scenes.any { !it.approved }) { error = "Önce sahnelerdeki görselleri onayla"; screen = Screen.SCENES; return }
        job?.cancel()
        job = viewModelScope.launch {
            screen = Screen.EXPORT; busy = true; error = null; progress = 0f; outputUri = null; social = null
            val socialJob = async { runCatching { Planner.socialText({ askText(it, json = false).first }, songTitle, lines) }.getOrNull() }
            try {
                val v = File(ctx.cacheDir, "v.mp4"); val a = File(ctx.cacheDir, "a.m4a"); val out = File(ctx.cacheDir, "klip.mp4")
                stage = "Video çiziliyor…"
                withContext(Dispatchers.Default) {
                    VideoRenderer(aspect, scenes, lines, an, songTitle, karaoke)
                        .render(v, { progress = it * 0.9f }, { !isActive })
                }
                stage = "Ses ekleniyor…"
                withContext(Dispatchers.Default) {
                    AudioTools.transcodeToAac(songFile.path, a, an.durationMs * 1000)
                    AudioTools.mux(v, a, out)
                }
                stage = "Galeriye kaydediliyor…"
                outputUri = withContext(Dispatchers.IO) { saveToGallery(out) }
                v.delete(); a.delete()
                progress = 1f
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = "Video oluşturulamadı: ${e.message}" } finally { busy = false; stage = "" }
            social = socialJob.await()?.replace("**", "")?.trim()
        }
    }

    private fun saveToGallery(f: File): Uri {
        val name = "SozMuzikKlip_${songTitle.take(30).replace(Regex("[^\\p{L}\\p{N}]+"), "_")}_${aspect.label.replace(':', 'x')}_${System.currentTimeMillis() / 1000}.mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SozMuzikKlipAI"); put(MediaStore.Video.Media.IS_PENDING, 1) }
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
        r.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        if (Build.VERSION.SDK_INT >= 29) r.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    fun shareIntent(): Intent? = outputUri?.let {
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, it)
            .putExtra(Intent.EXTRA_TEXT, social ?: songTitle).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Paylaş")
    }

    fun cancel() { job?.cancel(); busy = false; stage = "" }
    val running get() = job?.isActive == true
    /** Arayüzden geri gitme: iş sürüyorsa önce onay sorulur (App içinde atanır). */
    var goBack: (Screen) -> Unit = { screen = it }
}
