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

rootProject.name = "SatelliteAndroid"

include(":app")
include(":core:common")
include(":core:model")
include(":core:datastore")
include(":core:tls")
include(":core:mqtt")
include(":core:telemetry")
include(":core:calllog")
include(":core:findphone")
include(":core:deviceadmin")
include(":core:discovery")
include(":core:reporter")
include(":core:update")
include(":core:designsystem")
include(":core:testing")
include(":feature:dashboard")
include(":feature:entities")
include(":feature:settings")
