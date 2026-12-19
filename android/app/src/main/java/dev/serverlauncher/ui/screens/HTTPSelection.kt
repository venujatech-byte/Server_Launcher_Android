package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.HttpTemplate

/** Workspace-local timing and status only; never the request headers or response data. */
internal data class HttpStatus(val code: Int, val elapsedMs: Long)

internal data class HttpRouteFilter(val query: String = "", val method: String? = null) {
    fun matches(saved: HttpTemplate): Boolean {
        val text = query.trim()
        return (method == null || saved.method == method) &&
            (saved.name.contains(text, true) || saved.address.contains(text, true) || saved.method.contains(text, true))
    }
}

internal data class HttpRouteStatus(val route: HttpTemplate, val status: HttpStatus)
internal data class HttpRouteSelection(val rows: List<HttpTemplate>, val latest: HttpRouteStatus?)

/** Reinserted statuses are in completion order. Both the list and footer use the same eligible routes. */
internal fun visibleHttpRoutes(
    saved: List<HttpTemplate>, statuses: Map<HttpTemplate, HttpStatus>, filter: HttpRouteFilter,
): HttpRouteSelection {
    val rows = saved.filter(filter::matches)
    val eligible = rows.toHashSet()
    val latest = statuses.entries.lastOrNull { it.key in eligible }
        ?.let { HttpRouteStatus(it.key, it.value) }
    return HttpRouteSelection(rows, latest)
}
