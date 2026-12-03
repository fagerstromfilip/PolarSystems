// PolarBridge: one platform-neutral core plus a thin adapter per platform. No shaded dependencies:
// WebSocket via the JDK's java.net.http, JSON via the Gson every platform ships.
// Build: ./gradlew build -> <module>/build/libs/PolarBridge-<platform>-<version>.jar
allprojects {
    group = "net.polarsystems"
    version = file("$rootDir/../VERSION").readText().trim() // the repository-wide VERSION
    repositories {
        maven("https://repo.papermc.io/repository/maven-public/")
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")
    configure<JavaPluginExtension> { toolchain { languageVersion = JavaLanguageVersion.of(25) } }
    tasks.withType<JavaCompile>().configureEach {
        options.release = 21
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-serial", "-Werror"))
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
}
