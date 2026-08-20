package com.ttxp.aisync.infrastructure

import java.nio.file.Path

/**
 * 统一解析 Skill 的逻辑名称，避免项目发现、用户发现和中央导入分别使用不同身份。
 *
 * Cursor、Claude Code 与 Codex 都能读取 `SKILL.md` frontmatter 中的 `name`。其中 Cursor 对名称和
 * 安装目录最严格，Agent Skills 公共约定也把 `name` 作为跨工具标识；因此中央库优先使用该字段作为
 * 展示、归并和后续同步目标名称。Claude Code 允许省略 `name`，所以缺失或空白时仍保留目录名回退，
 * 但只要作者显式声明了非空 `name`，就必须满足三端都能安全表达的公共子集，不能静默清洗为另一个
 * 身份，否则两个原本不同的 Skill 可能被错误合并。
 *
 * 本策略只读取和校验元数据，不修改 `SKILL.md` 或来源目录。调用方仍负责目录边界、链接、Hash、
 * Revision 和原子写安全。
 */
object SkillNamePolicy {
    /** Agent Skills 公共名称上限；按 Unicode 字符计数，但合法集合本身只允许 ASCII。 */
    private const val MAX_NAME_LENGTH: Int = 64

    /**
     * 公共安全子集：小写 ASCII 字母或数字组成的段，以单个短横线分隔。
     *
     * 分段写法同时排除首尾短横线和连续短横线，比导入后再清洗更能保持作者声明的稳定身份。
     */
    private val PORTABLE_NAME_PATTERN = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")

    /**
     * 从一个已经验证存在的 Skill 目录读取逻辑名称。
     *
     * @param skillDirectory 直接包含普通 `SKILL.md` 的 Skill 根；不可为空。
     * @param fallbackName frontmatter 未声明有效非空值时使用的来源目录或安装名；不可为空白。
     * @return frontmatter 中合法的 `name`，缺失或空白时返回去除首尾空白的 [fallbackName]。
     * @throws IllegalArgumentException `SKILL.md` frontmatter 不完整、显式名称超长或不符合公共格式时抛出。
     * @throws java.io.IOException 描述文件无法读取时抛出。
     * 方法没有写盘副作用，也不缓存结果；导入流程应在提交前继续使用目录 Hash 防止并发变化。
     */
    fun resolve(skillDirectory: Path, fallbackName: String): String = resolve(
        metadata = SkillFrontmatterParser.parse(skillDirectory.resolve(SKILL_DESCRIPTOR_FILE_NAME)),
        fallbackName = fallbackName,
    )

    /**
     * 从调用方已经解析的 frontmatter 解析逻辑名称，供只读发现流程复用而不重复读取文件。
     *
     * @param metadata `SKILL.md` frontmatter；键名按 YAML/Agent Skills 约定区分大小写。
     * @param fallbackName `name` 缺失或空白时使用的物理目录名；不可为空白。
     * @return 可用于中央展示和规范化归并的原始逻辑名称，不执行大小写转换或 slug 清洗。
     * @throws IllegalArgumentException 回退名称为空，或显式 `name` 不能被三端公共格式表达时抛出。
     */
    fun resolve(metadata: Map<String, String>, fallbackName: String): String {
        val fallback = fallbackName.trim()
        require(fallback.isNotEmpty()) { "Skill 回退名称不能为空。" }

        val declaredName = metadata[NAME_FIELD]?.trim().orEmpty()
        if (declaredName.isEmpty()) return fallback

        require(declaredName.length <= MAX_NAME_LENGTH) {
            "SKILL.md name 最多 $MAX_NAME_LENGTH 个字符：$declaredName"
        }
        require(PORTABLE_NAME_PATTERN.matches(declaredName)) {
            "SKILL.md name 只能包含小写字母、数字和分隔单词的单个短横线，且不能以短横线开头或结尾：$declaredName"
        }
        return declaredName
    }

    private const val NAME_FIELD: String = "name"
    private const val SKILL_DESCRIPTOR_FILE_NAME: String = "SKILL.md"
}
