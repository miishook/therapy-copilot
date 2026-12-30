pluginManagement {
    repositories {
        google()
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

rootProject.name = "therapy-copilot"

include(":hint-core")
include(":gigachat")
include(":speech")
include(":salute")
include(":audio-out")
include(":app")
