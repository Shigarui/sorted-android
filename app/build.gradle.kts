import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val legalAssets = tasks.register<Sync>("collectLegalNotices") {
    from(rootProject.projectDir) {
        include("LICENSE", "NOTICE", "THIRD_PARTY_LICENSES.md", "licenses/*.txt")
    }
    into(layout.buildDirectory.dir("generated/sortedLegal"))
}

android {
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/sortedLegal"))
    namespace = "com.shigarui.sorted"
    compileSdk = 36
    // Use the installed NDK's llvm-strip for the bundled native libraries on every ABI.
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.shigarui.sorted"
        minSdk = 29
        targetSdk = 35
        versionCode = 118
        versionName = "1.0.45"
    }

    buildTypes {
        release {
            vcsInfo { include = false }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Generate an unsigned artifact. Sign externally with the publisher's key.
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // JSch and jspecify both ship OSGi metadata that Android doesn't use
        resources.excludes += setOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE",
            "META-INF/LICENSE.txt",
            "META-INF/NOTICE",
            "META-INF/NOTICE.txt",
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
}

tasks.named("preBuild") { dependsOn(legalAssets) }

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencies {
    implementation("com.android.tools.build:apksig:8.10.1") // Verify staged updates before installer handoff
    // UI (Jetpack Compose)
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")

    // On-device persistence (Room DB)
    val room = "2.8.5"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    // Scheduled auto-sort rules & retry worker
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // NAS WebDAV client + coroutines
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Extra connections: SFTP (JSch, maintained fork) and FTP / FTPS (Apache Commons Net); WebDAV reuses OkHttp
    implementation("com.github.mwiede:jsch:2.28.9")
    implementation("commons-net:commons-net:3.13.0")
    // Google Drive sign-in (Android AuthorizationClient: no client secret or key in the app)
    implementation("com.google.android.gms:play-services-auth:22.0.0")

    // Shizuku privileged deep-folder access (optional fallback for Android/data, Android/obb)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Built-in Wireless ADB (self-contained UID 2000 daemon without needing the Shizuku app)
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")

    // Archive support: native 7-Zip JNI (sevenzipjbinding) for 7z/RAR (decompresses in native memory,
    // no Java heap OOM on large solid-compressed archives — same approach as Solid Explorer)
    implementation("com.sorrowblue.sevenzipjbinding:7-Zip-JBinding-4Android:16.02-2.03.1")
    // Pure-Java fallback for 7z/RAR if native lib fails to load, plus TAR/GZip/BZip2/XZ
    implementation("com.github.junrar:junrar:7.5.5")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")          // 7z and raw LZMA for CHD

    // JVM unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // real org.json for the backup-file tests (the Android jar only has stubs)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
