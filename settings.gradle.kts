buildscript {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://oss.sonatype.org/content/repositories/snapshots/")
        maven("https://packages.confluent.io/maven/")
    }

    pluginManagement {
        repositories {
            maven("https://oss.sonatype.org/content/repositories/snapshots/")
            gradlePluginPortal()
        }
        plugins {
            id("java")
            id("org.jetbrains.kotlin.jvm") version "2.1.0"
            id("org.jetbrains.intellij.platform") version "2.20.1"
            id("org.jetbrains.intellij.platform.settings") version "2.20.1"
        }
    }
}
// plugin 2.14+ compiles with the platform's JDK (21 for 261); lets Gradle download it if none is installed
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
