import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val libraryGroup = providers.gradleProperty("group").getOrElse("com.github.ljwx.jdcrhttp")
val libraryVersion = providers.gradleProperty("version").getOrElse("1.0.0-SNAPSHOT")
val junit = libs.junit
val testCoroutines = libs.coroutines.test
subprojects {
    pluginManager.withPlugin("com.android.kotlin.multiplatform.library") {
        group = libraryGroup
        version = libraryVersion
        extensions.configure<KotlinMultiplatformExtension> {
            jvmToolchain(17)
            compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
            iosArm64()
            iosSimulatorArm64()
            targets.withType<KotlinMultiplatformAndroidLibraryTarget>().configureEach {
                namespace = "com.jdcr." + project.name.replace("-", ".") + ".sdk"
                compileSdk { version = release(37) { minorApiLevel = 1 } }
                minSdk = 24
                compilerOptions { jvmTarget = JvmTarget.JVM_11 }
                withHostTest {}
            }
            sourceSets.getByName("commonTest").dependencies {
                implementation(kotlin("test"))
                implementation(testCoroutines)
            }
            sourceSets.getByName("androidHostTest").apply {
                kotlin.srcDir("src/test/java")
                dependencies { implementation(junit) }
            }
        }
    }
    pluginManager.withPlugin("maven-publish") {
        extensions.configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach {
                if (name == "iosArm64" || name == "iosSimulatorArm64") {
                    // JitPack strips the metadata classifier from Gradle module URLs.
                    // Keep the original artifact and publish the same bytes at that URL.
                    val metadata = "${name}MetadataElements"
                    artifact(providers.provider { tasks.getByName(metadata).outputs.files.singleFile }) {
                        extension = "jar"
                        builtBy(providers.provider { tasks.getByName(metadata) })
                    }
                    pom.packaging = "klib"
                }
            }
        }
    }
}
