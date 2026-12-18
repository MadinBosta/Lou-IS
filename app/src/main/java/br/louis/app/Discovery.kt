package br.louis.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.util.ArrayDeque

class Peer(val id: String, val name: String, val host: InetAddress)

/** Anuncia e descobre aparelhos via mDNS. Resolve um serviço por vez (o NsdManager falha se houver dois). */
class Discovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var reg: NsdManager.RegistrationListener? = null
    private var disc: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val byService = HashMap<String, String>()

    fun advertise(id: String, name: String, port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = "Lou-${id.take(6)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("id", id)
            setAttribute("name", name)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
        }
        reg = l
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    fun discover(onFound: (Peer) -> Unit, onLost: (String) -> Unit) {
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceFound(i: NsdServiceInfo) = enqueue(i, onFound)
            override fun onServiceLost(i: NsdServiceInfo) {
                synchronized(this@Discovery) { byService.remove(i.serviceName) }?.let(onLost)
            }
        }
        disc = l
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    @Synchronized
    private fun enqueue(i: NsdServiceInfo, onFound: (Peer) -> Unit) {
        pending.add(i)
        next(onFound)
    }

    @Synchronized
    private fun next(onFound: (Peer) -> Unit) {
        if (resolving) return
        val i = pending.poll() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd.resolveService(i, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, e: Int) = done(onFound)
            override fun onServiceResolved(s: NsdServiceInfo) {
                val addr = ipv4(s)
                val id = s.attributes["id"]?.toString(Charsets.UTF_8)
                val name = s.attributes["name"]?.toString(Charsets.UTF_8) ?: s.serviceName
                if (addr != null && id != null && id != Prefs.myId && LanGuard.isLocalPeer(addr)) {
                    synchronized(this@Discovery) { byService[s.serviceName] = id }
                    onFound(Peer(id, name.take(40), addr))
                }
                done(onFound)
            }
        })
    }

    @Synchronized
    private fun done(onFound: (Peer) -> Unit) { resolving = false; next(onFound) }

    @Suppress("DEPRECATION")
    private fun ipv4(s: NsdServiceInfo): InetAddress? {
        if (Build.VERSION.SDK_INT >= 34) s.hostAddresses.firstOrNull { it is Inet4Address }?.let { return it }
        return s.host?.takeIf { it is Inet4Address }
    }

    fun stop() {
        reg?.let { runCatching { nsd.unregisterService(it) } }
        disc?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        reg = null; disc = null
        synchronized(this) { pending.clear(); resolving = false; byService.clear() }
    }
}
