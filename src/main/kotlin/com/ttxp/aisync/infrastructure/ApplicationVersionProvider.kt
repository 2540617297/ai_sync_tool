package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ApplicationVersion
import java.util.Properties

/**
 * 从 Gradle 生成的类路径资源读取当前安装包版本。
 *
 * 资源由 `build.gradle.kts` 的 `releaseVersion` 单向生成，因此开发运行、测试和 jpackage 安装版使用
 * 同一个版本来源。读取失败属于构建产物损坏，调用方应显示检测失败而不能假装成旧版本触发更新。
 */
class ApplicationVersionProvider(
    private val resourcePath: String = "/application-version.properties",
) {
    /**
     * 加载并解析当前版本。
     *
     * @return 与本次 Gradle 构建和安装包一致的应用版本。
     * @throws IllegalStateException 资源缺失、`version` 字段缺失或版本格式损坏时抛出。
     */
    fun currentVersion(): ApplicationVersion {
        val properties = Properties()
        val stream = javaClass.getResourceAsStream(resourcePath)
            ?: error("应用版本资源不存在：$resourcePath")
        stream.use(properties::load)
        val rawVersion = properties.getProperty(VERSION_PROPERTY)?.trim().orEmpty()
        check(rawVersion.isNotEmpty()) { "应用版本资源缺少 $VERSION_PROPERTY。" }
        return runCatching { ApplicationVersion.parse(rawVersion) }
            .getOrElse { cause -> throw IllegalStateException("应用版本资源格式损坏：$rawVersion", cause) }
    }

    private companion object {
        /** Gradle 生成资源中的稳定字段名，只保存公开版本号，不包含构建凭据。 */
        const val VERSION_PROPERTY: String = "version"
    }
}
