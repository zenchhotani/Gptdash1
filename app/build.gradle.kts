plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android { namespace = "com.smartdashcam"; compileSdk = 35
 defaultConfig { applicationId = "com.smartdashcam"; minSdk = 29; targetSdk = 35; versionCode = 4; versionName = "0.4" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
}
dependencies {
 implementation("com.google.mediapipe:tasks-vision:0.10.14")
 implementation("com.google.mlkit:image-labeling:17.0.9")
 implementation("com.google.mlkit:object-detection:17.0.2")
 implementation("androidx.activity:activity-ktx:1.10.1")
 implementation("androidx.camera:camera-camera2:1.4.2")
 implementation("androidx.camera:camera-lifecycle:1.4.2")
 implementation("androidx.camera:camera-view:1.4.2")
 implementation("androidx.camera:camera-video:1.4.2")
}