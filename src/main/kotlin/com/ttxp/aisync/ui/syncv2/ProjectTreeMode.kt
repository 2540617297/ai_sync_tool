package com.ttxp.aisync.ui.syncv2

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.ui.projects.groupProjectsByWorkspace
import com.ttxp.aisync.ui.projects.workspaceDisplayName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 订阅管理页的状态筛选；筛选仅影响展示，不修改订阅和本次勾选范围。 */
private enum class ProjectTreeStatusFilter(
    val displayName: String,
    val state: SyncState?,
) {
    ALL("全部", null),
    IN_SYNC("已同步", SyncState.IN_SYNC),
    OUTDATED("待更新", SyncState.OUTDATED),
    CONFLICT("冲突", SyncState.CONFLICT),
}

/**
 * 按订阅管理查询栏的制品类型和名称条件过滤一个项目的已挂载制品。
 *
 * 项目名称或路径命中时仍会展示该项目下的候选制品，但类型条件始终精确生效；因此中央库存在同名
 * Skill 与 MCP 时，选择 MCP 后只会保留 MCP 行，不能被项目级文本命中绕过。空类型表示“全部”，
 * 名称查询忽略首尾空白和大小写。该函数只过滤内存快照，不修改订阅或本次同步勾选范围。
 *
 * @param project 当前订阅树项目，名称和根路径都可以参与文本查询。
 * @param mounted 项目下按中央制品聚合后的挂载列表。
 * @param selectedType 查询框前下拉框选择的制品类型；`null` 表示全部类型。
 * @param query 用户输入的项目、路径或制品名称片段；空白表示不限制文本。
 * @return 同时满足精确类型与文本条件的挂载列表，保持 [mounted] 原有顺序。
 */
internal fun filterProjectTreeMountedArtifacts(
    project: RegisteredProject,
    mounted: List<ProjectMountedArtifact>,
    selectedType: ArtifactType?,
    query: String,
): List<ProjectMountedArtifact> {
    val normalizedQuery = query.trim()
    val projectMatches = normalizedQuery.isEmpty() ||
        project.name.contains(normalizedQuery, ignoreCase = true) ||
        project.rootPath.toString().contains(normalizedQuery, ignoreCase = true)
    return mounted.filter { item ->
        val typeMatches = selectedType == null || item.artifact.type == selectedType
        val textMatches = projectMatches || item.artifact.name.contains(normalizedQuery, ignoreCase = true)
        typeMatches && textMatches
    }
}

/**
 * 订阅管理查询框前的制品类型下拉框。
 *
 * 候选项固定由 [ArtifactType.entries] 生成，保证领域新增类型时不会静默遗漏；“全部”使用 `null`
 * 表达，与具体 Skill、MCP、Rule 严格区分。展开和选择都只改变本页面筛选状态，没有数据库、规划或
 * 项目文件副作用。
 *
 * @param selectedType 当前筛选类型；`null` 表示“全部”。
 * @param onSelected 用户确认候选项后的回调。
 * @param modifier 调用方提供的查询栏尺寸，默认不附加布局约束。
 */
@Composable
private fun ProjectTreeArtifactTypeDropdown(
    selectedType: ArtifactType?,
    onSelected: (ArtifactType?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxSize(),
            // 查询栏横向空间需要优先留给项目/制品文字，缩小默认按钮水平边距但保留 56dp 高度。
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text(
                "${selectedType?.displayName ?: "全部"}  ▾",
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            (listOf<ArtifactType?>(null) + ArtifactType.entries).forEach { type ->
                DropdownMenuItem(
                    text = { Text(type?.displayName ?: "全部", fontSize = 11.sp) },
                    onClick = {
                        expanded = false
                        onSelected(type)
                    },
                )
            }
        }
    }
}

/**
 * 新同步中心的“订阅管理”模式。
 *
 * 树形层级严格保持“工作区 → 项目 → Skill/MCP/Rule → 中央制品”。项目行提供“挂载制品”和
 * “同步项目”两个紫色入口；页面不再展示右侧本次范围面板，点击项目同步会把该项目的全部订阅 ID
 * 交给调用方生成统一只读计划。
 *
 * @param onRefresh 用户主动刷新中央制品、项目、订阅及状态快照的回调；只读，不写项目文件。
 */
@Composable
internal fun ProjectTreeMode(
    snapshot: SyncCenterV2Snapshot,
    selectedSubscriptionIds: Set<String>,
    isBusy: Boolean,
    onSelectedSubscriptionIdsChange: (Set<String>) -> Unit,
    onSubscriptionsChanged: (String) -> Unit,
    onError: (String) -> Unit,
    onRefresh: () -> Unit,
    onSyncAll: () -> Unit,
    onSyncSelected: () -> Unit,
    onSyncProject: (String) -> Unit,
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var artifactTypeFilter by remember { mutableStateOf<ArtifactType?>(null) }
    var statusFilter by remember { mutableStateOf(ProjectTreeStatusFilter.ALL) }
    var mountRequest by remember { mutableStateOf<MountArtifactsRequest?>(null) }
    var mountBusy by remember { mutableStateOf(false) }
    var subscriptionToggleBusy by remember { mutableStateOf(false) }
    val workspaceExpanded = remember { mutableStateMapOf<String, Boolean>() }
    val projectExpanded = remember { mutableStateMapOf<String, Boolean>() }
    val workspaceGroups = remember(snapshot.projects) { groupProjectsByWorkspace(snapshot.projects) }
    val normalizedQuery = query.trim()

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProjectTreeArtifactTypeDropdown(
                selectedType = artifactTypeFilter,
                onSelected = { selectedType -> artifactTypeFilter = selectedType },
                modifier = Modifier.width(96.dp).height(56.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("搜索项目或制品") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                ProjectTreeStatusFilter.entries.forEach { filter ->
                    val selected = statusFilter == filter
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        color = if (selected) SyncCenterV2PurpleSoft else Color.White,
                        border = BorderStroke(
                            1.dp,
                            if (selected) SyncCenterV2Purple else SyncCenterV2Border,
                        ),
                        onClick = { statusFilter = filter },
                    ) {
                        Text(
                            filter.displayName,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            color = if (selected) SyncCenterV2Purple else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
            OutlinedButton(
                enabled = !isBusy,
                border = BorderStroke(1.dp, SyncCenterV2Purple),
                onClick = onRefresh,
            ) {
                Text("刷新", color = SyncCenterV2Purple, fontSize = 11.sp)
            }
            Button(
                enabled = !isBusy && snapshot.subscriptions.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                onClick = onSyncAll,
            ) {
                Text("同步全部订阅", fontSize = 11.sp)
            }
            OutlinedButton(
                enabled = !isBusy && selectedSubscriptionIds.isNotEmpty(),
                border = BorderStroke(1.dp, SyncCenterV2Purple),
                onClick = onSyncSelected,
            ) {
                Text("同步所选制品", color = SyncCenterV2Purple, fontSize = 11.sp)
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(10.dp),
            color = Color.White,
            border = BorderStroke(1.dp, SyncCenterV2Border),
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("项目订阅管理", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "在项目上挂载 Skill / MCP / Rule；勾选制品只改变本次同步范围。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                        )
                    }
                    Text(
                        "已选择 ${selectedSubscriptionIds.size} 条工具订阅",
                        color = SyncCenterV2Purple,
                        fontSize = 10.sp,
                    )
                }

                if (workspaceGroups.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("还没有登记项目，请先到“项目”页面登记。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        workspaceGroups.forEach { group ->
                            val projectRows = group.projects.mapNotNull { project ->
                                val allMounted = mountedArtifactsForProject(project, snapshot)
                                val projectMatches = normalizedQuery.isBlank() ||
                                    project.name.contains(normalizedQuery, ignoreCase = true) ||
                                    project.rootPath.toString().contains(normalizedQuery, ignoreCase = true)
                                val visibleMounted = filterProjectTreeMountedArtifacts(
                                    project = project,
                                    mounted = allMounted,
                                    selectedType = artifactTypeFilter,
                                    query = normalizedQuery,
                                ).filter { mounted ->
                                    val stateMatches = statusFilter.state == null ||
                                        normalizedDisplayState(mounted.state) == statusFilter.state
                                    stateMatches
                                }
                                // 只有“全部类型”允许保留无挂载项目；选择具体协议后，空项目不属于
                                // 筛选结果，否则项目名称命中会产生看似包含目标类型的空卡片。
                                val keepEmptyProject = artifactTypeFilter == null &&
                                    projectMatches && statusFilter == ProjectTreeStatusFilter.ALL
                                if (visibleMounted.isEmpty() && !keepEmptyProject) {
                                    null
                                } else {
                                    ProjectTreeRow(project, visibleMounted)
                                }
                            }
                            if (projectRows.isNotEmpty()) {
                                item(key = "workspace:${group.workspaceKey}") {
                                    val expanded = workspaceExpanded[group.workspaceKey] ?: true
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            workspaceExpanded[group.workspaceKey] = !expanded
                                        },
                                        color = SyncCenterV2PanelBackground,
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(if (expanded) "▾" else "▸", color = SyncCenterV2Purple)
                                            Text(
                                                workspaceDisplayName(group.workspacePath),
                                                modifier = Modifier.padding(start = 7.dp),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                            )
                                            Text(
                                                group.workspacePath.toString(),
                                                modifier = Modifier.padding(start = 10.dp).weight(1f),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 9.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text("${projectRows.size} 个项目", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 9.sp)
                                        }
                                    }
                                }
                                if (workspaceExpanded[group.workspaceKey] ?: true) {
                                    items(projectRows, key = { row -> "project:${row.project.id}" }) { row ->
                                        val expanded = projectExpanded[row.project.id] ?: true
                                        ProjectTreeProjectCard(
                                            row = row,
                                            expanded = expanded,
                                            selectedSubscriptionIds = selectedSubscriptionIds,
                                            isBusy = isBusy || mountBusy || subscriptionToggleBusy,
                                            onToggleExpanded = { projectExpanded[row.project.id] = !expanded },
                                            onMount = { mountRequest = MountArtifactsRequest(row.project) },
                                            onSync = { onSyncProject(row.project.id) },
                                            onMountedSelectionChange = { mounted, selected ->
                                                val ids = mounted.subscriptions.mapTo(linkedSetOf()) { view ->
                                                    view.subscription.id
                                                }
                                                onSelectedSubscriptionIdsChange(
                                                    if (selected) selectedSubscriptionIds + ids else selectedSubscriptionIds - ids,
                                                )
                                            },
                                            onToolSubscriptionToggle = { mounted, tool, subscribed ->
                                                coroutineScope.launch {
                                                    subscriptionToggleBusy = true
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            // 三类订阅必须继续由各自规划服务维护；UI 只表达开关意图，
                                                            // 不拼接目标路径，也不直接修改订阅表或项目文件。
                                                            when (mounted.artifact.type) {
                                                                ArtifactType.SKILL -> if (subscribed) {
                                                                    skillPlanningService.unsubscribe(
                                                                        mounted.project.id,
                                                                        mounted.artifact.id,
                                                                        tool,
                                                                    )
                                                                } else {
                                                                    skillPlanningService.subscribe(
                                                                        mounted.project.id,
                                                                        mounted.artifact.id,
                                                                        tool,
                                                                    )
                                                                }

                                                                ArtifactType.MCP -> if (subscribed) {
                                                                    mcpPlanningService.unsubscribe(
                                                                        mounted.project.id,
                                                                        mounted.artifact.id,
                                                                        tool,
                                                                    )
                                                                } else {
                                                                    mcpPlanningService.subscribe(
                                                                        mounted.project.id,
                                                                        mounted.artifact.id,
                                                                        tool,
                                                                    )
                                                                }

                                                                ArtifactType.RULE -> if (subscribed) {
                                                                    rulePlanningService.unsubscribe(
                                                                        mounted.project.id,
                                                                        mounted.artifact.id,
                                                                        tool,
                                                                    )
                                                                } else {
                                                                    rulePlanningService.subscribe(
                                                                        mounted.project.id,
                                                                        mounted.artifact.id,
                                                                        tool,
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }.onSuccess {
                                                        val action = if (subscribed) "已取消" else "已建立"
                                                        val suffix = if (subscribed) {
                                                            "；项目中的既有文件保持不变。"
                                                        } else {
                                                            "；尚未写入项目文件。"
                                                        }
                                                        onSubscriptionsChanged(
                                                            "$action ${mounted.artifact.name} 的 ${tool.displayName} 订阅$suffix",
                                                        )
                                                    }.onFailure { error ->
                                                        // 单条服务调用失败后仍刷新快照，避免数据库连接在未知阶段中断时
                                                        // 页面继续展示点击前的陈旧状态。
                                                        onSubscriptionsChanged("订阅切换未完成，正在刷新实际订阅状态。")
                                                        onError(error.message ?: "更新 ${tool.displayName} 订阅失败。")
                                                    }
                                                    subscriptionToggleBusy = false
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    mountRequest?.let { request ->
        MountArtifactsDialog(
            request = request,
            artifacts = snapshot.artifacts,
            isBusy = mountBusy,
            onDismiss = { if (!mountBusy) mountRequest = null },
            onConfirm = { artifacts, tools, _ ->
                coroutineScope.launch {
                    mountBusy = true
                    runCatching {
                        withContext(Dispatchers.IO) {
                            mountSubscriptions(
                                project = request.project,
                                artifacts = artifacts,
                                tools = tools,
                                skillPlanningService = skillPlanningService,
                                mcpPlanningService = mcpPlanningService,
                                rulePlanningService = rulePlanningService,
                            )
                        }
                    }.onSuccess { mounted ->
                        mountRequest = null
                        onSubscriptionsChanged(
                            "已向 ${request.project.name} 挂载 ${mounted.size} 个中央制品；尚未写入项目文件。",
                        )
                    }.onFailure { error ->
                        mountRequest = null
                        // 不同制品类型没有跨表事务；失败前可能已有订阅成功，因此必须刷新并明确提示。
                        onSubscriptionsChanged("挂载操作已中断，正在刷新实际订阅结果。")
                        onError(error.message ?: "挂载中央制品失败；部分前序订阅可能已创建。")
                    }
                    mountBusy = false
                }
            },
        )
    }
}

/** LazyColumn 使用的项目行快照，避免滚动组合期间重复做订阅分组。 */
private data class ProjectTreeRow(
    val project: RegisteredProject,
    val mounted: List<ProjectMountedArtifact>,
)

/**
 * 单个项目卡：按钮固定在项目标题行，展开内容按 Skill/MCP/Rule 分组。
 *
 * 每条制品行同时展示 Codex、Cursor、Claude 三个持久订阅开关。开关只把“当前是否已订阅”传回
 * 父级，真正的订阅增删仍由对应规划服务执行；行首复选框继续只控制一次性同步范围。
 */
@Composable
private fun ProjectTreeProjectCard(
    row: ProjectTreeRow,
    expanded: Boolean,
    selectedSubscriptionIds: Set<String>,
    isBusy: Boolean,
    onToggleExpanded: () -> Unit,
    onMount: () -> Unit,
    onSync: () -> Unit,
    onMountedSelectionChange: (ProjectMountedArtifact, Boolean) -> Unit,
    onToolSubscriptionToggle: (ProjectMountedArtifact, ToolType, Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp),
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, SyncCenterV2Border),
        color = Color.White,
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().background(SyncCenterV2PurpleSoft).padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (expanded) "▾" else "▸",
                    modifier = Modifier.clickable(onClick = onToggleExpanded).padding(4.dp),
                    color = SyncCenterV2Purple,
                )
                Column(Modifier.weight(1f).clickable(onClick = onToggleExpanded)) {
                    Text(row.project.name, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(
                        row.project.rootPath.toString(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, SyncCenterV2Purple),
                    onClick = onMount,
                ) {
                    Text("＋ 挂载制品", color = SyncCenterV2Purple, fontSize = 10.sp)
                }
                Button(
                    enabled = !isBusy && row.mounted.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                    onClick = onSync,
                ) {
                    Text("同步项目", fontSize = 10.sp)
                }
            }
            if (expanded) {
                if (row.mounted.isEmpty()) {
                    Text(
                        "当前项目尚未挂载中央制品，点击“挂载制品”添加 Skill、MCP 或 Rule。",
                        modifier = Modifier.padding(horizontal = 42.dp, vertical = 14.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                } else {
                    ArtifactType.entries.forEach { type ->
                        val typeRows = row.mounted.filter { mounted -> mounted.artifact.type == type }
                        if (typeRows.isNotEmpty()) {
                            Text(
                                "${if (typeRows.isNotEmpty()) "▾" else "▸"} ${type.displayName} (${typeRows.size})",
                                modifier = Modifier.padding(start = 42.dp, top = 9.dp, bottom = 3.dp),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                            )
                            typeRows.forEach { mounted ->
                                val ids = mounted.subscriptions.map { view -> view.subscription.id }
                                val checked = ids.all(selectedSubscriptionIds::contains)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(start = 52.dp, end = 14.dp, top = 2.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        enabled = !isBusy,
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = SyncCenterV2Purple,
                                            uncheckedColor = SyncCenterV2Purple,
                                        ),
                                        onCheckedChange = { selected -> onMountedSelectionChange(mounted, selected) },
                                    )
                                    Text(
                                        mounted.artifact.name,
                                        modifier = Modifier.width(230.dp),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ToolType.entries.forEach { tool ->
                                            val subscribed = mounted.isSubscribed(tool)
                                            OutlinedButton(
                                                enabled = !isBusy,
                                                modifier = Modifier.width(92.dp).height(34.dp),
                                                // Material3 默认按钮会保留较大的水平内容边距；在结构树的
                                                // 紧凑列宽中会把“✓ Claude”等文字挤到不可见，因此这里
                                                // 使用明确的小边距，同时保留足够的可点击高度。
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (subscribed) SyncCenterV2Purple else SyncCenterV2Border,
                                                ),
                                                colors = ButtonDefaults.outlinedButtonColors(
                                                    containerColor = if (subscribed) {
                                                        SyncCenterV2PurpleSoft
                                                    } else {
                                                        Color.White
                                                    },
                                                ),
                                                onClick = {
                                                    onToolSubscriptionToggle(mounted, tool, subscribed)
                                                },
                                            ) {
                                                Text(
                                                    if (subscribed) "✓ ${tool.displayName}" else tool.displayName,
                                                    color = SyncCenterV2Purple,
                                                    fontSize = 9.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Visible,
                                                )
                                            }
                                        }
                                    }
                                    SyncStateBadge(mounted.state)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 把本地修改、未受管等风险状态归入草图中的“冲突”筛选。 */
private fun normalizedDisplayState(state: SyncState?): SyncState? = when (state) {
    SyncState.LOCAL_MODIFIED, SyncState.UNMANAGED -> SyncState.CONFLICT
    else -> state
}

/** 项目树右侧的紧凑状态徽标；未知状态明确显示“待检查”，不猜测为已同步。 */
@Composable
internal fun SyncStateBadge(state: SyncState?) {
    val label = state?.displayName ?: "待检查"
    val color = when (state) {
        SyncState.IN_SYNC -> Color(0xFF15803D)
        SyncState.OUTDATED, SyncState.MISSING -> Color(0xFFEA580C)
        SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED -> Color(0xFFDC2626)
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
    ) {
        Text(label, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = color, fontSize = 9.sp)
    }
}
