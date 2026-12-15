plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    `maven-publish`
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":jdcrtransfer"))
            implementation(libs.atomicfu)
        }
        commonTest.dependencies { implementation(libs.ktor.client.mock) }
    }
}
