package dev.serverlauncher.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties.*
import java.io.DataInputStream
import java.io.File
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import uniffi.server_launcher_core.*

object Storage {
    private const val alias = "server-launcher-v1"
    private const val provider = "AndroidKeyStore"

    init { System.loadLibrary("server_launcher_core") }

    private external fun openNative(path: String, cipher: Cipher, iv: ByteArray, create: Boolean): Boolean

    private fun generate(strong: Boolean, name: String = alias): SecretKey {
        val spec = KeyGenParameterSpec.Builder(name, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
        if (name != alias) {
            spec.setUserAuthenticationRequired(true)
            if (Build.VERSION.SDK_INT >= 30)
                spec.setUserAuthenticationParameters(15, AUTH_BIOMETRIC_STRONG or AUTH_DEVICE_CREDENTIAL)
            else {
                @Suppress("DEPRECATION")
                spec.setUserAuthenticationValidityDurationSeconds(15)
            }
        }
        if (Build.VERSION.SDK_INT >= 28 && strong) spec.setIsStrongBoxBacked(true)
        return KeyGenerator.getInstance(KEY_ALGORITHM_AES, provider).run {
            init(spec.build())
            generateKey()
        }
    }

    // Called from native code. Only the IV enters Kotlin.
    fun gate(iv: ByteArray): Cipher {
        val name = "$alias-auth"
        val keys = KeyStore.getInstance(provider).apply { load(null) }
        val key = keys.getKey(name,null) as? SecretKey ?: run {
            check(iv.isEmpty())
            try { generate(true,name) } catch (_: ProviderException) { generate(false,name) }
        }
        @Suppress("DEPRECATION")
        val info = SecretKeyFactory.getInstance(KEY_ALGORITHM_AES,provider).getKeySpec(key,KeyInfo::class.java) as KeyInfo
        @Suppress("DEPRECATION")
        check(info.isInsideSecureHardware && info.isUserAuthenticationRequired)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (iv.isEmpty()) init(Cipher.ENCRYPT_MODE,key)
            else init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,iv))
        }
    }

    @Synchronized
    fun open(context: Context): Workspaces {
        val file = File(context.noBackupFilesDir, "vault")
        val create = !file.exists()
        val keys = KeyStore.getInstance(provider).apply { load(null) }
        val key = keys.getKey(alias, null) as? SecretKey ?: run {
            check(create)
            try { generate(true) } catch (_: ProviderException) { generate(false) }
        }
        @Suppress("DEPRECATION")
        check(SecretKeyFactory.getInstance(KEY_ALGORITHM_AES, provider)
            .getKeySpec(key, KeyInfo::class.java).let { (it as KeyInfo).isInsideSecureHardware })
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (create) cipher.init(Cipher.ENCRYPT_MODE, key)
        else {
            val iv = ByteArray(12)
            DataInputStream(file.inputStream()).use {
                it.readInt()
                it.readFully(iv)
            }
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
        check(openNative(file.path, cipher, cipher.iv, create))
        return workspaces()
    }
}
