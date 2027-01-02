package com.virtus.sozklip.ai

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class GeminiCloud(private val key: String, private val http: OkHttpClient) {

    /** extras: hız ve çeşitlilik ayarları; model kabul etmezse (400) istek bunlarsız bir kez yinelenir. */
    suspend fun call(model: String, parts: JSONArray, json: Boolean = false, image: Boolean = false, temperature: Double = 0.9, limit: Long = 90, extras: Boolean = true): JSONObject {
        val cfg = JSONObject().put("maxOutputTokens", 32768)
        if (extras) {
            cfg.put("temperature", temperature)
            // Flash kendiliğinden uzun düşünüyor; "low" yanıtı hızlandırır
            if (!image && (model.endsWith("-latest") || model.startsWith("gemini-3"))) cfg.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
        }
        if (json) cfg.put("responseMimeType", "application/json")
        if (image) cfg.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", cfg)
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val r = http.fetch(req, limit)
        val s = String(r.body)
        if (r.ok) return JSONObject(s)
        if (r.code == 400 && extras && !image && listOf("thinking", "temperature").any { it in s.lowercase() })
            return call(model, parts, json, image, temperature, limit, extras = false)
        throw GeminiException(r.code, s.take(400), s.take(4000), r.retryAfter)
    }

    suspend fun text(model: String, prompt: String, json: Boolean = false, audio: ByteArray? = null, audioMime: String = "audio/mpeg"): String {
        val parts = JSONArray()
        if (audio != null) parts.put(
            JSONObject().put("inlineData", JSONObject().put("mimeType", audioMime)
                .put("data", Base64.encodeToString(audio, Base64.NO_WRAP)))
        )
        parts.put(JSONObject().put("text", prompt))
        return ask(model, parts, json, limit = if (audio != null) 120 else 90)
    }

    /** Birden fazla görseli tek istekte sorar; her görselin önüne "Image #numara" etiketi konur. */
    suspend fun look(model: String, prompt: String, images: List<Pair<Int, ByteArray>>): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        images.forEach { (id, jpg) ->
            parts.put(JSONObject().put("text", "Image #$id"))
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(jpg, Base64.NO_WRAP))))
        }
        return ask(model, parts, json = true, temperature = 0.0)
    }

    private suspend fun ask(model: String, parts: JSONArray, json: Boolean, temperature: Double = 0.9, limit: Long = 90): String {
        val resp = try { call(model, parts, json, temperature = temperature, limit = limit) } catch (e: GeminiException) {
            // model adı kaldırıldıysa aynı ailenin güncel adıyla bir kez daha dene
            val other = if ("lite" in model) "gemini-flash-lite-latest" else "gemini-flash-latest"
            if (e.code == 404 && model != other) call(other, parts, json, temperature = temperature, limit = limit) else throw e
        }
        return partsOf(resp).let { p -> (0 until p.length()).mapNotNull { p.getJSONObject(it).optString("text").ifEmpty { null } }.joinToString("") }
    }

    suspend fun image(model: String, prompt: String): ByteArray {
        val resp = call(model, JSONArray().put(JSONObject().put("text", prompt)), image = true)
        val p = partsOf(resp)
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i)
            val d = o.optJSONObject("inlineData") ?: o.optJSONObject("inline_data") ?: continue
            return Base64.decode(d.getString("data"), Base64.DEFAULT)
        }
        throw GeminiException(0, "görsel dönmedi")
    }

    private fun partsOf(resp: JSONObject): JSONArray =
        resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw GeminiException(0, "boş yanıt: ${resp.toString().take(200)}")

    companion object {
        /** Modelin JSON'u ```json bloğuna sarması ihtimaline karşı temizler. */
        fun cleanJson(s: String): String {
            val t = s.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val a = t.indexOfFirst { it == '{' || it == '[' }
            return if (a > 0) t.substring(a) else t
        }
    }
}
