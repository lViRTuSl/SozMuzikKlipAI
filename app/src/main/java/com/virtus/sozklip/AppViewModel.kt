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

/** Sesi doğrudan isteğe koyan servislerde sınır: 20 MB (base64 ile büyür). */
private const val AUDIO_MAX = 14_000_000

/** START: "devam et / yeni klip" seçimi (kayıtlı proje varsa). Sonrası dört adım: Şarkı, Tarz, Sahneler, Video. */
enum class Screen { START, HOME, STYLE, SCENES, EXPORT }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val prefs = Prefs(app)
    private val http = OkHttpClient.Builder().dns(SafeDns.create()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    val ai = CloudAi(http, prefs)
    var quotaTick by mutableStateOf(0)
    val updater = com.virtus.sozklip.update.Updater(app, http)
    fun checkUpdate(manual: Boolean = false) = viewModelScope.launch { updater.check(manual) }

    /** Ana ekrandaki servis listesi için: kalan hak / anahtar durumu sorgusu. */
    fun checkQuotas() = viewModelScope.launch {
        Providers.all.filter { prefs.usable(it) }
            .map { pr -> async { ai.check(pr) } }.awaitAll()
        quotaTick++
    }
    fun toggle(pr: Provider, on: Boolean) { prefs.setOn(pr, on); if (on) (Providers.helpers.filter { it.host == pr.id } + pr).forEach { prefs.forget(it) }; quotaTick++ }
    /** Görünen klasöre yazma ve silme sırayla yapılır. */
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val saver = Dispatchers.IO.limitedParallelism(1)
    private val images = ImageGen(ai, prefs, ::pass)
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
    /** 16:9 üretimden ayrıca dik (Reels/TikTok) video da çıksın. */
    var both by mutableStateOf(false)
    /** Klibin karakteri: referans görsel ya da çizilip onaylanan karakter. */
    var cast by mutableStateOf(Cast()); private set
    /** Çizilen karakter kullanıcının onayını bekliyor; sahneler ondan sonra çizilir. */
    val askCharacter get() = !busy && hasScenes && cast.needsDrawing && cast.drawnPath != null && scenes.any { it.person && it.imagePath == null }
    var scenes by mutableStateOf(listOf<Scene>())
    /** Bir iş sürüyor mu. Yalnız [runner] değiştirir; ekrandaki "Hazırlanıyor / Yarım kaldı" ve "Durdur" buna bakar. */
    var busy by mutableStateOf(false); private set
    /** Süren iş kullanıcının durdurabileceği uzun bir iş mi (üretim, video)? */
    var running by mutableStateOf(false); private set
    var stage by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var error by mutableStateOf<String?>(null)
    /** Hazır videolar (bir ya da iki biçim) ve ekranda seçili olanı. */
    var outputs by mutableStateOf(listOf<Pair<Aspect, Uri>>())
    var shown by mutableStateOf(0)
    val outputUri get() = outputs.getOrNull(shown)?.second
    var social by mutableStateOf<String?>(null)
    var engineInfo by mutableStateOf("")
    /** Bir servis hata verip sıradakine geçildiğinde kısa bilgi. */
    var notice by mutableStateOf<String?>(null)

    /** Servis değişimi ve bekleme gibi, iş bitince anlamını yitiren bilgi. */
    private var passing: String? = null
    private fun pass(s: String) { passing = s; notice = s }

    private var lines: List<LyricLine> = emptyList()
    private var analysis: AudioTools.Analysis? = null
    private var bible = ""
    private var mood: SongMood? = null
    private var socialJob: Job? = null
    /** Sözlerin zamanlaması bitti mi (yarıda kalan iş buradan sürer). */
    private var timed = false
    private var runStart = 0L
    private val runner = WorkRunner(viewModelScope, onChange = { on ->
        busy = on
        if (!on) {
            running = false; stage = ""; if (notice == passing) notice = null
            scenes.settled().let { if (it !== scenes) { scenes = it; persist() } }
        }
    }, onError = { error = plain(it) })
    private val writers = Failover({ prefs.ready(Providers.writing) }, { prefs.cooling(Providers.writing) }, ::pass)
    private val songFile get() = File(work, "song.mp3")
    /** Yeni seçilen şarkı burada bekler; "Klibi hazırla"ya basılınca song.mp3 olur, o ana kadar son proje bozulmaz. */
    private val nextSong get() = File(work, "next.mp3")
    /** Ekrandaki girişler kayıtlı projeye değil, hazırlanan yeni klibe ait. */
    private var fresh by mutableStateOf(false)
    /** Kayıtlı projenin adı (başlangıç ekranı için). */
    var projectTitle by mutableStateOf("")
    private val style get() = STYLES[styleIdx].desc
    private val gemini get() = Providers.byId("gemini")
    /** Dönülebilecek kayıtlı bir proje var (sahneleri henüz hazır olmasa da). */
    var canResume by mutableStateOf(false)
    private var opened: List<Any> = emptyList()

    init {
        viewModelScope.launch { snapshotFlow { running }.collect { if (it) WorkService.start(ctx, stage.ifBlank { "Klip hazırlanıyor…" }) else WorkService.stop(ctx) } }
        viewModelScope.launch { snapshotFlow { stage to (progress * 100).toInt() }.collect { (t, p) -> if (running && t.isNotBlank()) WorkService.update(ctx, t, p) } }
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
        extraPrompt = snap.extraPrompt; styleIdx = snap.styleIdx.coerceIn(0, STYLES.lastIndex); aspect = snap.aspect; karaoke = snap.karaoke; both = snap.both
        cast = snap.cast.let { c -> c.copy(refPath = c.refPath?.takeIf { File(it).exists() }, drawnPath = c.drawnPath?.takeIf { File(it).exists() }) }.let { if (it.drawnPath == null) it.copy(drawnOk = false) else it }
        bible = snap.bible; engineInfo = snap.engineInfo; lines = snap.lines; mood = snap.mood
        scenes = snap.scenes.map { sc -> if (sc.imagePath != null && !File(sc.imagePath).exists()) sc.copy(imagePath = null, status = SceneStatus.PENDING, error = null, approved = false) else sc }
        timed = snap.timed; canResume = true
        runner.start {
            stage = "Son proje açılıyor…"
            try { analysis = withContext(Dispatchers.Default) { AudioTools.analyze(songFile.path) }; songDurationMs = analysis!!.durationMs }
            catch (e: CancellationException) { throw e } catch (e: Exception) { canResume = false; songName = ""; songDurationMs = 0; screen = Screen.HOME }
        }
    }

    private fun persist() {
        if (!canResume || fresh) return
        val snap = Snapshot(songName, songTitle, songDurationMs, lyricsText, extraPrompt, styleIdx, aspect, karaoke, bible, engineInfo, lines, scenes, mood, timed, cast, both)
        saveJob?.cancel()
        saveJob = viewModelScope.launch(saver) {
            delay(700)
            runCatching { val t = File(work, "project.tmp"); t.writeText(ProjectJson.write(snap)); t.renameTo(projectFile) }
        }
    }

    /** Kayıtlı projenin sahnelerine döner; arada yeni şarkı seçildiyse girişleri projeden geri yükler. */
    fun resume() {
        if (!canResume || busy) return
        if (fresh) { nextSong.delete(); restore(); if (fresh) { canResume = false; return } }
        if (canResume) screen = Screen.SCENES
    }

    /** Boş girişlerle yeni klip; kayıtlı proje "Klibi hazırla"ya basılana kadar durur. */
    fun newClip() {
        if (busy) return
        if (!fresh) {
            fresh = true; analysis = null; songName = ""; songTitle = ""; songDurationMs = 0; lyricsText = ""; extraPrompt = ""; cast = Cast(); both = false
        }
        screen = Screen.HOME
    }
    /** Sahneler adımına girilebilir mi (girişler o sahnelerin projesine ait mi)? */
    val hasScenes get() = canResume && !fresh

    /** Yeni projede eski görselleri, video karelerini ve kaydı siler (telefon dolmasın). */
    private fun cleanWork() {
        val keep = listOfNotNull("song.mp3", cast.refPath?.let { File(it).name })
        work.listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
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

    /** Aynı anda tek iş: süren iş varken yenisi başlamaz; durdurulan iş kapanmadan yenisi araya girmez. */
    private fun launchWork(long: Boolean = true, block: suspend CoroutineScope.() -> Unit): Boolean {
        if (busy) { notice = "Önce süren iş bitsin ya da durdur"; return false }
        error = null; notice = null; progress = 0f; running = long
        return runner.start(block)
    }

    fun cancel() {
        if (!busy) return
        val what = running
        runner.stop()
        if (what) notice = "Durduruldu. Hazır olanlar duruyor, kaldığı yerden sürdürebilirsin."
    }

    /** Hatanın ekranda gösterilecek düz Türkçe karşılığı. */
    private fun plain(e: Throwable): String = when (e) {
        is Tell -> e.message!!
        is ServicesDown -> e.message!!
        is OutOfMemoryError -> "Telefonun belleği yetmedi. Açık uygulamaları kapatıp yeniden dene."
        else -> if (generateSequence(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() }) "Telefonda yer kalmadı. Yer açıp yeniden dene."
            else "Beklenmeyen bir sorun oldu. Yeniden dene; hazır olanlar duruyor."
    }

    /** Zincirdeki açık servislerin tek tek durumu (neden çalışmadıkları). */
    private fun explain(chain: List<Provider>): String = chain.filter { prefs.on(it) }.joinToString("\n") { pr ->
        "• ${pr.name}: " + if (!prefs.usable(pr)) "anahtar girilmemiş" else prefs.problem(pr) ?: "hazır"
    }.ifBlank { "• Açık servis yok" }

    /** Servislerin tek satırlık durumu; ikinci değer kullanıcının bir şey yapması gerektiğini söyler. */
    fun aiStatus(): Pair<String, Boolean> {
        val cf = Providers.byId("cloudflare")
        return when {
            !prefs.usable(cf) && prefs.active(Kind.IMAGE).isEmpty() -> "Görseller için ücretsiz Cloudflare anahtarını ekle" to true
            prefs.active(Kind.IMAGE).isEmpty() -> "Görsel servislerinin hakkı şimdilik dolu, ayrıntı için dokun" to true
            !prefs.usable(gemini) -> "Ücretsiz Gemini anahtarını ekle, sahneler sözlerin anlamına göre yazılsın" to true
            prefs.active(Kind.TEXT).isEmpty() -> "Metin servislerinin hakkı şimdilik dolu, sahneler basit yazılır" to true
            prefs.usable(cf) && !prefs.exhausted(cf) -> "Yapay zekâ hazır · bugün ~${prefs.imagesLeft()} görsel hakkı" to false
            else -> "Yapay zekâ hazır" to false
        }
    }

    /** Başlamadan önce: yaklaşık sahne sayısı, süre ve kalan hak. */
    fun estimate(): String? {
        if (songDurationMs <= 0) return null
        val n = (songDurationMs / 6500).toInt().coerceAtLeast(1)
        val img = prefs.active(Kind.IMAGE).firstOrNull() ?: return "Etkin görsel servisi yok; Ayarlar'dan birini aç"
        val perImg = 4 // aynı anda birkaç sahne çizilir
        val vid = prefs.active(Kind.VIDEO).firstOrNull()
        val sec = n * perImg + (if (vid != null) n * 90 else 0) + songDurationMs / 1000 * (if (both) 2 else 1) + 40
        val parts = mutableListOf("Yaklaşık $n sahne", "${(sec + 59) / 60} dk")
        if (img.host == "cloudflare") {
            val left = prefs.imagesLeft()
            if (left < n) parts += "bugünkü görsel hakkı ~$left, kalanı yarın tamamlanabilir"
        }
        if (vid != null) parts += "AI video: ${vid.name} (~${"%.2f".format(n * 0.15)} $)"
        return parts.joinToString(" · ")
    }

    /** Yazıyı çalışan ilk metin servisine yazdırır; okunamayan yanıtta da sıradakine geçer. */
    private suspend fun <T> askText(prompt: String, read: (String) -> T): Pair<T, String> =
        writers.run(120_000) { pr -> ai.text(pr, prompt, read = read) }.let { it.first to it.second.name }

    // ---------- girişler ----------
    fun pickSong(uri: Uri) {
        if (busy) return
        launchWork(long = false) {
            stage = "Şarkı analiz ediliyor…"
            fresh = true; analysis = null; songDurationMs = 0
            try {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)!!.use { i -> nextSong.outputStream().use { i.copyTo(it) } }
                }
                songName = queryName(uri) ?: "şarkı.mp3"
                songTitle = songName.substringBeforeLast('.').replace('_', ' ')
                analysis = withContext(Dispatchers.Default) { AudioTools.analyze(nextSong.path) }
                songDurationMs = analysis!!.durationMs
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                songName = ""; songTitle = ""; throw Tell("Bu ses dosyası okunamadı. Başka bir MP3 seç.")
            }
        }
    }

    fun loadLyricsFile(uri: Uri) = viewModelScope.launch {
        lyricsText = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty() }
    }

    private fun queryName(uri: Uri): String? = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null
    }

    /** Sözleri şarkıya oturtur: 1) Whisper kelime zamanları (Groq, yedeği Cloudflare) + hizalama, 2) Gemini sesi dinleyerek, 3) tahmini yayma. */
    private suspend fun alignAuto(parsed: List<LyricLine>, durationMs: Long): List<LyricLine> {
        val bytes = withContext(Dispatchers.IO) { songFile.readBytes() }
        val tr = parsed.any { l -> l.text.any { it in "çğıöşüÇĞİÖŞÜ" } }
        stage = "Şarkıdaki sözler dinleniyor…"
        extra(Providers.hearing.filter { bytes.size <= if (it.host == "groq") 25_000_000 else 12_000_000 }) { pr -> ai.transcribeWords(pr, bytes, if (tr) "tr" else null) }
            ?.let { (heard, pr) ->
                withContext(Dispatchers.Default) { WordAlign.align(parsed, heard, durationMs) }?.let { engineInfo = "Zamanlama: ${pr.name} (kelime kelime)"; return it }
            }
        if (bytes.size <= AUDIO_MAX) {
            stage = "Gemini şarkıyı dinleyip sözleri zamanlıyor…"
            extra(Providers.listening) { pr -> ai.listen(pr, bytes, Planner.alignPrompt(parsed, durationMs)) { Planner.readAlign(it, parsed, durationMs) } }
                ?.let { engineInfo = "Zamanlama: ${it.second.name} (ses)"; return it.first }
        }
        engineInfo = "Zamanlama: tahmini (dinleme servisleri şu an yanıt vermedi)"
        return Lyrics.distribute(parsed, durationMs)
    }

    /** Klibin onsuz da tamamlanabildiği adımlar (dinleme, denetim): kısa bekler, olmazsa null döner, üretimi durdurmaz. */
    private suspend fun <T> extra(chain: List<Provider>, block: suspend (Provider) -> T): Pair<T, Provider>? =
        try { Failover({ prefs.ready(chain) }, { prefs.cooling(chain) }, ::pass, strikeLimit = 1).run(45_000, { !it.paid }, block) }
        catch (e: Offline) { throw e } catch (e: ServicesDown) { null } catch (e: ItemFailed) { null }
        finally { if (notice == passing) notice = null }

    /** Şarkıyı Gemini'ye bir kez dinletir; aynı MP3 için sonuç projede saklanır, yeniden istek gitmez. */
    private suspend fun listenSong(an: AudioTools.Analysis): SongMood? {
        val size = songFile.length()
        mood?.takeIf { it.songBytes == size }?.let { return it }
        if (size > AUDIO_MAX || Providers.listening.all { prefs.failedSince(it, runStart) }) return null // az önce zamanlamada yanıt vermediyse bekletme
        stage = "Gemini şarkıyı dinliyor: duygu, tempo, nakarat…"
        val bytes = withContext(Dispatchers.IO) { songFile.readBytes() }
        return extra(Providers.listening) { pr ->
            ai.listen(pr, bytes, Planner.listenPrompt(an.durationMs, an.bpm)) {
                SongMood.read(org.json.JSONObject(GeminiCloud.cleanJson(it)), an.durationMs) ?: throw OddAnswer("duygu bilgisi yok")
            }
        }?.first?.copy(songBytes = size)
    }

    // ---------- sahneleri oluştur ----------
    /** Yeni klip: eski projenin dosyaları silinir, üretim baştan başlar. */
    fun buildScenes() {
        if (analysis == null) { error = "Önce MP3 seç"; return }
        launchWork {
            screen = Screen.SCENES; outputs = emptyList(); stage = "Hazırlanıyor…"
            canResume = false; saveJob?.cancelAndJoin()
            withContext(Dispatchers.IO) {
                if (nextSong.exists()) { songFile.delete(); nextSong.renameTo(songFile) }
                cleanWork()
            }
            scenes = emptyList(); lines = emptyList(); timed = false; bible = ""; engineInfo = ""; cast = Cast(cast.same, cast.refPath, cast.refLook)
            fresh = false; projectTitle = songTitle; canResume = true; persist()
            produce()
        }
    }

    /** Yarıda kalan üretimi kaldığı adımdan sürdürür: eksik zamanlama, tarif ve görseller tamamlanır, hazır olanlara dokunulmaz. */
    fun continueWork() { launchWork { screen = Screen.SCENES; produce() } }

    /**
     * Üretimin tamamı. Her adım yalnız eksik olanı yapar ve sonucu hemen kaydeder; bu yüzden nerede durursa dursun
     * (Durdur, kota, internet, uygulamanın kapanması) yeniden çağrılınca kaldığı yerden sürer.
     */
    private suspend fun produce() {
        val an = analysis ?: throw Tell("Şarkı dosyası açılamadı. Şarkını yeniden seç.")
        prefs.secondChance(); writers.reset(); runStart = System.currentTimeMillis()
        // 1) sözlerin zamanı
        if (!timed) {
            val parsed = Lyrics.parse(lyricsText)
            lines = when {
                parsed.isEmpty() -> emptyList()
                parsed.first().startMs >= 0 -> parsed.also { engineInfo = "Zamanlama: LRC" }
                else -> alignAuto(parsed, an.durationMs)
            }
            timed = true; persist()
        }
        // 2) şarkının duygusu ve bölümleri (olmazsa atlanır), sonra ritme oturan sahneler
        val blank = scenes.isEmpty() || scenes.any { Planner.needsPrompt(it, style, extraPrompt) }
        if (blank && mood?.songBytes != songFile.length()) {
            mood = listenSong(an)
            if (mood != null) note("Gemini şarkıyı dinledi")
        }
        if (scenes.isEmpty()) scenes = Planner.segment(lines, an.durationMs, an.beatsMs)
        persist()
        // 3) sahne tarifleri, 4) karakter ve görseller, 5) denetim ve isteğe bağlı videolar
        readReference()
        writePrompts()
        if (cast.needsDrawing && scenes.any { it.person && it.imagePath == null } && drawCharacter()) return // onaydan sonra sürer
        drawImages(scenes.filter { it.imagePath == null || it.status == SceneStatus.FAILED }.map { it.id })
        auditImages()
        makeVideos(scenes.filter { !it.userPhoto && !it.approved }.map { it.id })
    }

    private fun note(s: String) { engineInfo = (engineInfo.split(" · ").filter { it.isNotBlank() && it.substringBefore(':') != s.substringBefore(':') } + s).joinToString(" · ") }

    /** Tarifi olmayan sahneleri yazdırır; her parça gelince ekrana ve kayda işlenir. */
    private suspend fun writePrompts() {
        val all = scenes.count { Planner.needsPrompt(it, style, extraPrompt) }
        if (all == 0) return
        val who = LinkedHashSet<String>(); var done = 0
        stage = "Sözlerin duygusu sahnelere çevriliyor (0/$all)…"
        val plain = Planner.writeMissing({ p, read -> askText(p, read).let { who += it.second; it.first } },
            songTitle, style, extraPrompt, aspect, lines, scenes, bible, mood, if (cast.refPath != null) Planner.castBlock(cast.refLook) else "") { b, part ->
            bible = b; done += part.size
            stage = "Sözlerin duygusu sahnelere çevriliyor (${done.coerceAtMost(all)}/$all)…"
            val by = part.associateBy { it.id }
            scenes = scenes.map { s -> by[s.id]?.let { s.copy(prompt = it.prompt, motion = it.motion, person = it.person) } ?: s }
            persist()
        }
        if (who.isNotEmpty()) note("Metin: ${who.joinToString(", ")}")
        if (plain > 0) { note("Yedek tarif: $plain sahne"); notice = "$plain sahne basit tarifle çiziliyor: metin servisleri şu an yanıt vermedi" }
    }

    /** Referanstaki kişinin görünüşünü bir kez yazıya döker (yalnız Cloudflare'e sorulur); olmazsa tarifler görünüşten söz etmez. */
    private suspend fun readReference() {
        val path = cast.refPath ?: return
        if (cast.refLook.isNotBlank() || scenes.none { Planner.needsPrompt(it, style, extraPrompt) }) return
        stage = "Referans görseldeki karakter inceleniyor…"
        val jpg = withContext(Dispatchers.IO) { smallJpeg(path, 768) }
        extra(listOf(Providers.cfText)) { pr ->
            ai.look(pr, listOf(0 to jpg), Planner.LOOK_PROMPT.trim()) { org.json.JSONObject(GeminiCloud.cleanJson(it)).getString("look").trim().take(400) }
        }?.first?.let { if (cast.refPath == path) { cast = cast.copy(refLook = it); persist() } }
    }

    /** Karakteri çizip onaya sunar. false: örnek kabul eden servis şu an yok, üretim karakter örneği olmadan sürer. */
    private suspend fun drawCharacter(again: Boolean = false): Boolean {
        if (cast.drawnPath != null && !again) return true
        stage = "Klibin karakteri çiziliyor…"
        val f = File(work, "karakter_${System.currentTimeMillis()}.jpg")
        try { images.generate(Planner.characterPrompt(bible, style), 832, 1216, (1..999_999).random(), f, only = Providers.flux2) }
        catch (e: Offline) { throw e }
        catch (e: ServicesDown) { if (again) throw Tell("Karakter şu an yeniden çizilemedi: ${prefs.problem(Providers.flux2) ?: "servis yanıt vermedi"}. Eldekiyle sürdürebilirsin."); notice = "Karakter örneği çizilemedi, sahnelerde benzerlik düşebilir"; return false }
        catch (e: ItemFailed) { if (again) throw Tell("Karakter yeniden çizilemedi: servis ${e.trouble.text}. Eldekiyle sürdürebilirsin."); notice = "Karakter örneği çizilemedi, sahnelerde benzerlik düşebilir"; return false }
        cast.drawnPath?.let { File(it).delete() }
        cast = cast.copy(drawnPath = f.path, drawnOk = false); persist()
        WorkService.tell(ctx, "Klibinin karakteri hazır, onayını bekliyor")
        return true
    }

    fun approveCharacter() { if (busy) return; cast = cast.copy(drawnOk = true); persist(); continueWork() }
    fun redrawCharacter() { launchWork { images.reset(); drawCharacter(again = true) } }
    /** "Aynı karakter" kutusu; üretim sırasında kapatılırsa sahneler örneksiz çizilir. */
    fun keepSame(on: Boolean) { if (busy) return; cast = cast.copy(same = on); persist() }
    fun skipCharacter() { keepSame(false); continueWork() }

    /** go: karakter onayı beklenirken verildi, üretim hemen bu görselle sürsün. */
    fun setReference(uri: Uri, go: Boolean = false) { launchWork(long = go) {
        stage = "Referans görsel hazırlanıyor…"
        val f = File(work, "referans_${System.currentTimeMillis()}.jpg")
        try { withContext(Dispatchers.IO) { PhotoImport.toJpeg(ctx, uri, f) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
            f.delete(); throw Tell("Bu görsel açılamadı, başka bir görsel seç.")
        }
        cast = cast.copy(refPath = f.path, refLook = "")
        recast(); persist()
        if (go) produce()
    } }
    fun clearReference() { if (busy) return; cast = cast.copy(refPath = null, refLook = ""); recast(); persist() }

    /** Karakter değişti: henüz çizilmemiş sahnelerin tarifi yeni karaktere göre yeniden yazılır, çizilmiş olanlara dokunulmaz. */
    private fun recast() {
        if (fresh || scenes.isEmpty()) return
        bible = ""; scenes = scenes.map { if (it.imagePath == null) it.copy(prompt = "") else it }
    }

    /** Çizime eklenecek karakter örneği (512 pikselden küçük JPEG). */
    private suspend fun anchorJpeg(): ByteArray? {
        val p = cast.anchor ?: return null
        anchorCache?.let { if (it.first == p) return it.second }
        return withContext(Dispatchers.IO) {
            runCatching {
                val src = smallJpeg(p, 504).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                val k = 504f / maxOf(src.width, src.height)
                val b = if (k < 1) Bitmap.createScaledBitmap(src, (src.width * k).toInt().coerceAtLeast(1), (src.height * k).toInt().coerceAtLeast(1), true) else src
                java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
            }.getOrNull()
        }?.also { anchorCache = p to it }
    }
    private var anchorCache: Pair<String, ByteArray>? = null

    /** Görselleri birkaç koldan çizer. Aksayan sahneler kısa aradan sonra bir kez daha, sade tarifle denenir; servis kalmadıysa nedenini söyleyip durur. */
    private suspend fun drawImages(ids: List<Int>) {
        var left = ids.filter { id -> scenes.any { it.id == id && !(it.userPhoto && it.imagePath != null) } }
        val total = left.size
        if (total == 0) return
        var done = 0
        for (round in 0..1) {
            images.reset()
            val queue = ArrayDeque(left); val failed = mutableListOf<Int>(); var down: ServicesDown? = null
            stage = "Sahneler çiziliyor ($done/$total)…"
            coroutineScope {
                repeat(ImageGen.PARALLEL) {
                    launch {
                        while (down == null) {
                            val id = queue.removeFirstOrNull() ?: break
                            val s = scenes.firstOrNull { it.id == id } ?: continue
                            update(id) { it.copy(status = SceneStatus.WORKING, error = null) }
                            try {
                                // geri çevrilen tarif ikinci turda sade tarifle denenir
                                makeImage(s, if (round == 1 && s.error == Trouble.REFUSED.text) Planner.fallbackPrompt(s, style, extraPrompt) else s.prompt, seed = 1000 + id + round * 31)
                                done++; progress = done / total.toFloat(); stage = "Sahneler çiziliyor ($done/$total)…"
                            } catch (e: CancellationException) { throw e
                            } catch (e: ServicesDown) {
                                down = e; failed += id; update(id) { it.copy(status = if (it.imagePath != null) SceneStatus.FAILED else SceneStatus.PENDING) }
                            } catch (e: Exception) {
                                failed += id; update(id) { it.copy(status = SceneStatus.FAILED, error = if (e is ItemFailed) e.trouble.text else "çizilemedi") }
                            }
                        }
                    }
                }
            }
            left = (failed + queue).sorted()
            if (left.isEmpty()) {
                val other = scenes.count { it.id in ids && it.person && it.source.isNotEmpty() && !it.source.startsWith(Providers.flux2.name) }
                if (cast.anchor != null && other > 0) notice = "$other sahne yedek modelle çizildi, karakter benzerliği düşebilir"
                return
            }
            val gone: ServicesDown? = down
            if (gone is Offline) throw gone
            if (gone != null && (round == 1 || !gone.temporary || prefs.active(Kind.IMAGE).isEmpty()))
                throw ServicesDown("Kalan ${left.size} sahne için şu an çalışan görsel servisi yok.\n\n${explain(Providers.drawing)}\n\n" +
                    "Hazır sahneler duruyor. Servis açılınca \"Eksik sahneleri tamamla\"ya bas ya da Ayarlar'dan başka bir servis ekle.", false)
            if (round == 0) { stage = "${left.size} sahne az sonra bir kez daha denenecek…"; delay(if (gone != null) 20_000 else 3_000) }
        }
        notice = "${left.size} sahne çizilemedi; yeniden deneyebilir ya da kendi görselini koyabilirsin"
    }

    /** Sahnenin görselini üretir; yeni görsel gelmeden eskisi silinmez. */
    private suspend fun makeImage(s: Scene, prompt: String, seed: Int, freeOnly: Boolean = false) {
        val f = File(work, "scene_${s.id}_${System.currentTimeMillis()}.jpg")
        val ref = if (s.person) anchorJpeg() else null
        val src = images.generate(Planner.finalPrompt(s.copy(prompt = prompt), bible, style, aspect, anchored = ref != null), aspect.w, aspect.h, seed, f, freeOnly, ref)
        dropFiles(s)
        update(s.id) { it.copy(imagePath = f.path, status = SceneStatus.DONE, source = src, framesDir = null, error = null, checked = false, approved = false, subjectL = -1, subjectR = -1) }
    }

    /** Görsel okuyabilen servis sahnelere bakar; yazı çıkan ya da başı kesilen sahneler sınırlı sayıda yeniden üretilir. Servis yoksa atlanır. */
    private suspend fun auditImages() {
        val ids = scenes.filter { it.imagePath != null && it.status == SceneStatus.DONE && !it.userPhoto && !it.checked && !it.approved }.map { it.id }
        if (ids.isEmpty() || prefs.ready(Providers.looking).none { !it.paid }) return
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
                catch (e: CancellationException) { throw e } catch (e: ServicesDown) { break } catch (e: Exception) { /* eski görsel kalır */ }
            }
            if (made.isEmpty()) break
            budget -= made.size; renewed += made.size
            made.forEach { bad.remove(it) }
            bad.putAll(lookAt(made))
        }
        bad.forEach { (id, issue) -> update(id) { it.copy(checked = true, error = "Denetim: ${issue.label}; istersen yenile") } }
        val looked = scenes.count { it.id in ids && it.checked }
        if (looked > 0 && notice?.contains("benzerliği") != true) notice = "Görsel denetimi: $looked sahneye bakıldı" + (if (renewed > 0) ", $renewed yenileme yapıldı" else ", sorun yok".takeIf { bad.isEmpty() }.orEmpty()) +
            (if (bad.isNotEmpty()) ", ${bad.size} sahne kusurlu kaldı" else "") + (if (looked < ids.size) ", ${ids.size - looked} sahneye bakılamadı" else "")
    }

    /** Görselleri toplu denetler: temizleri işaretler, kusurluları döndürür; servis durursa kalanlar bakılmadan geçilir. */
    private suspend fun lookAt(ids: List<Int>): Map<Int, SceneAudit.Issue> {
        val bad = LinkedHashMap<Int, SceneAudit.Issue>()
        var n = 0
        for (chunk in ids.chunked(SceneAudit.BATCH)) {
            stage = "Görseller denetleniyor (${n + chunk.size}/${ids.size})…"; n += chunk.size
            val imgs = withContext(Dispatchers.IO) { chunk.mapNotNull { id -> scenes.firstOrNull { it.id == id }?.imagePath?.let { id to smallJpeg(it, 768) } } }
            val res = try { extra(Providers.looking) { pr -> ai.look(pr, imgs, SceneAudit.PROMPT.trim()) { SceneAudit.parse(it, chunk) to SceneAudit.subjects(it, chunk) } }?.first } catch (e: Offline) { null } ?: break
            res.second.forEach { (id, at) -> update(id) { it.copy(subjectL = at.first, subjectR = at.second) } }
            res.first.forEach { (id, issue) -> if (issue == null) update(id) { it.copy(checked = true) } else bad[id] = issue }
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
                fails++; update(id) { it.copy(error = "video yapılamadı: ${Trouble.of(e).text}") }
                if (fails >= 3 && fails == n) { error = "${pr.name} ${Trouble.of(e).text}. Sahneler hareketli görsel olarak kalacak."; return }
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

    private fun update(id: Int, f: (Scene) -> Scene) { scenes = scenes.map { if (it.id == id) f(it) else it }; persist() }

    // ---------- sahne düzenleme ----------
    fun regenerate(id: Int, prompt: String? = null) {
        launchWork {
            update(id) { it.copy(userPhoto = false, prompt = prompt ?: it.prompt) }
            prefs.secondChance(); writers.reset()
            if (scenes.any { it.id == id && it.prompt.isBlank() }) writePrompts()
            drawImages(listOf(id)) // denetlenmez: kullanıcı sonucu kendisi görüyor
            update(id) { it.copy(checked = true) }
            makeVideos(listOf(id))
        }
    }
    fun editPrompt(id: Int, p: String) = regenerate(id, p)
    fun setPhoto(id: Int, uri: Uri) { launchWork(long = false) {
        stage = "Görsel yerleştiriliyor…"
        val f = File(work, "photo_${id}_${System.currentTimeMillis()}.jpg")
        try { withContext(Dispatchers.IO) { PhotoImport.toJpeg(ctx, uri, f) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
            f.delete(); throw Tell("Bu görsel açılamadı, başka bir görsel seç.") // eski görsel yerinde kalır
        }
        scenes.firstOrNull { it.id == id }?.let { dropFiles(it) }
        update(id) { it.copy(imagePath = f.path, framesDir = null, userPhoto = true, status = SceneStatus.DONE, source = "Senin görselin", error = null, approved = false, subjectL = -1, subjectR = -1) }
    } }

    // ---------- onay: yalnız onaylanan görseller telefonun görünen klasörüne yazılır ----------
    private fun fileName(s: Scene, ext: String) = "sahne_%02d.%s".format(s.id + 1, ext)
    val folderLabel get() = "Download/SozMuzikKlipAI/${ProjectStore.folder(songTitle)}"
    fun approve(id: Int) = approve(listOf(id))
    fun approveAll() = approve(scenes.map { it.id })
    private fun approve(ids: List<Int>) {
        if (busy) { notice = "Önce süren iş bitsin ya da durdur"; return }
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
        if (busy) { notice = "Önce süren iş bitsin ya da durdur"; return }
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
        launchWork {
            screen = Screen.EXPORT; outputs = emptyList(); shown = 0; writeSocial()
            val kinds = if (both && aspect == Aspect.LANDSCAPE) listOf(Aspect.LANDSCAPE, Aspect.PORTRAIT) else listOf(aspect)
            try {
                val v = File(ctx.cacheDir, "v.mp4"); val a = File(ctx.cacheDir, "a.m4a"); val out = File(ctx.cacheDir, "klip.mp4")
                stage = "Ses hazırlanıyor…"
                withContext(Dispatchers.Default) { AudioTools.transcodeToAac(songFile.path, a, an.durationMs * 1000) }
                for ((k, kind) in kinds.withIndex()) {
                    stage = if (kinds.size == 1) "Video çiziliyor…" else "${k + 1}/2: ${if (k == 0) "YouTube" else "Reels ve TikTok"} videosu çiziliyor…"
                    withContext(Dispatchers.Default) {
                        VideoRenderer(kind, scenes, lines, an, songTitle, karaoke)
                            .render(v, { progress = (k + it * 0.95f) / kinds.size }, { !isActive })
                        AudioTools.mux(v, a, out)
                    }
                    outputs = outputs + (kind to withContext(Dispatchers.IO) { saveToGallery(out, kind) })
                    v.delete(); progress = (k + 1f) / kinds.size
                }
                a.delete()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { throw Tell((if (outputs.isEmpty()) "Video oluşturulamadı. " else "İlk video hazır ama ikincisi oluşturulamadı. ") + plain(e)) }
        }
    }

    /** Paylaşım metni ayrı, sessiz bir iştir: gecikirse ya da olmazsa videoyu ve düğmeleri bekletmez. */
    private fun writeSocial() {
        socialJob?.cancel(); social = null
        val prompt = Planner.socialPrompt(songTitle, lines)
        socialJob = viewModelScope.launch {
            social = try { Failover({ prefs.ready(Providers.writing) }, { emptyList() }).run(0) { pr -> ai.text(pr, prompt, json = false) { it } }.first.replace("**", "").trim() }
                catch (e: ServicesDown) { null } catch (e: ItemFailed) { null }
        }
    }

    private fun saveToGallery(f: File, kind: Aspect): Uri {
        val name = "SozMuzikKlip_${songTitle.take(30).replace(Regex("[^\\p{L}\\p{N}]+"), "_")}_${kind.label.replace(':', 'x')}_${System.currentTimeMillis() / 1000}.mp4"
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

    /** Arayüzden geri gitme: iş sürüyorsa önce onay sorulur (App içinde atanır). */
    var goBack: (Screen) -> Unit = { screen = it }
}
