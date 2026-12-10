import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

android {
    namespace = "com.carobd.kushaq"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.carobd.kushaq"
        minSdk = 26
        targetSdk = 34
        versionCode = 16
        versionName = "1.15"
        ndk {
            // OnePlus 5 and nearly every phone from the last 8 years. Add "armeabi-v7a" for very old phones.
            abiFilters += listOf("arm64-v8a")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            // The dashboard's own files (Python, HTML, car profiles), copied from the repo root at build time.
            assets.srcDir(layout.buildDirectory.dir("generated/obdAssets"))
        }
    }
}

dependencies {
    // Android Auto: the in-car screen is built from Google's car templates (see CarDashService).
    implementation("androidx.car.app:app:1.4.0")
}

chaquopy {
    defaultConfig {
        version = "3.12"
        pip {
            install("obd==0.7.3")
            install("pyserial==3.5")
            install("numpy")          // only for the "Hidden data lab"; live data works without it
        }
    }
}

// The OBD engine (Python) and the dashboard screen live at the repository root; they are copied into
// the app on every build. The app unpacks them to its storage at start (see ObdService).
val copyDashboard by tasks.registering(Sync::class) {
    from(rootDir.parentFile) {
        include("obd_dashboard.py", "cars.py", "trips.py", "re_learn.py", "hyundai.py",
                "dashboard.html", "*_pids.json", "cars/*.json", "fonts/Outfit.ttf", "fonts/OFL.txt", "static/*")
    }
    into(layout.buildDirectory.dir("generated/obdAssets/obd"))
}
tasks.named("preBuild") { dependsOn(copyDashboard) }

// Keep every APK: after each build, copy it to <repo>/releases/KushaqOBD-v<version>.apk. An existing
// file is never overwritten; a rebuild of the same version gets a time stamp instead.
// Bump versionCode / versionName above for each new release.
val keepApk by tasks.registering {
    doLast {
        val ver = android.defaultConfig.versionName
        val src = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        val dir = rootDir.parentFile.resolve("releases").apply { mkdirs() }
        var dest = dir.resolve("KushaqOBD-v$ver.apk")
        if (dest.exists()) {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm").format(Date())
            dest = dir.resolve("KushaqOBD-v$ver-$stamp.apk")
        }
        src.copyTo(dest)
        println("APK kept: $dest")
    }
}
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy(keepApk) }
