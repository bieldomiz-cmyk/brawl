plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "com.venice.brawlassist"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.venice.brawlassist"
        minSdk = 26; targetSdk = 34
        versionCode = 1; versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "META-INF/*" }
}

dependencies { implementation("org.tukaani:xz:1.9") }
