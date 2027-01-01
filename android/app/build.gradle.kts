import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The networks and the demo pictures are shared with the web version. The web version itself is packed too, as the
// scoreboard for browsers on the same Wi-Fi. Without a build of it (npm run build in ../app) the phone app still works,
// but cannot serve browsers. Models come straight from the source folder, because a web build can be out of date.
val files = tasks.register<Sync>("files") {
    from("../../app/public")
    from("../../app/dist") { exclude("models/**", "demo/**"); duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
    into(layout.buildDirectory.dir("files"))
}

android {
    namespace = "org.opendarts.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "org.opendarts.app"
        minSdk = 23
        targetSdk = 36
        versionName = providers.gradleProperty("opendarts.version").getOrElse("0.1.0")
        versionCode = versionName!!.split(".").fold(0) { n, part -> n * 100 + part.toInt() } // 1.2.3 becomes 10203
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
    }
    externalNativeBuild { cmake { path = file("../core/native/CMakeLists.txt"); version = "3.31.6" } }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("files"))
    androidResources { noCompress += "odn" }
    signingConfigs {
        // Not a secret. Everyone builds with the same key, so a newer build installs over an older one and keeps its matches.
        getByName("debug") { storeFile = file("shared.keystore"); storePassword = "android"; keyAlias = "shared"; keyPassword = "android" }
        // Set these in ~/.gradle/gradle.properties to sign releases with your own key.
        val store = providers.gradleProperty("opendarts.keystore").orNull
        if (store != null) create("release") {
            storeFile = file(store)
            storePassword = providers.gradleProperty("opendarts.keystore.password").get()
            keyAlias = providers.gradleProperty("opendarts.key").get()
            keyPassword = providers.gradleProperty("opendarts.key.password").get()
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // the screens are tested with the real scoring code, compiled for this computer
        unitTests.all {
            it.dependsOn(":core:hostLib")
            it.systemProperty("java.library.path", rootDir.resolve("core/build/native").path)
            it.systemProperty("shots", layout.buildDirectory.dir("shots").get().asFile.path)
            it.maxHeapSize = "2g"
        }
    }
    packaging { resources.excludes += setOf("META-INF/*", "kotlin/**", "DebugProbesKt.bin") }
}
tasks.named("preBuild") { dependsOn(files) }
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity)
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.okhttp)
    testImplementation(kotlin("test"))
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.test)
    debugImplementation(libs.compose.manifest)
}
