package com.ecosync.app.data

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AesGcmKeyManager
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class PairedMacCredentials(
    val macDeviceId: String,
    val macDeviceName: String,
    val host: String,
    val port: Int,
    val certFingerprint: String,
    val androidDeviceId: String,
    val deviceSecret: String,
)

/**
 * Keystore-backed credential storage using Google Tink (AES256-GCM AEAD with master key
 * in Android Keystore), replacing deprecated EncryptedSharedPreferences.
 */
class KeystoreCredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val credsFile = File(appContext.filesDir, "ecosync_creds.enc")
    private val aead: Aead by lazy {
        AeadConfig.register()
        val keysetHandle = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_PREF_NAME, KEYSET_FILE_NAME)
            .withKeyTemplate(AesGcmKeyManager.aes256GcmTemplate())
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
        keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    fun getOrCreateAndroidDeviceId(): String {
        val existing = loadRawJson()?.optString("androidDeviceId").orEmpty()
        if (existing.isNotEmpty()) return existing
        val created = UUID.randomUUID().toString().lowercase()
        val obj = loadRawJson() ?: JSONObject()
        obj.put("androidDeviceId", created)
        saveRawJson(obj)
        return created
    }

    fun savePairedCredentials(creds: PairedMacCredentials) {
        val obj = JSONObject().apply {
            put("macDeviceId", creds.macDeviceId)
            put("macDeviceName", creds.macDeviceName)
            put("host", creds.host)
            put("port", creds.port)
            put("certFingerprint", creds.certFingerprint)
            put("androidDeviceId", creds.androidDeviceId)
            put("deviceSecret", creds.deviceSecret)
        }
        saveRawJson(obj)
    }

    fun updateHostPort(host: String, port: Int) {
        val current = loadPairedCredentials() ?: return
        if (current.host == host && current.port == port) return
        savePairedCredentials(current.copy(host = host, port = port))
    }

    fun loadPairedCredentials(): PairedMacCredentials? {
        val obj = loadRawJson() ?: return null
        val secret = obj.optString("deviceSecret")
        val macId = obj.optString("macDeviceId")
        if (secret.isEmpty() || macId.isEmpty()) return null
        return PairedMacCredentials(
            macDeviceId = macId,
            macDeviceName = obj.getString("macDeviceName"),
            host = obj.getString("host"),
            port = obj.getInt("port"),
            certFingerprint = obj.getString("certFingerprint"),
            androidDeviceId = obj.getString("androidDeviceId"),
            deviceSecret = secret,
        )
    }

    fun clearPairedCredentials() {
        val id = loadRawJson()?.optString("androidDeviceId").orEmpty()
        if (id.isNotEmpty()) {
            saveRawJson(JSONObject().put("androidDeviceId", id))
        } else if (credsFile.exists()) {
            credsFile.delete()
        }
    }

    private fun loadRawJson(): JSONObject? {
        if (!credsFile.exists()) return null
        val cipher = credsFile.readBytes()
        if (cipher.isEmpty()) return null
        val plain = aead.decrypt(cipher, AAD)
        return JSONObject(String(plain, Charsets.UTF_8))
    }

    private fun saveRawJson(obj: JSONObject) {
        val plain = obj.toString().toByteArray(Charsets.UTF_8)
        val cipher = aead.encrypt(plain, AAD)
        credsFile.writeBytes(cipher)
    }

    companion object {
        private const val KEYSET_PREF_NAME = "ecosync_tink_keyset_prefs"
        private const val KEYSET_FILE_NAME = "ecosync_tink_keyset"
        private const val MASTER_KEY_URI = "android-keystore://ecosync_master_key"
        private val AAD = "ecosync_creds_v1".toByteArray(Charsets.UTF_8)
    }
}
