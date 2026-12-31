plugins { id("com.android.application") }
android {
    namespace = "com.example.irlcam"
    compileSdk = 36
    defaultConfig { applicationId = "com.example.irlcam"; minSdk = 24; targetSdk = 35; versionCode = 1; versionName = "0.1" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    implementation("com.google.mlkit:face-detection:16.1.7")
}
