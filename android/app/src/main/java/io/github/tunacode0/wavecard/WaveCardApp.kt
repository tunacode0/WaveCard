package io.github.tunacode0.wavecard

import android.app.Application
import io.github.tunacode0.wavecard.core.Lang

/** Süreç başlarken (ekran, servisler ya da güncelleme bildirimi) seçili dili yükle */
class WaveCardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.load(this)
    }
}
