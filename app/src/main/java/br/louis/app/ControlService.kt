package br.louis.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.mutableStateOf

/**
 * Injeta toques no aparelho. Só é chamado pelo [Host] depois de autenticar o controlador
 * e somente se o dono tocou em "Ceder controle".
 * O dedo remoto vira um traço contínuo (continueStroke): arrastar e rolar acontecem ao vivo.
 */
class ControlService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())

    private var gen = 0
    private var active = false
    private var wantUp = false
    private var busy = false
    private var finalSent = false
    private var stroke: StrokeDescription? = null
    private var lx = 0f
    private var ly = 0f
    private var tx = 0f
    private var ty = 0f
    private var lastT = 0L

    override fun onServiceConnected() {
        instance = this
        enabled.value = true
        Host.refreshInfo()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        enabled.value = false
        Host.refreshInfo()
        return super.onUnbind(intent)
    }

    fun touch(action: Int, nx: Float, ny: Float) { main.post { handleTouch(action, nx, ny) } }

    fun global(action: Int) {
        main.post {
            performGlobalAction(
                when (action) {
                    0 -> GLOBAL_ACTION_BACK
                    1 -> GLOBAL_ACTION_HOME
                    else -> GLOBAL_ACTION_RECENTS
                },
            )
        }
    }

    fun setText(t: String) {
        main.post {
            val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    private fun handleTouch(a: Int, nx: Float, ny: Float) {
        val (rw, rh) = realSize(this)
        val x = nx.coerceIn(0f, 1f) * (rw - 1)
        val y = ny.coerceIn(0f, 1f) * (rh - 1)
        when (a) {
            0 -> {
                gen++
                active = true; wantUp = false; busy = false; finalSent = false; stroke = null
                lx = x; ly = y; tx = x; ty = y
                segment(true)
            }
            1 -> if (active && !wantUp) { tx = x; ty = y; if (!busy) segment(false) }
            else -> if (active && !wantUp) { tx = x; ty = y; wantUp = true; if (!busy) segment(false) }
        }
    }

    private fun segment(first: Boolean) {
        val g = gen
        val path = Path().apply { moveTo(lx, ly); if (tx != lx || ty != ly) lineTo(tx, ty) }
        val now = SystemClock.uptimeMillis()
        val dur = if (first) 10L else (now - lastT).coerceIn(16L, 100L)
        lastT = now
        val cont = !wantUp
        val s = if (first) StrokeDescription(path, 0, dur, cont) else stroke!!.continueStroke(path, 0, dur, cont)
        stroke = s
        lx = tx; ly = ty
        finalSent = !cont
        busy = true
        val ok = dispatchGesture(
            GestureDescription.Builder().addStroke(s).build(),
            object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) {
                    main.post {
                        if (g != gen) return@post
                        busy = false
                        if (finalSent) { active = false; stroke = null }
                        else if (wantUp || tx != lx || ty != ly) segment(false)
                    }
                }

                override fun onCancelled(d: GestureDescription?) {
                    main.post { if (g == gen) { busy = false; active = false; stroke = null } }
                }
            },
            null,
        )
        if (!ok) { busy = false; active = false; stroke = null }
    }

    companion object {
        @Volatile var instance: ControlService? = null
        val enabled = mutableStateOf(false)
    }
}
