package com.virtus.sozklip

import android.content.ContentValues
import android.content.Intent
import android.graphics.*
import android.media.ExifInterface
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.util.Base64
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.virtus.sozklip.ai.NetHook
import com.virtus.sozklip.data.*
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/** Dört adımı gerçek ekranda düğmelere basarak geçer ve her ekranın görüntüsünü alır. */
@RunWith(AndroidJUnit4::class)
class AkisTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val dev = UiDevice.getInstance(inst)
    private val app = inst.targetContext
    private val out = File(app.getExternalFilesDir(null), "ekran").apply { mkdirs() }

    private fun shot(name: String) {
        Thread.sleep(900)
        inst.uiAutomation.takeScreenshot()?.let { b -> File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
    /** Yavaş sanal cihazda sistemin "yanıt vermiyor" penceresi araya girerse "Bekle"ye basar. */
    private fun calm() { if (android.os.Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache(); dev.findObject(By.res("android:id/aerr_wait"))?.let { it.click(); Thread.sleep(800) } }
    private fun find(text: String, ms: Long = 15_000): UiObject2 { waitUntil(ms) { calm(); dev.hasObject(By.textContains(text)) }; return found(text) }
    private fun found(text: String): UiObject2 = dev.findObject(By.textContains(text))
        ?: run { shot("hata"); throw AssertionError("ekranda yok: $text") }
    private fun tap(text: String) { find(text).click(); Thread.sleep(500) }
    private fun waitUntil(ms: Long, ok: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { if (ok()) return true; Thread.sleep(300) }; return ok() }
    private fun ui(block: () -> Unit) = inst.runOnMainSync(block)

    private fun song(sec: Int): File {
        val rate = 22050; val n = rate * sec
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) { val beat = (i % (rate / 2)) / (rate / 2f); b.putShort((sin(2 * PI * 220 * i / rate) * 12000 * (1 - beat)).toInt().toShort()) }
        return File(app.filesDir, "Deniz Feneri.wav").apply { writeBytes(b.array()) }
    }
    private fun picture(i: Int): String {
        val b = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val hue = (i * 37 % 360).toFloat()
        p.shader = LinearGradient(0f, 0f, 0f, 720f, Color.HSVToColor(floatArrayOf(hue, .7f, .35f)), Color.HSVToColor(floatArrayOf((hue + 50) % 360, .6f, .95f)), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 1280f, 720f, p); p.shader = null
        p.color = Color.argb(230, 255, 240, 210); c.drawCircle(300f + i * 70 % 700, 260f, 80f, p)
        p.color = Color.argb(255, 20, 14, 34); c.drawPath(Path().apply { moveTo(0f, 720f); lineTo(0f, 560f); lineTo(380f, 400f); lineTo(760f, 580f); lineTo(1040f, 440f); lineTo(1280f, 600f); lineTo(1280f, 720f); close() }, p)
        return File(app.filesDir, "ornek_$i.jpg").apply { outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }.path
    }

    private fun tapExact(text: String) { waitUntil(15_000) { calm(); dev.hasObject(By.text(text)) }; (dev.findObject(By.text(text)) ?: run { shot("hata"); throw AssertionError("ekranda yok: $text") }).click(); Thread.sleep(500) }
    /** Telefonun görünen Download/SozMuzikKlipAI klasöründeki dosyalar. */
    private fun visible(): List<String> = app.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads.DISPLAY_NAME),
        "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?", arrayOf("Download/SozMuzikKlipAI/%"), null)!!.use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
    private fun jpgs() = visible().count { it.endsWith(".jpg") }
    private fun toGallery(name: String, f: File) {
        val r = app.contentResolver
        val u = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg") })!!
        r.openOutputStream(u)!!.use { it.write(f.readBytes()) }
    }

    /** Servislerin taklidi: gerçek anahtar olmadan takılan, aksayan ve hakkı dolan servisler denenir. */
    private inner class Fake : Interceptor {
        @Volatile var hang = true          // Gemini Flash hiç yanıt vermez
        @Volatile var quota = 3            // Cloudflare bu kadar görselden sonra "günlük hak doldu" der
        val hung = AtomicInteger(); val dropped = AtomicInteger(); val drawn = AtomicInteger(); val refused = AtomicInteger(); val anchored = AtomicInteger(); val characters = AtomicInteger()
        override fun intercept(chain: Interceptor.Chain): Response {
            val q = chain.request(); val url = q.url.toString()
            val body = Buffer().also { q.body?.writeTo(it) }.readUtf8()
            fun say(code: Int, text: String) = Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(code).message("x").body(text.toResponseBody("application/json".toMediaType())).build()
            fun gemini(t: String) = say(200, JSONObject().put("candidates", JSONArray().put(JSONObject().put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))))).toString())
            Thread.sleep(250)
            return when {
                "gemini-flash-latest:" in url -> {
                    if (!hang) return say(503, "{\"error\":{\"message\":\"The model is overloaded\"}}")
                    hung.incrementAndGet()
                    while (!chain.call().isCanceled()) Thread.sleep(50)
                    dropped.incrementAndGet(); throw java.io.IOException("Canceled")
                }
                "gemini-3.5-flash-lite:" in url -> {
                    val p = body.replace("\\n", "\n").replace("\\\"", "\"")
                    gemini(when {
                        "find when each lyric line" in p -> (0 until 6).joinToString(",", "[", "]") { """{"i":$it,"s":${4 + it * 6},"e":${9 + it * 6}}""" }
                        "as a music video director" in p -> """{"summary":"A calm sea ballad.","tempo":"slow","sections":[{"s":0,"e":48,"type":"verse","mood":"longing","energy":4}]}"""
                        "Scenes to direct" in p -> Regex("(?m)^#(\\d+) ").findAll(p).joinToString(",", """{"bible":"A woman in a red coat by the sea","scenes":[""", "]}") { """{"i":${it.groupValues[1]},"prompt":"scene number ${it.groupValues[1]} a woman walks along the shore","motion":"zoom_in","person":${it.groupValues[1] != "2"}}""" }
                        "quality checker" in p -> Regex("Image #(\\d+)").findAll(p).joinToString(",", "[", "]") { """{"i":${it.groupValues[1]},"text":false,"head":false,"l":17,"r":31}""" }
                        else -> "Başlık: Deniz Feneri"
                    })
                }
                "api.groq.com" in url -> say(429, "{\"error\":{\"message\":\"Rate limit reached on requests per day (RPD). Please try again in 7m12s. https://console.groq.com/settings/billing\"}}")
                "whisper" in url -> say(500, "{\"errors\":[{\"message\":\"internal error\"}]}")
                "flux-2-klein-4b" in url -> {
                    if ("Character reference picture" in body) { characters.incrementAndGet(); return say(200, JSONObject().put("result", JSONObject().put("image", Base64.encodeToString(File(picture(8)).readBytes(), Base64.NO_WRAP))).toString()) }
                    val wide = Regex("name=\"width\"[\\s\\S]*?\\r\\n\\r\\n1360\\r\\n").containsMatchIn(body)
                    val ref = "name=\"input_image_0\"" in body; val two = "scene number 2 " in body
                    if (!wide || ref == two) return say(400, "{\"errors\":[{\"message\":\"test: beklenmeyen istek\"}]}")
                    if (ref) anchored.incrementAndGet()
                    val n = Regex("scene number (\\d+)").find(body)?.groupValues?.get(1)?.toInt()
                    if (n == 1 && refused.getAndIncrement() == 0) return say(400, "{\"errors\":[{\"message\":\"Input prompt flagged\"}]}")
                    if (drawn.get() >= quota) return say(429, "{\"errors\":[{\"message\":\"you have used up your daily free allocation of 10,000 neurons\"}]}")
                    drawn.incrementAndGet()
                    say(200, JSONObject().put("result", JSONObject().put("image", Base64.encodeToString(File(picture(n ?: 1)).readBytes(), Base64.NO_WRAP))).toString())
                }
                else -> say(404, "{}")
            }
        }
    }

    @Test fun akis() {
        val net = Fake(); NetHook.tap = net
        lateinit var act: MainActivity
        fun open() { act = inst.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity }
        open()
        var vm = ViewModelProvider(act)[AppViewModel::class.java]
        // yavaş sanal cihazda sistemin "yanıt vermiyor" penceresi araya girebilir
        waitUntil(60_000) { dev.findObject(By.res("android:id/aerr_wait"))?.click(); dev.hasObject(By.textContains("Şarkını seç")) }
        find("Şarkını seç"); shot("1-sarki-bos")

        ui { vm.pickSong(Uri.fromFile(song(48))) }
        assertTrue("şarkı okunamadı: ${vm.error}", waitUntil(30_000) { vm.songDurationMs > 0 && !vm.busy })
        ui {
            listOf("gemini", "groq", "cloudflare").forEach { vm.prefs.setKey(Providers.byId(it), "deneme") }; vm.prefs.setExtra(Providers.byId("cloudflare"), "hesap")
            vm.songTitle = "Deniz Feneri"
            vm.lyricsText = "[Nakarat]\nGece iner kıyıya usulca\nBir fener yanar uzakta\nDalga sesi taşır adını\nBen beklerim ışığında\nRüzgâr döner sabaha karşı\nYol açılır maviye doğru"
        }
        find("6 satır"); shot("2-sarki-dolu")
        tap("Devam"); find("Nerede paylaşacaksın"); shot("3-tarz")
        tap("Neon"); assertEquals(3, vm.styleIdx)
        tap("Reels"); assertEquals(Aspect.PORTRAIT, vm.aspect)
        tap("İkisi de"); tap("Sinematik"); assertEquals(0, vm.styleIdx); assertTrue(vm.both && vm.aspect == Aspect.LANDSCAPE)
        // referans görsel ver, kaldır; kutu yalnız referans yokken görünür
        dev.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 2f); dev.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.5f); find("Tüm görsellerde aynı karakter"); shot("3b-ayni-karakter"); assertTrue(vm.cast.same)
        ui { vm.setReference(Uri.fromFile(File(picture(8)))) }; assertTrue(waitUntil(8_000) { !vm.busy && vm.cast.refPath != null })
        find("Kaldır"); shot("3c-referans"); assertFalse(dev.hasObject(By.textContains("Tüm görsellerde")))
        tap("Kaldır"); find("Tüm görsellerde aynı karakter"); assertNull(vm.cast.refPath)

        tap("Klibi hazırla"); assertTrue(waitUntil(10_000) { vm.screen == Screen.SCENES })

        // 1) servis yanıt vermezken durdur, hemen yeniden başlat: ikinci iş kilitlenmemeli
        assertTrue("Gemini'ye hiç gidilmedi", waitUntil(60_000) { net.hung.get() > 0 }); shot("4-bekliyor")
        tapExact("Durdur"); find("İş sürüyor"); dev.findObjects(By.text("Durdur")).last().click()
        assertTrue("durmadı", waitUntil(5_000) { !vm.busy })
        assertTrue("takılan bağlantı kesilmedi", waitUntil(3_000) { net.dropped.get() == net.hung.get() })
        find("Kaldığı yerden sürdür"); shot("4b-durduruldu")
        net.hang = false
        tap("Kaldığı yerden sürdür"); Thread.sleep(1500)
        assertTrue("yeni iş çalışmıyor: ${vm.notice}", vm.busy && vm.running); assertTrue("Durdur düğmesi yok", dev.hasObject(By.text("Durdur")))

        // karakter önce çizilir ve onay bekler; onaydan sonra sahneler onu örnek alır
        assertTrue("karakter sorulmadı: ${vm.stage} ${vm.error}", waitUntil(90_000) { vm.askCharacter }); find("Klibin karakteri bu olsun mu"); shot("4b2-karakter-onayi")
        assertEquals(0, net.drawn.get()); tap("Yeniden çiz"); assertTrue(waitUntil(20_000) { net.characters.get() == 2 && vm.askCharacter })
        tap("Bu karakterle devam et")

        // 2) görsel hakkı yarıda dolar: neden açıkça söylenir, hazır sahneler durur
        assertTrue("iş bitmedi: ${vm.stage}", waitUntil(120_000) { !vm.busy })
        find("bugünkü hakkı doldu"); shot("4c-hak-doldu"); println("AKIS hak doldu iletisi: ${vm.error}")
        assertEquals(3, vm.scenes.count { it.imagePath != null }); assertFalse(vm.scenes[2].person); assertTrue(vm.scenes.all { it.prompt.startsWith("scene number") })
        val kept = vm.scenes.mapNotNull { it.imagePath }; val total = vm.scenes.size
        tapExact("Tamam"); find("Eksik sahneleri tamamla"); shot("4d-yarim")
        dev.findObject(By.desc("Ayarlar")).click(); find("Ücretsiz servisler"); Thread.sleep(1500); shot("4e-ayarlar-hak-doldu"); dev.pressBack()

        // 3) uygulama kapanıp açılır, hak yenilenir: aynı düğme yalnız eksikleri tamamlar
        Thread.sleep(1500); inst.runOnMainSync { act.finish() }; Thread.sleep(1500); open()
        vm = ViewModelProvider(act)[AppViewModel::class.java]
        find("yarım kaldı"); shot("4f-yeniden-acildi"); assertTrue(waitUntil(20_000) { !vm.busy }); net.quota = 999
        tap("Son projeye dön"); tap("Eksik sahneleri tamamla")
        assertTrue("tamamlanmadı: ${vm.stage}", waitUntil(120_000) { !vm.busy && vm.scenes.all { it.imagePath != null } })
        assertNull(vm.error); assertEquals(total, vm.scenes.size); assertTrue("hazır sahneler yeniden çizilmiş", vm.scenes.mapNotNull { it.imagePath }.containsAll(kept))
        assertTrue("karakter örneği gitmedi: ${net.anchored.get()}", net.anchored.get() >= total - 2); assertEquals(2, net.characters.get())
        assertTrue(vm.scenes.all { it.subjectL == 17 && it.subjectR == 31 })
        println("AKIS cizilen=${net.drawn.get()}/$total geri cevrilen=${net.refused.get()} bilgi=${vm.notice} motor=${vm.engineInfo}")
        find("sahne hazır"); shot("5-sahneler")
        assertEquals("onaysız görsel klasöre yazılmış: ${visible()}", 0, visible().size)

        // tam ekran inceleme, yakınlaştırma, tarif
        tap("Gece iner"); find("Yeniden çiz"); shot("6-tam-ekran")
        fun doubleTap() {
            val c = dev.findObject(By.desc("Sahne görseli")).visibleCenter; val t = SystemClock.uptimeMillis()
            for ((k, a) in listOf(0L to MotionEvent.ACTION_DOWN, 30L to MotionEvent.ACTION_UP, 130L to MotionEvent.ACTION_DOWN, 160L to MotionEvent.ACTION_UP)) {
                val wait = t + k - SystemClock.uptimeMillis(); if (wait > 0) Thread.sleep(wait)
                val e = MotionEvent.obtain(t + if (k < 100) 0 else 130, t + k, a, c.x - 150f, c.y - 60f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                inst.uiAutomation.injectInputEvent(e, true); e.recycle()
            }
            Thread.sleep(700)
        }
        doubleTap(); shot("6b-yakin"); println("AKIS yakinken dugmeler duruyor: ${dev.hasObject(By.text("Tarif"))}"); doubleTap()
        dev.findObject(By.desc("Sahne görseli")).pinchOpen(0.6f); shot("6b-iki-parmak"); doubleTap(); shot("6b-geri")
        if (!dev.hasObject(By.text("Tarif"))) { dev.pressBack(); Thread.sleep(600) }
        tapExact("Tarif"); find("Bu tarifle çiz"); dev.pressBack(); Thread.sleep(600)
        if (dev.hasObject(By.textContains("Bu tarifle"))) { dev.pressBack(); Thread.sleep(600) }

        // değiştir: galeri ve dosya yöneticisi gerçekten açılıp seçiliyor mu
        toGallery("secilecek.jpg", File(picture(5)))
        val id = vm.scenes.first { it.lyrics.contains("Gece iner") }.id
        fun img() = vm.scenes.first { it.id == id }.imagePath
        tapExact("Değiştir"); find("Dosyalardan seç"); shot("6c-degistir")
        var before = img(); tap("Galeriden seç"); Thread.sleep(4000); shot("6d-galeri")
        (dev.findObject(By.descContains("Photo taken")) ?: dev.findObject(By.res(java.util.regex.Pattern.compile(".*icon_thumbnail"))))?.click()
        println("AKIS galeriden secildi: " + waitUntil(8000) { img() != before && !vm.busy })
        repeat(3) { if (!dev.hasObject(By.text("Yeniden çiz"))) { dev.pressBack(); Thread.sleep(1200) } }
        before = img(); tapExact("Değiştir"); tap("Dosyalardan seç"); Thread.sleep(4000); shot("6e-dosyalar")
        (dev.findObject(By.textContains("secilecek")) ?: dev.findObject(By.res(java.util.regex.Pattern.compile(".*documentsui:id/(item_root|icon_thumb|thumbnail)"))))?.click()
        println("AKIS dosyadan secildi: " + waitUntil(8000) { img() != before && !vm.busy })
        repeat(3) { if (!dev.hasObject(By.text("Yeniden çiz"))) { dev.pressBack(); Thread.sleep(1200) } }
        // yan çekilmiş telefon fotoğrafı dik gelmeli
        val side = File(app.filesDir, "yan.jpg").apply { writeBytes(File(picture(6)).readBytes()) }
        ExifInterface(side.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "6"); saveAttributes() }
        before = img(); ui { vm.setPhoto(id, Uri.fromFile(side)) }; assertTrue(waitUntil(8000) { img() != before && !vm.busy })
        BitmapFactory.decodeFile(img()).let { assertTrue("yön yanlış ${it.width}x${it.height}", it.height > it.width) }
        // bozuk dosyada eski görsel kalır
        before = img(); ui { vm.setPhoto(id, Uri.fromFile(File(app.filesDir, "bozuk.jpg").apply { writeText("x") })) }
        assertTrue(waitUntil(8000) { vm.error != null }); assertEquals(before, img()); ui { vm.error = null }; Thread.sleep(500)
        ui { vm.setPhoto(id, Uri.fromFile(File(picture(7)))) }; assertTrue(waitUntil(8000) { img() != before && !vm.busy }); shot("6f-degisti")
        assertEquals(0, visible().size)

        // onay: önce tek sahne, sonra hepsi
        tapExact("Onayla"); assertTrue("tek onay: ${visible()}", waitUntil(8000) { jpgs() == 1 })
        dev.findObject(By.desc("Kapat")).click(); find("Kalanları onayla"); shot("6g-biri-onayli")
        tap("Kalanları onayla"); assertTrue("hepsi: ${visible()}", waitUntil(15_000) { jpgs() == vm.scenes.size }); assertTrue("sahneler.txt" in visible())
        find("Videoyu oluştur"); shot("6h-hepsi-onayli")

        tap("Videoyu oluştur"); assertTrue(waitUntil(5_000) { vm.screen == Screen.EXPORT }); Thread.sleep(2500); shot("7-video-hazirlaniyor")
        waitUntil(600_000) { !vm.busy }
        println("AKIS video: ${vm.outputUri} hata=${vm.error}")
        assertNotNull("video çıkmadı: ${vm.error}", vm.outputUri)
        assertEquals(listOf(Aspect.LANDSCAPE, Aspect.PORTRAIT), vm.outputs.map { it.first })
        for ((a, u) in vm.outputs) android.media.MediaMetadataRetriever().run { // iki video da doğru ölçüde ve tam boy
            setDataSource(app, u); val w = extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt(); val ms = extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            getFrameAtTime(7_000_000)?.let { b -> File(out, "9-kare-${a.name}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            release(); assertEquals(a.w, w); assertTrue("süre $ms", ms in 46_000..50_000)
        }
        find("paylaş"); shot("8-video"); tap("Reels, TikTok 9:16"); assertEquals(1, vm.shown); shot("8b-dik")

        // adım çubuğu, yeni klip ve son projeye dönüş
        val n = vm.scenes.size
        tap("Yeni klip yap"); find("Şarkını seç"); assertEquals("", vm.lyricsText)
        dev.pressBack(); find("Son projeye dön"); shot("9-baslangic")
        ui { vm.pickSong(Uri.fromFile(song(20))) }; assertTrue(waitUntil(20_000) { vm.songDurationMs in 1..25_000 && !vm.busy })
        tap("Son projeye dön"); assertTrue(waitUntil(20_000) { vm.screen == Screen.SCENES && !vm.busy })
        assertEquals(n, vm.scenes.size); assertEquals("Deniz Feneri", vm.songTitle); assertTrue(vm.songDurationMs > 40_000)

        dev.findObject(By.desc("Ayarlar")).click(); find("Ücretsiz servisler"); shot("10-ayarlar")
        tap("Google Gemini"); println("AKIS anahtar alani: " + waitUntil(8_000) { dev.hasObject(By.textContains("Anahtar sayfasını aç")) }); shot("11-ayarlar-anahtar")
        dev.pressBack(); find("Videoyu oluştur") // onaylar projeyle birlikte saklandı
        ui { vm.setPhoto(id, Uri.fromFile(File(picture(2)))) }
        assertTrue("onayı düşen görsel klasörde kaldı: ${visible()}", waitUntil(8000) { !vm.busy && jpgs() == n - 1 }); find("Kalanları onayla (1)")
        println("AKIS bitti")
    }
}
