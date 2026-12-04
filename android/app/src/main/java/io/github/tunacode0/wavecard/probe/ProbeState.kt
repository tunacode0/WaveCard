package io.github.tunacode0.wavecard.probe

import android.graphics.Rect
import android.media.session.MediaController
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

// Test APK'sının ortak durumu: servisler yazar, ekran okur.
// Her önemli olay "WaveCardProbe" etiketiyle logcat'e de yazılır (adb logcat -s WaveCardProbe).

const val TAG = "WaveCardProbe"

data class SessionInfo(
    val pkg: String,
    val title: String,
    val artist: String,
    val state: String,
    val positionMs: Long,
    val durationMs: Long,
)

data class AudioResult(
    val running: Boolean = false,
    /** Boşsa "henüz denenmedi" (dil değişince doğru görünsün diye metin ekranda üretilir) */
    val status: String = "",
    val level: Float = 0f,      // anlık 0…1
    val peak: Float = 0f,       // test boyunca en yüksek
    val nonZeroFrames: Int = 0,
    val frames: Int = 0,
)

object ProbeState {
    val sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val listenerConnected = MutableStateFlow(false)
    val islandConnected = MutableStateFlow(false)
    /** Ada servisinin durumu: "off" · "ready" · "error:<mesaj>" (ekranda seçili dille yazılır) */
    val islandInfo = MutableStateFlow("off")
    val cutout = MutableStateFlow<List<Rect>>(emptyList())
    val screen = MutableStateFlow("")
    val audio = MutableStateFlow(AudioResult())
    val log = MutableStateFlow<List<String>>(emptyList())
    /** Tema listesi değişti (içe aktarma/silme) */
    val themesVersion = MutableStateFlow(0)

    /** README ekran görüntüsü modu (yalnızca adb ile) */
    @Volatile var demo: DemoTrack? = null
    @Volatile var openIsland: (() -> Unit)? = null
    @Volatile var closeIsland: (() -> Unit)? = null
    /** Ekran görüntüsü modu: kilit ekranı hapını kilitsizken de göster / haptan kartı aç */
    @Volatile var forcePill = false
    /** Geliştirme (adb): animasyonları yavaşlat (1 = normal) — aşamaları tek tek incelemek için */
    @Volatile var animScale = 1.0
    /** Geliştirme (adb): animasyonun belirli anlarını dosyaya çiz */
    @Volatile var animDump: ((Boolean) -> Unit)? = null
    /** Ekran görüntüsü modunda geçici tema (kullanıcının seçili teması değişmesin) */
    @Volatile var demoTheme: String? = null
    @Volatile var lockPillUpdate: (() -> Unit)? = null
    @Volatile var pillOpen: (() -> Unit)? = null

    /** En önemli (ilk) medya oturumu: ada bunu kontrol eder */
    @Volatile var topController: MediaController? = null

    fun log(line: String) {
        Log.i(TAG, line)
        log.update { (it + line).takeLast(60) }
    }
}
