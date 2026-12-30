plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.3.10"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.10"
}

val remote = file("../scripts/probe/ir-remote")
val sharedInfrared by tasks.registering(Sync::class) {
    from(remote.resolve("src")) { include("Remote.kt", "Nec.kt") }
    into(layout.buildDirectory.dir("generated/infrared"))
}

android {
    namespace = "org.deskbaton.irprobe"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.deskbaton.irprobe"
        minSdk = 29
        targetSdk = 35
        versionCode = 8
        versionName = "0.6.1"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.setSrcDirs(listOf("src"))
            res.setSrcDirs(listOf("res", remote.resolve("res")))
            assets.setSrcDirs(listOf(remote.resolve("assets")))
        }
        getByName("test").java.setSrcDirs(listOf("tests"))
    }
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    sourceSets.named("main") { kotlin.srcDir(sharedInfrared) }
}

dependencies {
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.foundation:foundation:1.10.3")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.ui:ui:1.10.3")
    implementation("io.github.kyant0:backdrop:1.0.6")
    testImplementation("junit:junit:4.13.2")
}
