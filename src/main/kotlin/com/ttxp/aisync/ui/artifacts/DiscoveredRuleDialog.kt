package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.DiscoveredRuleGroup
import com.ttxp.aisync.domain.DiscoveredRuleLibraryState
import com.ttxp.aisync.domain.RuleOccurrence
import com.ttxp.aisync.domain.ToolType
import java.util.Locale

private val DiscoverySuccess = Color(0xFF16803C)
private val DiscoveryWarning = Color(0xFFB45309)
private val DiscoveryPrimary = Color(0xFF155EEF)

/**
 * 展示登记项目扫描到的 Rule，并提供导入中央制品库的显式入口。
 *
 * 页面按照“逻辑 Rule → 项目/工具目标格式”两级结构展示，与 MCP 项目发现保持一致。第一层表达
 * 逻辑名称、工具集合和汇总关系；第二层逐项展示各工具真实目标 Hash，并绑定项目文件以及查看、
 * 对比、导入动作。三端格式天然不同，不能把某一个物理 Hash 冒充逻辑 Rule 的统一身份。
 *
 * @param groups 服务层按工具和目标 Hash 保留的物理分组，不能在 UI 中改写其状态或 Hash。
 * @param initialQuery 打开弹窗时的查询条件；项目详情跳转传 Rule 名称，手动打开传空字符串。
 * @param isBusy 页面是否正在执行 IO；忙碌时关闭和物理来源动作均禁用。
 * @param onDismiss 关闭当前弹窗，不修改扫描缓存。
 * @param onImport 导入被点击行所属物理来源；分组只提供中央关系，不能默认选择第一条来源。
 * @param onOpenFolder 打开明确来源所在文件夹。
 * @param onView 查看明确来源的有界只读正文。
 * @param onCompareWithCentral 按来源工具对比中央 ACTIVE 的真实目标投影。
 */
@Composable
internal fun DiscoveredRuleDialog(
    groups: List<DiscoveredRuleGroup>,
    initialQuery: String,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onImport: (DiscoveredRuleGroup, RuleOccurrence) -> Unit,
    onOpenFolder: (RuleOccurrence) -> Unit,
    onView: (RuleOccurrence) -> Unit,
    onCompareWithCentral: (RuleOccurrence, String) -> Unit,
) {
    // 将初始条件作为 remember 键，确保连续从不同项目 Rule 跳转时弹窗展示最新名称。
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    val logicalGroups = remember(groups) { groupRuleDiscoveries(groups) }
    val visible = remember(logicalGroups, query) { filterDiscoveredRules(logicalGroups, query) }

    DialogWindow(
        onCloseRequest = onDismiss,
        title = "项目发现 Rule",
        state = rememberDialogState(width = 1180.dp, height = 700.dp),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("项目发现", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "这里只展示已登记项目扫描到的 Rule；导入会再次核对实时文件，不会修改项目配置。",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("搜索名称、工具或项目") },
                        singleLine = true,
                        modifier = Modifier.width(300.dp),
                    )
                }

                if (visible.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            if (groups.isEmpty()) {
                                "当前扫描缓存中没有发现 Rule，请先刷新已登记项目。"
                            } else {
                                "没有符合条件的 Rule。"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(visible, key = RuleDiscoveryLogicalGroup::stableKey) { group ->
                            DiscoveredRuleGroupBlock(
                                group = group,
                                isBusy = isBusy,
                                onImport = onImport,
                                onOpenFolder = onOpenFolder,
                                onView = onView,
                                onCompareWithCentral = onCompareWithCentral,
                            )
                            HorizontalDivider(color = Color(0xFFF1F5F9))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss, enabled = !isBusy) { Text("关闭") }
                }
            }
        }
    }
}

/**
 * 一个逻辑 Rule 的两级展示块。
 *
 * 分组标题不绑定物理路径或单一 Hash，只展示名称、工具集合、目标格式数量与汇总关系；下面每一行
 * 才绑定一个明确 [RuleOccurrence] 及所属物理分组。这样同一个中央 Rule 的 Codex Guidance、Cursor
 * MDC、Claude Markdown 即使 Hash 不同也只出现一个标题，同时仍保留每个目标格式的真实证据。
 */
@Composable
private fun DiscoveredRuleGroupBlock(
    group: RuleDiscoveryLogicalGroup,
    isBusy: Boolean,
    onImport: (DiscoveredRuleGroup, RuleOccurrence) -> Unit,
    onOpenFolder: (RuleOccurrence) -> Unit,
    onView: (RuleOccurrence) -> Unit,
    onCompareWithCentral: (RuleOccurrence, String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(group.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${group.tools.joinToString(" / ") { it.displayName }} · ${group.variants.size} 个目标格式",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }
            Text(group.state.displayName, color = discoveryStateColor(group.state), fontSize = 11.sp)
        }

        group.variants.forEach { variant ->
            variant.occurrences.forEach { occurrence ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "${occurrence.projectName} / ${occurrence.tool.displayName}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            occurrence.sourcePath.toString(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "目标 Hash ${variant.sourceChecksum.take(18)} · ${variant.state.displayName}",
                            color = discoveryStateColor(variant.state),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                        )
                    }
                    Row(
                        modifier = Modifier.width(380.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onOpenFolder(occurrence) },
                            enabled = !isBusy,
                            modifier = Modifier.width(96.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("打开文件夹", fontSize = 10.sp) }
                        OutlinedButton(
                            onClick = { onView(occurrence) },
                            enabled = !isBusy,
                            modifier = Modifier.width(62.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("查看", fontSize = 10.sp) }
                        OutlinedButton(
                            onClick = {
                                variant.centralArtifactId?.let { artifactId -> onCompareWithCentral(occurrence, artifactId) }
                            },
                            enabled = !isBusy && ruleDiscoveryCanCompareWithCentral(variant),
                            modifier = Modifier.width(62.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("对比", fontSize = 10.sp) }
                        Button(
                            onClick = { onImport(variant, occurrence) },
                            enabled = !isBusy && variant.state != DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) {
                            Text(ruleDiscoveryImportLabel(variant.state), fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

/** 只有已经关联中央 ACTIVE 的 Rule 物理分组才能进入同工具目标投影对比。 */
internal fun ruleDiscoveryCanCompareWithCentral(group: DiscoveredRuleGroup): Boolean =
    group.centralArtifactId != null && group.state in setOf(
        DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
        DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL,
    )

/** 导入按钮保留 Rule 的版本/激活语义，同时沿用 MCP 的固定操作列布局。 */
private fun ruleDiscoveryImportLabel(state: DiscoveredRuleLibraryState): String = when (state) {
    DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL -> "导入新版本"
    DiscoveredRuleLibraryState.CENTRAL_INACTIVE -> "重新激活"
    DiscoveredRuleLibraryState.NOT_IMPORTED,
    DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
    -> "导入"
}

/**
 * 把服务层按“工具 + 目标 Hash”保留的物理分组归并为界面逻辑 Rule。
 *
 * 已关联来源以中央制品稳定 ID 为最强身份，因此不同工具、不同目标 Hash 仍归到同一标题。未关联来源
 * 没有中央证据，只合并规范化名称和公共正文都相同的来源；同名但正文不同继续显示为不同逻辑组。
 * 本函数只改变展示层级，不修改服务层关系状态、Hash、导入对象或项目扫描缓存。
 *
 * @param groups 项目扫描形成的物理 Rule 分组，允许为空。
 * @return 按风险状态和名称稳定排序的逻辑 Rule；每个输入分组只会属于一个输出项。
 */
internal fun groupRuleDiscoveries(groups: List<DiscoveredRuleGroup>): List<RuleDiscoveryLogicalGroup> = groups
    .groupBy { group ->
        group.centralArtifactId?.let { RuleDiscoveryIdentity.Central(it) }
            ?: RuleDiscoveryIdentity.Unmanaged(
                normalizedName = group.name.trim().lowercase(Locale.ROOT),
                normalizedBody = normalizeRuleDiscoveryBody(group.occurrences.first().document.commonBody),
            )
    }
    .map { (identity, variants) ->
        val sortedVariants = variants.sortedWith(
            compareBy<DiscoveredRuleGroup> { it.tool.ordinal }
                .thenBy(DiscoveredRuleGroup::sourceChecksum),
        )
        val stableSuffix = sortedVariants.joinToString("|") { "${it.tool.name}:${it.sourceChecksum}" }
        RuleDiscoveryLogicalGroup(
            stableKey = when (identity) {
                is RuleDiscoveryIdentity.Central -> "central:${identity.artifactId}"
                is RuleDiscoveryIdentity.Unmanaged -> "unmanaged:${identity.normalizedName}:$stableSuffix"
            },
            name = sortedVariants.firstNotNullOfOrNull(DiscoveredRuleGroup::centralTitle)
                ?.takeIf(String::isNotBlank)
                ?: sortedVariants.first().name,
            tools = sortedVariants.mapTo(linkedSetOf(), DiscoveredRuleGroup::tool),
            variants = sortedVariants,
            state = aggregateRuleDiscoveryState(sortedVariants.map(DiscoveredRuleGroup::state)),
        )
    }
    .sortedWith(
        compareBy<RuleDiscoveryLogicalGroup> { it.state.ordinal }
            .thenBy { it.name.lowercase(Locale.ROOT) },
    )

/**
 * 过滤已经归并的逻辑 Rule，查询不区分大小写且不改变稳定排序。
 *
 * @param groups [groupRuleDiscoveries] 的逻辑结果。
 * @param query 用户输入；空白时直接返回原列表。
 * @return 名称、工具、目标 Hash、项目名或物理路径任一命中的逻辑分组。
 */
internal fun filterDiscoveredRules(
    groups: List<RuleDiscoveryLogicalGroup>,
    query: String,
): List<RuleDiscoveryLogicalGroup> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    if (normalizedQuery.isEmpty()) return groups
    return groups.filter { group ->
        group.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            group.tools.any { tool -> tool.displayName.lowercase(Locale.ROOT).contains(normalizedQuery) } ||
            group.variants.any { variant ->
                variant.sourceChecksum.contains(normalizedQuery) ||
                    variant.occurrences.any { occurrence ->
                        occurrence.projectName.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                            occurrence.sourcePath.toString().lowercase(Locale.ROOT).contains(normalizedQuery)
                    }
            }
    }
}

/** 公共正文只统一换行和文件末尾空行；正文字符本身不 trim，避免把真实内容差异折叠。 */
private fun normalizeRuleDiscoveryBody(body: String): String = body
    .replace("\r\n", "\n")
    .replace('\r', '\n')
    .trimEnd('\n')

/** 汇总状态采用风险优先级；每个物理来源仍在第二层展示自己的精确状态。 */
private fun aggregateRuleDiscoveryState(states: List<DiscoveredRuleLibraryState>): DiscoveredRuleLibraryState {
    require(states.isNotEmpty()) { "逻辑 Rule 至少需要一个物理目标状态。" }
    return when {
        DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL in states -> DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL
        DiscoveredRuleLibraryState.CENTRAL_INACTIVE in states -> DiscoveredRuleLibraryState.CENTRAL_INACTIVE
        DiscoveredRuleLibraryState.NOT_IMPORTED in states -> DiscoveredRuleLibraryState.NOT_IMPORTED
        else -> DiscoveredRuleLibraryState.SAME_AS_CENTRAL
    }
}

/** 项目发现弹窗的逻辑标题模型；[variants] 完整保留各工具目标 Hash 和强类型来源。 */
internal data class RuleDiscoveryLogicalGroup(
    val stableKey: String,
    val name: String,
    val tools: Set<ToolType>,
    val variants: List<DiscoveredRuleGroup>,
    val state: DiscoveredRuleLibraryState,
)

/** 中央稳定 ID 优先；未入库时使用规范化名称与公共正文作为保守展示身份。 */
private sealed interface RuleDiscoveryIdentity {
    data class Central(val artifactId: String) : RuleDiscoveryIdentity

    data class Unmanaged(
        val normalizedName: String,
        val normalizedBody: String,
    ) : RuleDiscoveryIdentity
}

/** 中央关系状态色只用于提示，不代替每个来源行上的明确状态文字。 */
private fun discoveryStateColor(state: DiscoveredRuleLibraryState): Color = when (state) {
    DiscoveredRuleLibraryState.SAME_AS_CENTRAL -> DiscoverySuccess
    DiscoveredRuleLibraryState.NOT_IMPORTED -> DiscoveryPrimary
    DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL,
    DiscoveredRuleLibraryState.CENTRAL_INACTIVE,
    -> DiscoveryWarning
}
