pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
                excludeGroup("com.google.devtools.ksp")
            }
        }
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(url = "https://jitpack.io") {
            content {
                includeGroupByRegex("com\\.github\\..*")
            }
        }
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/") {
            content {
                excludeGroupByRegex("com\\.github\\..*")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("com\\.github\\..*")
            }
        }
    }
}

rootProject.name = "Redpotify"
include(":app")
