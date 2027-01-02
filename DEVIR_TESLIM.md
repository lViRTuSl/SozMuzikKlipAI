# SözMüZiK KliP AI: devir teslim belgesi

Son güncelleme: 2027-01-02 · Yayındaki sürüm: **0.13.0** (`versionCode` 38, 2 Ocak 2027) · Depo: `lViRTuSl/SozMuzikKlipAI` (şu an herkese açık) · Paket: `com.virtus.sozklip` · Eski ad: SözKlip

Bu belge projeyi hiç bilmeyen birinin ya da bir yapay zekânın kaldığı yerden devam edebilmesi içindir. Yapay zekâ kuralları `AGENTS.md` dosyasındadır. Doğrulanmayan şeyler açıkça işaretlidir.

## 1. Amaç ve kapsam

Kullanıcının verdiği MP3 ve şarkı sözünden, ücretsiz bulut yapay zekâlarıyla sahne sahne müzik klibi üreten Android uygulaması. Çıktı YouTube, TikTok ve Instagram'a yüklemeye hazır MP4'tür; paylaşım metnini de yazar. Varsayılan oran 16:9.

Kapsam zamanla değişti:
1. **19 Aralık 2026:** telefonda, ücretsiz Gemini ile. Telefon içi model (SD-Turbo) denendi.
2. **19-20 Aralık:** ağır iş kullanıcının bilgisayarındaki sunucuya verildi (ComfyUI, FLUX, Wan, LM Studio).
3. **21 Aralık:** bilgisayarda üretim çok yavaş kaldı. Sahibinin kararıyla bilgisayar bağlantısı ve telefon içi model tümüyle kaldırıldı; uygulama **yalnız bulut servisleriyle** çalışır, ücretsizler varsayılandır.

## 2. Şu anki durum

- `main` = yayındaki 0.13.0. Yayınlanmamış iş yok. `claude/*` ve `ekran-sade-tasarim` dalları bitmiş işlerin ve ekran denemesinin kalıntısıdır.
- 0.10.0 uygulamanın kendini güncellediği ilk sürümdür; bundan sonraki sürümler uygulamadan iner.
- 0.11.0 sahibinin telefonunda kilitlendi (bkz. iş günlüğü, 0.12.0). 0.12.0 ve 0.13.0 sanal cihazda, **taklit servislerle** denendi; gerçek anahtarla ve gerçek telefonda henüz denenmedi.

## 3. Akış (ne nasıl çalışır)

Ekranlar: başlangıç (Son projeye dön / Yeni klip) → **Şarkı → Tarz → Sahneler → Video**. Her adımda altta tek ana düğme. Servisler, anahtarlar, kalan haklar ve model adları Ayarlar'da.

**Üretimin kuralı (0.12.0):** `AppViewModel.produce()` bütün adımları sırayla yapar, her adım yalnız **eksik** olanı tamamlar ve sonucu hemen kaydeder. İlk üretim, "Kaldığı yerden sürdür" ve "Eksik sahneleri tamamla" aynı işlevi çağırır; bu yüzden Durdur, kota, internet kopması ya da uygulamanın kapanması nerede olursa olsun iş oradan sürer. Süren işin tek sahibi `WorkRunner`dır: `busy` yalnız oradan değişir, yeni iş durdurulan eskisinin kapanmasını bekler. Yeni kod `busy`yi elle değiştirmez, `viewModelScope.launch` ile ikinci bir üretim başlatmaz.

1. **Ses analizi** (`render/AudioTools`): süre ve ritim.
2. **Söz zamanlama:** LRC varsa o; yoksa Whisper (Groq, yedeği Cloudflare; kelime kelime) ve `ai/WordAlign` ile sözlere hizalama (en az %35 eşleşme); yoksa Gemini ses; o da yoksa tahmin.
3. **Şarkıyı dinleme** (`data/SongMood`): Gemini şarkıyı bir kez dinler (en çok 14 MB), duygu, tempo ve bölümler sahne istemlerine girer. Karaoke zamanlamasına dokunmaz.
4. **Sahnelere bölme ve istem yazma** (`ai/Planner`): ritme oturan sahneler, onarlı parçalar hâlinde istem; her parça gelince kaydedilir, yanıtta atlanan sahne yeniden sorulur, kesik JSON kurtarılır; hiçbir servis yazamazsa yedek tarif konur ve sonraki "tamamla"da çizilmemiş olanlar yeniden yazdırılır. Son istem en çok 1500 karakter.
   Her sahnede `person` bilgisi vardır: manzara ve enstrüman sahnelerinde karakter yoktur, onlara karakter tarifi ve örneği gönderilmez.
   **Karakter** (`data/ProjectJson.kt` `Cast`, 0.13.0): Tarz adımında "Referans görsel ver" düğmesi; referans yoksa altında "Tüm görsellerde aynı karakter olsun" kutusu (yeni klipte açık gelir, eski projelerde kapalı sayılır). Referans varsa görünüşü bir kez Cloudflare Gemma'ya yazdırılır ve tarifler ona uydurulur; okunamazsa tarifler görünüşten söz etmez. Referans yok ve kutu açıksa tariflerden sonra bir karakter çizilir ve üretim **onay için durur** (`askCharacter`; bildirim de gider): onayla, yeniden çiz, kendi görselini ver ya da karaktersiz sürdür. Onaylanan karakter ya da referans, kişili her sahnenin çizimine 504 piksellik JPEG olarak eklenir. Referans yalnız Cloudflare'e gider; çizilen sahneleri denetim servisleri görür. Karakter üretimin ortasında değişirse yalnız çizilmemiş sahnelerin tarifi yeniden yazılır.
5. **Görsel** (`ai/ImageGen`, `ai/CloudAi`): sıradaki etkin servis, aynı anda 3 sahne. Aksayan sahneler sonda bir kez daha denenir (servisin geri çevirdiği tarif sade tarifle). Servis kalmazsa iş durur ve her servisin neden çalışmadığı yazılır.
6. **Görsel denetimi** (`ai/SceneAudit`): görsel okuyabilen servis 8 görsele tek istekte bakar; yazı ya da kesik baş varsa yeniden üretilir; aynı yanıtta kişinin soldan ve sağdan sınırı da gelir (`subjectL/R`, dik video kadrajı için). En çok 2 tur, toplam en çok max(4, görsel/2), yalnız ücretsiz servislerle. Kullanıcı fotoğrafı ve elle yenilenen sahne denetlenmez.
7. **İnceleme ve onay** (`ui/SceneViewer`, 0.11.0): görsele dokununca tam ekran açılır (kaydırma, yakınlaştırma, Onayla, Değiştir, Yeniden çiz, Tarif, Sil). "Değiştir" galeriden ya da dosya yöneticisinden seçtirir; `data/PhotoImport` seçileni doğru yönde, en çok 2560 piksellik JPG yapar. Üretilen her görsel onaysız başlar (`Scene.approved`) ve yalnız uygulamanın özel alanında durur. Onaylanınca `Download/SozMuzikKlipAI/<başlık>/` altına `sahne_NN.jpg`, varsa `sahne_NN.mp4` ve `sahneler.txt` yazılır. Görsel değişir ya da sahne silinirse onay düşer, klasördeki kopyası kaldırılır. Video ancak bütün sahneler onaylıyken oluşturulur. 0.10.0 ve öncesinin projelerinde kayıtta onay alanı yoktur; hazır görseller onaylı sayılır (zaten klasördeydiler).
8. **İsteğe bağlı AI video:** fal.ai (ücretli) ile her görsel kısa videoya çevrilir.
9. **Kurgu** (`render/VideoRenderer`): Ken Burns, geçiş, ritim nabzı, karaoke; galeriye `Movies/SozMuzikKlipAI`. "İkisi de" seçiliyse aynı 16:9 görsellerden önce yatay, sonra dik (9:16) video çıkar, ek görsel hakkı harcanmaz. Dik videoda `render/Reframe` kişinin olduğu dilimi seçer: kişi dar yer kaplıyorsa görsel ekranı doldurur, genişse kişi kesilmeyecek kadar küçülür ve boşluk bulanık hâliyle dolar; kişinin yeri bilinmiyorsa (denetlenmemiş ya da kullanıcı görseli) hiç kırpılmaz.

`WorkService` işi ön plan servisi ve uyanık kalma kilidiyle sürdürür. Proje `work/project.json` ile saklanır (`data/ProjectJson`); yeni şarkı "Klibi hazırla"ya basılana dek `next.mp3`te bekler, eski proje bozulmaz.

Klip başına Gemini Flash'a yaklaşık 5, Flash-Lite'a yaklaşık 5 istek gider (3,5 dakikalık şarkı). Dinleme ve denetim isteğe bağlıdır; servis yoksa atlanır.

## 4. Servis düzeni

- Bütün servisler `data/Providers.kt` listesindedir; **listedeki sıra deneme sırasıdır.** Yeni servis buraya eklenir, istek kodu `ai/CloudAi.kt`ye yazılır.
- Varsayılan açık olanlar: Gemini, Groq, Cloudflare, Pollinations (anahtar girilirse). Gerisi kullanıcı anahtar girip açarsa çalışır. Ücretsizler her zaman ücretlilerden önce denenir (`Provider.paid`).
- **Katmanlar** (`Providers.hearing / listening / writing / looking / drawing`), deneme sırasıyla:

| İş | Servisler |
|---|---|
| Söz zamanı | Groq Whisper → Cloudflare Whisper → Gemini Flash → Flash-Lite → tahmin |
| Şarkının duygusu | Gemini Flash → Flash-Lite |
| Sahne yazımı | Gemini Flash → Flash-Lite → Groq → OpenRouter (ücretsiz) → Mistral → Cloudflare Gemma → açılan ücretliler |
| Çizim | Cloudflare FLUX.2 klein 4B (gerçek oran, karakter örneği) → Cloudflare FLUX.1 schnell (kare, örneksiz) → Pollinations → açılan ücretliler |
| Karakter çizimi | yalnız FLUX.2; olmazsa üretim örneksiz sürer ve kullanıcıya söylenir |
| Referansın görünüşü | yalnız Cloudflare Gemma |
| Görsel denetimi | Flash-Lite → Mistral → Cloudflare Gemma → Gemini Flash |
| AI video | fal (ücretli) |

- **Yardımcı modeller** (`Providers.helpers`): aynı anahtarla çalışan ama kotası ayrı modeller (Flash-Lite, Whisper, Gemma, FLUX.2). Ayrı kartları yoktur; anahtarı ve açık/kapalı ayarını `host` servisten alır, kota işaretleri kendilerinindir.
- **Yedeğe geçiş** tek yerdedir: `ai/Failover`. Kota/anahtar sorunu servisi o çalışmada kapatır; üst üste aksayan da kapanır; geri çevrilen istek (400) yalnız o sahneyi etkiler; dakikalık sınırda ve internet kopunca sınırlı süre beklenir. `CancellationException` hiçbir yerde servis hatası sayılmaz; yeni `catch (e: Exception)` yazarken önce onu yukarı at.
- **Ağ:** bütün istekler `ai/Net.kt` `fetch` ile gider: durdurunca bağlantı kesilir, süre sınırı vardır (metin 90, ses 120, görsel 75, sorgu 20 sn).
- **Hata sözleri:** `ai/Trouble` bütün servis hatalarını düz Türkçe birkaç duruma indirger; ekrana ham ileti basılmaz.
- `Limits` dakikalık sınırı günlük kotadan ayırır. Groq ve Gemini'nin dakikalık iletilerinde de "billing" geçer; bu kelime tek başına bakiye bitti sayılmaz. Servis bekleme süresi söylüyorsa o kullanılır, yoksa Gemini 08:00 UTC, ötekiler 00:00 UTC. Kullanıcı üretimi her başlattığında "hak doldu" işaretli servis bir kez daha yoklanır (`Prefs.secondChance`).
- `Prefs` anahtarları: `k_` anahtar, `x_` ek alan, `m_` model, `on_` açık/kapalı, `ue_/ut_` son sorun ve zamanı, `ux_` kota işareti; günlük sayaç UTC'ye göre.

### Servis kontrolü (2 Ocak 2027, yalnız resmî belgelerden; hiçbirine anahtarla istek atılmadı)

- **Gemini:** ücretsiz sınırlar model başına ve proje başınadır. Forumda Flash 3.8 için günde 20, Flash-Lite 3.5 için günde 500 istek yazıyor (kesin sayı AI Studio'da görünür). `gemini-3.5-flash-lite` ücretsiz katmanda yazı, görsel ve ses alır (fiyat sayfası). Flash'ın varsayılan düşünme düzeyi "medium"; uygulama "low" ister, kabul edilmezse ayarsız yineler. `gemini-2.5-flash-image` 15 Mart 2027'de kapanıyor → `gemini-3.1-flash-lite-image`.
- **Groq:** `gpt-oss-120b` ve `whisper-large-v3-turbo` sürüyor.
- **Cloudflare:** günde 10.000 nöron, bütün modeller aynı havuzdan harcar (`Prefs.spend` yaklaşık sayar). FLUX.2 klein 4B 1 megapiksele kadar 104,2 nöron, örnek görsel megapiksel başına 21,48 (504 pikselde ~4): günde ~95, karakter örneğiyle ~91 görsel. Çok parçalı form ister; ölçü 256-1920, örnekler `input_image_0..3` ve 512 pikselden küçük. Uygulama 1360x768, 768x1360 ve 1024x1024 ister (1 megapiksel altı). flux-1-schnell ~58 nöron (günde ~170). Gemma 4 ücretsiz planda açık. Günlük hak iletisi 3036/429, geçici doluluk 3040/429.
- **OpenRouter:** eski varsayılan `openrouter/auto` ücretliydi → `openrouter/free` (10 krediden az alınmışsa günde 50 istek). Elle model yazan kullanıcıya dokunulmaz.
- **Mistral:** `mistral-small-latest` görsel de okur; ses servisi kelime zamanı vermediği için zamanlamada kullanılmaz.
- **Pollinations:** artık anahtar şart; anahtarsız deneme kaldırıldı.
- **Together AI:** görsel üretimini bırakmış → listeden çıkarıldı.
- **OpenAI:** `gpt-5-mini` ve `gpt-image-1` kapandı → `gpt-6.1-terra`, `gpt-image-2.5-flare`. **DeepSeek:** `deepseek-chat` kaldırıldı → `deepseek-flash`.
- **fal:** `flux/schnell` belgede duruyor. **Replicate, Stability, Anthropic ve fal video** ayrıca kontrol edilmedi.
- Uygulamada gömülü anahtar yoktur; her kullanıcı kendi anahtarını girer. Anahtarlar telefonda ayarlarda durur.

## 5. Depo haritası

```
app/src/main/java/com/virtus/sozklip/
  AppViewModel.kt (akışın tamamı)  WorkRunner.kt (süren işin tek sahibi)  MainActivity.kt  WorkService.kt
  ai/      Planner, CloudAi, GeminiCloud, Net (istek), Failover (yedeğe geçiş), Trouble (hata sözleri), Limits, ImageGen, SceneAudit, WordAlign, SafeDns (DNS hatasında DoH)
  data/    Providers, Prefs, Models (stiller, oranlar), Lyrics, SongMood, ProjectJson, ProjectStore (görünen klasör), PhotoImport, Gallery
  render/  AudioTools, VideoFrames, VideoRenderer, Reframe (dik video kadrajı)
  ui/      Screens, SceneViewer (tam ekran sahne), Settings, StyleArt, Theme, UpdateUi
  update/  Updater (kendini güncelleme)
app/src/test/ CoreTest, UretimTest (takılma durumları)       app/src/androidTest/ AkisTest (dört adımlı akış, taklit servislerle: NetHook)
app/imza/parmakizi.txt       beklenen imza parmak izleri (gizli değildir)
tools/                       imzala.sh, guncelleme_dene.sh, kendini_guncelle_dene.sh, ekran_dene.sh
```

Kotlin + Compose, minSdk 26, targetSdk 35, JDK 17, Gradle 8.11.1 (depoda `gradlew` yok).

## 6. Derleme, test, yayın

```bash
gradle testReleaseUnitTest assembleRelease
tools/ekran_dene.sh          # açık bir sanal cihazda akışı düğmelere basarak dener
```

**`main`'e giden her commit yayını başlatır.** İş akışında yol süzgeci yoktur. Bu yüzden:
- Yayın istenmeyen her commit'te (belge dahil) mesaja `[skip ci]` yaz ya da dalda çalış.
- Yayın için: `versionCode` ve `versionName` artır, sahibine sor, "Yayınla" deyince `main`'e al.
- Sürüm numarası artmadan `main`'e giderse aynı sürümün APK'sı üzerine yazılır.

Sıra: derle + birim test → iki anahtarla imza → Android 8, 11, 13, 14, 16 sanal cihazlarında son sürümün ve 0.2.0'ın üstüne kurulum → 0.0.1 numaralı deneme kopyası kendini güncelleyebiliyor mu → yayın. Biri geçmezse yayın olmaz.

**Kendini güncelleme** GitHub'ın herkese açık sürüm sayfasından çalışır: uygulama öne gelince en çok 6 saatte bir bakar. **Depo özel yapılırsa güncelleme durur.**

## 7. İmza

Her sürüm iki anahtarla imzalanır (`tools/imzala.sh`): Android 12 ve altı eski anahtarı, 13 ve üstü yeni anahtarı görür. Anahtarlar depoda değil, Actions gizli değeri `IMZA_PAKETI` içindedir; yedeği sahibindedir. Parmak izi `app/imza/parmakizi.txt` ile tutmazsa derleme durur. Tek anahtarla ya da eski bir daldan imzalanmış APK yayınlanırsa Android 13 ve üstü bir daha güncellenemez. Depoya anahtar ya da parola geri konmaz.

## 8. Sahibinin kararları

- **Videoda karaoke dışında hiçbir yazı olmaz**; karaoke kapalıysa hiç yazı yok. Görsel modelin resme çizdiği yazı da buna dahildir.
- İstemler sözleri kelimesi kelimesine değil anlamı ve duygusuyla sinematik sahneye çevirir; ayrıntılı (ışık, kamera, renk, ortam, ifade), 80-120 kelime; istemde söz ya da tırnak geçmez (`Planner.clean`). Amaç müziğin ruhunu hissettirmek.
- Tutarlı karakter ve stil. Manzara ve karakter odaklı orta-geniş çekim; baş ve beden merkezde, yakın yüz çekimi yok. Oranı uymayan görsel kırpılmaz, kenarları kendi bulanık hâliyle dolar.
- Yalnız bulut; bilgisayar bağlantısı geri gelmez. Öncelik ücretsiz servisler; birkaç video ve bekleme yeterli.
- Servis hata verirse sıradakine geçilir, kullanıcıya kısaca bildirilir.
- Tasarım sade ve kolay: gereksiz şey ekranda durmaz.
- Her anahtar alanında resmi sayfayı açan düğme, adımlar, Yapıştır/Göster/Kaydet bulunur.
- Aynı servise birden çok hesap açarak ücretsiz hakkı çoğaltma yolu yapılmaz; havuz farklı servisler arasındadır.
- Onaylanmamış görsel galeride ve telefonun görünen klasörlerinde yer almaz; proje klasörü onaydan sonra oluşur (30 Aralık 2026).
- Yayın her seferinde sorulur.

## 9. Bilinen sorunlar ve doğrulanmayanlar

- Cloudflare dışında ücretsiz görsel yedeği ancak Pollinations anahtarı girilirse var.
- Cloudflare `flux-1-schnell` boyut ayarı almaz, kare üretir ve karakter örneği kabul etmez; yalnız FLUX.2 çalışmazsa devreye girer.
- FLUX.2 karakter benzerliğinin gerçek sonucu görülmedi (anahtar yok). Model yalnız bir örnek görselden gider; yüz birebir aynı çıkmayabilir.
- fal.ai "data URI" görseli her modelde kabul etmeyebilir; görsel 1280 piksele küçültülüp gönderiliyor.
- Runway, Luma, Kling, Veo resmî API ayrıntıları doğrulanamadı; bunlar yalnız fal model alanından kullanılabilir.
- Eski anahtar bir dönem depodaydı; Android 12 ve altında geçerliliği sürdüğü için kullanıcılar APK'yı yalnız resmî sürüm sayfasından almalı.

## 10. Açık işler

1. **"Video oluşturma" ikinci seçeneği:** 27 Aralık'ta istendi (MP3 + söz akışı aynen kalsın, ana ekrana istem + görselle video üretme eklensin; birden çok video servisi, kredisi olan kendiliğinden kullanılsın, odak ücretsiz haklar). Araştırma yapıldı: Agnes AI ücretsiz video API'si aday, günlük sınırı ve gizliliği belirsiz; öteki ücretsiz haklar tek seferlik. Sahibi "Şimdi değil" dedi. **Kendisi açana kadar başlanmaz.**
2. **Deponun kapatılması:** 20 Aralık'ta "tam sorunsuz çalışınca kapatırız" denmişti; artık kendini güncelleme açık depoya bağlı. Kapatılacaksa önce güncelleme için ayrı açık bir sürüm deposu gerekir. Karar sahibinin.
3. Pollinations anahtarı önerildi (çizimde ikinci ücretsiz servis; hak miktarı doğrulanamadı), seçilmedi.
4. Ücretli Gemini video önerildi, seçilmedi.

## 11. İş günlüğü

En yeni üstte. Her iş buraya tarihli olarak eklenir.

- **2027-01-02 · 0.13.0** İstek: gerçek 16:9 görsel, bütün klipte aynı karakter, tek üretimden iki video; başlamadan önce referans görsel verme düğmesi, verilmezse altında "aynı karakter" kutusu. Yapılan: bölüm 3 ve 4'teki karakter düzeni, FLUX.2 klein 4B, "İkisi de" seçeneği ve `Reframe`. Claude'un seçimleri (sahibine bildirildi): kutu açık gelir; karakter sahnelerden önce onaya sunulur; kişisiz sahnelere karakter konmaz; referans görsel yalnız Cloudflare'e gönderilir. **Denendi:** birim testleri (karakter seçimi, eski proje kaydı, dik kadrajda kişinin kesilmemesi) ve sanal Android 14'te taklit servislerle `AkisTest`: referans ver/kaldır, karakteri onaylama ve yeniden çizme, örneğin yalnız kişili sahnelere gitmesi, 1360x768 isteği, hak dolması ve sürdürme, iki videonun ölçüsü ve süresi. **Denenmedi:** gerçek anahtarla FLUX.2 çizimi ve karakter benzerliği, gerçek telefon.

- **2027-01-02 · 0.12.0** İstek: 0.11.0'da "Eksik sahneleri tamamla" çalışmıyor, üretim yarım kalıyor; akıllıca tasarlansın, servisler kontrol edilip her katmanda verimli kullanılsın. **Neden:** Durdur'a basınca ekran hemen "durdu" diyor ama eski iş, yanıt bekleyen ağ isteği yüzünden dakikalarca kapanmıyordu; ardından başlatılan yeni işin durumunu geç kapanan eski iş siliyordu. Ekran "Yarım kaldı" derken yeni iş arkada sürdüğünden düğme "Önce süren iş bitsin" deyip reddediyordu. Ayrıca iptal servis hatası sayılıyor ("StandaloneCoroutine was cancelled"), iptal edilen iş bütün servisleri dolaşıp hepsini bozuk işaretliyor, Groq ve Gemini'nin dakikalık sınırı içindeki "billing" kelimesi yüzünden günlük sanılıyor, tek sahnenin geri çevrilmesi görsel servisini bütün tur için kapatıyordu. **Yapılan:** bölüm 3 ve 4'teki düzen (WorkRunner, produce, Failover, Net, Trouble, katmanlar, yardımcı modeller), güncel modeller, eski hata kayıtlarının bir kez silinmesi, arka plan servisinin güvenli açılıp kapanması. **Denendi:** birim testleri (durdurup yeniden başlatma, yanıt vermeyen servis, bütün servislerin durması, internet kopması, dakikalık sınır, kaldığı yerden tarif yazımı, gerçek servis iletileri) ve sanal Android 14'te `AkisTest` taklit servislerle: Gemini yanıt vermezken Durdur ve hemen sürdürme, Groq ve Cloudflare Whisper'ın olmaması, bir tarifin geri çevrilmesi, görsel hakkının yarıda dolması, uygulamanın kapanıp açılması, eksiklerin hazırlara dokunmadan tamamlanması, denetim, onay, video. **Denenmedi:** gerçek telefon, gerçek anahtarlar; Cloudflare Whisper/Gemma ve Flash-Lite'ın gerçek yanıtları.

- **2026-12-31 · 0.11.0** İstek (30 Aralık): sahne görseli büyük açılıp incelensin, beğenilmeyen galeriden ya da dosya yöneticisinden değiştirilsin, onaylanmayan görsel galeride görünmesin. Yapılan: 3. bölümdeki "İnceleme ve onay". Eski alt pencere kalktı, içindeki bütün işlemler tam ekrana taşındı. Nasıl denendi: birim testleri (onayın saklanması, eski proje kaydı) ve sanal Android 14'te `AkisTest`: tam ekran, çift dokunuş ve iki parmakla yakınlaştırma, galeriden ve dosya yöneticisinden seçim, yan çekilmiş fotoğrafın düzelmesi, bozuk dosyada eski görselin kalması, onaydan önce klasörün boş olması, tek ve toplu onay, onaylı sahnelerden video, değişen görselin klasörden kalkması. Sahne görselleri örnek resimdi. Denenmedi: gerçek telefon, gerçek servis anahtarıyla üretim, AI video kopyasının (`sahne_NN.mp4`) klasöre yazılması, Android 8-9'da klasöre yazma. Yayın bir gün gecikti: GitHub'da 30 Aralık akşamı genel derleme makinesi arızası vardı. İlk sanal deneme sistemin "yanıt vermiyor" penceresi yüzünden kesildi; `ekran_dene.sh` artık bu pencereyi kapatır.
- **2026-12-30** Devir belgesi, `AGENTS.md` ve `CLAUDE.md` eklendi. Kod değişmedi, sürüm çıkmadı.
- **2026-12-29 · 0.10.0** Dört adımlı sade arayüz ve uygulamanın kendini güncellemesi (0.9.1 olarak ayrı çıkmadı, birlikte yayınlandı).
- **2026-12-29 · 0.9.0** Gemini ile görsel denetimi ve şarkıyı dinleyip duyguyu sahnelere katma. Neon stilinden tabela ifadesi çıkarıldı.
- **2026-12-26 · 0.8.1** İmza yenilendi, anahtar depodan kaldırıldı; özellikler aynı.
- **2026-12-22 · 0.8.0** 18 maddelik inceleme listesi: arka plan servisi, kota ayrımı, proje kaydı, tek yeniden deneme, kolay anahtar kaydı, birim testleri.
- **2026-12-22 · 0.7.4** Baş kesilmesi: kırpmadan sığdırma, kadraj kuralları.
- **2026-12-21 · 0.7.3** Servis hatasında sıradakine geçiş, uzun planı parçalı yazma.
- **2026-12-21 · 0.7.2** Yeni ad: SözMüZiK KliP AI. **0.7.1** videoda karaoke dışında yazı yok. **0.7.0** kelime kelime karaoke, kota ekranı.
- **2026-12-21 · 0.6.0** Bilgisayar ve telefon içi model kaldırıldı; servis ayarları. **0.5.0-0.5.1** varsayılan bulut akışı.
- **2026-12-20 · 0.4.1-0.4.7** Windows sunucusunun kurulum, güncelleme ve ekran kartı uyumu (artık kodda yok).
- **2026-12-19 · 0.1.0-0.4.0** İlk sürüm; Cloudflare/Pollinations görsel; telefon içi model; Windows sunucusu.

## 12. Commit geçmişi

30 Aralık 2026'ya kadar olan bütün commit'ler; sonrası için `git log`.

- 2026-12-29 `86c418e` Geçici ekran denemesi iş akışı kaldırıldı, Ayarlar açıklaması netleşti
- 2026-12-29 `4a002b7` Ekran denemesi: açılışta yavaş cihazı bekle, hatada görüntü al
- 2026-12-29 `7efa1ae` Sade arayüz: durum çubuğu, servis uyarıları ve metin düzeltmeleri
- 2026-12-29 `5d4b7ae` 0.10.0: dört adımlı sade arayüz (Şarkı, Tarz, Sahneler, Video)
- 2026-12-29 `b109df6` Derleme: sürüm adını ilk satırdan oku
- 2026-12-29 `f558987` 0.9.1: uygulama kendini GitHub sürümlerinden günceller
- 2026-12-29 `0157503` 0.9.0: Gemini ile görsel denetimi ve şarkı dinleme
- 2026-12-25 `add3b59` Eski imza anahtarı depodan kaldırıldı [skip ci]
- 2026-12-25 `c710a76` v0.8.1: imza yenilendi, özellikler aynı
- 2026-12-22 `445a379` v0.8.0: inceleme listesinin tamamı, kolay anahtar kaydı, proje kaydı, arka plan servisi, birim testleri
- 2026-12-22 `6c481cd` v0.7.4: karakterin kafası kesilmesin; oranı uymayan görsel kırpılmadan sığdırılır, manzara ve karakter odaklı istemler
- 2026-12-21 `2654752` v0.7.3: hata veren servisten sıradakine geçip bildirme, Cloudflare seed hatası, uzun planı parçalı yazma
- 2026-12-21 `7a3ffed` v0.7.2: uygulama adı SözMüZiK KliP AI
- 2026-12-21 `4cdad65` v0.7.1: videoda karaoke dışında yazı yok (başlık kaldırıldı), görsel istemlerinden söz/tırnak temizlenir, ayrıntılı sinematik istemler, negatif istem
- 2026-12-21 `006bc9e` v0.7.0: Whisper ile kelime kelime karaoke, ana ekranda kota/kullanım ve aç/kapa, kotası biten servisi atlama, sahneleri Download/SozKlip'e kaydetme
- 2026-12-21 `949d8b9` v0.6.0: bilgisayar ve cihaz içi model kodu kaldırıldı; sağlayıcı ayarları (metin/görsel/video), etkin olanlarla yedek zinciri, fal ile AI sahne videosu
- 2026-12-21 `39d4406` v0.5.1: anahtar alanlarına resmi sayfayı açan düğme ve adım adım açıklama
- 2026-12-21 `4999c21` v0.5.0: varsayılan bulut akışı (Gemini/Groq istem, Cloudflare FLUX → Pollinations görsel, telefonda kurgu); bilgisayar isteğe bağlı
- 2026-12-20 `1e997b3` v0.4.7: gerçek motor (ROCm/CUDA/DirectML/CPU) gösterilir; 8 GB AMD'de SDXL Turbo; RX 6000 için fp16 ipucu
- 2026-12-20 `3fb5872` v0.4.6: LM Studio modeli lms ile yüklenir (16k bağlam), ComfyUI Desktop kayıt defteri/kısayol/ayar taraması, tekrarlanan hata yok
- 2026-12-20 `74d9293` v0.4.5: kurulum eski sürümü kurmaz, varsa son sürümü indirir; yeniden başlatmada PyInstaller geçici klasör uyarısı giderildi
- 2026-12-20 `0544781` v0.4.4: güncellemeden sonra sunucu kendini doğrudan yeniden başlatır, tek kopya kilidi, güvenlik duvarı denetimi, masaüstü bekçisi
- 2026-12-20 `3a2a402` v0.4.3: GGUF düğümü ComfyUI Desktop'a kurulup uygulama yeniden açılır; hata metni tam görünür
- 2026-12-20 `bd0703e` v0.4.2: ComfyUI klasörünü çalışan ComfyUI'den al, okunmayan yazılar, AMD'de video kapalı, kodlayıcı açılışta denenir
- 2026-12-20 `874233c` v0.4.1: sistem tepsisi simgesi, ComfyUI Desktop/LM Studio taraması, güncelleme düğmesi ve otomatik güncelleme
- 2026-12-19 `0ac78ec` v0.4.0: ekran kartına göre otomatik mod (FLUX/SDXL Turbo), AMD/Intel/CPU kodlayıcı, ComfyUI Desktop desteği, çoklu bilgisayar; Wan kare kurgusu düzeltildi
- 2026-12-19 `6c6afae` v0.3.3: LM Studio model seçimi (yüklü model / açılır liste)
- 2026-12-19 `b89cfc3` Sunucu v0.3.2: ffmpeg yeni sürüm uyumu (filter_complex doğrudan), yarım dosya korunması, yeniden dene yalnız eksik adımları yapar
- 2026-12-19 `96caab4` v0.3.1: FLUX VAE erişimsiz aynadan + SHA-256 doğrulama, işten önce ön kontrol ve otomatik kurulum, ComfyUI hatası okunur, model adları ComfyUI'den, canlı iş detayı + önizleme, kaldığı yerden yeniden dene
- 2026-12-19 `ad30ad0` v0.3.0: tüm ağır iş bilgisayarda (iş kuyruğu: Qwen istem, FLUX görsel, Wan video, ffmpeg/NVENC kurgu), İşler ekranı, arka plan takibi ve bildirim, yerel süre hatası düzeltmesi
- 2026-12-19 `625098c` Sunucu v0.2.3: takılma düzeltmeleri (tek kopya, noconsole çıktı, hızlı /hello, kök sayfa), erişim kısıtı kaldırıldı (kullanıcı kararı)
- 2026-12-19 `867422d` Sunucu: güvenlik duvarı tüm profiller, kurulum sonunda çalıştığını doğrula, gerekirse doğrudan başlat, ayrıntılı kayıt
- 2026-12-19 `e0124df` Sunucu kurulumu kendini kapatıyordu: taskkill kendi sürecini dışarıda bırakır, hata penceresi
- 2026-12-19 `0935a9f` v0.2.0: SözKlip Sunucu (Windows uzaktan yönetim + ComfyUI/LM Studio), telefonda Bilgisayar ekranı ve bilgisayarda üretim
- 2026-12-19 `a7bac89` Sabit imza anahtarı: güncellemelerde ayarlar korunur
- 2026-12-19 `caeb01e` Model indirme: gerçek SHA-256 (HF API), kopmada kaldığı yerden 8 kez devam
- 2026-12-19 `35eb7d0` v0.1.4: DNS hatasına DoH yedeği, servis hata mesajları ekranda, DNS hatasında yeniden deneme
- 2026-12-19 `500e738` Telefonda üretim hatasını göster
- 2026-12-19 `9932e80` v0.1.3: telefonda internetsiz görsel üretimi (SD-Turbo ONNX), model indir/doğrula
- 2026-12-19 `c25d63d` v0.1.2: Cloudflare FLUX ve yeni Pollinations kaynağı, ağ hatasında hızlı geçiş, sahne ilerleme metni, daha az sahne
- 2026-12-19 `5ef9f6b` Derleme düzeltmesi
- 2026-12-19 `ef57afd` Görseller sırayla, bekleme ve artan yeniden deneme; daha az sahne
- 2026-12-19 `ee0466e` Varsayılan format 16:9, APK'yı sürüm olarak yayınla
- 2026-12-19 `473b1de` SözKlip ilk sürüm
