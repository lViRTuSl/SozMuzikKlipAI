package com.virtus.sozklip.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

class HttpError(val code: Int, val body: String, val raw: String = body, val retryAfter: String? = null) : Exception("HTTP $code${if (body.isNotBlank()) ": $body" else ""}")
class GeminiException(val code: Int, msg: String, val raw: String = msg, val retryAfter: String? = null) : Exception("Gemini $code: $msg")
/** Servis yanıt verdi ama yanıt işe yaramıyor (bozuk JSON, görsel olmayan veri…). */
class OddAnswer(msg: String) : Exception(msg)
/** Kullanıcıya aynen gösterilecek, düz Türkçe ileti. */
class Tell(msg: String) : Exception(msg)

/** Bir servisin neden iş yapamadığı, ekranda gösterilen sözlerle. lasting: kullanıcı bir şey yapmadan geçmez. */
enum class Trouble(val text: String, val lasting: Boolean = false) {
    DAY("bugünkü hakkı doldu"),
    SHORT("kısa süreli sınırda"),
    MONEY("bakiyesi yetersiz", true),
    KEY("anahtarı geçersiz ya da yetkisiz", true),
    REFUSED("bu isteği kabul etmedi"),
    SLOW("zamanında yanıt vermedi"),
    SERVER("şu an hizmet veremiyor"),
    NET("servisine bağlanılamadı"),
    ODD("anlaşılır yanıt vermedi");

    companion object {
        private val keyWords = listOf("api key", "api_key", "api token", "unauthorized", "authentication")

        fun of(e: Throwable): Trouble = when (e) {
            is HttpError -> http(e.code, e.raw)
            is GeminiException -> http(e.code, e.raw)
            is UnknownHostException, is ConnectException, is NoRouteToHostException -> NET
            is InterruptedIOException -> SLOW // bağlantı ve yanıt süresi aşımı
            is IOException -> NET
            else -> ODD
        }

        private fun http(code: Int, raw: String): Trouble {
            val m = raw.lowercase()
            return when (Limits.classify(code, raw)) {
                Limits.Hit.DAY -> if (Limits.money(code, raw)) MONEY else DAY
                Limits.Hit.SHORT -> SHORT
                Limits.Hit.NONE -> when {
                    code == 401 || code == 403 || code == 400 && keyWords.any { it in m } -> KEY
                    code == 408 || code == 504 -> SLOW
                    code in 500..599 -> SERVER
                    code in 400..499 -> REFUSED
                    else -> ODD
                }
            }
        }
    }
}
