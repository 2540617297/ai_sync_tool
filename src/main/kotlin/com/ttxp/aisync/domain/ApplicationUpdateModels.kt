package com.ttxp.aisync.domain

/**
 * 可比较的应用语义版本。
 *
 * GitHub 标签允许使用 `v` 或 `V` 前缀，安装包版本则不带前缀；解析时统一收敛为
 * `major.minor.patch[-prerelease]`。当前发布只使用三段数字，但保留标准预发布比较，避免将未来的
 * `1.0.0-beta.2` 错判为比正式 `1.0.0` 更新。该类型不访问网络或文件，可在应用层和测试中复用。
 *
 * @property major 主版本号，必须为非负整数。
 * @property minor 次版本号，必须为非负整数。
 * @property patch 修订版本号，必须为非负整数。
 * @property prerelease 可空预发布标识；空值代表正式版本，优先级高于相同数字版本的预发布版本。
 */
data class ApplicationVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: String? = null,
) : Comparable<ApplicationVersion> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) { "应用版本号不能为负数。" }
        require(prerelease == null || PRERELEASE_PATTERN.matches(prerelease)) {
            "应用预发布版本格式不合法：$prerelease"
        }
    }

    /**
     * 按 SemVer 核心规则比较版本；构建元数据不参与优先级，正式版高于相同数字的预发布版本。
     *
     * @param other 需要比较的另一个非空版本。
     * @return 负数表示当前版本更旧，0 表示优先级一致，正数表示当前版本更新。
     */
    override fun compareTo(other: ApplicationVersion): Int {
        compareValues(major, other.major).takeIf { it != 0 }?.let { return it }
        compareValues(minor, other.minor).takeIf { it != 0 }?.let { return it }
        compareValues(patch, other.patch).takeIf { it != 0 }?.let { return it }
        val left = prerelease
        val right = other.prerelease
        if (left == null && right == null) return 0
        if (left == null) return 1
        if (right == null) return -1
        return comparePrerelease(left, right)
    }

    /** 返回不含 Git 标签前缀的规范版本文本，供设置页和请求头展示。 */
    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        prerelease?.let { append('-').append(it) }
    }

    companion object {
        private val VERSION_PATTERN = Regex(
            "^[vV]?(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)" +
                "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z.-]+)?$",
        )
        private val PRERELEASE_PATTERN = Regex("[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*")

        /**
         * 解析安装包版本或 GitHub 标签。
         *
         * @param raw 形如 `1.0.0`、`v1.0.1` 或 `1.1.0-beta.1` 的非空文本。
         * @return 规范化版本对象。
         * @throws IllegalArgumentException 文本不是受支持的三段语义版本或数字溢出时抛出。
         */
        fun parse(raw: String): ApplicationVersion {
            val trimmed = raw.trim()
            val match = VERSION_PATTERN.matchEntire(trimmed)
                ?: throw IllegalArgumentException("不支持的应用版本格式：$raw")
            return runCatching {
                ApplicationVersion(
                    major = match.groupValues[1].toInt(),
                    minor = match.groupValues[2].toInt(),
                    patch = match.groupValues[3].toInt(),
                    prerelease = match.groupValues[4].ifBlank { null },
                )
            }.getOrElse { cause ->
                throw IllegalArgumentException("应用版本数字超出支持范围：$raw", cause)
            }
        }

        /** 逐段比较预发布标识；纯数字段低于非数字段，缺少后续段的一方优先级更低。 */
        private fun comparePrerelease(left: String, right: String): Int {
            val leftParts = left.split('.')
            val rightParts = right.split('.')
            val commonSize = minOf(leftParts.size, rightParts.size)
            repeat(commonSize) { index ->
                val leftPart = leftParts[index]
                val rightPart = rightParts[index]
                val leftNumber = leftPart.toIntOrNull()
                val rightNumber = rightPart.toIntOrNull()
                val comparison = when {
                    leftNumber != null && rightNumber != null -> compareValues(leftNumber, rightNumber)
                    leftNumber != null -> -1
                    rightNumber != null -> 1
                    else -> leftPart.compareTo(rightPart)
                }
                if (comparison != 0) return comparison
            }
            return compareValues(leftParts.size, rightParts.size)
        }
    }
}

/**
 * GitHub Release 中可供用户下载的 Windows 安装包摘要。
 *
 * @property name Release 附件名称，当前只选择 `.msi`。
 * @property downloadUrl GitHub 返回的 HTTPS 下载地址。
 * @property sha256 可空 SHA-256 小写十六进制；旧 Release 未提供 digest 时保持为空，不猜测内容。
 * @property sizeBytes 附件字节数；未知时为 0，仅用于展示，不作为下载安全证据。
 */
data class ApplicationInstallerAsset(
    val name: String,
    val downloadUrl: String,
    val sha256: String?,
    val sizeBytes: Long,
)

/**
 * 已发布的应用版本摘要，只包含更新 UI 所需的公开字段，不保存 GitHub 用户或提交详情。
 *
 * @property version 从 Git 标签解析出的可比较版本。
 * @property tagName GitHub 原始标签，用于排障和发布页展示。
 * @property title Release 标题；为空时由客户端回退为标签。
 * @property notes Release 正文，已在基础设施层限制长度。
 * @property releasePageUrl 用户可显式打开的 GitHub Release HTTPS 页面。
 * @property installer 可空 MSI；Release 没有 MSI 时仍可展示日志和发布页，但不能声称可直接下载。
 */
data class ApplicationRelease(
    val version: ApplicationVersion,
    val tagName: String,
    val title: String,
    val notes: String,
    val releasePageUrl: String,
    val installer: ApplicationInstallerAsset?,
)

/** 更新检测的封闭结果；网络失败作为可展示状态返回，不阻断应用启动或其它页面。 */
sealed interface ApplicationUpdateCheckResult {
    val currentVersion: ApplicationVersion

    /** GitHub 最新正式版高于当前安装版。 */
    data class UpdateAvailable(
        override val currentVersion: ApplicationVersion,
        val release: ApplicationRelease,
    ) : ApplicationUpdateCheckResult

    /** 当前安装版等于或高于 GitHub 最新正式版，开发构建高于线上时也归入此状态。 */
    data class UpToDate(
        override val currentVersion: ApplicationVersion,
        val latestRelease: ApplicationRelease,
    ) : ApplicationUpdateCheckResult

    /** 无法取得或验证远端元数据；只保存适合 UI 的受限错误，不保存响应正文。 */
    data class Failed(
        override val currentVersion: ApplicationVersion,
        val message: String,
    ) : ApplicationUpdateCheckResult
}
