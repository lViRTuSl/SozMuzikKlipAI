package com.virtus.sozklip.ai

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class Reply(val code: Int, val body: ByteArray, val retryAfter: String?) { val ok get() = code in 200..299 }

/** Yalnız denemeler için: sanal cihaz testi servisleri taklit edebilsin. */
internal object NetHook { @Volatile var tap: Interceptor? = null }

/** Tek istek: en çok [limitSec] saniye sürer, iş durdurulunca bağlantı gerçekten kesilir. */
suspend fun OkHttpClient.fetch(r: Request, limitSec: Long): Reply {
    val call = newBuilder().callTimeout(limitSec, TimeUnit.SECONDS).readTimeout(limitSec, TimeUnit.SECONDS).writeTimeout(limitSec, TimeUnit.SECONDS)
        .apply { NetHook.tap?.let { addInterceptor(it) } }.build().newCall(r)
    // adres çözümü kesilemediği için dışarıdan da sınır konur
    return withTimeoutOrNull((limitSec + 5) * 1000) {
        suspendCancellableCoroutine { c ->
            c.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (c.isActive) c.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    val reply = try { response.use { Reply(it.code, it.body?.bytes() ?: ByteArray(0), it.header("Retry-After")) } }
                    catch (e: IOException) { if (c.isActive) c.resumeWithException(e); return }
                    if (c.isActive) c.resume(reply)
                }
            })
        }
    } ?: throw InterruptedIOException("süre doldu")
}
