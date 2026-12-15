plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    `maven-publish`
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.ktor.client.core)
            api(libs.ktor.client.auth)
            api(libs.ktor.client.content.negotiation)
            api(libs.ktor.serialization.kotlinx.json)
            api(libs.ktor.client.logging)
            api(libs.ktor.client.encoding)
        }
        androidMain.dependencies {
            api(libs.ktor.client.cio)
            api(libs.jdcr.log)
        }
        iosMain.dependencies { api(libs.ktor.client.darwin) }
        commonTest.dependencies { implementation(libs.ktor.client.mock) }
    }
}
