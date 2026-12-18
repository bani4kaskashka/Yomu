import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "app.yomu"
version = "1.4.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi",
            "-opt-in=coil3.annotation.ExperimentalCoilApi",
        )
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.json:json:20240303")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    // Lets the app ask Windows for real borderless full screen.
    implementation("net.java.dev.jna:jna:5.14.0")
    // Draws the QR code a phone scans to join sync.
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}


compose.desktop {
    application {
        mainClass = "app.yomu.MainKt"
        nativeDistributions {
            packageName = "Yomu"
            packageVersion = "1.4.0"
            description = "Yomu comic reader"
            // What the bundled Java runtime needs: windows and drawing, HTTPS, and the bits the libraries ask for.
            modules("java.desktop", "java.instrument", "java.logging", "java.management", "java.naming", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                iconFile.set(project.file("icon.ico"))
            }
        }
    }
}

/** The sync checks: gradlew test --tests app.yomu.SyncTest */
tasks.test {
    useJUnit()
    testLogging { showStandardStreams = true }
    // Always really run. A stored result from an earlier run would say "passed" without anything being tried,
    // and the last sync test depends on settings (YOMU_SYNC_CODE and others) that Gradle does not know about.
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
}

/** Draws every screen with a made-up site and saves pictures of them: gradlew demoShots -Pout=folder */
tasks.register<JavaExec>("demoShots") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.yomu.DemoShotsKt")
    args(providers.gradleProperty("out").getOrElse("build/shots"))
}


/** Checks every site reader against its real site: gradlew checkSites, or -Psites=eh,nh for a few. */
tasks.register<JavaExec>("checkSites") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.yomu.CheckSitesKt")
    args(providers.gradleProperty("sites").getOrElse(""))
}

/** Sync in the real app, off screen, with a second app as the other device: gradlew checkSync, or -Pout=folder for pictures. */
tasks.register<JavaExec>("checkSync") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.yomu.CheckSyncKt")
    args(providers.gradleProperty("out").getOrElse(""))
}

/** Reads the QR code out of a picture of the Show a code window: gradlew readQr -Pfile=picture.png */
tasks.register<JavaExec>("readQr") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.yomu.ReadQrKt")
    args(providers.gradleProperty("file").getOrElse(""))
}

/** Walks through the whole app against a real site, off screen: gradlew checkApp, or -Psite=nh for another site. */
tasks.register<JavaExec>("checkApp") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.yomu.CheckAppKt")
    args(providers.gradleProperty("site").getOrElse("eh"), providers.gradleProperty("words").getOrElse("love"))
}