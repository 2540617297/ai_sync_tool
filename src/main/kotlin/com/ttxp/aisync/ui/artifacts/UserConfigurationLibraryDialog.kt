package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.CentralUserMcpSyncState
import com.ttxp.aisync.application.CentralUserRuleSyncState
import com.ttxp.aisync.application.CentralUserRuleSyncTarget
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.McpEnvFileImportPlan
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import java.util.Locale

/** 用户级发现表统一列权重；表头和数据行必须共同引用，防止内容随局部改动再次错位。 */
private const val USER_CONFIGURATION_NAME_WEIGHT = 1.0f
private const val USER_CONFIGURATION_TOOL_WEIGHT = 0.9f
private const val USER_CONFIGURATION_SOURCE_WEIGHT = 2.35f
private const val USER_CONFIGURATION_SUMMARY_WEIGHT = 1.1f
private const val USER_CONFIGURATION_ACTION_WEIGHT = 2.25f

/**
 * 多物理来源在来源、摘要和操作三列共用的行槽高度。
 *
 * 58dp 可容纳工具名和两行路径，也能稳定容纳 Material 按钮；固定槽位确保第 N 个摘要、按钮始终
 * 与第 N 个来源在同一水平位置，不因某列内容高度不同逐行漂移。
 */
private val UserConfigurationSourceSlotHeight = 58.dp

/**
 * 制品库统一使用的用户级配置发现窗口。
 *
 * 用户级配置不属于登记项目，也不进入项目扫描缓存、订阅或同步基线，因此不能复用“项目发现”的
 * 导入对象冒充项目副本。本窗口只消费 [UserConfigurationArtifactGroup] 运行期快照，让用户看见
 * 同名 Skill/MCP 的逻辑聚合结果，并在每行保留全部真实工具与物理来源。MCP 允许用户对一个明确
 * 物理来源执行“导入”；应用服务会重新验证标准用户路径并只导入目标 Server，不创建虚拟项目。
 * Rule 同样按明确物理来源导入，但继续保持路径隔离，禁止按同名跨工具猜测等价性。
 *
 * MCP 行只显示扫描服务提供的 transport 与告警数量等安全摘要，不读取配置正文、不展示 SecretRef
 * 对应值，也不计算整个用户 MCP 文件 Hash。
 *
 * @param artifactType 当前制品库页签类型，只显示这一类型的用户级配置。
 * @param groups 最近一次用户环境扫描得到的全部逻辑配置。
 * @param issues 用户环境扫描的非致命问题；这里只展示数量和最多三条脱敏说明。
 * @param isRefreshing 是否正在后台重新扫描；为 true 时禁用重复刷新与关闭，避免窗口被销毁后回调
 * 写入过期交互现场。
 * @param isImporting 是否正在导入一个用户级 MCP；导入期间禁用重复导入和关闭。
 * @param sourceActionMessage 最近一次 MCP/Rule 来源打开或查看动作的结果摘要；Skill 传空。
 * @param sourceErrorMessage 最近一次来源操作、envFile 读取或导入失败的安全摘要；在本窗口内显示，
 * 不能写到可能被当前 DialogWindow 遮挡的制品库主页面。
 * @param pendingMcpEnvFilePlan 用户级 MCP 导入等待逐项确认的短生命周期 dotenv 计划；非 MCP 或无需
 * 决策时为空。计划只能在本 DialogWindow 的组合树中打开，确保原生 owner 为用户级发现窗口。
 * @param mcpUserSyncStatesByNormalizedName 中央规范化名称到三工具用户级状态的只读快照；只用于
 * 禁用已同步来源，不携带 Hash、配置正文或密钥。
 * @param ruleUserSyncTargetsByNormalizedName 中央规范化名称到三工具 Rule 协议目标的只读快照；状态
 * 来自目标渲染与多文件规划，不比较物理文件 Hash 和中央 canonical Hash。
 * @param onRefresh 请求重新扫描用户环境。实际 IO 必须由上层应用服务执行。
 * @param onImportMcp MCP 页签的来源级导入回调；其它类型传 `null`。
 * @param onImportRule Rule 页签的来源级导入回调；其它类型传 `null`。回调只传来源引用，服务层仍需
 * 重新扫描用户标准位置并复核实时 Hash。
 * @param onOpenSourceFolder MCP/Rule 来源级“打开文件夹”回调；必须绑定当前物理来源。
 * @param onViewSource MCP/Rule 来源级“查看”回调；父级负责加载受约束的有界只读正文。
 * @param onCompareSource MCP/Rule 来源级“对比”回调；父级实时校验来源并与中央 ACTIVE 比较。
 * @param onDismissEnvFileImport 取消整个 envFile 导入并释放短生命周期实际值的回调。
 * @param onConfirmEnvFileImport 提交完整逐项决策；应用服务仍会重新解析来源并执行安全校验。
 * @param onDismiss 关闭窗口；不会修改任何用户或项目文件。
 */
@Composable
internal fun UserConfigurationLibraryDialog(
    artifactType: ArtifactType,
    groups: List<UserConfigurationArtifactGroup>,
    issues: List<ScanIssue>,
    isRefreshing: Boolean,
    isImporting: Boolean,
    sourceActionMessage: String?,
    sourceErrorMessage: String?,
    pendingMcpEnvFilePlan: McpEnvFileImportPlan?,
    mcpUserSyncStatesByNormalizedName: Map<String, Map<ToolType, CentralUserMcpSyncState>>,
    ruleUserSyncTargetsByNormalizedName: Map<String, Map<ToolType, CentralUserRuleSyncTarget>>,
    onRefresh: () -> Unit,
    onImportMcp: ((UserConfigurationArtifact) -> Unit)?,
    onImportRule: ((UserConfigurationArtifact) -> Unit)?,
    onOpenSourceFolder: ((UserConfigurationArtifact) -> Unit)?,
    onViewSource: ((UserConfigurationArtifact) -> Unit)?,
    onCompareSource: ((UserConfigurationArtifact) -> Unit)?,
    onDismissEnvFileImport: () -> Unit,
    onConfirmEnvFileImport: (Map<String, McpEnvFileValueChoice>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember(artifactType) { mutableStateOf("") }
    val visibleGroups = filterUserConfigurationLibraryGroups(groups, artifactType, query)
    val showImportActions = when (artifactType) {
        ArtifactType.MCP -> onImportMcp != null
        ArtifactType.RULE -> onImportRule != null
        ArtifactType.SKILL -> false
    }
    // Rule 与 MCP 都提供来源级安全动作；Skill 保持现有副本归集交互，不在此表重复操作列。
    val showSourceActions = artifactType in setOf(ArtifactType.MCP, ArtifactType.RULE)

    DialogWindow(
        onCloseRequest = { if (!isRefreshing && !isImporting) onDismiss() },
        title = "用户级发现的 ${artifactType.displayName}",
        state = rememberDialogState(width = 1280.dp, height = 740.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            "用户级发现的 ${artifactType.displayName}",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            userConfigurationDialogDescription(artifactType),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("搜索名称、工具或路径") },
                            singleLine = true,
                            modifier = Modifier.width(300.dp),
                        )
                        Button(onClick = onRefresh, enabled = !isRefreshing && !isImporting) {
                            Text(if (isRefreshing) "扫描中…" else "重新扫描")
                        }
                    }
                }

                sourceActionMessage?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.tertiary, fontSize = 11.sp)
                }
                sourceErrorMessage?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                }

                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            UserConfigurationHeader("名称", Modifier.weight(USER_CONFIGURATION_NAME_WEIGHT))
                            UserConfigurationHeader("所属工具", Modifier.weight(USER_CONFIGURATION_TOOL_WEIGHT))
                            UserConfigurationHeader(
                                "用户级物理来源",
                                Modifier.weight(USER_CONFIGURATION_SOURCE_WEIGHT),
                            )
                            UserConfigurationHeader(
                                "安全摘要",
                                Modifier.weight(USER_CONFIGURATION_SUMMARY_WEIGHT),
                            )
                            if (showSourceActions) {
                                UserConfigurationHeader(
                                    "操作",
                                    Modifier.weight(USER_CONFIGURATION_ACTION_WEIGHT),
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        if (visibleGroups.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (groups.none { group -> group.type == artifactType }) {
                                        "当前用户环境没有发现 ${artifactType.displayName}。"
                                    } else {
                                        "没有符合条件的用户级 ${artifactType.displayName}。"
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(visibleGroups, key = ::userConfigurationLibraryGroupKey) { group ->
                                    UserConfigurationLibraryRow(
                                        group = group,
                                        isImporting = isImporting,
                                        mcpUserSyncStatesByNormalizedName = mcpUserSyncStatesByNormalizedName,
                                        ruleUserSyncTargetsByNormalizedName = ruleUserSyncTargetsByNormalizedName,
                                        onImportMcp = onImportMcp,
                                        onImportRule = onImportRule,
                                        onOpenSourceFolder = onOpenSourceFolder,
                                        onViewSource = onViewSource,
                                        onCompareSource = onCompareSource,
                                        showSourceActions = showSourceActions,
                                        showImportActions = showImportActions,
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                }

                if (issues.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = buildUserScanIssueSummary(issues),
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss, enabled = !isRefreshing && !isImporting) { Text("关闭") }
                }
            }
        }
        pendingMcpEnvFilePlan?.let { plan ->
            /*
             * 决策框必须在用户级发现 DialogWindow 的组合树中创建，Compose Desktop 才会把当前二级
             * 窗口设为 owner；确认后的补偿错误则通过 sourceErrorMessage 回到同一窗口。
             */
            McpEnvFileDecisionDialog(
                plan = plan,
                isBusy = isImporting,
                onDismiss = onDismissEnvFileImport,
                onConfirm = onConfirmEnvFileImport,
            )
        }
    }
}

/**
 * 按页签和自由文本过滤用户级逻辑配置。
 *
 * 查询会匹配逻辑名称、工具显示名和每个物理来源的规范化路径。MCP 元数据不参与查询，避免以后
 * 安全摘要字段扩展时意外让敏感字段进入通用搜索字符串。
 *
 * @param groups 全部用户级逻辑配置。
 * @param artifactType 当前制品类型。
 * @param query 用户输入，首尾空白忽略且不区分大小写。
 * @return 保持聚合服务原稳定顺序的过滤结果；无 IO 和持久化副作用。
 */
internal fun filterUserConfigurationLibraryGroups(
    groups: List<UserConfigurationArtifactGroup>,
    artifactType: ArtifactType,
    query: String,
): List<UserConfigurationArtifactGroup> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    return groups.filter { group ->
        group.type == artifactType && (
            normalizedQuery.isEmpty() ||
                group.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                group.tools.any { tool -> tool.displayName.lowercase(Locale.ROOT).contains(normalizedQuery) } ||
                group.sources.any { source ->
                    source.path.toAbsolutePath().normalize().toString().lowercase(Locale.ROOT).contains(normalizedQuery)
                }
            )
    }
}

/**
 * 为 LazyColumn 构造不会因显示名称大小写变化而碰撞的运行期键。
 *
 * Skill/MCP 逻辑组以类型和规范化名称为主身份；Rule 继续追加物理路径，因为同名 Rule 不会跨工具
 * 猜测等价性。该键只用于 Compose 行复用，不进入数据库或同步协议。
 */
internal fun userConfigurationLibraryGroupKey(group: UserConfigurationArtifactGroup): String = buildString {
    append(group.type.name)
    append(':')
    append(group.name.trim().lowercase(Locale.ROOT))
    if (group.type == ArtifactType.RULE) {
        append(':')
        append(group.sources.single().path.toAbsolutePath().normalize().toString().lowercase(Locale.ROOT))
    }
}

/** 用户级发现表头采用固定弱层级，避免与数据行名称争夺视觉焦点。 */
@Composable
private fun UserConfigurationHeader(text: String, modifier: Modifier) {
    Text(text, modifier = modifier, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
}

/**
 * 展示一个用户级逻辑配置及其全部物理来源。
 *
 * 来源路径允许换行且不截断为单一“配置位置”，解决同名配置跨 Codex/Cursor/Claude 聚合后无法
 * 判断真实落点的问题。来源、摘要和操作按相同固定槽位逐项对齐；MCP 不显示 Hash，Skill/Rule
 * 仅显示安全指纹前 12 位。
 *
 * @param group 当前逻辑配置及全部物理来源。
 * @param isImporting 是否正在导入任一 MCP；为 true 时禁用全部来源操作。
 * @param mcpUserSyncStatesByNormalizedName 当前中央 ACTIVE 与各工具用户级 Server 的比较结论。
 * @param ruleUserSyncTargetsByNormalizedName 当前中央 ACTIVE 与各工具用户级 Rule 协议目标及比较结论。
 * @param onImportMcp MCP 来源级导入回调；其它类型为空。
 * @param onOpenSourceFolder 打开当前来源文件所在目录的回调。
 * @param onViewSource 查看当前来源正文的回调。
 * @param onCompareSource 将当前来源与同名中央 ACTIVE 制品对比的回调。
 * @param showSourceActions 是否组合来源级只读操作列；MCP 与 Rule 为 true。
 * @param showImportActions 是否组合独立“操作”列；只允许 MCP 使用。
 */
@Composable
private fun UserConfigurationLibraryRow(
    group: UserConfigurationArtifactGroup,
    isImporting: Boolean,
    mcpUserSyncStatesByNormalizedName: Map<String, Map<ToolType, CentralUserMcpSyncState>>,
    ruleUserSyncTargetsByNormalizedName: Map<String, Map<ToolType, CentralUserRuleSyncTarget>>,
    onImportMcp: ((UserConfigurationArtifact) -> Unit)?,
    onImportRule: ((UserConfigurationArtifact) -> Unit)?,
    onOpenSourceFolder: ((UserConfigurationArtifact) -> Unit)?,
    onViewSource: ((UserConfigurationArtifact) -> Unit)?,
    onCompareSource: ((UserConfigurationArtifact) -> Unit)?,
    showSourceActions: Boolean,
    showImportActions: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(USER_CONFIGURATION_NAME_WEIGHT), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                group.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${group.sources.size} 个物理来源",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            group.tools.sortedBy(ToolType::ordinal).joinToString("、") { tool -> tool.displayName },
            modifier = Modifier.weight(USER_CONFIGURATION_TOOL_WEIGHT),
            fontSize = 11.sp,
        )
        Column(Modifier.weight(USER_CONFIGURATION_SOURCE_WEIGHT)) {
            group.sources.forEach { source ->
                UserConfigurationSourceDetails(source)
            }
        }
        Column(Modifier.weight(USER_CONFIGURATION_SUMMARY_WEIGHT)) {
            group.sources.forEach { source ->
                val ruleAction = userRuleImportAction(source, ruleUserSyncTargetsByNormalizedName)
                Box(
                    modifier = Modifier.fillMaxWidth().height(UserConfigurationSourceSlotHeight),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        userConfigurationSourceSafeSummary(group.type, source, ruleAction.state),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (showSourceActions) {
            Column(Modifier.weight(USER_CONFIGURATION_ACTION_WEIGHT)) {
                group.sources.forEach { source ->
                    val mcpAction = userMcpImportAction(source, mcpUserSyncStatesByNormalizedName)
                    val ruleAction = userRuleImportAction(source, ruleUserSyncTargetsByNormalizedName)
                    Box(
                        modifier = Modifier.fillMaxWidth().height(UserConfigurationSourceSlotHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        /*
                         * 按钮绑定当前槽位的具体物理来源。相同逻辑 MCP 的 Codex/Cursor 配置可能
                         * 内容不同，不能在组级静默选择第一项。
                         */
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onOpenSourceFolder?.invoke(source) },
                                enabled = !isImporting && onOpenSourceFolder != null,
                                modifier = Modifier.weight(1.2f),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) { Text("打开文件夹", fontSize = 10.sp) }
                            OutlinedButton(
                                onClick = { onViewSource?.invoke(source) },
                                enabled = !isImporting && onViewSource != null,
                                modifier = Modifier.weight(.8f),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) { Text("查看", fontSize = 10.sp) }
                            OutlinedButton(
                                onClick = { onCompareSource?.invoke(source) },
                                enabled = !isImporting && onCompareSource != null,
                                modifier = Modifier.weight(.8f),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) { Text("对比", fontSize = 10.sp) }
                            if (showImportActions) {
                                OutlinedButton(
                                    onClick = {
                                        when (group.type) {
                                            ArtifactType.MCP -> onImportMcp?.invoke(source)
                                            ArtifactType.RULE -> onImportRule?.invoke(source)
                                            ArtifactType.SKILL -> Unit
                                        }
                                    },
                                    enabled = !isImporting && when (group.type) {
                                        ArtifactType.MCP -> mcpAction.enabled && onImportMcp != null
                                        ArtifactType.RULE -> ruleAction.enabled && onImportRule != null
                                        ArtifactType.SKILL -> false
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                ) {
                                    Text(
                                        if (isImporting) {
                                            "导入中…"
                                        } else if (group.type == ArtifactType.RULE) {
                                            ruleAction.label
                                        } else {
                                            mcpAction.label
                                        },
                                        fontSize = 10.sp,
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

/** 用户级 MCP 来源操作列的纯展示结果，便于界面和单元测试共享同一禁用规则。 */
internal data class UserMcpImportAction(
    val enabled: Boolean,
    val label: String,
)

/** Rule 来源导入按钮及其协议状态；状态为空表示中央无同名 ACTIVE，仍允许普通导入。 */
internal data class UserRuleImportAction(
    val enabled: Boolean,
    val label: String,
    val state: CentralUserRuleSyncState?,
)

/**
 * 根据中央 ACTIVE 与当前物理来源所属工具的比较状态生成导入动作。
 *
 * 用户环境扫描中的 MCP 来源固定属于一个标准工具入口；若未来出现多工具共享 MCP 文件，只有所有
 * 声明工具都已同步才禁止导入，避免一个工具状态遮蔽另一个工具的差异。状态缺失或无法判断时保留
 * 导入能力，真实导入仍由应用服务重新验证路径、解析 Server 并执行 canonical 去重。
 *
 * @param source 用户级扫描产生的单个 MCP Server 物理来源。
 * @param statesByNormalizedName 中央规范化名称到目标工具状态的只读映射。
 * @return “已同步”禁用态、“导入更新”或普通“导入”动作。
 */
internal fun userMcpImportAction(
    source: UserConfigurationArtifact,
    statesByNormalizedName: Map<String, Map<ToolType, CentralUserMcpSyncState>>,
): UserMcpImportAction {
    if (source.type != ArtifactType.MCP) return UserMcpImportAction(enabled = false, label = "不可导入")
    val states = statesByNormalizedName[source.name.trim().lowercase(Locale.ROOT)].orEmpty()
    val sourceStates = source.tools.mapNotNull(states::get)
    return when {
        sourceStates.isNotEmpty() && sourceStates.all { state -> state == CentralUserMcpSyncState.SYNCED } ->
            UserMcpImportAction(enabled = false, label = "已同步")
        sourceStates.any { state -> state == CentralUserMcpSyncState.DIFFERENT } ->
            UserMcpImportAction(enabled = true, label = "导入更新")
        else -> UserMcpImportAction(enabled = true, label = "导入")
    }
}

/**
 * 根据中央 Rule 面向来源工具的真实用户级协议状态生成导入动作。
 *
 * `SYNCED` 表示正文和辅助协议文件都一致；`PENDING_UPDATE` 表示正文已一致但 AGENTS、manifest 或
 * ownership 待修复，两者都不应再次把目标文件导回中央。只有正文确实不同才显示“导入更新”。
 * 状态缺失、中央未生效或目标不是中央受管位置时保留普通导入，服务层仍会重新验证来源和实时 Hash。
 */
internal fun userRuleImportAction(
    source: UserConfigurationArtifact,
    targetsByNormalizedName: Map<String, Map<ToolType, CentralUserRuleSyncTarget>>,
): UserRuleImportAction {
    if (source.type != ArtifactType.RULE) {
        return UserRuleImportAction(enabled = false, label = "不可导入", state = null)
    }
    val targets = targetsByNormalizedName[source.name.trim().lowercase(Locale.ROOT)].orEmpty()
    val normalizedSourcePath = source.path.toAbsolutePath().normalize()
    val sourceStates = source.tools.mapNotNull { tool ->
        targets[tool]?.takeIf { target ->
            target.targetPath?.toAbsolutePath()?.normalize() == normalizedSourcePath
        }?.state
    }
    val primaryState = sourceStates.singleOrNull()
    return when {
        sourceStates.isNotEmpty() && sourceStates.all { state -> state == CentralUserRuleSyncState.SYNCED } ->
            UserRuleImportAction(enabled = false, label = "已同步", state = primaryState)
        sourceStates.isNotEmpty() && sourceStates.all { state ->
            state in setOf(CentralUserRuleSyncState.SYNCED, CentralUserRuleSyncState.PENDING_UPDATE)
        } -> UserRuleImportAction(enabled = false, label = "正文已同步", state = primaryState)
        sourceStates.any { state -> state == CentralUserRuleSyncState.DIFFERENT } ->
            UserRuleImportAction(enabled = true, label = "导入更新", state = primaryState)
        else -> UserRuleImportAction(enabled = true, label = "导入", state = primaryState)
    }
}

/**
 * 单个物理来源槽位，只展示消费工具和完整路径。
 *
 * 导入动作移到独立操作列后，本组件不再包含按钮，从而保证“用户级物理来源”表头下只有来源信息。
 * 固定高度与同序号摘要、操作槽一致；路径最多两行，超长内容省略但完整 Path 仍保留在内存模型中。
 *
 * @param source 当前物理来源；不可为空。
 */
@Composable
private fun UserConfigurationSourceDetails(source: UserConfigurationArtifact) {
    Column(
        modifier = Modifier.fillMaxWidth().height(UserConfigurationSourceSlotHeight),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            source.tools.sortedBy(ToolType::ordinal).joinToString("、") { tool -> tool.displayName },
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            source.path.toString(),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 生成单个物理来源的安全摘要。
 *
 * MCP 只读取扫描器白名单中的 transport 和 warningCount；任何新增 metadata 都不会自动透出。
 * Skill/Rule 只显示内容指纹前 12 位，不读取正文。按来源生成而不是组级拼接，保证摘要与导入按钮
 * 可以和具体路径一一对应。
 *
 * @param artifactType 当前制品类型。
 * @param source 当前物理来源。
 * @return 不包含正文、密钥或完整 MCP 文件 Hash 的稳定展示文本。
 */
internal fun userConfigurationSourceSafeSummary(
    artifactType: ArtifactType,
    source: UserConfigurationArtifact,
    ruleState: CentralUserRuleSyncState? = null,
): String = when (artifactType) {
    ArtifactType.MCP -> {
        val transport = source.metadata["mcp.transport"] ?: "UNKNOWN"
        val warningCount = source.metadata["mcp.warningCount"] ?: "0"
        "$transport · 告警 $warningCount"
    }
    ArtifactType.SKILL -> source.contentFingerprint?.let { "SHA-256 ${it.take(12)}" } ?: "未生成指纹"
    ArtifactType.RULE -> {
        val protocolSummary = when (ruleState) {
            CentralUserRuleSyncState.SYNCED -> "协议内容已同步"
            CentralUserRuleSyncState.PENDING_UPDATE -> "正文已同步，入口待修复"
            CentralUserRuleSyncState.DIFFERENT -> "与中央正文不同"
            CentralUserRuleSyncState.PENDING_CREATE -> "中央目标待创建"
            CentralUserRuleSyncState.UNSUPPORTED -> "目标协议不支持"
            CentralUserRuleSyncState.UNAVAILABLE -> "协议状态不可判断"
            CentralUserRuleSyncState.INACTIVE -> "中央 Rule 未生效"
            null -> "未关联中央 Rule"
        }
        val fingerprint = source.contentFingerprint?.let { "原文件 SHA-256 ${it.take(12)}" } ?: "无法读取原文件"
        "$protocolSummary · $fingerprint"
    }
}

/** 根据页签说明真实聚合和操作语义，避免 Rule 窗口继续显示只适用于 MCP 的提示。 */
internal fun userConfigurationDialogDescription(artifactType: ArtifactType): String = when (artifactType) {
    ArtifactType.SKILL -> "同名 Skill 跨工具合并；物理目录、所属工具和内容指纹完整保留。"
    ArtifactType.MCP -> "同名 MCP 跨工具合并；每个 Server 来源可独立查看、对比并导入中央库。"
    ArtifactType.RULE -> "同名 Rule 按物理来源隔离；每个文件可独立查看、对比并导入中央库。"
}

/** 扫描问题只展示文件名与脱敏消息，最多三条，避免长路径挤压主列表。 */
private fun buildUserScanIssueSummary(issues: List<ScanIssue>): String {
    val samples = issues.take(3).joinToString("；") { issue -> "${issue.path.fileName}: ${issue.message}" }
    val remaining = issues.size - 3
    return if (remaining > 0) "用户环境扫描问题 ${issues.size} 个：$samples；另有 $remaining 个。" else {
        "用户环境扫描问题 ${issues.size} 个：$samples"
    }
}
