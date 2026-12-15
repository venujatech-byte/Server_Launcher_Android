// Run outside Android in two fresh JVMs. The software keys are only for this throwaway vault.
package dev.serverlauncher.data

import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import uniffi.server_launcher_core.*

object Storage {
    private external fun openNative(path: String, cipher: Cipher, iv: ByteArray, create: Boolean): Boolean
    var denied = false
    private fun cipher(iv: ByteArray, purpose: Byte) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        val key = SecretKeySpec(ByteArray(32) { purpose }, "AES")
        if (iv.isEmpty()) init(Cipher.ENCRYPT_MODE, key)
        else init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
    }
    fun gate(iv: ByteArray): Cipher {
        check(!denied)
        return cipher(iv, 2)
    }
    fun open(file: File, create: Boolean) {
        val iv = if (create) byteArrayOf() else file.readBytes().copyOfRange(4, 16)
        val wrapper = cipher(iv, 1)
        check(openNative(file.absolutePath, wrapper, wrapper.iv, create))
    }
}

fun main(args: Array<String>) {
    System.loadLibrary("server_launcher_core")
    val file = File(args[0], "smoke.vault")
    val create = args[1] == "create"
    check(create != file.exists())
    Storage.open(file, create)
    val project = SavedServer("demo", 5173u, "projects/demo", "npm run dev")
    if (create) {
        check(workspaces().active == "phone")
        saveServer("phone", 0u, project)
        recordAction("run_phone_5173")
        setActive("termux")
        saveServer("termux", 0u, project.copy(name = "Termux"))
        recordAction("run_termux_5173")
        saveServer("termux", project.port, null)
        check(workspaces().recent == listOf("run_phone_5173"))
        val id = saveHost(HostConfig("", "Demo", "demo.invalid", 22u, "test", "", true, true, 30u, false))
        generateKey(id)
        recordAction("listeners")
        check(!file.readBytes().decodeToString().contains("demo.invalid"))
        println("Created protected host, key and local project")
    } else {
        val data = workspaces()
        val host = data.hosts.single()
        check(data.active == host.id && data.recent == listOf("listeners", "run_phone_5173"))
        val identity = checkNotNull(data.identities[host.id])
        check(identity.publicKey?.startsWith("ssh-ed25519 ") == true && !identity.hasPassword)
        val unlocked = host.copy(unlock = false)
        val before = file.readBytes()
        Storage.denied = true
        check(runCatching { saveHost(unlocked) }.exceptionOrNull() is VaultException.Locked)
        check(file.readBytes().contentEquals(before))
        Storage.denied = false
        saveHost(unlocked)
        check(workspaces().identities[host.id] == identity)
        deleteHost(host.id)
        check(workspaces().servers.single() == project)
        check(termuxSpec(project, false)?.arguments == listOf("run", "dev"))
        println("Reopened vault, denied then allowed key use, preserved identity and project")
    }
}
