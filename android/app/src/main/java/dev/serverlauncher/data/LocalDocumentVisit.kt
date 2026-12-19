package dev.serverlauncher.data

/** A local file picker may outlive foreground SSH, but not a new login or explicit disconnect. */
internal class LocalDocumentVisit {
    var mark: Any? = null
        private set

    fun accepted() { mark = Any() }
    fun retired(preserveDocument: Boolean) { if (!preserveDocument) mark = null }
    fun allows(issued: Any?) = issued != null && mark === issued
}
