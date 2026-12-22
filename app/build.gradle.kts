import java.util.Properties
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use(::load)
    }
}

fun readLocalProperty(name: String, defaultValue: String = ""): String {
    if (name == "jiaqi.url") return providers.gradleProperty(name).orNull
        ?: localProperties.getProperty(name, defaultValue)
    return localProperties.getProperty(name, defaultValue)
}

fun String.asBuildConfigField(): String {
    return "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""
}

val amapApiKey = readLocalProperty(
    name = "amap.apiKey",
    defaultValue = ""
)
val amapSdkBundleVersion = "11.1.200_loc11.1.200_sea9.7.4"

android {
    namespace = "com.example.dateapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.dateapp"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "2.0.0"

        buildConfigField(
            "String",
            "AI_BASE_URL",
            readLocalProperty("ai.baseUrl", "https://api.deepseek.com/").asBuildConfigField()
        )
        buildConfigField(
            "String",
            "AI_API_KEY",
            "".asBuildConfigField()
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
            amapApiKey.asBuildConfigField()
        )
        manifestPlaceholders["AMAP_API_KEY"] = amapApiKey
        buildConfigField("String", "PLANNER_URL", readLocalProperty("jiaqi.url").asBuildConfigField())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            buildConfigField("String", "PLANNER_URL", readLocalProperty("jiaqi.url", "http://10.0.2.2:8080").asBuildConfigField())
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.datastore:datastore-preferences-core:1.1.7")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:domain"))

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.navigation:navigation-compose:2.9.6")

    implementation("androidx.compose.ui:ui:1.9.5")
    implementation("androidx.compose.ui:ui-graphics:1.9.5")
    implementation("androidx.compose.ui:ui-tooling-preview:1.9.5")
    implementation("androidx.compose.foundation:foundation:1.9.5")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")

    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")

    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.amap.api:3dmap-location-search:$amapSdkBundleVersion")
    implementation("io.coil-kt:coil-compose:2.7.0")

    debugImplementation("androidx.compose.ui:ui-tooling:1.9.5")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.9.5")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.9.5")
}



// Fail a production build early when no trusted API origin has been selected.
val validateProductionOrigin by tasks.registering {
    val origin = readLocalProperty("jiaqi.url")
    inputs.property("origin", origin)
    doLast {
        val uri = URI.create(origin)
        require(uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
            uri.query == null && uri.fragment == null && uri.path in listOf("", "/")) {
            "Set jiaqi.url to the production HTTPS origin in local.properties"
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(validateProductionOrigin)
}
