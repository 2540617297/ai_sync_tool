package com.ttxp.aisync.ui.projects

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.UserConfigurationGroupingService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.EffectiveArtifactGroup
import com.ttxp.aisync.domain.EffectiveArtifactState
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import com.ttxp.aisync.ui.components.ResizableHorizontalTable
import com.ttxp.aisync.ui.components.ResizableTableHeaderCell
import com.ttxp.aisync.ui.components.rememberResizableTableColumnState
import java.nio.file.Path
import java.util.Locale

/** 用户环境与项目关系面板共享的浅色边框，保持与现有项目页卡片一致。 */
private val EnvironmentCardBorder = Color(0xFFE2E8F0)

/** 关系表头背景色；只建立分组层级，不承担选中或错误语义。 */
private val EnvironmentHeaderBackground = Color(0xFFF8FAFC)

/** 需要人工检查的提示色，保持低饱和以免把只读发现误解为执行失败。 */
private val AttentionColor = Color(0xFFD97706)

/** 工具支持状态使用低饱和绿色，突出肯定结论但不与同步成功状态混淆。 */
private val ToolSupportedBackground = Color(0xFFECFDF5)

/** 工具不支持状态使用中性背景，明确展示否定结论且不误报为错误。 */
private val ToolUnsupportedBackground = Color(0xFFF1F5F9)

/** 项目关系表固定展示的三种宿主工具；显式顺序保证表头与正文不会随枚举扩展而错位。 */
private val ProjectRelationTools = listOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE)

/** 项目关系表行左右内边距，作为不可拖动宽度参与横向溢出计算。 */
private val ProjectRelationTableHorizontalPadding = 10.dp

/**
 * 项目配置关系表的稳定列下标。
 *
 * 三个工具各占独立列，让 Codex、Cursor、Claude 的支持状态可以纵向快速核对；所有表头、正常行和
 * 问题行都必须使用相同下标读取共享列宽，避免用户拖动后出现错列。
 */
private object ProjectRelationTableColumnIndex {
    const val NAME = 0
    const val TYPE = 1
    const val CODEX = 2
    const val CURSOR = 3
    const val CLAUDE = 4
    const val SOURCE = 5
    const val STATUS = 6
}

/** 项目关系表各列的初始偏好宽度，兼顾名称、来源摘要和三个工具状态。 */
private val ProjectRelationTableInitialWidths = listOf(190.dp, 82.dp, 86.dp, 86.dp, 86.dp, 154.dp, 142.dp)

/** 各列允许缩小到的最小可读宽度；总和超过窄视口时由横向滚动承载，不继续压缩。 */
private val ProjectRelationTableMinimumWidths = listOf(140.dp, 68.dp, 76.dp, 76.dp, 76.dp, 118.dp, 108.dp)

/** 当前用户环境右侧列表的初始列宽；与项目关系表复用同一横向滚动交互。 */
private val UserArtifactTableInitialWidths = listOf(238.dp, 82.dp, 150.dp, 92.dp, 72.dp)

/** 用户环境列表最小列宽，确保名称、工具集合和详情入口在窄窗口下仍可辨识。 */
private val UserArtifactTableMinimumWidths = listOf(150.dp, 68.dp, 112.dp, 76.dp, 64.dp)

/**
 * 项目详情的一级作用域视图。
 *
 * 这组状态只改变当前内存列表的过滤方式，不重新扫描、不修改用户目录，也不创建同步计划。
 */
internal enum class ProjectConfigurationView(val displayName: String) {
    /**
     * 用户级与项目级按逻辑身份合并后的全部可观察配置。
     *
     * 其中可能包含不一致或需要检查的条目，不能命名为“有效配置”，否则会让用户误以为应用已经
     * 验证所有配置均被宿主实际加载。
     */
    ALL("全部配置"),

    /** 至少存在一个当前项目物理来源的关系。 */
    PROJECT("项目级"),

    /** 至少存在一个用户级物理来源、会被当前项目会话观察到的关系。 */
    USER_INHERITED("用户级继承"),

    /** 内容不一致或工具优先级无法安全证明的关系。 */
    ATTENTION("不一致"),
}

/**
 * 项目页首次组合时使用的一级作用域。
 *
 * 默认只展示至少包含一个项目物理来源的逻辑配置；该值只影响界面初始筛选，不触发扫描、写盘或
 * 同步。用户随后选择其它作用域时，页面仍按其选择保留状态。
 */
internal val DefaultProjectConfigurationView: ProjectConfigurationView = ProjectConfigurationView.PROJECT

/**
 * 用户环境右侧详情面板。
 *
 * @param result 当前用户级只读扫描快照；加载中时为 `null`。
 * @param selectedTool 左侧用户环境子节点选择的工具；`null` 表示全部工具。
 * @param onSelectedToolChanged 右侧工具筛选变化回调，无 IO 副作用。
 * @param isBusy 页面是否正在扫描或执行其它项目操作。
 * @param onRefresh 重新扫描用户目录的回调。
 * @param onOpenPath 受控打开用户主目录、配置目录或文件父目录的回调。
 * @param onArtifactSelected 点击用户级逻辑制品行后打开统一详情抽屉的回调。
 * @param modifier 外部布局约束。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun UserEnvironmentPanel(
    result: UserEnvironmentScanResult?,
    selectedTool: ToolType?,
    onSelectedToolChanged: (ToolType?) -> Unit,
    isBusy: Boolean,
    onRefresh: () -> Unit,
    onOpenPath: (Path) -> Unit,
    onArtifactSelected: (UserConfigurationArtifactGroup) -> Unit,
    modifier: Modifier,
) {
    var selectedType by remember { mutableStateOf<ArtifactType?>(null) }
    val artifactGroups = remember(result?.artifacts) {
        UserConfigurationGroupingService.group(result?.artifacts.orEmpty())
    }
    val visibleArtifacts = remember(artifactGroups, selectedTool, selectedType) {
        artifactGroups.filter { group ->
            (selectedTool == null || selectedTool in group.tools) &&
                (selectedType == null || group.type == selectedType)
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, EnvironmentCardBorder),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("当前用户环境", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(
                        result?.userHome?.toString() ?: "正在读取用户级配置位置…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                result?.let { snapshot ->
                    OutlinedButton(onClick = { onOpenPath(snapshot.userHome) }, enabled = !isBusy) {
                        Text("打开用户目录")
                    }
                }
                Button(onClick = onRefresh, enabled = !isBusy) { Text("刷新") }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    "这里只读展示用户级 Skill、MCP、Rule；不会把用户目录登记为项目，也不会自动写入或同步。",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                UserToolFilterChip(
                    label = "全部工具",
                    count = artifactGroups.size,
                    selected = selectedTool == null,
                    onClick = { onSelectedToolChanged(null) },
                )
                ToolType.entries.forEach { tool ->
                    UserToolFilterChip(
                        label = tool.displayName,
                        count = artifactGroups.count { group -> tool in group.tools },
                        selected = selectedTool == tool,
                        onClick = { onSelectedToolChanged(tool) },
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                UserTypeFilterChip(
                    label = "全部",
                    count = artifactGroups.count { group -> selectedTool == null || selectedTool in group.tools },
                    selected = selectedType == null,
                    onClick = { selectedType = null },
                )
                ArtifactType.entries.forEach { type ->
                    UserTypeFilterChip(
                        label = type.displayName,
                        count = artifactGroups.count { group ->
                            group.type == type && (selectedTool == null || selectedTool in group.tools)
                        },
                        selected = selectedType == type,
                        onClick = { selectedType = type },
                    )
                }
            }

            if (result == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在扫描已知用户级配置位置…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@Column
            }

            if (result.issues.isNotEmpty()) {
                Text(
                    "有 ${result.issues.size} 个位置读取失败；其它用户级配置仍已正常展示。",
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 11.sp,
                )
            }

            UserArtifactTable(
                artifacts = visibleArtifacts,
                onArtifactSelected = onArtifactSelected,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        }
    }
}

/** 工具筛选 Chip 的一致样式封装。 */
@Composable
private fun UserToolFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text("$label $count") },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
    )
}

/** 制品类型筛选 Chip 使用紧凑高度，作为工具筛选的第二层。 */
@Composable
private fun UserTypeFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text("$label $count", fontSize = 11.sp) },
        modifier = Modifier.height(32.dp),
        shape = RoundedCornerShape(6.dp),
    )
}

/** 用户逻辑制品明细表；Skill/MCP 同名来源只显示一行，物理路径统一进入详情抽屉。 */
@Composable
private fun UserArtifactTable(
    artifacts: List<UserConfigurationArtifactGroup>,
    onArtifactSelected: (UserConfigurationArtifactGroup) -> Unit,
    modifier: Modifier,
) {
    val columnState = rememberResizableTableColumnState(
        initialWidths = UserArtifactTableInitialWidths,
        minimumWidths = UserArtifactTableMinimumWidths,
    )
    ResizableHorizontalTable(
        state = columnState,
        nonResizableWidth = ProjectRelationTableHorizontalPadding * 2,
        modifier = modifier,
        header = { rowModifier, widths ->
            Row(
                modifier = rowModifier
                    .height(38.dp)
                    .background(EnvironmentHeaderBackground)
                    .padding(horizontal = ProjectRelationTableHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf("名称", "类型", "工具", "来源", "操作").forEachIndexed { index, title ->
                    ResizableTableHeaderCell(
                        text = title,
                        width = widths[index],
                        onResize = { delta -> columnState.resizeColumn(index, delta) },
                    )
                }
            }
        },
        body = { bodyModifier, widths ->
        if (artifacts.isEmpty()) {
            Box(modifier = bodyModifier, contentAlignment = Alignment.Center) {
                Text("当前筛选下没有已发现的用户级配置", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(modifier = bodyModifier) {
                items(
                    artifacts,
                    /*
                     * Rule 不按名称合并，因此稳定键必须包含全部来源路径；否则两个目录中的同名规则
                     * 会让 LazyColumn 产生重复 key。Skill/MCP 同样复用该规则，以便来源变化后正确
                     * 重建对应行并同步刷新详情抽屉。
                     */
                    key = { group ->
                        "${group.type}:${group.name.lowercase(Locale.ROOT)}:" +
                            group.sources.joinToString("|") { source ->
                                source.path.toString().lowercase(Locale.ROOT)
                            }
                    },
                ) { group ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onArtifactSelected(group) }
                            .padding(horizontal = ProjectRelationTableHorizontalPadding, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.width(widths[0])) {
                            Text(group.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (group.sources.size == 1) "1 个物理来源" else "${group.sources.size} 个物理来源",
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FixedBodyCell(group.type.displayName, widths[1])
                        FixedBodyCell(
                            group.tools.sortedBy(ToolType::ordinal).joinToString(" + ", transform = ToolType::displayName),
                            widths[2],
                        )
                        FixedBodyCell(
                            "${group.sources.size} 处",
                            widths[3],
                        )
                        TextButton(
                            onClick = { onArtifactSelected(group) },
                            modifier = Modifier.width(widths[4]),
                        ) {
                            Text("详情", fontSize = 10.sp)
                        }
                    }
                    HorizontalDivider(color = EnvironmentCardBorder)
                }
            }
        }
        },
    )
}

/**
 * 展示项目上下文中的用户级/项目级合并关系。
 *
 * @param groups 已由应用服务汇总的逻辑配置；Skill 跨工具一行，详情仍保留逐工具关系。
 * @param view 当前一级作用域筛选。
 * @param selectedFilter Skill/MCP/Rule/问题二级筛选。
 * @param onFilterChanged 二级筛选变化回调。
 * @param issues 当前项目扫描问题；用户扫描问题在用户环境面板独立展示。
 * @param onGroupSelected 点击逻辑配置行后打开统一配置详情抽屉。
 * @param onIssueSelected 请求打开现有扫描问题详情弹窗。
 * @param modifier 外部布局约束。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun EffectiveConfigurationContent(
    groups: List<EffectiveArtifactGroup>,
    view: ProjectConfigurationView,
    selectedFilter: ProjectScanContentFilter,
    onFilterChanged: (ProjectScanContentFilter) -> Unit,
    issues: List<ScanIssue>,
    onGroupSelected: (EffectiveArtifactGroup) -> Unit,
    onIssueSelected: (ScanIssue) -> Unit,
    modifier: Modifier,
) {
    // 扫描问题属于“全部配置/项目级”现场，不应出现在纯用户继承或不一致作用域中。
    val issueFilterCount = if (
        view in setOf(ProjectConfigurationView.ALL, ProjectConfigurationView.PROJECT)
    ) {
        issues.size
    } else {
        0
    }
    /*
     * “问题”不是制品类型，只在扫描确实产生问题时提供专用筛选。问题修复并刷新后，如果页面仍
     * 停留在旧的 ISSUES 状态，应自动返回“全部”，避免出现一个已经隐藏但仍生效的筛选条件。
     */
    LaunchedEffect(selectedFilter, issueFilterCount) {
        if (selectedFilter == ProjectScanContentFilter.ISSUES && issueFilterCount == 0) {
            onFilterChanged(ProjectScanContentFilter.ALL)
        }
    }
    val scopedGroups = remember(groups, view) { groups.forView(view) }
    val visibleGroups = remember(scopedGroups, selectedFilter) {
        when (selectedFilter) {
            ProjectScanContentFilter.ALL -> scopedGroups
            ProjectScanContentFilter.ISSUES -> emptyList()
            else -> scopedGroups.filter { group -> group.type == selectedFilter.artifactType }
        }
    }
    val visibleIssues = if (
        selectedFilter in setOf(ProjectScanContentFilter.ALL, ProjectScanContentFilter.ISSUES) &&
        view in setOf(ProjectConfigurationView.ALL, ProjectConfigurationView.PROJECT)
    ) {
        issues
    } else {
        emptyList()
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        // 原说明卡长期占用一整行高度；改为弱提示并限制单行，完整逐工具来源仍由详情抽屉承载。
        Text(
            "同名 Skill 跨工具汇总为一行，逐工具关系和物理来源可在详情中查看。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 二级筛选与上层作用域筛选采用相同紧凑高度，为关系表和滚动列表保留更多可见行。
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                visibleProjectContentFilters(issueFilterCount).forEach { filter ->
                    val count = when (filter) {
                        ProjectScanContentFilter.ALL -> scopedGroups.size + visibleIssues.size
                        ProjectScanContentFilter.ISSUES -> visibleIssues.size
                        else -> scopedGroups.count { group -> group.type == filter.artifactType }
                    }
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { onFilterChanged(filter) },
                        label = { Text("${filter.displayName} $count", fontSize = 11.sp) },
                        modifier = Modifier.height(30.dp),
                        shape = RoundedCornerShape(6.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                }
            }
        }

        val columnState = rememberResizableTableColumnState(
            initialWidths = ProjectRelationTableInitialWidths,
            minimumWidths = ProjectRelationTableMinimumWidths,
        )
        ResizableHorizontalTable(
            state = columnState,
            nonResizableWidth = ProjectRelationTableHorizontalPadding * 2,
            modifier = Modifier.fillMaxWidth().weight(1f),
            header = { rowModifier, widths ->
                Row(
                    modifier = rowModifier
                        .height(38.dp)
                        .background(EnvironmentHeaderBackground)
                        .padding(horizontal = ProjectRelationTableHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("名称", "类型", "Codex", "Cursor", "Claude", "来源层级", "状态")
                        .forEachIndexed { index, title ->
                            ResizableTableHeaderCell(
                                text = title,
                                width = widths[index],
                                onResize = { delta -> columnState.resizeColumn(index, delta) },
                            )
                        }
                }
            },
            body = { bodyModifier, widths ->
            if (visibleGroups.isEmpty() && visibleIssues.isEmpty()) {
                Box(modifier = bodyModifier, contentAlignment = Alignment.Center) {
                    Text(
                        if (view == ProjectConfigurationView.ATTENTION) {
                            "当前筛选下没有需要检查的不一致项"
                        } else {
                            "当前筛选下没有可展示的配置"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(modifier = bodyModifier) {
                    items(visibleGroups, key = EffectiveArtifactGroup::stableUiKey) { group ->
                        EffectiveGroupRow(
                            group = group,
                            columnWidths = widths,
                            onClick = { onGroupSelected(group) },
                        )
                        HorizontalDivider(color = EnvironmentCardBorder)
                    }
                    items(visibleIssues, key = { issue -> "issue:${issue.path}:${issue.message}" }) { issue ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFFEF2F2))
                                .clickable { onIssueSelected(issue) }
                                .padding(horizontal = ProjectRelationTableHorizontalPadding, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FixedBodyCell(
                                issue.path.fileName?.toString() ?: issue.path.toString(),
                                widths[ProjectRelationTableColumnIndex.NAME],
                            )
                            FixedBodyCell("问题", widths[ProjectRelationTableColumnIndex.TYPE])
                            // 扫描问题不代表任何工具兼容性结论，三列均显示破折号，避免误报“不支持”。
                            ProjectRelationTools.forEachIndexed { toolIndex, _ ->
                                ToolSupportCell(
                                    supported = null,
                                    width = widths[ProjectRelationTableColumnIndex.CODEX + toolIndex],
                                )
                            }
                            FixedBodyCell("项目扫描", widths[ProjectRelationTableColumnIndex.SOURCE])
                            FixedBodyCell(
                                "读取失败",
                                widths[ProjectRelationTableColumnIndex.STATUS],
                                MaterialTheme.colorScheme.error,
                            )
                        }
                        HorizontalDivider(color = EnvironmentCardBorder)
                    }
                }
            }
            },
        )

    }
}

/**
 * 返回项目配置区当前需要展示的二级筛选。
 *
 * “问题”只在存在扫描问题时出现；其它四项始终稳定展示。该函数为纯内存计算，便于测试零问题和
 * 有问题两种界面状态，不读取项目文件或修改当前筛选。
 *
 * @param issueCount 当前项目扫描问题数量，必须非负。
 */
internal fun visibleProjectContentFilters(issueCount: Int): List<ProjectScanContentFilter> {
    require(issueCount >= 0) { "项目扫描问题数量不能为负数。" }
    return ProjectScanContentFilter.entries.filter { filter ->
        filter != ProjectScanContentFilter.ISSUES || issueCount > 0
    }
}

/** 根据一级作用域筛选关系，保持应用服务提供的稳定顺序。 */
private fun List<EffectiveArtifactGroup>.forView(view: ProjectConfigurationView): List<EffectiveArtifactGroup> =
    when (view) {
        ProjectConfigurationView.ALL -> this
        ProjectConfigurationView.PROJECT -> filter { group -> group.projectSources.isNotEmpty() }
        ProjectConfigurationView.USER_INHERITED -> filter { group -> group.userSources.isNotEmpty() }
        ProjectConfigurationView.ATTENTION -> filter(EffectiveArtifactGroup::requiresAttention)
    }

/** 单条逻辑配置汇总行；多工具 Skill 只占一行，具体工具状态进入详情抽屉。 */
@Composable
private fun EffectiveGroupRow(
    group: EffectiveArtifactGroup,
    columnWidths: List<Dp>,
    onClick: () -> Unit,
) {
    require(columnWidths.size == ProjectRelationTableInitialWidths.size) {
        "项目关系表正文列数必须与表头一致。"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ProjectRelationTableHorizontalPadding, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.width(columnWidths[ProjectRelationTableColumnIndex.NAME]),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(Modifier.size(8.dp).background(relationTypeColor(group.type), CircleShape))
            Text(group.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FixedBodyCell(group.type.displayName, columnWidths[ProjectRelationTableColumnIndex.TYPE])
        ProjectRelationTools.forEachIndexed { toolIndex, tool ->
            ToolSupportCell(
                supported = tool in group.tools,
                width = columnWidths[ProjectRelationTableColumnIndex.CODEX + toolIndex],
            )
        }
        FixedBodyCell(
            when {
                group.userSources.isNotEmpty() && group.projectSources.isNotEmpty() ->
                    "用户 ${group.userSources.size} + 项目 ${group.projectSources.size}"
                group.userSources.isNotEmpty() -> "用户级 ${group.userSources.size}"
                else -> "项目级"
            },
            columnWidths[ProjectRelationTableColumnIndex.SOURCE],
        )
        Box(
            modifier = Modifier.width(columnWidths[ProjectRelationTableColumnIndex.STATUS]),
            contentAlignment = Alignment.CenterStart,
        ) {
            Surface(
                color = groupStateBackground(group),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    group.statusDisplayName,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    color = groupStateForeground(group),
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 项目配置表中的单工具支持状态单元格。
 *
 * @param supported `true` 表示当前逻辑行包含该工具关系，`false` 表示不包含；`null` 用于扫描问题等
 * 无法形成工具结论的非配置行。该状态仅复述只读关系模型，不代表已经执行真实 CLI 验收。
 * @param width 当前列由共享可调整状态解析出的固定宽度，单位为 dp，必须为正数。
 */
@Composable
private fun RowScope.ToolSupportCell(
    supported: Boolean?,
    width: Dp,
) {
    require(width > 0.dp) { "工具支持状态列宽度必须大于 0dp。" }
    Box(
        modifier = Modifier.width(width).padding(end = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (supported == null) {
            Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        } else {
            Surface(
                color = if (supported) ToolSupportedBackground else ToolUnsupportedBackground,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    projectToolSupportLabel(supported),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    color = if (supported) Color(0xFF047857) else Color(0xFF64748B),
                    fontSize = 10.sp,
                    fontWeight = if (supported) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 把项目配置关系中的工具存在性转换为稳定展示文案。
 *
 * @param supported 是否存在对应工具关系；只来源于当前内存快照，不进行文件或 CLI 探测。
 * @return `true` 返回“支持”，否则返回“不支持”。
 */
internal fun projectToolSupportLabel(supported: Boolean): String = if (supported) "支持" else "不支持"

/** 类型圆点色与现有项目扫描表保持同一语义。 */
private fun relationTypeColor(type: ArtifactType): Color = when (type) {
    ArtifactType.SKILL -> Color(0xFF2563EB)
    ArtifactType.MCP -> Color(0xFF16A34A)
    ArtifactType.RULE -> AttentionColor
}

/** 状态胶囊背景色。 */
private fun relationStateBackground(state: EffectiveArtifactState): Color = when (state) {
    EffectiveArtifactState.CONTENT_MISMATCH,
    EffectiveArtifactState.REQUIRES_REVIEW,
    -> Color(0xFFFFF7ED)
    EffectiveArtifactState.PROJECT_OVERRIDES,
    EffectiveArtifactState.SAME_CONTENT,
    -> Color(0xFFECFDF5)
    EffectiveArtifactState.LOADED_TOGETHER -> Color(0xFFEFF6FF)
    EffectiveArtifactState.USER_ONLY,
    EffectiveArtifactState.PROJECT_ONLY,
    -> Color(0xFFF1F5F9)
}

/** 状态胶囊前景色。 */
private fun relationStateForeground(state: EffectiveArtifactState): Color = when (state) {
    EffectiveArtifactState.CONTENT_MISMATCH,
    EffectiveArtifactState.REQUIRES_REVIEW,
    -> Color(0xFFC2410C)
    EffectiveArtifactState.PROJECT_OVERRIDES,
    EffectiveArtifactState.SAME_CONTENT,
    -> Color(0xFF047857)
    EffectiveArtifactState.LOADED_TOGETHER -> Color(0xFF1D4ED8)
    EffectiveArtifactState.USER_ONLY,
    EffectiveArtifactState.PROJECT_ONLY,
    -> Color(0xFF475569)
}

/** LazyColumn 使用的稳定键，不依赖列表位置。 */
private fun EffectiveArtifactGroup.stableUiKey(): String =
    "${type.name}:${name.lowercase(Locale.ROOT)}:" +
        relations.joinToString("|") { relation -> "${relation.tool}:${relation.name.lowercase(Locale.ROOT)}" }

/** 汇总行颜色：单工具沿用原状态，多工具只要存在关注项就使用警示色。 */
private fun groupStateBackground(group: EffectiveArtifactGroup): Color = when {
    group.relations.size == 1 -> relationStateBackground(group.relations.single().state)
    group.requiresAttention -> Color(0xFFFFF7ED)
    else -> Color(0xFFEFF6FF)
}

/** 汇总行前景色与 [groupStateBackground] 保持可读对比。 */
private fun groupStateForeground(group: EffectiveArtifactGroup): Color = when {
    group.relations.size == 1 -> relationStateForeground(group.relations.single().state)
    group.requiresAttention -> Color(0xFFC2410C)
    else -> Color(0xFF1D4ED8)
}

/**
 * 项目关系表使用的固定宽度正文单元格。
 *
 * @param text 当前字段展示文本。
 * @param width 用户调整并由共享表格解析后的列宽，单位为 dp，必须为正数。
 * @param color 可选文字颜色；错误行可传主题错误色，其余使用当前内容色。
 */
@Composable
private fun RowScope.FixedBodyCell(
    text: String,
    width: Dp,
    color: Color = Color.Unspecified,
) {
    require(width > 0.dp) { "项目关系表正文列宽度必须大于 0dp。" }
    Text(
        text = text,
        modifier = Modifier.width(width).padding(end = 6.dp),
        color = color,
        fontSize = 11.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
