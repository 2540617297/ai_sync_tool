package com.ttxp.aisync.ui.syncv2

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ToolType

/**
 * “挂载制品”弹窗的上下文。
 *
 * @property project 接收订阅的目标项目。
 * @property lockedArtifacts 从拖拽模式进入时锁定的一个或多个中央制品；空列表表示项目树入口，
 * 用户可在弹窗内自由选择中央制品。锁定集合只允许选择目标工具，不能在确认前悄悄增删拖拽项。
 * @property initialTools 点击已编排制品卡片时预选的当前工具；非空表示编辑现有工具集合，已有项与
 * 未选项都可切换，但确认时仍至少保留一个目标工具。
 * @property availableTargetCount 本轮拖拽已选择的项目与当前用户目标总数；大于 1 时可批量应用。
 */
internal data class MountArtifactsRequest(
    val project: RegisteredProject,
    val lockedArtifacts: List<SyncCenterArtifactItem> = emptyList(),
    val initialTools: Set<ToolType> = emptySet(),
    val availableTargetCount: Int = 1,
) {
    init {
        require(lockedArtifacts.map(SyncCenterArtifactItem::id).distinct().size == lockedArtifacts.size) {
            "拖拽锁定制品不能包含重复 ID"
        }
        require(initialTools.isEmpty() || lockedArtifacts.size == 1) {
            "编辑目标工具时必须锁定且只能锁定一个中央制品"
        }
        require(availableTargetCount >= 1) { "可应用目标数量至少为 1" }
    }

    /** 是否由已编排制品卡片进入，用于双向编辑当前工具集合。 */
    val isToolEditing: Boolean
        get() = initialTools.isNotEmpty()

    /** 挂载、拖入或编辑都至少需要一个目标工具。 */
    fun canConfirmTools(selectedTools: Set<ToolType>): Boolean =
        selectedTools.isNotEmpty()
}

/**
 * 当前用户落点的制品与工具选择请求。
 *
 * 用户环境不属于项目，不能复用 [MountArtifactsRequest] 伪造项目身份。请求只锁定拖拽携带的中央
 * 制品，并在编辑单个制品时预选现有工具；确认结果仍只更新内存中的一次性用户级草稿。
 *
 * @property lockedArtifacts 本次拖入或编辑的 ACTIVE 中央制品，不能为空且不得重复。
 * @property initialTools 编辑单个制品时的已有目标工具；空集合表示首次拖入。
 * @property availableTargetCount 本轮拖拽已选择的项目与当前用户目标总数；大于 1 时可批量应用。
 */
internal data class UserMountArtifactsRequest(
    val lockedArtifacts: List<SyncCenterArtifactItem>,
    val initialTools: Set<ToolType> = emptySet(),
    val availableTargetCount: Int = 1,
) {
    init {
        require(lockedArtifacts.isNotEmpty()) { "用户级工具选择必须锁定至少一个中央制品" }
        require(lockedArtifacts.map(SyncCenterArtifactItem::id).distinct().size == lockedArtifacts.size) {
            "用户级工具选择不能包含重复制品 ID"
        }
        require(initialTools.isEmpty() || lockedArtifacts.size == 1) {
            "编辑用户级工具时必须且只能锁定一个中央制品"
        }
        require(availableTargetCount >= 1) { "可应用目标数量至少为 1" }
    }

    /** 非空预选工具表示从已有用户级制品卡进入编辑。 */
    val isToolEditing: Boolean
        get() = initialTools.isNotEmpty()
}

/**
 * 项目挂载中央制品的二级确认框。
 *
 * 数据库订阅必须带目标工具，因此弹窗在草图的“添加 Skill/MCP/Rule”之后补充 Codex、Cursor、Claude
 * 工具选择。确认只创建/复用订阅，不生成计划、不写项目文件；真实兼容性仍由对应规划服务校验。
 *
 * @param request 当前项目和可选拖拽制品。
 * @param artifacts 全部 ACTIVE 中央制品。
 * @param isBusy 是否正在创建订阅。
 * @param onConfirm 返回制品、工具集合以及是否应用到所有已选目标。
 * @param onDismiss 关闭弹窗；忙碌时由调用方拒绝关闭。
 */
@Composable
internal fun MountArtifactsDialog(
    request: MountArtifactsRequest,
    artifacts: List<SyncCenterArtifactItem>,
    isBusy: Boolean,
    onConfirm: (List<SyncCenterArtifactItem>, Set<ToolType>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val lockedArtifacts = request.lockedArtifacts
    val lockedArtifactIds = lockedArtifacts.mapTo(linkedSetOf(), SyncCenterArtifactItem::id)
    val locked = lockedArtifacts.isNotEmpty()
    if (locked) {
        // 从拖拽或已编排卡片进入时，项目级与用户级必须使用完全相同的工具选择界面；作用域差异
        // 只由确认回调决定，不能让用户学习两套视觉和交互规则。
        LockedArtifactToolSelectionDialog(
            targetLabel = request.project.name,
            artifacts = lockedArtifacts,
            initialTools = request.initialTools,
            isEditing = request.isToolEditing,
            availableTargetCount = request.availableTargetCount,
            isBusy = isBusy,
            onConfirm = { tools, applyToAll -> onConfirm(lockedArtifacts, tools, applyToAll) },
            onDismiss = onDismiss,
        )
        return
    }
    var selectedType by remember(request) { mutableStateOf(lockedArtifacts.firstOrNull()?.type ?: ArtifactType.SKILL) }
    var query by remember(request) { mutableStateOf("") }
    var selectedArtifactIds by remember(request) {
        mutableStateOf<Set<String>>(lockedArtifactIds)
    }
    // 首次挂载不猜测目标工具；编辑模式完整预选卡片当前集合，允许在同一二级框内增删。
    var selectedTools by remember(request) { mutableStateOf(request.initialTools) }
    val visibleArtifacts = artifacts.filter { artifact ->
        (locked || artifact.type == selectedType) &&
            (query.isBlank() || artifact.name.contains(query.trim(), ignoreCase = true))
    }.let { filtered ->
        if (!locked) filtered else filtered.filter { artifact -> artifact.id in lockedArtifactIds }
    }
    val selectedArtifacts = artifacts.filter { artifact -> artifact.id in selectedArtifactIds }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = {
            Text(
                if (request.isToolEditing) {
                    "调整 ${lockedArtifacts.single().name} 的目标工具"
                } else if (!locked) {
                    "向 ${request.project.name} 挂载中央制品"
                } else if (lockedArtifacts.size == 1) {
                    "拖拽到 ${request.project.name}"
                } else {
                    "拖拽 ${lockedArtifacts.size} 个制品到 ${request.project.name}"
                },
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (request.isToolEditing) {
                        "勾选新增工具，取消勾选可移出本次编排；不会取消已有长期订阅或写入项目。"
                    } else {
                        "挂载只创建长期订阅并加入当前编排，不会立即写入项目；点击同步后仍需计划与二次确认。"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
                if (!locked) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ArtifactType.entries.forEach { type ->
                            val selected = selectedType == type
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = if (selected) SyncCenterV2Purple else Color.White,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) SyncCenterV2Purple else SyncCenterV2Border,
                                ),
                                onClick = { selectedType = type },
                            ) {
                                Text(
                                    type.displayName,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("查询中央制品") },
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visibleArtifacts, key = SyncCenterArtifactItem::id) { artifact ->
                        val selected = artifact.id in selectedArtifactIds
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) SyncCenterV2PurpleSoft else SyncCenterV2PanelBackground,
                            border = BorderStroke(
                                1.dp,
                                if (selected) SyncCenterV2Purple else SyncCenterV2Border,
                            ),
                            onClick = {
                                if (!locked) {
                                    selectedArtifactIds = if (selected) {
                                        selectedArtifactIds - artifact.id
                                    } else {
                                        selectedArtifactIds + artifact.id
                                    }
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Checkbox(
                                    checked = selected,
                                    enabled = !locked,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = SyncCenterV2Purple,
                                        uncheckedColor = SyncCenterV2Purple,
                                    ),
                                    onCheckedChange = null,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        artifact.name,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${artifact.type.displayName} · r${artifact.catalogRevision ?: "-"}",
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    artifact.warning?.let { warning ->
                                        Text(
                                            warning,
                                            fontSize = 9.sp,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Text("目标工具（至少选择一个）", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ToolType.entries.forEach { tool ->
                        val checked = tool in selectedTools
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = checked,
                                enabled = !isBusy,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = SyncCenterV2Purple,
                                    uncheckedColor = SyncCenterV2Purple,
                                ),
                                onCheckedChange = { selected ->
                                    selectedTools = if (selected) selectedTools + tool else selectedTools - tool
                                },
                            )
                            Text(
                                tool.displayName,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isBusy && selectedArtifacts.isNotEmpty() && request.canConfirmTools(selectedTools),
                colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                onClick = { onConfirm(selectedArtifacts, selectedTools, false) },
            ) {
                Text(
                    when {
                        isBusy -> if (request.isToolEditing) "保存中" else "挂载中"
                        request.isToolEditing -> "确认调整"
                        else -> "确认挂载"
                    },
                )
            }
        },
        dismissButton = {
            OutlinedButton(enabled = !isBusy, onClick = onDismiss) {
                Text("取消", color = SyncCenterV2Purple)
            }
        },
    )
}

/**
 * 当前用户落点的工具确认框。
 *
 * 该弹窗刻意放在拖放之后：目标选择框只表达“当前用户”这一环境，Codex、Cursor、Claude 是同一
 * 环境下的部署工具，不应在目标列表中伪装成三个并列用户。确认不会创建项目订阅，也不会写入用户
 * 配置；调用方只把结果转换为 [UserDragAssignment]，真实写入仍需统一计划和二次确认。
 *
 * @param request 锁定的中央制品和可选编辑初值。
 * @param isBusy 页面是否正在执行其它同步操作；忙碌时禁止关闭或确认，避免草稿竞态。
 * @param onConfirm 返回锁定制品、至少一个目标工具及是否应用到所有已选目标。
 * @param onDismiss 安全关闭弹窗。
 */
@Composable
internal fun UserMountArtifactsDialog(
    request: UserMountArtifactsRequest,
    isBusy: Boolean,
    onConfirm: (List<SyncCenterArtifactItem>, Set<ToolType>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    LockedArtifactToolSelectionDialog(
        targetLabel = "当前用户",
        artifacts = request.lockedArtifacts,
        initialTools = request.initialTools,
        isEditing = request.isToolEditing,
        availableTargetCount = request.availableTargetCount,
        isBusy = isBusy,
        onConfirm = { tools, applyToAll -> onConfirm(request.lockedArtifacts, tools, applyToAll) },
        onDismiss = onDismiss,
    )
}

/**
 * 拖拽编排统一使用的“制品 → 目标工具”选择框。
 *
 * 项目级和用户级在确认后的持久化语义不同，但弹窗阶段都只是在锁定制品上选择工具。因此这里不
 * 接收项目 ID、用户目录或订阅服务，只返回工具集合，确保 UI 无法越过应用层直接产生副作用。
 *
 * @param targetLabel 目标显示名称，例如项目名或“当前用户”；只用于说明，不参与目标身份计算。
 * @param artifacts 本次拖入的非空 ACTIVE 中央制品列表。
 * @param initialTools 编辑既有卡片时预选的工具；首次拖入为空。
 * @param isEditing 是否正在调整既有编排卡片。
 * @param availableTargetCount 本轮拖拽已选择的目标总数；编辑模式不开放批量应用。
 * @param isBusy 页面是否正在处理其它操作；为 `true` 时禁止关闭和确认。
 * @param onConfirm 返回至少一个工具以及是否应用到所有已选目标。
 * @param onDismiss 安全关闭弹窗。
 */
@Composable
private fun LockedArtifactToolSelectionDialog(
    targetLabel: String,
    artifacts: List<SyncCenterArtifactItem>,
    initialTools: Set<ToolType>,
    isEditing: Boolean,
    availableTargetCount: Int,
    isBusy: Boolean,
    onConfirm: (Set<ToolType>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    require(artifacts.isNotEmpty()) { "拖拽工具选择必须包含至少一个中央制品" }
    var selectedTools by remember(artifacts, initialTools) { mutableStateOf(initialTools) }
    var applyToAllTargets by remember(artifacts, availableTargetCount) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                if (isEditing) "调整目标工具" else "选择目标工具",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (artifacts.size == 1) {
                        "${artifacts.single().name} → $targetLabel"
                    } else {
                        "${artifacts.size} 个中央制品 → $targetLabel"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "这里只更新编排草稿；生成同步计划并完成二次确认前，不会修改任何目标文件。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(artifacts, key = SyncCenterArtifactItem::id) { artifact ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(9.dp),
                            color = SyncCenterV2PanelBackground,
                            border = BorderStroke(1.dp, SyncCenterV2Border),
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Text(artifact.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${artifact.type.displayName} · r${artifact.catalogRevision ?: "-"}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                    }
                }
                Text("目标工具（至少选择一个）", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToolType.entries.forEach { tool ->
                        val checked = tool in selectedTools
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(9.dp),
                            color = if (checked) SyncCenterV2PurpleSoft else Color.White,
                            border = BorderStroke(1.dp, if (checked) SyncCenterV2Purple else SyncCenterV2Border),
                            onClick = {
                                if (!isBusy) {
                                    selectedTools = if (checked) selectedTools - tool else selectedTools + tool
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !isBusy,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = SyncCenterV2Purple,
                                        uncheckedColor = SyncCenterV2Purple,
                                    ),
                                    onCheckedChange = null,
                                )
                                Column {
                                    Text(tool.displayName, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "选择 ${tool.displayName} 作为该制品的目标工具",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 9.sp,
                                    )
                                }
                            }
                        }
                    }
                }
                if (!isEditing && availableTargetCount > 1) {
                    /*
                     * 批量选项只扩展本次拖拽草稿的目标范围。编辑既有卡片时隐藏，避免用户在调整
                     * 单项工具时无意覆盖其它项目或当前用户的编排。
                     */
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(9.dp),
                        color = if (applyToAllTargets) SyncCenterV2PurpleSoft else SyncCenterV2PanelBackground,
                        border = BorderStroke(
                            1.dp,
                            if (applyToAllTargets) SyncCenterV2Purple else SyncCenterV2Border,
                        ),
                        onClick = { if (!isBusy) applyToAllTargets = !applyToAllTargets },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = applyToAllTargets,
                                enabled = !isBusy,
                                colors = CheckboxDefaults.colors(checkedColor = SyncCenterV2Purple),
                                onCheckedChange = null,
                            )
                            Column {
                                Text("应用到所有已选目标", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "一次加入全部 $availableTargetCount 个项目/用户级目标",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isBusy && selectedTools.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                onClick = { onConfirm(selectedTools, applyToAllTargets) },
            ) {
                Text(if (isEditing) "保存工具" else "加入编排")
            }
        },
        dismissButton = {
            OutlinedButton(enabled = !isBusy, onClick = onDismiss) {
                Text("取消", color = SyncCenterV2Purple)
            }
        },
    )
}
