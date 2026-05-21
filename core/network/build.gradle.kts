import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use(::load)
    }
}

fun readLocalProperty(name: String, defaultValue: String = ""): String {
    return localProperties.getProperty(name, defaultValue)
}

fun String.asBuildConfigField(): String {
    return "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""
}

android {
    namespace = "com.example.dateapp.core.network"
    compileSdk = 36

    defaultConfig {
        minSdk = 26

        buildConfigField(
            "String",
            "AI_BASE_URL",
            readLocalProperty("ai.baseUrl", "https://api.deepseek.com/").asBuildConfigField()
        )
        buildConfigField(
            "String",
            "AI_API_KEY",
            readLocalProperty("ai.apiKey").asBuildConfigField()
        )
        buildConfigField(
            "String",
            "AI_MODEL",
            readLocalProperty("ai.model", "deepseek-v4-flash").asBuildConfigField()
        )
        buildConfigField(
            "String",
            "AI_DECISION_MODEL",
            readLocalProperty("ai.decisionModel", "deepseek-v4-flash").asBuildConfigField()
        )
        buildConfigField(
            "String",
            "AMAP_API_KEY",
            readLocalProperty("amap.apiKey").asBuildConfigField()
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:model"))

    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
}
