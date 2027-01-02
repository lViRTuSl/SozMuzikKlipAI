package com.virtus.sozklip.ai

import com.virtus.sozklip.data.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Bu iş için çalışan servis kalmadı: sıradaki parçaları denemenin anlamı yok. temporary: az sonra düzelebilir. */
open class ServicesDown(msg: String, val temporary: Boolean) : Exception(msg)
/** Hiçbir servise ulaşılamıyor: isteğe bağlı adımlar da atlanmaz, iş durur ve internet gelince sürdürülür. */
class Offline : ServicesDown("İnternet bağlantısı yok. Hazır olanlar duruyor; bağlantı gelince kaldığı yerden sürdürebilirsin.", true)
/** Yalnız bu parça olmadı (ör. servis bu tarifi geri çevirdi); öteki parçalar sürebilir. */
class ItemFailed(val trouble: Trouble) : Exception(trouble.text)

/**
 * Bir işi hazır servislere sırayla yaptırır (Android'den bağımsız, birim testli).
 * - Kotası ya da anahtarı sorunlu servis bu çalışmada bir daha denenmez; üst üste [strikeLimit] kez aksayan da.
 * - Bir isteği geri çeviren servis yalnız o parça için atlanır.
 * - Herkes kısa süreli sınırdaysa ya da internet koptuysa sınırlı süre beklenir.
 * - Durdurma (CancellationException) servis hatası sayılmaz, hemen yukarı çıkar.
 */
class Failover(
    private val ready: () -> List<Provider>,
    private val cooling: () -> List<Pair<Provider, Long>>,
    private val notify: (String) -> Unit = {},
    private val strikeLimit: Int = 2,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val off = HashSet<String>()
    private val strikes = HashMap<String, Int>()

    fun reset() { off.clear(); strikes.clear() }

    suspend fun <T> run(maxWaitMs: Long, allow: (Provider) -> Boolean = { true }, call: suspend (Provider) -> T): Pair<T, Provider> {
        val refused = HashSet<String>()
        var waited = 0L; var netWait = 0L
        var last: Trouble? = null
        fun ok(pr: Provider) = pr.id !in off && allow(pr)
        while (true) {
            var tried = 0; var offline = 0
            var passed: String? = null
            for (pr in ready().filter { ok(it) && it.id !in refused }) {
                if (!ok(pr)) continue // bu sırada başka bir parça servisi kapatmış olabilir
                passed?.let { notify("$it; ${pr.name} deneniyor") }
                tried++
                var again = true
                while (true) {
                    try { return (call(pr) to pr).also { strikes.remove(pr.id) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        val t = Trouble.of(e); last = t
                        if (again && (t == Trouble.SERVER || t == Trouble.NET || t == Trouble.ODD)) { again = false; pause(3_000); continue }
                        when (t) {
                            Trouble.DAY, Trouble.MONEY, Trouble.KEY -> off += pr.id
                            Trouble.REFUSED -> { refused += pr.id; strike(pr, 3) }
                            Trouble.SHORT -> {}
                            Trouble.NET -> offline++
                            else -> strike(pr, strikeLimit)
                        }
                        passed = "${pr.name} ${t.text}"
                        break
                    }
                }
            }
            if (tried > 0 && offline == tried) {
                if (netWait >= 120_000) throw Offline()
                notify("İnternet bağlantısı bekleniyor…")
                pause(15_000); netWait += 15_000
                continue
            }
            val next = cooling().filter { ok(it.first) && it.first.id !in refused }.minByOrNull { it.second }
            if (next != null && waited < maxWaitMs) {
                val ms = (next.second - now()).coerceIn(1_000, 300_000)
                notify("${next.first.name} kısa süreli sınırda, ${(ms + 999) / 1000} sn sonra sürecek")
                pause(ms + 500); waited += ms
                continue
            }
            if (ready().none { ok(it) })
                throw ServicesDown("Çalışan servis kalmadı", cooling().any { ok(it.first) } || last == Trouble.SLOW || last == Trouble.SERVER || last == Trouble.ODD || last == Trouble.NET)
            throw ItemFailed(last ?: Trouble.SHORT)
        }
    }

    private fun strike(pr: Provider, limit: Int) {
        val n = (strikes[pr.id] ?: 0) + 1; strikes[pr.id] = n
        if (n >= limit) off += pr.id
    }
}
