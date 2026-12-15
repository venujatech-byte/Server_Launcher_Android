package dev.serverlauncher.data

internal val packageManagers = listOf("apt", "dnf", "pacman", "apk")
private val packageId = Regex("[A-Za-z0-9][A-Za-z0-9+._-]{0,189}")
internal val packageQuery = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,47}")

internal enum class AppOperation(val title: String, val changes: Boolean = false) {
    LIST("Installed packages"), SEARCH("Search catalog"), DETAILS("Package details"),
    CHECK("Check updates"), DOWNLOAD("Download", true), INSTALL("Install", true),
    UPGRADE("Upgrade", true), REMOVE("Remove", true)
}

internal data class AppPackage(val manager: String, val name: String, val version: String, val arch: String) {
    fun valid() = manager in packageManagers && packageId.matches(name)
}

/** Never accept a free-form local command. Only a reviewed package manager and typed operation. */
internal fun localPackageRequest(
    manager: String, operation: AppOperation, value: String, distro: String?,
): TermuxRequest {
    require(manager in packageManagers && (distro != null || manager == "apt")) { "Choose the correct package manager." }
    when (operation) {
        AppOperation.LIST -> require(value.isEmpty())
        AppOperation.SEARCH -> require(packageQuery.matches(value)) { "Search by package name, using letters, numbers, - or _." }
        else -> require(packageId.matches(value)) { "Choose a valid package from the list." }
    }
    // APT interprets a trailing +/- as an instruction to install/remove, even in the opposite action.
    require(manager != "apt" || !operation.changes || value.lastOrNull() !in listOf('+', '-')) {
        "Manage ambiguous APT package names directly in Termux."
    }
    val args = when (manager) {
        "apt" -> when (operation) {
            AppOperation.LIST -> listOf("dpkg-query", "-W", "-f=\${Package}\\t\${Version}\\t\${Architecture}\\t\${db:Status-Status}\\n")
            AppOperation.SEARCH -> listOf("apt-cache", "search", "--names-only", value)
            AppOperation.DETAILS -> listOf("apt-cache", "show", value)
            AppOperation.CHECK -> listOf("apt-cache", "policy", value)
            AppOperation.DOWNLOAD -> listOf("apt", "download", value)
            AppOperation.INSTALL -> listOf("apt", "install", value)
            AppOperation.UPGRADE -> listOf("apt", "install", "--only-upgrade", value)
            AppOperation.REMOVE -> listOf("apt", "remove", value)
        }
        "dnf" -> when (operation) {
            AppOperation.LIST -> listOf("rpm", "-qa", "--qf", "%{NAME}\\t%{VERSION}-%{RELEASE}\\t%{ARCH}\\n")
            AppOperation.SEARCH -> listOf("dnf", "-q", "list", "--available", "*$value*")
            AppOperation.DETAILS -> listOf("dnf", "info", value)
            AppOperation.CHECK -> listOf("dnf", "list", "--upgrades", value)
            AppOperation.DOWNLOAD -> listOf("dnf", "download", value)
            AppOperation.INSTALL -> listOf("dnf", "install", value)
            AppOperation.UPGRADE -> listOf("dnf", "upgrade", value)
            AppOperation.REMOVE -> listOf("dnf", "remove", value)
        }
        "pacman" -> when (operation) {
            AppOperation.LIST -> listOf("pacman", "-Q")
            AppOperation.SEARCH -> listOf("pacman", "-Ss", value)
            AppOperation.DETAILS, AppOperation.CHECK -> listOf("pacman", "-Si", value)
            AppOperation.DOWNLOAD -> listOf("pacman", "-Sw", value)
            AppOperation.INSTALL, AppOperation.UPGRADE -> listOf("pacman", "-S", "--needed", value)
            AppOperation.REMOVE -> listOf("pacman", "-R", value)
        }
        else -> when (operation) {
            AppOperation.LIST -> listOf("apk", "-q", "info")
            AppOperation.SEARCH -> listOf("apk", "-q", "search", "*$value*")
            AppOperation.DETAILS -> listOf("apk", "info", "-a", value)
            AppOperation.CHECK -> listOf("apk", "policy", value)
            AppOperation.DOWNLOAD -> listOf("apk", "fetch", value)
            AppOperation.INSTALL -> listOf("apk", "add", value)
            AppOperation.UPGRADE -> listOf("apk", "upgrade", value)
            AppOperation.REMOVE -> listOf("apk", "del", value)
        }
    }
    return TermuxRequest(args.first(), args.drop(1), distro = distro, interactive = operation.changes)
}

private val spaces = Regex("\\s+")

internal fun parseApplications(manager: String, catalog: Boolean, output: String): List<AppPackage> {
    require(manager in packageManagers)
    return output.lineSequence().mapNotNull { row ->
        if (row.length > 2048 || row.isBlank() || row.reviewedUtf8Size(multiline = true) < 0) return@mapNotNull null
        // APT descriptions can be many words long; only the package ID is used.
        val fields = if (manager == "apt" && catalog) emptyList() else row.split(spaces, limit = 5)
        val entry = when {
            manager == "apt" && catalog && " - " in row ->
                AppPackage(manager, row.substringBefore(" - "), "", "")
            manager == "apt" && !catalog && fields.size == 4 && fields[3] == "installed" ->
                AppPackage(manager, fields[0], fields[1], fields[2])
            manager == "dnf" && catalog && fields.size >= 3 && '.' in fields[0] ->
                AppPackage(manager, fields[0].substringBeforeLast('.'), fields[1], fields[0].substringAfterLast('.'))
            manager == "dnf" && !catalog && fields.size == 3 ->
                AppPackage(manager, fields[0], fields[1], fields[2])
            manager == "pacman" && fields.size >= 2 && (!catalog || '/' in fields[0]) ->
                AppPackage(manager, fields[0].substringAfter('/'), fields[1], "")
            manager == "apk" && fields.size == 1 -> AppPackage(manager, fields[0], "", "")
            else -> null
        }
        entry?.takeIf { it.valid() && it.version.length <= 128 && it.arch.length <= 48 }
    }.distinctBy { it.name to it.arch }.sortedBy { it.name }.toList()
}
