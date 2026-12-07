package app.musicremote.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.musicremote.protocol.toHex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * What survives app restarts: the pairing GUID (encrypted with an Android Keystore key, never logged)
 * and Music's library service name. Identity is the service name, so IP changes don't break pairing;
 * release builds never store the computer's IP.
 */
class PairingStore(context: Context) {
    data class Pairing(
        val guidHex: String,
        val serviceName: String,
        val libraryName: String?,
    )

    private val prefs = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)
    private val _pairing = MutableStateFlow(load())
    val pairing: StateFlow<Pairing?> = _pairing

    fun save(guid: ByteArray, serviceName: String) {
        prefs.edit()
            .putString(KEY_GUID, encrypt(guid.toHex().toByteArray()))
            .putString(KEY_SERVICE, serviceName)
            .remove(KEY_LIB_NAME).remove(KEY_HOST).remove(KEY_PORT).remove(KEY_MACS)
            .apply()
        _pairing.value = load()
    }

    fun clear() {
        prefs.edit().clear().apply()
        _pairing.value = null
    }

    fun setLibraryName(name: String) {
        prefs.edit().putString(KEY_LIB_NAME, name).apply()
        _pairing.value = _pairing.value?.copy(libraryName = name)
    }

    /** Debug builds only (see ConnectionManager): last address that worked, for emulators. */
    var lastEndpoint: Pair<String, Int>?
        get() {
            val h = prefs.getString(KEY_HOST, null) ?: return null
            return h to prefs.getInt(KEY_PORT, 0)
        }
        set(v) {
            prefs.edit().apply {
                if (v == null) remove(KEY_HOST).remove(KEY_PORT) else putString(KEY_HOST, v.first).putInt(KEY_PORT, v.second)
            }.apply()
        }

    /** The computer's MAC addresses as reported by server-info, for Wake-on-LAN. */
    var macAddresses: List<Long>
        get() = prefs.getString(KEY_MACS, null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        set(v) = prefs.edit().putString(KEY_MACS, v.joinToString(",")).apply()

    private fun load(): Pairing? {
        val enc = prefs.getString(KEY_GUID, null) ?: return null
        val service = prefs.getString(KEY_SERVICE, null) ?: return null
        val guid = runCatching { String(decrypt(enc)) }.getOrNull() ?: return null
        return Pairing(guid, service, prefs.getString(KEY_LIB_NAME, null))
    }

    // ------------------------------------------------------------- Keystore AES-GCM

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(s: String): ByteArray {
        val all = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        return c.doFinal(all, 12, all.size - 12)
    }

    private companion object {
        const val ALIAS = "dacp-pairing"
        const val KEY_GUID = "guid_enc"
        const val KEY_SERVICE = "service_name"
        const val KEY_LIB_NAME = "library_name"
        const val KEY_HOST = "last_host"
        const val KEY_PORT = "last_port"
        const val KEY_MACS = "macs"
    }
}
