plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val televaUpdateQa = providers.gradleProperty("televaUpdateQa").orNull
val televaTest = providers.gradleProperty("televaTest").orNull == "true"
val televaPreview = providers.gradleProperty("televaPreview").orNull == "true"
require(!televaPreview || (!televaTest && televaUpdateQa == null)) { "Preview is a separate release configuration" }
val televaPublic = providers.gradleProperty("televaPublic").orNull == "true"
val televaPublicAssets = layout.buildDirectory.dir("televa-public-assets")
val prepareTelevaPublicAssets = tasks.register<Sync>("prepareTelevaPublicAssets") {
    from("src/main/assets")
    exclude("catalog/backup.m3u", "catalog/upstream.m3u")
    into(televaPublicAssets)
}

android {
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-televa.pro")
        }
        getByName("debug") {
            if(televaPreview) isDebuggable = false
            if(televaTest || televaPreview) {
                isMinifyEnabled = true
                isShrinkResources = false
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-televa.pro")
            }
        }
    }
    if (televaPublic || televaPreview) {
        sourceSets.getByName("main").assets.setSrcDirs(listOf(televaPublicAssets))
        buildTypes.getByName("release") {
            // Release artifacts must be signed separately with the verified original certificate.
            signingConfig = null
            isDebuggable = false
        }
    }
    if (televaPreview) sourceSets.getByName("main").manifest.srcFile("src/preview/AndroidManifest.xml")
    namespace = "ru.jeronimo701.evatv"
    compileSdk = 35
    defaultConfig {
        applicationId = if (televaPreview) "ru.jeronimo701.evatv.preview" else if (televaTest) "ru.jeronimo701.evatv.test15.test" else "ru.jeronimo701.evatv"
        manifestPlaceholders["televaLabel"] = if (televaPreview) "Телева" else if (televaTest) "Телева TEST 29" else "Телева"
        manifestPlaceholders["televaMyLabel"] = if (televaPreview) "Телева" else if (televaTest) "Телева TEST 29" else "Моё ТВ"
        manifestPlaceholders["televaOwnLabel"] = if (televaPreview) "Телева" else if (televaTest) "Телева TEST 29" else "Своё ТВ"
        minSdk = 24
        targetSdk = 34
        versionCode = if (televaPreview) 69 else when (televaUpdateQa) { "true" -> 23; "same" -> 24; else -> if (televaTest) 66 else 70 }
        versionName = if (televaPreview) "0.2.1-preview30" else when (televaUpdateQa) { "true" -> "0.1.22"; "same" -> "0.1.23"; else -> if (televaTest) "0.2.0-test29" else "0.2.2" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
if (televaPublic || televaPreview) tasks.named("preBuild") { dependsOn(prepareTelevaPublicAssets) }

dependencies {
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.zxing:core:3.4.1")
    testImplementation("junit:junit:4.13.2")
}

