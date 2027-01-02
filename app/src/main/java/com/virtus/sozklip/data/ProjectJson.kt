package com.virtus.sozklip.data

import org.json.JSONArray
import org.json.JSONObject

/** Son projenin telefonda saklanan hâli: uygulama kapansa da sahneler, istemler ve zamanlamalar kaybolmaz. */
data class Snapshot(
    val songName: String, val songTitle: String, val durationMs: Long, val lyricsText: String, val extraPrompt: String,
    val styleIdx: Int, val aspect: Aspect, val karaoke: Boolean, val bible: String, val engineInfo: String,
    val lines: List<LyricLine>, val scenes: List<Scene>, val mood: SongMood? = null,
    /** Sözlerin zamanlaması bitti mi; bitmediyse devam ederken oradan başlanır. */
    val timed: Boolean = true,
    val cast: Cast = Cast(same = false),
    /** 16:9 üretimden ayrıca dik (9:16) video da çıkar. */
    val both: Boolean = false,
)

/** Klibin karakteri: kullanıcının referans görseli ya da uygulamanın çizip kullanıcının onayladığı karakter. */
data class Cast(
    val same: Boolean = true,
    val refPath: String? = null,
    /** Referanstaki kişinin yazıyla görünüşü (okunamadıysa boş). */
    val refLook: String = "",
    val drawnPath: String? = null,
    val drawnOk: Boolean = false,
) {
    /** Çizime örnek gidecek görsel. */
    val anchor: String? get() = refPath ?: drawnPath.takeIf { same && drawnOk }
    /** Karakter çizilip onaylanmadan sahnelere geçilmez. */
    val needsDrawing get() = refPath == null && same && !drawnOk
}

object ProjectJson {
    fun write(s: Snapshot): String = JSONObject()
        .put("v", 1).put("songName", s.songName).put("songTitle", s.songTitle).put("durationMs", s.durationMs)
        .put("lyrics", s.lyricsText).put("extra", s.extraPrompt).put("style", s.styleIdx).put("aspect", s.aspect.name)
        .put("karaoke", s.karaoke).put("bible", s.bible).put("engine", s.engineInfo).put("timed", s.timed).put("both", s.both)
        .put("cast", s.cast.let { c -> JSONObject().put("same", c.same).put("ref", c.refPath ?: "").put("look", c.refLook).put("drawn", c.drawnPath ?: "").put("ok", c.drawnOk) })
        .apply { s.mood?.let { put("mood", it.toJson()) } }
        .put("lines", JSONArray().apply {
            s.lines.forEach { l ->
                put(JSONObject().put("t", l.text).put("s", l.startMs).put("e", l.endMs)
                    .put("w", JSONArray().apply { l.words.forEach { w -> put(JSONArray().put(w[0]).put(w[1])) } }))
            }
        })
        .put("scenes", JSONArray().apply {
            s.scenes.forEach { c ->
                put(JSONObject().put("id", c.id).put("s", c.startMs).put("e", c.endMs).put("lyrics", c.lyrics).put("prompt", c.prompt)
                    .put("motion", c.motion.name).put("img", c.imagePath ?: "").put("frames", c.framesDir ?: "").put("photo", c.userPhoto)
                    .put("status", c.status.name).put("source", c.source).put("err", c.error ?: "").put("checked", c.checked).put("ok", c.approved)
                    .put("person", c.person).put("sl", c.subjectL).put("sr", c.subjectR))
            }
        }).toString()

    /** Yarıda kalan (üretilirken kapanan) sahne görseli varsa hazır, yoksa bekliyor olarak döner. */
    fun read(json: String): Snapshot {
        val o = JSONObject(json)
        val la = o.optJSONArray("lines") ?: JSONArray()
        val lines = (0 until la.length()).map { i ->
            val l = la.getJSONObject(i); val w = l.optJSONArray("w") ?: JSONArray()
            LyricLine(l.getString("t"), l.optLong("s", -1), l.optLong("e", -1),
                (0 until w.length()).map { k -> w.getJSONArray(k).let { longArrayOf(it.getLong(0), it.getLong(1)) } })
        }
        val sa = o.optJSONArray("scenes") ?: JSONArray()
        val scenes = (0 until sa.length()).map { i ->
            val c = sa.getJSONObject(i)
            val img = c.optString("img").ifBlank { null }
            var st = runCatching { SceneStatus.valueOf(c.optString("status")) }.getOrDefault(SceneStatus.FAILED)
            var err = c.optString("err").ifBlank { null }
            if (st == SceneStatus.WORKING || st == SceneStatus.DONE && img == null) { st = if (img != null) SceneStatus.DONE else SceneStatus.PENDING; err = null }
            if (err != null && Regex("HTTP|Gemini \\d|cancel|timeout|yarıda", RegexOption.IGNORE_CASE).containsMatchIn(err)) err = null // eski sürümlerin teknik iletileri
            Scene(c.getInt("id"), c.getLong("s"), c.getLong("e"), c.optString("lyrics"), c.optString("prompt"), Motion.parse(c.optString("motion")),
                img, c.optString("frames").ifBlank { null }, c.optBoolean("photo"), st, c.optString("source"), err, c.optBoolean("checked"),
                // 0.10.0 ve öncesinin kaydında onay yok: o görseller zaten klasöre yazılmıştı, onaylı sayılır
                approved = img != null && c.optBoolean("ok", st == SceneStatus.DONE),
                person = c.optBoolean("person", true), subjectL = c.optInt("sl", -1), subjectR = c.optInt("sr", -1))
        }
        return Snapshot(o.optString("songName"), o.optString("songTitle"), o.optLong("durationMs"), o.optString("lyrics"), o.optString("extra"),
            o.optInt("style"), runCatching { Aspect.valueOf(o.optString("aspect")) }.getOrDefault(Aspect.LANDSCAPE), o.optBoolean("karaoke", true),
            o.optString("bible"), o.optString("engine"), lines, scenes,
            o.optJSONObject("mood")?.let { SongMood.read(it, o.optLong("durationMs")) }, o.optBoolean("timed", scenes.isNotEmpty()),
            // 0.12.0 ve öncesinin projelerinde karakter seçimi yoktu: eskisi gibi sürer
            o.optJSONObject("cast")?.let { c -> Cast(c.optBoolean("same"), c.optString("ref").ifBlank { null }, c.optString("look"), c.optString("drawn").ifBlank { null }, c.optBoolean("ok")) }
                ?: Cast(same = false), o.optBoolean("both"))
    }
}
