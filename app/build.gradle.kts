plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.opencode.multilensipcam"
    compileSdk = 34

    val localDebugKeystore = rootProject.file(".android/debug.keystore")

    defaultConfig {
        applicationId = "com.opencode.multilensipcam.pro"
        minSdk = 25
        targetSdk = 34
        versionCode = 10001
        versionName = "1.0.1"
    }

    signingConfigs {
        create("localDebug") {
            storeFile = localDebugKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            if (localDebugKeystore.isFile) {
                signingConfig = signingConfigs.getByName("localDebug")
            }
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (localDebugKeystore.isFile) {
                signingConfigs.getByName("localDebug")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("internal") {
            initWith(getByName("release"))
            applicationIdSuffix = ".internal"
            versionNameSuffix = "-internal"
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
}

val archiveDebugApkOutputs = {
    val debugDir = layout.buildDirectory.dir("outputs/apk/debug").get().asFile
    val sourceApk = debugDir.resolve("app-debug.apk")
    if (!sourceApk.isFile) {
        throw GradleException("Debug APK not found at ${sourceApk.absolutePath}")
    }

    val versionName = android.defaultConfig.versionName ?: "0.0.0"
    val outputName = "LensCast-Pro-v$versionName-debug.apk"

    copy {
        from(sourceApk)
        into(debugDir)
        rename { outputName }
    }

    delete(fileTree(rootDir) {
        include("LensCastPro-debug-latest*.apk", "LensCast-Pro-v*-debug.apk")
    })

    copy {
        from(sourceApk)
        into(rootDir)
        rename { outputName }
    }

    logger.lifecycle("Archived debug APK: ${debugDir.resolve(outputName).absolutePath}")
    logger.lifecycle("Updated root debug APK: ${rootDir.resolve(outputName).absolutePath}")
}

val archiveReleaseApkOutputs = {
    val releaseDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
    val sourceApk = releaseDir.resolve("app-release.apk")
    if (!sourceApk.isFile) {
        throw GradleException("Signed release APK not found at ${sourceApk.absolutePath}")
    }

    val versionName = android.defaultConfig.versionName ?: "0.0.0"
    val outputName = "LensCast-Pro-v$versionName.apk"

    copy {
        from(sourceApk)
        into(releaseDir)
        rename { outputName }
    }

    copy {
        from(sourceApk)
        into(rootDir)
        rename { outputName }
    }

    logger.lifecycle("Archived release APK: ${releaseDir.resolve(outputName).absolutePath}")
    logger.lifecycle("Updated root release APK: ${rootDir.resolve(outputName).absolutePath}")
}

tasks.register("archiveDebugApk") {
    group = "build"
    description = "Archives the debug APK as LensCast-Pro-v<version>-debug.apk."

    doLast {
        archiveDebugApkOutputs()
    }
}

tasks.register("archiveReleaseApk") {
    group = "build"
    description = "Archives the signed release APK as LensCast-Pro-v<version>.apk."

    doLast {
        archiveReleaseApkOutputs()
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    doLast {
        archiveDebugApkOutputs()
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    doLast {
        archiveReleaseApkOutputs()
    }
}

// Keep the internal build separate from the published APK and the debug archive.
tasks.matching { it.name == "assembleInternal" }.configureEach {
    doLast {
        val apk = layout.buildDirectory.file("outputs/apk/internal/app-internal.apk").get().asFile
        check(apk.isFile) { "Internal APK not found at $apk" }
        val output = rootDir.resolve("LensCast-Pro-v${android.defaultConfig.versionName}-internal.apk")
        apk.copyTo(output, overwrite = true)
        logger.lifecycle("Archived internal APK: $output")
    }
}
