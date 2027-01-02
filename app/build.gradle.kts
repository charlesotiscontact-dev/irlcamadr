plugins { id("com.android.application") }
android {
    namespace = "com.example.irlcam"
    compileSdk = 36
    defaultConfig { applicationId = "com.example.irlcam"; minSdk = 24; targetSdk = 35; versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt(); versionName = "0.1.$versionCode"; ndk { abiFilters += "arm64-v8a" } }
    // Khóa ký cố định để bản mới cài đè được lên bản cũ
    signingConfigs {
        getByName("debug") {
            storeFile = file("phosdroid.keystore")
            storePassword = "phosdroid"
            keyAlias = "phosdroid"
            keyPassword = "phosdroid"
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    implementation("com.google.mlkit:face-detection:16.1.7")
}
