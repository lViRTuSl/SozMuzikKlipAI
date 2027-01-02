package com.virtus.sozklip.ai

import android.graphics.BitmapFactory
import com.virtus.sozklip.data.Prefs
import com.virtus.sozklip.data.Provider
import com.virtus.sozklip.data.Providers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Sahne görselini çalışan servislerden birine çizdirir; aynı anda birkaç sahne için çağrılabilir.
 *  freeOnly: denetimin kendiliğinden yenilemesi ücretli servise para harcatmasın. */
class ImageGen(private val ai: CloudAi, private val prefs: Prefs, notify: (String) -> Unit) {
    // aynı anda PARALLEL istek gittiği için tek bir duraklama servisi kapatmasın
    private val chain = Failover({ prefs.ready(Providers.drawing) }, { prefs.cooling(Providers.drawing) }, notify, strikeLimit = PARALLEL + 1)
    private val lastCall = HashMap<String, Long>()

    fun reset() = chain.reset()

    suspend fun generate(prompt: String, w: Int, h: Int, seed: Int, out: File, freeOnly: Boolean = false, ref: ByteArray? = null, only: Provider? = null): String =
        chain.run(300_000, { (!freeOnly || !it.paid) && (only == null || it.id == only.id) }) { pr ->
            pace(pr)
            val b = ai.image(pr, prompt, w, h, seed, ref)
            withContext(Dispatchers.IO) { if (!isImage(b)) throw OddAnswer("görsel gelmedi"); out.writeBytes(b) }
            pr.name
        }.first

    /** Aynı servise giden istekler arasında kısa aralık bırakır. */
    private suspend fun pace(pr: Provider) {
        val at = maxOf(System.currentTimeMillis(), (lastCall[pr.id] ?: 0) + 700)
        lastCall[pr.id] = at
        delay(at - System.currentTimeMillis())
    }

    private fun isImage(b: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        return o.outWidth > 0
    }

    companion object { const val PARALLEL = 3 }
}
