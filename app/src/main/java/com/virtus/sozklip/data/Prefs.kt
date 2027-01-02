package com.virtus.sozklip.data

import android.content.Context
import com.virtus.sozklip.ai.Trouble

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("sozklip", Context.MODE_PRIVATE)

    init { // eski sürümlerdeki anahtarları yeni sağlayıcı alanlarına taşı (bir kez)
        if (!p.getBoolean("migrated6", false)) {
            val e = p.edit()
            fun mv(old: String, new: String) { p.getString(old, null)?.takeIf { it.isNotBlank() }?.let { e.putString(new, it) } }
            mv("apiKey", "k_gemini"); mv("groqKey", "k_groq"); mv("cfToken", "k_cloudflare"); mv("cfAccount", "x_cloudflare"); mv("pollKey", "k_pollinations")
            listOf("usePc", "pcHost", "pcVideo", "llmModel", "jobSeen", "localImages", "preferNano", "cloudDefault1", "apiKey", "groqKey",
                "cfToken", "cfAccount", "pollKey", "textModel", "imageModel").forEach { e.remove(it) }
            e.putBoolean("migrated6", true).apply()
        }
    }

    init { // 0.12.0: eski hata kayıtları (iptaller, yanlış "hak doldu" işaretleri) ve kapanmış varsayılan modeller silinir (bir kez)
        if (!p.getBoolean("migrated12", false)) {
            val e = p.edit()
            p.all.keys.filter { k -> listOf("ue_", "ux_", "ut_", "ur_").any { k.startsWith(it) } }.forEach { e.remove(it) }
            mapOf("openrouter" to "openrouter/auto", "openai" to "gpt-5-mini", "deepseek" to "deepseek-chat", "openai_img" to "gpt-image-1", "gemini_img" to "gemini-2.5-flash-image")
                .forEach { (id, old) -> if (p.getString("m_$id", "") == old) e.remove("m_$id") }
            e.putBoolean("migrated12", true).apply()
        }
    }

    fun key(pr: Provider): String = p.getString("k_" + (pr.keyFrom ?: pr.id), "") ?: ""
    fun setKey(pr: Provider, v: String) {
        p.edit().putString("k_" + (pr.keyFrom ?: pr.id), v.trim()).apply()
        (Providers.all + Providers.helpers).filter { (it.keyFrom ?: it.id) == (pr.keyFrom ?: pr.id) }.forEach { forget(it) }
    }
    fun extra(pr: Provider): String = p.getString("x_" + pr.host, "") ?: ""
    fun setExtra(pr: Provider, v: String) { p.edit().putString("x_" + pr.id, v.trim()).apply(); (Providers.helpers.filter { it.host == pr.id } + pr).forEach { forget(it) } }
    fun model(pr: Provider): String = (p.getString("m_" + pr.id, "") ?: "").ifBlank { pr.defModel }
    fun setModel(pr: Provider, v: String) = p.edit().putString("m_" + pr.id, v.trim()).apply()
    fun on(pr: Provider): Boolean = p.getBoolean("on_" + pr.host, pr.defOn)
    fun setOn(pr: Provider, v: Boolean) = p.edit().putBoolean("on_" + pr.id, v).apply()

    /** Etkin ve gerekli anahtarları girilmiş mi? */
    fun usable(pr: Provider): Boolean =
        on(pr) && (!pr.needsKey || key(pr).isNotBlank()) && (pr.extraLabel == null || extra(pr).isNotBlank())

    /** Zincirdeki kullanılabilir servisler: ücretsizler hep önce, az önce aksayanlar kendi grubunun sonunda. */
    fun ready(chain: List<Provider>): List<Provider> = chain.filter { usable(it) && !exhausted(it) }
        .sortedWith(compareBy({ it.paid }, { recentFail(it) }))
    /** Zincirde kısa süreli (≤5 dk) sınırda bekleyenler ve açılacakları an. */
    fun cooling(chain: List<Provider>): List<Pair<Provider, Long>> = chain.filter { usable(it) && exhausted(it) }
        .map { it to exhaustedUntil(it) }.filter { it.second - System.currentTimeMillis() <= 300_000 }
    fun active(kind: Kind): List<Provider> = ready(when (kind) { Kind.TEXT -> Providers.writing; Kind.IMAGE -> Providers.drawing; else -> Providers.all.filter { it.kind == kind } })
    fun recentFail(pr: Provider): Boolean = trouble(pr) != null && System.currentTimeMillis() - p.getLong("ut_" + pr.id, 0) < 15 * 60_000

    /** Son hata; başarılı bir istekte silinir, geçici olanlar 15 dakika sonra unutulur. */
    fun trouble(pr: Provider): Trouble? = p.getString("ue_" + pr.id, "")?.let { n -> Trouble.entries.firstOrNull { it.name == n } }
        ?.takeIf { it.lasting || exhausted(pr) || System.currentTimeMillis() - p.getLong("ut_" + pr.id, 0) < 15 * 60_000 }
    fun setTrouble(pr: Provider, t: Trouble) = p.edit().putString("ue_" + pr.id, t.name).putLong("ut_" + pr.id, System.currentTimeMillis()).apply()
    fun failedSince(pr: Provider, t: Long): Boolean = trouble(pr) != null && p.getLong("ut_" + pr.id, 0) >= t
    fun forget(pr: Provider) = p.edit().remove("ue_" + pr.id).remove("ut_" + pr.id).remove("ux_" + pr.id).apply()

    /** Servisin şu anki durumu tek cümleyle; sorun yoksa null. */
    fun problem(pr: Provider): String? {
        val t = trouble(pr)
        if (exhausted(pr)) {
            val until = exhaustedUntil(pr)
            if (until - System.currentTimeMillis() <= 300_000) return "kısa süreli sınırda, birazdan açılır"
            return (if (t == Trouble.MONEY) t.text else Trouble.DAY.text) + ", " +
                java.text.SimpleDateFormat("HH:mm", java.util.Locale("tr")).format(java.util.Date(until)) + " sonrası yenilenir"
        }
        return t?.text
    }

    /** Kullanıcı üretimi başlatınca: uzun "hak doldu" işaretleri kalkar ki servis bir kez daha yoklansın (hak gerçekten doluysa tek istekte yeniden işaretlenir). */
    fun secondChance() = (Providers.all + Providers.helpers).filter { usable(it) && exhaustedUntil(it) - System.currentTimeMillis() > 300_000 }.forEach { clearExhausted(it) }

    // ---------- kullanım sayacı (uygulamanın kendi kaydı) ----------
    private fun today() = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()
    fun usedToday(pr: Provider): Int = if (p.getString("ud_" + pr.id, "") == today()) p.getInt("uc_" + pr.id, 0) else 0
    fun countUse(pr: Provider) = p.edit().putString("ud_" + pr.id, today()).putInt("uc_" + pr.id, usedToday(pr) + 1).putString("ue_" + pr.id, "").apply()
    /** Cloudflare'in bütün modelleri tek günlük havuzdan (10.000 nöron, 00:00 UTC'de yenilenir) harcar. */
    fun spend(neurons: Int) = synchronized(this) { p.edit().putString("nd", today()).putInt("nc", spent() + neurons).apply() }
    private fun spent(): Int = if (p.getString("nd", "") == today()) p.getInt("nc", 0) else 0
    /** Bugün yaklaşık kaç FLUX.2 görseli daha çizilebilir. */
    fun imagesLeft(): Int = ((10_000 - spent()) / 109).coerceAtLeast(0)
    fun exhausted(pr: Provider): Boolean = p.getLong("ux_" + pr.id, 0) > System.currentTimeMillis()
    fun exhaustedUntil(pr: Provider): Long = p.getLong("ux_" + pr.id, 0)
    /** Kota bitti: servisin söylediği süre kadar, söylemediyse günlük sıfırlanmasına kadar atlanır (Gemini: Pasifik gece yarısı ≈ 08:00 UTC, diğerleri 00:00 UTC). */
    fun markExhausted(pr: Provider, waitMs: Long? = null) {
        if (waitMs != null) { markCooldown(pr, waitMs.coerceIn(5_000, 24 * 3_600_000L)); return }
        val now = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
        var reset = now.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).plusHours(if (pr.host.startsWith("gemini")) 8 else 0)
        while (!reset.isAfter(now)) reset = reset.plusDays(1)
        p.edit().putLong("ux_" + pr.id, reset.toInstant().toEpochMilli()).apply()
    }
    /** Dakikalık sınır: yalnız kısa süre atlanır. */
    fun markCooldown(pr: Provider, ms: Long) = p.edit().putLong("ux_" + pr.id, System.currentTimeMillis() + ms).apply()
    fun clearExhausted(pr: Provider) = p.edit().remove("ux_" + pr.id).apply()
    fun remote(pr: Provider): String = p.getString("ur_" + pr.id, "") ?: ""
    fun setRemote(pr: Provider, v: String) = p.edit().putString("ur_" + pr.id, v).apply()
}
