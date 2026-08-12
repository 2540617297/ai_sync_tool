package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path

/**
 * 适配器层的核心接口：把某一 AI 工具（Codex / Cursor / Claude Code 等）特有的目录与文件命名约定，
 * 翻译成领域层通用的 [ArtifactCandidate]。
 *
 * 在整体分层架构中，适配器位于 `domain` 之下、`infrastructure` 之上，属于“适配器层”：
 * - 上层的项目扫描服务（`application` 层）按文件逐个调用 [recognize]，不需要关心每个工具具体的
 *   目录结构差异；
 * - 每个工具对应一个实现类（见 [com.ttxp.aisync.adapter] 包下的 `CodexDiscoveryAdapter`、
 *   `CursorDiscoveryAdapter`、`ClaudeDiscoveryAdapter`），只负责“认路径”，不解析制品内容、
 *   不做 Hash 计算、也不执行任何文件写入。
 * - 识别结果统一由基础设施层（[com.ttxp.aisync.infrastructure.FileHasher] 等）计算内容 Hash，
 *   保持“认路径”和“算内容”两个关注点分离，便于单独测试和替换。
 *
 * 新增一种 AI 工具时，只需要新增一个实现类并在依赖注入处注册，不需要修改扫描服务本身。
 */
interface ToolDiscoveryAdapter {
    /** 当前适配器归属的工具类型，用于给识别出的候选项打标签，以及在 UI 中按工具分组展示。 */
    val toolType: ToolType

    /**
     * 判断单个普通文件是否符合本工具的制品目录约定，命中则返回候选项。
     *
     * 调用方（扫描服务）已经保证 [file] 是位于 [projectRoot] 之内的普通文件，且不是需要跳过的
     * 构建/缓存/IDE 目录或符号链接；本方法只需要专注路径规则本身。
     *
     * @param projectRoot 当前扫描的项目根目录，用于计算 [file] 相对于项目根的路径片段，
     * 从而判断诸如“是否位于 `.cursor/skills` 之下”这类相对位置关系。
     * @param file 待识别的具体文件，必须位于 [projectRoot] 内部。
     * @return 命中时返回描述该制品的 [ArtifactCandidate]；不属于本工具约定的文件返回 `null`。
     * 本方法为纯判断逻辑，不会读取/修改磁盘上的其他文件（部分实现可能需要读取文件内容判断，
     * 例如判断配置文件里是否包含 MCP 配置段，但仍然只读不写）。
     */
    fun recognize(
        projectRoot: Path,
        file: Path,
    ): ArtifactCandidate?
}

/**
 * 适配器识别出的一个候选制品，是连接“文件系统路径”和“领域制品模型”之间的中间数据结构。
 *
 * 后续扫描服务会在候选项基础上补充 Hash、扫描时间等信息，最终转换为
 * [com.ttxp.aisync.domain.DiscoveredArtifact]。
 *
 * @property name 制品展示名称，例如 Skill 目录名、规则文件名（去掉扩展名）等。
 * @property type 制品类型（Skill / MCP / Rule），决定后续的展示分类和同步策略。
 * @property tool 识别该候选项所使用的工具类型，等同于产生它的适配器的 [ToolDiscoveryAdapter.toolType]。
 * @property artifactPath 用于计算内容 Hash 的路径：目录型 Skill 指向 Skill 目录本身，
 * 单文件制品（规则、MCP 配置、兼容命令）则直接指向该文件。
 * @property descriptorPath 制品的“入口描述文件”路径，例如 Skill 的 `SKILL.md`；
 * 仅目录型制品才有意义，单文件制品可省略（默认为 `null`），因为文件本身既是内容也是描述。
 * @property recognitionReason 面向使用者的中文说明，解释“为什么这个文件被识别为该类型的制品”，
 * 主要用于扫描问题排查和 UI 提示，不参与任何业务判断。
 */
data class ArtifactCandidate(
    val name: String,
    val type: ArtifactType,
    val tool: ToolType,
    val artifactPath: Path,
    val descriptorPath: Path? = null,
    val recognitionReason: String,
)
