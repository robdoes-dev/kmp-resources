/*
 * Convention for pure Kotlin/JVM library modules (e.g. `core`, `gradle-plugin`):
 * explicit API mode, Kotlin stdlib on the classpath and JUnit 5 for tests.
 */
plugins {
    id("kmpres.kotlin-jvm")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

repositories {
    mavenCentral()
}

kotlin {
    explicitApi()
    compilerOptions {
        // Built with the JDK 21 toolchain, but runs in Gradle builds on Java 17 (still allowed by AGP 8):
        // emit Java 17 bytecode and reject JDK 21-only APIs at compile time.
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

java {
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

dependencies {
    "implementation"(kotlin("stdlib"))
    "testImplementation"(kotlin("test-junit5"))
    "testImplementation"(libs.findLibrary("junit-jupiter").get())
    "testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
