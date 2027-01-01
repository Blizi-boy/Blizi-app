pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Blizi"

include(":app")
include(":core:common")
include(":core:data")
include(":core:ui")
include(":feature:brain")
include(":feature:interface")
include(":feature:logs")
include(":feature:settings")
include(":feature:tools")
include(":feature:voice")
