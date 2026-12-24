plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
android {
  namespace = "com.hiep.cgcam"; compileSdk = 35
  defaultConfig { applicationId = "com.hiep.cgcam"; minSdk = 29; targetSdk = 35; versionCode = 1; versionName = "1.0"
    ndk { abiFilters += "arm64-v8a" } }
  signingConfigs { create("fixed") { storeFile = rootProject.file("cgcam.p12"); storeType = "pkcs12"
    storePassword = "cgcam123"; keyAlias = "cgcam"; keyPassword = "cgcam123" } }
  buildTypes { release { isMinifyEnabled = true; isShrinkResources = true; signingConfig = signingConfigs["fixed"]
    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro") } }
  packaging { jniLibs { useLegacyPackaging = true } }
  compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
  kotlinOptions { jvmTarget = "17" }
  buildFeatures { compose = true }
}
dependencies {
  implementation(platform("androidx.compose:compose-bom:2024.12.01"))
  implementation("androidx.compose.material3:material3")
  implementation("androidx.activity:activity-compose:1.9.3")
  for (m in listOf("camera2","lifecycle","video","view","extensions")) implementation("androidx.camera:camera-$m:1.5.0")
  implementation("androidx.exifinterface:exifinterface:1.3.7")
  implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
