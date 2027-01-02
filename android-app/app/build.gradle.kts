// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The update feed built into the launcher: `paradox.feed.url` (https://.../ or .../feed.json) and
// `paradox.feed.key` (the public key `paradox feed keygen` prints). Read from a -P property,
// android-app/local.properties (kept out of the repo) or PARADOX_FEED_URL / PARADOX_FEED_KEY.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
fun feedSetting(name: String): String =
    (findProperty(name) as String?) ?: localProps.getProperty(name)
        ?: System.getenv(name.uppercase().replace('.', '_')) ?: ""

android {
    namespace = "com.paradox.launcher"
    compileSdk = 34

    // Every activity may override dispatchKeyEvent; the check is wrong about it. NewApi stays on: run lintDebug before a release.
    lint { disable += "RestrictedApi" }

    defaultConfig {
        applicationId = (findProperty("paradox.app.id") as String?) ?: "com.paradox.launcher"
        minSdk = 28
        targetSdk = 34
        // The properties are for update rehearsals (the kit's docs/UPDATES.md); releases change the numbers here.
        versionCode = (findProperty("paradox.version.code") as String?)?.toInt() ?: 12
        versionName = (findProperty("paradox.version.name") as String?) ?: "0.3.3"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        buildConfigField("String", "FEED_URL", "\"${feedSetting("paradox.feed.url").trim()}\"")
        buildConfigField("String", "FEED_KEY", "\"${feedSetting("paradox.feed.key").trim()}\"")
        // A build under another name, for trying and measuring. It shows looks in the making, also as fast as the players' build. What may run stays the same.
        buildConfigField("boolean", "TRIAL", (findProperty("paradox.app.id") != null).toString())
        // The own build of whoever makes games or the launcher: as fast as the players' one, and it also starts what nobody signed yet. Decided here,
        // when it is built. There is no switch for it in the app. A file in it says what it is, and `paradox feed publish-apk` refuses it.
        buildConfigField("boolean", "OWN", (findProperty("paradox.own") == "true").toString())
        // A trial copy can look into a folder of its own. So a start without any game can be seen on a device that has games.
        buildConfigField("String", "GAMES", "\"${(findProperty("paradox.games") as String?).takeIf { findProperty("paradox.app.id") != null } ?: "ParadoxGames"}\"")
        // Where "Report on GitHub" opens a pre-filled issue: https://github.com/<owner>/<repo>. Empty hides it.
        buildConfigField("String", "ISSUES_REPO", "\"${feedSetting("paradox.issues.repo").trim()}\"")
    }

    // Release signing: `paradox.sign.store` (keystore path) + `paradox.sign.password` / `.alias`
    // in local.properties. Players' launchers only accept updates signed with the same key, so
    // keep the keystore backed up. Without it, release builds are debug-signed.
    // A leading ~ is your home folder.
    val signStore = feedSetting("paradox.sign.store").trim()
        .replaceFirst(Regex("^~(?=/)"), Regex.escapeReplacement(System.getProperty("user.home")))
    if (signStore.isNotEmpty()) {
        signingConfigs.create("paradox") {
            storeFile = file(signStore)
            storePassword = feedSetting("paradox.sign.password")
            keyAlias = feedSetting("paradox.sign.alias")
            keyPassword = feedSetting("paradox.sign.password")
        }
    }

    buildTypes {
        release {
            // R8 + resource shrinking: smaller APK, faster cold start. Debug-signed for sideloading.
            isMinifyEnabled = true
            isShrinkResources = true
            // A build under another name (paradox.app.id) is for trying and measuring: it never gets the launcher's own key.
            signingConfig = signingConfigs.findByName("paradox").takeIf { findProperty("paradox.app.id") == null } ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // libadrenotools loads its hook libraries (libmain_hook.so, libhook_impl.so, ...) from
            // applicationInfo.nativeLibraryDir, which only holds files when native libs are extracted.
            useLegacyPackaging = true
        }
    }

    // Recorded sounds for switching between games (tools/row_voice.py) and for something earned. A sound service lets them ship
    // inside an app, never as loose files in a public repo, so they live in `src/soundsPrivate` (ignored by git). Without them
    // the launcher calculates its own (feel/Struck.kt).
    val voice = file("src/soundsPrivate/assets")
    val recorded = voice.resolve("voice/land.wav").isFile
    if (recorded) sourceSets["main"].assets.srcDir(voice)
    // The credit the service asks for, shown in Settings > About. Empty without them.
    defaultConfig.buildConfigField("String", "SOUND_CREDIT", if (recorded) "\"elevenlabs.io\"" else "\"\"")

    // The looks of real games, so that the app is dressed from the first start on (the kit's docs/SKINS.md). They have official pictures,
    // letters, sounds and music in them, so they live in `src/looksPrivate` (ignored by git), and -Pparadox.looks=false builds without them.
    // Tests never have them: they check the launcher, not what happens to lie there.
    val looks = file("src/looksPrivate/assets")
    val testing = gradle.startParameter.taskNames.any { "UnitTest" in it }
    if (!testing && findProperty("paradox.looks") != "false" && looks.resolve("looks/index.json").isFile) sourceSets["main"].assets.srcDir(looks)

    if (findProperty("paradox.own") == "true") sourceSets["main"].assets.srcDir(file("src/own/assets"))

    // Tests in the package `look` draw the real screens on this computer, without a phone, and check them.
    // They want more memory, and the first time a download of about 200 MB.
    // So they only run with -Pparadox.look=true.
    val look = findProperty("paradox.look") == "true"
    testOptions {
        // android.jar stubs (KeyEvent, Build…) return defaults instead of throwing in JVM tests.
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = look
        unitTests.all {
            it.filter { isFailOnNoMatchingTests = false; if (look) includeTestsMatching("com.paradox.launcher.look.*") else excludeTestsMatching("com.paradox.launcher.look.*") }
            if (look) { it.maxHeapSize = "1536m"; it.systemProperty("paradox.look.out", layout.buildDirectory.dir("look").get().asFile.path) }
            // Temporary files in a folder of our own, emptied at every start. Windows can't delete a library in use, so each run leaves
            // about 200 MB behind, and in the computer's Temp folder they pile up.
            val own = layout.buildDirectory.dir("tmp/tests").get().asFile
            it.systemProperty("java.io.tmpdir", own.path)
            it.doFirst { own.deleteRecursively(); own.mkdirs() }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    // Ships a baseline profile with the APK so Compose code is precompiled on install.
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM tests (android.jar only has stubs).
    testImplementation("org.json:json:20240303")
    // Draws screens without a phone, for the tests in `look`. Nothing of it gets into the app.
    // Time that only goes on when a test says so.
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
