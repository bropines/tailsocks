package io.github.bropines.tailscaled.core

/** A one-shot action belongs to a specific local consent, never to inbox history. */
internal data class ShareActions(
    val web: Boolean = true,
    val copy: Boolean = true,
    val apps: Boolean = false,
    val preview: Boolean = false,
    val save: Boolean = false,
) {
    fun action(offer: ShareEvent, delivery: ShareEvent): Action? {
        if (offer.kind != "offer" || delivery.kind != "received" || delivery.outbound || offer.outbound ||
            offer.id.isEmpty() || offer.id != delivery.id || offer.dir != delivery.dir || offer.peerId != delivery.peerId ||
            offer.self != delivery.self || offer.type != delivery.type) return null
        return when (delivery.type) {
            "text" -> Action.COPY.takeIf { copy && delivery.text.isNotEmpty() }
            "image" -> Action.PREVIEW.takeIf { preview && delivery.path.isNotEmpty() }
            "file", "batch" -> Action.SAVE.takeIf { save && delivery.path.isNotEmpty() }
            "link" -> when (ShareLink.scheme(delivery.url)) {
                null -> null
                "https", "http" -> Action.BROWSER.takeIf { web }
                else -> Action.APP.takeIf { apps }
            }
            else -> null
        }
    }

    enum class Action { BROWSER, APP, COPY, PREVIEW, SAVE }
}
