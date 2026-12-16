// Run outside Android in two fresh JVMs. The software keys are only for this throwaway vault.
package dev.serverlauncher.data

import java.io.File
import kotlinx.coroutines.runBlocking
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

private const val notes = """[{"name":"fixture-notebook-marker"}]"""

private fun checkPlans(server: SavedServer) {
    check(distroShell("--bad") == null)
    val guest = checkNotNull(distroSpec(server, "ubuntu-24.04"))
    check(guest.arguments == listOf(
        "login", "ubuntu-24.04", "--user", "root", "--", "/bin/sh", "-c",
        "cd -P \"\$0\" && exec \"\$@\"", "/root/projects/demo", "npm", "run", "dev"
    ))
    check(distroSpec(server.copy(cwd = "../outside"), "debian") == null)
    check(termuxSpec(server.copy(command = "node src/api.js"), false)?.arguments == listOf("src/api.js"))
    val python = server.copy(command = "python3 -m http.server 5173 --bind 127.0.0.1")
    check(termuxSpec(python, false)?.arguments?.last() == "127.0.0.1")
    check(termuxSpec(python.copy(port = 80u), true) == null)
    check(userUnitDraft("docs", "/srv/docs", "/bin/node", listOf("app.js"), true)
        ?.contains("ExecStart=/bin/node app.js\nRestart=on-failure") == true)
    check(userUnitDraft("docs", "/srv/docs", "/bin/node", listOf("bad\nUser=root"), false) == null)

    val build = "#0 building with local driver\n#1 [build 1/2] RUN demo\n#2 [test 1/2] RUN demo\n#2 CACHED\n#1 detail\n#1 DONE 0.1s\n#3 [test 2/2] COPY . .\n#4 SKIPPED"
    val steps = dockerBuildSteps(build, true)
    check(steps.map { it.state } == listOf("Done", "Cached", "Incomplete", "Skipped", "Log"))
    check(steps[0].title == steps[1].title && steps[0].id != steps[1].id)
    check(steps[0].output == "#1 detail\n#1 DONE 0.1s")
}

private fun checkLocked(file: File) {
    val original = file.readBytes()
    closeVault()
    closeVault()
    check(runCatching { workspaces() }.exceptionOrNull() is VaultException.Locked)
    check(runCatching { projectIds("phone") }.exceptionOrNull() is VaultException.Locked)
    check(runCatching { readNotebook("phone", "commands") }.exceptionOrNull() is VaultException.Locked)
    check(runCatching { saveNotebook("phone", "commands", notes, "[]") }.exceptionOrNull() is VaultException.Locked)
    check(file.readBytes().contentEquals(original))
}

// This disposable profile has no SSH host pin. Admission must fail before
// resolution or transport, and the Tailscale callback must never be invoked.
private fun checkLoginAdmission(file: File, keyHost: HostConfig) = runBlocking {
    val target = keyHost.copy(passwordAuth = true)
    saveHost(target)
    val hosts = workspaces()
    check(hosts.active == target.id && hosts.hosts.single() == target && target.id !in hosts.pins)
    val original = file.readBytes()
    val notified = java.util.concurrent.atomic.AtomicBoolean()
    val checkMode = object : TailscaleCheck {
        override fun requireLogin(token: String) { notified.set(true) }
    }
    suspend fun rejects(expected: Class<out RemoteException>, start: suspend () -> Session) {
        try {
            val opened = start()
            try { opened.retire() } finally { opened.close() }
            error("SSH smoke unexpectedly established a transport")
        } catch (e: RemoteException) {
            check(expected.isInstance(e)) {
                "SSH smoke: expected ${expected.simpleName} before transport, got ${e.javaClass.simpleName}"
            }
        }
        check(!notified.get()) { "SSH smoke received an unexpected browser challenge" }
        check(file.readBytes().contentEquals(original)) { "SSH admission mutated the vault" }
    }
    val oneUse = byteArrayOf(32, 65, 32)
    try {
        rejects(RemoteException.Denied::class.java) { connectWithPassword(target, "unknown", byteArrayOf(10)) }
        rejects(RemoteException.Trust::class.java) { connectWithPassword(keyHost, "unknown", oneUse) }
        rejects(RemoteException.Trust::class.java) { connectWithPassword(target, "unknown", oneUse) }
        rejects(RemoteException.Trust::class.java) { connectTailscale(target, "unknown", checkMode) }
        closeVault()
        rejects(RemoteException.Locked::class.java) { connectWithPassword(target, "unknown", oneUse) }
        rejects(RemoteException.Locked::class.java) { connectTailscale(target, "unknown", checkMode) }
    } finally {
        oneUse.fill(0)
    }
    Storage.open(file, false)
    check(workspaces().identities == hosts.identities)
}

fun main(args: Array<String>) {
    System.loadLibrary("server_launcher_core")
    val file = File(args[0], "smoke.vault")
    val create = args[1] == "create"
    check(create != file.exists())
    Storage.open(file, create)
    val project = SavedServer("demo", 5173u, "projects/demo", "npm run dev")
    checkPlans(project)
    if (create) {
        check(workspaces().active == "phone")
        saveServer("phone", 0u, project)
        val firstId = checkNotNull(projectId("phone", project.port))
        saveServer("phone", project.port, project.copy(port = 8080u))
        check(projectId("phone", 8080u) == firstId)
        check(projectIds("phone") == mapOf(8080.toUShort() to firstId))
        saveServer("phone", 8080u, project)
        saveNotebook("phone", "commands", null, notes)
        val stable = file.readBytes()
        check(projectIds("phone") == mapOf(project.port to firstId))
        check(file.readBytes().contentEquals(stable))
        check(runCatching { saveNotebook("phone", "commands", null, "[]") }.exceptionOrNull() is VaultException.Invalid)
        check(file.readBytes().contentEquals(stable))
        recordAction("run_phone_5173")
        setActive("termux")
        check(projectIds("termux").isEmpty())
        check(runCatching { projectIds("phone") }.exceptionOrNull() is VaultException.Invalid)
        check(readNotebook("termux", "commands") == null)
        check(runCatching { readNotebook("phone", "commands") }.exceptionOrNull() is VaultException.Invalid)
        saveServer("termux", 0u, project.copy(name = "Termux"))
        check(projectIds("termux").getValue(project.port) != firstId)
        recordAction("run_termux_5173")
        saveServer("termux", project.port, null)
        check(projectIds("termux").isEmpty())
        check(workspaces().recent == listOf("run_phone_5173"))
        val id = saveHost(HostConfig("", "Demo", "demo.invalid", 22u, "test", "", true, true, 30u, false))
        generateKey(id)
        recordAction("listeners")
        saveNotebook(id, "desktop", null, "{}")
        val ciphertext = file.readBytes().decodeToString()
        check("demo.invalid" !in ciphertext && "fixture-notebook-marker" !in ciphertext)
        checkLocked(file)
        Storage.open(file, false)
        check(workspaces().active == id && readNotebook(id, "desktop") == "{}")
        println("Created and relocked protected host, stable project and isolated notebook")
    } else {
        val data = workspaces()
        val host = data.hosts.single()
        check(data.active == host.id && data.recent == listOf("listeners", "run_phone_5173"))
        val identity = checkNotNull(data.identities[host.id])
        check(identity.publicKey?.startsWith("ssh-ed25519 ") == true && !identity.hasPassword)
        check(runBlocking { fingerprint(checkNotNull(identity.publicKey)) } == identity.fingerprint)
        check(readNotebook(host.id, "desktop") == "{}")
        val unlocked = host.copy(unlock = false)
        val before = file.readBytes()
        Storage.denied = true
        check(runCatching { saveHost(unlocked) }.exceptionOrNull() is VaultException.Locked)
        check(file.readBytes().contentEquals(before))
        Storage.denied = false
        saveHost(unlocked)
        check(workspaces().identities[host.id] == identity)
        checkLoginAdmission(file, unlocked)
        deleteHost(host.id)
        check(workspaces().servers.single() == project)
        check(termuxSpec(project, false)?.arguments == listOf("run", "dev"))
        check(readNotebook("phone", "commands") == notes)
        saveNotebook("phone", "commands", notes, null)
        check(readNotebook("phone", "commands") == null)
        println("Reopened vault; verified fingerprint, key denial, CAS, PRoot, unit and Docker previews")
    }
    checkLocked(file)
}
