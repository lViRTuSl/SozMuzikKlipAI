package com.virtus.sozklip.data

import org.json.JSONArray
import org.json.JSONObject

/** Şarkının bir bölümü (intro, verse, chorus…); energy 1-10. */
data class SongSection(val startMs: Long, val endMs: Long, val type: String, val mood: String, val energy: Int)

/** Gemini'nin şarkıyı dinleyerek çıkardığı duygu, tempo ve bölümler. songBytes: hangi MP3'e ait olduğunu ayırt eder (aynı şarkı bir kez dinlenir). */
data class SongMood(val summary: String, val tempo: String, val sections: List<SongSection>, val songBytes: Long = 0) {

    /** Verilen aralıkla en çok örtüşen bölüm. */
    fun at(startMs: Long, endMs: Long): SongSection? =
        sections.maxByOrNull { overlap(it, startMs, endMs) }?.takeIf { overlap(it, startMs, endMs) > 0 }

    private fun overlap(s: SongSection, a: Long, b: Long) = minOf(s.endMs, b) - maxOf(s.startMs, a)

    fun toJson(): JSONObject = JSONObject().put("summary", summary).put("tempo", tempo).put("bytes", songBytes)
        .put("sections", JSONArray().apply {
            sections.forEach { put(JSONObject().put("s", it.startMs / 1000.0).put("e", it.endMs / 1000.0).put("type", it.type).put("mood", it.mood).put("energy", it.energy)) }
        })

    companion object {
        /** Hem Gemini yanıtını hem kayıtlı projeyi okur; işe yarar bilgi yoksa null. Şarkı süresini aşan ya da bozuk bölümler atılır. */
        fun read(o: JSONObject, durationMs: Long): SongMood? {
            val a = o.optJSONArray("sections") ?: JSONArray()
            val sections = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { j ->
                val s = (j.optDouble("s", -1.0) * 1000).toLong(); val e = (j.optDouble("e", -1.0) * 1000).toLong().coerceAtMost(durationMs)
                if (s < 0 || e <= s) null
                else SongSection(s, e, j.optString("type").trim().lowercase().take(20), j.optString("mood").trim().take(120), j.optInt("energy", 5).coerceIn(1, 10))
            }.sortedBy { it.startMs }.take(40)
            val summary = o.optString("summary").trim().take(600)
            if (summary.isBlank() && sections.isEmpty()) return null
            return SongMood(summary, o.optString("tempo").trim().take(120), sections, o.optLong("bytes"))
        }
    }
}
