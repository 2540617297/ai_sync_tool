package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.SkillDependencySourceKind
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/**
 * Skill 外部文件/目录依赖的统一安全与资源上限策略。
 *
 * 该策略同时由增强识别入口和中央导入入口调用：前者尽早给出可理解的反馈，后者防止 SQLite
 * 元数据被外部修改后绕过校验。它只根据文件系统属性和明确的高风险文件名做保守判断，不读取
 * 文件正文，也不会声称能够自动识别所有密钥；用户仍需对普通配置内容承担最终确认责任。
 */
object SkillExternalDependencyPolicy {
    /** 单个 Skill 的外部文件/目录依赖上限，避免恶意或误操作造成无界 Hash 与复制。 */
    const val MAX_DEPENDENCY_COUNT: Int = 128

    /** 单个外部文件最大 64 MiB；当前功能面向脚本、文档、模板和轻量资源，而非大体积二进制包。 */
    const val MAX_FILE_SIZE_BYTES: Long = 64L * 1024L * 1024L

    /** 单个目录快照最多纳入 2,000 个受管文件，忽略目录和临时文件不计入。 */
    const val MAX_DIRECTORY_FILE_COUNT: Int = 2_000

    /** 单个目录快照的受管文件总量最多 256 MiB，限制扫描、Hash、staging 和同步包体积。 */
    const val MAX_DIRECTORY_TOTAL_BYTES: Long = 256L * 1024L * 1024L

    /**
     * 按已记录的来源形态校验文件或目录快照。
     *
     * 目录递归与 [SafeDirectoryOperations.copyTree]、[FileHasher.hashDirectory] 使用相同忽略规则，
     * 但链接/特殊文件始终拒绝而非跳过。方法不写文件，也不读取文件正文。
     */
    fun validateSource(source: Path, sourceKind: SkillDependencySourceKind, displayPath: String) {
        when (sourceKind) {
            SkillDependencySourceKind.FILE -> validateSourceFile(source, displayPath)
            SkillDependencySourceKind.DIRECTORY -> validateSourceDirectory(source, displayPath)
        }
    }

    /**
     * 校验一个候选来源是大小受限的真实普通文件，并阻断名称已经明确表达凭据语义的文件。
     *
     * `.env.example` / `.env.template` 允许作为无密钥模板；真实 `.env` 变体、私钥、常见云凭据
     * 文件则必须继续使用专用密钥机制，不能通过 Skill vendoring 进入中央 Hash 和项目副本。
     *
     * @param source 已完成项目边界解析的来源路径；不能为链接、目录或特殊文件。
     * @param displayPath 供错误消息展示的项目相对路径，不应包含文件正文。
     * @throws IllegalArgumentException 文件类型、大小或高风险名称不符合策略时抛出。
     */
    fun validateSourceFile(source: Path, displayPath: String) {
        require(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(source)) {
            "Skill 外部依赖必须是普通文件：$displayPath"
        }
        require(Files.size(source) <= MAX_FILE_SIZE_BYTES) {
            "Skill 外部依赖超过单文件 64 MiB 上限：$displayPath"
        }
        require(!hasSensitiveFileName(source.fileName.toString())) {
            "疑似密钥文件不能作为 Skill 外部依赖：$displayPath"
        }
    }

    /**
     * 验证一个可冻结的受限递归目录快照。
     *
     * 空目录不进入现有目录 Hash，无法形成可证明的内容身份，因此拒绝；如需空目录应把它作为
     * Skill 自有结构维护。目录内任何受管文件命中明显密钥名时整条依赖失败，不能安静漏复制。
     */
    private fun validateSourceDirectory(source: Path, displayPath: String) {
        val root = source.toAbsolutePath().normalize()
        val rootAttributes = Files.readAttributes(
            root,
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS,
        )
        require(rootAttributes.isDirectory && !rootAttributes.isOther && !Files.isSymbolicLink(root)) {
            "Skill 外部依赖必须是真实目录：$displayPath"
        }
        require(!ScanIgnoreRules.shouldIgnoreDirectory(root)) {
            "统一忽略目录不能作为 Skill 外部依赖：$displayPath"
        }
        var includedFileCount = 0
        var includedBytes = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(dir) && attrs.isDirectory && !attrs.isOther) {
                    "Skill 外部依赖目录包含链接或特殊目录：${displayChild(root, dir, displayPath)}"
                }
                return if (dir != root && ScanIgnoreRules.shouldIgnoreDirectory(dir)) {
                    FileVisitResult.SKIP_SUBTREE
                } else {
                    FileVisitResult.CONTINUE
                }
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(file) && attrs.isRegularFile && !attrs.isOther) {
                    "Skill 外部依赖目录包含链接或特殊文件：${displayChild(root, file, displayPath)}"
                }
                if (ScanIgnoreRules.shouldIgnoreFile(file)) return FileVisitResult.CONTINUE
                val childDisplay = displayChild(root, file, displayPath)
                validateSourceFile(file, childDisplay)
                includedFileCount += 1
                includedBytes += attrs.size()
                require(includedFileCount <= MAX_DIRECTORY_FILE_COUNT) {
                    "Skill 外部依赖目录超过 $MAX_DIRECTORY_FILE_COUNT 个受管文件：$displayPath"
                }
                require(includedBytes <= MAX_DIRECTORY_TOTAL_BYTES) {
                    "Skill 外部依赖目录超过 256 MiB 总量上限：$displayPath"
                }
                return FileVisitResult.CONTINUE
            }
        })
        require(includedFileCount > 0) { "空目录或仅含忽略项的目录不能作为 Skill 外部依赖：$displayPath" }
    }

    /** 生成不泄露绝对项目根的相对错误路径。 */
    private fun displayChild(root: Path, child: Path, displayRoot: String): String {
        val suffix = root.relativize(child).toString().replace('\\', '/')
        return if (suffix.isBlank()) displayRoot else "$displayRoot/$suffix"
    }

    /** 只匹配高置信度敏感文件名；模糊内容判断留给未来可审计的专用扫描能力。 */
    private fun hasSensitiveFileName(rawName: String): Boolean {
        val name = rawName.lowercase(Locale.ROOT)
        if (name == ".env.example" || name == ".env.template" || name == ".env.sample") return false
        return name == ".env" ||
            name.startsWith(".env.") ||
            name == "id_rsa" ||
            name == "id_ed25519" ||
            name.endsWith(".key") ||
            name.endsWith(".p12") ||
            name.endsWith(".pfx") ||
            name in SENSITIVE_EXACT_NAMES
    }

    /** 常见工具的默认明文凭据文件名；精确匹配避免误伤普通说明或模板文件。 */
    private val SENSITIVE_EXACT_NAMES: Set<String> = setOf(
        "credentials",
        "credentials.json",
        "service-account.json",
        "service_account.json",
        "application-default-credentials.json",
    )
}
