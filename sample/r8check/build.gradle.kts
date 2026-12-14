// Minimal app that uses WalletKit but never calls WalletKit.Pay.
// `checkPayRemovedByR8` fails if R8 keeps the Pay SDK, its uniffi bindings or JNA,
// i.e. if something made Pay reachable without the app using it.
plugins {
    id(libs.plugins.android.application.get().pluginId)
    id(libs.plugins.kotlin.android.get().pluginId)
}

android {
    namespace = "com.reown.r8check"
    compileSdk = COMPILE_SDK
    defaultConfig {
        applicationId = "com.reown.r8check"
        minSdk = MIN_SDK
        targetSdk = TARGET_SDK
    }
    buildTypes {
        getByName("debug") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = jvmVersion
        targetCompatibility = jvmVersion
    }
}

dependencies {
    implementation(project(":core:android"))
    implementation(project(":product:walletkit"))
}

tasks.register("checkPayRemovedByR8") {
    description = "Fails if R8 keeps the Pay SDK in an app that never calls WalletKit.Pay"
    dependsOn("minifyDebugWithR8")
    val mapping = layout.buildDirectory.file("outputs/mapping/debug/mapping.txt")
    doLast {
        val payPackages = listOf("com.walletconnect.pay.", "uniffi.yttrium_wcpay.", "com.sun.jna.")
        val kept = mapping.get().asFile.readLines()
            .filter { line -> payPackages.any { line.startsWith(it) } }
            .map { it.substringBefore(" ->") }
        check(kept.isEmpty()) {
            "R8 kept Pay classes in an app that never calls WalletKit.Pay:\n" + kept.joinToString("\n")
        }
    }
}
