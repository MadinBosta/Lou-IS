package br.louis.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.util.UUID

class KnownHost(val id: String, val name: String, val ip: String, val key: ByteArray)

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        if (!::sp.isInitialized) sp = c.applicationContext.getSharedPreferences("louis", Context.MODE_PRIVATE)
    }

    val myId: String
        get() {
            sp.getString("id", null)?.let { return it }
            val v = UUID.randomUUID().toString()
            sp.edit().putString("id", v).apply()
            return v
        }

    fun deviceName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".filter { it >= ' ' }.take(40)

    // lado controlado: aparelhos autorizados e a chave de cada um
    fun trust(cid: String, key: ByteArray) { sp.edit().putString("t_$cid", Vault.seal(key)).apply() }
    fun trustedKey(cid: String): ByteArray? = sp.getString("t_$cid", null)?.let { Vault.open(it) }
    fun trustedCount(): Int = sp.all.keys.count { it.startsWith("t_") }
    fun clearTrusted() {
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith("t_") }.forEach { e.remove(it) }
        e.apply()
    }

    // lado controlador: aparelhos pareados
    private fun knownIds(): MutableSet<String> =
        (sp.getString("known", "") ?: "").split(",").filter { it.isNotEmpty() }.toMutableSet()

    fun known(): List<KnownHost> = knownIds().mapNotNull { id ->
        val p = sp.getString("k_$id", null)?.split("\t") ?: return@mapNotNull null
        if (p.size != 3) return@mapNotNull null
        val key = Vault.open(p[2]) ?: return@mapNotNull null
        KnownHost(id, p[0], p[1], key)
    }

    fun saveKnown(k: KnownHost) {
        val ids = knownIds().apply { add(k.id) }
        sp.edit().putString("known", ids.joinToString(","))
            .putString("k_${k.id}", "${k.name}\t${k.ip}\t${Vault.seal(k.key)}").apply()
    }

    fun forget(id: String) {
        val ids = knownIds().apply { remove(id) }
        sp.edit().putString("known", ids.joinToString(",")).remove("k_$id").apply()
    }
}
