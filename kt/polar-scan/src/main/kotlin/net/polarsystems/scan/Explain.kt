package net.polarsystems.scan

/** The explanation key of a kind: `scan-explain-<kind>`. */
fun explainKey(kind: SignalKind): String = "scan-explain-${kind.kindId}"

/** The real address of a protected brand (`discord` gives `discord.com`). */
fun officialAddress(brand: String): String = when (brand) {
    "discord", "discordapp", "nitro" -> "discord.com"
    "steam", "steamcommunity" -> "steamcommunity.com"
    "steampowered" -> "store.steampowered.com"
    "epicgames" -> "epicgames.com"
    "roblox" -> "roblox.com"
    "paypal" -> "paypal.com"
    "github" -> "github.com"
    "twitch" -> "twitch.tv"
    "minecraft" -> "minecraft.net"
    "microsoft" -> "microsoft.com"
    "google" -> "google.com"
    "apple" -> "apple.com"
    else -> "the brand's own site"
}

/** The explanation of one signal (key plus arguments; a lookalike also gets `official`). */
fun explanation(signal: Signal): Reason {
    val args = signal.detail.args.toMutableList()
    if (signal.kind == SignalKind.LookalikeDomain) {
        val brand = args.firstOrNull { it.first == "brand" }?.second ?: ""
        args += "official" to officialAddress(brand)
    }
    return Reason(explainKey(signal.kind), args)
}

/**
 * Up to [max] explanations for the strongest signals, one per kind, strongest first. An adult-site
 * link (weight 0) is always explained; signals that lower the score are not.
 */
fun topExplanations(signals: List<Signal>, max: Int): List<Reason> {
    val sorted = signals
        .filter { it.weight > 0.0f || it.kind == SignalKind.AdultDomain }
        .sortedWith { a, b -> b.weight.compareTo(a.weight) }
    val kinds = mutableListOf<SignalKind>()
    val out = mutableListOf<Reason>()
    for (s in sorted) {
        if (out.size >= max) break
        if (s.kind in kinds) continue
        kinds += s.kind
        out += explanation(s)
    }
    // The adult link is a separate category: make sure it is not crowded out.
    if (SignalKind.AdultDomain !in kinds) {
        signals.firstOrNull { it.kind == SignalKind.AdultDomain }?.let { out += explanation(it) }
    }
    return out
}
