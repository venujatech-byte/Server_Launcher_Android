package dev.serverlauncher.ui.screens

import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.PackageAction
import uniffi.server_launcher_core.PackageRow

internal class AppReview(val operation: AppOperation, val value: String) {
    var entries: List<AppPackage>? = null
    lateinit var request: WorkRequest
    val listing get() = operation == AppOperation.LIST || operation == AppOperation.SEARCH
}

internal fun packageReview(a: Actions, operation: AppOperation, manager: String, value: String,
                          local: Boolean, distro: String?): AppReview {
    val review = AppReview(operation, value)
    val notice = if (operation.changes) R.string.apps_change else R.string.apps_read
    val kind = ActivityKind.Package
    if (local) {
        val integration = requireNotNull(a.integration)
        val plan = localPackageRequest(manager, operation, value, distro)
        require(plan.validationError == null) { plan.validationError.orEmpty() }
        review.request = WorkRequest(a.workspace, kind, notice, {
            it.integration === integration && integration.linked &&
                (distro == null || distro == integration.selectedProfile && distro in integration.profiles)
        }) {
            PreparedWork(plan.review) {
                val reply = integration.executeReviewed(plan, if (operation.changes) 600_000L else 60_000L)
                if (review.listing && reply.successful && !reply.truncated) {
                    review.entries = withContext(Dispatchers.Default) {
                        parseApplications(manager, operation == AppOperation.SEARCH, reply.stdout)
                    }
                }
                val issue = if (review.listing && reply.truncated)
                    "The package list was clipped. Narrow the search before choosing a package." else reply.message
                ExecutionOutput(reply.stdout, reply.stderr, reply.exitCode?.toLong(), reply.truncated, issue)
            }
        }
    } else if (review.listing || operation == AppOperation.DETAILS) {
        val session = requireNotNull(a.verifiedSession)
        review.request = WorkRequest(a.workspace, kind, notice, {
            it.verifiedSession === session
        }) {
            val action = when (operation) {
                AppOperation.LIST -> "Read installed Linux package names, versions and architectures."
                AppOperation.SEARCH -> "Search configured package metadata for: $value"
                else -> "Read $manager package information for: $value"
            }
            PreparedWork(action) {
                if (review.listing) {
                    val rows = if (operation == AppOperation.SEARCH) session.searchPackages(value) else session.packages()
                    review.entries = rows.map(PackageRow::asEntry).filter { it.valid() }
                    ExecutionOutput(exitCode = 0L)
                } else ExecutionOutput(stdout = session.packageDetails(manager, value), exitCode = 0L)
            }
        }
    } else {
        val action = PackageAction.valueOf(operation.name)
        review.request = remoteRequest(a, kind, notice) { it.preparePackage(manager, value, action) }
    }
    return review
}

private fun PackageRow.asEntry() = AppPackage(manager, name, readableOutput(version), readableOutput(arch))
