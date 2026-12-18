package br.louis.app

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Converte um ponto da tela do controlador (com barras pretas do Fit) em 0..1 da tela remota. */
fun mapPoint(px: Float, py: Float, boxW: Float, boxH: Float, bw: Int, bh: Int): Pair<Float, Float> {
    val scale = minOf(boxW / bw, boxH / bh)
    val dw = bw * scale
    val dh = bh * scale
    val x = ((px - (boxW - dw) / 2f) / dw).coerceIn(0f, 1f)
    val y = ((py - (boxH - dh) / 2f) / dh).coerceIn(0f, 1f)
    return x to y
}

/** Tela cheia: o dedo daqui vira o dedo no outro aparelho, ao vivo. */
@Composable
fun RemoteView(frame: Bitmap?, info: RemoteInfo?, state: String, sas: String, session: RemoteSession, onExit: () -> Unit) {
    var box by remember { mutableStateOf(IntSize.Zero) }
    val f by rememberUpdatedState(frame)
    val b by rememberUpdatedState(box)
    var typing by remember { mutableStateOf(false) }

    val banner = when {
        sas.isNotEmpty() && info == null -> "Pareando: confirme o número $sas no outro aparelho"
        state == "reconnecting" -> "Reconectando…"
        info != null && !info.sharing -> "Aguardando o outro aparelho ceder a tela"
        info != null && !info.control -> "Somente visualização"
        frame == null -> "Carregando…"
        else -> ""
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier.fillMaxWidth().weight(1f)
                .onSizeChanged { box = it }
                .pointerInput(session) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun send(action: Int, p: Offset) {
                            val bm = f ?: return
                            val (x, y) = mapPoint(p.x, p.y, b.width.toFloat(), b.height.toFloat(), bm.width, bm.height)
                            session.touch(action, x, y)
                        }
                        send(0, down.position)
                        while (true) {
                            val c = awaitPointerEvent().changes.first()
                            if (c.pressed) {
                                if (c.positionChanged()) send(1, c.position)
                                c.consume()
                            } else {
                                send(2, c.position)
                                break
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            frame?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            if (banner.isNotEmpty()) {
                Text(
                    banner, color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
        Row(Modifier.fillMaxWidth().background(Color(0xFF111826))) {
            val m = Modifier.weight(1f)
            TextButton({ session.global(0) }, m) { Text("◁", fontSize = 20.sp, color = Color.White) }
            TextButton({ session.global(1) }, m) { Text("○", fontSize = 20.sp, color = Color.White) }
            TextButton({ session.global(2) }, m) { Text("□", fontSize = 20.sp, color = Color.White) }
            TextButton({ typing = true }, m) { Text("⌨", fontSize = 20.sp, color = Color.White) }
            TextButton(onExit, m) { Text("✕", fontSize = 20.sp, color = Color(0xFFFF6B6B)) }
        }
    }

    if (typing) {
        var t by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { typing = false },
            title = { Text("Digitar no outro aparelho") },
            text = {
                Column {
                    Text("Toque antes no campo de texto lá. O texto abaixo substitui o conteúdo do campo.", fontSize = 13.sp)
                    OutlinedTextField(t, { t = it.take(500) })
                }
            },
            confirmButton = { TextButton({ session.text(t); typing = false }) { Text("Enviar") } },
            dismissButton = { TextButton({ typing = false }) { Text("Cancelar") } },
        )
    }
}
