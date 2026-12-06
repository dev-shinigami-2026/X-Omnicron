import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    // Local transfer history (PRD: SQLite). Bundles the native library; no server, no network.
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")
    // mDNS / DNS-SD discovery (local multicast only).
    implementation("org.jmdns:jmdns:3.5.12")
    // Remote control: Windows SendInput (relative mouse, Unicode typing).
    implementation("net.java.dev.jna:jna-platform:5.15.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    // Shows capture timings from the Windows screen test.
    testLogging { showStandardStreams = true }
}

compose.desktop {
    application {
        mainClass = "xo.desktop.MainKt"
        // Local discovery is IPv4 broadcast; an IPv4 socket receives it reliably on Windows.
        jvmArgs += "-Djava.net.preferIPv4Stack=true"
        nativeDistributions {
            modules("java.sql") // SQLite transfer history (JDBC)
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "XOmnicron"
            packageVersion = "0.1.0"
            description = "X Omnicron - One Ecosystem. All Your Devices. Zero Internet Dependency."
            vendor = "X Omnicron"
            windows {
                menuGroup = "X Omnicron"
                shortcut = true
                perUserInstall = true
            }
        }
    }
}
