package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.CentralArtifactService
import com.ttxp.aisync.application.CentralUserConfigurationSyncService
import com.ttxp.aisync.application.CentralUserMcpSyncState
import com.ttxp.aisync.application.CentralUserRuleSyncTarget
import com.ttxp.aisync.application.McpScopedRemovalService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.RuleSyncExecutionService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.SkillScopedRemovalBatchPlan
import com.ttxp.aisync.application.SkillScopedRemovalPlan
import com.ttxp.aisync.application.SkillScopedRemovalService
import com.ttxp.aisync.application.SkillRepositoryService
import com.ttxp.aisync.application.SkillVariantSelectionPolicy
import com.ttxp.aisync.application.SkillCentralMatchPolicy
import com.ttxp.aisync.application.UserConfigurationGroupingService
import com.ttxp.aisync.application.UserEnvironmentDiscoveryService
import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactRemovalImpact
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.BatchRefreshResult
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.CentralSkillEditDraft
import com.ttxp.aisync.domain.McpSourceFilePreview
import com.ttxp.aisync.domain.McpEnvFileImportPlan
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.RevisionStatus
import com.ttxp.aisync.domain.SkillComparisonGroup
import com.ttxp.aisync.domain.SkillComparisonState
import com.ttxp.aisync.domain.SkillCentralImportApproval
import com.ttxp.aisync.domain.SkillCentralImportConflict
import com.ttxp.aisync.domain.SkillCentralImportConfirmationRequired
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.SkillVariantComparison
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.domain.RuleOccurrence
import com.ttxp.aisync.domain.RuleCentralComparison
import com.ttxp.aisync.domain.RuleSourceFilePreview
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import com.ttxp.aisync.ui.components.AppContextMenuArea
import com.ttxp.aisync.ui.components.AppContextMenuItem
import com.ttxp.aisync.ui.components.AppContextMenuTone
import com.ttxp.aisync.ui.RetainedContentHost
import com.ttxp.aisync.ui.components.CompactDensity
import com.ttxp.aisync.ui.components.HashText
import com.ttxp.aisync.ui.components.NativeFileChooser
import com.ttxp.aisync.ui.theme.AppTextSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Cursor
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale

private val CardBorder = Color(0xFFE2E8F0)
/** 制品库列表、复选行和版本选中态统一读取当前主题容器色。 */
private val SelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
private val ConflictBackground = Color(0xFFFFF7ED)
private val ConflictText = Color(0xFFC2410C)
private val SuccessText = Color(0xFF166534)
private val InactiveText = Color(0xFFB45309)
/** Skill 下方三栏在制品库工作页紧凑密度之上继续缩小一个档位。 */
private const val SkillPanelAdditionalScale = 0.90f
/** “导入制品库”按钮相对已缩小的三栏再缩小一档，使其相对修改前共降低两个档位。 */
private const val SkillImportButtonAdditionalScale = 0.90f
/**
 * 三栏标题使用全局 sectionTitle 层级。
 *
 * 三栏已经额外应用 0.90 密度，不再声明 17sp、18sp 等局部大字号；否则 Skill 名称在视觉上会比
 * MCP/Rule 表格内容高约三至五成，破坏同一制品库中的层级一致性。
 */
private val SkillPanelTitleFontSize = AppTextSize.sectionTitle
/** Skill、项目和中央制品名称统一使用全局强调正文层级。 */
private val SkillPanelPrimaryFontSize = AppTextSize.bodyEmphasis
/** Revision 历史等栏内小节标题使用标准正文层级，并通过字重表达层级。 */
private val SkillPanelSectionFontSize = AppTextSize.body
/** 三栏说明、Revision 与主要状态统一使用标准正文层级。 */
private val SkillPanelBodyFontSize = AppTextSize.body
/** 路径、工具、Hash 与次要状态统一使用全局辅助文字层级。 */
private val SkillPanelSecondaryFontSize = AppTextSize.caption
/** 一致性和左右位置徽章统一使用全局最小可读层级。 */
private val SkillPanelBadgeFontSize = AppTextSize.micro
/** 中间副本选择框的实际边长；禁用 Material 默认最小点击尺寸后仍足以辨识勾选状态。 */
private val SkillOccurrenceCheckboxSize = 20.dp
/** Skill 三栏拖动分隔线的可命中宽度；实际可见竖线保持 1dp，兼顾紧凑布局与鼠标操作。 */
private val SkillPanelResizeHandleWidth = 10.dp
/** 外侧面板允许缩到的最小占比，防止标题、列表和底部操作完全不可用。 */
private const val MinimumOuterSkillPanelFraction = 0.18f
/** 中间全部副本面板需要容纳复选框、路径和导入按钮，因此保留更高的最小占比。 */
private const val MinimumOccurrencePanelFraction = 0.28f
/** 中央 Skill 编辑器与应用服务共享单文件 512 KiB 上限，任一正文超限时即时禁用统一保存。 */
private const val CentralSkillEditorMaxBytes = 512 * 1024

/**
 * 用户确认中央 Skill Diff 后需要原样重试的导入来源。
 *
 * 这里只保存强类型来源引用，不保存任何长期授权；真正执行仍由应用服务重新验证来源和中央 Hash。
 */
private sealed interface PendingSkillImportRequest {
    /** 最新项目扫描缓存中的一个物理 Skill。 */
    data class Project(val occurrence: SkillOccurrence) : PendingSkillImportRequest

    /** 当前用户标准目录中的一个物理 Skill。 */
    data class User(val source: UserConfigurationArtifact, val userHome: Path) : PendingSkillImportRequest

    /** 用户通过选择器或拖放指定的普通目录或 ZIP。 */
    data class LocalSelection(val source: Path, val directory: Boolean) : PendingSkillImportRequest
}

/** Diff 证据与待重试来源共同组成短生命周期确认状态，关闭页面或弹窗即丢弃。 */
private data class PendingSkillImportConfirmation(
    val conflict: SkillCentralImportConflict,
    val request: PendingSkillImportRequest,
)

/**
 * 制品库顶部使用的拆分刷新按钮。
 *
 * 左侧主按钮保留各页签原有刷新语义；右侧菜单只提供明确的跨项目扫描入口，避免把“刷新制品库”
 * 和“项目-全部刷新”混成同一个默认动作。两个回调都只由上层应用服务执行，本组件不读取或写入
 * 项目、用户和中央文件。
 *
 * @param isBusy 当前页签是否已有后台任务；为 true 时禁用主按钮和菜单，防止并发刷新覆盖状态提示。
 * @param isRefreshing 主按钮对应刷新是否正在执行；仅影响主按钮文案，不代表菜单项正在运行。
 * @param onPrimaryRefresh 点击左侧“刷新”时执行的现有页签刷新逻辑。
 * @param onRefreshAllProjects 点击右侧下拉菜单时执行项目全量扫描刷新逻辑。
 */
@Composable
internal fun ArtifactRefreshSplitButton(
    isBusy: Boolean,
    isRefreshing: Boolean,
    onPrimaryRefresh: () -> Unit,
    onRefreshAllProjects: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val splitBorder = BorderStroke(1.dp, CardBorder)
    // 两段按钮共享外边框：相邻侧改为直角，右段向左覆盖 1dp，避免中间出现双倍粗线。
    val primaryShape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp, topEnd = 0.dp, bottomEnd = 0.dp)
    val menuShape = RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 20.dp, bottomEnd = 20.dp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(
            onClick = onPrimaryRefresh,
            enabled = !isBusy,
            shape = primaryShape,
            border = splitBorder,
        ) {
            Text(if (isRefreshing) "刷新中…" else "刷新")
        }
        Box(modifier = Modifier.offset(x = (-1).dp)) {
            OutlinedButton(
                onClick = { menuExpanded = true },
                enabled = !isBusy,
                modifier = Modifier.width(38.dp),
                shape = menuShape,
                border = splitBorder,
                contentPadding = PaddingValues(horizontal = 0.dp),
            ) {
                Text("▾")
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(
                    text = { Text("项目-全部刷新") },
                    onClick = {
                        menuExpanded = false
                        onRefreshAllProjects()
                    },
                )
            }
        }
    }
}

/**
 * 生成制品库下拉“项目-全部刷新”的统一结果提示。
 *
 * @param result 应用服务返回的批量刷新汇总；其中 issues 已经是脱敏问题摘要。
 * @param relationName 当前制品页签名称，用于说明后续列表已按最新项目扫描缓存重载。
 * @return 适合状态栏展示的短句；部分失败时只列出前 3 个项目名，避免占满顶部工具区。
 */
internal fun artifactProjectRefreshAllMessage(result: BatchRefreshResult, relationName: String): String {
    val base = "项目-全部刷新完成：成功刷新 ${result.refreshedCount} 个项目"
    if (result.issues.isEmpty()) {
        return "$base，$relationName 项目关系已重载。"
    }
    val visibleIssues = result.issues.take(3).joinToString("、") { issue -> issue.projectName }
    val remaining = result.issues.size - 3
    val suffix = if (remaining > 0) "，另有 $remaining 个项目失败" else ""
    return "$base；失败项目：$visibleIssues$suffix。"
}

/** 中央 Skill Markdown 文件的两种视图；预览永远只读，保存仍以 SOURCE 内存正文为准。 */
private enum class CentralSkillMarkdownView(val displayName: String) {
    SOURCE("源码"),
    PREVIEW("Markdown 预览"),
}

/**
 * Skill 三栏的归一化宽度占比。
 *
 * 三个值始终相加为 1；拖动只重新分配相邻面板之间的空间，因此不会改变页面总宽度。
 *
 * @property groups 左侧“项目 Skill 归集”面板占比。
 * @property occurrences 中间“项目副本”面板占比。
 * @property central 右侧“local 中央制品库”面板占比。
 */
internal data class SkillPanelFractions(
    val groups: Float,
    val occurrences: Float,
    val central: Float,
) {
    companion object {
        /** 与原固定宽度视觉接近的默认布局，中间面板获得最多空间以展示项目路径。 */
        val Default = SkillPanelFractions(groups = 0.27f, occurrences = 0.43f, central = 0.30f)
    }
}

/**
 * Skill 制品库三栏使用的统一来源分组。
 *
 * 项目副本仍保持 [SkillOccurrence] 强类型，以便比较和导入时执行项目扫描缓存复核；用户级来源保持
 * [UserConfigurationArtifact]，导入时走独立用户目录边界和实时 Hash 校验。该模型只在 UI 内存中
 * 汇总同名来源，不把用户目录伪装成项目，也不写项目扫描缓存。
 *
 * @property normalizedName 忽略首尾空白和大小写的逻辑名称。
 * @property displayName 优先采用项目扫描展示名，否则采用用户级名称。
 * @property projectOccurrences 已登记项目扫描到的物理副本。
 * @property userSources 当前用户环境扫描到的物理副本。
 */
internal data class SkillLibrarySourceGroup(
    val normalizedName: String,
    val displayName: String,
    val projectOccurrences: List<SkillOccurrence>,
    val userSources: List<UserConfigurationArtifact>,
) {
    init {
        require(projectOccurrences.isNotEmpty() || userSources.isNotEmpty()) { "Skill 来源分组不能为空。" }
        require(userSources.all { source -> source.type == ArtifactType.SKILL }) {
            "Skill 来源分组不能包含其它制品类型。"
        }
    }

    /** 两类来源中所有可安全比较的目录 Hash；决定是否需要提示内容变体。 */
    val distinctHashes: Set<String> = buildSet {
        projectOccurrences.mapTo(this, SkillOccurrence::checksum)
        userSources.mapNotNullTo(this, UserConfigurationArtifact::contentFingerprint)
    }

    /** 项目与用户来源合计的物理副本数。 */
    val sourceCount: Int = projectOccurrences.size + userSources.size

    /** 同名来源具有多个 Hash 时标记为变体；只有一个或没有 Hash 时视为一致。 */
    val state: SkillComparisonState =
        if (distinctHashes.size <= 1) SkillComparisonState.IDENTICAL else SkillComparisonState.VARIANTS
}

/**
 * 中部“全部副本”标题旁的目录发现说明。
 *
 * 内容复用设置页的 Skill 兼容关系，但压缩为副本核对所需的最小信息：工具启动时按项目根或用户
 * 主目录下的固定路径发现 Skill，目录型 Skill 的直接子目录必须包含 `SKILL.md`。这里说明运行时
 * 读取能力，不改变副本行按物理宿主目录展示的工具归属。
 */
internal val SkillDirectoryDiscoveryTipText: String = """
    工具按项目根或用户主目录下的固定路径发现 Skill；每个 Skill 子目录需直接包含 SKILL.md。
    Codex：.agents/skills、.codex/skills
    Cursor：.agents/skills、.cursor/skills；兼容读取 .codex/skills、.claude/skills
    Claude：.claude/skills
    副本行按物理目录宿主显示；兼容读取不会额外生成副本。
""".trimIndent()

/** 左侧 Skill 归集行与中央库的同名关联状态。 */
internal enum class CentralSkillLibraryState(val displayName: String) {
    /** 中央 Skill 存在且当前有 ACTIVE Revision，可作为同步来源。 */
    ACTIVE("已入库"),

    /** 中央 Skill 记录与历史仍存在，但当前没有 ACTIVE Revision。 */
    INACTIVE("已停用"),
}

/**
 * 按规范化名称生成左侧归集行需要的中央 Skill 状态。
 *
 * 函数只接受 local Skill 作为标签依据；同名 MCP/Rule 不能让 Skill 行误显示“已入库”。
 *
 * @param artifacts 制品库当前读取的中央制品快照。
 * @return `normalizedName → ACTIVE/INACTIVE` 的只读关联表。
 */
internal fun centralSkillLibraryStates(
    artifacts: List<CentralArtifact>,
): Map<String, CentralSkillLibraryState> = artifacts
    .asSequence()
    .filter { artifact -> artifact.namespace == com.ttxp.aisync.domain.ArtifactNamespace.LOCAL }
    .filter { artifact -> artifact.type == ArtifactType.SKILL }
    .associate { artifact ->
        artifact.normalizedName to if (artifact.activeVersionId == null) {
            CentralSkillLibraryState.INACTIVE
        } else {
            CentralSkillLibraryState.ACTIVE
        }
    }

/** 标识用户正在拖动哪一条 Skill 面板分隔线。 */
internal enum class SkillPanelDivider {
    GROUPS_OCCURRENCES,
    OCCURRENCES_CENTRAL,
}

/**
 * 根据水平拖动距离重新分配 Skill 三栏宽度。
 *
 * 左分隔线向右拖会扩大归集栏，右分隔线向右拖会扩大项目副本栏并缩小中央库。所有结果都受
 * 最小占比约束，避免极端拖动产生 0 宽面板或负权重。
 *
 * @param current 拖动前的三栏归一化宽度。
 * @param divider 正在拖动的分隔线。
 * @param horizontalDeltaFraction 水平位移占三栏容器总宽度的比例；向右为正，向左为负。
 * @return 重新分配且仍然归一化的三栏宽度，不产生文件、数据库或其它副作用。
 */
internal fun resizeSkillPanels(
    current: SkillPanelFractions,
    divider: SkillPanelDivider,
    horizontalDeltaFraction: Float,
): SkillPanelFractions = when (divider) {
    SkillPanelDivider.GROUPS_OCCURRENCES -> {
        val maximumGroups = 1f - current.central - MinimumOccurrencePanelFraction
        val groups = (current.groups + horizontalDeltaFraction)
            .coerceIn(MinimumOuterSkillPanelFraction, maximumGroups)
        current.copy(groups = groups, occurrences = 1f - groups - current.central)
    }

    SkillPanelDivider.OCCURRENCES_CENTRAL -> {
        val maximumCentral = 1f - current.groups - MinimumOccurrencePanelFraction
        // 分隔线向右移动时中央库变窄，所以中央库占比需要减去正向位移。
        val central = (current.central - horizontalDeltaFraction)
            .coerceIn(MinimumOuterSkillPanelFraction, maximumCentral)
        current.copy(occurrences = 1f - current.groups - central, central = central)
    }
}

/**
 * 把项目扫描 Skill 与用户环境 Skill 合并为制品库三栏使用的同名分组。
 *
 * 用户级逻辑组可能包含多个共享或跨工具物理目录；这里按物理路径去重后全部保留。项目副本与用户
 * 来源仍位于不同强类型字段，后续操作不能互相冒充。
 *
 * @param projectGroups 项目扫描缓存形成的同名分组。
 * @param userGroups 用户环境逻辑组；非 Skill 项会被忽略。
 * @return 按变体优先、名称升序排列的统一来源分组。
 */
internal fun mergeSkillLibrarySourceGroups(
    projectGroups: List<SkillComparisonGroup>,
    userGroups: List<UserConfigurationArtifactGroup>,
): List<SkillLibrarySourceGroup> {
    val projectByName = projectGroups.associateBy(SkillComparisonGroup::normalizedName)
    val userByName = userGroups
        .asSequence()
        .filter { group -> group.type == ArtifactType.SKILL }
        .groupBy { group -> group.name.trim().lowercase(Locale.ROOT) }
    return (projectByName.keys + userByName.keys)
        .map { normalizedName ->
            val project = projectByName[normalizedName]
            val userSources = userByName[normalizedName]
                .orEmpty()
                .flatMap(UserConfigurationArtifactGroup::sources)
                .distinctBy { source -> source.path.toAbsolutePath().normalize() }
                .sortedBy { source -> source.path.toString().lowercase(Locale.ROOT) }
            SkillLibrarySourceGroup(
                normalizedName = normalizedName,
                displayName = project?.displayName ?: userSources.first().name,
                projectOccurrences = project?.occurrences.orEmpty(),
                userSources = userSources,
            )
        }
        .sortedWith(
            compareByDescending<SkillLibrarySourceGroup> { group -> group.distinctHashes.size }
                .thenBy { group -> group.displayName.lowercase(Locale.ROOT) },
        )
}

/**
 * 按名称过滤项目与用户级 Skill 的统一归集分组。
 *
 * @param groups 当前运行期合并后的全部同名分组。
 * @param query 用户输入；首尾空白忽略，空查询返回原列表顺序。
 * @return 展示名或规范化名称包含查询文本的分组，不改变选择和扫描缓存。
 */
internal fun filterSkillLibrarySourceGroups(
    groups: List<SkillLibrarySourceGroup>,
    query: String,
): List<SkillLibrarySourceGroup> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) return groups
    return groups.filter { group ->
        group.displayName.contains(normalizedQuery, ignoreCase = true) ||
            group.normalizedName.contains(normalizedQuery, ignoreCase = true)
    }
}

/**
 * 左侧“Skill 归集”的互斥来源筛选。
 *
 * [IMPORTED] 只表示存在可用的中央 ACTIVE Revision；仅有历史但已经停用的中央 Skill
 * 仍可在“全部”中看到“已停用”标签，但不能进入“已入库”筛选。
 */
internal enum class SkillGroupScopeFilter(val displayName: String) {
    ALL("全部"),
    USER("用户级"),
    PROJECT("项目级"),
    IMPORTED("已入库"),
}

/**
 * 按物理来源或中央 ACTIVE 状态过滤 Skill 逻辑分组。
 *
 * @param groups 已按名称合并的全部用户级/项目级 Skill 分组，顺序会原样保留。
 * @param scope 用户在左栏选择的互斥筛选项。
 * @param centralStatesByNormalizedName 当前中央 Skill 状态快照；其它制品类型不会进入该映射。
 * @return 满足筛选条件的原分组引用列表；本函数无 IO，也不会修改扫描缓存或选择状态。
 */
internal fun filterSkillLibraryGroupsByScope(
    groups: List<SkillLibrarySourceGroup>,
    scope: SkillGroupScopeFilter,
    centralStatesByNormalizedName: Map<String, CentralSkillLibraryState>,
): List<SkillLibrarySourceGroup> = groups.filter { group ->
    when (scope) {
        SkillGroupScopeFilter.ALL -> true
        SkillGroupScopeFilter.USER -> group.userSources.isNotEmpty()
        SkillGroupScopeFilter.PROJECT -> group.projectOccurrences.isNotEmpty()
        SkillGroupScopeFilter.IMPORTED ->
            centralStatesByNormalizedName[group.normalizedName] == CentralSkillLibraryState.ACTIVE
    }
}

/**
 * 按名称过滤 local 中央 Skill。
 *
 * @param artifacts 当前 local 命名空间中的 Skill 制品。
 * @param query 用户输入；首尾空白忽略，空查询返回原列表顺序。
 * @return 名称包含查询文本的制品；Revision 与当前选择仍由父级原状态驱动。
 */
internal fun filterCentralSkills(
    artifacts: List<CentralArtifact>,
    query: String,
): List<CentralArtifact> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) return artifacts
    return artifacts.filter { artifact -> artifact.name.contains(normalizedQuery, ignoreCase = true) }
}

/**
 * 定位 Skill 归集在中央制品库中的同名记录。
 *
 * 归集名称已经由扫描和用户级发现流程规范化，本函数只接受中央 Skill，并按稳定的
 * [CentralArtifact.normalizedName] 精确关联；同名 MCP/Rule 不得参与三栏联动。
 *
 * @param artifacts 当前中央制品快照，可同时包含多种协议。
 * @param group 用户选中的 Skill 归集；为空表示左侧已清空选择。
 * @return 同名中央 Skill；不存在或 [group] 为空时返回 `null`。
 */
internal fun findCentralArtifactForSkillGroup(
    artifacts: List<CentralArtifact>,
    group: SkillLibrarySourceGroup?,
): CentralArtifact? {
    if (group == null) return null
    return artifacts.firstOrNull { artifact ->
        artifact.type == ArtifactType.SKILL && artifact.normalizedName == group.normalizedName
    }
}

/**
 * 制品库中需要二次确认的管理动作。
 *
 * DEACTIVATE 只取消当前 ACTIVE 并保留历史；REMOVE 会把快照移入回收区并删除制品元数据。
 */
private enum class ArtifactManagementAction {
    DEACTIVATE,
    REMOVE,
}

/**
 * 从项目扫描详情跳转到制品库的一次性导航请求。
 *
 * @property sequence 应用生命周期内单调递增的请求序号；即使连续点击同名制品也能触发新的副作用。
 * @property artifactType 目标制品类型，决定制品库切换到 Skill、MCP 或 Rule 页签。
 * @property artifactName 项目扫描结果中的制品名称；Skill 用于选中分组，Rule 用于预填项目发现查询。
 * @property projectName 发起导航的项目名称。MCP 使用它预填项目发现查询，以展示该项目内的全部
 * Server；旧调用未提供时回退到 [artifactName]，保持导航参数向后兼容。
 */
data class ArtifactLibraryNavigationRequest(
    val sequence: Long,
    val artifactType: ArtifactType,
    val artifactName: String,
    val projectName: String? = null,
)

/**
 * 解析项目 MCP 跳转到“项目发现”弹窗时的预填查询。
 *
 * MCP 扫描条目的制品名通常是配置文件或 Server 名，无法稳定代表来源项目；优先使用项目名称可让
 * 二级框一次展示该项目发现的全部 MCP。空白项目名视为缺失并回退制品名，兼容历史导航请求。
 *
 * @param request 必须是 MCP 导航请求；其它类型传入属于调用错误。
 * @return 非空白的项目名或兼容回退的制品名。
 */
internal fun mcpDiscoveryQueryForNavigation(request: ArtifactLibraryNavigationRequest): String {
    require(request.artifactType == ArtifactType.MCP) { "只有 MCP 导航请求可以生成 MCP 项目发现查询。" }
    return request.projectName?.trim()?.takeIf(String::isNotEmpty) ?: request.artifactName
}

/**
 * 展示项目 Skill 归集和 local 中央制品管理页面。
 *
 * 所有数据库与文件操作都切换到 IO 调度器；中央删除/停用和中部物理 Skill 移除都必须先生成实时
 * 影响或 Hash 计划并经过确认弹窗。Compose 本身不写项目/用户目录；只有用户明确确认“移除 Skill”
 * 后，才由专用应用服务通过备份、严格原子移动与审计协议修改被右击的单个物理目录。
 *
 * @param service 中央制品应用服务，负责只读查询、导入和经确认的管理动作。
 * @param skillScopedRemovalService 项目级/用户级 Skill 物理副本移除服务；负责来源复核、安全写盘与审计。
 * @param centralUserSyncService 用户级同步规划服务；本页面只使用其批量 MCP/Rule 内容检查，不在
 * 制品库页面直接写 Codex、Cursor 或 Claude 用户配置。
 * @param userEnvironmentService 用户级配置只读发现服务。扫描结果只保留在当前应用运行期，不进入
 * 项目扫描缓存或订阅；只有用户明确点击导入的 Skill/MCP/Rule 来源才由中央服务创建 Revision。
 * @param isActive 当前是否为侧栏正在展示的页面。重新激活时必须重读数据库缓存，因为保留宿主
 * 不会销毁并重建本页面，不能把上次进入时的内存快照当作当前项目现场。
 * @param projectScanCacheRevision 项目扫描缓存的应用内失效版本；每次变化都重新查询项目 Skill、
 * Rule 副本和中央制品，确保常驻页面不会继续显示刷新前的 SQLite 扫描快照。
 * @param navigationRequest 项目详情发来的一次性定位请求；为空表示普通侧栏导航。
 * @param onNavigationRequestConsumed 目标页签完成定位或打开发现弹窗后回传请求序号，防止重复执行。
 * @param onSyncRequested 用户点击 ACTIVE 中央制品“同步”后的导航回调；页面会先实时校验数据库状态
 * 和中央内容 Hash，只有仍可用时才传递最新制品身份，不在制品库创建订阅或写入项目文件。
 * @param onProjectSkillSyncRequested 用户右键具体项目 Skill 副本发起的精确导航回调；只传递
 * 已校验的中央 Skill 和扫描缓存中的项目 ID，由同步中心重读快照后构建草稿。
 */
/*
 * Compose 新手提示：本文件同样大量使用 `var xxx by remember { mutableStateOf(...) }` 来持有
 * “会随用户操作变化、并需要立即反映到界面上”的数据。当这些状态被重新赋值时，
 * Compose 会自动重新执行读取了它们的界面代码（重组），因此这里不需要任何手动刷新调用。
 * 三个面板（同名分组 → 项目副本 → 中央制品库）从左到右依次“下钻”，每一层的选中状态
 * 都会驱动下一层展示的数据，这也是声明式 UI 中常见的“状态自顶向下传递”写法。
 */
/** 用户级 MCP 导入在 envFile 决策窗口期间保留的已校验来源和短生命周期值计划。 */
private data class PendingUserMcpEnvImport(
    val source: UserConfigurationArtifact,
    val userHome: Path,
    val plan: McpEnvFileImportPlan,
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ArtifactLibraryScreen(
    service: CentralArtifactService,
    skillRepositoryService: SkillRepositoryService,
    centralUserSyncService: CentralUserConfigurationSyncService,
    mcpScopedRemovalService: McpScopedRemovalService,
    skillScopedRemovalService: SkillScopedRemovalService,
    mcpSyncPlanningService: McpSyncPlanningService,
    ruleSyncPlanningService: RuleSyncPlanningService,
    ruleSyncExecutionService: RuleSyncExecutionService,
    projectWorkspaceService: ProjectWorkspaceService,
    userEnvironmentService: UserEnvironmentDiscoveryService,
    isActive: Boolean = true,
    projectScanCacheRevision: Long,
    onProjectScanCacheChanged: () -> Unit,
    navigationRequest: ArtifactLibraryNavigationRequest?,
    initialSelectedType: ArtifactType = ArtifactType.SKILL,
    onSelectedTypeChanged: (ArtifactType) -> Unit = {},
    onNavigationRequestConsumed: (Long) -> Unit,
    onSyncRequested: (CentralArtifact) -> Unit,
    onProjectSkillSyncRequested: (CentralArtifact, String) -> Unit,
) {
    // 当前制品类型页签。三个类型均由惰性保留宿主保存内部输入、选择、滚动和弹窗草稿。
    var selectedType by remember { mutableStateOf(initialSelectedType) }

    /**
     * 更新制品库顶层页签并把最后界面位置报告给窗口生命周期。
     *
     * @param type 用户点击或跨页面定位请求指定的 SKILL、MCP、RULE 类型，不可为空。
     * @return 无返回值；只修改 Compose 导航状态并通知窗口层，正常退出时才持久化；不读取数据库、
     * 不写项目文件。
     */
    fun selectArtifactType(type: ArtifactType) {
        selectedType = type
        onSelectedTypeChanged(type)
    }
    // 项目 Skill 归集对比结果：按归一化名称分组，包含每组的全部项目副本和内容是否一致。
    var comparisons by remember { mutableStateOf<List<SkillComparisonGroup>>(emptyList()) }
    // 已解析的项目 Rule 副本；只包含正文长度、Overlay 和告警等安全结构，界面不执行规则正文。
    var ruleOccurrences by remember { mutableStateOf<List<RuleOccurrence>>(emptyList()) }
    // Rule 页签当前选择，使用“项目 + 路径 + Hash”标识，刷新后旧选择会自动失效。
    var selectedRuleKey by remember { mutableStateOf<String?>(null) }
    // local 命名空间下已导入的全部中央制品快照，驱动最右侧“local 中央制品库”面板。
    var artifacts by remember { mutableStateOf<List<CentralArtifact>>(emptyList()) }
    // 左侧“项目 Skill 归集”面板当前选中的分组名（归一化名称）；为 null 表示尚无分组或未选中。
    var selectedGroupName by remember { mutableStateOf<String?>(null) }
    // 右侧“中央制品库”面板当前选中的制品 ID；为 null 表示制品库为空或未选中。
    var selectedArtifactId by remember { mutableStateOf<String?>(null) }
    // 右侧中央 Skill 可能先于异步用户级扫描到达。点击发生在左侧分组尚未构建时，暂存其规范化
    // 名称，并在分组快照更新后重试联动；否则相同操作会因点击时机不同而偶发定位失败。
    var pendingCentralSkillGroupName by remember { mutableStateOf<String?>(null) }
    // 显式联动请求序号用于处理“再次点击已经选中的条目”：即使名称/ID 没变，另一侧也必须重新
    // 清除遮挡目标的搜索或筛选并滚动定位。序号只属于当前 Composition，不持久化、不参与业务数据。
    var skillGroupRevealRequest by remember { mutableStateOf(0L) }
    var centralSkillRevealRequest by remember { mutableStateOf(0L) }
    // 当前选中制品的历史 Revision 列表，随 selectedArtifactId 变化而重新查询。
    var revisions by remember { mutableStateOf<List<ArtifactRevision>>(emptyList()) }
    // 是否有后台任务正在执行；为 true 时禁用可能重复触发相同请求的按钮。
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // 非空表示某条中央制品正在执行同步导航前校验。MCP/Rule 子页面各自持有忙碌状态，根级 ID 仍需
    // 阻止用户连续点击让同一旧对象并发发出多个校验与导航请求。
    var validatingSyncArtifactId by remember { mutableStateOf<String?>(null) }
    // 非 null 时表示“停用/移除确认”弹窗处于打开状态，记录用户点击的是哪一种管理动作。
    var pendingAction by remember { mutableStateOf<ArtifactManagementAction?>(null) }
    // 与 pendingAction 配套，保存服务层实时查询到的关联影响（Revision 数、订阅数），
    // 用于在确认弹窗中展示“这次操作会影响多少数据”，避免用户凭旧数据做决定。
    var pendingImpact by remember { mutableStateOf<ArtifactRemovalImpact?>(null) }
    // 用户在“全部副本”面板勾选的项目级/用户级副本标识。子页签切换不清空选择，使用户可以跨
    // 用户级和项目级批量处理；列表前两项顺序仍决定 Diff 左右位置。
    var selectedOccurrenceKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    // 非 null 时表示 Skill 物理副本差异弹窗已打开，来源保留真实项目/用户作用域。
    var pendingVariantComparison by remember { mutableStateOf<SkillVariantComparison?>(null) }
    // 同名中央 Skill 内容不同时，导入服务在零写入阶段返回 Diff 证据；只有本状态中的来源可携带
    // 对应一次性授权重试。关闭弹窗会同时丢弃证据与授权机会。
    var pendingSkillImportConfirmation by remember { mutableStateOf<PendingSkillImportConfirmation?>(null) }
    // 中部副本行右键“移除 Skill”会按右击行与当前勾选项生成批量路径/Hash 计划；计划不包含文件正文。
    var pendingSkillRemoval by remember { mutableStateOf<SkillScopedRemovalBatchPlan?>(null) }
    // 非空时打开中央 Skill 多文件编辑器；草稿携带整个工作目录 Hash 供统一保存时并发校验。
    var pendingSkillEditDraft by remember { mutableStateOf<CentralSkillEditDraft?>(null) }
    var skillEditorSaving by remember { mutableStateOf(false) }
    var skillEditorError by remember { mutableStateOf<String?>(null) }
    // Skill 三栏宽度只属于当前运行期的界面现场；切换制品类型后由保留宿主继续保存，不写入数据库。
    var skillPanelFractions by remember { mutableStateOf(SkillPanelFractions.Default) }
    // 直接导入成功后记住来源父目录，下一次原生选择器从同一区域开始；仅保留在当前进程内，
    // 不把用户浏览路径写入 SQLite 或普通日志。
    var skillImportInitialDirectory by remember { mutableStateOf<Path?>(null) }
    // 主页面只保留一个“导入”按钮；点击后由独立弹窗承载拖放和原生文件/目录选择。
    var skillImportDialogVisible by remember { mutableStateOf(false) }
    // 仓库管理使用独立窗口；远程快照只在该窗口运行期存活，关闭后不进入页面持久状态或 SQLite。
    var skillRepositoryDialogVisible by remember { mutableStateOf(false) }
    // 拖放格式或数量错误显示在导入弹窗内部，避免被模态窗口遮住后用户看不到失败原因。
    var skillImportDialogError by remember { mutableStateOf<String?>(null) }
    // 桌面文件进入弹窗投放区时提供即时高亮；离开、放下或会话结束后必须恢复，避免残留伪状态。
    var skillImportDragActive by remember { mutableStateOf(false) }
    // 拖动事件提供物理像素位移，需要用三栏容器实时像素宽度换算为与 DPI 无关的归一化占比。
    var skillPanelLayoutWidthPx by remember { mutableStateOf(0) }
    // 首次中央快照加载完成前不能消费 Skill 导航，否则空列表会让请求在数据到达前丢失。
    var initialSnapshotLoaded by remember { mutableStateOf(false) }
    // 用户环境不属于项目扫描缓存；制品库单独保留一次运行期快照，并通过逻辑分组后供三个页签共用。
    var userEnvironmentSnapshot by remember { mutableStateOf<UserEnvironmentScanResult?>(null) }
    var userConfigurationGroups by remember {
        mutableStateOf<List<UserConfigurationArtifactGroup>>(emptyList())
    }
    // 用户级导入窗口按“中央规范化名称 + 工具”判断当前物理来源是否已经与 ACTIVE 内容一致。
    // Hash 只在应用服务内部比较，Compose 状态仅保存枚举结论，避免把配置指纹带入界面树。
    var mcpUserSyncStatesByNormalizedName by remember {
        mutableStateOf<Map<String, Map<ToolType, CentralUserMcpSyncState>>>(emptyMap())
    }
    // Rule 使用目标渲染后的正文与协议辅助文件状态，不能用用户物理文件 Hash 对比中央 canonical Hash。
    var ruleUserSyncTargetsByNormalizedName by remember {
        mutableStateOf<Map<String, Map<ToolType, CentralUserRuleSyncTarget>>>(emptyMap())
    }
    // 用户级来源正文只在显式查看窗口存活；关闭窗口后释放，不进入扫描快照或普通页面消息。
    var userMcpSourcePreview by remember { mutableStateOf<McpSourceFilePreview?>(null) }
    // 用户级中央对比仅保存应用服务生成的脱敏字段摘要；关闭窗口后立即释放。
    var userMcpCentralComparison by remember { mutableStateOf<McpCentralComparisonPresentation?>(null) }
    var userMcpSourceActionMessage by remember { mutableStateOf<String?>(null) }
    // 用户级发现二级窗口使用独立错误状态，避免 envFile 读取、注册表补偿或来源操作失败落到被遮挡的主页面。
    var userMcpSourceErrorMessage by remember { mutableStateOf<String?>(null) }
    // 用户级 Cursor envFile 的实际值只在这个短生命周期计划中存在；取消或确认后立即释放。
    var pendingUserMcpEnvImport by remember { mutableStateOf<PendingUserMcpEnvImport?>(null) }
    // 用户级 Rule 正文与中央对比只在显式窗口存活；关闭后释放，不进入扫描快照或 SQLite。
    var userRuleSourcePreview by remember { mutableStateOf<RuleSourceFilePreview?>(null) }
    var userRuleCentralComparison by remember { mutableStateOf<RuleCentralComparison?>(null) }
    // 非空表示正在查看该类型的用户级发现；弹窗刷新只重扫用户目录，不触发项目扫描或中央刷新。
    var visibleUserDiscoveryType by remember { mutableStateOf<ArtifactType?>(null) }
    var userEnvironmentRefreshing by remember { mutableStateOf(false) }
    // 用户级 MCP 在根级弹窗中导入，MCP 子页保留自己的列表状态；成功后递增版本显式通知子页重载。
    var mcpLibraryRefreshRevision by remember { mutableStateOf(0L) }
    val coroutineScope = rememberCoroutineScope()

    /**
     * 重新读取页面快照并尽量保持当前选择；被删除或不存在的选择会回退到第一个制品。
     * preferredArtifactId 为 null 时明确采用第一个制品，空库则清空 Revision 列表。
     */
    suspend fun reload(preferredArtifactId: String? = selectedArtifactId) {
        val snapshot = withContext(Dispatchers.IO) {
            Triple(service.listSkillComparisons(), service.listRuleOccurrences(), service.listLocalArtifacts())
        }
        comparisons = snapshot.first
        ruleOccurrences = snapshot.second
        artifacts = snapshot.third
        val visibleArtifacts = artifacts.filter { it.type == selectedType }
        val selectedArtifact = visibleArtifacts.firstOrNull { it.id == preferredArtifactId } ?: visibleArtifacts.firstOrNull()
        selectedArtifactId = selectedArtifact?.id
        revisions = selectedArtifact?.let {
            withContext(Dispatchers.IO) { service.listRevisions(it.id) }
        }.orEmpty()
    }

    /**
     * 重新计算用户级 MCP 与中央 ACTIVE 的名称级状态映射。
     *
     * 中央查询和三个用户配置的解析都固定在 IO 调度器；检查失败时保留上一份成功状态，避免短暂
     * 文件占用把原本已置灰的“已同步”按钮错误恢复为可点击。该函数不写任何用户或中央文件。
     */
    suspend fun reloadMcpUserSyncStates() {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val inspected = centralUserSyncService.inspectMcpUserSyncStates()
                val normalizedNamesById = service.listLocalArtifacts()
                    .filter { artifact -> artifact.type == ArtifactType.MCP }
                    .associate { artifact -> artifact.id to artifact.normalizedName }
                inspected.statesByArtifact.mapNotNull { (artifactId, states) ->
                    normalizedNamesById[artifactId]?.let { normalizedName -> normalizedName to states }
                }.toMap()
            }
        }
        loaded.onSuccess { states -> mcpUserSyncStatesByNormalizedName = states }
    }

    /**
     * 重新计算用户级 Rule 与中央 ACTIVE 的名称级协议状态映射。
     *
     * 状态来自生产 Rule 规划器的目标渲染结果，Codex Guidance/AGENTS、Cursor 插件和 Claude 文件均
     * 按各自协议比较；Compose 只保存枚举结论，不把正文或 Hash 带入页面状态。
     */
    suspend fun reloadRuleUserSyncStates() {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val inspected = centralUserSyncService.inspectRuleUserSyncStates()
                val normalizedNamesById = service.listLocalArtifacts()
                    .filter { artifact -> artifact.type == ArtifactType.RULE }
                    .associate { artifact -> artifact.id to artifact.normalizedName }
                inspected.targetsByArtifact.mapNotNull { (artifactId, targets) ->
                    normalizedNamesById[artifactId]?.let { normalizedName -> normalizedName to targets }
                }.toMap()
            }
        }
        loaded.onSuccess { targets -> ruleUserSyncTargetsByNormalizedName = targets }
    }

    /**
     * 重新扫描用户级标准位置并更新三个制品页签共用的逻辑分组。
     *
     * 扫描服务只读当前用户目录；MCP 仅返回 Server 级安全摘要，不能在这里计算整文件 Hash。失败时
     * 保留上一份成功快照并把原因展示在制品库顶层，避免瞬时权限问题让已展示内容突然清空。
     */
    suspend fun reloadUserEnvironment() {
        val snapshot = withContext(Dispatchers.IO) { userEnvironmentService.scan() }
        userEnvironmentSnapshot = snapshot
        userConfigurationGroups = UserConfigurationGroupingService.group(snapshot.artifacts)
        reloadMcpUserSyncStates()
        reloadRuleUserSyncStates()
    }

    /**
     * 从任一页签打开用户级发现窗口。
     *
     * 页面激活时已经扫描过一次，因此普通打开立即使用同一快照；窗口中的“重新扫描”才执行额外 IO。
     */
    fun openUserDiscovery(type: ArtifactType) {
        if (type == ArtifactType.MCP || type == ArtifactType.RULE) {
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
        }
        visibleUserDiscoveryType = type
    }

    /** 在用户级发现窗口内显式刷新，只影响运行期快照，不写用户、项目或中央目录。 */
    fun refreshUserEnvironment() {
        if (userEnvironmentRefreshing) return
        coroutineScope.launch {
            userEnvironmentRefreshing = true
            userMcpSourceErrorMessage = null
            runCatching { reloadUserEnvironment() }
                .onFailure { error -> userMcpSourceErrorMessage = error.message ?: "扫描用户级配置失败。" }
            userEnvironmentRefreshing = false
        }
    }

    /*
     * 管理按钮只发起影响查询，不立即修改数据。读取成功后才展示确认弹窗，确保用户看到的
     * Revision 和订阅数量来自操作前的最新数据库状态。
     */
    fun requestManagementAction(action: ArtifactManagementAction, artifactId: String) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.getRemovalImpact(artifactId) }
            }.onSuccess { impact ->
                pendingAction = action
                pendingImpact = impact
            }.onFailure { error ->
                errorMessage = error.message ?: "读取中央制品影响失败。"
            }
            isBusy = false
        }
    }

    /**
     * 实时校验中央制品后才发出一次性同步导航。
     *
     * 校验在 IO 调度器中重新读取 SQLite 和中央文件；失败时保持当前页面并显示原因。成功回调使用
     * 服务返回的最新对象，避免把已经停用、移除或切换 ACTIVE Revision 的旧 Compose 状态传给同步
     * 中心。该函数本身不会创建订阅、计划或项目文件。
     */
    fun requestValidatedSync(artifact: CentralArtifact) {
        if (validatingSyncArtifactId != null) return
        coroutineScope.launch {
            validatingSyncArtifactId = artifact.id
            isBusy = true
            statusMessage = null
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.validateArtifactForSyncNavigation(artifact.id, artifact.type)
                }
            }.onSuccess { currentArtifact ->
                onSyncRequested(currentArtifact)
            }.onFailure { error ->
                errorMessage = error.message ?: "中央制品同步前校验失败，请刷新制品库后重试。"
            }
            isBusy = false
            validatingSyncArtifactId = null
        }
    }

    /**
     * 从具体项目 Skill 副本右键菜单发起一次定向编排导航。
     *
     * @param source 被右击的项目副本；其 projectId 只用作跳转范围，不被当作同步授权。
     * @param artifact 当前同名中央 Skill；必须存在 ACTIVE Revision 才允许导航。
     *
     * 中央制品会在 IO 线程内再次校验；同步中心随后还会重读项目与副本关系，因此本入口
     * 只生成可撤销的页面草稿，不创建订阅、不生成计划也不写项目目录。
     */
    fun requestValidatedProjectSkillSync(
        source: SkillVariantSource.Project,
        artifact: CentralArtifact?,
    ) {
        if (artifact?.activeVersionId == null) {
            errorMessage = "当前 Skill 尚无可同步的中央 ACTIVE 版本。"
            return
        }
        if (validatingSyncArtifactId != null) return
        coroutineScope.launch {
            validatingSyncArtifactId = artifact.id
            isBusy = true
            statusMessage = null
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.validateArtifactForSyncNavigation(artifact.id, ArtifactType.SKILL)
                }
            }.onSuccess { currentArtifact ->
                onProjectSkillSyncRequested(currentArtifact, source.occurrence.projectId)
            }.onFailure { error ->
                errorMessage = error.message ?: "中央 Skill 同步前校验失败，请刷新制品库后重试。"
            }
            isBusy = false
            validatingSyncArtifactId = null
        }
    }

    /**
     * 导入用户明确选择的项目副本，并统一处理忙碌状态、刷新和结果消息。
     * 对比弹窗与项目副本列表复用该入口，确保两处导入具有相同的实时 Hash 校验语义。
     */
    fun importOccurrence(
        occurrence: SkillOccurrence,
        approval: SkillCentralImportApproval? = null,
    ) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.importLocalSkill(occurrence, approval) }
            }.onSuccess { result ->
                reload(result.artifact.id)
                statusMessage = when (result.change) {
                    ArtifactImportChange.CREATED_REVISION ->
                        "${result.artifact.name} 已导入为 r${result.revision.catalogRevision} 并激活。"
                    ArtifactImportChange.REACTIVATED_REVISION ->
                        "已重新激活 ${result.artifact.name} 的 r${result.revision.catalogRevision}。"
                    ArtifactImportChange.NO_CHANGE ->
                        "${result.artifact.name} 与当前生效 Revision 内容一致，无需新增版本。"
                }
            }.onFailure { error ->
                if (error is SkillCentralImportConfirmationRequired) {
                    pendingSkillImportConfirmation = PendingSkillImportConfirmation(
                        conflict = error.conflict,
                        request = PendingSkillImportRequest.Project(occurrence),
                    )
                } else {
                    errorMessage = error.message ?: "导入中央 Skill 失败。"
                }
            }
            isBusy = false
        }
    }

    /**
     * 导入当前用户环境快照中的一个 Skill 物理来源。
     *
     * UI 只传递来源引用和生成该快照的用户主目录；应用服务会重新验证目录边界、链接、`SKILL.md`
     * 结构以及实时 Hash。成功后重载中央 Revision，但不会修改用户级目录或创建项目订阅。
     */
    fun importUserSkill(
        source: UserConfigurationArtifact,
        approval: SkillCentralImportApproval? = null,
    ) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            errorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.importUserSkill(source, userHome, approval) }
            }.onSuccess { result ->
                reload(result.artifact.id)
                statusMessage = when (result.change) {
                    ArtifactImportChange.CREATED_REVISION ->
                        "${result.artifact.name} 已从用户级 Skill 导入为 r${result.revision.catalogRevision} 并激活。"
                    ArtifactImportChange.REACTIVATED_REVISION ->
                        "已从用户级 Skill 重新激活 ${result.artifact.name} 的 r${result.revision.catalogRevision}。"
                    ArtifactImportChange.NO_CHANGE ->
                        "${result.artifact.name} 与中央生效 Revision 一致，无需新增版本。"
                }
            }.onFailure { error ->
                if (error is SkillCentralImportConfirmationRequired) {
                    pendingSkillImportConfirmation = PendingSkillImportConfirmation(
                        conflict = error.conflict,
                        request = PendingSkillImportRequest.User(source, userHome),
                    )
                } else {
                    errorMessage = error.message ?: "导入用户级 Skill 失败。"
                }
            }
            isBusy = false
        }
    }

    /**
     * 从用户级发现窗口导入一个明确选择的 MCP 物理来源。
     *
     * 用户配置文件可能同时包含多个 Server；UI 传递的是“工具 + 标准路径 + Server 名称”引用，
     * 应用服务会重新解析当前共享文件并只保存目标 Server。环境变量引用只保存变量名，
     * 实际值始终由 Codex、Cursor 或 Claude 进程的运行环境提供，应用不会读取并另行托管。
     */
    fun performUserMcpImport(
        source: UserConfigurationArtifact,
        userHome: Path,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ) {
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            try {
                runCatching {
                    withContext(Dispatchers.IO) {
                        service.importUserMcp(source, userHome, envFileChoices)
                    }
                }.onSuccess { result ->
                    reload(result.artifact.id)
                    reloadMcpUserSyncStates()
                    mcpLibraryRefreshRevision += 1
                    val message = when (result.change) {
                        ArtifactImportChange.CREATED_REVISION ->
                            "${result.artifact.name} 已从用户级 MCP 导入为 r${result.revision.catalogRevision} 并激活。"
                        ArtifactImportChange.REACTIVATED_REVISION ->
                            "已从用户级 MCP 重新激活 ${result.artifact.name} 的 r${result.revision.catalogRevision}。"
                        ArtifactImportChange.NO_CHANGE ->
                            "${result.artifact.name} 与中央生效 Revision 一致，无需新增版本。"
                    }
                    statusMessage = message
                    userMcpSourceActionMessage = message
                }.onFailure { error ->
                    // 包括环境变量补偿失败在内的异常必须留在用户级发现窗口，不能落到主应用背后。
                    userMcpSourceErrorMessage = error.message ?: "导入用户级 MCP 失败。"
                }
            } finally {
                isBusy = false
            }
        }
    }

    /** 用户级导入先读取 dotenv 交互计划，确认前不改中央库或 Windows 用户变量。 */
    fun importUserMcp(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.prepareUserMcpEnvFileImport(source, userHome) }
            }.onSuccess { plan ->
                if (plan != null && plan.variables.isNotEmpty()) {
                    pendingUserMcpEnvImport = PendingUserMcpEnvImport(source, userHome, plan)
                } else {
                    performUserMcpImport(source, userHome)
                }
            }.onFailure { error -> userMcpSourceErrorMessage = error.message ?: "读取 Cursor envFile 失败。" }
            isBusy = false
        }
    }

    /** 打开用户级 MCP 标准配置所在文件夹；应用服务会重新校验用户目录边界和工具入口。 */
    fun openUserMcpSourceFolder(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.openUserMcpSourceFolder(source, userHome) }
            }.onSuccess { opened ->
                userMcpSourceActionMessage = "已打开 MCP 来源文件夹：$opened"
            }.onFailure { error ->
                userMcpSourceErrorMessage = error.message ?: "打开用户级 MCP 来源文件夹失败。"
            }
            isBusy = false
        }
    }

    /** 查看用户级 MCP 共享配置的有界只读正文；内容只保存到当前预览窗口状态。 */
    fun viewUserMcpSource(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.loadUserMcpSourcePreview(source, userHome) }
            }.onSuccess { preview ->
                userMcpSourcePreview = preview
            }.onFailure { error ->
                userMcpSourceErrorMessage = error.message ?: "读取用户级 MCP 来源失败。"
            }
            isBusy = false
        }
    }

    /**
     * 对比用户级发现二级框中明确选择的物理来源与同名中央 ACTIVE MCP。
     *
     * 用户 MCP 扫描不持久化整文件 Hash，因此应用服务在每次点击时重新验证标准用户入口并解析实时
     * Server；中央 ACTIVE 也按名称重新读取。窗口只接收脱敏字段差异，不保存共享文件正文。
     */
    fun compareUserMcpSourceWithCentral(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.compareUserMcpWithCentral(source, userHome) }
            }.onSuccess { comparison ->
                userMcpCentralComparison = McpCentralComparisonPresentation(
                    sourceName = source.name,
                    sourceLabel = "用户级：${source.tools.sortedBy(ToolType::ordinal).joinToString(" / ") { it.displayName }}",
                    sourcePath = source.path,
                    centralName = source.name,
                    differences = comparison.differences,
                    sourceCanonicalText = comparison.sourceCanonicalText,
                    centralCanonicalText = comparison.centralCanonicalText,
                )
            }.onFailure { error ->
                userMcpSourceErrorMessage = error.message ?: "对比用户级 MCP 与中央制品库失败。"
            }
            isBusy = false
        }
    }

    /** 打开用户级 Rule 标准来源文件夹；应用服务会通过一次新扫描证明来源身份。 */
    fun openUserRuleSourceFolder(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.openUserRuleSourceFolder(source, userHome) } }
                .onSuccess { path -> userMcpSourceActionMessage = "已打开 Rule 来源文件夹：$path" }
                .onFailure { error -> userMcpSourceErrorMessage = error.message ?: "打开用户级 Rule 文件夹失败。" }
            isBusy = false
        }
    }

    /** 查看用户级 Rule 的严格 UTF-8 有界正文；UI 不直接访问用户目录。 */
    fun viewUserRuleSource(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.loadUserRuleSourcePreview(source, userHome) } }
                .onSuccess { preview -> userRuleSourcePreview = preview }
                .onFailure { error -> userMcpSourceErrorMessage = error.message ?: "读取用户级 Rule 失败。" }
            isBusy = false
        }
    }

    /** 对比明确用户级物理 Rule 与同名中央 ACTIVE；方向固定为用户当前值到中央期望值。 */
    fun compareUserRuleSourceWithCentral(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.compareUserRuleWithCentral(source, userHome) } }
                .onSuccess { comparison -> userRuleCentralComparison = comparison }
                .onFailure { error -> userMcpSourceErrorMessage = error.message ?: "对比用户级 Rule 与中央制品库失败。" }
            isBusy = false
        }
    }

    /**
     * 从用户级发现二级框导入一个明确的 Rule 文件。
     *
     * UI 只传递当前扫描快照中的来源引用；应用服务会重新扫描标准用户位置、复核实时指纹并按来源
     * 工具解析，成功后只刷新中央 Rule 与当前二级框消息，不修改原用户文件或创建项目关系。
     */
    fun importUserRule(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            userMcpSourceErrorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            userMcpSourceActionMessage = null
            userMcpSourceErrorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.importUserRule(source, userHome) } }
                .onSuccess { result ->
                    reload(result.artifact.id)
                    reloadRuleUserSyncStates()
                    val message = when (result.change) {
                        ArtifactImportChange.CREATED_REVISION ->
                            "${result.artifact.name} 已从用户级 Rule 导入为 r${result.revision.catalogRevision} 并激活。"
                        ArtifactImportChange.REACTIVATED_REVISION ->
                            "已从用户级 Rule 重新激活 ${result.artifact.name} 的 r${result.revision.catalogRevision}。"
                        ArtifactImportChange.NO_CHANGE ->
                            "${result.artifact.name} 与中央生效 Rule Revision 一致，无需新增版本。"
                    }
                    statusMessage = message
                    userMcpSourceActionMessage = message
                }
                .onFailure { error ->
                    userMcpSourceErrorMessage = error.message ?: "导入用户级 Rule 失败。"
                }
            isBusy = false
        }
    }

    /**
     * 导入用户选中的 Rule 副本；服务层会再次验证缓存与实时 Hash，并只写应用中央仓库。
     * 成功后切换右侧选中项到本次中央 Rule，便于立即查看 Revision 历史。
     */
    fun importRuleOccurrence(occurrence: RuleOccurrence) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.importLocalRule(occurrence) }
            }.onSuccess { result ->
                reload(result.artifact.id)
                statusMessage = when (result.change) {
                    ArtifactImportChange.CREATED_REVISION ->
                        "${result.artifact.name} 已导入为 Rule r${result.revision.catalogRevision} 并激活。"
                    ArtifactImportChange.REACTIVATED_REVISION ->
                        "已重新激活 ${result.artifact.name} 的 Rule r${result.revision.catalogRevision}。"
                    ArtifactImportChange.NO_CHANGE ->
                        "${result.artifact.name} 与当前生效 Rule Revision 内容一致，无需新增版本。"
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "导入中央 Rule 失败。"
            }
            isBusy = false
        }
    }

    /**
     * 对两个已经明确左右位置的 Skill 来源打开统一 Diff。
     *
     * 该入口同时服务“对比所选”和右键“对比中央版本库”。用户级路径不会被转换成项目副本；
     * 应用服务会按来源类型分别复核项目缓存、用户目录边界或中央 ACTIVE Revision 的实时 Hash。
     */
    fun compareSkillSources(left: SkillVariantSource, right: SkillVariantSource) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            errorMessage = "用户环境快照尚未加载，请先重新扫描。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.compareSkillSources(left, right, userHome)
                }
            }.onSuccess { comparison ->
                pendingVariantComparison = comparison
            }.onFailure { error ->
                errorMessage = error.message ?: "比较 Skill 副本失败。"
            }
            isBusy = false
        }
    }

    /** 校验“对比所选”的数量语义后，保留勾选顺序作为 Diff 左右位置。 */
    fun compareSelectedOccurrences(selected: List<SkillVariantSource>) {
        when {
            selected.size < 2 -> {
                errorMessage = "请先主动勾选两个 Skill 副本。"
                return
            }
            selected.size > 2 -> {
                errorMessage = "一次只能对比两个 Skill 副本，当前已勾选 ${selected.size} 个，请先取消多余项。"
                return
            }
        }
        compareSkillSources(selected[0], selected[1])
    }

    /**
     * 将右键选中的用户级或项目级副本放在左侧，把同名中央 ACTIVE 版本放在右侧。
     * 中央来源只参与只读 Diff；弹窗不会为它提供“导入中央”按钮。
     */
    fun compareSourceWithCentral(source: SkillVariantSource, artifact: CentralArtifact?) {
        if (artifact?.activeVersionId == null || artifact.workingPath == null || artifact.activeContentHash == null) {
            errorMessage = "当前 Skill 尚无可对比的中央 ACTIVE 版本。"
            return
        }
        compareSkillSources(source, SkillVariantSource.Central(artifact))
    }

    /** 在 IO 调度器启动系统文件管理器，并把无法打开的原因反馈到当前页面。 */
    fun openOccurrenceFolder(occurrence: SkillOccurrence) {
        coroutineScope.launch {
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.openSkillFolder(occurrence) }
            }.onSuccess { folder ->
                statusMessage = "已打开本地文件夹：$folder"
            }.onFailure { error ->
                errorMessage = error.message ?: "打开本地文件夹失败。"
            }
        }
    }

    /**
     * 为被右击的项目级或用户级 Skill 生成短生命周期移除计划。
     *
     * 应用服务会重新建立项目扫描缓存或用户标准目录身份并复核实时 Hash；这里只负责打开确认框，
     * 不直接访问文件系统，也不把右键前的普通选中项误当成操作对象。
     */
    fun requestSkillRemoval(sources: List<SkillVariantSource>) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            statusMessage = null
            runCatching {
                withContext(Dispatchers.IO) { skillScopedRemovalService.planRemovals(sources) }
            }.onSuccess { plan ->
                pendingSkillRemoval = plan
            }.onFailure { error ->
                errorMessage = error.message ?: "无法准备 Skill 移除。"
            }
            isBusy = false
        }
    }

    /**
     * 在系统文件管理器中打开当前中央 Skill 的平铺工作目录。
     *
     * 该入口用于新增、删除文件以及维护二进制或超大资源；已有安全文本可由应用内编辑器处理。
     * 文件管理器启动在 IO 调度器执行，失败只反馈安全错误，不修改当前选择、Revision 或项目内容。
     */
    fun openCentralSkillFolder(artifact: CentralArtifact) {
        coroutineScope.launch {
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.openCentralSkillFolder(artifact.id)
                }
            }.onSuccess { folder ->
                statusMessage = "已打开中央 Skill 工作目录：$folder"
            }.onFailure { error ->
                errorMessage = error.message ?: "打开中央 Skill 工作目录失败。"
            }
        }
    }

    /**
     * 从应用服务加载当前中央 Skill 的一致性编辑快照。
     *
     * UI 不直接读取文件；服务会校验 local/Skill 身份、工作目录边界和链接，并只加载安全的 UTF-8
     * 文本。加载失败保持当前列表和 Revision 选择不变。
     */
    fun openCentralSkillEditor(artifact: CentralArtifact) {
        coroutineScope.launch {
            isBusy = true
            skillEditorError = null
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.loadCentralSkillEditDraft(artifact.id) }
            }.onSuccess { draft ->
                pendingSkillEditDraft = draft
            }.onFailure { error ->
                errorMessage = error.message ?: "加载中央 Skill 编辑内容失败。"
            }
            isBusy = false
        }
    }

    /**
     * 保存编辑器中全部可编辑文件的完整正文，并用服务返回的结果刷新中央列表与 Revision 历史。
     *
     * 应用服务负责目录 Hash 并发门、目录级严格原子替换、失败回滚和 rN 登记；UI 只提交服务已
     * 返回的相对路径集合。失败时编辑窗口保持打开，避免用户输入丢失。
     */
    fun saveCentralSkillEditor(draft: CentralSkillEditDraft, contents: Map<String, String>) {
        coroutineScope.launch {
            skillEditorSaving = true
            isBusy = true
            skillEditorError = null
            runCatching {
                withContext(Dispatchers.IO) { service.saveCentralSkillFiles(draft, contents) }
            }.onSuccess { result ->
                reload(result.artifact.id)
                pendingSkillEditDraft = null
                statusMessage = when (result.change) {
                    ArtifactImportChange.CREATED_REVISION ->
                        "${result.artifact.name} 已保存为 r${result.revision.catalogRevision} 并激活。"
                    ArtifactImportChange.REACTIVATED_REVISION ->
                        "${result.artifact.name} 已重新激活历史 r${result.revision.catalogRevision}。"
                    ArtifactImportChange.NO_CHANGE ->
                        "${result.artifact.name} 内容未变化，无需新增 Revision。"
                }
            }.onFailure { error ->
                skillEditorError = error.message ?: "保存中央 Skill 失败。"
            }
            isBusy = false
            skillEditorSaving = false
        }
    }

    /**
     * 扫描平铺中央 Skill 工作目录并刷新列表。
     *
     * 服务按目录隔离失败且只在内容 Hash 变化时创建 rN；已登记目录被明确删除时还会安全回收中央
     * 历史并清理 SQLite 关系。UI 在完成后保留有效的新建/更新制品选择，并把失败目录以安全摘要
     * 展示。该动作不会写任何微服务项目；只有被移除中央 Skill 的订阅元数据会随制品级联清理。
     */
    fun refreshCentralSkillDirectory() {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            statusMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.refreshLocalSkillDirectory() }
            }.onSuccess { result ->
                reload(result.preferredArtifactId ?: selectedArtifactId)
                statusMessage = buildString {
                    append("中央目录刷新完成：扫描 ${result.scannedCount} 个")
                    append("，新增 ${result.createdArtifactCount} 个制品")
                    append("，新增 ${result.createdRevisionCount} 个 Revision")
                    append("，重新激活 ${result.reactivatedRevisionCount} 个")
                    append("，未变化 ${result.unchangedCount} 个")
                    append("，清理已移除 ${result.removedArtifactCount} 个")
                    append("。")
                }
                if (result.issues.isNotEmpty()) {
                    val visibleIssues = result.issues.take(3).joinToString("；") { issue ->
                        "${issue.path.fileName}: ${issue.message}"
                    }
                    val remaining = result.issues.size - 3
                    errorMessage = if (remaining > 0) "$visibleIssues；另有 $remaining 个问题。" else visibleIssues
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "刷新中央 Skill 目录失败。"
            }
            isBusy = false
        }
    }

    /**
     * 执行项目页同款“全部刷新”，并在完成后重载 Skill 归集和中央列表。
     *
     * 该入口专门服务刷新按钮右侧下拉项：它只调用 [ProjectWorkspaceService.refreshAll] 更新项目扫描
     * 缓存，不扫描中央 Skill 工作目录，也不写任何项目副本。成功刷新至少一个项目时通知其它保留页签
     * 缓存失效，使 MCP、Rule 和同步中心随后都能读取最新扫描结果。
     */
    fun refreshAllProjectsFromSkillLibrary() {
        if (isBusy) return
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            statusMessage = null
            runCatching {
                withContext(Dispatchers.IO) { projectWorkspaceService.refreshAll() }
            }.onSuccess { result ->
                if (result.refreshedCount > 0) {
                    onProjectScanCacheChanged()
                }
                reload(selectedArtifactId)
                statusMessage = artifactProjectRefreshAllMessage(result, "Skill")
            }.onFailure { error ->
                errorMessage = error.message ?: "项目-全部刷新失败。"
            }
            isBusy = false
        }
    }

    /**
     * 导入由原生选择器或桌面拖放明确提供的单个 Skill 文件夹/ZIP。
     *
     * @param selectedPath 规范化前的用户选择路径，不可空；接受真实目录、ZIP，或 Skill 内任意普通文件。
     * 普通文件先定位最近的 `SKILL.md` 根；目录和 ZIP 再分别交给应用服务的安全入口。UI 不自行解包、
     * 复制或写中央目录。失败只更新页面消息；
     * 成功后重新读取中央列表并选中新建、复用或重新激活的制品。忙碌期间调用会被忽略，避免并发导入。
     */
    fun importCentralSkillSource(
        selectedPath: Path,
        approval: SkillCentralImportApproval? = null,
    ) {
        if (isBusy) return
        val selected = selectedPath.toAbsolutePath().normalize()
        val resolvedSource = resolveSkillImportSelection(selected)
        if (resolvedSource == null) {
            val message = "请选择 ZIP，或选择一个位于 Skill 目录中的普通文件。"
            if (skillImportDialogVisible) skillImportDialogError = message else errorMessage = message
            return
        }
        val source = resolvedSource.sourcePath
        val isDirectory = resolvedSource.kind == SkillImportSelectionKind.DIRECTORY
        // 来源已通过轻量类型检查后立即关闭模态窗口；耗时结构、Hash 和中央写入在主页面忙碌态执行。
        skillImportDialogVisible = false
        skillImportDialogError = null
        skillImportDragActive = false
        skillImportInitialDirectory = selected.parent
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            statusMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    if (isDirectory) {
                        service.importSkillDirectory(source, approval)
                    } else {
                        service.importSkillZip(source, approval)
                    }
                }
            }.onSuccess { result ->
                reload(result.artifact.id)
                val sourceLabel = if (isDirectory) "文件夹" else "ZIP"
                statusMessage = when (result.change) {
                    ArtifactImportChange.CREATED_REVISION ->
                        "${result.artifact.name} 已从$sourceLabel 导入中央制品库，当前为 r${result.revision.catalogRevision}。"
                    ArtifactImportChange.REACTIVATED_REVISION ->
                        "${result.artifact.name} 已从$sourceLabel 重新激活中央历史 r${result.revision.catalogRevision}。"
                    ArtifactImportChange.NO_CHANGE ->
                        "${result.artifact.name} 与中央当前版本一致，无需新增 Revision。"
                }
            }.onFailure { error ->
                if (error is SkillCentralImportConfirmationRequired) {
                    pendingSkillImportConfirmation = PendingSkillImportConfirmation(
                        conflict = error.conflict,
                        request = PendingSkillImportRequest.LocalSelection(source, isDirectory),
                    )
                } else {
                    errorMessage = error.message ?: "导入中央 Skill 失败。"
                }
            }
            isBusy = false
        }
    }

    /** 打开 Windows/macOS 原生“所有文件”窗口，并把用户确认的文件交给统一导入分发。 */
    fun chooseAndImportCentralSkillFile() {
        NativeFileChooser.chooseFile(
            title = "选择 Skill 文件或 ZIP",
            initialDirectory = skillImportInitialDirectory,
        )?.let(::importCentralSkillSource)
    }

    // DragAndDropTarget 会跨重组保留；通过 updated state 取得最新忙碌状态和导入函数，避免拖动过程中
    // 重建目标导致系统丢失 onExited/onEnded，同时避免闭包使用首次组合时的旧值。
    val importBusyState = rememberUpdatedState(isBusy)
    val droppedSkillImporterState = rememberUpdatedState<(Path) -> Unit> { path -> importCentralSkillSource(path) }
    val skillImportDropTarget = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) {
                if (!importBusyState.value) skillImportDragActive = true
            }

            override fun onExited(event: DragAndDropEvent) {
                skillImportDragActive = false
            }

            override fun onEnded(event: DragAndDropEvent) {
                skillImportDragActive = false
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                skillImportDragActive = false
                if (importBusyState.value) return false
                val paths = runCatching { droppedLocalPaths(event) }.getOrElse { error ->
                    skillImportDialogError = error.message ?: "无法读取拖入的本地文件。"
                    return true
                }
                if (paths.size != 1) {
                    skillImportDialogError = "一次只能拖入一个 Skill 文件夹或 ZIP 文件。"
                    return true
                }
                droppedSkillImporterState.value(paths.single())
                return true
            }
        }
    }

    LaunchedEffect(isActive, projectScanCacheRevision) {
        if (!isActive) {
            // 隐藏时标记快照未就绪，返回页面后的导航请求必须等待本次数据库重载，不能消费旧列表。
            initialSnapshotLoaded = false
            return@LaunchedEffect
        }
        /*
         * 页面由 RetainedContentHost 常驻，切换导航不会重新创建 Composition，因此不能依赖
         * LaunchedEffect(Unit) 刷新。重新激活或版本变化都说明内存快照不能继续使用：先清空
         * 基于旧扫描条目的勾选和旧 Hash 对比结果，再重新查询项目副本。
         */
        initialSnapshotLoaded = false
        selectedOccurrenceKeys = emptyList()
        pendingVariantComparison = null
        errorMessage = null
        /*
         * 中央/项目缓存与用户目录是两条独立只读来源，必须分别隔离失败：用户目录权限异常不能阻止
         * 中央制品继续展示，SQLite 加载失败也不应吞掉仍可查看的用户级发现结果。
         */
        runCatching { reload() }
            .onFailure { errorMessage = it.message ?: "加载中央制品库失败。" }
        runCatching { reloadUserEnvironment() }
            .onFailure { error ->
                val userMessage = error.message ?: "扫描用户级配置失败。"
                errorMessage = errorMessage?.let { existing -> "$existing；$userMessage" } ?: userMessage
            }
        initialSnapshotLoaded = true
    }

    val skillLibraryGroups = mergeSkillLibrarySourceGroups(comparisons, userConfigurationGroups)
    val selectedGroup = skillLibraryGroups.firstOrNull { it.normalizedName == selectedGroupName }
    // 旧三栏内容现在只服务 Skill；不能继续依赖 selectedType，否则切入 Rule 时隐藏的 Skill 列表会
    // 短暂换成 Rule 数据，进而扰动 LazyColumn 滚动位置和内部选中状态。
    val visibleSkillArtifacts = artifacts.filter { it.type == ArtifactType.SKILL }
    val centralSkillStates = centralSkillLibraryStates(visibleSkillArtifacts)
    val selectedSkillArtifact = visibleSkillArtifacts.firstOrNull { it.id == selectedArtifactId }
    val selectedGroupCentralArtifact = visibleSkillArtifacts.firstOrNull {
        it.normalizedName == selectedGroup?.normalizedName
    }
    val selectedRule = ruleOccurrences.firstOrNull { ruleOccurrenceIdentity(it) == selectedRuleKey }

    // 先切换制品类型，再由对应的保留页面消费请求。类型切换本身不清空任何页签的局部状态。
    LaunchedEffect(navigationRequest?.sequence) {
        navigationRequest?.let { request -> selectArtifactType(request.artifactType) }
    }

    LaunchedEffect(
        navigationRequest?.sequence,
        initialSnapshotLoaded,
        skillLibraryGroups,
        visibleSkillArtifacts,
    ) {
        val request = navigationRequest ?: return@LaunchedEffect
        if (request.artifactType != ArtifactType.SKILL || !initialSnapshotLoaded) return@LaunchedEffect

        findSkillGroupForNavigation(skillLibraryGroups, request.artifactName)?.let { group ->
            selectedGroupName = group.normalizedName
            selectedOccurrenceKeys = emptyList()
            pendingVariantComparison = null
            // 若该 Skill 已进入中央库，同时选中右侧中央条目；未入库时仍保留项目分组选中结果。
            val centralArtifact = visibleSkillArtifacts.firstOrNull {
                it.normalizedName == group.normalizedName
            }
            selectedArtifactId = centralArtifact?.id
            skillGroupRevealRequest += 1
            if (centralArtifact != null) centralSkillRevealRequest += 1
            revisions = centralArtifact?.let { artifact ->
                withContext(Dispatchers.IO) { service.listRevisions(artifact.id) }
            }.orEmpty()
        }
        onNavigationRequestConsumed(request.sequence)
    }

    LaunchedEffect(selectedType) {
        if (selectedType == ArtifactType.SKILL) {
            // 新版 Rule 页签拥有独立的选择状态。切入 Rule 时不得覆写 Skill 当前选择，否则即使保留了
            // 页面 Composition，返回 Skill 后仍会错误回退到第一条中央制品。
            val preferredVisible = visibleSkillArtifacts.firstOrNull { it.id == selectedArtifactId }
                ?: visibleSkillArtifacts.firstOrNull()
            selectedArtifactId = preferredVisible?.id
            revisions = preferredVisible?.let { artifact ->
                withContext(Dispatchers.IO) { service.listRevisions(artifact.id) }
            }.orEmpty()
        }
    }

    LaunchedEffect(ruleOccurrences) {
        val validKeys = ruleOccurrences.mapTo(hashSetOf(), ::ruleOccurrenceIdentity)
        if (selectedRuleKey !in validKeys) selectedRuleKey = ruleOccurrences.firstOrNull()?.let(::ruleOccurrenceIdentity)
    }

    LaunchedEffect(selectedGroupName, skillLibraryGroups) {
        if (selectedGroupName !in skillLibraryGroups.map { group -> group.normalizedName }) {
            selectedGroupName = skillLibraryGroups.firstOrNull()?.normalizedName
        }
        val sources = selectedGroup?.let(::skillVariantSources).orEmpty()
        // 切换分组或刷新缓存后移除已经不属于当前组的勾选项，避免比较过期路径。
        val validKeys = sources.filter { source -> source.checksum != null }
            .mapTo(hashSetOf(), ::skillVariantSourceIdentity)
        val retainedKeys = selectedOccurrenceKeys.filter { it in validKeys }
        if (retainedKeys != selectedOccurrenceKeys) {
            selectedOccurrenceKeys = retainedKeys
            pendingVariantComparison = null
        }
    }

    /*
     * 补偿“中央列表已加载、用户级 Skill 仍在扫描”的异步窗口。这里只在待重试名称仍对应当前
     * 右侧选中制品时恢复左侧选择，防止较早点击留下的请求覆盖用户随后选择的另一个中央 Skill。
     * 找不到分组时继续保留请求，以便用户刷新项目或用户环境后再次自动关联；本逻辑只改内存选择，
     * 不触发扫描、数据库写入或文件操作。
     */
    LaunchedEffect(pendingCentralSkillGroupName, selectedArtifactId, skillLibraryGroups, visibleSkillArtifacts) {
        val pendingName = pendingCentralSkillGroupName ?: return@LaunchedEffect
        val currentArtifact = visibleSkillArtifacts.firstOrNull { artifact -> artifact.id == selectedArtifactId }
        if (currentArtifact?.normalizedName != pendingName) {
            pendingCentralSkillGroupName = null
            return@LaunchedEffect
        }
        val recoveredGroup = findSkillGroupForCentralArtifact(skillLibraryGroups, currentArtifact)
            ?: return@LaunchedEffect
        selectedGroupName = recoveredGroup.normalizedName
        selectedOccurrenceKeys = emptyList()
        pendingVariantComparison = null
        pendingCentralSkillGroupName = null
        skillGroupRevealRequest += 1
    }

    /**
     * 切换右侧中央 Skill，并异步刷新该条目的 Revision 历史。
     *
     * [artifact] 为空表示左侧归集没有对应中央记录，此时同步清空右侧选择和历史，避免高亮仍停留
     * 在无关 Skill。Revision 返回前再次核对当前 ID，防止用户快速切换时较慢的旧请求覆盖新选择。
     */
    fun selectCentralSkillArtifact(artifact: CentralArtifact?) {
        selectedArtifactId = artifact?.id
        revisions = emptyList()
        if (artifact == null) return
        coroutineScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { service.listRevisions(artifact.id) }
            }.onSuccess { loadedRevisions ->
                if (selectedArtifactId == artifact.id) revisions = loadedRevisions
            }.onFailure { error ->
                if (selectedArtifactId == artifact.id) {
                    errorMessage = error.message ?: "读取中央 Skill Revision 失败。"
                }
            }
        }
    }

    /**
     * 处理左侧 Skill 归集选择，并把右侧中央制品和中间副本上下文作为一个联动事务更新。
     *
     * @param group 新选中的归集；为空时三栏选择全部清空。
     */
    fun selectSkillGroupWithCentral(group: SkillLibrarySourceGroup?) {
        pendingCentralSkillGroupName = null
        selectedGroupName = group?.normalizedName
        selectedOccurrenceKeys = emptyList()
        pendingVariantComparison = null
        val centralArtifact = findCentralArtifactForSkillGroup(visibleSkillArtifacts, group)
        selectCentralSkillArtifact(centralArtifact)
        if (centralArtifact != null) centralSkillRevealRequest += 1
    }

    /**
     * 处理右侧中央 Skill 选择，并同步定位左侧同名归集，从而立即刷新中间“全部副本”。
     *
     * 中央 Skill 没有任何项目级或用户级来源时，左侧和中间栏清空，但右侧仍保持所选中央记录。
     * @param artifact 用户单击或右击选中的中央 Skill。
     */
    fun selectCentralSkillWithGroup(artifact: CentralArtifact) {
        val matchingGroup = findSkillGroupForCentralArtifact(
            groups = skillLibraryGroups,
            artifact = artifact,
        )
        selectedGroupName = matchingGroup?.normalizedName
        // 分组为空不等于永久不存在：首次打开页面时用户级扫描可能仍在后台执行。保存稳定逻辑名，
        // 上面的 LaunchedEffect 会在新分组快照到达后复核当前 artifact ID 再恢复选择。
        pendingCentralSkillGroupName = if (matchingGroup == null) artifact.normalizedName else null
        selectedOccurrenceKeys = emptyList()
        pendingVariantComparison = null
        selectCentralSkillArtifact(artifact)
        if (selectedGroupName != null) skillGroupRevealRequest += 1
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ArtifactTypeTabs(selectedType = selectedType, onSelected = ::selectArtifactType)
        // 同步前校验属于三个制品页签共用的安全门，消息必须放在保留宿主之外，否则 MCP/Rule 失败
        // 时会被只存在于 Skill 分支中的旧消息区域遮蔽。
        statusMessage?.let { Text(it, color = SuccessText, fontSize = 13.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        RetainedContentHost(
            selectedKey = selectedType,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { retainedType ->
            when (retainedType) {
                ArtifactType.RULE -> {
                    // Rule 页签拥有独立纵向切片。保留宿主确保搜索、筛选、详情页签和编辑草稿在切回
                    // Skill 后仍然存在，同时尚未访问 Rule 时不会提前读取中央库。
                    ManagedRuleLibraryContent(
                        service = service,
                        centralUserSyncService = centralUserSyncService,
                        syncPlanningService = ruleSyncPlanningService,
                        syncExecutionService = ruleSyncExecutionService,
                        projectWorkspaceService = projectWorkspaceService,
                        onProjectScanCacheChanged = onProjectScanCacheChanged,
                        userConfigurationCount = userConfigurationGroups.count { group ->
                            group.type == ArtifactType.RULE
                        },
                        onUserConfigurationsRequested = { openUserDiscovery(ArtifactType.RULE) },
                        // Rule 显式刷新和右键用户级操作共享根页面的标准位置快照；真实读取、比较和
                        // 删除仍由应用服务在点击时重新扫描并复核来源身份。
                        onRefreshUserEnvironmentRequested = ::reloadUserEnvironment,
                        userEnvironmentSnapshot = userEnvironmentSnapshot,
                        // Rule 与 MCP 都持有独立项目发现快照；项目页或启动流程刷新缓存后，当前可见
                        // Rule 页立即重读，隐藏页则在切回时重读，避免继续展示旧项目来源和 Hash。
                        isActive = isActive && selectedType == ArtifactType.RULE,
                        projectScanCacheRevision = projectScanCacheRevision,
                        navigationRequest = navigationRequest?.takeIf { it.artifactType == ArtifactType.RULE },
                        onNavigationRequestConsumed = onNavigationRequestConsumed,
                        onSyncRequested = ::requestValidatedSync,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                ArtifactType.MCP -> {
                    // MCP 页面以中央 Server 为主视图，项目发现、文件导入、项目引用与编辑草稿均在
                    // 自己的 Composition 内保留；切回 Skill/Rule 不会丢失筛选或编辑现场。
                    ManagedMcpLibraryContent(
                        service = service,
                        centralUserSyncService = centralUserSyncService,
                        removalService = mcpScopedRemovalService,
                        syncPlanningService = mcpSyncPlanningService,
                        projectWorkspaceService = projectWorkspaceService,
                        userConfigurationCount = userConfigurationGroups.count { group ->
                            group.type == ArtifactType.MCP
                        },
                        onUserConfigurationsRequested = { openUserDiscovery(ArtifactType.MCP) },
                        // MCP 主页面的显式刷新需要同步更新根页面持有的用户环境快照，确保用户级数量、
                        // 对比候选和子页面同步状态来自同一轮扫描；该回调只读用户标准路径。
                        onRefreshUserEnvironmentRequested = ::reloadUserEnvironment,
                        // 项目右键比较需要绑定同工具用户级物理来源；真正读取仍由应用服务实时复核。
                        userEnvironmentSnapshot = userEnvironmentSnapshot,
                        // MCP 页签拥有独立的项目发现内存列表；只有页签实际可见时才重读，既避免隐藏
                        // 页签无意义 IO，也保证切回 MCP 后不会继续使用刷新前的 Server 分组。
                        isActive = isActive && selectedType == ArtifactType.MCP,
                        projectScanCacheRevision = projectScanCacheRevision,
                        onProjectScanCacheChanged = onProjectScanCacheChanged,
                        centralArtifactRefreshRevision = mcpLibraryRefreshRevision,
                        navigationRequest = navigationRequest?.takeIf { it.artifactType == ArtifactType.MCP },
                        onNavigationRequestConsumed = onNavigationRequestConsumed,
                        onSyncRequested = ::requestValidatedSync,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                ArtifactType.SKILL -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        // “GitHub Skill”明确表示公开远程来源，避免与右侧中央制品库或本地工作目录混淆；
                        // 拖放和选择入口统一收进模态弹窗，用户级发现仍作为独立只读来源入口保留。
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    skillImportDialogError = null
                                    skillImportDialogVisible = true
                                },
                                enabled = !isBusy,
                            ) {
                                Text("导入SKILL")
                            }
                            OutlinedButton(
                                onClick = { skillRepositoryDialogVisible = true },
                                enabled = !isBusy,
                            ) {
                                Text("GitHub Skill")
                            }
                            OutlinedButton(
                                onClick = { openUserDiscovery(ArtifactType.SKILL) },
                                enabled = !isBusy,
                            ) {
                                val count = userConfigurationGroups.count { group ->
                                    group.type == ArtifactType.SKILL
                                }
                                Text(if (count > 0) "用户级发现 ($count)" else "用户级发现")
                            }
                            ArtifactRefreshSplitButton(
                                isBusy = isBusy,
                                isRefreshing = false,
                                onPrimaryRefresh = ::refreshCentralSkillDirectory,
                                onRefreshAllProjects = ::refreshAllProjectsFromSkillLibrary,
                            )
                        }
                    }

                    CompactDensity(scale = SkillPanelAdditionalScale) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { size -> skillPanelLayoutWidthPx = size.width },
                        ) {
                            SkillGroupPanel(
                                groups = skillLibraryGroups,
                                centralStatesByNormalizedName = centralSkillStates,
                                selectedName = selectedGroupName,
                                revealRequest = skillGroupRevealRequest,
                                onSelected = ::selectSkillGroupWithCentral,
                                modifier = Modifier.weight(skillPanelFractions.groups).fillMaxHeight(),
                            )

                            SkillPanelResizeHandle(
                                onHorizontalDrag = { horizontalDeltaPx ->
                                    if (skillPanelLayoutWidthPx > 0) {
                                        skillPanelFractions = resizeSkillPanels(
                                            current = skillPanelFractions,
                                            divider = SkillPanelDivider.GROUPS_OCCURRENCES,
                                            horizontalDeltaFraction = horizontalDeltaPx / skillPanelLayoutWidthPx,
                                        )
                                    }
                                },
                            )

                            OccurrencePanel(
                                group = selectedGroup,
                                centralArtifact = selectedGroupCentralArtifact,
                                isBusy = isBusy,
                                selectedOccurrenceKeys = selectedOccurrenceKeys,
                                onOccurrenceChecked = { source, checked ->
                                    val key = skillVariantSourceIdentity(source)
                                    selectedOccurrenceKeys = SkillVariantSelectionPolicy.toggle(
                                        selectedOccurrenceKeys,
                                        key,
                                        checked,
                                    )
                                    errorMessage = null
                                    pendingVariantComparison = null
                                },
                                onCompareSelected = { selected -> compareSelectedOccurrences(selected) },
                                onCompareWithCentral = { source ->
                                    compareSourceWithCentral(source, selectedGroupCentralArtifact)
                                },
                                onSyncProjectFromCentral = { source ->
                                    requestValidatedProjectSkillSync(source, selectedGroupCentralArtifact)
                                },
                                onRemoveRequested = ::requestSkillRemoval,
                                onOpenFolder = ::openOccurrenceFolder,
                                onImport = ::importOccurrence,
                                onOpenUserFolder = { source ->
                                    coroutineScope.launch {
                                        errorMessage = null
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                userEnvironmentService.openConfigurationFolder(source.path)
                                            }
                                        }.onSuccess { folder ->
                                            statusMessage = "已打开用户级 Skill 文件夹：$folder"
                                        }.onFailure { error ->
                                            errorMessage = error.message ?: "打开用户级 Skill 文件夹失败。"
                                        }
                                    }
                                },
                                onImportUser = { source -> importUserSkill(source) },
                                modifier = Modifier.weight(skillPanelFractions.occurrences).fillMaxHeight(),
                            )

                            SkillPanelResizeHandle(
                                onHorizontalDrag = { horizontalDeltaPx ->
                                    if (skillPanelLayoutWidthPx > 0) {
                                        skillPanelFractions = resizeSkillPanels(
                                            current = skillPanelFractions,
                                            divider = SkillPanelDivider.OCCURRENCES_CENTRAL,
                                            horizontalDeltaFraction = horizontalDeltaPx / skillPanelLayoutWidthPx,
                                        )
                                    }
                                },
                            )

                            CentralLibraryPanel(
                                artifacts = visibleSkillArtifacts,
                                selectedArtifact = selectedSkillArtifact,
                                revisions = revisions,
                                revealRequest = centralSkillRevealRequest,
                                onArtifactSelected = ::selectCentralSkillWithGroup,
                                onDeactivateRequested = { artifact ->
                                    requestManagementAction(ArtifactManagementAction.DEACTIVATE, artifact.id)
                                },
                                onRemoveRequested = { artifact ->
                                    requestManagementAction(ArtifactManagementAction.REMOVE, artifact.id)
                                },
                                onSyncRequested = ::requestValidatedSync,
                                onOpenFolderRequested = { artifact ->
                                    openCentralSkillFolder(artifact)
                                },
                                onEditRequested = { artifact ->
                                    openCentralSkillEditor(artifact)
                                },
                                isBusy = isBusy,
                                modifier = Modifier.weight(skillPanelFractions.central).fillMaxHeight(),
                            )
                        }
                    }
                }
            }
        }
    }
    // 关闭制品库根 Column；后续确认弹窗仍属于当前 Composable，但不参与主内容布局。
    }

    if (skillRepositoryDialogVisible) {
        SkillRepositoryDialog(
            service = skillRepositoryService,
            onDismiss = { skillRepositoryDialogVisible = false },
            onInstalled = { result, message ->
                // 仓库窗口已经通过应用服务完成中央写入；父页面只重读中央快照并定位结果，不触发
                // 项目扫描、订阅创建或同步执行。
                coroutineScope.launch {
                    reload(result.artifact.id)
                    statusMessage = message
                    errorMessage = null
                }
            },
        )
    }

    if (skillImportDialogVisible) {
        AlertDialog(
            onDismissRequest = {
                skillImportDialogVisible = false
                skillImportDialogError = null
                skillImportDragActive = false
            },
            title = { Text("导入 Skill") },
            text = {
                Column(
                    modifier = Modifier.width(520.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    /*
                     * 投放区只负责接收用户明确拖入的本地路径。点击投放区与下方唯一按钮执行相同
                     * 动作：打开应用内统一浏览器，在同一列表中选择文件夹或 ZIP。
                     */
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .dragAndDropTarget(
                                shouldStartDragAndDrop = { event ->
                                    !isBusy && runCatching {
                                        event.dragData() is DragData.FilesList
                                    }.getOrDefault(false)
                                },
                                target = skillImportDropTarget,
                            )
                            .clickable(enabled = !isBusy) { chooseAndImportCentralSkillFile() },
                        shape = RoundedCornerShape(12.dp),
                        color = if (skillImportDragActive) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        border = BorderStroke(
                            width = if (skillImportDragActive) 2.dp else 1.dp,
                            color = if (skillImportDragActive) MaterialTheme.colorScheme.primary else CardBorder,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(20.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = if (skillImportDragActive) {
                                    "松开以导入 Skill"
                                } else {
                                    "将 Skill 文件夹或 ZIP 拖到这里"
                                },
                                fontSize = AppTextSize.bodyEmphasis,
                                fontWeight = FontWeight.SemiBold,
                                color = if (skillImportDragActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = "也可以点击此区域选择文件或 ZIP",
                                modifier = Modifier.padding(top = 8.dp),
                                fontSize = AppTextSize.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    skillImportDialogError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, fontSize = AppTextSize.caption)
                    }
                    Button(
                        onClick = ::chooseAndImportCentralSkillFile,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("选择文件")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        skillImportDialogVisible = false
                        skillImportDialogError = null
                        skillImportDragActive = false
                    },
                ) {
                    Text("取消")
                }
            },
        )
    }


    /*
     * “停用”/“移除”中央制品的完整用户操作流：
     * 1. 用户在“local 中央制品库”面板点击“取消生效”或“移除中央制品”按钮，
     *    触发 requestManagementAction，先调用 service.getRemovalImpact 只读查询该制品当前
     *    关联的 Revision 数量和订阅数量（不做任何修改）；
     * 2. 查询成功后才把 pendingAction/pendingImpact 设为非空，弹出下方确认对话框，
     *    让用户在动手前看清楚“这次操作会影响多少历史版本和订阅”；
     * 3. 用户点击确认后，才真正调用 service.deactivateLocalArtifact（只取消生效标记，
     *    保留全部历史 Revision）或 service.removeLocalArtifact（删除制品元数据、
     *    把内容快照移入本地回收目录）；两者都明确不会修改任何微服务项目里的真实文件；
     * 4. 操作完成后重新加载制品列表和 Revision 历史，并在页面顶部展示成功或失败提示。
     */
    val action = pendingAction
    val impact = pendingImpact
    if (action != null && impact != null) {
        ArtifactActionConfirmationDialog(
            action = action,
            impact = impact,
            onDismiss = {
                pendingAction = null
                pendingImpact = null
            },
            onConfirm = {
                // 关闭弹窗后在后台执行，避免用户重复点击；完成后强制重载制品与 Revision 状态。
                pendingAction = null
                pendingImpact = null
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    statusMessage = null
                    when (action) {
                        ArtifactManagementAction.DEACTIVATE -> runCatching {
                            withContext(Dispatchers.IO) { service.deactivateLocalArtifact(impact.artifact.id) }
                        }.onSuccess { result ->
                            reload(impact.artifact.id)
                            statusMessage = "已取消 ${impact.artifact.name} 的生效状态，保留 ${impact.revisionCount} 个 Revision，停用 ${result.disabledSubscriptionCount} 个订阅。"
                        }.onFailure { error ->
                            errorMessage = error.message ?: "取消生效失败。"
                        }

                        ArtifactManagementAction.REMOVE -> runCatching {
                            withContext(Dispatchers.IO) { service.removeLocalArtifact(impact.artifact.id) }
                        }.onSuccess { result ->
                            reload(preferredArtifactId = null)
                            statusMessage = buildString {
                                append("已移除 ${result.artifactName}，清理 ${result.revisionCount} 个 Revision、${result.subscriptionCount} 个订阅")
                                result.trashPath?.let { append("；快照暂存于 $it") }
                                append("。项目目录未修改。")
                            }
                        }.onFailure { error ->
                            errorMessage = error.message ?: "移除中央制品失败。"
                        }
                    }
                    isBusy = false
                }
            },
        )
    }

    pendingSkillRemoval?.let { batchPlan ->
        SkillScopedRemovalConfirmationDialog(
            batchPlan = batchPlan,
            isBusy = isBusy,
            onDismiss = { pendingSkillRemoval = null },
            onConfirm = {
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    statusMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val completedPlans = mutableListOf<SkillScopedRemovalPlan>()
                            val failure = batchPlan.plans.firstNotNullOfOrNull { plan ->
                                runCatching {
                                    skillScopedRemovalService.execute(plan)
                                    completedPlans += plan
                                }.exceptionOrNull()
                            }
                            val projectRefreshFailures = completedPlans
                                .mapNotNull(SkillScopedRemovalPlan::projectId)
                                .distinct()
                                .mapNotNull { projectId ->
                                    runCatching { projectWorkspaceService.refreshProject(projectId) }
                                        .exceptionOrNull()
                                }
                            SkillRemovalUiExecutionResult(
                                completedPlans = completedPlans,
                                failure = failure,
                                projectRefreshFailed = projectRefreshFailures.isNotEmpty(),
                            )
                        }
                    }.onSuccess { execution ->
                        pendingSkillRemoval = null
                        // 列表刷新会重建强类型来源身份；直接清空旧勾选，避免路径大小写或分隔符差异
                        // 让已经移除的副本继续作为 Diff 候选滞留在 Compose 状态中。
                        selectedOccurrenceKeys = emptyList()
                        if (execution.completedPlans.any { plan -> plan.projectId != null } && !execution.projectRefreshFailed) {
                            onProjectScanCacheChanged()
                        }
                        if (execution.completedPlans.any { plan -> plan.scope == com.ttxp.aisync.domain.SkillRemovalScope.USER }) {
                            runCatching { reloadUserEnvironment() }
                                .onFailure { error ->
                                    errorMessage = "Skill 已移除并记录操作日志，但用户级列表刷新失败：${error.message ?: "未知错误"}"
                                }
                        }
                        if (execution.failure == null && !execution.projectRefreshFailed && errorMessage == null) {
                            reload(selectedArtifactId)
                            statusMessage = "已移除 ${execution.completedPlans.size} 个 Skill 副本，并记录操作日志。"
                        } else if (execution.failure != null) {
                            reload(selectedArtifactId)
                            errorMessage = "已移除 ${execution.completedPlans.size} 个 Skill 副本；后续副本移除失败：${execution.failure.message ?: "未知错误"}"
                        } else if (execution.projectRefreshFailed) {
                            errorMessage = "Skill 已移除并记录操作日志，但项目扫描缓存刷新失败，请刷新项目。"
                        }
                    }.onFailure { error ->
                        errorMessage = error.message ?: "移除 Skill 失败。"
                    }
                    isBusy = false
                }
            },
        )
    }

    pendingSkillImportConfirmation?.let { pending ->
        CentralSkillImportConfirmationDialog(
            conflict = pending.conflict,
            onDismiss = { pendingSkillImportConfirmation = null },
            onConfirm = {
                val approval = pending.conflict.approval()
                pendingSkillImportConfirmation = null
                when (val request = pending.request) {
                    is PendingSkillImportRequest.Project -> importOccurrence(request.occurrence, approval)
                    is PendingSkillImportRequest.User -> importUserSkill(request.source, approval)
                    is PendingSkillImportRequest.LocalSelection -> importCentralSkillSource(request.source, approval)
                }
            },
        )
    }

    pendingVariantComparison?.let { comparison ->
        VariantComparisonDialog(
            comparison = comparison,
            onDismiss = { pendingVariantComparison = null },
            onImport = { source ->
                pendingVariantComparison = null
                when (source) {
                    is SkillVariantSource.Project -> importOccurrence(source.occurrence)
                    is SkillVariantSource.User -> importUserSkill(source.artifact)
                    is SkillVariantSource.Central -> {
                        // 中央来源只读参与 Diff，正常界面不会生成该按钮；此分支防止未来调用方误用。
                        errorMessage = "中央版本已经在库中，无需再次导入。"
                    }
                }
            },
        )
    }

    visibleUserDiscoveryType?.let { type ->
        UserConfigurationLibraryDialog(
            artifactType = type,
            groups = userConfigurationGroups,
            issues = userEnvironmentSnapshot?.issues.orEmpty(),
            isRefreshing = userEnvironmentRefreshing,
            isImporting = isBusy,
            sourceActionMessage = userMcpSourceActionMessage,
            sourceErrorMessage = userMcpSourceErrorMessage,
            pendingMcpEnvFilePlan = pendingUserMcpEnvImport?.plan,
            mcpUserSyncStatesByNormalizedName = mcpUserSyncStatesByNormalizedName,
            ruleUserSyncTargetsByNormalizedName = ruleUserSyncTargetsByNormalizedName,
            onRefresh = ::refreshUserEnvironment,
            onImportMcp = if (type == ArtifactType.MCP) ::importUserMcp else null,
            onImportRule = if (type == ArtifactType.RULE) ::importUserRule else null,
            onOpenSourceFolder = when (type) {
                ArtifactType.MCP -> ::openUserMcpSourceFolder
                ArtifactType.RULE -> ::openUserRuleSourceFolder
                ArtifactType.SKILL -> null
            },
            onViewSource = when (type) {
                ArtifactType.MCP -> ::viewUserMcpSource
                ArtifactType.RULE -> ::viewUserRuleSource
                ArtifactType.SKILL -> null
            },
            onCompareSource = when (type) {
                ArtifactType.MCP -> ::compareUserMcpSourceWithCentral
                ArtifactType.RULE -> ::compareUserRuleSourceWithCentral
                ArtifactType.SKILL -> null
            },
            onDismissEnvFileImport = { pendingUserMcpEnvImport = null },
            onConfirmEnvFileImport = { choices ->
                pendingUserMcpEnvImport?.let { pending ->
                    pendingUserMcpEnvImport = null
                    performUserMcpImport(pending.source, pending.userHome, choices)
                }
            },
            onDismiss = {
                visibleUserDiscoveryType = null
                pendingUserMcpEnvImport = null
                userMcpSourceErrorMessage = null
            },
        )
    }

    userMcpSourcePreview?.let { preview ->
        McpSourcePreviewDialog(preview = preview, onDismiss = { userMcpSourcePreview = null })
    }

    userMcpCentralComparison?.let { comparison ->
        McpCentralComparisonDialog(
            comparison = comparison,
            onDismiss = { userMcpCentralComparison = null },
        )
    }

    userRuleSourcePreview?.let { preview ->
        RuleSourcePreviewDialog(preview = preview, onDismiss = { userRuleSourcePreview = null })
    }

    userRuleCentralComparison?.let { comparison ->
        RuleCentralComparisonDialog(comparison = comparison, onDismiss = { userRuleCentralComparison = null })
    }

    pendingSkillEditDraft?.let { draft ->
        CentralSkillEditorDialog(
            draft = draft,
            isSaving = skillEditorSaving,
            errorMessage = skillEditorError,
            onDismiss = {
                if (!skillEditorSaving) {
                    pendingSkillEditDraft = null
                    skillEditorError = null
                }
            },
            onSave = { contents -> saveCentralSkillEditor(draft, contents) },
        )
    }
}

/**
 * 中央 Skill 的应用内多文件编辑窗口。
 *
 * 左栏显示受管目录中的普通文件，右栏只允许修改服务判定安全的 UTF-8 文本；二进制和超大文件
 * 明确显示不可编辑原因。窗口只维护内存草稿，不直接访问文件系统；统一保存交给应用服务执行
 * 并发校验、目录级原子替换和 Revision 登记。
 *
 * @param draft 服务层验证并加载的一致性快照。
 * @param isSaving 保存协程是否运行中；运行时禁止关闭和重复提交。
 * @param errorMessage 最近一次保存失败的安全摘要；失败不会清空用户输入。
 * @param onDismiss 用户取消编辑的回调；父级负责释放草稿。
 * @param onSave 提交服务已加载的全部可编辑路径及完整正文；服务会再次核对路径集合。
 */
@Composable
private fun CentralSkillEditorDialog(
    draft: CentralSkillEditDraft,
    isSaving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    val initialContents = remember(draft.artifactId, draft.workingContentHash) {
        draft.files.mapNotNull { file -> file.content?.let { content -> file.relativePath to content } }.toMap()
    }
    var contents by remember(draft.artifactId, draft.workingContentHash) { mutableStateOf(initialContents) }
    var selectedPath by remember(draft.artifactId, draft.workingContentHash) {
        mutableStateOf(draft.files.firstOrNull()?.relativePath)
    }
    val selectedFile = draft.files.firstOrNull { file -> file.relativePath == selectedPath }
    val selectedContent = selectedPath?.let(contents::get)
    val supportsMarkdownPreview = selectedFile?.relativePath?.lowercase(Locale.ROOT)?.let { path ->
        path.endsWith(".md") || path.endsWith(".markdown")
    } == true
    var markdownView by remember(selectedPath) { mutableStateOf(CentralSkillMarkdownView.SOURCE) }
    val selectedSize = selectedContent?.toByteArray(Charsets.UTF_8)?.size
    val hasChanges = initialContents.any { (path, original) -> contents[path] != original }
    val allFilesWithinLimit = contents.values.all { content ->
        content.toByteArray(Charsets.UTF_8).size <= CentralSkillEditorMaxBytes
    }
    val canSave = hasChanges &&
        contents["SKILL.md"]?.isNotBlank() == true &&
        allFilesWithinLimit &&
        !isSaving

    DialogWindow(
        onCloseRequest = { if (!isSaving) onDismiss() },
        title = "编辑中央 Skill · ${draft.artifactName}",
        state = rememberDialogState(width = 1080.dp, height = 740.dp),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("编辑中央 Skill", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "编辑工作目录中的已有文本文件；统一保存后自动创建或复用 Revision，历史 rN 保持只读。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
                Text(
                    draft.workingPath.toString(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        modifier = Modifier.width(250.dp).fillMaxHeight(),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, CardBorder),
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                            Text(
                                "文件（${draft.files.count { it.editable }}/${draft.files.size} 可编辑）",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(draft.files, key = { it.relativePath }) { file ->
                                    val changed = file.content?.let { original -> contents[file.relativePath] != original } == true
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp)
                                            .clickable(enabled = !isSaving) { selectedPath = file.relativePath },
                                        color = if (selectedPath == file.relativePath) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            Color.Transparent
                                        },
                                        shape = RoundedCornerShape(5.dp),
                                    ) {
                                        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
                                            Text(
                                                (if (changed) "● " else "") + file.relativePath,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (file.editable) "可编辑 · ${file.sizeBytes} 字节" else "只读 · ${file.sizeBytes} 字节",
                                                color = if (file.editable) SuccessText else MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 9.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (selectedFile?.editable == true && selectedContent != null && selectedPath != null) {
                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    selectedFile.relativePath,
                                    modifier = Modifier.weight(1f),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                CentralSkillMarkdownViewSelector(
                                    selected = markdownView,
                                    previewEnabled = supportsMarkdownPreview,
                                    onSelected = { view -> markdownView = view },
                                )
                            }
                            if (supportsMarkdownPreview && markdownView == CentralSkillMarkdownView.PREVIEW) {
                                MarkdownPreview(
                                    markdown = selectedContent,
                                    modifier = Modifier.fillMaxWidth().weight(1f),
                                )
                            } else {
                                OutlinedTextField(
                                    value = selectedContent,
                                    onValueChange = { newContent -> contents = contents + (selectedPath!! to newContent) },
                                    enabled = !isSaving,
                                    label = { Text("源码") },
                                    textStyle = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                    ),
                                    modifier = Modifier.fillMaxWidth().weight(1f),
                                )
                            }
                        }
                    } else {
                        Surface(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(selectedFile?.relativePath ?: "没有可显示的文件", fontFamily = FontFamily.Monospace)
                                selectedFile?.unavailableReason?.let { reason ->
                                    Text(
                                        reason,
                                        modifier = Modifier.padding(top = 8.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (selectedSize == null) "当前文件不可编辑" else
                            "当前 UTF-8：$selectedSize / $CentralSkillEditorMaxBytes 字节",
                        color = if (selectedSize != null && selectedSize > CentralSkillEditorMaxBytes) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 10.sp,
                    )
                    Text(
                        "打开时目录 Hash：${draft.workingContentHash.take(12)}…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                    )
                }
                errorMessage?.let { message ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            message,
                            modifier = Modifier.padding(10.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 11.sp,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss, enabled = !isSaving) { Text("取消") }
                    Box(Modifier.width(8.dp))
                    Button(onClick = { onSave(contents) }, enabled = canSave) {
                        Text(if (isSaving) "保存中…" else "保存全部并创建版本")
                    }
                }
            }
        }
    }
}

/**
 * 中央 Skill 文本编辑器的源码/预览切换器。
 *
 * 非 Markdown 文件只显示选中的“源码”，不会让 JSON、脚本等内容进入不准确的 Markdown 解释。
 * 切换仅改变 UI 展示，不改写 [contents][CentralSkillEditorDialog] 或触发文件读取。
 */
@Composable
private fun CentralSkillMarkdownViewSelector(
    selected: CentralSkillMarkdownView,
    previewEnabled: Boolean,
    onSelected: (CentralSkillMarkdownView) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, CardBorder),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row {
            CentralSkillMarkdownView.entries.forEach { view ->
                val enabled = view == CentralSkillMarkdownView.SOURCE || previewEnabled
                Text(
                    view.displayName,
                    modifier = Modifier
                        .background(
                            if (selected == view) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        )
                        .clickable(enabled = enabled) { onSelected(view) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = when {
                        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        selected == view -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontSize = 10.sp,
                    fontWeight = if (selected == view) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/**
 * Skill 三栏之间的水平拖动手柄。
 *
 * 视觉上只绘制一条细竖线，但提供更宽的透明命中区域和系统水平缩放鼠标指针。拖动过程只把
 * 原始像素位移交给父级宽度策略，不持有业务状态，也不会遮挡左右面板的滚动与点击。
 *
 * @param onHorizontalDrag 每次拖动产生的水平物理像素位移；向右为正，调用方负责换算和限幅。
 */
@Composable
private fun SkillPanelResizeHandle(onHorizontalDrag: (Float) -> Unit) {
    // 手柄的 pointerInput 在整个生命周期保持稳定；最新回调用状态引用更新，避免宽度重组中断拖动。
    val currentOnHorizontalDrag by rememberUpdatedState(onHorizontalDrag)
    Box(
        modifier = Modifier
            .width(SkillPanelResizeHandleWidth)
            .fillMaxHeight()
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    currentOnHorizontalDrag(dragAmount.x)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(CardBorder),
        )
    }
}

/**
 * Skill 三栏使用的紧凑名称搜索框。
 *
 * 使用 BasicTextField 避免 Material OutlinedTextField 的默认最小宽度撑开可拖动面板。组件只回传
 * 查询文本，不执行扫描、数据库查询或选择切换。
 *
 * @param value 当前查询文本。
 * @param placeholder 空查询提示。
 * @param onValueChange 查询变化回调。
 * @param modifier 父面板提供的宽度和外边距。
 */
@Composable
private fun SkillLibrarySearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(6.dp),
        color = Color.White,
        border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                fontSize = SkillPanelBodyFontSize,
                color = MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier.fillMaxSize(),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            fontSize = SkillPanelSecondaryFontSize,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

/**
 * 切换制品库的项目来源视图。
 *
 * Skill、MCP、Rule 都具有独立的中央管理内容。可见类型直接来自 [ArtifactType.entries]，避免某个页面
 * 已实现但旧硬编码列表遗漏入口。切换只改变可见 Composition，不会触发导入或项目写入。
 */
@Composable
private fun ArtifactTypeTabs(
    selectedType: ArtifactType,
    onSelected: (ArtifactType) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        artifactLibraryVisibleTypes.forEach { type ->
            if (selectedType == type) {
                Button(onClick = { onSelected(type) }) { Text(type.displayName) }
            } else {
                OutlinedButton(onClick = { onSelected(type) }) { Text(type.displayName) }
            }
        }
    }
}

/**
 * 制品库必须展示的全部类型，供 Compose 页签和无 UI 环境的导航回归测试共享。
 *
 * 不维护手写子集是为了让领域枚举与可见入口保持一致；每个枚举值都必须在上方
 * [com.ttxp.aisync.ui.RetainedContentHost] 中具有对应内容分支，否则编译期 `when` 会提示遗漏。
 */
internal val artifactLibraryVisibleTypes: List<ArtifactType> = ArtifactType.entries

/** 文件选择/拖放结果最终进入中央导入服务的两种安全协议。 */
internal enum class SkillImportSelectionKind {
    DIRECTORY,
    ZIP,
}

/**
 * “所有文件”原生选择器或桌面拖放结果解析出的 Skill 导入来源。
 *
 * @property sourcePath 传给中央服务的真实 Skill 根目录或 ZIP 文件。
 * @property kind 决定调用目录导入还是 ZIP 隔离解包协议。
 */
internal data class SkillImportSelection(
    val sourcePath: Path,
    val kind: SkillImportSelectionKind,
)

/**
 * 把原生“所有文件”选择结果或桌面拖放路径解析为可导入来源。
 *
 * 目录直接作为 Skill 候选，ZIP 进入压缩包协议；选择其它普通文件时向上寻找最近的 `SKILL.md`
 * 所在目录，使用户可点击 Skill 内任意文件定位整个 Skill。不存在可信清单时返回 `null`，不猜测包装。
 *
 * @param selectedPath 用户明确选择的绝对或相对路径，不可空。
 * @return 目录/ZIP 来源；路径不存在、特殊文件或普通文件不属于任何 Skill 时返回 `null`。
 * 本函数只读取路径类型与祖先 `SKILL.md` 是否存在，不读取正文且没有文件系统副作用。
 */
internal fun resolveSkillImportSelection(selectedPath: Path): SkillImportSelection? {
    val selected = selectedPath.toAbsolutePath().normalize()
    if (Files.isDirectory(selected, LinkOption.NOFOLLOW_LINKS)) {
        return SkillImportSelection(selected, SkillImportSelectionKind.DIRECTORY)
    }
    if (!Files.isRegularFile(selected, LinkOption.NOFOLLOW_LINKS)) return null
    if (selected.fileName.toString().endsWith(".zip", ignoreCase = true)) {
        return SkillImportSelection(selected, SkillImportSelectionKind.ZIP)
    }
    val skillRoot = generateSequence(selected.parent) { it.parent }
        .firstOrNull { parent -> Files.isRegularFile(parent.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS) }
        ?: return null
    return SkillImportSelection(skillRoot, SkillImportSelectionKind.DIRECTORY)
}

/**
 * 从 Compose Desktop 拖放事件读取本机文件系统路径。
 *
 * 桌面实现把资源管理器/Finder 拖入项表示为 `file:` URI；这里只转换并规范化路径，不读取正文。
 * 非文件拖放由投放区的 `shouldStartDragAndDrop` 提前拒绝，格式损坏的 URI 则向调用方抛出明确错误。
 *
 * @param event 已被识别为 [DragData.FilesList] 的桌面拖放事件。
 * @return 保持系统拖入顺序的绝对规范化路径；列表可为空，数量约束由调用方统一提示。
 * @throws IllegalArgumentException 事件不是文件列表或包含非 `file:` URI 时抛出。
 * 本函数无文件系统副作用，可在 UI 线程调用。
 */
@OptIn(ExperimentalComposeUiApi::class)
private fun droppedLocalPaths(event: DragAndDropEvent): List<Path> {
    val files = event.dragData() as? DragData.FilesList ?: error("拖入内容不是本地文件。")
    return files.readFiles().map { rawUri ->
        val uri = URI.create(rawUri)
        require(uri.scheme.equals("file", ignoreCase = true)) { "只支持从本机拖入 Skill 文件夹或 ZIP。" }
        Path.of(uri).toAbsolutePath().normalize()
    }
}

/**
 * 按项目扫描详情中的名称定位 Skill 分组。
 *
 * 项目缓存与用户环境保留原始展示名，而制品库以归一化名称建组，因此同时比较
 * [SkillLibrarySourceGroup.displayName] 和 [SkillLibrarySourceGroup.normalizedName]。比较忽略大小写
 * 与首尾空白；无匹配时返回 `null`，不擅自
 * 选择其它 Skill。
 *
 * @param groups 当前已加载的 Skill 分组，只读且允许为空。
 * @param artifactName 项目详情传入的 Skill 名称，可包含首尾空白。
 * @return 对应分组；没有精确名称匹配时返回 `null`。
 */
internal fun findSkillGroupForNavigation(
    groups: List<SkillLibrarySourceGroup>,
    artifactName: String,
): SkillLibrarySourceGroup? {
    val requestedName = artifactName.trim()
    return groups.firstOrNull { group ->
        group.displayName.equals(requestedName, ignoreCase = true) ||
            group.normalizedName.equals(requestedName, ignoreCase = true)
    }
}

/**
 * 按规范化名称定位中央 Skill 对应的项目副本分组。
 *
 * 中央条目和项目扫描结果已经在进入领域模型前完成名称归一化，因此这里不重新猜测目录名、展示名
 * 或大小写规则，只比较稳定的 [CentralArtifact.normalizedName]。非 Skill 制品不属于三栏联动范围，
 * 即使恰好与某个 Skill 同名也不得误选。没有项目副本时返回 `null`，调用方据此清空旧分组选择。
 *
 * @param groups 当前项目扫描与用户环境合并生成的 Skill 分组；只读且允许为空。
 * @param artifact 用户在中央制品库单击的条目；允许为任意制品类型以便调用边界安全。
 * @return 同名 Skill 分组；制品类型不符或当前项目没有同名副本时返回 `null`。
 */
internal fun findSkillGroupForCentralArtifact(
    groups: List<SkillLibrarySourceGroup>,
    artifact: CentralArtifact,
): SkillLibrarySourceGroup? {
    if (artifact.type != ArtifactType.SKILL) return null
    return groups.firstOrNull { group -> group.normalizedName == artifact.normalizedName }
}

/**
 * 展示项目 Rule 副本及其工具 Overlay、解析告警和三端转换风险。
 *
 * 列表只展示扫描与解析后的结构化摘要；用户点击“导入中央 Rule”后，父级才调用应用服务重新核验
 * 实时 Hash 并写入中央仓库。子项直接缩进排列，不添加容易被误认为名称一部分的 `L` 前缀。
 */
@Composable
private fun RuleOccurrencePanel(
    occurrences: List<RuleOccurrence>,
    selected: RuleOccurrence?,
    compatibilityProvider: (RuleOccurrence) -> Map<ToolType, com.ttxp.aisync.domain.RuleCompatibilityAssessment>,
    onSelected: (RuleOccurrence) -> Unit,
    onImport: (RuleOccurrence) -> Unit,
    isBusy: Boolean,
    modifier: Modifier,
) {
    Panel(modifier) {
        PanelTitle("项目 Rule 副本")
        if (occurrences.isEmpty()) {
            EmptyMessage("尚未扫描到 Codex、Cursor 或 Claude 项目 Rule。")
            return@Panel
        }
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(modifier = Modifier.width(310.dp).fillMaxHeight()) {
                items(occurrences, key = ::ruleOccurrenceIdentity) { occurrence ->
                    val isSelected = ruleOccurrenceIdentity(occurrence) == selected?.let(::ruleOccurrenceIdentity)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) SelectedBackground else Color.Transparent)
                            .clickable { onSelected(occurrence) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            occurrence.name,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${occurrence.projectName} · ${occurrence.tool.displayName}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HashText(hash = occurrence.sourceChecksum, visibleCharacters = 10)
                    }
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(CardBorder))
            if (selected == null) {
                EmptyMessage("请选择一个 Rule 副本查看作用域与兼容性。")
            } else {
                val assessments = compatibilityProvider(selected)
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Text(selected.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            selected.sourcePath.toString(),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    item {
                        Text("来源结构", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(ruleOverlaySummary(selected), fontSize = 12.sp)
                        Text("正文 ${selected.document.commonBody.length} 字符", fontSize = 12.sp)
                    }
                    if (selected.warnings.isNotEmpty()) {
                        item {
                            Text("解析告警", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = InactiveText)
                            selected.warnings.forEach { warning -> Text("• $warning", fontSize = 12.sp, color = InactiveText) }
                        }
                    }
                    item {
                        Text("目标工具兼容性", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        assessments.forEach { (tool, assessment) ->
                            val status = if (assessment.allowed) "可生成草案" else "阻断"
                            Text(
                                "${tool.displayName}：$status",
                                fontSize = 12.sp,
                                color = if (assessment.allowed) SuccessText else MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Medium,
                            )
                            assessment.warnings.forEach { warning ->
                                Text("• $warning", fontSize = 11.sp, color = if (assessment.allowed) InactiveText else MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    item {
                        Button(
                            onClick = { onImport(selected) },
                            enabled = !isBusy,
                        ) {
                            Text("导入中央 Rule")
                        }
                        Text(
                            "只写应用中央仓库，不修改任何项目规则文件。",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 根据强类型 Overlay 生成可读摘要，不展示或执行 Rule 正文。 */
private fun ruleOverlaySummary(occurrence: RuleOccurrence): String = when (val overlay = occurrence.document.overlay) {
    is RuleToolOverlay.Codex -> "Codex AGENTS.md · 目录层级作用域"
    is RuleToolOverlay.Cursor -> buildString {
        append("Cursor MDC")
        overlay.description?.let { append(" · $it") }
        append(" · globs ${overlay.globs.size} 个")
        append(" · alwaysApply ${overlay.alwaysApply?.toString() ?: "未声明"}")
        if (overlay.unknownFrontmatter.isNotEmpty()) append(" · 未知字段 ${overlay.unknownFrontmatter.size} 个")
    }
    is RuleToolOverlay.Claude -> buildString {
        append(if (overlay.localOnly) "Claude 本地规则" else "Claude 共享规则")
        append(" · paths ${overlay.paths.size} 个")
        if (overlay.unknownFrontmatter.isNotEmpty()) append(" · 未知字段 ${overlay.unknownFrontmatter.size} 个")
    }
}

/** Rule UI 身份同时包含项目、路径和扫描 Hash，文件变化后旧选择不会误命中新缓存。 */
private fun ruleOccurrenceIdentity(occurrence: RuleOccurrence): String =
    "${occurrence.projectId}:${occurrence.sourcePath.toAbsolutePath().normalize()}:${occurrence.sourceChecksum}"

/**
 * 确保惰性列表中的目标行完整进入视口。
 *
 * 已完整可见时不滚动，避免用户单击屏幕内条目后列表无意义跳动；未组合、位于视口外或仅露出一部分
 * 时将目标滚到列表起始位置。调用方必须传入当前数据快照中的合法 [index]，数据变化会通过
 * `LaunchedEffect` 取消旧调用，避免继续操作过期索引。
 *
 * @param listState 当前面板的惰性列表状态，只影响内存滚动位置。
 * @param index 目标在当前可见数据列表中的零基索引，必须大于等于零。
 */
private suspend fun revealLazyListItem(listState: LazyListState, index: Int) {
    val layoutInfo = listState.layoutInfo
    val visibleItem = layoutInfo.visibleItemsInfo.firstOrNull { item -> item.index == index }
    val fullyVisible = visibleItem != null &&
        visibleItem.offset >= layoutInfo.viewportStartOffset &&
        visibleItem.offset + visibleItem.size <= layoutInfo.viewportEndOffset
    if (!fullyVisible) listState.animateScrollToItem(index)
}

/**
 * 展示项目级与用户级同名 Skill 分组，并把用户选择通过 [onSelected] 返回父级状态。
 *
 * 搜索只缩小当前筛选结果，不改变选择；来源筛选若排除了当前项，则选择该范围第一项，空范围
 * 返回 `null` 让父级同步清空中间“全部副本”，防止继续展示已不可见的旧 Skill。
 * [revealRequest] 变化表示右侧发起显式联动，此时即使目标名称没有变化，也要解除筛选遮挡并滚动定位。
 */
@Composable
private fun SkillGroupPanel(
    groups: List<SkillLibrarySourceGroup>,
    centralStatesByNormalizedName: Map<String, CentralSkillLibraryState>,
    selectedName: String?,
    revealRequest: Long,
    onSelected: (SkillLibrarySourceGroup?) -> Unit,
    modifier: Modifier,
) {
    // 查询仅控制当前面板可见项；状态随 Skill 页签 Composition 保留，不修改父级选择或扫描缓存。
    var searchQuery by remember { mutableStateOf("") }
    var selectedScope by remember { mutableStateOf(SkillGroupScopeFilter.ALL) }
    val scopedGroups = remember(groups, selectedScope, centralStatesByNormalizedName) {
        filterSkillLibraryGroupsByScope(groups, selectedScope, centralStatesByNormalizedName)
    }
    val visibleGroups = remember(scopedGroups, searchQuery) {
        filterSkillLibrarySourceGroups(scopedGroups, searchQuery)
    }
    val listState = rememberLazyListState()

    LaunchedEffect(revealRequest, selectedName, groups) {
        val targetExists = selectedName != null && groups.any { group -> group.normalizedName == selectedName }
        if (!targetExists) return@LaunchedEffect

        /*
         * 右侧中央库触发的联动优先保证目标可见。若用户此前停留在不包含目标的来源筛选或搜索结果，
         * 自动回到“全部”并清空查询；否则状态虽然选中了，列表中仍找不到高亮行。
         */
        if (scopedGroups.none { group -> group.normalizedName == selectedName }) {
            selectedScope = SkillGroupScopeFilter.ALL
        }
        if (filterSkillLibrarySourceGroups(groups, searchQuery).none { group ->
                group.normalizedName == selectedName
            }
        ) {
            searchQuery = ""
        }
    }
    LaunchedEffect(selectedName, visibleGroups) {
        val targetIndex = visibleGroups.indexOfFirst { group -> group.normalizedName == selectedName }
        if (targetIndex >= 0) revealLazyListItem(listState, targetIndex)
    }

    Panel(modifier) {
        PanelTitle("Skill 归集", fontSize = SkillPanelTitleFontSize)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SkillGroupScopeFilter.entries.forEach { scope ->
                val selected = selectedScope == scope
                val count = filterSkillLibraryGroupsByScope(
                    groups = groups,
                    scope = scope,
                    centralStatesByNormalizedName = centralStatesByNormalizedName,
                ).size
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(7.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    border = BorderStroke(
                        1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else CardBorder,
                    ),
                    onClick = {
                        selectedScope = scope
                        val nextGroups = filterSkillLibraryGroupsByScope(
                            groups = groups,
                            scope = scope,
                            centralStatesByNormalizedName = centralStatesByNormalizedName,
                        )
                        // 作用域切换必须同步修正父级选择；搜索仍保持原有“只过滤列表”语义。
                        if (nextGroups.none { group -> group.normalizedName == selectedName }) {
                            onSelected(nextGroups.firstOrNull())
                        }
                    },
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${scope.displayName} $count",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = SkillPanelBadgeFontSize,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
        SkillLibrarySearchField(
            value = searchQuery,
            placeholder = "搜索 Skill 分组",
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        )
        if (groups.isEmpty()) {
            EmptyMessage("尚未发现项目级或用户级 Skill。", fontSize = SkillPanelBodyFontSize)
        } else if (scopedGroups.isEmpty()) {
            EmptyMessage("当前筛选下没有 Skill 分组。", fontSize = SkillPanelBodyFontSize)
        } else if (visibleGroups.isEmpty()) {
            EmptyMessage("未找到匹配的 Skill 分组。", fontSize = SkillPanelBodyFontSize)
        } else {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(visibleGroups, key = SkillLibrarySourceGroup::normalizedName) { group ->
                    val selected = group.normalizedName == selectedName
                    val conflict = group.state == SkillComparisonState.VARIANTS
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                when {
                                    selected -> SelectedBackground
                                    conflict -> ConflictBackground
                                    else -> Color.Transparent
                                },
                            )
                            .clickable { onSelected(group) }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(
                                group.displayName,
                                modifier = Modifier.weight(1f),
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                fontSize = SkillPanelPrimaryFontSize,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            centralStatesByNormalizedName[group.normalizedName]?.let { state ->
                                CentralSkillLibraryBadge(state)
                            }
                        }
                        Text(
                            "${group.sourceCount} 个副本 · 项目 ${group.projectOccurrences.size} · 用户 ${group.userSources.size}",
                            fontSize = SkillPanelSecondaryFontSize,
                            color = if (conflict) ConflictText else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            group.state.displayName,
                            fontSize = SkillPanelSecondaryFontSize,
                            color = if (conflict) ConflictText else SuccessText,
                        )
                    }
                }
            }
        }
    }
}

/** 左侧归集行的中央库状态标签；绿色表示可用，橙色表示历史仍在但已停用。 */
@Composable
private fun CentralSkillLibraryBadge(state: CentralSkillLibraryState) {
    val background = if (state == CentralSkillLibraryState.ACTIVE) Color(0xFFDCFCE7) else Color(0xFFFFF7ED)
    val foreground = if (state == CentralSkillLibraryState.ACTIVE) SuccessText else InactiveText
    Surface(
        color = background,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, foreground.copy(alpha = 0.35f)),
    ) {
        Text(
            state.displayName,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            color = foreground,
            fontSize = SkillPanelBadgeFontSize,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** “全部副本”面板的作用域子页签；页签只筛选行，不清空 Diff 勾选。 */
private enum class SkillSourceScopeTab(val displayName: String) {
    ALL("全部"),
    USER("用户级"),
    PROJECT("项目级"),
}

/**
 * 以完全相同的行结构展示同名 Skill 的项目级与用户级副本。
 *
 * 两类行都提供单选高亮、独立复选框、左/右标记、路径、Hash 和导入；“打开目录”与
 * “对比中央版本库”集中放在行右键菜单，避免右侧常驻按钮挤压路径。跨页签保留勾选，
 * 所以支持“用户级 ↔ 项目级”或“用户级 ↔ 用户级”比较。组件本身不执行 IO，真实
 * 来源复核仍在应用服务完成。整行点击只更新单个普通选中项，不会代替用户勾选对比候选。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun OccurrencePanel(
    group: SkillLibrarySourceGroup?,
    centralArtifact: CentralArtifact?,
    isBusy: Boolean,
    selectedOccurrenceKeys: List<String>,
    onOccurrenceChecked: (SkillVariantSource, Boolean) -> Unit,
    onCompareSelected: (List<SkillVariantSource>) -> Unit,
    onCompareWithCentral: (SkillVariantSource) -> Unit,
    onSyncProjectFromCentral: (SkillVariantSource.Project) -> Unit,
    onRemoveRequested: (List<SkillVariantSource>) -> Unit,
    onOpenFolder: (SkillOccurrence) -> Unit,
    onImport: (SkillOccurrence) -> Unit,
    onOpenUserFolder: (UserConfigurationArtifact) -> Unit,
    onImportUser: (UserConfigurationArtifact) -> Unit,
    modifier: Modifier,
) {
    var selectedScope by remember(group?.normalizedName) { mutableStateOf(SkillSourceScopeTab.ALL) }
    // 普通行选中与 Diff 复选必须分离：这里始终只保留最后点击的一行，不参与对比数量。
    var selectedSourceKey by remember(group?.normalizedName) { mutableStateOf<String?>(null) }
    Panel(modifier) {
        SkillOccurrencePanelTitle(
            group?.let { "${it.displayName} 的全部副本" } ?: "选择同名 Skill",
        )
        if (group == null) {
            EmptyMessage("选择左侧分组查看用户级和项目级具体版本。", fontSize = SkillPanelBodyFontSize)
        } else {
            val allSources = skillVariantSources(group)
            val sourcesByKey = allSources.associateBy(::skillVariantSourceIdentity)
            val selectedSources = selectedOccurrenceKeys.mapNotNull(sourcesByKey::get)
            val visibleSources = allSources.filter { source ->
                when (selectedScope) {
                    SkillSourceScopeTab.ALL -> true
                    SkillSourceScopeTab.USER -> source is SkillVariantSource.User
                    SkillSourceScopeTab.PROJECT -> source is SkillVariantSource.Project
                }
            }
            val comparisonHint = if (group.state == SkillComparisonState.VARIANTS) {
                "当前存在多个内容 Hash。请通过复选框主动勾选恰好两个副本，勾选顺序决定左右位置；右键已勾选行移除时会按勾选项批量处理。"
            } else {
                "所有具有安全 Hash 的副本内容一致；仍可通过复选框主动勾选恰好两项核对文件结构，或在右键删除时批量处理勾选项。"
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "已勾选 ${selectedSources.size} 个对比副本",
                        fontSize = SkillPanelBodyFontSize,
                        color = when {
                            selectedSources.size == 2 -> SuccessText
                            selectedSources.size > 2 -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    TooltipBox(
                        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                        tooltip = {
                            PlainTooltip {
                                Text(comparisonHint, fontSize = SkillPanelBodyFontSize)
                            }
                        },
                        // Material3 默认 Tooltip 会在固定时长后自动关闭；持久模式保持到鼠标移出，
                        // 符合桌面端“悬停期间始终可读”的交互预期。
                        state = rememberTooltipState(isPersistent = true),
                    ) {
                        Button(
                            onClick = { onCompareSelected(selectedSources) },
                            // 按钮保持可点，以便在少选或多选时给出明确数量错误，而不是让用户猜测禁用原因。
                            enabled = !isBusy,
                        ) {
                            Text("对比所选")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkillSourceScopeTab.entries.forEach { scope ->
                        val selected = selectedScope == scope
                        Surface(
                            shape = RoundedCornerShape(7.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else CardBorder,
                            ),
                            onClick = { selectedScope = scope },
                        ) {
                            val count = when (scope) {
                                SkillSourceScopeTab.ALL -> allSources.size
                                SkillSourceScopeTab.USER -> group.userSources.size
                                SkillSourceScopeTab.PROJECT -> group.projectOccurrences.size
                            }
                            Text(
                                "${scope.displayName} $count",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontSize = SkillPanelSecondaryFontSize,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = CardBorder)
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(
                    visibleSources,
                    key = ::skillVariantSourceIdentity,
                ) { source ->
                    val key = skillVariantSourceIdentity(source)
                    val checked = key in selectedOccurrenceKeys
                    val selected = key == selectedSourceKey
                    val selectedIndex = selectedOccurrenceKeys.indexOf(key)
                    val matchesCentral = when (source) {
                        is SkillVariantSource.Project ->
                            SkillCentralMatchPolicy.matchesActiveRevision(source.occurrence, centralArtifact)
                        is SkillVariantSource.User ->
                            source.checksum != null && source.checksum == centralArtifact?.activeContentHash
                        is SkillVariantSource.Central -> true
                    }
                    val canCompare = source.checksum != null
                    val canCompareWithCentral = canCompare &&
                        centralArtifact?.activeVersionId != null &&
                        centralArtifact.workingPath != null &&
                        centralArtifact.activeContentHash != null
                    AppContextMenuArea(
                        key = key,
                        enabled = !isBusy,
                        onOpen = { selectedSourceKey = key },
                        items = {
                            buildList {
                                if (source !is SkillVariantSource.Central) {
                                    add(
                                        AppContextMenuItem("open-folder", "打开目录") {
                                            when (source) {
                                                is SkillVariantSource.Project -> onOpenFolder(source.occurrence)
                                                is SkillVariantSource.User -> onOpenUserFolder(source.artifact)
                                                is SkillVariantSource.Central -> Unit
                                            }
                                        },
                                    )
                                }
                                if (canCompareWithCentral) {
                                    add(
                                        AppContextMenuItem(
                                            "compare-central",
                                            "对比中央版本库",
                                            onClick = { onCompareWithCentral(source) },
                                        ),
                                    )
                                }
                                if (
                                    source is SkillVariantSource.Project &&
                                    centralArtifact?.activeVersionId != null &&
                                    centralArtifact.workingPath != null &&
                                    centralArtifact.activeContentHash != null
                                ) {
                                    add(
                                        AppContextMenuItem(
                                            id = "sync-project-from-central",
                                            label = "从中央版本库同步到项目",
                                            onClick = { onSyncProjectFromCentral(source) },
                                        ),
                                    )
                                }
                                if (source !is SkillVariantSource.Central) {
                                    val removalSources = skillRemovalSourcesForContextMenu(
                                        rightClickedSource = source,
                                        selectedOccurrenceKeys = selectedOccurrenceKeys,
                                        sourcesByKey = sourcesByKey,
                                    )
                                    add(
                                        AppContextMenuItem(
                                            id = "remove-skill",
                                            label = if (removalSources.size > 1) {
                                                "移除选中的 ${removalSources.size} 个 Skill"
                                            } else {
                                                "移除 Skill"
                                            },
                                            tone = AppContextMenuTone.DANGER,
                                            onClick = { onRemoveRequested(removalSources) },
                                        ),
                                    )
                                }
                            }
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) SelectedBackground else Color.Transparent)
                                // 整行是常规单选，只负责当前行高亮；Diff 候选只能由左侧复选框显式改变。
                                .clickable(enabled = !isBusy) { selectedSourceKey = key }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { onOccurrenceChecked(source, it) },
                                    enabled = canCompare && !isBusy,
                                    modifier = Modifier.size(SkillOccurrenceCheckboxSize),
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        skillVariantSourceTitle(source),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = SkillPanelPrimaryFontSize,
                                    )
                                    Text(
                                        skillVariantSourceMetadata(source),
                                        fontSize = SkillPanelSecondaryFontSize,
                                        color = Color(0xFF64748B),
                                    )
                                    SkillSourceScopeBadge(source)
                                    if (matchesCentral) {
                                        SkillCentralMatchBadge()
                                    }
                                    if (selectedIndex >= 0) {
                                        Text(
                                            when (selectedIndex) {
                                                0 -> "左侧"
                                                1 -> "右侧"
                                                else -> "候选 ${selectedIndex + 1}"
                                            },
                                            modifier = Modifier
                                                // 左右侧标记是当前选择提示，跟随主题容器色而不是固定蓝色。
                                                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(4.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                            fontSize = SkillPanelBadgeFontSize,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                Text(
                                    source.path.toString(),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = SkillPanelSecondaryFontSize,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                source.checksum?.let { checksum ->
                                    HashText(
                                        hash = checksum,
                                        fontSize = SkillPanelSecondaryFontSize,
                                    )
                                } ?: Text(
                                    "缺少安全 Hash，请重新扫描",
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = SkillPanelSecondaryFontSize,
                                )
                            }
                            CompactDensity(scale = SkillImportButtonAdditionalScale) {
                                Button(
                                    onClick = {
                                        when (source) {
                                            is SkillVariantSource.Project -> onImport(source.occurrence)
                                            is SkillVariantSource.User -> onImportUser(source.artifact)
                                            is SkillVariantSource.Central -> Unit
                                        }
                                    },
                                    enabled = !isBusy && source.checksum != null,
                                ) {
                                    Text("导入制品库")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 中部副本面板标题及目录发现提示。
 *
 * `?` 图标采用持久悬停 Tooltip，用户移出后才关闭，适合桌面端核对多行目录关系；它只展示
 * [SkillDirectoryDiscoveryTipText]，不触发扫描、设置切换或任何文件系统操作。
 *
 * @param text 当前 Skill 名称派生的面板标题；没有选中分组时使用引导文案。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SkillOccurrencePanelTitle(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = SkillPanelTitleFontSize)
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = {
                PlainTooltip(modifier = Modifier.widthIn(min = 480.dp, max = 620.dp)) {
                    Text(
                        SkillDirectoryDiscoveryTipText,
                        // 目录关系是需要逐行核对的帮助正文，使用强调正文而不是列表辅助文字尺寸。
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        fontSize = AppTextSize.bodyEmphasis,
                        lineHeight = 21.sp,
                    )
                }
            },
            state = rememberTooltipState(isPersistent = true),
        ) {
            Surface(
                modifier = Modifier.size(22.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "?",
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        // 问号保持正文尺寸，确保紧凑圆形入口在中间栏标题旁仍清晰可辨。
                        fontSize = SkillPanelBodyFontSize,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/**
 * 批量移除在 UI 层的执行摘要。
 *
 * 文件删除、备份和审计仍由应用服务逐项完成；该结构只帮助 Compose 在成功、部分成功和刷新失败之间
 * 给出准确反馈，并避免把批量中已经完成的目录因为后续失败而继续显示为旧状态。
 */
private data class SkillRemovalUiExecutionResult(
    val completedPlans: List<SkillScopedRemovalPlan>,
    val failure: Throwable?,
    val projectRefreshFailed: Boolean,
)

/**
 * 项目级/用户级 Skill 目录移除的最终确认框。
 *
 * 文案明确指出该动作会修改真实物理目录，并保留可审计备份；确认按钮在后台执行期间禁用，避免同一
 * 计划重复提交。中央制品与其它同名副本不受影响，订阅语义仍由同步中心独立管理。
 */
@Composable
private fun SkillScopedRemovalConfirmationDialog(
    batchPlan: SkillScopedRemovalBatchPlan,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(if (batchPlan.plans.size > 1) "确认批量移除 Skill？" else "确认移除 Skill？") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("将移除 ${batchPlan.plans.size} 个项目级/用户级 Skill 物理副本。")
                batchPlan.plans.forEach { plan ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${plan.scope.displayName} · ${plan.skillName}", fontWeight = FontWeight.SemiBold)
                        Text(plan.targetPath.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("执行前会重新校验目录 Hash，并创建可从操作日志定位的完整备份；中央制品和其它同名副本不会被删除。")
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !isBusy) { Text(if (isBusy) "移除中…" else "确认移除") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) { Text("返回") }
        },
    )
}

/** 统一副本行中的作用域徽章；它不改变来源类型，只帮助用户辨识。 */
@Composable
private fun SkillSourceScopeBadge(source: SkillVariantSource) {
    val label = when (source) {
        is SkillVariantSource.Project -> "项目级"
        is SkillVariantSource.User -> "用户级"
        is SkillVariantSource.Central -> "中央"
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            fontSize = SkillPanelBadgeFontSize,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/**
 * 用户级和项目级来源共用的“已入库”标记。
 *
 * 文案虽简化为“已入库”，显示条件仍是该物理副本的完整 Hash 等于同名中央 Skill
 * 的 ACTIVE Revision Hash；历史版本、已停用制品或仅同名不显示此标记。
 */
@Composable
private fun SkillCentralMatchBadge() {
    Surface(
        color = Color(0xFFDCFCE7),
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, Color(0xFF86EFAC)),
    ) {
        Text(
            "已入库",
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            color = Color(0xFF166534),
            fontSize = SkillPanelBadgeFontSize,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 使用项目、工具和规范化路径标识一个扫描副本；Hash 变化后仍视为同一位置。 */
private fun occurrenceIdentity(occurrence: SkillOccurrence): String =
    "${occurrence.projectId}:${occurrence.tool}:${occurrence.path.toAbsolutePath().normalize()}"

/** 按“用户级在前、项目级在后”构建同名组的统一物理副本列表。 */
private fun skillVariantSources(group: SkillLibrarySourceGroup): List<SkillVariantSource> =
    group.userSources.map(SkillVariantSource::User) +
        group.projectOccurrences.map(SkillVariantSource::Project)

/**
 * 为统一副本选择生成带作用域前缀的稳定键。
 *
 * 即使用户目录和项目目录文本恰好相同，两者也不会在 Compose LazyColumn 或复选状态
 * 中互相覆盖。
 */
internal fun skillVariantSourceIdentity(source: SkillVariantSource): String = when (source) {
    is SkillVariantSource.Project -> "project:${occurrenceIdentity(source.occurrence)}"
    is SkillVariantSource.User -> "user:${source.path.toAbsolutePath().normalize()}"
    is SkillVariantSource.Central -> "central:${source.artifact.id}:${source.artifact.activeVersionId}"
}

/**
 * 计算“全部副本”右键移除的实际作用范围。
 *
 * 只有当被右击行本身也在当前勾选集合里时，才把勾选的项目级/用户级来源作为批量删除对象；否则
 * 退回只删除被右击行。这样既能复用用户刚刚明确勾选的批量意图，也不会因为页面残留的 Diff 勾选
 * 把一次普通右键误扩大到其它目录。中央来源不进入物理目录移除协议。
 */
internal fun skillRemovalSourcesForContextMenu(
    rightClickedSource: SkillVariantSource,
    selectedOccurrenceKeys: List<String>,
    sourcesByKey: Map<String, SkillVariantSource>,
): List<SkillVariantSource> {
    require(rightClickedSource !is SkillVariantSource.Central) { "中央 Skill 不支持通过副本行批量移除。" }
    val rightClickedKey = skillVariantSourceIdentity(rightClickedSource)
    val selectedSources = selectedOccurrenceKeys
        .mapNotNull(sourcesByKey::get)
        .filterNot { source -> source is SkillVariantSource.Central }
    return if (rightClickedKey in selectedOccurrenceKeys && selectedSources.isNotEmpty()) {
        selectedSources
    } else {
        listOf(rightClickedSource)
    }
}

/** 统一副本行和 Diff 标题使用的主标签。 */
private fun skillVariantSourceTitle(source: SkillVariantSource): String = when (source) {
    is SkillVariantSource.Project -> source.occurrence.projectName
    is SkillVariantSource.User -> source.artifact.tools.sortedBy(ToolType::ordinal)
        .joinToString("/") { tool -> tool.displayName }
    is SkillVariantSource.Central -> "中央版本库"
}

/** 统一副本行和 Diff 标题使用的工具摘要。 */
private fun skillVariantSourceMetadata(source: SkillVariantSource): String = when (source) {
    is SkillVariantSource.Project -> source.occurrence.tool.displayName
    is SkillVariantSource.User -> "当前用户"
    is SkillVariantSource.Central -> "ACTIVE r${source.artifact.activeCatalogRevision ?: "-"}"
}

/** Diff 来源的作用域文案；中央 ACTIVE 来源保持独立语义，不伪装成项目级。 */
private fun skillVariantSourceScopeLabel(source: SkillVariantSource): String = when (source) {
    is SkillVariantSource.Project -> "项目级"
    is SkillVariantSource.User -> "用户级"
    is SkillVariantSource.Central -> "中央"
}

/**
 * 在改变同名中央 Skill ACTIVE 内容前展示文件级和逐行 Diff，并取得一次显式确认。
 *
 * 弹窗只消费应用服务已经完成实时 Hash 复核的只读快照，不再次读取来源或中央文件。用户点击确认后，
 * 父级仅携带绑定两侧完整 Hash 的一次性授权重试；应用服务仍会重新校验，因此弹窗停留期间的外部修改
 * 不会被本次确认静默覆盖。取消没有任何文件、Revision 或 SQLite 副作用。
 */
@Composable
internal fun CentralSkillImportConfirmationDialog(
    conflict: SkillCentralImportConflict,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var selectedFilePath by remember(conflict) { mutableStateOf(conflict.files.firstOrNull()?.relativePath) }
    var fileListWidth by remember(conflict) { mutableStateOf(230.dp) }
    val selectedFile = conflict.files.firstOrNull { file -> file.relativePath == selectedFilePath }
    val dialogState = rememberDialogState(width = 1300.dp, height = 820.dp)

    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = "确认更新中央 Skill",
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxWidth().background(ConflictBackground).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        "中央制品库已存在 ${conflict.artifact.name}",
                        fontWeight = FontWeight.Bold,
                        color = ConflictText,
                    )
                    Text(
                        "确认后会把待导入版本设为新的 ACTIVE Revision；项目和用户副本不会在此步骤被修改。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        HashText(conflict.incomingHash, prefix = "待导入", fontSize = 10.sp)
                        conflict.centralHash?.let { hash -> HashText(hash, prefix = "中央现有", fontSize = 10.sp) }
                    }
                }
                HorizontalDivider(color = CardBorder)
                if (conflict.files.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("未发现文件级差异；请核对两侧完整 Hash 后再决定是否更新。", color = ConflictText)
                    }
                } else {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Surface(
                            modifier = Modifier.width(fileListWidth).fillMaxHeight(),
                            color = Color(0xFFFAFAFA),
                        ) {
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(conflict.files, key = SkillVariantFileDiff::relativePath) { file ->
                                    val selected = file.relativePath == selectedFilePath
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (selected) SelectedBackground else Color.Transparent)
                                            .clickable { selectedFilePath = file.relativePath }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            file.relativePath,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            file.changeType.displayName,
                                            fontSize = 11.sp,
                                            color = variantChangeColor(file.changeType),
                                        )
                                    }
                                }
                            }
                        }
                        DiffFileListResizeHandle { horizontalDelta ->
                            fileListWidth = resizeDiffFileListWidth(fileListWidth, horizontalDelta)
                        }
                        selectedFile?.let { file ->
                            SkillSideBySideFileDiffPanel(
                                file = file,
                                left = SkillDiffSideDescriptor(
                                    title = "待导入 · ${conflict.incomingName}",
                                    metadata = "来源版本",
                                    path = conflict.incomingLocation,
                                ),
                                right = SkillDiffSideDescriptor(
                                    title = "中央现有 · ${conflict.artifact.name}",
                                    metadata = "ACTIVE r${conflict.artifact.activeCatalogRevision ?: "-"}",
                                    path = conflict.artifact.workingPath?.toString().orEmpty(),
                                ),
                                applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                }
                HorizontalDivider(color = CardBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Box(Modifier.width(10.dp))
                    Button(onClick = onConfirm) {
                        Text("确认导入并更新中央版本")
                    }
                }
            }
        }
    }
}

/**
 * 展示两个 Skill 项目级、用户级或中央 ACTIVE 来源的文件级与逐行文本差异（“Diff 双栏”弹窗）。
 *
 * ### 完整用户操作流
 * 1. 在“全部副本”的全部/用户级/项目级子页签中依次勾选两个副本（第一个为左侧）；
 * 2. 点击“对比所选”，父级调用 `service.compareSkillSources` 在 IO 线程完成作用域复核、文件读取、
 *    哈希比较和逐行 Diff 计算，返回不可变的 [SkillVariantComparison] 结果后再打开本弹窗；
 * 3. 弹窗左侧文件列表展示每个发生变化的相对路径及其变化类型（仅左/内容不同/仅右）；
 * 4. 点击某个文件后，右侧区域用 [SkillSideBySideFileDiffPanel] 以左右两栏对齐的方式展示该文件
 *    的逐行差异，类似常见 IDE 的对比视图；
 * 5. 用户确认想要采用哪一侧后，点击底部“导入左侧”或“导入右侧”按钮，实际导入动作仍由
 *    父级按强类型来源分发到项目或用户导入用例完成；中央来源是只读基准，不显示导入按钮。
 *
 * 本弹窗组件自身只消费已经生成好的不可变比较结果用于展示，不会在组合（UI 渲染）阶段
 * 读取任何文件，也不直接执行导入逻辑。
 */
@Composable
private fun VariantComparisonDialog(
    comparison: SkillVariantComparison,
    onDismiss: () -> Unit,
    onImport: (SkillVariantSource) -> Unit,
) {
    var selectedFilePath by remember(comparison) {
        mutableStateOf(comparison.files.firstOrNull()?.relativePath)
    }
    // 副本对比与同步 Diff 采用同一伸缩边界；比较对象变化时恢复该窗口原有的 230dp 默认宽度。
    var fileListWidth by remember(comparison) { mutableStateOf(230.dp) }
    val selectedFile = comparison.files.firstOrNull { it.relativePath == selectedFilePath }
    val leftOnlyCount = comparison.files.count { it.changeType == SkillVariantFileChangeType.ONLY_LEFT }
    val modifiedCount = comparison.files.count { it.changeType == SkillVariantFileChangeType.MODIFIED }
    val rightOnlyCount = comparison.files.count { it.changeType == SkillVariantFileChangeType.ONLY_RIGHT }

    val dialogState = rememberDialogState(width = 1300.dp, height = 820.dp)
    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = "Skill 副本差异",
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 工具栏保持紧凑，只展示当前文件与差异统计，不再占用内容区展示大型来源卡片。
                Row(
                    modifier = Modifier.fillMaxWidth().height(52.dp).background(Color(0xFFF8FAFC)).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            selectedFile?.relativePath ?: "Skill 副本差异",
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                        )
                        Text(
                            "仅左 $leftOnlyCount  修改 $modifiedCount  仅右 $rightOnlyCount",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = CardBorder)
                if (comparison.files.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("两个 Skill 副本内容完全一致。", color = SuccessText, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    ) {
                        // 多文件 Skill 仍需文件导航，但把宽度压缩，让左右正文获得主要空间。
                        Surface(
                            modifier = Modifier.width(fileListWidth).fillMaxHeight(),
                            color = Color(0xFFFAFAFA),
                        ) {
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(comparison.files, key = SkillVariantFileDiff::relativePath) { file ->
                                    val selected = file.relativePath == selectedFilePath
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (selected) SelectedBackground else Color.Transparent)
                                            .clickable { selectedFilePath = file.relativePath }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            file.relativePath,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            file.changeType.displayName,
                                            fontSize = 11.sp,
                                            color = variantChangeColor(file.changeType),
                                        )
                                    }
                                }
                            }
                        }
                        DiffFileListResizeHandle { horizontalDelta ->
                            fileListWidth = resizeDiffFileListWidth(fileListWidth, horizontalDelta)
                        }
                        selectedFile?.let { file ->
                            SkillSideBySideFileDiffPanel(
                                file = file,
                                left = SkillDiffSideDescriptor(
                                    title = "左侧 · ${skillVariantSourceTitle(comparison.left)}",
                                    metadata = "${skillVariantSourceScopeLabel(comparison.left)} · " +
                                        skillVariantSourceMetadata(comparison.left),
                                    path = comparison.left.path.toString(),
                                ),
                                right = SkillDiffSideDescriptor(
                                    title = "右侧 · ${skillVariantSourceTitle(comparison.right)}",
                                    metadata = "${skillVariantSourceScopeLabel(comparison.right)} · " +
                                        skillVariantSourceMetadata(comparison.right),
                                    path = comparison.right.path.toString(),
                                ),
                                applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                }
                HorizontalDivider(color = CardBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("暂不选择") }
                    // 中央 ACTIVE 版本只是只读比较基准。普通副本间比较仍保留左右两个导入入口，
                    // 与中央比较时则只留下实际项目级/用户级副本的导入入口。
                    val importableSources = listOf(
                        "左侧" to comparison.left,
                        "右侧" to comparison.right,
                    ).filterNot { (_, source) -> source is SkillVariantSource.Central }
                    importableSources.forEach { (side, source) ->
                        Box(Modifier.width(8.dp))
                        Button(onClick = { onImport(source) }) {
                            Text("导入$side：${skillVariantSourceTitle(source)}")
                        }
                    }
                }
            }
        }
    }
}

/** 返回文件级差异的稳定语义色；红色代表左侧独有，绿色代表右侧独有。 */
private fun variantChangeColor(type: SkillVariantFileChangeType): Color = when (type) {
    SkillVariantFileChangeType.ONLY_LEFT -> Color(0xFFB91C1C)
    SkillVariantFileChangeType.MODIFIED -> InactiveText
    SkillVariantFileChangeType.ONLY_RIGHT -> SuccessText
}


/**
 * 展示 local 制品、Revision 历史以及行级管理入口。
 *
 * 底部固定保留“同步”按钮且只对 ACTIVE 制品开放；刷新与直接导入位于 Skill 页顶部操作区。
 * 打开目录、编辑、取消生效和移除移动到每条中央 Skill 的右键菜单，动作始终捕获被右击的
 * 行，不依赖此前选择。停用与移除仍由父级先读取影响并弹出确认，本组件不会直接修改数据库、
 * 中央内容或项目文件。
 *
 * @param artifacts 当前页签类型的全部 local 中央制品，包含 ACTIVE 与未激活制品。
 * @param selectedArtifact 当前高亮制品；允许为空，用于驱动 Revision 历史和底部管理按钮。
 * @param revisions 当前高亮制品的 Revision 历史；允许为空。
 * @param revealRequest 左侧归集发出的联动序号；变化时解除搜索遮挡并把目标完整滚入可视区。
 * @param onArtifactSelected 单击中央制品后的选择回调，不执行管理或同步。
 * @param onDeactivateRequested 请求取消 ACTIVE 的回调，父级负责影响查询和二次确认。
 * @param onRemoveRequested 请求移除中央制品的回调，父级负责影响查询和二次确认。
 * @param onSyncRequested ACTIVE 制品点击底部“同步”后的导航回调，不直接修改订阅。
 * @param onOpenFolderRequested 行右键“打开本地文件夹”回调，定位平铺中央工作目录。
 * @param onEditRequested 行右键“编辑 Skill 文件”回调，加载多文件编辑器；保存后自动登记 Revision。
 * @param isBusy 页面后台任务状态；忙碌时隐藏同步菜单并禁用管理按钮。
 * @param modifier 调用方提供的面板尺寸约束。
 */
@Composable
private fun CentralLibraryPanel(
    artifacts: List<CentralArtifact>,
    selectedArtifact: CentralArtifact?,
    revisions: List<ArtifactRevision>,
    revealRequest: Long,
    onArtifactSelected: (CentralArtifact) -> Unit,
    onDeactivateRequested: (CentralArtifact) -> Unit,
    onRemoveRequested: (CentralArtifact) -> Unit,
    onSyncRequested: (CentralArtifact) -> Unit,
    onOpenFolderRequested: (CentralArtifact) -> Unit,
    onEditRequested: (CentralArtifact) -> Unit,
    isBusy: Boolean,
    modifier: Modifier,
) {
    // 中央库搜索只过滤制品主列表；当前选中项与 Revision 历史保持不变，避免查询时丢失操作现场。
    var searchQuery by remember { mutableStateOf("") }
    val visibleArtifacts = remember(artifacts, searchQuery) { filterCentralSkills(artifacts, searchQuery) }
    val listState = rememberLazyListState()

    LaunchedEffect(revealRequest, selectedArtifact?.id, artifacts) {
        val targetExists = selectedArtifact != null && artifacts.any { artifact -> artifact.id == selectedArtifact.id }
        if (!targetExists) return@LaunchedEffect

        // 左侧联动的目标可能被中央库搜索条件隐藏；显式定位优先于保留旧查询现场。
        if (filterCentralSkills(artifacts, searchQuery).none { artifact -> artifact.id == selectedArtifact.id }) {
            searchQuery = ""
        }
    }
    LaunchedEffect(revealRequest, selectedArtifact?.id, visibleArtifacts) {
        val targetIndex = visibleArtifacts.indexOfFirst { artifact -> artifact.id == selectedArtifact?.id }
        if (targetIndex >= 0) revealLazyListItem(listState, targetIndex)
    }

    Panel(modifier) {
        PanelTitle("中央制品库", fontSize = SkillPanelTitleFontSize)
        SkillLibrarySearchField(
            value = searchQuery,
            placeholder = "搜索中央 Skill",
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        )
        if (artifacts.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "点击顶部“导入”选择 Skill 目录，或复制到 registry/local/skills 后点击顶部“刷新”。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = SkillPanelBodyFontSize,
                )
            }
        } else {
            if (visibleArtifacts.isEmpty()) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "未找到匹配的中央 Skill。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = SkillPanelBodyFontSize,
                    )
                }
            } else {
                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                    items(visibleArtifacts, key = CentralArtifact::id) { artifact ->
                        val selected = artifact.id == selectedArtifact?.id
                        val isActive = artifact.activeVersionId != null
                        AppContextMenuArea(
                            key = artifact.id,
                            enabled = !isBusy,
                            onOpen = {
                                selectCentralArtifactBeforeOpeningContextMenu(
                                    artifact = artifact,
                                    onArtifactSelected = onArtifactSelected,
                                    openMenu = {},
                                )
                            },
                            items = {
                                buildList {
                                    if (artifact.workingPath != null) {
                                        add(AppContextMenuItem("open-folder", "打开本地文件夹", onClick = { onOpenFolderRequested(artifact) }))
                                        add(AppContextMenuItem("edit", "编辑 Skill 文件", onClick = { onEditRequested(artifact) }))
                                    }
                                    if (isActive) {
                                        add(AppContextMenuItem("deactivate", "取消生效", onClick = { onDeactivateRequested(artifact) }))
                                    }
                                    add(
                                        AppContextMenuItem(
                                            "remove",
                                            "移除中央制品",
                                            tone = AppContextMenuTone.DANGER,
                                            onClick = { onRemoveRequested(artifact) },
                                        ),
                                    )
                                }
                            },
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (selected) SelectedBackground else Color.Transparent)
                                    .clickable { onArtifactSelected(artifact) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    artifact.name,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    fontSize = SkillPanelPrimaryFontSize,
                                )
                                if (isActive) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "生效中 r${artifact.activeCatalogRevision}",
                                            fontSize = SkillPanelSecondaryFontSize,
                                            color = SuccessText,
                                        )
                                        artifact.activeContentHash?.let { hash ->
                                            HashText(
                                                hash = hash,
                                                fontSize = SkillPanelSecondaryFontSize,
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        "未激活 · 保留历史 Revision",
                                        fontSize = SkillPanelSecondaryFontSize,
                                        color = InactiveText,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Text(
                "Revision 历史",
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                fontWeight = FontWeight.SemiBold,
                fontSize = SkillPanelSectionFontSize,
            )
            // 历史区只承担版本速查，不再与中央制品列表平分高度；少量 Revision 按内容收缩，
            // 超过上限后在 120dp 内部滚动，确保上方制品列表始终获得主要展示空间。
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
                items(revisions, key = ArtifactRevision::id) { revision ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "r${revision.catalogRevision}",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = SkillPanelBodyFontSize,
                        )
                        Text(
                            revision.status.displayName,
                            fontSize = SkillPanelSecondaryFontSize,
                            color = when (revision.status) {
                                RevisionStatus.ACTIVE -> SuccessText
                                RevisionStatus.INACTIVE -> InactiveText
                                RevisionStatus.CANDIDATE, RevisionStatus.SUPERSEDED -> Color(0xFF64748B)
                            },
                        )
                        HashText(
                            hash = revision.contentHash,
                            fontSize = SkillPanelSecondaryFontSize,
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Button(
                onClick = { selectedArtifact?.let(onSyncRequested) },
                enabled = selectedArtifact?.activeVersionId != null && !isBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("同步")
            }
        }
    }
}

/**
 * 保证中央 Skill 右键菜单打开前先完成当前行选择。
 *
 * 选择必须发生在菜单状态切换之前，Compose 才能在菜单出现的同一帧更新行背景，并让 Revision 历史
 * 与右键目标保持一致。菜单项仍直接捕获 [artifact]，不会依赖异步重组后的旧选择。若选择回调失败，
 * 菜单不会打开，避免视觉高亮与操作对象分离。
 *
 * @param artifact 本次右击的中央 Skill 稳定快照。
 * @param onArtifactSelected 同步更新中央制品选择的回调；其后可能异步加载 Revision。
 * @param openMenu 在原指针位置打开菜单的回调，只能在选择成功后执行一次。
 */
internal fun selectCentralArtifactBeforeOpeningContextMenu(
    artifact: CentralArtifact,
    onArtifactSelected: (CentralArtifact) -> Unit,
    openMenu: () -> Unit,
) {
    onArtifactSelected(artifact)
    openMenu()
}

/**
 * 展示停用或移除动作的最终确认。
 *
 * 弹窗明确区分“保留历史”和“删除元数据并移入回收区”，同时展示最新 Revision/订阅影响；
 * 两种动作均声明不会修改微服务项目文件，避免用户误判操作范围。
 */
@Composable
private fun ArtifactActionConfirmationDialog(
    action: ArtifactManagementAction,
    impact: ArtifactRemovalImpact,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val isRemoval = action == ArtifactManagementAction.REMOVE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isRemoval) "确认移除中央制品？" else "确认取消生效？") },
        text = {
            Text(
                if (isRemoval) {
                    "${impact.artifact.name} 包含 ${impact.revisionCount} 个 Revision，并关联 ${impact.subscriptionCount} 个订阅。确认后制品元数据与订阅会删除，中央快照会暂存到 .trash；微服务项目文件不会被删除。"
                } else {
                    "${impact.artifact.name} 包含 ${impact.revisionCount} 个 Revision，并关联 ${impact.subscriptionCount} 个订阅。确认后当前 Revision 会显示为“已停用”，全部历史和中央快照保留，现有订阅会停用；微服务项目文件不会改变。"
                },
            )
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(if (isRemoval) "确认移除" else "确认取消")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("返回") }
        },
    )
}

/** 提供统一白色圆角边框容器，content 在同一个 ColumnScope 中布局。 */
@Composable
private fun Panel(
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Column(content = content)
    }
}

/**
 * 展示面板标题；文本为空时仍保留标准内边距。
 *
 * @param text 标题文本。
 * @param fontSize 当前面板需要的字号；Skill 三栏可提高一档，旧 Rule 面板保持原默认值。
 */
@Composable
private fun PanelTitle(
    text: String,
    fontSize: TextUnit = 15.sp,
) {
    Text(text, modifier = Modifier.padding(14.dp), fontWeight = FontWeight.SemiBold, fontSize = fontSize)
}

/**
 * 在剩余面板空间中央展示空状态说明。
 *
 * @param text 空状态文案。
 * @param fontSize 文案字号；默认保持旧页面尺寸，Skill 三栏按当前可读性要求显式提高。
 */
@Composable
private fun EmptyMessage(
    text: String,
    fontSize: TextUnit = 12.sp,
) {
    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = fontSize)
    }
}
