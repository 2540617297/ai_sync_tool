package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillDependencySourceKind
import com.ttxp.aisync.domain.SkillExternalDependency

/**
 * 扫描缓存中 Skill 外部文件/目录依赖的版本化 JSON 编解码器。
 *
 * 该格式只承载项目相对路径、目标相对路径、角色和 SHA-256，不保存文件正文、绝对路径或密钥值。
 * 中央导入仍会重新验证每个字段和实时文件 Hash，不能把缓存 JSON 当作文件系统安全证明。
 */
class SkillExternalDependencyCodec(
    private val objectMapper: ObjectMapper = ObjectMapper(),
) {
    /** 把稳定排序后的依赖编码为紧凑 JSON，便于存入 `artifact_metadata_cache`。 */
    fun encode(dependencies: List<SkillExternalDependency>): String {
        val root = objectMapper.createObjectNode()
        root.put("schemaVersion", SCHEMA_VERSION)
        val entries = root.putArray("dependencies")
        dependencies.sortedBy { dependency -> dependency.sourceRelativePath.lowercase() }
            .forEach { dependency ->
                entries.addObject().apply {
                    put("sourceRelativePath", dependency.sourceRelativePath)
                    put("sourceKind", dependency.sourceKind.name)
                    put("role", dependency.role.name)
                    put("inclusionMode", dependency.inclusionMode.name)
                    dependency.targetRelativePath?.let { put("targetRelativePath", it) }
                    put("sourceHash", dependency.sourceHash)
                }
            }
        return objectMapper.writeValueAsString(root)
    }

    /**
     * 解码并校验稳定枚举和 SHA-256 形态。
     *
     * 路径边界需要项目根和 Skill 根上下文，因此由应用服务在解析后继续验证；未知 Schema 明确失败，
     * 防止新版本字段被旧应用安静忽略后生成不完整 Skill。
     */
    fun decode(content: String): List<SkillExternalDependency> {
        val root = objectMapper.readTree(content)
        require(root is ObjectNode && root.path("schemaVersion").asInt(-1) == SCHEMA_VERSION) {
            "Skill 外部依赖清单版本不受支持"
        }
        val entries = root.path("dependencies")
        require(entries is ArrayNode) { "Skill 外部依赖清单缺少 dependencies 数组" }
        require(entries.size() <= SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT) {
            "单个 Skill 最多允许 ${SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT} 个外部依赖"
        }
        val sourceIdentities = hashSetOf<String>()
        val targetIdentities = hashSetOf<String>()
        return entries.map { node ->
            val sourceRelativePath = validateRelativePath(
                node.path("sourceRelativePath").asText(),
                "Skill 外部依赖来源",
            )
            val sourceHash = node.path("sourceHash").asText()
            require(sourceHash.matches(SHA_256_PATTERN)) { "Skill 外部依赖 Hash 格式无效" }
            require(sourceIdentities.add(sourceRelativePath.lowercase())) {
                "Skill 外部依赖来源重复：$sourceRelativePath"
            }
            val role = RecognitionPathRole.valueOf(node.path("role").asText())
            require(role !in INVALID_ROLES) { "Skill 外部依赖角色无效：$role" }
            // 单文件版本的 schemaVersion=1 尚未写 sourceKind；缺失时必须兼容为 FILE，不能根据
            // 当前现场自动猜成目录，否则旧 Hash 与序列化事实会被静默改写。
            val sourceKind = node.path("sourceKind")
                .takeUnless { it.isMissingNode || it.isNull }
                ?.asText()
                ?.let(SkillDependencySourceKind::valueOf)
                ?: SkillDependencySourceKind.FILE
            val inclusionMode = SkillDependencyInclusionMode.valueOf(node.path("inclusionMode").asText())
            val rawTarget = node.path("targetRelativePath")
                .takeUnless { it.isMissingNode || it.isNull }
                ?.asText()
            val targetRelativePath = when (inclusionMode) {
                SkillDependencyInclusionMode.REFERENCE_ONLY -> {
                    require(rawTarget == null) { "仅引用依赖不能声明 Skill 内目标路径" }
                    null
                }
                SkillDependencyInclusionMode.VENDOR_INTO_SKILL -> {
                    val target = validateRelativePath(
                        requireNotNull(rawTarget) { "随 Skill 发布的依赖缺少目标路径" },
                        "Skill 外部依赖目标",
                    )
                    val targetIdentity = target.lowercase()
                    require(targetIdentities.none { existing -> pathsOverlap(existing, targetIdentity) }) {
                        "多个 Skill 外部依赖目标重叠：$target"
                    }
                    targetIdentities += targetIdentity
                    target
                }
            }
            SkillExternalDependency(
                sourceRelativePath = sourceRelativePath,
                sourceKind = sourceKind,
                role = role,
                inclusionMode = inclusionMode,
                targetRelativePath = targetRelativePath,
                sourceHash = sourceHash,
            )
        }
    }

    /**
     * 验证缓存协议只接受已经规范化的 `/` 分隔项目相对路径。
     *
     * 编解码器没有项目根可用于解析真实路径，因此这里只做纯文本边界校验；中央导入仍必须再执行
     * normalize、real path 和普通文件校验。拒绝反斜杠可确保同一身份不会出现两种序列化形式。
     */
    private fun validateRelativePath(rawPath: String, label: String): String {
        require(
            rawPath.isNotBlank() &&
                !rawPath.startsWith('/') &&
                !rawPath.contains('\\') &&
                !DRIVE_PREFIX.containsMatchIn(rawPath),
        ) { "$label 必须是规范化的相对路径：$rawPath" }
        require(rawPath.split('/').none { segment -> segment.isBlank() || segment == "." || segment == ".." }) {
            "$label 包含空片段或越界片段：$rawPath"
        }
        return rawPath
    }

    /** 两个根内目标相同或存在祖先/后代关系时会发生文件与目录覆盖，统一视为重叠。 */
    private fun pathsOverlap(left: String, right: String): Boolean =
        left == right || left.startsWith("$right/") || right.startsWith("$left/")

    companion object {
        /** 扫描缓存元数据中保存依赖 JSON 的稳定键。 */
        const val METADATA_KEY = "ai.skillExternalDependencies"

        /** 保存未物化 Skill 根实时 Hash，导入时与最终包 Hash 分开复核。 */
        const val SOURCE_ROOT_HASH_METADATA_KEY = "ai.skillSourceRootHash"

        private const val SCHEMA_VERSION = 1
        private val SHA_256_PATTERN = Regex("[0-9a-f]{64}")
        private val DRIVE_PREFIX = Regex("^[A-Za-z]:")
        private val INVALID_ROLES = setOf(
            RecognitionPathRole.ROOT,
            RecognitionPathRole.ENTRY,
            RecognitionPathRole.LOCAL_STATE,
            RecognitionPathRole.EXCLUDED,
        )
    }
}
