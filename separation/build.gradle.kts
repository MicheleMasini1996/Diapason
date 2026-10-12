// Pure Kotlin (no Android): the signal processing of vocal separation, testable on a PC with
// the real model through the desktop ONNX Runtime.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.onnxruntime.desktop)
}

tasks.test {
    maxHeapSize = "1g"
    // The model test needs the model file and reference audio: see SeparationModelTest.
    environment("DIAPASON_SEP_TEST_DIR", providers.gradleProperty("sepTestDir").orElse("").get())
}
