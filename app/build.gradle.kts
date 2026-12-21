plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val televaUpdateQa = providers.gradleProperty("televaUpdateQa").orNull
val televaPublic = providers.gradleProperty("televaPublic").orNull == "true"
val televaPublicAssets = layout.buildDirectory.dir("televa-public-assets")
val prepareTelevaPublicAssets = tasks.register<Sync>("prepareTelevaPublicAssets") {
    from("src/main/assets")
    exclude("catalog/backup.m3u", "catalog/upstream.m3u")
    into(televaPublicAssets)
}

android {
    if (televaPublic) {
        sourceSets.getByName("main").assets.setSrcDirs(listOf(televaPublicAssets))
        buildTypes.getByName("release") {
            // Preserve upgrade compatibility with existing test installs.
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
        }
    }
    namespace = "ru.jeronimo701.evatv"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.jeronimo701.evatv"
        minSdk = 24
        targetSdk = 34
        versionCode = when (televaUpdateQa) { "true" -> 23; "same" -> 24; else -> 37 }
        versionName = when (televaUpdateQa) { "true" -> "0.1.22"; "same" -> "0.1.23"; else -> "0.2.0" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
if (televaPublic) tasks.named("preBuild") { dependsOn(prepareTelevaPublicAssets) }

dependencies {
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.zxing:core:3.4.1")
    testImplementation("junit:junit:4.13.2")
}

