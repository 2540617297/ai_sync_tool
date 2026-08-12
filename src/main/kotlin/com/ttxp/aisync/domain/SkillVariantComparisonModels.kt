package com.ttxp.aisync.domain

import java.nio.file.Path

/**
 * 本文件定义“同名 Skill 在两个项目中的差异对比”这一只读功能所使用的全部数据模型。
 *
 * 整体数据结构分三层，从粗到细依次是：
 * 1. [SkillVariantComparison]——两个项目级或用户级副本（左/右）之间的整体比较结果；
 * 2. [SkillVariantFileDiff]——比较结果中，某一个相对文件路径上的差异（增/删/改）；
 * 3. [SkillVariantLineDiff]——当文件差异可以生成文本预览时，预览里的逐行差异。
 *
 * 这些模型全部是不可变的只读快照，只用于界面展示（[com.ttxp.aisync.ui.artifacts.ArtifactLibraryScreen]
 * 中的双栏 Diff 弹窗），比较过程本身不会修改任意一侧项目目录中的文件。
 */

/** 两个 Skill 物理副本之间单个文件的差异类型。 */
enum class SkillVariantFileChangeType(val displayName: String) {
    /** 文件只存在于左侧基准版本（右侧缺失该文件）。 */
    ONLY_LEFT("仅左侧存在"),

    /** 两侧都存在，但文件内容 Hash 不同，需要查看逐行差异才能了解具体改动。 */
    MODIFIED("内容不同"),

    /** 文件只存在于右侧待比较版本（左侧缺失该文件）。 */
    ONLY_RIGHT("仅右侧存在"),
}

/**
 * 文本文件统一差异（unified diff）预览中的行类型。
 *
 * 该枚举描述的是“统一格式”下每一行的角色，界面层（见 `ArtifactLibraryScreen.kt` 中的
 * `alignSideBySideLines`）会把这种统一格式重新排列成左右两栏对齐的展示行。
 */
enum class SkillVariantLineChangeType {
    /** 两侧均存在且内容相同的上下文行，用于帮助用户定位改动附近的代码/文本。 */
    CONTEXT,

    /** 只存在于左侧基准版本的行（相当于“被删除”的一行）。 */
    LEFT_ONLY,

    /** 只存在于右侧待比较版本的行（相当于“被新增”的一行）。 */
    RIGHT_ONLY,

    /** 两段差异之间被折叠的未变化内容，用省略提示替代大段相同文本，避免预览过长。 */
    SEPARATOR,
}

/**
 * 差异预览中的一行，对应统一 diff 格式里的一条记录。
 *
 * @property changeType 该行的角色，见 [SkillVariantLineChangeType]。
 * @property leftLineNumber 该行在左侧文件中的一基（从 1 开始）行号；右侧新增行和分隔行为空。
 * @property rightLineNumber 该行在右侧文件中的一基行号；左侧删除行和分隔行为空。
 * @property text 不包含换行符的 UTF-8 文本；分隔行使用省略提示（例如“……省略 N 行……”）。
 */
data class SkillVariantLineDiff(
    val changeType: SkillVariantLineChangeType,
    val leftLineNumber: Int?,
    val rightLineNumber: Int?,
    val text: String,
)

/**
 * 两个 Skill 副本中，同一个相对文件路径上的差异。
 *
 * @property relativePath 使用 `/` 分隔的安全相对路径（已做越界校验，不会指向副本目录之外）。
 * @property changeType 文件级差异类型，见 [SkillVariantFileChangeType]。
 * @property leftHash 该文件在左侧副本中的内容 SHA-256；文件在左侧不存在时为 `null`。
 * @property rightHash 该文件在右侧副本中的内容 SHA-256；文件在右侧不存在时为 `null`。
 * @property previewLines 完整且可左右对齐的文本行差异；二进制、超大文件或非 UTF-8 文件时为空列表。
 * @property previewMessage 无法生成文本预览（如二进制文件）或预览被截断时展示给用户的中文说明；
 * 能够完整生成逐行预览时该字段为 `null`。
 */
data class SkillVariantFileDiff(
    val relativePath: String,
    val changeType: SkillVariantFileChangeType,
    val leftHash: String?,
    val rightHash: String?,
    val previewLines: List<SkillVariantLineDiff>,
    val previewMessage: String?,
)

/**
 * Skill Diff 的强类型来源，明确保留项目级与用户级身份。
 *
 * 用户目录不是项目，因此 [User] 不构造虚假 `projectId`；[Central] 只表示 local
 * 中央 Skill 的 ACTIVE 工作目录。应用服务会按项目缓存、用户主目录边界或中央实时
 * ACTIVE Hash 分别重新验证来源。
 */
sealed interface SkillVariantSource {
    /** 同名分组中的 Skill 逻辑名称。 */
    val name: String

    /** 当前物理文件或目录路径。 */
    val path: Path

    /** 扫描时的安全内容 Hash；实际 Diff 前必须实时复核。 */
    val checksum: String?

    /** 项目扫描缓存中的 Skill 物理副本。 */
    data class Project(
        val occurrence: SkillOccurrence,
    ) : SkillVariantSource {
        override val name: String get() = occurrence.name
        override val path: Path get() = occurrence.path
        override val checksum: String get() = occurrence.checksum
    }

    /** 用户环境运行期快照中的 Skill 物理副本。 */
    data class User(
        val artifact: UserConfigurationArtifact,
    ) : SkillVariantSource {
        init {
            require(artifact.type == ArtifactType.SKILL) { "Skill Diff 的用户级来源必须是 Skill。" }
        }

        override val name: String get() = artifact.name
        override val path: Path get() = artifact.path
        override val checksum: String? get() = artifact.contentFingerprint
    }

    /** local 中央 Skill 的当前 ACTIVE 工作目录，仅供右键“对比中央版本库”使用。 */
    data class Central(
        val artifact: CentralArtifact,
    ) : SkillVariantSource {
        init {
            require(artifact.type == ArtifactType.SKILL) { "Skill Diff 的中央来源必须是 Skill。" }
            require(artifact.activeVersionId != null) { "Skill Diff 的中央来源必须已激活。" }
            require(artifact.workingPath != null && artifact.activeContentHash != null) {
                "Skill Diff 的中央来源缺少工作目录或 ACTIVE Hash。"
            }
        }

        override val name: String get() = artifact.name
        override val path: Path get() = requireNotNull(artifact.workingPath)
        override val checksum: String get() = requireNotNull(artifact.activeContentHash)
    }
}

/**
 * 两个 Skill 物理副本的只读比较结果，对应“对比所选”按钮触发的一次性计算产物。
 *
 * 左侧是用户勾选顺序中第一个选中的副本（对比基准），右侧是第二个选中的副本（待比较版本）；
 * 该顺序会在界面上以“左侧/右侧”标签体现。结果只包含发生变化的文件，[files] 为空列表
 * 表示两个副本的全部文件内容完全一致（对应 [SkillComparisonState.IDENTICAL]）。
 *
 * @property left 用户勾选的第一个副本，作为对比基准。
 * @property right 用户勾选的第二个副本，作为待比较版本。
 * @property files 两侧存在差异的文件列表；顺序即界面文件导航列表的展示顺序。
 */
data class SkillVariantComparison(
    val left: SkillVariantSource,
    val right: SkillVariantSource,
    val files: List<SkillVariantFileDiff>,
)
