rootProject.name = "polarsystems"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

include(":polarbot")
project(":polarbot").projectDir = file("kt/polarbot")

include(":polar-i18n")
project(":polar-i18n").projectDir = file("kt/polar-i18n")

include(":polar-scan")
project(":polar-scan").projectDir = file("kt/polar-scan")

include(":polar-proto")
project(":polar-proto").projectDir = file("kt/polar-proto")

include(":polarmanager")
project(":polarmanager").projectDir = file("kt/polarmanager")

include(":polar-db")
project(":polar-db").projectDir = file("kt/polar-db")

include(":polarinstall")
project(":polarinstall").projectDir = file("kt/polarinstall")

include(":polarinstall-gui")
project(":polarinstall-gui").projectDir = file("kt/polarinstall-gui")

include(":polar-web-ui")
project(":polar-web-ui").projectDir = file("kt/polar-web-ui")

include(":polar-site")
project(":polar-site").projectDir = file("kt/polar-site")

include(":polarweb")
project(":polarweb").projectDir = file("kt/polarweb")

include(":polar-botapi")
project(":polar-botapi").projectDir = file("kt/polar-botapi")

include(":browser-tests")
project(":browser-tests").projectDir = file("kt/browser-tests")
