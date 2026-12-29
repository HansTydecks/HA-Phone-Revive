plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
    }
}

dependencies {
    // Leichtgewichtige Krypto-API (X25519, ChaCha20-Poly1305, SHA-256) für Noise
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    testImplementation("junit:junit:4.13.2")
}

application {
    // Demo-Server für Integrationstests mit aioesphomeapi und Mosquitto
    mainClass.set("de.phonerevive.core.demo.DemoMainKt")
}
