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

rootProject.name = "DroiDive"

include(
    ":app",
    ":core:domain",
    ":core:protocol",
    ":core:testing",
    ":core:security",
    ":core:storage",
    ":runtime:audio",
    ":runtime:openai",
    ":runtime:perception",
    ":runtime:execution",
    ":runtime:memory",
    ":runtime:session",
    ":feature:setup",
    ":feature:conversation",
    ":feature:history",
    ":feature:memory",
    ":testapps:messenger",
    ":testapps:organizer",
    ":testapps:catalog",
    ":testapps:acceptance",
)
