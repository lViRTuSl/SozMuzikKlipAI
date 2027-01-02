package com.virtus.sozklip

import com.virtus.sozklip.ai.*
import com.virtus.sozklip.data.Kind
import com.virtus.sozklip.data.Provider
import com.virtus.sozklip.data.Providers
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException
import java.net.UnknownHostException

/** Takılma durumları: durdurup yeniden başlatma, yanıt vermeyen ya da hakkı dolan servis, internet kopması. */
class UretimTest {
    private fun svc(id: String) = Provider(id, Kind.IMAGE, id.uppercase(), "", "", "")
    private val a = svc("a"); private val b = svc("b")

    // 0.11.0'daki kilitlenme: durdurulan eski işin geç kapanışı, yeni işin "çalışıyor" bilgisini silmemeli
    @Test fun stopThenStart() = runBlocking {
        val seen = mutableListOf<Boolean>(); var error: Throwable? = null; val order = mutableListOf<String>()
        val r = WorkRunner(this, { seen += it }, { error = it })
        assertTrue(r.start { try { delay(60_000) } finally { withContext(NonCancellable) { delay(300) }; order += "eski kapandı" } })
        delay(50); assertFalse("iki iş birden başladı", r.start { order += "olmamalı" })
        r.stop(); assertFalse(r.busy); assertEquals(listOf(true, false), seen)
        assertTrue(r.start { order += "yeni başladı"; delay(200); order += "yeni bitti" })
        delay(400); assertTrue("eski iş yeninin durumunu sildi", r.busy)
        delay(400); assertFalse(r.busy)
        assertEquals(listOf("eski kapandı", "yeni başladı", "yeni bitti"), order)
        assertEquals(listOf(true, false, true, false), seen); assertNull(error)
        r.start { throw Tell("x") }; delay(50); assertEquals("x", error?.message); assertFalse(r.busy)
    }

    @Test fun cancelIsNotServiceError() = runBlocking {
        val calls = mutableListOf<String>()
        val f = Failover({ listOf(a, b) }, { emptyList() })
        val j = launch { f.run(0) { calls += it.id; delay(60_000) } }
        delay(50); j.cancelAndJoin()
        assertEquals(listOf("a"), calls) // durdurulan iş öteki servisleri dolaşmaz
        assertEquals("a", f.run(0) { it.id }.first) // ve servis hatalı sayılmaz
    }

    @Test fun slowServiceIsPassed() = runBlocking {
        val calls = mutableListOf<String>()
        val f = Failover({ listOf(a, b) }, { emptyList() }, strikeLimit = 2, pause = {})
        repeat(4) { assertEquals("b", f.run(0) { p -> calls += p.id; if (p.id == "a") throw InterruptedIOException("timeout"); p.id }.first) }
        assertEquals(2, calls.count { it == "a" }) // iki aksamadan sonra bir daha beklenmez
    }

    @Test fun refusedItemDoesNotCloseService() = runBlocking {
        val f = Failover({ listOf(a) }, { emptyList() }, pause = {})
        try { f.run(0) { throw HttpError(400, "prompt flagged") }; fail() } catch (e: ItemFailed) { assertEquals(Trouble.REFUSED, e.trouble) }
        assertEquals("a", f.run(0) { it.id }.first)
    }

    @Test fun allDownAndOffline() = runBlocking {
        val f = Failover({ listOf(a, b) }, { emptyList() }, pause = {})
        try { f.run(0) { throw HttpError(401, "bad key") }; fail() } catch (e: ServicesDown) { assertFalse(e.temporary) }
        f.reset(); var waited = 0L
        val g = Failover({ listOf(a) }, { emptyList() }, pause = { waited += it })
        try { g.run(0) { throw UnknownHostException() }; fail() } catch (e: Offline) { assertTrue(waited in 60_000..300_000) }
        var n = 0 // internet bu sırada gelirse iş sürer
        assertEquals("a", g.run(0) { if (n++ < 3) throw UnknownHostException(); it.id }.first)
    }

    // dakikalık sınırda bekler, süre dolunca aynı servisle sürer; sınır hiç açılmazsa sonsuza dek beklemez
    @Test fun shortLimitWaits() = runBlocking {
        var now = 0L; var until = 0L
        val f = Failover({ if (now >= until) listOf(a) else emptyList() }, { if (now < until) listOf(a to until) else emptyList() }, now = { now }, pause = { now += it })
        var n = 0
        assertEquals("a", f.run(120_000) { if (n++ == 0) { until = now + 20_000; throw HttpError(429, "per minute") }; it.id }.first)
        assertTrue(now in 20_000..30_000)
        try { f.run(120_000) { until = now + 60_000; throw HttpError(429, "per minute") }; fail() } catch (e: ServicesDown) { assertTrue(e.temporary) }
    }

    // gerçek servis iletileri: içinde faturalandırma bağlantısı geçen dakikalık sınır günü kapatmaz
    @Test fun realMessages() {
        val groq = "Rate limit reached for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Used 7000, Requested 3000. Please try again in 15.2s. Need more tokens? Upgrade to Dev Tier today at https://console.groq.com/settings/billing"
        val groqDay = "Rate limit reached for model on tokens per day (TPD): Limit 200000, Used 199000. Please try again in 7m12.5s. Need more tokens? https://console.groq.com/settings/billing"
        val gemini = "You exceeded your current quota, please check your plan and billing details. quotaId: GenerateRequestsPerMinutePerProjectPerModel-FreeTier \"retryDelay\": \"31s\""
        val geminiDay = "You exceeded your current quota, please check your plan and billing details. quotaId: GenerateRequestsPerDayPerProjectPerModel-FreeTier \"retryDelay\": \"9663s\""
        assertEquals(Limits.Hit.SHORT, Limits.classify(429, groq)); assertEquals(15_200L, Limits.cooldownMs(null, groq))
        assertEquals(Limits.Hit.DAY, Limits.classify(429, groqDay)); assertEquals(432_500L, Limits.waitMs(null, groqDay))
        assertEquals(Limits.Hit.SHORT, Limits.classify(429, gemini)); assertEquals(31_000L, Limits.cooldownMs(null, gemini))
        assertEquals(Limits.Hit.DAY, Limits.classify(429, geminiDay)); assertEquals(9_663_000L, Limits.waitMs(null, geminiDay))
        assertEquals(Trouble.DAY, Trouble.of(HttpError(429, "you have used up your daily free allocation of 10,000 neurons, please upgrade to Cloudflare's Workers Paid plan")))
        assertEquals(Trouble.SHORT, Trouble.of(HttpError(429, "Capacity temporarily exceeded, please try again.")))
        assertEquals(Trouble.DAY, Trouble.of(HttpError(429, "Rate limit exceeded: free-models-per-day")))
        assertEquals(Trouble.MONEY, Trouble.of(HttpError(429, "insufficient_quota: You exceeded your current quota, please check your plan and billing details")))
        assertEquals(Trouble.REFUSED, Trouble.of(HttpError(413, "Request too large for model on tokens per minute (TPM). Need more tokens? settings/billing")))
        assertEquals(Trouble.KEY, Trouble.of(GeminiException(400, "API key not valid. Please pass a valid API key.")))
        assertEquals(Trouble.SERVER, Trouble.of(GeminiException(503, "The model is overloaded")))
    }

    // yatay görselden dik video: kişi hiçbir zaman kesilmez, yeri bilinmiyorsa görsel bütün kalır, ekranın dışında boşluk kalmaz
    @Test fun portraitKeepsPerson() {
        for ((l, r) in listOf(40 to 60, 0 to 20, 85 to 100, 10 to 90, 50 to 50, -1 to -1)) {
            val (s, x, y) = com.virtus.sozklip.render.Reframe.place(1360, 768, 1080, 1920, l, r)
            val from = if (l < 0) 0 else l; val to = if (l < 0) 100 else r
            assertTrue("$l-$r solda kesildi", x + 1360 * s * from / 100 >= -1f); assertTrue("$l-$r sağda kesildi", x + 1360 * s * to / 100 <= 1081f)
            assertTrue(x <= 0.5f && x + 1360 * s >= 1079.5f && y >= -0.5f)
        }
        assertEquals(2.5f, com.virtus.sozklip.render.Reframe.place(1360, 768, 1080, 1920, 50, 50)[0], 0.01f) // kişi yoksa ekran dolar
    }

    // ekranda görünen hiçbir sorun metninde teknik İngilizce yok; katmanlar ücretsizle başlar
    @Test fun plainWordsAndLayers() {
        assertTrue(Trouble.entries.none { Regex("(?i)http|error|timeout|cancel").containsMatchIn(it.text) })
        assertEquals(listOf("gemini", "gemini_lite", "groq", "openrouter", "mistral", "cf_text"), Providers.writing.takeWhile { !it.paid }.map { it.id })
        assertTrue(Providers.writing.dropWhile { !it.paid }.all { it.paid })
        assertEquals("cloudflare", Providers.cfText.keyFrom); assertEquals("cloudflare", Providers.cfWhisper.host)
        assertEquals("gemini_lite", Providers.looking.first().id)
        assertEquals(listOf("cf_flux2", "cloudflare", "pollinations"), Providers.drawing.takeWhile { !it.paid }.map { it.id })
    }
}
