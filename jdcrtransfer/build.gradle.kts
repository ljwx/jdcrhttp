plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    `maven-publish`
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":jdcrhttp-core"))
            implementation(libs.okio)
            implementation(libs.atomicfu)
        }
        commonTest.dependencies { implementation(libs.ktor.client.mock) }
    }
}
