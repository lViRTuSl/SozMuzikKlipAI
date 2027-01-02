package com.virtus.sozklip.ai

/** Servis hatasının ne kadar süre engel olduğunu ayırt eder (Android'den bağımsız, birim testli). */
object Limits {
    enum class Hit { NONE, SHORT, DAY }

    private val daily = listOf("per day", "per-day", "perday", "per_day", "daily", "(rpd)", "(tpd)")
    private val minute = listOf("per minute", "per-min", "perminute", "per_minute", "(tpm)", "(rpm)", "per second")
    // "billing" burada yok: Groq ve Gemini dakikalık sınır iletilerine de faturalandırma bağlantısı ekliyor
    private val noMoney = listOf("insufficient", "credit", "balance", "payment required", "billing hard limit")

    fun money(code: Int, msg: String): Boolean {
        val m = msg.lowercase()
        return code == 402 || code in 400..499 && code != 413 && minute.none { it in m } && daily.none { it in m } && noMoney.any { it in m }
    }

    /** SHORT: dakikalık/anlık sınır, kısa beklemeyle geçer. DAY: günlük kota ya da bakiye bitti. */
    fun classify(code: Int, msg: String): Hit {
        val m = msg.lowercase()
        if (code == 413) return Hit.NONE // istek bu servise büyük: kota değil
        if (money(code, msg)) return Hit.DAY
        if (code == 429 || code in 400..499 && "quota" in m) return when {
            daily.any { it in m } -> Hit.DAY
            code == 429 || minute.any { it in m } -> Hit.SHORT
            else -> Hit.DAY
        }
        return Hit.NONE
    }

    /** Servisin söylediği bekleme: Retry-After başlığı, "try again in 7m12.5s" ya da retryDelay; yoksa null. */
    fun waitMs(retryAfter: String?, msg: String): Long? {
        retryAfter?.trim()?.toDoubleOrNull()?.let { return (it * 1000).toLong() }
        Regex("(?i)(?:try again|retry) in\\s+((?:[0-9.]+\\s*(?:ms|h|m|s)\\s*)+)").find(msg)?.let { hit ->
            val sum = Regex("(?i)([0-9]+(?:\\.[0-9]+)?)\\s*(ms|h|m|s)").findAll(hit.groupValues[1]).sumOf {
                it.groupValues[1].toDouble() * when (it.groupValues[2].lowercase()) { "ms" -> 1.0; "s" -> 1000.0; "m" -> 60_000.0; else -> 3_600_000.0 }
            }
            if (sum > 0) return sum.toLong()
        }
        return Regex("(?i)retryDelay\"?\\s*:\\s*\"([0-9.]+)s").find(msg)?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1000).toLong() }
    }

    /** Kısa sınırda beklenecek süre (5 sn – 5 dk, bilinmiyorsa 60 sn). */
    fun cooldownMs(retryAfter: String?, msg: String): Long = (waitMs(retryAfter, msg) ?: 60_000).coerceIn(5_000, 300_000)
}
