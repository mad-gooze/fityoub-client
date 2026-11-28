plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.still.scale"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.still.scale"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}

val copyWeb = tasks.register<Copy>("copyWeb") {
    from("../../web")
    include("index.html", "app.js", "protocol.js", "styles.css", "fonts/**")
    into("src/main/assets/www")
}

tasks.named("preBuild") { dependsOn(copyWeb) }
