package net.polarsystems.install

enum class Component(val id: String, val title: String) {
    POLARBOT("polarbot", "PolarBot"),
    POLARMANAGER("polarmanager", "PolarManager"),
    TESSERACT("tesseract", "Tesseract"),
    MINECRAFT("minecraft", "Minecraft server"),
    STORMWORKS("stormworks", "Stormworks server"),
}

sealed interface Availability {
    data object Available : Availability
    data class Unavailable(val reason: String) : Availability
}

fun availability(c: Component, os: Os): Availability = when (c) {
    Component.POLARBOT -> Availability.Available
    Component.POLARMANAGER ->
        if (os == Os.LINUX) Availability.Available else Availability.Unavailable("Linux only for now")
    Component.TESSERACT ->
        if (os == Os.LINUX) Availability.Available else Availability.Unavailable("not available on this OS yet")
    Component.MINECRAFT, Component.STORMWORKS ->
        if (os == Os.LINUX) Availability.Available else Availability.Unavailable("Linux only for now")
}

/** The game servers talk to PolarManager, so choosing one installs it too. */
fun withImplied(components: Set<Component>): Set<Component> =
    if (Component.MINECRAFT in components || Component.STORMWORKS in components) components + Component.POLARMANAGER
    else components

enum class Choice { RECOMMENDED, EVERYTHING, CUSTOM, EXPRESS, PLAN }

private fun available(os: Os, wanted: Collection<Component>): Set<Component> =
    wanted.filterTo(linkedSetOf()) { availability(it, os) == Availability.Available }

/** The components a menu choice selects; CUSTOM and PLAN start from the recommended (pre-ticked) set. */
fun preset(choice: Choice, os: Os): Set<Component> = when (choice) {
    // The game servers stay opt-in: they install Wine and a server that needs your own files or EULA.
    Choice.EVERYTHING -> available(os, Component.entries - Component.MINECRAFT - Component.STORMWORKS)
    else -> available(os, listOf(Component.POLARBOT, Component.TESSERACT))
}
