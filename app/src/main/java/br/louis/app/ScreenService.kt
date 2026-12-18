package br.louis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import java.io.ByteArrayOutputStream

/** Captura a tela (com consentimento do dono) e entrega os quadros JPEG ao [Host]. */
class ScreenService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            stopSelf(); return START_NOT_STICKY
        }
        startInForeground()
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        release()

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), data)
        projection = proj
        val ht = HandlerThread("capture").also { it.start() }
        thread = ht
        val handler = Handler(ht.looper)
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        val (w, h) = captureSize(this)
        val dpi = (resources.displayMetrics.densityDpi * w / realSize(this).first).coerceAtLeast(1)
        wifi = newWifiLock(this).also { it.acquire() }

        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        var last = 0L
        var bmp: Bitmap? = null
        val baos = ByteArrayOutputStream(64 * 1024)
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - last < FRAME_MS || !Host.hasClients()) return@setOnImageAvailableListener
                last = now
                val plane = img.planes[0]
                val padCols = (plane.rowStride - plane.pixelStride * w) / plane.pixelStride
                val full = bmp ?: Bitmap.createBitmap(w + padCols, h, Bitmap.Config.ARGB_8888).also { bmp = it }
                full.copyPixelsFromBuffer(plane.buffer)
                val out = if (padCols > 0) Bitmap.createBitmap(full, 0, 0, w, h) else full
                baos.reset()
                out.compress(Bitmap.CompressFormat.JPEG, QUALITY, baos)
                Host.publishFrame(baos.toByteArray())
            } finally {
                img.close()
            }
        }, handler)
        display = proj.createVirtualDisplay(
            "louis", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        Host.setSharing(true, intent.getBooleanExtra(EXTRA_CONTROL, false))
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Compartilhamento de tela", NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, ScreenService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Lou-IS")
            .setContentText("Sua tela está sendo compartilhada na rede local")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Parar", stop,
                ).build(),
            )
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIF_ID, n)
    }

    private fun release() {
        Host.setSharing(false)
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.stop(); projection = null
        thread?.quitSafely(); thread = null
        wifi?.takeIf { it.isHeld }?.release(); wifi = null
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "br.louis.app.STOP"
        const val EXTRA_RESULT = "result"
        const val EXTRA_DATA = "data"
        const val EXTRA_CONTROL = "control"
        private const val CHANNEL = "screen"
        private const val NOTIF_ID = 1
        private const val FRAME_MS = 33L
        private const val QUALITY = 55
    }
}
