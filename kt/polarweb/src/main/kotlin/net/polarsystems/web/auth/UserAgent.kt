package net.polarsystems.web.auth

/** A short device label from a User-Agent, e.g. "Firefox on Linux". Hand-written; unknown input gives "Unknown browser". */
fun deviceLabel(userAgent: String?): String {
    val ua = userAgent?.take(512) ?: return "Unknown browser"
    val browser = when {
        "Edg/" in ua || "EdgA/" in ua || "EdgiOS/" in ua -> "Edge"
        "OPR/" in ua || "Opera" in ua -> "Opera"
        "Firefox/" in ua || "FxiOS/" in ua -> "Firefox"
        "Chrome/" in ua || "CriOS/" in ua || "Chromium/" in ua -> "Chrome"
        "Safari/" in ua && "Version/" in ua -> "Safari"
        else -> return "Unknown browser"
    }
    val os = when {
        "iPhone" in ua -> "iPhone"
        "iPad" in ua -> "iPad"
        "Android" in ua -> "Android"
        "Windows" in ua -> "Windows"
        "Mac OS X" in ua || "Macintosh" in ua -> "macOS"
        "CrOS" in ua -> "ChromeOS"
        "Linux" in ua || "X11" in ua -> "Linux"
        else -> return browser
    }
    return "$browser on $os"
}
