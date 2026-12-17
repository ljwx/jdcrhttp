plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    `maven-publish`
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":jdcrhttp-core"))
            api(libs.ktor.client.websockets)
            implementation(libs.atomicfu)
        }
        commonTest.dependencies { implementation(libs.ktor.client.mock) }
        named("androidHostTest") {
            dependencies { implementation("com.squareup.okhttp3:mockwebserver:4.12.0") }
        }
    }
}
