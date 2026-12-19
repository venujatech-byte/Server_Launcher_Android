package dev.serverlauncher.data

internal enum class TailscaleStep { Review, Connecting, Verify, Browser, Continue, Failed }

/** Only an explicit eligible Overview tap can check inline, and only before server approval. */
internal fun TailscaleStep.showsInlineCheck(oneTap: Boolean): Boolean =
    oneTap && (this == TailscaleStep.Review || this == TailscaleStep.Connecting)

/** A transport failure on the same explicit route can use the original inline workflow. */
internal fun TailscaleStep.canRetryInline(sameTap: Boolean, recoverable: Boolean): Boolean =
    this == TailscaleStep.Failed && sameTap && recoverable
