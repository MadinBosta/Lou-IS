package br.louis.app

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.net.InetAddress

private val Bg = Color(0xFF0F1420)
private val CardBg = Color(0xFF1A2133)
private val RowBg = Color(0xFF222B42)
private val Accent = Color(0xFF4F8CFF)
private val Good = Color(0xFF3DDC97)
private val Bad = Color(0xFFFF6B6B)
private val Muted = Color(0xFF8A94A8)

private enum class Mode { HOME, CONTROLLED, CONTROLLER }

class MainActivity : ComponentActivity() {
    private val discovery by lazy { Discovery(this) }

    private var mode by mutableStateOf(Mode.HOME)
    private val known = mutableStateListOf<KnownHost>()
    private val peers = mutableStateListOf<Peer>()
    private var session by mutableStateOf<RemoteSession?>(null)
    private var frame by mutableStateOf<Bitmap?>(null)
    private var info by mutableStateOf<RemoteInfo?>(null)
    private var sstate by mutableStateOf("")
    private var sas by mutableStateOf("")
    private var notice by mutableStateOf("")
    private var codeFor by mutableStateOf<Peer?>(null)
    private var pendingGrant = false
    private var wantControl = false
    private var connectingId = ""
    private var wifi: WifiManager.WifiLock? = null

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                startForegroundService(
                    Intent(this, ScreenService::class.java)
                        .putExtra(ScreenService.EXTRA_RESULT, r.resultCode)
                        .putExtra(ScreenService.EXTRA_DATA, data)
                        .putExtra(ScreenService.EXTRA_CONTROL, wantControl),
                )
            }
        }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = CardBg)) {
                BackHandler(enabled = mode != Mode.HOME) { if (session != null) closeSession() else goHome() }
                Surface(Modifier.fillMaxSize(), color = Bg) {
                    val s = session
                    if (s != null) {
                        DisposableEffect(Unit) {
                            setFullscreen(true)
                            onDispose { setFullscreen(false) }
                        }
                        RemoteView(frame, info, sstate, sas, s) { closeSession() }
                    } else {
                        Column(
                            Modifier.statusBarsPadding().navigationBarsPadding()
                                .verticalScroll(rememberScrollState()).padding(20.dp),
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
    }

    override fun onResume() {
        super.onResume()
        if (pendingGrant) {
            pendingGrant = false
            if (ControlService.enabled.value) shareScreen(true)
        }
    }

    override fun onDestroy() {
        discovery.stop()
        closeSession()
        if (!Host.sharing) Host.stop()
        super.onDestroy()
    }

    private fun setFullscreen(on: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun stopSharing() {
        startService(Intent(this, ScreenService::class.java).setAction(ScreenService.ACTION_STOP))
    }

    private fun goHome() {
        closeSession()
        discovery.stop()
        stopSharing()
        Host.stop()
        peers.clear()
        notice = ""
        mode = Mode.HOME
    }

    private fun closeSession() {
        session?.stop(); session = null
        frame = null; info = null
        wifi?.takeIf { it.isHeld }?.release()
    }

    private fun startControlled() {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        Host.start(this)
        mode = Mode.CONTROLLED
    }

    private fun startController() {
        refreshKnown()
        mode = Mode.CONTROLLER
        discovery.discover(
            onFound = { p -> runOnUiThread { peers.removeAll { it.id == p.id }; peers.add(p) } },
            onLost = { id -> runOnUiThread { peers.removeAll { it.id == id } } },
        )
    }

    private fun refreshKnown() { known.clear(); known.addAll(Prefs.known()) }

    private fun shareScreen(control: Boolean) {
        wantControl = control
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun grantControl() {
        if (!ControlService.enabled.value) {
            pendingGrant = true
            Toast.makeText(this, "Ative o Lou-IS em Acessibilidade (só na primeira vez)", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else shareScreen(true)
    }

    private fun connect(p: Peer, key: ByteArray?, code: String?) {
        closeSession()
        notice = ""; sstate = ""; sas = ""; connectingId = p.id
        wifi = (wifi ?: newWifiLock(this)).also { if (!it.isHeld) it.acquire() }
        val ip = p.host.hostAddress ?: ""
        val s = RemoteSession(
            p.host, Prefs.myId, Prefs.deviceName(), key, code,
            onAccepted = { hid, hname, newKey ->
                val k = newKey ?: key
                if (k != null) {
                    Prefs.saveKnown(KnownHost(hid, hname, ip, k))
                    runOnUiThread { refreshKnown() }
                }
            },
            onFrame = { b -> runOnUiThread { frame = b } },
            onInfo = { i -> runOnUiThread { info = i } },
            onSas = { v -> runOnUiThread { sas = v } },
            onState = { st ->
                runOnUiThread {
                    sstate = st
                    val msg = when (st) {
                        "denied" -> "O outro aparelho recusou o pareamento."
                        "pairfailed" -> "Código errado, expirado ou aparelho indisponível. Peça um código novo."
                        "authfailed" -> "Não foi possível autenticar. O outro aparelho pode ter revogado o pareamento: esqueça e pareie de novo."
                        else -> ""
                    }
                    if (msg.isNotEmpty()) { closeSession(); notice = msg }
                }
            },
        )
        session = s
        s.start()
    }

    private fun peerOf(k: KnownHost): Peer =
        peers.firstOrNull { it.id == k.id } ?: Peer(k.id, k.name, InetAddress.getByName(k.ip))

    // ---------- interface ----------

    @Composable
    private fun Header() {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(38.dp).background(Accent, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Text("L", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Column {
                Text("Lou-IS", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("Acesso remoto só na sua rede local", color = Muted, fontSize = 13.sp)
            }
        }
    }

    @Composable
    private fun Panel(content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier.fillMaxWidth().background(CardBg, RoundedCornerShape(20.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }

    @Composable
    private fun Chip(text: String, ok: Boolean) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).background(if (ok) Good else Muted, CircleShape))
            Text(text, color = if (ok) Color.White else Muted, fontSize = 14.sp)
        }
    }

    @Composable
    private fun Home() {
        Panel {
            Text("Ser controlado", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("Deixe outro aparelho ver e usar este, com a sua permissão.", color = Muted)
            Button({ startControlled() }, Modifier.fillMaxWidth()) { Text("Ser controlado") }
        }
        Panel {
            Text("Controlar", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("Use outro aparelho como se estivesse com ele na mão.", color = Muted)
            Button({ startController() }, Modifier.fillMaxWidth()) { Text("Controlar outro aparelho") }
        }
    }

    @Composable
    private fun Controlled() {
        Host.request?.let { r ->
            AlertDialog(
                onDismissRequest = { r.result.complete(false) },
                title = { Text("Permitir este aparelho?") },
                text = {
                    Text(
                        "${r.name} (${r.ip}, ID ${r.cid.take(6)}) quer parear.\n\nNúmero de verificação: ${r.sas}\n" +
                            "Só aprove se o outro aparelho mostrar o MESMO número e for seu. Depois de aprovado ele poderá " +
                            "se conectar sempre que você ceder a tela, até você revogar.",
                    )
                },
                confirmButton = { TextButton({ r.result.complete(true) }) { Text("Permitir") } },
                dismissButton = { TextButton({ r.result.complete(false) }) { Text("Negar", color = Bad) } },
            )
        }
        Panel {
            Text("Código para parear aparelho novo", color = Muted, fontSize = 13.sp)
            Text(
                Host.code.chunked(3).joinToString(" "),
                fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = Accent,
            )
            Text("Muda a cada 2 minutos. Aparelhos já pareados não precisam dele.", color = Muted, fontSize = 13.sp)
        }
        Panel {
            Chip(if (Host.connected.isEmpty()) "Nenhum aparelho conectado" else "Conectado: ${Host.connected.joinToString()}", Host.connected.isNotEmpty())
            Chip(if (Host.sharing) "Tela compartilhada" else "Tela não compartilhada", Host.sharing)
            Chip(if (ControlService.enabled.value) "Controle liberado (Acessibilidade)" else "Controle ainda não ativado", ControlService.enabled.value)
            if (Host.sharing) {
                OutlinedButton({ stopSharing() }, Modifier.fillMaxWidth()) { Text("Parar compartilhamento") }
            } else {
                Button({ grantControl() }, Modifier.fillMaxWidth()) { Text("Ceder controle") }
                TextButton({ shareScreen(false) }, Modifier.fillMaxWidth()) { Text("Só compartilhar a tela (sem controle)") }
                if (!ControlService.enabled.value) {
                    TextButton({
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(android.net.Uri.fromParts("package", packageName, null)),
                        )
                    }, Modifier.fillMaxWidth()) { Text("Abrir informações do app (liberar configurações restritas)") }
                    Text(
                        "Na primeira vez o Android pede para ativar o Lou-IS em Acessibilidade. Se a opção estiver " +
                            "bloqueada: Configurações > Apps > Lou-IS > ⋮ > Permitir configurações restritas.",
                        color = Muted, fontSize = 12.sp,
                    )
                }
            }
        }
        Panel {
            Text("${Host.trusted} aparelho(s) autorizado(s)", color = Muted)
            if (Host.trusted > 0) TextButton({ Host.revokeAll() }) { Text("Revogar todos os pareamentos", color = Bad) }
        }
        TextButton({ goHome() }) { Text("Voltar") }
    }

    @Composable
    private fun DeviceRow(title: String, sub: String, subColor: Color, action: String, onAction: () -> Unit, onForget: (() -> Unit)? = null) {
        Row(
            Modifier.fillMaxWidth().background(RowBg, RoundedCornerShape(14.dp)).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(sub, color = subColor, fontSize = 13.sp)
            }
            if (onForget != null) TextButton(onForget) { Text("Esquecer", color = Muted) }
            Button(onAction) { Text(action) }
        }
    }

    @Composable
    private fun Controller() {
        codeFor?.let { CodeDialog(it) }
        if (notice.isNotEmpty()) {
            Panel { Text(notice, color = Bad) }
        }
        Panel {
            Text("Aparelhos pareados", fontWeight = FontWeight.SemiBold, color = Color.White)
            if (known.isEmpty()) Text("Nenhum ainda. Pareie um aparelho abaixo; só precisa fazer isso uma vez.", color = Muted, fontSize = 13.sp)
            known.forEach { k ->
                val online = peers.any { it.id == k.id }
                DeviceRow(
                    k.name, if (online) "Na rede agora" else "Fora da rede (tentar mesmo assim)",
                    if (online) Good else Muted, "Conectar",
                    { connect(peerOf(k), k.key, null) },
                    { Prefs.forget(k.id); refreshKnown() },
                )
            }
        }
        Panel {
            Text("Aparelhos novos na rede", fontWeight = FontWeight.SemiBold, color = Color.White)
            val fresh = peers.filter { p -> known.none { it.id == p.id } }
            if (fresh.isEmpty()) Text("Procurando… abra “Ser controlado” no outro aparelho.", color = Muted, fontSize = 13.sp)
            fresh.forEach { p -> DeviceRow(p.name, "Novo", Muted, "Parear", { codeFor = p }) }
        }
        TextButton({ goHome() }) { Text("Voltar") }
    }

    @Composable
    private fun CodeDialog(p: Peer) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { codeFor = null },
            title = { Text("Parear com ${p.name}") },
            text = {
                Column {
                    Text("Digite o código mostrado no outro aparelho. Ele também precisa aprovar.", color = Muted, fontSize = 13.sp)
                    OutlinedTextField(
                        input, { input = it.filter(Char::isDigit).take(6) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = input.length == 6, onClick = { codeFor = null; connect(p, null, input) }) { Text("Parear") }
            },
            dismissButton = { TextButton({ codeFor = null }) { Text("Cancelar") } },
        )
    }
}
