package com.ttxp.aisync.domain

import java.nio.file.Path
import kotlin.math.roundToInt

/**
 * 应用级可持久化设置。
 *
 * 该模型只保存跨进程需要稳定生效的配置和最后界面位置，不保存项目文件正文、密钥、代理认证、
 * 页面输入、弹窗、筛选或同步草稿等临时 UI 状态。制品库与同步中心的顶层子页签属于界面定位，
 * 因而与一级页面一并保存；子页签内部的选择、滚动和编辑草稿仍只在当前进程保留。
 * 数据目录和中央 Skill 工作目录使用绝对路径；为空表示继续采用 [com.ttxp.aisync.infrastructure.AppPaths]
 * 定义的默认位置。外观设置可以在当前进程即时生效，目录设置由于会影响 SQLite、中央制品服务和备份
 * 根路径，只允许保存后在下一次启动生效。
 *
 * @property dataDirectory 自定义应用数据根目录；为空时使用 `~/.ai-sync-tool`。
 * @property skillWorkingDirectory 自定义中央 Skill 平铺工作目录；为空时使用数据根下
 * `registry/local/skills`。
 * @property codexSkillDirectory Codex 项目级及用户级补齐的 Skill 目标根目录。新安装默认使用
 * `.codex/skills`；用户可切换到 `.agents/skills`，切换不自动移动既有文件。
 * @property cursorSkillDirectory Cursor 项目级及用户级补齐的 Skill 目标根目录。新安装默认使用
 * `.cursor/skills`；用户可切换到 Cursor 同样支持的 `.agents/skills`，切换不自动移动既有文件。
 * @property codexRuleDirectory Codex 新建项目 Rule 的 Guidance 项目相对目录。默认
 * `.codex/guidance`；只影响设置生效后创建的目标，既有订阅继续使用其持久化路径，避免静默搬移。
 * @property cursorUserRulePluginName Cursor 用户级 Rule 使用的本地插件目录名，同时也是 Cursor
 * plugin manifest 的 `name`。父目录固定为 `~/.cursor/plugins/local`；修改后仅影响下次启动的新同步，
 * 不迁移或删除旧插件目录。
 * @property proxyUrl 应用主动 HTTP 请求优先使用的代理地址；为空时依次尝试环境变量、系统代理和
 * 直连。只允许不含认证信息的 `http://host:port`，避免代理密码以明文进入启动设置文件。
 * @property textScalePercent 全局文字百分比；允许范围由 [TextScalePolicy] 统一约束，100% 对应
 * 调整前滑块 105% 的视觉大小。
 * @property colorPreset 应用主色预设；成功、警告、错误等语义色不随主色变化。
 * @property ignoredApplicationUpdateVersion 用户明确忽略的远端正式版本；相同或更低版本仍可检查和
 * 查看，但不再触发导航或设置标题感叹号。检测到更高版本时自动恢复提示。
 * @property lastOpenedPage 用户正常退出应用时最后打开的一级页面。持久化使用 [AppPage.route]，
 * 配置缺失或路由损坏时回退指南。
 * @property lastOpenedArtifactType 制品库最后打开的类型页签；即使退出时位于其它一级页面也保留，
 * 便于下次回到制品库时延续 SKILL、MCP 或 RULE 上下文。未知配置安全回退 [ArtifactType.SKILL]。
 * @property lastOpenedSyncCenterTab 同步中心最后打开的顶层页签；未知配置安全回退拖拽编排。
 */
data class ApplicationSettings(
    val dataDirectory: Path? = null,
    val skillWorkingDirectory: Path? = null,
    val codexSkillDirectory: CodexSkillDirectory = CodexSkillDirectory.DOT_CODEX,
    val cursorSkillDirectory: CursorSkillDirectory = CursorSkillDirectory.DOT_CURSOR,
    val codexRuleDirectory: String = CodexRuleDirectoryPolicy.DEFAULT_DIRECTORY,
    val cursorUserRulePluginName: String = CursorUserRulePluginNamePolicy.DEFAULT_NAME,
    val proxyUrl: String? = null,
    val textScalePercent: Int = TextScalePolicy.DEFAULT_PERCENT,
    val colorPreset: AppColorPreset = AppColorPreset.PURPLE,
    val ignoredApplicationUpdateVersion: ApplicationVersion? = null,
    val lastOpenedPage: AppPage = AppPage.GUIDE,
    val lastOpenedArtifactType: ArtifactType = ArtifactType.SKILL,
    val lastOpenedSyncCenterTab: SyncCenterTab = SyncCenterTab.DRAG_ORCHESTRATION,
)

/**
 * Cursor 用户级 Rule 本地插件名称的规范化与安全约束。
 *
 * 设置只开放 `~/.cursor/plugins/local/<plugin-name>` 的末级名称，父目录仍由用户级 Rule 协议固定。
 * 采用小写 ASCII 字母、数字和单个短横线组成的保守公共子集，可以同时安全用于目录名与 Cursor
 * plugin manifest 身份，并从语法上排除路径穿越、盘符、空白和大小写碰撞。
 */
object CursorUserRulePluginNamePolicy {
    /** 新安装与旧设置缺少该字段时沿用的应用专属插件名。 */
    const val DEFAULT_NAME: String = "ai-sync-tool-user-rules"

    /** 与中央制品安全名称保持同一数量级，避免制造不可读或接近平台路径上限的目录。 */
    private const val MAX_LENGTH: Int = 64

    /** 名称必须按单个短横线分词，禁止首尾短横线和连续短横线。 */
    private val SAFE_NAME = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

    /**
     * 校验并返回稳定插件名。
     *
     * @param value 设置页或 Properties 中的原始名称；首尾空白会被移除，内部字符不自动改写。
     * @return 可安全拼接到固定插件父目录并写入 manifest 的名称。
     * @throws IllegalArgumentException 名称为空、过长或不符合安全字符约束时抛出。
     */
    fun normalize(value: String): String {
        val normalized = value.trim()
        require(normalized.isNotEmpty()) { "Cursor 用户级 Rule 插件名称不能为空。" }
        require(normalized.length <= MAX_LENGTH) {
            "Cursor 用户级 Rule 插件名称不能超过 $MAX_LENGTH 个字符。"
        }
        require(SAFE_NAME.matches(normalized)) {
            "Cursor 用户级 Rule 插件名称只能使用小写字母、数字和单个短横线，且不能以短横线开头或结尾。"
        }
        return normalized
    }

    /**
     * 从可能被人工修改的启动设置中读取安全值。
     *
     * @param value Properties 中的可空原始值。
     * @return 合法名称；字段缺失或损坏时回退 [DEFAULT_NAME]，避免启动时访问越界路径。
     */
    fun normalizeOrDefault(value: String?): String =
        value?.let { saved -> runCatching { normalize(saved) }.getOrNull() } ?: DEFAULT_NAME
}

/**
 * Codex Guidance 项目相对目录的规范化与安全约束。
 *
 * 设置允许用户把新 Rule 放到项目内其它目录，但不能接受绝对路径、父级跳转、Windows 盘符或空目录。
 * 这里保存的是目录而非完整文件名；具体 `<rule-name>.md` 仍由 Rule 路径策略确定，确保订阅身份、
 * 碰撞检查和编辑预览使用同一套文件名算法。该纯领域策略不访问文件系统，也不会创建目录。
 */
object CodexRuleDirectoryPolicy {
    /** 新安装以及旧设置文件缺少该字段时使用的标准 Guidance 目录。 */
    const val DEFAULT_DIRECTORY: String = ".codex/guidance"

    /** 防止异常设置制造过深目录树；正常项目级 Rule 目录远低于此限制。 */
    private const val MAX_SEGMENT_COUNT: Int = 16

    /** 限制持久化相对路径长度，避免目标文件接近常见平台路径上限。 */
    private const val MAX_DIRECTORY_LENGTH: Int = 200

    /**
     * 校验并规范化用户输入的项目相对目录。
     *
     * @param value 设置页或启动设置文件中的原始目录；允许使用 `/` 或 `\\` 分隔。
     * @return 使用 `/` 分隔、没有首尾斜杠和 `.` 片段的稳定相对目录。
     * @throws IllegalArgumentException 输入为空、绝对、包含 `..`/盘符、层级或长度超限时抛出。
     */
    fun normalize(value: String): String {
        val replaced = value.trim().replace('\\', '/')
        require(replaced.isNotEmpty()) { "Codex Rule 目录不能为空。" }
        require(replaced.length <= MAX_DIRECTORY_LENGTH) {
            "Codex Rule 目录不能超过 $MAX_DIRECTORY_LENGTH 个字符。"
        }
        require(!replaced.startsWith('/') && ':' !in replaced) {
            "Codex Rule 目录必须是项目相对路径，不能使用绝对路径或盘符：$value"
        }
        val rawSegments = replaced.split('/').filter(String::isNotEmpty)
        require(rawSegments.isNotEmpty()) { "Codex Rule 目录不能为空。" }
        require(rawSegments.size <= MAX_SEGMENT_COUNT) {
            "Codex Rule 目录最多包含 $MAX_SEGMENT_COUNT 层。"
        }
        require(rawSegments.none { segment -> segment == ".." }) {
            "Codex Rule 目录不能包含父级跳转：$value"
        }
        val normalizedSegments = rawSegments.filterNot { segment -> segment == "." }
        require(normalizedSegments.isNotEmpty()) { "Codex Rule 目录不能指向项目根。" }
        require(normalizedSegments.none { segment -> segment.isBlank() }) {
            "Codex Rule 目录包含无效的空白层级：$value"
        }
        return normalizedSegments.joinToString("/")
    }

    /**
     * 从可能被人工破坏的启动设置中读取安全值。
     *
     * @param value Properties 中的可空原始文本。
     * @return 合法规范化目录；缺失或非法时回退 [DEFAULT_DIRECTORY]。
     */
    fun normalizeOrDefault(value: String?): String =
        value?.let { saved -> runCatching { normalize(saved) }.getOrNull() } ?: DEFAULT_DIRECTORY
}

/**
 * 同步中心可持久化的顶层页签。
 *
 * 该枚举位于领域层，使启动设置无需依赖 Compose UI 实现；[route] 是写入 Properties 的稳定标识，
 * 展示文案变化时不得修改。页签内部的项目选择、拖拽草稿、筛选和计划均不属于可恢复导航状态。
 *
 * @property route 启动设置使用的稳定英文标识。
 * @property displayName 同步中心顶部展示的中文页签名称。
 */
enum class SyncCenterTab(
    val route: String,
    val displayName: String,
) {
    /** 从中央制品向项目或用户级工具分配目标的主要编排入口。 */
    DRAG_ORCHESTRATION("drag-orchestration", "拖拽编排"),

    /** 按项目维护持久订阅并批量生成计划。 */
    PROJECT_TREE("subscription-management", "订阅管理"),

    /** 复用三类规划器执行实时只读状态检查。 */
    DEPLOYMENT_STATUS("deployment-status", "部署状态"),
    ;

    companion object {
        /**
         * 根据持久化稳定标识反查页签。
         *
         * @param route Properties 中读取的原始值，大小写敏感且不可为空。
         * @return 匹配的页签；未知值返回 `null`，由仓储选择安全默认值。
         */
        fun fromRoute(route: String): SyncCenterTab? = entries.firstOrNull { tab -> tab.route == route }
    }
}

/**
 * Codex 项目级同步和用户级跨工具补齐共用的 Skill 目标根目录。
 *
 * `.codex/skills` 作为应用默认值，兼容当前用户常见的 Codex 专属安装布局；`.agents/skills` 对应
 * OpenAI 当前公开的 Agent Skills 目录约定。枚举只表达相对根，不包含具体 Skill 名称；项目同步
 * 以项目根解析，用户级补齐以用户主目录解析。保存设置不会移动或删除任一既有目录。
 *
 * @property displayName 设置页展示的路径文本。
 * @property relativeRoot 使用 `/` 分隔的稳定项目相对路径，禁止包含末尾斜杠或父级跳转。
 */
enum class CodexSkillDirectory(
    val displayName: String,
    val relativeRoot: String,
) {
    DOT_CODEX(".codex/skills", ".codex/skills"),
    DOT_AGENTS(".agents/skills", ".agents/skills"),
}

/**
 * Cursor 项目级同步和用户级跨工具补齐共用的 Skill 目标根目录。
 *
 * Cursor 原生支持专属 `.cursor/skills` 和跨工具共享 `.agents/skills`。枚举只表达相对根，
 * 不包含具体 Skill 名称；保存设置不会搬移或删除项目/用户目录中的任一副本。项目同步仍按
 * “设置目标 + 已存在的另一标准目录同名副本”协调物理订阅。
 *
 * @property displayName 设置页展示的路径文本。
 * @property relativeRoot 使用 `/` 分隔的稳定项目相对路径，禁止包含末尾斜杠或父级跳转。
 */
enum class CursorSkillDirectory(
    val displayName: String,
    val relativeRoot: String,
) {
    DOT_CURSOR(".cursor/skills", ".cursor/skills"),
    DOT_AGENTS(".agents/skills", ".agents/skills"),
}

/**
 * 全局文字滑杆的取值与倍率规则。
 *
 * 用户要求把本次调整前滑块 105% 的实际视觉大小重新定义为界面上的 100%。调整前 100% 已使用
 * 1.05 基准倍率，因此新基准必须是 `1.05 × 1.05 = 1.1025`，而不是只修改滑块标签或默认值。
 * 滑杆只保存整数百分比，避免连续浮点值在配置文件和界面之间产生舍入漂移；系统无障碍
 * `fontScale` 仍在主题层额外相乘，不会被应用覆盖。
 */
object TextScalePolicy {
    /** 滑杆最小值；继续降低会让 10sp 辅助文字在高 DPI 下过小。 */
    const val MIN_PERCENT = 80

    /** 滑杆最大值；120% 已覆盖日常放大需求，并可与最小值围绕 100% 对称。 */
    const val MAX_PERCENT = 120

    /** 新安装和旧 STANDARD 配置采用的默认显示百分比。 */
    const val DEFAULT_PERCENT = 100

    /** 调整前滑块使用的 Compose 基准倍率；仅用于无版本配置迁移。 */
    private const val PREVIOUS_BASELINE_SCALE = 1.05f

    /** 上一版滑块允许的最大值；仅用于把已有 121%–140% 配置安全收敛到新上限。 */
    const val PREVIOUS_MAX_PERCENT = 140

    /** 新 100% 对应的实际 Compose 倍率，即调整前滑块 105% 的视觉大小。 */
    const val BASELINE_SCALE = 1.1025f

    /**
     * 判断百分比能否用于布局。
     *
     * @param percent 设置页整数百分比。
     * @return 位于 80%–120% 闭区间时返回 `true`。
     */
    fun isSupported(percent: Int): Boolean = percent in MIN_PERCENT..MAX_PERCENT

    /**
     * 把用户百分比转换为 Compose 字体倍率。
     *
     * @param percent 已通过设置服务或仓储校验的整数百分比。
     * @return 与系统字体倍率相乘的应用倍率；100% 返回 1.1025。
     * @throws IllegalArgumentException 百分比超出安全范围时抛出。
     */
    fun effectiveScale(percent: Int): Float {
        require(isSupported(percent)) {
            "文字大小必须位于 $MIN_PERCENT%–$MAX_PERCENT%：$percent%"
        }
        return BASELINE_SCALE * percent / 100f
    }

    /**
     * 把上一版滑块百分比换算到新基准，保持升级前后的实际字体尺寸不变。
     *
     * 例如上一版 105% 的实际倍率是 `1.05 × 1.05 = 1.1025`，换算后显示为新 100%；
     * 其它百分比按相同比例缩放并限制到安全范围。该方法只供缺少基准版本标记的配置读取使用，
     * 已写入新版本的百分比不得重复换算。
     *
     * @param previousPercent 上一版 80%–140% 滑块保存的整数百分比。
     * @return 新基准下保持相同视觉尺寸的整数百分比。
     * @throws IllegalArgumentException 旧百分比超出上一版合法范围时抛出。
     */
    fun migratePreviousSliderPercent(previousPercent: Int): Int {
        require(previousPercent in MIN_PERCENT..PREVIOUS_MAX_PERCENT) {
            "旧文字大小必须位于 $MIN_PERCENT%–$PREVIOUS_MAX_PERCENT%：$previousPercent%"
        }
        return (previousPercent * PREVIOUS_BASELINE_SCALE / BASELINE_SCALE)
            .roundToInt()
            .coerceIn(MIN_PERCENT, MAX_PERCENT)
    }
}

/**
 * 应用主色预设。
 *
 * 预设只控制品牌色、选中态和 Material 主按钮，不覆盖红/橙/绿等业务状态色，避免用户更换主题后
 * “成功、警告、失败”的语义发生变化。
 */
enum class AppColorPreset(
    val displayName: String,
) {
    PURPLE("典雅紫"),
    BLUE("清晰蓝"),
    TEAL("沉稳青"),
    GREEN("自然绿"),
    ORANGE("活力橙"),
    ROSE("柔和玫红"),
}

/**
 * 设置保存结果。
 *
 * @property settings 已完成校验并持久化的设置。
 * @property restartRequired 是否包含目录变更；为 `true` 时调用方必须提示并结束当前进程，防止旧服务
 * 与新路径在同一进程内混用。
 * @property copiedSkillCount 切换中央 Skill 目录时已复制并完成 Hash 校验的一级 Skill 数量。
 */
data class ApplicationSettingsUpdateResult(
    val settings: ApplicationSettings,
    val restartRequired: Boolean,
    val copiedSkillCount: Int,
    /** Codex 目标根变化后协调保留的物理 Skill 目标绑定数量；一个逻辑订阅最多计为两条。 */
    val retargetedCodexSkillSubscriptionCount: Int = 0,
    /** Cursor 目标根变化后协调保留的物理 Skill 目标绑定数量；一个逻辑订阅最多计为两条。 */
    val retargetedCursorSkillSubscriptionCount: Int = 0,
)
