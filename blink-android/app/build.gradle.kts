import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.blink.counter"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.blink.counter"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "task" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
}

// Face model pehli build par download hota hai.
val downloadModel = tasks.register("downloadModel") {
    doLast {
        val model = file("src/main/assets/face_landmarker.task")
        if (model.exists()) return@doLast
        model.parentFile.mkdirs()
        val part = file("src/main/assets/model.part")
        URI("https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task")
            .toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
        check(part.renameTo(model)) { "Model save nahi hua" }
    }
}
tasks.named("preBuild") { dependsOn(downloadModel) }
