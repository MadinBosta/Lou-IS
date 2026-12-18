package br.louis.app

import android.content.Context
import android.hardware.display.DisplayManager
import android.net.wifi.WifiManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display

const val MAX_WIDTH = 720

@Suppress("DEPRECATION")
fun realSize(ctx: Context): Pair<Int, Int> {
    val dm = DisplayMetrics()
    (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
        .getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm)
    return dm.widthPixels to dm.heightPixels
}

fun captureSize(ctx: Context): Pair<Int, Int> {
    val (rw, rh) = realSize(ctx)
    val s = if (rw > MAX_WIDTH) MAX_WIDTH.toFloat() / rw else 1f
    return ((rw * s).toInt() / 2 * 2) to ((rh * s).toInt() / 2 * 2)
}

@Suppress("DEPRECATION")
fun newWifiLock(ctx: Context): WifiManager.WifiLock {
    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    else WifiManager.WIFI_MODE_FULL_HIGH_PERF
    return wm.createWifiLock(mode, "louis").apply { setReferenceCounted(false) }
}
