rootProject.name = "vidayapi"

// Fallback для резолвинга плагинов: plugins.gradle.org проксирует Maven Central,
// но НЕ знает про aliyun. Явно добавляем aliyun в pluginManagement, чтобы 429
// от repo.maven.apache.org не убивал buildscript classpath.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}

include("domain")
include("application")
include("infrastructure")
include("presentation")
include("benchmark")
include("loadtest")
