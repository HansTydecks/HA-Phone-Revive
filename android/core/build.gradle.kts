plugins {
    id("org.jetbrains.kotlin.jvm")
    `java-library`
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
    api("org.bouncycastle:bcprov-jdk18on:1.83")
    api("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    // Barcode/QR lesen (Apache-2.0, reines Java)
    api("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}

