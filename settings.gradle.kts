pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google") {
            name = "AliyunGoogle"
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google") {
            name = "AliyunGoogle"
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupAndSubgroups("com.github.ljwx") } }
    }
}

rootProject.name = "JdcrHttp"
include(":app", ":jdcrhttp-core", ":jdcrtransfer", ":jdcrhttp", ":jdcrwebsocket")
