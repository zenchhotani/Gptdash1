plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android { namespace = "com.smartdashcam"; compileSdk = 35
 defaultConfig { applicationId = "com.smartdashcam"; minSdk = 29; targetSdk = 35; versionCode = 1; versionName = "0.1" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
}
dependencies {
 implementation("androidx.activity:activity-ktx:1.10.1")
 implementation("androidx.camera:camera-camera2:1.4.2")
 implementation("androidx.camera:camera-lifecycle:1.4.2")
 implementation("androidx.camera:camera-view:1.4.2")
 implementation("androidx.camera:camera-video:1.4.2")
}