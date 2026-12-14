import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    kotlin("plugin.serialization")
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
    // QR code for opening the web viewer on a tablet (Apache-2.0, encoding only, no network).
    implementation("com.google.zxing:core:3.5.3")
    testImplementation(kotlin("test"))
}

tasks.test {
    // Shows capture timings from the Windows screen test.
    testLogging { showStandardStreams = true }
}

// Release version: APP_VERSION in core (shown in the app) is the single source.
val appVersion: String = Regex("APP_VERSION = \"([^\"]+)\"")
    .find(rootProject.file("core/src/main/kotlin/xo/core/Model.kt").readText())!!.groupValues[1]

compose.desktop {
    application {
        mainClass = "xo.desktop.MainKt"
        // Local discovery is IPv4 broadcast; an IPv4 socket receives it reliably on Windows.
        jvmArgs += "-Djava.net.preferIPv4Stack=true"
        nativeDistributions {
            modules("java.instrument", "java.sql", "jdk.management", "jdk.unsupported") // from suggestRuntimeModules: SQLite history, JNA, memory size
            // Each OS builds its own formats (jpackage packages only for the OS it runs on).
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg)
            packageName = "X Omnicron"
            packageVersion = appVersion
            description = "X Omnicron - One Ecosystem. All Your Devices. Zero Internet Dependency."
            vendor = "X Omnicron"
            copyright = "X Omnicron"
            windows {
                menuGroup = "X Omnicron"
                shortcut = true
                perUserInstall = true
                // Fixed for every release, so a newer installer replaces the installed version.
                upgradeUuid = "6f1d2a8e-3c47-4b9e-9a51-0e7c2d4b8f13"
                iconFile.set(project.file("icons/icon.ico"))
            }
            linux {
                packageName = "xomnicron"
                debMaintainer = "X Omnicron <noreply@xomnicron.invalid>"
                menuGroup = "Network;FileTransfer;Utility"
                appCategory = "net"
                rpmLicenseType = "MIT"
                shortcut = true
                iconFile.set(project.file("icons/icon.png"))
            }
            macOS {
                // macOS bundle versions must start at 1 (jpackage refuses "0.x.y"). A 0.y.z release is
                // given the bundle version 1.0.<y*100+z>; the app itself still shows its real version.
                val macVersion = appVersion.split(".").map(String::toInt).let { (a, b, c) ->
                    if (a > 0) appVersion else "1.0.${b * 100 + c}"
                }
                packageVersion = macVersion
                dmgPackageVersion = macVersion
                bundleID = "com.xomnicron.desktop"
                dockName = "X Omnicron"
                appCategory = "public.app-category.utilities"
                iconFile.set(project.file("icons/icon.icns"))
                infoPlist {
                    // macOS asks before an app uses the local network (Bonjour/mDNS discovery, direct connections).
                    extraKeysRawXml = """
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>X Omnicron finds and connects to your own devices on this network. Nothing is sent to the internet.</string>
                        <key>NSBonjourServices</key>
                        <array><string>_xomnicron._tcp</string></array>
                    """.trimIndent()
                }
                // Signing and notarisation only when the credentials are provided (CI secrets); never stored here.
                val identity = System.getenv("MACOS_SIGNING_IDENTITY")
                if (!identity.isNullOrBlank()) {
                    signing {
                        sign.set(true)
                        this.identity.set(identity)
                    }
                    val appleId = System.getenv("APPLE_ID")
                    if (!appleId.isNullOrBlank()) {
                        notarization {
                            this.appleID.set(appleId)
                            password.set(System.getenv("APPLE_APP_PASSWORD"))
                            teamID.set(System.getenv("APPLE_TEAM_ID"))
                        }
                    }
                }
            }
        }
    }
}

// jpackage can't look up the RPM's library dependencies when it runs on Ubuntu, so the RPM would
// install on a system without them and then fail to open its window. Name the libraries the
// window needs (fonts and X11 for Java's AWT) by library name, which Fedora, RHEL and openSUSE
// all understand although their package names differ. Every desktop has them anyway.
val rpmLibraries = listOf(
    "libfontconfig.so.1", "libX11.so.6", "libXext.so.6", "libXi.so.6", "libXrender.so.1", "libXtst.so.6",
).joinToString(", ") { "$it()(64bit)" }
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
    if (targetFormat == TargetFormat.Rpm) freeArgs.addAll("--linux-package-deps", rpmLibraries)
}