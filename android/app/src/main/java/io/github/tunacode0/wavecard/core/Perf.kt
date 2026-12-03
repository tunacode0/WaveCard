package io.github.tunacode0.wavecard.core

/** Geliştirme: performans ölçümü için çizim parçalarını kapatma bayrakları (yalnızca adb: --ei perf_flags N) */
object Perf {
    const val WAVES = 1; const val GLOW = 2; const val BACKGROUND = 4; const val TEXT = 8
    const val SHADOW = 16; const val SPECTRUM = 32; const val SEGMENTS = 64; const val NOPACE = 128
    @Volatile var mask = 0
    fun off(flag: Int) = mask and flag != 0 && flag != SEGMENTS
    fun on(flag: Int) = mask and flag != 0
}
