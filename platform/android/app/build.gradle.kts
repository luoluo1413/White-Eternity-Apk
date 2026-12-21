import java.util.Properties

plugins {
    id("com.android.application")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.rfvp.launcher"
    compileSdk = 36
    ndkVersion = "25.2.9519653"

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("STARWHITE_KEYSTORE")
                ?: keystoreProps.getProperty("storeFile")
            val ksPass = System.getenv("STARWHITE_STOREPASS")
                ?: keystoreProps.getProperty("storePassword")
            val kAlias = System.getenv("STARWHITE_KEYALIAS")
                ?: keystoreProps.getProperty("keyAlias")
            val kPass = System.getenv("STARWHITE_KEYPASS")
                ?: keystoreProps.getProperty("keyPassword")

            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
            }
            storePassword = ksPass
            keyAlias = kAlias
            keyPassword = kPass
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    defaultConfig {
        applicationId = "com.luoluo.whiteeternity"
        minSdk = 28
        targetSdk = 35
        versionCode = 67
        versionName = "v1.0.6"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                // C++ JNI shim that bridges SurfaceView -> ANativeWindow* -> rfvp_android_* C ABI.
                cppFlags += "-std=c++17"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
            // -PbundleData=true 时把瘦身数据打进 APK（assets/data.zip）
            if ((findProperty("bundleData") as String?)?.toBoolean() == true) {
                assets.srcDir("E:/starwhite_port/out/packed")
            }
        }
    }

    androidResources {
        noCompress.add("zip")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.games:games-activity:4.0.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
}





