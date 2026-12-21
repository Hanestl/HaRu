package com.hanestl.flule34.account

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hanestl.flule34.Site
import com.hanestl.flule34.commitChanges
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Deliberately not a data class: never include either field in toString().
internal class LoginSecret(val email: String, val password: String)

internal object LoginCipher {
    private fun cipher(mode: Int, key: SecretKey, site: Site, owner: String, iv: ByteArray? = null): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (iv == null) init(mode, key) else init(mode, key, GCMParameterSpec(128, iv))
            updateAAD("haru.login.v1:${site.id}:$owner".toByteArray())
        }

    fun seal(key: SecretKey, site: Site, owner: String, secret: LoginSecret): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeUTF(secret.email); it.writeUTF(secret.password) }
        val encrypt = cipher(Cipher.ENCRYPT_MODE, key, site, owner)
        require(encrypt.iv.size == 12)
        return encrypt.iv + encrypt.doFinal(bytes.toByteArray())
    }

    fun open(key: SecretKey, site: Site, owner: String, bytes: ByteArray): LoginSecret {
        require(bytes.size > 28)
        val decrypt = cipher(Cipher.DECRYPT_MODE, key, site, owner, bytes.copyOfRange(0, 12))
        val plain = decrypt.doFinal(bytes, 12, bytes.size - 12)
        try {
            return java.io.DataInputStream(plain.inputStream()).use { LoginSecret(it.readUTF(), it.readUTF()) }
        } finally {
            plain.fill(0)
        }
    }
}

// Dedicated, non-exported preferences. Both Android backup policies exclude all sharedpref data.
// Owner IDs are opaque site identifiers. Addresses and passwords are authenticated separately
// so listing accounts only decrypts their labels. Keep the v1 alias for in-place upgrades.
internal class SavedLogin(val owner: String, val email: String, val remembered: Boolean)
internal class LoginVault(
    context: Context, private val site: Site, namespace: String = "haru.login.v1",
) {
    private val alias = "$namespace.${site.id}"
    val prefs: SharedPreferences = context.getSharedPreferences(alias, Context.MODE_PRIVATE)
    val savedOwner: String? get() = prefs.getString("owner", null)
    // Old Hanime records can still be removed, but never restored or overwritten by a login.
    val automatic: Boolean get() = site == Site.R34 && prefs.getBoolean("automatic", false) && savedOwner != null
    val lastAttempt: Long get() = prefs.getLong("attempt", 0L)
    val revision: Long get() = prefs.getLong("revision", 0L)

    // The retired sign-in form must never decrypt, migrate or reuse a Hanime record.
    val hasLegacyLogins: Boolean get() = site == Site.HANIME && prefs.all.keys.any {
        it == "owner" || it == "sealed" || it.startsWith("label:") || it.startsWith("password:")
    }

    fun clearLegacyLogins() {
        check(site == Site.HANIME)
        write { it.clear() }
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun encode(owner: String, secret: LoginSecret) =
        Base64.encodeToString(LoginCipher.seal(key(true), site, owner, secret), Base64.NO_WRAP)

    private fun decode(owner: String, encoded: String): LoginSecret =
        LoginCipher.open(key(false), site, owner, Base64.decode(encoded, Base64.NO_WRAP))

    private fun owners(): List<String> {
        val ids = org.json.JSONArray(prefs.getString("order", null) ?: "[]")
        return List(ids.length()) { ids.getString(it) }
    }

    private fun write(block: (SharedPreferences.Editor) -> Unit) {
        check(prefs.commitChanges { editor ->
            block(editor)
            editor.putLong("revision", revision + 1)
        })
    }

    // Legacy ciphertext already binds both site and owner. Migration is atomic, including cooldown.
    private fun migrate() {
        val encoded = prefs.getString("sealed", null) ?: return
        val owner = checkNotNull(savedOwner)
        // A missing key must not block a new login or make the old record impossible to remove.
        val label = try { encode("label:$owner", LoginSecret(decode(owner, encoded).email, "")) }
            catch (_: Exception) { null }
        write {
            it.putString("order", org.json.JSONArray(listOf(owner)).toString())
                .putString("label:$owner", label).putString("password:$owner", encoded).remove("sealed")
            if (label == null) it.remove("automatic").remove("attempt")
        }
    }

    // All operations on a site are serialized by its LoginGate, across screens and API instances.
    fun accounts(): List<SavedLogin> {
        check(site == Site.R34)
        migrate()
        return owners().map { owner ->
            val label = prefs.getString("label:$owner", null)
            try {
                val email = if (label != null) decode("label:$owner", label).email else {
                    // Recover a legacy record if the keystore was only temporarily unavailable.
                    val old = decode(owner, checkNotNull(prefs.getString("password:$owner", null)))
                    val recovered = encode("label:$owner", LoginSecret(old.email, ""))
                    write { it.putString("label:$owner", recovered) }
                    old.email
                }
                SavedLogin(owner, email, prefs.contains("password:$owner"))
            } catch (_: Exception) {
                if (savedOwner == owner) setAutomatic(false)
                SavedLogin(owner, "", false)
            }
        }
    }

    fun save(owner: String, secret: LoginSecret, automatic: Boolean) {
        check(site == Site.R34)
        require(owner.isNotBlank() && secret.email.isNotBlank())
        // If the current form replaces the v1 entry, it never has to decrypt the old password.
        if (savedOwner != owner) migrate()
        val order = listOf(owner) + (owners() - owner)
        val label = encode("label:$owner", LoginSecret(secret.email, ""))
        val password = if (secret.password.isEmpty()) null else encode(owner, secret)
        write {
            it.putString("order", org.json.JSONArray(order).toString()).putString("owner", owner)
                .putString("label:$owner", label).putString("password:$owner", password)
                .putBoolean("automatic", password != null && automatic).remove("sealed").remove("attempt")
        }
    }

    fun read(owner: String): LoginSecret {
        check(site == Site.R34)
        migrate()
        val label = decode("label:$owner", checkNotNull(prefs.getString("label:$owner", null)))
        val password = prefs.getString("password:$owner", null) ?: return label
        return decode(owner, password).also { check(it.email == label.email && it.password.isNotEmpty()) }
    }

    fun forgetPassword(owner: String) {
        check(site == Site.R34)
        if (savedOwner != owner && !prefs.contains("password:$owner")) return
        migrate()
        write {
            it.remove("password:$owner")
            if (savedOwner == owner) it.remove("automatic").remove("attempt")
        }
    }

    fun remove(owner: String) {
        check(site == Site.R34)
        val remaining = owners() - owner
        write {
            it.putString("order", org.json.JSONArray(remaining).toString())
                .remove("label:$owner").remove("password:$owner")
            if (savedOwner == owner) it.putString("owner", remaining.firstOrNull())
                .remove("automatic").remove("attempt").remove("sealed")
        }
    }

    fun setAutomatic(enabled: Boolean) {
        if (enabled) {
            check(site == Site.R34)
            migrate()
            check(read(checkNotNull(savedOwner)).password.isNotEmpty())
        }
        if (enabled || prefs.getBoolean("automatic", false)) write { it.putBoolean("automatic", enabled) }
    }

    fun recordAttempt(now: Long) {
        check(prefs.commitChanges { it.putLong("attempt", now) })
    }
}
