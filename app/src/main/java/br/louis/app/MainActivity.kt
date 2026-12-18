package br.louis.app

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private lateinit var discovery: Discovery
    private var server: PairingServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        discovery = Discovery(this)
        setContent { MaterialTheme { Screen() } }
    }

    override fun onDestroy() {
        server?.stop(); discovery.stop()
        super.onDestroy()
    }

    @Composable
    private fun Screen() {
        var mode by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        val peers = remember { mutableStateListOf<Peer>() }
        val paired = remember { mutableStateListOf<String>() }
        val me = Build.MODEL

        Column(Modifier.padding(24.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Lou-IS", style = MaterialTheme.typography.headlineMedium)
            if (mode == "") {
                Button(onClick = {
                    mode = "controlled"
                    val c = newPairingCode(); code = c
                    val s = PairingServer(c) { n -> runOnUiThread { paired.add(n) } }
                    server = s
                    discovery.advertise(me, s.start())
                }) { Text("Este aparelho será controlado") }
                Button(onClick = {
                    mode = "controller"
                    discovery.discover { p -> runOnUiThread { if (peers.none { it.host == p.host }) peers.add(p) } }
                }) { Text("Este aparelho vai controlar") }
            }
            if (mode == "controlled") {
                Text("Código de pareamento: $code", style = MaterialTheme.typography.titleLarge)
                Text("Pareados: ${paired.joinToString().ifEmpty { "nenhum" }}")
            }
            if (mode == "controller") {
                var input by remember { mutableStateOf("") }
                OutlinedTextField(input, { input = it.take(6) }, label = { Text("Código do outro aparelho") })
                Text(status)
                LazyColumn {
                    items(peers) { p ->
                        Button(onClick = {
                            Thread {
                                val ok = runCatching { PairingClient.pair(p.host, input, me) }.getOrDefault(false)
                                runOnUiThread { status = if (ok) "Pareado com ${p.name}" else "Falhou: ${p.name}" }
                            }.start()
                        }) { Text("Parear com ${p.name}") }
                    }
                }
            }
        }
    }
}
