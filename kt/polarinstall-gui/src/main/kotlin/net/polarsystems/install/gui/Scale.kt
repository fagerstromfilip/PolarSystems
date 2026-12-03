package net.polarsystems.install.gui

/** The UI scale factor the desktop asks for, or null when it says nothing usable (Linux only; callers decide). */
fun uiScale(env: (String) -> String?, run: (List<String>) -> String?): Double? {
    fun num(s: String?): Double? = s?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

    val gdk = env("GDK_SCALE")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    val gdkDpi = num(env("GDK_DPI_SCALE"))
    if (gdk != null || gdkDpi != null) return (gdk ?: 1) * (gdkDpi ?: 1.0)

    run(listOf("xrdb", "-query"))?.lineSequence()
        ?.firstOrNull { it.trimStart().startsWith("Xft.dpi:") }
        ?.substringAfter(':')?.let(::num)?.let { return it / 96.0 }

    val text = run(listOf("gsettings", "get", "org.gnome.desktop.interface", "text-scaling-factor"))
    return num(text?.trim()?.removePrefix("double")?.trim())
}

/** Sets sun.java2d.uiScale from the desktop's scale unless the user already did. Call before any AWT use. */
fun applyUiScale(env: (String) -> String? = System::getenv, run: (List<String>) -> String? = Theme::runCommand) {
    if (System.getProperty("sun.java2d.uiScale") != null) return
    val scale = uiScale(env, run) ?: return
    System.setProperty("sun.java2d.uiScale", scale.toString())
    System.setProperty("sun.java2d.uiScale.enabled", "true")
}

/** Whether the Windows build runs under Wine: WINEPREFIX is set, or Wine's registry key exists. */
fun isWine(env: (String) -> String?, run: (List<String>) -> String?): Boolean =
    !env("WINEPREFIX").isNullOrBlank() || run(listOf("reg", "query", "HKCU\\Software\\Wine")) != null
