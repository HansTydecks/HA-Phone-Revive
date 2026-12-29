plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

dependencies {
    implementation(project(":core"))
}

application {
    // Demo-Satellit ohne Android, für Integrationstests (aioesphomeapi, MQTT) und zum Ausprobieren
    mainClass.set("de.phonerevive.demo.DemoMainKt")
}
