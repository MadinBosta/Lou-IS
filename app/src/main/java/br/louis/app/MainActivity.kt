package br.louis.app

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Bg = Color(0xFF0F1420)
private val CardBg = Color(0xFF1A2133)
private val Accent = Color(0xFF4F8CFF)
private val Good = Color(0xFF3DDC97)
private val Muted = Color(0xFF8A94A8)

private enum class Mode { HOME, CONTROLLED, CONTROLLER }

class MainActivity : ComponentActivity() {
    private lateinit var discovery: Discovery
    private var server: PairingServer? = null
    private var viewer: ScreenViewer? = null

    private var mode by mutableStateOf(Mode.HOME)
    private var code by mutableStateOf("")
    private var sharing by mutableStateOf(false)
    private var status by mutableStateOf("")
    private var frame by mutableStateOf<Bitmap?>(null)
    private var pairedWith by mutableStateOf<Peer?>(null)
    private var enteredCode = ""
    private val paired = mutableStateListOf<String>()
    private val peers = mutableStateListOf<Peer>()

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                startForegroundService(
                    Intent(this, ScreenService::class.java)
                        .putExtra(ScreenService.EXTRA_CODE, code)
                        .putExtra(ScreenService.EXTRA_RESULT, r.resultCode)
                        .putExtra(ScreenService.EXTRA_DATA, data),
                )
                sharing = true
            }
        }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        discovery = Discovery(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = CardBg)) {
                BackHandler(enabled = mode != Mode.HOME) { goHome() }
                Surface(Modifier.fillMaxSize(), color = Bg) {
                    Column(
                        Modifier.statusBarsPadding().navigationBarsPadding().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Header()
                        when (mode) {
                            Mode.HOME -> Home()
                            Mode.CONTROLLED -> Controlled()
                            Mode.CONTROLLER -> Controller()
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        server?.stop(); discovery.stop(); viewer?.stop()
        super.onDestroy()
    }

    private fun goHome() {
        server?.stop(); server = null
        discovery.stop()
        viewer?.stop(); viewer = null
        startService(Intent(this, ScreenService::class.java).setAction(ScreenService.ACTION_STOP))
        sharing = false; frame = null; pairedWith = null; status = ""
        paired.clear(); peers.clear()
        mode = Mode.HOME
    }

    private fun startControlled() {
        mode = Mode.CONTROLLED
        code = newPairingCode()
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        val s = PairingServer(code) { n -> runOnUiThread { paired.add(n) } }
        server = s
        discovery.advertise(Build.MODEL, s.start())
    }

    private fun startController() {
        mode = Mode.CONTROLLER
        discovery.discover { p -> runOnUiThread { if (peers.none { it.host == p.host }) peers.add(p) } }
    }

    private fun pair(p: Peer, input: String) {
        status = "Conectando a ${p.name}…"
        Thread {
            val ok = runCatching { PairingClient.pair(p.host, input, Build.MODEL) }.getOrDefault(false)
            runOnUiThread {
                if (ok) { enteredCode = input; pairedWith = p; status = "" }
                else status = "Não foi possível parear com ${p.name}. Confira o código."
            }
        }.start()
    }

    private fun watch(p: Peer) {
        val v = ScreenViewer(
            p.host, enteredCode,
            onFrame = { b -> runOnUiThread { frame = b } },
            onClosed = { runOnUiThread { frame = null; viewer = null; status = "Transmissão encerrada." } },
        )
        viewer = v
        status = "Aguardando o outro aparelho compartilhar a tela…"
        v.start()
    }

    @Composable
    private fun Header() {
        Column {
            Text("Lou-IS", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("Acesso remoto na sua rede local", color = Muted, fontSize = 14.sp)
        }
    }

    @Composable
    private fun Panel(content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier.fillMaxWidth().background(CardBg, RoundedCornerShape(20.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }

    @Composable
    private fun Home() {
        Panel {
            Text("Controlado", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("Este aparelho mostra um código e deixa outro enxergar a tela.", color = Muted)
            Button(onClick = { startControlled() }, Modifier.fillMaxWidth()) { Text("Ser controlado") }
        }
        Panel {
            Text("Controlador", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("Este aparelho procura outros na rede e vê a tela deles.", color = Muted)
            Button(onClick = { startController() }, Modifier.fillMaxWidth()) { Text("Controlar outro aparelho") }
        }
    }

    @Composable
    private fun Controlled() {
        Panel {
            Text("Código de pareamento", color = Muted)
            Text(
                code.chunked(3).joinToString(" "),
                fontSize = 44.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = Accent,
            )
            Text(
                if (paired.isEmpty()) "Aguardando um aparelho…" else "Pareado: ${paired.joinToString()}",
                color = if (paired.isEmpty()) Muted else Good,
            )
        }
        Panel {
            Text(if (sharing) "Tela sendo compartilhada" else "Tela não compartilhada", color = if (sharing) Good else Muted)
            if (sharing) {
                OutlinedButton(onClick = {
                    startService(Intent(this@MainActivity, ScreenService::class.java).setAction(ScreenService.ACTION_STOP))
                    sharing = false
                }, Modifier.fillMaxWidth()) { Text("Parar compartilhamento") }
            } else {
                Button(onClick = {
                    val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projectionLauncher.launch(mpm.createScreenCaptureIntent())
                }, Modifier.fillMaxWidth()) { Text("Compartilhar tela") }
            }
        }
        TextButton(onClick = { goHome() }) { Text("Voltar") }
    }

    @Composable
    private fun ColumnScope.Controller() {
        val p = pairedWith
        if (p != null) {
            val f = frame
            if (f != null) {
                Image(
                    f.asImageBitmap(), "Tela de ${p.name}",
                    Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit,
                )
            } else {
                Panel {
                    Text("Pareado com ${p.name}", color = Good, fontWeight = FontWeight.SemiBold)
                    Text(status.ifEmpty { "Peça para o outro aparelho tocar em “Compartilhar tela”." }, color = Muted)
                    Button(onClick = { watch(p) }, Modifier.fillMaxWidth()) { Text("Ver tela") }
                }
            }
            TextButton(onClick = { goHome() }) { Text("Desconectar") }
            return
        }
        var input by remember { mutableStateOf("") }
        Panel {
            Text("Código do outro aparelho", color = Muted)
            OutlinedTextField(
                input, { input = it.filter(Char::isDigit).take(6) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            if (status.isNotEmpty()) Text(status, color = Muted)
        }
        Panel {
            Text("Aparelhos encontrados", fontWeight = FontWeight.SemiBold, color = Color.White)
            if (peers.isEmpty()) Text("Procurando na rede…", color = Muted)
            peers.forEach { d ->
                Button(
                    onClick = { pair(d, input) }, enabled = input.length == 6,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Parear com ${d.name}") }
            }
        }
        TextButton(onClick = { goHome() }) { Text("Voltar") }
    }
}
