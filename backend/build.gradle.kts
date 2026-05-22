import java.util.Properties

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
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

application {
    mainClass.set("com.example.dateapp.backend.ApplicationKt")
}

kotlin {
    jvmToolchain(17)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Shared domain logic
    implementation(project(":core:model"))
    implementation(project(":core:domain"))

    // Ktor server
    val ktorVersion = "3.1.2"
    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")

    // Ktor client (for calling external APIs)
    implementation("io.ktor:ktor-client-core:$ktorVersion")
    implementation("io.ktor:ktor-client-cio:$ktorVersion")
    implementation("io.ktor:ktor-client-content-negotiation:$ktorVersion")

    // JSON
    implementation("com.google.code.gson:gson:2.11.0")

    // Koin DI
    implementation("io.insert-koin:koin-ktor:4.0.3")
    implementation("io.insert-koin:koin-logger-slf4j:4.0.3")

    // Logging
    implementation("ch.qos.logback:logback-classic:1.5.18")
}

// Inject API keys from local.properties as system properties for runtime
tasks.named<JavaExec>("run") {
    systemProperty("ai.baseUrl", readLocalProperty("ai.baseUrl", "https://api.deepseek.com/"))
    systemProperty("ai.apiKey", readLocalProperty("ai.apiKey"))
    systemProperty("ai.model", readLocalProperty("ai.model", "deepseek-v4-flash"))
    systemProperty("ai.decisionModel", readLocalProperty("ai.decisionModel", "deepseek-v4-flash"))
    systemProperty("amap.apiKey", readLocalProperty("amap.apiKey"))
}
