package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.RecognitionOwnership
import com.ttxp.aisync.domain.RecognitionPathEntry
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetMember
import com.ttxp.aisync.infrastructure.ScanIgnoreRules
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * 把现有标准扫描结果和通用目录语义合并成增强识别草稿的确定性基础。
 *
 * 本服务只读取路径、文件大小和修改时间，不执行脚本，也不把文件正文保存到数据库。标准
 * Skill/MCP/Rule 的结论优先级最高；Wiki、Prompt、Agent、Runtime 等目录语义只作为待确认建议，
 * 防止目录名称相似时直接形成错误同步资产。与普通项目制品扫描不同，物理树会继续进入项目根内
 * 的嵌套 Git/IDE 工程：公司 AI 资产容器经常用多个独立仓库组织内容，增强识别必须忠实展示用户
 * 登记根下的原始层级。普通扫描的项目边界仍由 [ProjectDiscoveryService] 独立保持。
 */
class RecognitionCandidateService(
    private val maxTreeDepth: Int = DEFAULT_MAX_TREE_DEPTH,
    private val maxTreeEntries: Int = DEFAULT_MAX_TREE_ENTRIES,
) {
    init {
        require(maxTreeDepth >= 1) { "识别目录树最大深度必须大于 0" }
        require(maxTreeEntries in 1..100_000) { "识别目录树条目上限必须在 1 到 100000 之间" }
    }

    /** 确定性识别结果，同时包含可持久化资产和当前物理目录树。 */
    data class Result(
        val projectFingerprint: String,
        val assets: List<RecognizedAsset>,
        val pathEntries: List<RecognitionPathEntry>,
        val truncated: Boolean,
    )

    /**
     * 扫描项目物理树并合并标准制品。
     *
     * @param projectRoot 已登记项目的真实根目录，必须存在且不可为符号链接。
     * @param standardScan 现有 Skill/MCP/Rule 扫描结果，根路径必须与 [projectRoot] 相同。
     * @return 有界树、确定性候选及基于路径/大小/修改时间的项目指纹。
     */
    fun analyze(projectRoot: Path, standardScan: ProjectScanResult): Result {
        val normalizedRoot = projectRoot.toAbsolutePath().normalize()
        require(Files.isDirectory(normalizedRoot) && !Files.isSymbolicLink(normalizedRoot)) {
            "AI 识别路径不是可读取的普通目录：$normalizedRoot"
        }
        require(standardScan.projectRoot.toAbsolutePath().normalize() == normalizedRoot) {
            "标准扫描结果不属于当前项目根目录"
        }

        val assetsByRoot = linkedMapOf<String, RecognizedAsset>()
        standardScan.artifacts.forEach { artifact ->
            val relativePath = safeRelativePath(normalizedRoot, artifact.path) ?: return@forEach
            val rootPath = relativePath.ifBlank { "." }
            val kind = when (artifact.type) {
                ArtifactType.SKILL -> RecognizedAssetKind.SKILL
                ArtifactType.MCP -> RecognizedAssetKind.MCP_CONFIG
                ArtifactType.RULE -> RecognizedAssetKind.RULE
            }
            val key = "${kind.name}:$rootPath"
            val existing = assetsByRoot[key]
            val supportedTools = existing?.supportedTools.orEmpty() + artifact.tool
            assetsByRoot[key] = (existing ?: RecognizedAsset(
                id = UUID.randomUUID().toString(),
                name = artifact.name,
                kind = kind,
                rootRelativePath = rootPath,
                members = listOf(
                    RecognizedAssetMember(
                        relativePath = rootPath,
                        role = RecognitionPathRole.ROOT,
                        ownership = RecognitionOwnership.PRIMARY,
                        entryPoint = true,
                    ),
                ),
                source = RecognitionSource.DETERMINISTIC_SCANNER,
                confidence = 1.0,
                evidence = listOf(rootPath, artifact.recognitionReason),
            )).copy(supportedTools = supportedTools)
        }

        val rawEntries = mutableListOf<RawPathEntry>()
        val fingerprintRecords = mutableListOf<String>()
        var truncated = false
        Files.walkFileTree(normalizedRoot, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir != normalizedRoot &&
                    (Files.isSymbolicLink(dir) || ScanIgnoreRules.shouldIgnoreDirectory(dir))
                ) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                val relative = if (dir == normalizedRoot) "." else safeRelativePath(normalizedRoot, dir) ?: return FileVisitResult.SKIP_SUBTREE
                val depth = if (relative == ".") 0 else relative.count { it == '/' } + 1
                if (depth > maxTreeDepth) return FileVisitResult.SKIP_SUBTREE
                if (rawEntries.size >= maxTreeEntries) {
                    truncated = true
                    return FileVisitResult.TERMINATE
                }
                rawEntries += RawPathEntry(relative, directory = true, depth = depth)
                fingerprintRecords += fingerprintRecord(relative, attrs)
                if (relative != ".") addHeuristicCandidate(relative, directory = true, assetsByRoot = assetsByRoot)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (Files.isSymbolicLink(file) || !attrs.isRegularFile || ScanIgnoreRules.shouldIgnoreFile(file)) {
                    return FileVisitResult.CONTINUE
                }
                if (rawEntries.size >= maxTreeEntries) {
                    truncated = true
                    return FileVisitResult.TERMINATE
                }
                val relative = safeRelativePath(normalizedRoot, file) ?: return FileVisitResult.CONTINUE
                val depth = relative.count { it == '/' } + 1
                rawEntries += RawPathEntry(relative, directory = false, depth = depth)
                fingerprintRecords += fingerprintRecord(relative, attrs)
                addHeuristicCandidate(relative, directory = false, assetsByRoot = assetsByRoot)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                // 不把操作系统错误正文写入识别草稿；无法读取的路径会在标准扫描问题中单独展示。
                return FileVisitResult.CONTINUE
            }
        })

        val assets = normalizeSkillPackages(assetsByRoot.values.toList(), rawEntries).sortedWith(
            compareBy<RecognizedAsset>({ it.rootRelativePath.orEmpty().lowercase(Locale.ROOT) }, { it.kind.ordinal }),
        )
        val pathEntries = rawEntries.map { entry ->
            val matching = assets.filter { asset -> asset.members.any { it.relativePath == entry.relativePath } }
            RecognitionPathEntry(
                relativePath = entry.relativePath,
                directory = entry.directory,
                depth = entry.depth,
                assetIds = matching.mapTo(linkedSetOf(), RecognizedAsset::id),
                suggestedKind = matching.maxByOrNull { it.confidence }?.kind,
            )
        }
        val digest = MessageDigest.getInstance("SHA-256")
        fingerprintRecords.sorted().forEach { record -> digest.update(record.toByteArray(StandardCharsets.UTF_8)) }
        return Result(
            projectFingerprint = digest.digest().joinToString("") { "%02x".format(it) },
            assets = assets,
            pathEntries = pathEntries,
            truncated = truncated,
        )
    }

    /**
     * 根据目录或文件名创建保守的非标准资产候选。
     *
     * 目录语义不会覆盖标准扫描器结论；同一“类型 + 根路径”只创建一项。普通文件不会仅凭
     * `runtime-state.json`、`.env` 等文件名独立成组：它们位于 Skill/工具包目录内时自然跟随
     * 所属资产，位于资产外时只保留为物理目录树条目。
     */
    private fun addHeuristicCandidate(
        relativePath: String,
        directory: Boolean,
        assetsByRoot: MutableMap<String, RecognizedAsset>,
    ) {
        val segments = relativePath.split('/')
        val name = segments.last().lowercase(Locale.ROOT)
        val extension = name.substringAfterLast('.', "")
        val kindAndConfidence = when {
            // SKILL.md 是 Agent Skills 规范的确定入口；即使公司工程把 Skill 放在任意目录，也应优先于目录名推测。
            !directory && name == SKILL_DESCRIPTOR_FILE_NAME.lowercase(Locale.ROOT) -> RecognizedAssetKind.SKILL to 0.99
            directory && name in KNOWLEDGE_DIRECTORY_NAMES -> RecognizedAssetKind.KNOWLEDGE to 0.78
            directory && name in PROMPT_DIRECTORY_NAMES -> RecognizedAssetKind.PROMPT to 0.76
            directory && name in AGENT_DIRECTORY_NAMES && !relativePath.startsWith(".agents/") ->
                RecognizedAssetKind.AGENT to 0.72
            directory && name in TOOL_BUNDLE_DIRECTORY_NAMES -> RecognizedAssetKind.TOOL_BUNDLE to 0.66
            directory && (name == "mcp" || name.endsWith("-mcp") || name.endsWith("_mcp")) ->
                RecognizedAssetKind.MCP_RUNTIME to 0.70
            !directory && name in PLUGIN_MANIFEST_NAMES -> RecognizedAssetKind.TOOL_BUNDLE to 0.84
            !directory && extension in PROMPT_EXTENSIONS && segments.any { it.lowercase(Locale.ROOT) in PROMPT_DIRECTORY_NAMES } ->
                RecognizedAssetKind.PROMPT to 0.70
            else -> null
        } ?: return

        val (kind, confidence) = kindAndConfidence
        val candidateRoot = when {
            kind == RecognizedAssetKind.SKILL -> relativePath.substringBeforeLast('/', missingDelimiterValue = ".")
            !directory && relativePath.contains('/') -> relativePath.substringBeforeLast('/')
            else -> relativePath
        }.ifBlank { "." }
        val key = "${kind.name}:$candidateRoot"
        if (assetsByRoot.containsKey(key)) return
        val displayName = candidateRoot.substringAfterLast('/').ifBlank { kind.displayName }
        val members = if (kind == RecognizedAssetKind.SKILL) {
            listOf(
                RecognizedAssetMember(candidateRoot, RecognitionPathRole.ROOT, entryPoint = false),
                RecognizedAssetMember(relativePath, RecognitionPathRole.ENTRY, entryPoint = true),
            ).distinctBy(RecognizedAssetMember::relativePath)
        } else {
            listOf(
                RecognizedAssetMember(
                    relativePath = candidateRoot,
                    role = RecognitionPathRole.ROOT,
                    entryPoint = !directory,
                ),
            )
        }
        assetsByRoot[key] = RecognizedAsset(
            id = UUID.randomUUID().toString(),
            name = displayName,
            kind = kind,
            rootRelativePath = candidateRoot,
            members = members,
            source = if (!directory && (name in PLUGIN_MANIFEST_NAMES || name == SKILL_DESCRIPTOR_FILE_NAME.lowercase(Locale.ROOT))) {
                RecognitionSource.MANIFEST
            } else {
                RecognitionSource.DIRECTORY_HEURISTIC
            },
            confidence = confidence,
            evidence = listOf(relativePath),
            warnings = listOf("该类型来自目录或文件名语义，必须由用户确认后才能成为正式项目资产。"),
        )
    }

    /**
     * 将 Skill 规范目录收拢为一个逻辑资产，并消除 `agents/openai.yaml` 等辅助目录的伪 AGENT。
     *
     * Agent Skills 中的 `agents/` 是产品展示元数据，`scripts/`、`references/`、`assets/`、`evals/`
     * 也是 Skill 包组成部分。只有这些目录处于 Skill 根的直属层级时才收拢，避免影响项目其它位置
     * 真正独立的 Agent 或工具包。包括 `runtime-state.json` 在内的普通文件不再拥有特殊资产语义，
     * 位于这些目录中时按所在目录角色成为 Skill 成员，并参与 Skill 的正常 Hash 与发布。
     */
    private fun normalizeSkillPackages(
        assets: List<RecognizedAsset>,
        rawEntries: List<RawPathEntry>,
    ): List<RecognizedAsset> {
        val skillRoots = assets.filter { it.kind == RecognizedAssetKind.SKILL }
            .mapNotNull(RecognizedAsset::rootRelativePath)
            .toSet()
        if (skillRoots.isEmpty()) return assets

        val filtered = assets.filterNot { candidate ->
            candidate.kind != RecognizedAssetKind.SKILL &&
                candidate.rootRelativePath?.let { path -> isSkillOwnedAuxiliaryRoot(path, skillRoots) } == true
        }
        return filtered.map { asset ->
            val root = asset.rootRelativePath
            if (asset.kind != RecognizedAssetKind.SKILL || root == null) return@map asset
            val enrichedMembers = buildList {
                addAll(asset.members)
                rawEntries.forEach { entry ->
                    val role = skillMemberRole(root, entry.relativePath) ?: return@forEach
                    add(
                        RecognizedAssetMember(
                            relativePath = entry.relativePath,
                            role = role,
                            ownership = RecognitionOwnership.PRIMARY,
                            entryPoint = entry.relativePath.equals(skillChildPath(root, SKILL_DESCRIPTOR_FILE_NAME), ignoreCase = true),
                        ),
                    )
                }
            }.distinctBy(RecognizedAssetMember::relativePath)
            asset.copy(members = enrichedMembers)
        }
    }

    /** 判断候选是否正好位于任一 Skill 根下的规范辅助目录。 */
    private fun isSkillOwnedAuxiliaryRoot(path: String, skillRoots: Set<String>): Boolean = skillRoots.any { root ->
        val prefix = if (root == ".") "" else "$root/"
        val relative = path.removePrefix(prefix)
        path.startsWith(prefix) && '/' !in relative && relative.lowercase(Locale.ROOT) in SKILL_PACKAGE_DIRECTORY_NAMES
    }

    /** 返回 Skill 包内路径角色；非 Skill 自身或规范辅助目录返回 `null`。 */
    private fun skillMemberRole(skillRoot: String, path: String): RecognitionPathRole? {
        if (path == skillRoot) return RecognitionPathRole.ROOT
        if (path.equals(skillChildPath(skillRoot, SKILL_DESCRIPTOR_FILE_NAME), ignoreCase = true)) return RecognitionPathRole.ENTRY
        val prefix = if (skillRoot == ".") "" else "$skillRoot/"
        if (!path.startsWith(prefix)) return null
        return when (path.removePrefix(prefix).substringBefore('/').lowercase(Locale.ROOT)) {
            "agents" -> RecognitionPathRole.CONFIG
            "scripts" -> RecognitionPathRole.SCRIPT
            "references" -> RecognitionPathRole.REFERENCE
            "assets" -> RecognitionPathRole.CONTENT
            "evals" -> RecognitionPathRole.FIXTURE
            else -> null
        }
    }

    /** 在 `.` 根和普通相对目录之间统一拼接子路径，避免生成 `./SKILL.md` 这种索引中不存在的路径。 */
    private fun skillChildPath(skillRoot: String, child: String): String = if (skillRoot == ".") child else "$skillRoot/$child"

    /** 返回项目根内的规范化相对路径；越界、绝对化失败或根自身返回受控值。 */
    private fun safeRelativePath(root: Path, path: Path): String? {
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.startsWith(root)) return null
        return root.relativize(normalized).joinToString("/") { it.toString() }
    }

    /**
     * 把路径、类型、大小和修改时间写入项目指纹。
     *
     * 指纹用于判断 AI 分析期间现场是否变化，不作为文件正文 Hash 或写入授权证明。
     */
    private fun fingerprintRecord(relativePath: String, attrs: BasicFileAttributes): String =
        "$relativePath\u0000${attrs.isDirectory}\u0000${attrs.size()}\u0000${attrs.lastModifiedTime().toMillis()}\n"

    private data class RawPathEntry(val relativePath: String, val directory: Boolean, val depth: Int)

    private companion object {
        const val DEFAULT_MAX_TREE_DEPTH = 12
        const val DEFAULT_MAX_TREE_ENTRIES = 20_000
        const val SKILL_DESCRIPTOR_FILE_NAME = "SKILL.md"

        val KNOWLEDGE_DIRECTORY_NAMES = setOf("knowledge", "knowledge-base", "wiki", "docs", "documentation")
        val PROMPT_DIRECTORY_NAMES = setOf("prompt", "prompts", "templates")
        val AGENT_DIRECTORY_NAMES = setOf("agent", "agents", "subagents")
        val TOOL_BUNDLE_DIRECTORY_NAMES = setOf("cli", "scripts", "protocol", "protocols", "hooks", "tools")
        val PLUGIN_MANIFEST_NAMES = setOf("plugin.json", "marketplace.json")
        val PROMPT_EXTENSIONS = setOf("md", "txt", "prompt")
        val SKILL_PACKAGE_DIRECTORY_NAMES = setOf("agents", "scripts", "references", "assets", "evals")
    }
}
