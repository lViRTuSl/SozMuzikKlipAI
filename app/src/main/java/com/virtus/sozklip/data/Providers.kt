package com.virtus.sozklip.data

enum class Kind(val title: String) { TEXT("Metin (sahne yazımı)"), IMAGE("Görsel"), VIDEO("Video (sahneler hareketli AI video olur)") }

/** Uygulamanın kullanabildiği bulut yapay zekaları. Sıra = deneme sırası (yedek zinciri).
 *  host: anahtarı, açık/kapalı ayarı ve ek alanı taşıyan servis; yardımcı modellerde (Providers.helpers) ana servisin kimliğidir. */
data class Provider(
    val id: String, val kind: Kind, val name: String, val price: String,
    val url: String, val steps: String, val defModel: String = "",
    val needsKey: Boolean = true, val keyFrom: String? = null, val extraLabel: String? = null, val defOn: Boolean = false,
    val host: String = id, val paid: Boolean = false,
)

object Providers {
    val all = listOf(
        // ---- metin ----
        Provider("gemini", Kind.TEXT, "Google Gemini", "Ücretsiz katman", "https://aistudio.google.com/apikey",
            "1. Google hesabınla aç.\n2. \"Create API key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.\nSözleri şarkıya zamanlamak için de kullanılır.",
            "gemini-flash-latest", defOn = true),
        Provider("groq", Kind.TEXT, "Groq", "Ücretsiz katman", "https://console.groq.com/keys",
            "1. Ücretsiz hesap aç ya da giriş yap.\n2. \"Create API Key\"e bas.\n3. Anahtar bir kez gösterilir; kopyalayıp yapıştır.",
            "openai/gpt-oss-120b", defOn = true),
        Provider("openrouter", Kind.TEXT, "OpenRouter", "Ücretsiz modeller", "https://openrouter.ai/keys",
            "1. Hesap aç ya da giriş yap.\n2. Keys sayfasında \"Create Key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.\nKendiliğinden yalnız ücretsiz modeller kullanılır. Ücretli model istersen Gelişmiş'ten adını yaz.",
            "openrouter/free"),
        Provider("mistral", Kind.TEXT, "Mistral", "Ücretsiz deneme planı", "https://console.mistral.ai/api-keys",
            "1. Hesap aç, bir plan seç (ücretsiz deneme planı var).\n2. API Keys sayfasında \"Create new key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "mistral-small-latest"),
        Provider("openai", Kind.TEXT, "OpenAI (ChatGPT)", "Ücretli", "https://platform.openai.com/api-keys",
            "1. platform.openai.com'da giriş yap ve faturalandırmaya kredi ekle.\n2. API keys sayfasında \"Create new secret key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "gpt-6.1-terra", paid = true),
        Provider("anthropic", Kind.TEXT, "Anthropic Claude", "Ücretli", "https://console.anthropic.com/settings/keys",
            "1. Claude Console'da giriş yap ve kredi ekle.\n2. API Keys sayfasında \"Create Key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "claude-haiku-5-5", paid = true),
        Provider("deepseek", Kind.TEXT, "DeepSeek", "Ücretli (ucuz)", "https://platform.deepseek.com/api_keys",
            "1. Hesap aç ve bakiye yükle.\n2. API Keys sayfasında \"Create new API key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "deepseek-flash", paid = true),
        // ---- görsel ----
        Provider("cloudflare", Kind.IMAGE, "Cloudflare Workers AI (FLUX)", "Ücretsiz: günde ~95 görsel", "https://dash.cloudflare.com/sign-up/workers-and-pages",
            "1. Ücretsiz Cloudflare hesabı aç ya da giriş yap.\n2. Sol menüde AI > Workers AI'yi aç.\n3. \"Use REST API\"ye bas.\n4. \"Account ID\"yi kopyalayıp Account ID alanına yapıştır.\n5. \"Create a Workers AI API Token\" > \"Create API Token\" > \"Copy API Token\"; bunu anahtar alanına yapıştır.",
            "@cf/black-forest-labs/flux-1-schnell", extraLabel = "Account ID", defOn = true),
        Provider("pollinations", Kind.IMAGE, "Pollinations (FLUX)", "Yedek", "https://enter.pollinations.ai",
            "1. Sayfada giriş yap.\n2. Bir anahtar oluştur.\n3. Anahtarı kopyalayıp yapıştır.\nServis artık anahtarsız çalışmıyor.",
            "flux", defOn = true),
        Provider("fal", Kind.IMAGE, "fal.ai", "Ücretli", "https://fal.ai/dashboard/keys",
            "1. Hesap aç ve kredi ekle.\n2. Dashboard > Keys'te \"Add key\"e bas.\n3. Anahtarı kopyalayıp yapıştır. Aynı anahtar fal video için de kullanılır.",
            "fal-ai/flux/schnell", paid = true),
        Provider("replicate", Kind.IMAGE, "Replicate", "Ücretli", "https://replicate.com/account/api-tokens",
            "1. Hesap aç ve faturalandırmayı ayarla.\n2. API tokens sayfasında token oluştur.\n3. Kopyalayıp yapıştır.",
            "black-forest-labs/flux-schnell", paid = true),
        Provider("openai_img", Kind.IMAGE, "OpenAI görsel", "Ücretli", "https://platform.openai.com/api-keys",
            "Metin bölümündeki OpenAI anahtarı kullanılır (aynı anahtar).", "gpt-image-2.5-flare", keyFrom = "openai", paid = true),
        Provider("stability", Kind.IMAGE, "Stability AI", "Ücretli (başlangıç kredisi var)", "https://platform.stability.ai/account/keys",
            "1. Hesap aç ya da giriş yap.\n2. Account > API Keys'te anahtarını kopyala.\n3. Buraya yapıştır.", "core", paid = true),
        Provider("gemini_img", Kind.IMAGE, "Google Nano Banana", "Ücretli", "https://aistudio.google.com/apikey",
            "Metin bölümündeki Gemini anahtarı kullanılır. Görsel üretimi için Google hesabında faturalandırma açık olmalı.",
            "gemini-3.1-flash-lite-image", keyFrom = "gemini", paid = true),
        // ---- video ----
        Provider("fal_video", Kind.VIDEO, "fal.ai video (Wan, LTX, Kling, Veo…)", "Ücretli: sahne başı ~0,15 $", "https://fal.ai/models?categories=image-to-video",
            "fal anahtarı kullanılır (Görsel > fal.ai). Model alanına fal sayfasındaki görselden videoya modelin adını yaz, ör. fal-ai/wan/v2.2-5b/image-to-video. Her sahnenin görseli kısa bir videoya dönüştürülür.",
            "fal-ai/wan/v2.2-5b/image-to-video", keyFrom = "fal", paid = true),
    )
    fun byId(id: String) = all.first { it.id == id }

    // ---- yardımcı modeller: aynı anahtarla çalışan ama kotası ayrı olan modeller; Ayarlar'da ayrı kart açmazlar ----
    private fun helper(host: String, id: String, name: String, model: String, kind: Kind = Kind.TEXT) =
        byId(host).let { it.copy(id = id, name = name, kind = kind, defModel = model, keyFrom = it.keyFrom ?: it.id, host = host) }
    /** Flash'ın ücretsiz günlük hakkı çok az (yaklaşık 20), Flash-Lite'ınki ayrı ve geniş (yaklaşık 500). */
    val geminiLite by lazy { helper("gemini", "gemini_lite", "Gemini Lite", "gemini-3.5-flash-lite") }
    val whisper by lazy { helper("groq", "groq_whisper", "Groq Whisper", "whisper-large-v3-turbo") }
    val cfWhisper by lazy { helper("cloudflare", "cf_whisper", "Cloudflare Whisper", "@cf/openai/whisper-large-v3-turbo") }
    val cfText by lazy { helper("cloudflare", "cf_text", "Cloudflare Gemma", "@cf/google/gemma-4-26b-a4b-it") }
    /** Gerçek 16:9/9:16 çizer ve karakter örneği kabul eder; flux-1-schnell yedeğidir (kare, örneksiz, yarı maliyet). */
    val flux2 by lazy { helper("cloudflare", "cf_flux2", "Cloudflare FLUX.2", "@cf/black-forest-labs/flux-2-klein-4b", Kind.IMAGE) }
    val helpers by lazy { listOf(geminiLite, whisper, cfWhisper, cfText, flux2) }

    // ---- katmanlar: her iş hangi servislerle, hangi sırayla ----
    /** Sözlerin kelime kelime zamanı. */
    val hearing by lazy { listOf(whisper, cfWhisper) }
    /** Şarkıyı dinleyebilenler. */
    val listening by lazy { listOf(byId("gemini"), geminiLite) }
    /** Sahne yazımı: önce ücretsizler, sonra kullanıcının açtığı ücretliler. */
    val writing by lazy { all.filter { it.kind == Kind.TEXT }.let { t -> listOf(t.first(), geminiLite) + t.drop(1).filter { !it.paid } + cfText + t.filter { it.paid } } }
    /** Görsel denetimi: geniş hakkı olan önce, Flash'ın az hakkı en sona. */
    val looking by lazy { listOf(geminiLite, byId("mistral"), cfText, byId("gemini")) }
    val drawing by lazy { listOf(flux2) + all.filter { it.kind == Kind.IMAGE } }
}
