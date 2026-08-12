package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import java.nio.file.Path

/**
 * 解析 Agent Skills 标准中 `SKILL.md` 文件头部的 YAML frontmatter 元数据块。
 *
 * frontmatter 是一段用两行 `---` 包裹、位于文件最开头的简化 YAML 片段，常见于 Skill 描述文件，
 * 例如：
 * ```
 * ---
 * name: java-review
 * description: 用于审查 Java 代码风格
 * ---
 * # 正文内容...
 * ```
 * 本解析器只支持 `key: value` 这种最简单的键值写法（不支持嵌套结构、列表等复杂 YAML 语法），
 * 因为目前只需要提取少量元数据字段用于展示，没有必要引入完整的 YAML 解析依赖。
 */
object SkillFrontmatterParser {
    /**
     * 解析 `SKILL.md` 文件的 frontmatter，返回键值对映射。
     *
     * @param skillFile 待解析的 `SKILL.md` 文件路径，必须存在且可读。
     * @return frontmatter 中声明的键值对；如果文件第一行不是 `---`（即没有 frontmatter），
     * 返回空 Map，不视为错误——因为 frontmatter 本身是可选的。
     * @throws IllegalArgumentException 当文件以 `---` 开头但找不到与之配对的结束 `---` 时抛出，
     * 说明 frontmatter 格式不完整。
     */
    fun parse(skillFile: Path): Map<String, String> {
        val lines = Files.readAllLines(skillFile)
        // frontmatter 必须以独占一行的 "---" 开头；不满足则认为该文件没有 frontmatter，直接返回空结果。
        if (lines.firstOrNull()?.trim() != "---") return emptyMap()

        // 从第 1 行（跳过开头的 "---"）开始向后找下一个独占一行的 "---"，作为 frontmatter 的结束边界。
        val closingIndex = lines.indexOfFirstFrom(startIndex = 1) { line -> line.trim() == "---" }
        require(closingIndex >= 0) { "SKILL.md frontmatter 缺少结束分隔符 ---" }

        return lines
            .subList(1, closingIndex)
            .mapNotNull { line ->
                // 只处理形如 "key: value" 的行；冒号在首位（separator <= 0）说明没有合法的 key，跳过该行。
                val separator = line.indexOf(':')
                if (separator <= 0) return@mapNotNull null
                val key = line.substring(0, separator).trim()
                // 去除值两侧的引号，兼容 YAML 中常见的 "value" 或 'value' 写法。
                val value = line.substring(separator + 1).trim().trim('"', '\'')
                key.takeIf { it.isNotEmpty() }?.let { it to value }
            }
            .toMap()
    }

    /**
     * 从指定下标开始向后查找第一个满足条件的元素下标；用于在不新建子列表的前提下
     * 从中间某个位置开始搜索，比 `drop(startIndex).indexOfFirst { }` 再加偏移量更直观。
     *
     * @return 命中时返回其在原列表中的下标；未找到返回 -1（与标准库 `indexOfFirst` 语义一致）。
     */
    private inline fun List<String>.indexOfFirstFrom(
        startIndex: Int,
        predicate: (String) -> Boolean,
    ): Int {
        for (index in startIndex until size) {
            if (predicate(this[index])) return index
        }
        return -1
    }
}
