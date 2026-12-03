package net.polarsystems.install

/**
 * Where an install of [components] left its status command, configuration, data and logs on [os], as
 * (label, value) pairs in the order the summary lists them. macOS and Windows only ever install PolarBot, so
 * [components] only matters on Linux. Shared by the terminal summary and the window.
 */
fun installedPaths(os: Os, components: Set<Component>): List<Pair<String, String>> = when (os) {
    Os.LINUX -> buildList {
        if (Component.POLARBOT in components) {
            add("status" to "systemctl status polarbot")
            add("config" to "/etc/polarbot/config.toml")
            add("data" to "/var/lib/private/polarbot")
            add("logs" to "journalctl -u polarbot")
        }
        if (Component.POLARMANAGER in components) {
            add("config" to "/etc/polarmanager/config.toml")
            add("logs" to "journalctl -u polarmanager")
        }
        if (Component.MINECRAFT in components) {
            add("minecraft" to "sudo systemctl enable --now polar-game@mc1 (after accepting https://aka.ms/MinecraftEULA)")
            add("files" to "/srv/polar-games/mc1, logs: journalctl -u polar-game@mc1")
        }
        if (Component.STORMWORKS in components) {
            add("stormworks" to "sudo systemctl enable --now polar-game@stormworks (needs the server files, see the install output)")
            add("files" to "/srv/polar-games/stormworks, logs: journalctl -u polar-game@stormworks")
        }
    }
    Os.MAC -> listOf(
        "status" to "sudo launchctl print system/net.polarsystems.polarbot",
        "config" to "/Library/Application Support/PolarSystems/polarbot/config.toml",
        "data" to "/Library/Application Support/PolarSystems/polarbot/data",
        "logs" to "/Library/Logs/PolarSystems/polarbot.log",
    )
    Os.WINDOWS -> listOf(
        "status" to "Get-ScheduledTask -TaskPath '\\PolarSystems\\' -TaskName PolarBot",
        "config" to "%ProgramData%\\PolarBot\\config.toml",
        "data" to "%ProgramData%\\PolarBot\\data",
        "logs" to "%ProgramData%\\PolarBot\\logs\\polarbot.log",
    )
}
