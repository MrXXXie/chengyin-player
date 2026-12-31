package dev.localaudio.player.ui

import dev.localaudio.player.data.CatalogPresetId
import java.security.MessageDigest
import java.util.Base64

internal data class OutputRoute(
    val group: String,
    val key: String,
    val modelKey: String? = null,
    val isKnown: Boolean = true,
    val scopeLabel: String = ""
) {
    val preferenceKeys: List<String>
        get() = if (isKnown) listOfNotNull(key, modelKey, group).distinct() else emptyList()

    companion object {
        val Unknown = OutputRoute("输出待确认", "", isKnown = false)
    }
}

internal fun routeKey(group: String, identity: String): OutputRoute {
    if (identity.isBlank()) return OutputRoute(group, group)
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
    val suffix = Base64.getUrlEncoder().withoutPadding().encodeToString(digest.copyOf(12))
    return OutputRoute(group, "$group:$suffix")
}

internal fun usbRoute(vendor: Int, product: Int, serial: String?): OutputRoute {
    val model = "$vendor:$product"
    val fallback = routeKey("USB DAC", model)
    return if (serial.isNullOrBlank()) fallback.copy(scopeLabel = "同型号") else
        routeKey("USB DAC", "$model:$serial").copy(modelKey = fallback.key)
}

// Available devices are not necessarily in use: do not infer an active external
// output when routing information is missing, or choose one side of a mirrored route.
internal fun chooseOutput(active: List<OutputRoute>, available: List<OutputRoute>): OutputRoute {
    if (active.isNotEmpty()) return active.distinct().singleOrNull() ?: OutputRoute.Unknown
    return if (available.isNotEmpty() && available.all { it.group == "扬声器" && it.isKnown })
        routeKey("扬声器", "") else OutputRoute.Unknown
}

internal inline fun <T> selectedDirectOutput(
    selection: String, devices: List<T>, name: (T) -> String, granted: (T) -> Boolean, describe: (T) -> OutputRoute
): OutputRoute {
    if (selection.isBlank()) return OutputRoute.Unknown
    val selected = devices.singleOrNull { name(it) == selection } ?: return OutputRoute.Unknown
    return if (granted(selected)) describe(selected) else OutputRoute.Unknown
}

internal data class RouteBinding(val id: String?, val muted: Boolean)

internal fun OutputRoute.readBinding(value: (String) -> String?, mute: (String) -> Boolean?): RouteBinding {
    val keys = preferenceKeys
    // An explicitly empty device binding must shadow an inherited group binding.
    return RouteBinding(keys.firstNotNullOfOrNull(value)?.takeIf(String::isNotBlank),
        keys.firstNotNullOfOrNull(mute) ?: false)
}

internal fun mayUseSuggestion(original: OutputRoute, current: OutputRoute, requestedId: String, binding: RouteBinding) =
    original.isKnown && original == current && !binding.muted && binding.id == requestedId

internal fun samePreset(a: String?, b: String) = CatalogPresetId.same(a, b)
