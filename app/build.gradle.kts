plugins {
    id("com.android.application")
}

android {
    namespace = "com.anitime.clockmodule"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.anitime.clockmodule"
        minSdk = 31
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
        resValues = true
    }
}

dependencies {
    compileOnly(files("libs/api-82.jar"))
}
