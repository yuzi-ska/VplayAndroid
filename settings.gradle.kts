/*
 * 创建时间：2026-06-20 12:00:00
 *
 * Gradle 设置文件：插件管理、依赖仓库配置、模块包含。
 */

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

rootProject.name = "Vplay-android"
include(":app")
