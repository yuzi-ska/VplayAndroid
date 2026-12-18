/*
 * 创建时间：2026-06-20 12:00:00
 *
 * 根级构建文件：仅声明插件版本，不应用插件；不声明应用依赖。
 * 所有版本统一收敛到 gradle/libs.versions.toml。
 */

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
