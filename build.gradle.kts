buildscript {
    dependencies {
        // AGP 9 has built-in Kotlin; pin the Kotlin Gradle plugin version that is already
        // in the local Gradle cache so the build works offline.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.21")
    }
}

plugins {
    id("com.android.application") version "9.3.1" apply false
}
