package br.louis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import java.io.ByteArrayOutputStream

/** Captura a tela (com consentimento do dono) e envia quadros JPEG pela rede local. */
class ScreenService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var stream: StreamServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            stopSelf(); return START_NOT_STICKY
        }
        startInForeground()
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        val code = intent.getStringExtra(EXTRA_CODE)
        if (data == null || code == null) { stopSelf(); return START_NOT_STICKY }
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

        val m = resources.displayMetrics
        val scale = if (m.widthPixels > MAX_WIDTH) MAX_WIDTH.toFloat() / m.widthPixels else 1f
        val w = (m.widthPixels * scale).toInt() / 2 * 2
        val h = (m.heightPixels * scale).toInt() / 2 * 2

        val srv = StreamServer(code).also { it.start() }
        stream = srv

        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        var last = 0L
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - last < FRAME_MS || !srv.hasClients()) return@setOnImageAvailableListener
                last = now
                val plane = img.planes[0]
                val padCols = (plane.rowStride - plane.pixelStride * w) / plane.pixelStride
                var bmp = Bitmap.createBitmap(w + padCols, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(plane.buffer)
                if (padCols > 0) bmp = Bitmap.createBitmap(bmp, 0, 0, w, h)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 55, out)
                srv.send(out.toByteArray())
            } finally {
                img.close()
            }
        }, handler)
        display = proj.createVirtualDisplay(
            "louis", w, h, (m.densityDpi * scale).toInt().coerceAtLeast(1),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Compartilhamento de tela", NotificationManager.IMPORTANCE_LOW),
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Lou-IS")
            .setContentText("Sua tela está sendo compartilhada na rede local")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun release() {
        display?.release(); display = null
        reader?.close(); reader = null
        stream?.stop(); stream = null
        projection?.stop(); projection = null
        thread?.quitSafely(); thread = null
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "br.louis.app.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_RESULT = "result"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "screen"
        private const val NOTIF_ID = 1
        private const val MAX_WIDTH = 720
        private const val FRAME_MS = 100L
    }
}
