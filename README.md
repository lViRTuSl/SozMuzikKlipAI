# SözMüZiK KliP AI
MP3 + şarkı sözünden yapay zekâ ile sahne sahne müzik klibi üreten Android uygulaması (ViRTuS).

Akış: ses analizi (süre + ritim) → söz zamanlama (LRC / Whisper / Gemini ses) → Gemini şarkıyı dinler (duygu, tempo, bölümler) → ritme oturan sahneler → sözlerin ve müziğin duygusunu yorumlayan sahne istemleri → karakter (referans görsel ya da onaylanan çizim) → görseller (Cloudflare FLUX.2 / FLUX.1 / Pollinations…) → Gemini görsel denetimi (yazı ya da kesik baş varsa yeniden üretim) → görselleri inceleme, değiştirme ve onay → cihazda video (Ken Burns, geçiş, ritim nabzı, karaoke altyazı; istenirse aynı görsellerden hem 16:9 hem 9:16) → galeriye kayıt + paylaşım metni.

Arayüz: dört adım (Şarkı → Tarz → Sahneler → Video), her adımda altta tek ana düğme; servisler ve anahtarlar Ayarlar'da. `tools/ekran_dene.sh` akışı sanal cihazda düğmelere basarak dener.

APK: GitHub Actions → "APK" iş akışı → SozKlip-apk.

Güncelleme: uygulama öne gelince (en çok 6 saatte bir) GitHub sürümlerine bakar, yeni APK'yı indirir ve Android'in kurulum ekranını açar. Depo özel yapılırsa bu çalışmaz.

İmza: her sürüm iki anahtarla imzalanır (`tools/imzala.sh`): Android 12 ve altı eski anahtarı, 13 ve üstü yeni anahtarı görür. Anahtarlar depoda değil, GitHub Actions gizli değeri `IMZA_PAKETI` içindedir. Sürümü yalnız Actions yayınlar; tek anahtarla imzalı APK yayınlanırsa Android 13+ cihazlar bir daha güncellenemez.
