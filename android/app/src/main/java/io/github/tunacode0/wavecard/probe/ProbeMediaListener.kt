package io.github.tunacode0.wavecard.probe

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import io.github.tunacode0.wavecard.core.L

/**
 * Bildirim erişimi verilince bağlanır; çalan tüm medya oturumlarını (Spotify, YouTube, …)
 * saniyede bir okur. Bildirim içeriklerine bakmaz — yalnızca medya oturumu listesi için gerekir.
 */
class ProbeMediaListener : NotificationListenerService() {
    companion object {
        private var lastDirect = 0L

        /**
         * Dinleyici bağlı olmasa da (ör. MIUI güncellemeden sonra yeniden bağlamıyor) çalan oturumu bul:
         * getActiveSessions için bileşenin İZİNLİ olması yeter, bağlı olması gerekmez. En fazla saniyede bir.
         */
        fun refreshTopDirect(context: Context) {
            if (ProbeState.listenerConnected.value) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastDirect < 1000) return
            lastDirect = now
            try {
                val list = context.getSystemService(MediaSessionManager::class.java)
                    .getActiveSessions(ComponentName(context, ProbeMediaListener::class.java))
                ProbeState.topController = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
            } catch (_: SecurityException) {
                // Bildirim erişimi kapalı
            }
        }

        /** İzin açık ama bağlı değilse Android'den yeniden bağlamasını iste */
        fun rebindIfNeeded(context: Context) {
            if (ProbeState.listenerConnected.value) return
            val enabled = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            if (!enabled) return
            ProbeState.log("Bildirim dinleyici bağlı değil: yeniden bağlanması isteniyor")
            runCatching { requestRebind(ComponentName(context, ProbeMediaListener::class.java)) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        ProbeState.log("Medya oturumları değişti: ${list?.joinToString { it.packageName } ?: "-"}")
        refresh()
    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onListenerConnected() {
        ProbeState.listenerConnected.value = true
        ProbeState.log("Bildirim dinleyici bağlandı")
        val m = getSystemService(MediaSessionManager::class.java)
        manager = m
        val me = ComponentName(this, ProbeMediaListener::class.java)
        try {
            m.addOnActiveSessionsChangedListener(sessionsChanged, me)
        } catch (e: SecurityException) {
            ProbeState.log("Oturum dinleme reddedildi: ${e.message}")
        }
        handler.post(tick)
    }

    override fun onListenerDisconnected() {
        ProbeState.listenerConnected.value = false
        runCatching { requestRebind(ComponentName(this, ProbeMediaListener::class.java)) }
        ProbeState.log("Bildirim dinleyici ayrıldı")
        handler.removeCallbacks(tick)
        manager?.removeOnActiveSessionsChangedListener(sessionsChanged)
    }

    private fun refresh() {
        val m = manager ?: return
        val controllers: List<MediaController> = try {
            m.getActiveSessions(ComponentName(this, ProbeMediaListener::class.java))
        } catch (e: SecurityException) {
            emptyList()
        }
        ProbeState.topController = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull()
        // Tanılama listesi yalnızca uygulama ekranı açıkken (her oturum için ek sistem çağrısı)
        if (!io.github.tunacode0.wavecard.core.Updater.uiVisible && ProbeState.sessions.value.isNotEmpty()) return
        ProbeState.sessions.value = controllers.map { c ->
            val md = c.metadata
            val st = c.playbackState
            SessionInfo(
                pkg = c.packageName,
                title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "?",
                artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
                state = when (st?.state) {
                    PlaybackState.STATE_PLAYING -> L("playing", "çalıyor")
                    PlaybackState.STATE_PAUSED -> L("paused", "duraklatıldı")
                    PlaybackState.STATE_BUFFERING -> L("buffering", "yükleniyor")
                    PlaybackState.STATE_STOPPED -> L("stopped", "durdu")
                    null -> "-"
                    else -> L("state ${st.state}", "durum ${st.state}")
                },
                positionMs = st?.position ?: 0,
                durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
            )
        }
    }
}
