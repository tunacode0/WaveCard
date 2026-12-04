# WaveCard — Platform Eşitlik Listesi

Mac, Windows ve Android **paralel** geliştirilir. Bir platformda eklenen/değişen her özellik burada
işaretlenir ve diğer ikisine aynı turda taşınır.

Durum: ✅ var · ⏳ planlandı (port bekliyor) · ➖ bu platformda karşılığı yok / farklı çözüm

Ürünler:
- **Mac** (referans): menü çubuğu kartı — `WaveCard/` (SwiftUI)
- **Windows**: aynı kart, sistem tepsisinden — C# + WinUI 3 + Win2D (henüz başlamadı)
- **Android**: tek uygulama **WaveCard** = **Ada** (kamera deliğinden açılan dalgalı ada, her müzik uygulamasıyla) + **Çalar** (Samsung Music benzeri). Plan: [android/PLAN.md](android/PLAN.md). Eski not: şimdi çalıyor ekranı + mini oynatıcı kart tasarımında —
  Kotlin + Jetpack Compose + Media3 (henüz başlamadı). Sistem medya bildirimini uygulama çizemez
  (Android 13+); Samsung One UI 9'da sistem zaten dalgalı oynatıcıyı gösterir.

## Ortak (tek tanım, üç platformda birebir)
| Öğe | Mac | Windows | Android |
|---|---|---|---|
| Tema dosyası `.wavetheme` (JSON şeması, hoşgörülü okuma) | ✅ | ⏳ | ⏳ |
| Dalga motoru (bant seviyeleri, faz, akış yönü, demo ritim) | ✅ | ⏳ | ⏳ |
| Sürüm numarası ortak (MAJOR.MINOR.PATCH; büyük → 1.1.0, küçük → 1.0.x) | ✅ | ⏳ | ⏳ |
| Tema Stüdyosu demo ritmi varsayılan **kapalı** (1.0.1) | ✅ | ⏳ | ⏳ |
| Tempo eşitleme (1.1.0): BPM sesten ölçülür (bas/tiz başlangıç zarfı, 256 örnek adım, ~6,5 sn öz-ilinti, 120 BPM ön kabulü, yarım tempo düzeltmesi); hız = BPM/120 (0,55–1,7), BPM yoksa 1; varsayılan açık, kapalıyken elle hız 25–200 %. Spotify audio-features 2024'ten beri kapalı | ✅ | ⏳ | ⏳ |
| Listeden şarkı seçince kaynak uygulama öne gelmesin (1.1.3): Spotify Web API `PUT /me/player/play` (kapsam user-modify-playback-state), olmazsa yerel komut + uygulamayı geri gizle | ✅ | ⏳ | ⏳ |
| Android ilk beta (1.1.0-beta1): Ada (kamera deliği), Mac kart düzenleri birebir, 15 tema, .wavetheme içe/dışa aktarma, kamera konumu ayarı | ➖ | ➖ | ✅ |
| Otomatik güncelleme (1.2.0): GitHub Releases'ten 6 saatte bir denetle, indir, doğrula (paket/sürüm/imza), kur. Mac: "v…" + .dmg, kart kapalıyken değiştir + yeniden başlat · Android: "android-v…" + .apk, PackageInstaller (imza sertifikası eşleşmeli) | ✅ | ⏳ | ✅ |
| Ada: açmak için basılı tutma 220 ms, açıkken müzik uygulamasını açmak için 320 ms (Android 1.2.0-beta2) | ➖ | ➖ | ✅ |
| Kilit ekranı müzik hapı (Android 1.3.0-beta1): altta kapak dairesi + kayan başlık + ⏮ ⏯ ⏭, temaya uyar (arka plan, dalga stili/renkleri hapın alt kenarında, yazı tipi), kapağa basılı tut → hap kendi penceresinde WaveCard kartına büyür, kapanınca hapa döner | ➖ | ➖ | ✅ |
| Android 1.3.0-beta2: kilit ekranında kart açıkken / hapa dokunduktan sonra 10 sn ekran açık kalır; güncellemede onay penceresi kurulum başına tek kez (Samsung "Session destroyed" düzeltmesi) + bir kez otomatik yeniden deneme | ➖ | ➖ | ✅ |
| Android 1.3.0-beta3 performans: medya bilgisi 4 Hz önbellek, kapak parmak izi (her karede yeniden işleme hatası), katmansız kademe/soluk dalga, sahte gölge, gölgelendirici/yazı önbelleği, tema listesi önbelleği, Visualizer ≤30 Hz, uyarlanabilir 30 fps + düşük kalite (yavaş cihaz). Galaxy M31: CPU %206 → %97 | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta4 ilk açılış: baseline profile, "yavaş cihaz" kaydı kalıcı (ilk kareden 30 fps), Visualizer arka planda başlar, tema listesi önceden okunur, servis başlayınca görünmez yüzeye ısınma çizimi (gölgelendirici derleme). M31 ilk açılış takılma %80 → %14 | ➖ | ⏳ | ✅ |
| Uygulama dili (Android 1.3.0-beta6): ilk açılışta İngilizce, Dil bölümünden Türkçe (Mac'teki Ayarlar › Genel › Dil ile aynı); tüm ekran/kart/bildirim metinleri iki dilli | ✅ | ⏳ | ✅ |
| Yeni ana ekran tasarımı (Android 1.3.0-beta6): canlı kart önizlemesi, "Başlarken" izin adımları + ilerleme, gerçek kart önizlemeli tema şeridi, gruplu ayarlar (Ada / Genel), kayan dil seçici, katlanır tanılama | ➖ | ⏳ | ✅ |
| Açılış animasyonu Apple Camera Control → kamera açılışı gibi (Android 1.3.0-beta7): kenardan kavisli siyah çıkıntı (~50 ms) → kenara bağlı büyüme (~80 ms) → ~150 ms'de kopma → sönümlü, sekmesiz oturma (~400 ms); içerik %45'ten sonra belirir; hap önce içe basılır; kapanış tersi | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta8: kart kameranın ALTINDA; kameranın içinden kartın kendi oranında küçük dikdörtgen olarak çıkıp oranı bozulmadan büyür (kapanışta geri girer); hareket bulanıklığı (hıza göre, yatay/dikey; Android 12+, yavaş cihazda kapalı); beyaz ışık + içerik belirirken beyaz parlama | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta9: beyaz ışık/parlama yalnızca açılışta (kapanışta yok); ışık kartın köşelerine uyan sınırlı halka, pencerede kutu gibi kesilmiyor; kilit ekranı hapından açılan kartta renk sıçraması giderildi (kapak paleti eşzamanlı) | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta10: kilit ekranında kapağa basılı tutunca kart hapın İÇİNDEN, kendi oranında küçük bir dikdörtgen olarak çıkar ve oranı bozulmadan büyüyerek hapın önüne geçer (hap arkada yerinde kalır, örtülünce çizmeyi duraklatır); kapanırken aynı yoldan hapın içine geri girer | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta11: beyazlık Apple Camera Control videosundan kare kare ölçülerek yeniden yapıldı — şeklin çevresindeki parlak hale ve içerik üstündeki beyaz parlama kaldırıldı; yerine arkadaki ekranın tamamına eşit, yumuşak %20 beyaz perde (ayrı, dokunmayı geçiren pencere; ada ve hap üstünde net kalır; ~40 ms'de gelir, kart otururken çekilir, kapanışta yok). Kamera adasında şekil büyürken simsiyah kalır, içerik Apple'daki gibi şekil neredeyse tam boyuttayken belirir | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta12: beyaz ışık artık bir DALGA — kartın çıktığı noktadan (kamera deliği / hapın ortası) ekrana yayılan yumuşak ışık halkası, yayıldıkça genişler ve söner, arkasından hafif bir yankı; ~0,8 sn'de kaybolur. Kart ve hap ışığın üstünde net; kapanışta yok. Kartın zamanlaması değişmedi | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta13: kilit ekranının üstüne kamera (ya da gelen arama, alarm…) gelince hap Apple tarzı küçülüp bulanıklaşarak söner, kilit ekranına dönünce yaylı geri gelir (pencere olayından yalnızca paket adı; 500 ms doğrulama ile titremez); kilit açılınca birden kaybolmak yerine aynı çıkışla söner, kart açıksa önce hapın içine döner. Kilit ekranında kamera deliği adası kapalı (giriş hap; dokunuşlar sisteme geçer); hap ayarı kapalıysa ada çalışır | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta14: kilit ekranı hapı Apple'ın sıçramasız yayıyla (WWDC23 "Animate with springs": bounce 0, sertlik (2π/D)², sönüm 4π/D; giriş 0,5 sn, çıkış 0,45 sn) oranı hiç değişmeden hafifçe küçülerek ekranın altından yükselir ve kilit açılınca / üstüne uygulama gelince oraya batar (WWDC18 "Designing Fluid Interfaces": simetrik yol). Hızına göre dikey hareket bulanıklığı; giriş/çıkışta pencere alt kenara uzar ve dokunmaları geçirir | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta15: haptan açılan kart Apple yayıyla — açılış Spring(0,5 sn, bounce 0,2): Dynamic Island'ın "bilinçli esnekliği" (~%1,5 taşma), kapanış Spring(0,4 sn, bounce 0). Açılırken kapatılırsa hız korunur (yay başlangıç hızıyla çözülür; durup geri dönmez). İçerik Apple'ın blurReplace geçişi gibi bulanık+saydamdan nete gelir, kapanırken tersi (Android 12+). Kamera adası (Camera Control eşleşmesi) değişmedi | ➖ | ⏳ | ✅ |
| Android 1.3.0-beta16: kilit hapından karta geçiş koreografisi — basılı tutarken hap parmağın altında çöker (Haptic Touch), kapak haptan kalkıp kahraman olarak karta uçar ve yuvarlaktan yuvarlatılmış kareye dönüşerek kapak yerine oturur (Apple Music mini oynatıcı → büyük oynatıcı; One UI düzeninde kartın arka planına karışır), hapta boş yuva kalır; hap geri çekilip kararır, arka plan kararır ve Android 12+'da bulanıklaşır (bağlam menüsü gibi), ışık dalgası kapaktan yayılır. Kapanışta hepsi tersine | ➖ | ⏳ | ✅ |
| İlk açılış sorusu: "Sistem açılınca başlasın mı?" — yalnızca bir kez, 5 sn kilitli, kapatılamaz (1.0.2) | ✅ | ⏳ | ➖ (Android'de karşılığı yok) |
| Kapaktan palet (k-means), kapaksız şarkı paleti (FNV-1a) | ✅ | ⏳ | ⏳ |
| Renk uyumu (Analog/Tamamlayıcı/Üçlü/Monokrom, kapağı takip eden) | ✅ | ⏳ | ⏳ |
| One UI ölçüleri (1820×755 referans) | ✅ | ⏳ | ⏳ |
| 7 hazır tema (WaveCard, One UI, Neon, Minimal, Gün Batımı, Okyanus, Retro) | ✅ | ⏳ | ⏳ |
| Varsayılanlar: kart **Küçük**, sanatçı adı **açık**, tutamak %100 = boyut 0.844 / halka 1.43 taban | ✅ | ⏳ | ⏳ |

## Kart ve etkileşim
| Özellik | Mac | Windows | Android |
|---|---|---|---|
| Kart (WaveCard + One UI düzeni), açılış animasyonu | ✅ | ⏳ | ⏳ (uygulama içi) |
| Soluk dalgalar, gren, kenar ışığı, kapak parlaması | ✅ | ⏳ | ⏳ |
| Tutamakla sarma + süre önizleme baloncuğu | ✅ | ⏳ | ⏳ |
| Kaydırarak ses + ses göstergesi | ✅ | ⏳ (uygulama başına ses) | ⏳ (parmakla) |
| Kart açıkken Boşluk = oynat/duraklat, ←/→, ↑/↓, ⎋ | ✅ (kart açılınca odak alır) | ⏳ | ➖ |
| Özelleştirilebilir genel kısayollar (kart, oynat/duraklat, sonraki, önceki) | ✅ | ⏳ (RegisterHotKey) | ➖ (Hızlı Ayarlar kutucuğu / kulaklık tuşları) |
| Şarkı değişince kısa gösterim | ✅ | ⏳ | ⏳ (isteğe bağlı yüzen kart) |
| Oyun / tam ekran davranışı | ➖ | ⏳ (odak almayan pencere + oyun modu) | ➖ |
| Spotify çalma listesi paneli (Web API, PKCE) | ✅ | ⏳ | ➖ (kendi kütüphanesi) |
| YouTube / YouTube Music (başlık, küçük resim, süre, sarma, oynat/duraklat, sonraki/önceki, ses) | ✅ (Chrome/Brave/Edge/Vivaldi/Safari, AppleScript + JS) | ⏳ (GSMTC tarayıcıları zaten kapsar) | ➖ |
| Tema Stüdyosu (geçmiş, karşılaştır, uyum, Şaşırt, paylaşım kodu) | ✅ | ⏳ | ⏳ |
| Arayüz dili: English (varsayılan) + Türkçe, Ayarlar › General › Language; `L("en", "tr")` | ✅ | ⏳ | ⏳ |
| Yapımcı bilgisi (Hakkında, Ayarlar, telif: Tuna Büyükpınar) | ✅ | ⏳ | ⏳ |
| Boştayken uyku, performans modları | ✅ | ⏳ | ⏳ |

Son güncelleme: 2026-12-03 (YouTube, varsayılanlar, yapımcı bilgisi: Tuna Büyükpınar)
