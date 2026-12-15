// Disposable host-JVM exercise only. Uses VaultSmoke's synthetic gate, never
// an installed application or Android Keystore. No real credentials or hosts.
package dev.serverlauncher.data

import java.io.File
import uniffi.server_launcher_core.*

object VaultProtection {
    external fun bind(storage: Storage, path: String): Boolean
}

private fun denied(operation: () -> Unit) {
    check(runCatching(operation).exceptionOrNull() is VaultException)
}

fun main(args: Array<String>) {
    System.loadLibrary("server_launcher_core")
    val root = File(args[0], "protected-fixture")
    val source = root.resolve("vault")
    val data = root.resolve("vault.protected/vault")
    val slots = root.resolve("vault.protected/slots")
    val first = "throwaway vault fixture".encodeToByteArray()
    val second = "different phrase fixture".encodeToByteArray()
    val third = "recovered phrase fixture".encodeToByteArray()
    val project = SavedServer("Example", 5222u, "projects/sample", "npm start")
    check(VaultProtection.bind(Storage, source.absolutePath))
    if (args[1] == "reopen") {
        check(vaultProtectionEnabled())
        denied { unlockProtectedVault(second) }
        unlockProtectedVault(third)
        check(workspaces().servers.single() == project)
        check(deviceBackups().single().verified)
        closeVault()
        slots.writeBytes(slots.readBytes().apply { this[74] = (this[74].toInt() xor 1).toByte() })
        denied { unlockProtectedVault(third) }
        check(slots.delete())
        denied { vaultProtectionEnabled() }
        check(runCatching { Storage.open(source,false) }.isFailure)
        println("Fresh JVM: protected reopen verified; tampered and missing slots refused")
        return
    }
    check(args[1] == "create" && root.mkdir())
    check(!vaultProtectionEnabled())
    Storage.open(source,true)
    saveServer("phone",0u,project)
    check(snapshotIfDue())
    val stamp = deviceBackups().single().createdSeconds
    inspectDeviceBackup(stamp).use { pending ->
        setActive("termux")
        val unchanged = source.readBytes()
        denied { pending.confirm("RESTORE") }
        denied { inspectDeviceBackup(stamp) }
        denied { prepareVaultProtection(first,false) }
        check(source.readBytes().contentEquals(unchanged))
        check(!root.resolve("vault.pre-restore").exists() && !data.exists())
        setActive("phone")
    }
    val before = source.readBytes()
    Storage.denied = true
    denied { prepareVaultProtection(first,false) }
    Storage.denied = false
    prepareVaultProtection(first,false).use { review ->
        val stale = review.reveal()
        denied { review.reveal() }
        recordAction("home")
        denied { review.confirm(stale) }
        stale.fill(0)
    }
    check(!vaultProtectionEnabled() && !data.exists())
    val recovery = prepareVaultProtection(first,false).use { review ->
        val code = review.reveal()
        check(review.confirm(code) == ProtectionStatus.UPDATED)
        denied { review.confirm(code) }
        code
    }
    check(vaultProtectionEnabled())
    denied { workspaces() }
    val active = data.readBytes()
    val sealed = slots.readBytes()
    check(!active.contentEquals(before))
    check(!data.readText().contains("Example"))
    check(!slots.readText().contains(first.decodeToString()))
    check(!slots.readText().contains(recovery.decodeToString()))
    // Restoring only an old active file cannot force a downgrade.
    source.writeBytes(before)
    check(runCatching { Storage.open(source,false) }.isFailure)
    Storage.denied = true
    denied { unlockProtectedVault(first) }
    Storage.denied = false
    denied { unlockProtectedVault(second) }
    unlockProtectedVault(first)
    check(workspaces().servers.single() == project)
    check(deviceBackups().single().verified)
    denied { changeVaultPassphrase(recovery,third,true) }
    check(changeVaultPassphrase(first,second,false) == ProtectionStatus.UPDATED)
    check(data.readBytes().contentEquals(active))
    check(!slots.readBytes().contentEquals(sealed))
    denied { unlockProtectedVault(first) }
    unlockProtectedVault(second)
    val after = slots.readBytes()
    prepareVaultProtection(second,true).use {
        it.reveal().fill(0)
        denied { it.confirm(recovery) }
    }
    check(slots.readBytes().contentEquals(after))
    val rotated = prepareVaultProtection(second,true).use { review ->
        val code = review.reveal()
        check(review.confirm(code) == ProtectionStatus.UPDATED)
        code
    }
    denied { changeVaultPassphrase(recovery,third,true) }
    Storage.denied = true
    denied { changeVaultPassphrase(rotated,third,true) }
    Storage.denied = false
    check(changeVaultPassphrase(rotated,third,true) == ProtectionStatus.UPDATED)
    denied { workspaces() }
    check(data.readBytes().contentEquals(active))
    recovery.fill(0)
    rotated.fill(0)
    println("Activated, migrated daily copy, rejected stale/denied grants, changed password and rotated recovery")
}
