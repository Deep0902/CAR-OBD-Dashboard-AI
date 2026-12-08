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
        versionCode = 1
        versionName = "1.0"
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

// Copy the dashboard from the repository root into the app, so the app always ships the same code
// that runs on the laptop. The app unpacks these to its storage at start (see ObdService).
val copyDashboard by tasks.registering(Sync::class) {
    from(rootDir.parentFile) {
        include("*.py", "dashboard.html", "*_pids.json", "cars/*.json")
        exclude("bt_bridge.py", "bt_bridge_win.py", "re_offline.py")   // macOS / Windows / offline tools
    }
    into(layout.buildDirectory.dir("generated/obdAssets/obd"))
}
tasks.named("preBuild") { dependsOn(copyDashboard) }
