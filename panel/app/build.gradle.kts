plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.probe.normsg"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        applicationId = "dev.probe.normsg"
        minSdk = 33
        targetSdk = 37
        versionCode = 24
        versionName = "1.3.15-beta.2"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}



dependencies {
    compileOnly("io.github.libxposed:api:101.0.1")
    implementation("io.github.libxposed:service:101.0.0")

    // DexKit: locate obfuscated host entries at runtime instead of hard-coding R8 names.
    implementation("org.luckypray:dexkit:2.3.1")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-beta03")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.5-beta03")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.5-beta03")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-beta03")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:0.9.5-beta03")

    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.13.1")
    // Comma liquid glass (app/src/main/java/surf/comma/...): DesignSpring and the press tracking spring on this.
    implementation("androidx.dynamicanimation:dynamicanimation:1.1.0")
}
