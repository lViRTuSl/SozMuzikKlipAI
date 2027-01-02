package com.virtus.sozklip

import com.virtus.sozklip.ai.Limits
import com.virtus.sozklip.ai.Planner
import com.virtus.sozklip.ai.ItemFailed
import com.virtus.sozklip.ai.ServicesDown
import com.virtus.sozklip.ai.Trouble
import com.virtus.sozklip.ai.fetch
import com.virtus.sozklip.ai.SceneAudit
import com.virtus.sozklip.data.*
import com.virtus.sozklip.update.Release
import com.virtus.sozklip.update.Updater
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    // karakter: referans ya da onaylı çizim örnek olur; kişisiz sahneye karakter zorlanmaz; eski proje eskisi gibi sürer
    @Test fun character() {
        assertNull(Cast(drawnPath = "/k.jpg").anchor); assertTrue(Cast().needsDrawing); assertFalse(Cast(same = false).needsDrawing)
        assertEquals("/k.jpg", Cast(drawnPath = "/k.jpg", drawnOk = true).anchor)
        val ref = Cast(refPath = "/r.jpg", drawnPath = "/k.jpg", drawnOk = true); assertEquals("/r.jpg", ref.anchor); assertFalse(ref.needsDrawing)
        val plan = Planner.parsePlan("""{"bible":"B","scenes":[{"i":0,"prompt":"a","person":true},{"i":1,"prompt":"empty sea","person":false}]}""", listOf(Scene(0, 0, 1, ""), Scene(1, 1, 2, "")))
        assertTrue(plan.scenes[0].person); assertFalse(plan.scenes[1].person)
        val long = "She wears a red coat. ".repeat(80)
        val a = Planner.finalPrompt(plan.scenes[0], long, "s", Aspect.LANDSCAPE, anchored = true); val b = Planner.finalPrompt(plan.scenes[1], long, "s", Aspect.LANDSCAPE, anchored = true)
        assertTrue(a.startsWith(Planner.SAME_PERSON) && a.contains("red coat") && a.endsWith(Planner.NO_TEXT) && a.length <= Planner.MAX_PROMPT)
        assertTrue("image 0" !in b && "red coat" !in b && "without any people" in b && b.endsWith(Planner.NO_TEXT))
        assertTrue(Planner.castBlock("") in Planner.planPrompt("A", "s", "", Aspect.LANDSCAPE, emptyList(), plan.scenes, cast = Planner.castBlock("")))
        val snap = Snapshot("a", "b", 1, "", "", 0, Aspect.LANDSCAPE, true, "", "", emptyList(), listOf(plan.scenes[1].copy(subjectL = 20, subjectR = 40)), cast = ref, both = true)
        val back = ProjectJson.read(ProjectJson.write(snap)); assertEquals(ref, back.cast); assertTrue(back.both); assertEquals(snap.scenes[0], back.scenes[0])
        val old = ProjectJson.read("""{"scenes":[{"id":0,"s":0,"e":5,"prompt":"p"}]}"""); assertFalse(old.cast.same); assertFalse(old.both); assertTrue(old.scenes[0].person)
        assertEquals(mapOf(0 to (35 to 58), 1 to (50 to 50)), SceneAudit.subjects("""[{"i":0,"l":35,"r":58},{"i":1,"l":-1,"r":-1},{"i":2,"l":70,"r":20},{"i":3,"text":false}]""", listOf(0, 1, 2, 3)))
    }

    // istek durdurulunca bağlantı hemen kesilir; yanıt vermeyen servis süre sınırında bırakılır
    @Test fun fetchStops() {
        java.net.ServerSocket(0).use { srv -> // bağlantıyı kabul eder, hiç yanıt vermez
            val req = Request.Builder().url("http://127.0.0.1:${srv.localPort}/").build()
            runBlocking {
                val t0 = System.currentTimeMillis()
                val j = launch(Dispatchers.Default) { OkHttpClient().fetch(req, 60) }
                delay(400); j.cancelAndJoin()
                assertTrue(System.currentTimeMillis() - t0 < 5_000)
                val e = runCatching { OkHttpClient().fetch(req, 1) }.exceptionOrNull()!!
                assertEquals(Trouble.SLOW, Trouble.of(e))
            }
        }
    }

    // tarif yazımı: parça parça teslim edilir, atlanan sahne yeniden istenir, servis kalmazsa yedek tarif konur, hazır olanlara dokunulmaz
    @Test fun writeOnlyMissing() = runBlocking {
        val scenes = (0 until 23).map { Scene(it, it * 6000L, it * 6000L + 6000, "söz", prompt = if (it < 3) "hazır $it" else "") }
        fun answer(ids: List<Int>) = """{"bible":"B","scenes":[${ids.joinToString(",") { """{"i":$it,"prompt":"yeni $it","motion":"pan_up"}""" }}]}"""
        suspend fun go(from: List<Scene>, ask: (Int, List<Int>) -> String): Triple<List<Scene>, Int, Int> {
            var now = from; var n = 0
            val plain = Planner.writeMissing({ p, read -> val ids = Regex("(?m)^#(\\d+) ").findAll(p).map { it.groupValues[1].toInt() }.toList(); read(ask(n++, ids)) },
                "Ad", "stil", "", Aspect.LANDSCAPE, emptyList(), from, "", null) { _, part -> val by = part.associateBy { it.id }; now = now.map { by[it.id] ?: it } }
            return Triple(now, plain, n)
        }
        // ilk yanıtta bir sahne eksik: ikinci turda yalnız o sorulur
        val (all, plain, asks) = go(scenes) { n, ids -> answer(if (n == 0) ids.drop(1) else ids) }
        assertEquals(0, plain); assertEquals(3, asks); assertEquals("hazır 2", all[2].prompt); assertEquals("yeni 3", all[3].prompt); assertEquals("yeni 22", all[22].prompt)
        // ilk parçadan sonra bütün servisler durdu: yazılanlar kalır, sonrası yedek tarif
        val (half, left, _) = go(scenes) { n, ids -> if (n == 0) answer(ids) else throw ServicesDown("yok", false) }
        assertEquals(10, left); assertEquals("yeni 12", half[12].prompt); assertEquals(Planner.fallbackPrompt(half[13], "stil", ""), half[13].prompt)
        // kaldığı yerden: yalnız yedek tarifli sahneler yeniden yazdırılır
        val (done, rest, again) = go(half) { _, ids -> assertEquals((13..22).toList(), ids); answer(ids) }
        assertEquals(0, rest); assertEquals(1, again); assertEquals("yeni 12", done[12].prompt); assertEquals("yeni 13", done[13].prompt)
        // model baştan numaraladıysa sıraya göre eşlenir
        assertEquals("yeni 1", Planner.parsePlan(answer(listOf(0, 1)), scenes.subList(11, 13)).scenes[1].prompt)
        // parça geri çevrildiyse ötekiler sürer
        val (_, one, _) = go(scenes) { _, ids -> if (3 in ids) throw ItemFailed(Trouble.REFUSED) else answer(ids) }
        assertEquals(10, one)
    }

    // 3) dakikalık sınır günü kapatmasın, günlük kota kapatsın
    @Test fun limitsShortVsDay() {
        val groqTpm = "Rate limit reached for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Used 7000. Please try again in 7.5s."
        val groqRpd = "Rate limit reached for model `openai/gpt-oss-120b` on requests per day (RPD): Limit 1000, Used 1000."
        val gemMin = "Quota exceeded for metric: generate_content_free_tier_requests, quotaId: GenerateRequestsPerMinutePerProjectPerModel-FreeTier"
        val gemDay = "Quota exceeded for metric: generate_content_free_tier_requests, quotaId: GenerateRequestsPerDayPerProjectPerModel-FreeTier"
        assertEquals(Limits.Hit.SHORT, Limits.classify(429, groqTpm))
        assertEquals(Limits.Hit.DAY, Limits.classify(429, groqRpd))
        assertEquals(Limits.Hit.SHORT, Limits.classify(429, gemMin))
        assertEquals(Limits.Hit.DAY, Limits.classify(429, gemDay))
        assertEquals(Limits.Hit.DAY, Limits.classify(402, ""))
        assertEquals(Limits.Hit.DAY, Limits.classify(400, "Insufficient balance"))
        assertEquals(Limits.Hit.NONE, Limits.classify(500, "server error"))
        assertEquals(Limits.Hit.NONE, Limits.classify(401, "invalid api key"))
        assertEquals(7500L, Limits.cooldownMs(null, groqTpm))
        assertEquals(30_000L, Limits.cooldownMs("30", ""))
        assertEquals(60_000L, Limits.cooldownMs(null, "slow down"))
    }

    // 4) Whisper ayrı sayaç, aynı anahtar
    @Test fun whisperSeparateCounter() {
        val w = Providers.whisper
        assertNotEquals("groq", w.id)
        assertEquals("groq", w.keyFrom)
        assertEquals(Kind.TEXT, w.kind)
    }

    // 5) kadraj ve "yazı yok" talimatları kesilmez
    @Test fun promptKeepsRules() {
        val sc = Scene(0, 0, 5000, "söz", prompt = "a lonely woman on a cliff at dusk, wind in her hair, ".repeat(30))
        val p = Planner.finalPrompt(sc, "Bible: a woman in her thirties with long dark hair, red coat. ".repeat(40), "cinematic photo", Aspect.LANDSCAPE)
        assertTrue(p.length <= Planner.MAX_PROMPT)
        assertTrue(p.contains(Planner.FRAMING))
        assertTrue(p.endsWith(Planner.NO_TEXT))
        val short = Planner.finalPrompt(sc.copy(prompt = "a man walking"), "short bible", "style", Aspect.LANDSCAPE)
        assertTrue(short.contains("short bible") && short.startsWith("a man walking"))
        assertFalse(Planner.finalPrompt(sc.copy(prompt = "she sings \"kalbim kırıldı\" softly"), "", "s", Aspect.SQUARE).contains("kalbim"))
    }

    // görsel denetimi: yanıt okunur, sorulmayan numara atılır, eksik sahne "bakılmadı" kalır
    @Test fun auditParse() {
        val r = SceneAudit.parse("```json\n[{\"i\":3,\"text\":true,\"head\":false},{\"i\":4,\"text\":false,\"head\":true},{\"i\":5,\"text\":false,\"head\":false},{\"i\":99,\"text\":true}]\n```", listOf(3, 4, 5, 6))
        assertEquals(SceneAudit.Issue.TEXT, r[3]); assertEquals(SceneAudit.Issue.HEAD, r[4])
        assertTrue(r.containsKey(5) && r[5] == null)
        assertFalse(r.containsKey(6) || r.containsKey(99))
        assertEquals(4, SceneAudit.budget(3)); assertEquals(16, SceneAudit.budget(32))
        val sc = Scene(0, 0, 5000, "", prompt = SceneAudit.Issue.HEAD.hint + "a man on a hill")
        assertTrue(Planner.finalPrompt(sc, "", "s", Aspect.LANDSCAPE).startsWith("Wide full-body view"))
    }

    // şarkı dinleme: bölümler sahnelere işlenir, proje kaydında saklanır; dinleme yoksa istek eskisi gibi kalır
    @Test fun moodInPlan() {
        val m = SongMood.read(JSONObject("""{"summary":"A sad ballad.","tempo":"slow","sections":[{"s":0,"e":10,"type":"Intro","mood":"lonely","energy":2},{"s":10,"e":999,"type":"chorus","mood":"bursting longing","energy":14},{"s":50,"e":40}]}"""), 60_000)!!
        assertEquals(2, m.sections.size); assertEquals(60_000L, m.sections[1].endMs); assertEquals(10, m.sections[1].energy)
        val scenes = listOf(Scene(0, 0, 6000, ""), Scene(1, 9000, 15000, "söz"))
        val p = Planner.planPrompt("Ad", "stil", "", Aspect.LANDSCAPE, emptyList(), scenes, mood = m)
        assertTrue(p.contains("A sad ballad.") && p.contains("#0 0.0-6.0s [intro, energy 2, lonely]: (instrumental)") && p.contains("#1 9.0-15.0s [chorus, energy 10, bursting longing]: söz"))
        val plain = Planner.planPrompt("Ad", "stil", "", Aspect.LANDSCAPE, emptyList(), scenes)
        assertTrue(plain.contains("#1 9.0-15.0s: söz") && !plain.contains("heard in the audio"))
        assertNull(SongMood.read(JSONObject("{}"), 60_000))
        val snap = Snapshot("a", "b", 60_000, "", "", 0, Aspect.LANDSCAPE, true, "", "", emptyList(), scenes, m.copy(songBytes = 42))
        assertEquals(snap.mood, ProjectJson.read(ProjectJson.write(snap)).mood)
    }

    // 11) proje kaydı: geri okunur, yarıda kalan sahne yeniden denenebilir
    @Test fun projectRoundTrip() {
        val snap = Snapshot("a.mp3", "Başlık", 180_000, "söz 1\nsöz 2", "ekstra", 2, Aspect.PORTRAIT, false, "bible", "info",
            listOf(LyricLine("söz 1", 1000, 2000, listOf(longArrayOf(1000, 1500), longArrayOf(1500, 2000)))),
            listOf(Scene(0, 0, 6000, "söz 1", "p0", Motion.PAN_LEFT, "/x/0.jpg", null, false, SceneStatus.DONE, "Cloudflare"),
                Scene(1, 6000, 12000, "", "p1", status = SceneStatus.WORKING)))
        val back = ProjectJson.read(ProjectJson.write(snap))
        assertEquals(snap.songTitle, back.songTitle)
        assertEquals(Aspect.PORTRAIT, back.aspect)
        assertFalse(back.karaoke)
        assertEquals(1500L, back.lines[0].words[0][1])
        assertEquals(snap.scenes[0], back.scenes[0])
        assertEquals(SceneStatus.PENDING, back.scenes[1].status); assertNull(back.scenes[1].error)
        assertTrue(back.timed)
        // sahneler bölünmeden durmuş proje de kaldığı yerden sürer
        assertFalse(ProjectJson.read(ProjectJson.write(snap.copy(scenes = emptyList(), timed = false))).timed)
        // eski sürümün teknik iletisi ekrana gelmez
        assertNull(ProjectJson.read(ProjectJson.write(snap.copy(scenes = listOf(snap.scenes[1].copy(status = SceneStatus.FAILED, error = "HTTP 500: x"))))).scenes[0].error)
        // onay saklanır; 0.10.0 ve öncesinin kaydında onay alanı yoktur, hazır görseller onaylı sayılır
        assertFalse(back.scenes[0].approved)
        val ok = snap.copy(scenes = snap.scenes.map { it.copy(approved = it.id == 0) })
        assertTrue(ProjectJson.read(ProjectJson.write(ok)).scenes[0].approved)
        val old = ProjectJson.read(ProjectJson.write(snap).replace(Regex(",?\"ok\":(true|false)"), "").replace("{,", "{"))
        assertTrue(old.scenes[0].approved); assertFalse(old.scenes[1].approved)
    }

    // Kendini güncelleme: sürüm karşılaştırma ve GitHub cevabı
    @Test fun updateVersions() {
        assertTrue(Updater.isNewer("0.10.0", "0.9.1"))
        assertTrue(Updater.isNewer("1.0", "0.9.9"))
        assertFalse(Updater.isNewer("0.9.1", "0.9.1"))
        assertFalse(Updater.isNewer("0.9.0", "0.9.1"))
        assertFalse(Updater.isNewer("", "0.9.1"))
        val json = """{"tag_name":"v0.9.2","assets":[{"name":"not.txt","browser_download_url":"x"},{"name":"SozMuzikKlipAI-0.9.2.apk","browser_download_url":"https://e/a.apk","digest":"sha256:AB12"}]}"""
        assertEquals(Release("0.9.2", "https://e/a.apk", "ab12"), Updater.parse(json))
        assertNull(Updater.parse("""{"tag_name":"v0.9.2","assets":[]}"""))
        assertEquals("https://github.com/${Updater.REPO}/releases/download/v0.9.2/SozMuzikKlipAI-0.9.2.apk",
            Updater.fromPage("https://github.com/lViRTuSl/SozMuzikKlipAI/releases/tag/v0.9.2")!!.apkUrl)
        assertNull(Updater.fromPage("https://github.com/lViRTuSl/SozMuzikKlipAI/releases"))
    }
}
