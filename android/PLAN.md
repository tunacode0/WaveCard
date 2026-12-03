# WaveCard Android — Plan

Tek uygulama: **WaveCard** (APK, GitHub'dan dağıtılır). İçinde iki parça:

- **Ada (Island)**: kamera deliğinden açılan, dalgalı "şimdi çalıyor" adası — her müzik uygulamasıyla çalışır
- **Çalar (Player)**: Samsung Music benzeri yerel müzik çalar; çalarken Ada'nın dalgaları %100 gerçek sesten gelir

Hedef cihaz: Xiaomi Mi 10T (MIUI 14 / Android 12, sol üst kamera deliği). En düşük sürüm **Android 10 (API 29)**.
Mac sürümü referanstır; ortak özellikler [PARITY.md](../PARITY.md)'de işaretlenir.

## Sıra

| Aşama | Ne | Bitti sayılır |
|---|---|---|
| **0. Araçlar** | Gradle + SDK komut satırı araçları, proje iskeleti, `./gradlew assembleDebug` → APK, USB ile Mi 10T'ye kurulum | Telefonda boş uygulama açılıyor |
| **1. Test APK** (`probe`) | Tek ekran: kamera deliği konum/boyutu · durum çubuğunun üstüne deneme hapı · Spotify çalarken Visualizer(0) gerçek veri veriyor mu · bildirimlerden çalan şarkı | Üç sorunun cevabı belli (aşağıda) |
| **2. Ada v1** | Hap + büyüyen kart, medya kontrolleri, kapak renkleri, dalgalar (gerçek ya da senkron sahte), şarkı değişince kısa görünme | Mi 10T'de günlük kullanılabilir |
| **3. Ada v2** | Good Lock tarzı özelleştirme: hap boyutu/uzaklığı, temalar (`.wavetheme` içe aktarma), hangi uygulamalarda görünsün, BPM eşitleme, ilk kurulum sihirbazı (MIUI izinleri) | GitHub'da ilk APK |
| **4. Çalar** | Yerel müzik kütüphanesi (MediaStore), Media3 ExoPlayer, şimdi çalıyor ekranı (WaveCard tasarımı), mini oynatıcı, çalma listeleri; gerçek FFT → Ada'ya | Samsung Music yerine kullanılabilir |

## Test APK'nın cevaplayacağı sorular

1. **Ada çizimi**: Erişilebilirlik penceresi (`TYPE_ACCESSIBILITY_OVERLAY`) MIUI 14'te durum çubuğunun ve kamera deliğinin üstüne çıkıyor mu?
2. **Gerçek ses**: `Visualizer(0)` (tüm sesin karışımı) MIUI'de Spotify/YouTube çalarken veri mi veriyor, sessizlik mi?
   Hayırsa → dalgalar bildirimden gelen konum + sahte ritimle oynar; Çalar'da her zaman gerçek.
3. **Arka plan**: MIUI servisi ne zaman öldürüyor; hangi ayarlar (otomatik başlatma, pil, kilit) şart?

## Mimari

```
android/
  app/                      tek APK (Kotlin, Jetpack Compose)
    island/   IslandService (AccessibilityService: YALNIZCA pencere çizer, ekran içeriği okumaz)
              CutoutLocator (WindowInsets.displayCutout → deliğin dikdörtgeni)
              IslandView (Compose: hap ⇄ kart animasyonu)
    media/    MediaWatcher (NotificationListenerService + MediaSessionManager.getActiveSessions)
              → başlık, sanatçı, kapak, süre, konum; oynat/durdur/ileri/geri/sar
    audio/    LevelSource: VisualizerSource (oturum 0) | PlayerFftSource (Çalar) | SyntheticSource
    player/   Media3 ExoPlayer + MediaSessionService, MediaStore kütüphanesi
    settings/ DataStore; özelleştirme ekranları
  core/                     platformdan bağımsız (Mac'ten birebir taşınır)
    WaveEngine (bant seviyeleri, faz, akış yönü, demo ritim)
    Spectrum (FFT → bas/vokal/tiz/ritim, AGC), Tempo (BPM: başlangıç zarfı + öz-ilinti)
    Palette (k-means, kapaksız şarkı paleti FNV-1a), Theme (.wavetheme JSON, hoşgörülü okuma)
```

- Çizim: Compose `Canvas` + `withFrameNanos`; ses yokken animasyon uyur (Mac'teki Activity mantığı)
- Renkler/tema/dalga matematiği Mac'tekiyle aynı formüller → aynı görünüm
- Paket adı: `io.github.tunacode0.wavecard`

## İzinler (ilk kurulum sihirbazı sırasıyla)

| İzin | Neden | Not |
|---|---|---|
| Bildirim erişimi | Çalan şarkı + kontroller | Zorunlu |
| Erişilebilirlik | Adayı durum çubuğunun üstüne çizmek | Yalnızca çizim; açık bir açıklama ekranı |
| Mikrofon (RECORD_AUDIO) | Visualizer ile gerçek dalgalar | İsteğe bağlı; kayıt yapılmaz |
| Pil: kısıtlama yok + MIUI otomatik başlatma | Servis öldürülmesin | MIUI'ye özel yönlendirme |
| Android 13+: "Kısıtlanmış ayarlara izin ver" | GitHub APK'sına Erişilebilirlik vermek için | Mi 10T'de gerekmez |

## Riskler

- **Visualizer MIUI'de sessiz kalabilir** → senkron sahte dalga yedeği; Çalar'da gerçek
- **MIUI servisi öldürür** → ön plan bildirimi + sihirbaz; servis yeniden bağlanınca ada kendini kurar
- **Play Store**: Erişilebilirlik kullanımı zor inceleme → yalnızca GitHub APK
- **Android 17 Gelişmiş Koruma Modu** açık kullanıcılarda Erişilebilirlik kapanır → ada yerine normal bindirme (durum çubuğunun altında) yedeği
- **Disk**: Mac'te ~21 GB boş; Gradle önbelleği 2–3 GB

## Araçlar

Mac'te: Java 17 ✅, Android SDK (API 36/37, build-tools 36) ✅, adb ✅ · eksik: Gradle, cmdline-tools (Homebrew).
Android Studio gerekmez; derleme `./gradlew`, kurulum `adb install`.
Telefonda: Geliştirici seçenekleri → USB hata ayıklama (+ MIUI: "USB ile yükle").

## Sürüm

Test APK `0.1.0` (dağıtılmaz). İlk GitHub sürümü Mac'in o anki `MAJOR.MINOR`'una hizalanır; sonra Mac kuralı:
büyük güncelleme → MINOR+1, küçük → PATCH+1.
