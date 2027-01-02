plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
}

// libmpv needs Android 8+. Keep the standard APK compatible with older TVs.
val withMpv = providers.gradleProperty("withMpv").orNull.toBoolean()

android {
    namespace = "com.tvtranslation"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tvtranslation.app"
        minSdk = if (withMpv) 26 else 21
        buildConfigField("boolean", "WITH_MPV", withMpv.toString())
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = true
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    val signingFile = System.getenv("KEYSTORE_PATH")
    if (!signingFile.isNullOrBlank()) {
        signingConfigs.create("production") {
            storeFile = file(signingFile)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("production")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    sourceSets["main"].java.srcDir(if (withMpv) "src/mpv/kotlin" else "src/noMpv/kotlin")
    // An x86-only FFmpeg/MPV folder would prevent loading ARM IJK under ABI translation.
    packaging.jniLibs.excludes += setOf("**/x86/**", "**/x86_64/**")
    packaging.resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/io.netty.versions.properties")
}

kotlin { jvmToolchain(17) }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("io.coil-kt.coil3:coil-compose:${libs.versions.coil.get()}")
    implementation("io.coil-kt.coil3:coil-network-okhttp:${libs.versions.coil.get()}")
    implementation("androidx.datastore:datastore-preferences:1.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.ktor:ktor-server-core-jvm:${libs.versions.ktor.get()}")
    implementation("io.ktor:ktor-server-cio-jvm:${libs.versions.ktor.get()}")
    implementation("com.google.zxing:core:3.5.3")

    for (artifact in listOf("java", "arm64", "armv7a")) {
        implementation("io.github.jdpxiaoming:ijkplayer-$artifact:0.0.26")
    }
    if (withMpv) implementation("dev.jdtech.mpv:libmpv:0.5.1")

    for (module in listOf("exoplayer", "exoplayer-hls", "exoplayer-rtsp", "datasource-okhttp", "ui")) {
        implementation("androidx.media3:media3-$module:${libs.versions.media3.get()}")
    }
    val decoder = file("libs/lib-decoder-ffmpeg-release.aar")
    if (decoder.exists()) implementation(files(decoder))
    else implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")

    testImplementation("junit:junit:4.13.2")
}
