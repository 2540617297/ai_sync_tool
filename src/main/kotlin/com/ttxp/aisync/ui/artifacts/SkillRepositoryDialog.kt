package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.SkillRepositoryService
import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactImportResult
import com.ttxp.aisync.domain.DiscoverableRepositorySkill
import com.ttxp.aisync.domain.RepositorySkillCentralState
import com.ttxp.aisync.domain.SkillRepository
import com.ttxp.aisync.domain.SkillRepositorySnapshot
import com.ttxp.aisync.domain.SkillCentralImportApproval
import com.ttxp.aisync.domain.SkillCentralImportConflict
import com.ttxp.aisync.domain.SkillCentralImportConfirmationRequired
import com.ttxp.aisync.ui.components.CompactDensity
import com.ttxp.aisync.ui.components.CompactWorkPageScale
import com.ttxp.aisync.ui.theme.AppTextSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale

/** 仓库更新确认弹窗关闭前保留的稳定仓库、Skill 与 Diff 身份。 */
private data class PendingRepositorySkillImport(
    val repositoryId: String,
    val skill: DiscoverableRepositorySkill,
    val conflict: SkillCentralImportConflict,
)

/**
 * 管理公开 GitHub Skill 仓库并把选中 Skill 下载到中央制品库。
 *
 * 该窗口只维护运行期列表、筛选和忙碌状态；仓库配置通过 [SkillRepositoryService] 写 SQLite，网络
 * 下载和中央导入始终在 IO 调度器执行。窗口不会直接解压 ZIP、复制文件或写项目/用户 Skill 目录。
 *
 * @param service 仓库应用服务，负责配置、下载、安全发现与中央导入。
 * @param onDismiss 关闭窗口；忙碌期间调用会被忽略，避免下载到一半丢失反馈。
 * @param onInstalled 中央导入成功后的通知；父页面据此刷新中央列表和 Revision。
 */
@Composable
internal fun SkillRepositoryDialog(
    service: SkillRepositoryService,
    onDismiss: () -> Unit,
    onInstalled: (ArtifactImportResult, String) -> Unit,
) {
    var repositories by remember { mutableStateOf<List<SkillRepository>>(emptyList()) }
    var selectedRepositoryId by remember { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<SkillRepositorySnapshot?>(null) }
    var centralStates by remember { mutableStateOf<Map<String, RepositorySkillCentralState>>(emptyMap()) }
    // 远程发现结果只在当前弹窗会话内按仓库缓存。它避免左右切换后重复下载，但不会持久化为远端事实。
    var snapshotCache by remember { mutableStateOf<Map<String, SkillRepositorySnapshot>>(emptyMap()) }
    // 中央状态与对应远程快照一起缓存；下载成功后会单独重算该仓库，避免恢复过期的“未下载”状态。
    var centralStateCache by remember {
        mutableStateOf<Map<String, Map<String, RepositorySkillCentralState>>>(emptyMap())
    }
    var repositoryInput by remember { mutableStateOf("") }
    var branchInput by remember { mutableStateOf("main") }
    var skillQuery by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<PendingRepositorySkillImport?>(null) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    /** 重新读取配置并从应用级服务缓存恢复视图；该动作不访问 GitHub。 */
    suspend fun reloadRepositories(preferredId: String? = selectedRepositoryId) {
        val (loaded, applicationViews) = withContext(Dispatchers.IO) {
            val configured = service.listRepositories()
            val cached = configured.mapNotNull { repository ->
                service.cachedRepositoryView(repository.id)?.let { view -> repository.id to view }
            }.toMap()
            configured to cached
        }
        val retainedIds = loaded.mapTo(mutableSetOf(), SkillRepository::id)
        val retainedSnapshots = snapshotCache.filterKeys(retainedIds::contains) +
            applicationViews.mapValues { (_, view) -> view.snapshot }
        val retainedCentralStates = centralStateCache.filterKeys(retainedIds::contains) +
            applicationViews.mapValues { (_, view) -> view.centralStates }
        val nextSelectedId = loaded.firstOrNull { it.id == preferredId }?.id ?: loaded.firstOrNull()?.id
        repositories = loaded
        snapshotCache = retainedSnapshots
        centralStateCache = retainedCentralStates
        selectedRepositoryId = nextSelectedId
        snapshot = repositorySnapshotFromCache(retainedSnapshots, nextSelectedId)
        centralStates = nextSelectedId?.let(retainedCentralStates::get).orEmpty()
    }

    /** 用户显式刷新选中仓库；远程错误只替换错误提示，不清空上一份成功快照。 */
    fun refreshSelectedRepository() {
        val repositoryId = selectedRepositoryId ?: return
        if (isBusy) return
        scope.launch {
            isBusy = true
            errorMessage = null
            statusMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.refreshRepositoryView(repositoryId) }
            }.onSuccess { view ->
                val loadedSnapshot = view.snapshot
                val states = view.centralStates
                snapshot = loadedSnapshot
                centralStates = states
                snapshotCache = snapshotCache + (loadedSnapshot.repository.id to loadedSnapshot)
                centralStateCache = centralStateCache + (loadedSnapshot.repository.id to states)
                statusMessage = "已发现 ${loadedSnapshot.skills.size} 个 Skill。"
            }.onFailure { error ->
                errorMessage = error.message ?: "刷新 Skill 仓库失败。"
            }
            isBusy = false
        }
    }

    /**
     * 下载并尝试导入一个仓库 Skill；同名中央内容不同时转入 Diff 确认，不显示为普通失败。
     * 确认重试仍重新下载并复核仓库发现 Hash，避免用户查看 Diff 后远端内容被替换。
     */
    fun downloadSkill(
        repositoryId: String,
        skill: DiscoverableRepositorySkill,
        approval: SkillCentralImportApproval? = null,
    ) {
        scope.launch {
            isBusy = true
            errorMessage = null
            statusMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.downloadToCentralLibrary(repositoryId, skill, approval)
                }
            }.onSuccess { result ->
                val refreshedState = withContext(Dispatchers.IO) { service.centralState(skill) }
                centralStates = centralStates + (skill.directory to refreshedState)
                centralStateCache = centralStateCache +
                    (repositoryId to (centralStateCache[repositoryId].orEmpty() + (skill.directory to refreshedState)))
                val action = when (result.change) {
                    ArtifactImportChange.CREATED_REVISION -> "已下载并激活"
                    ArtifactImportChange.REACTIVATED_REVISION -> "已下载并重新激活"
                    ArtifactImportChange.NO_CHANGE -> "中央版本已是最新"
                }
                val message = "$action ${result.artifact.name} r${result.revision.catalogRevision}。"
                statusMessage = message
                onInstalled(result, message)
            }.onFailure { error ->
                if (error is SkillCentralImportConfirmationRequired) {
                    pendingImport = PendingRepositorySkillImport(repositoryId, skill, error.conflict)
                } else {
                    errorMessage = error.message ?: "下载 Skill 到中央制品库失败。"
                }
            }
            isBusy = false
        }
    }

    LaunchedEffect(Unit) {
        runCatching { reloadRepositories() }
            .onFailure { error -> errorMessage = error.message ?: "读取 Skill 仓库失败。" }
    }

    /*
     * LazyColumn 的 items 内容会延迟读取。不能在下面的 LazyList DSL 中重复使用 snapshot!!：用户从
     * 已刷新仓库切到另一仓库时，点击回调会把可变 snapshot 清空，而上一帧的 Lazy 列表仍可能在
     * 同一次指针事件派发中构建区间，最终对 null 执行断言。这里先按当前选择捕获稳定快照；旧帧即使
     * 完成一次延迟构建也只读取自己的非空对象，新帧则立即进入未刷新占位态。
     */
    val displayedSnapshot = repositorySnapshotForSelection(snapshot, selectedRepositoryId)

    DialogWindow(
        onCloseRequest = { if (!isBusy) onDismiss() },
        title = "Skill 仓库",
        state = rememberDialogState(width = 1120.dp, height = 720.dp),
    ) {
        /*
         * 复用全局紧凑密度组件，而不是在弹窗内自建 Density。组件以当前主题密度为基线，因此设置页
         * 的 80%-120% 文字比例和系统无障碍 fontScale 会继续生效；这里只额外缩小控件与间距一档。
         * DialogWindow 的 state 已在宿主密度下确定，所以外框不会随内容一起缩小。
         */
        CompactDensity(scale = CompactWorkPageScale) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                Text("Skill 仓库", fontSize = AppTextSize.sectionTitle, fontWeight = FontWeight.Bold)
                Text(
                    "添加公开 GitHub 仓库，刷新其中的 SKILL.md，并把选中 Skill 下载到中央制品库。下载不会直接修改项目或用户目录。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = AppTextSize.body,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = repositoryInput,
                        onValueChange = { repositoryInput = it },
                        label = { Text("GitHub 仓库") },
                        placeholder = { Text("anthropics/skills 或 GitHub URL") },
                        singleLine = true,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = branchInput,
                        onValueChange = { branchInput = it },
                        label = { Text("分支") },
                        singleLine = true,
                        enabled = !isBusy,
                        modifier = Modifier.width(180.dp),
                    )
                    Button(
                        onClick = {
                            if (isBusy) return@Button
                            scope.launch {
                                isBusy = true
                                errorMessage = null
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        service.addRepository(repositoryInput, branchInput)
                                    }
                                }.onSuccess { added ->
                                    repositoryInput = ""
                                    reloadRepositories(added.id)
                                    statusMessage = "已添加 ${added.coordinate}。点击刷新发现 Skill。"
                                }.onFailure { error ->
                                    errorMessage = error.message ?: "添加 Skill 仓库失败。"
                                }
                                isBusy = false
                            }
                        },
                        enabled = !isBusy && repositoryInput.isNotBlank() && branchInput.isNotBlank(),
                    ) {
                        Text("添加仓库")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        modifier = Modifier.width(330.dp).fillMaxHeight(),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("仓库 (${repositories.size})", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                OutlinedButton(
                                    onClick = ::refreshSelectedRepository,
                                    enabled = !isBusy && selectedRepositoryId != null &&
                                        repositories.any { it.id == selectedRepositoryId && it.enabled },
                                ) {
                                    Text("刷新")
                                }
                            }
                            HorizontalDivider()
                            if (repositories.isEmpty()) {
                                Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        "还没有仓库。\n可以先添加 anthropics/skills。",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = AppTextSize.body,
                                    )
                                }
                            } else {
                                LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    items(repositories, key = SkillRepository::id) { repository ->
                                        val selected = repository.id == selectedRepositoryId
                                        Surface(
                                            modifier = Modifier.fillMaxWidth().clickable(enabled = !isBusy) {
                                                selectedRepositoryId = repository.id
                                                snapshot = repositorySnapshotFromCache(snapshotCache, repository.id)
                                                centralStates = centralStateCache[repository.id].orEmpty()
                                                statusMessage = null
                                                errorMessage = null
                                                skillQuery = ""
                                            },
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surface
                                            },
                                        ) {
                                            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Checkbox(
                                                        checked = repository.enabled,
                                                        onCheckedChange = { enabled ->
                                                            if (isBusy) return@Checkbox
                                                            scope.launch {
                                                                isBusy = true
                                                                runCatching {
                                                                    withContext(Dispatchers.IO) {
                                                                        service.setRepositoryEnabled(repository.id, enabled)
                                                                    }
                                                                }.onSuccess { updated ->
                                                                    reloadRepositories(updated.id)
                                                                }.onFailure { error ->
                                                                    errorMessage = error.message ?: "更新仓库状态失败。"
                                                                }
                                                                isBusy = false
                                                            }
                                                        },
                                                        enabled = !isBusy,
                                                    )
                                                    Column(Modifier.weight(1f)) {
                                                        Text("${repository.owner}/${repository.name}", fontWeight = FontWeight.Medium)
                                                        Text(
                                                            repository.branch,
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = AppTextSize.micro,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                    TextButton(
                                                        onClick = {
                                                            runCatching { uriHandler.openUri(githubRepositoryUrl(repository)) }
                                                                .onFailure { error ->
                                                                    errorMessage = error.message ?: "打开 GitHub 仓库页面失败。"
                                                                }
                                                        },
                                                        enabled = !isBusy,
                                                    ) {
                                                        Text("查看", fontSize = AppTextSize.caption)
                                                    }
                                                    OutlinedButton(
                                                        onClick = {
                                                            if (isBusy) return@OutlinedButton
                                                            scope.launch {
                                                                isBusy = true
                                                                runCatching {
                                                                    withContext(Dispatchers.IO) { service.removeRepository(repository.id) }
                                                                }.onSuccess {
                                                                    reloadRepositories(null)
                                                                    statusMessage = "已删除仓库配置；中央 Skill 未受影响。"
                                                                }.onFailure { error ->
                                                                    errorMessage = error.message ?: "删除仓库失败。"
                                                                }
                                                                isBusy = false
                                                            }
                                                        },
                                                        enabled = !isBusy,
                                                    ) {
                                                        Text("删除", fontSize = AppTextSize.caption)
                                                    }
                                                }
                                            }
                                        }
                                        HorizontalDivider()
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    displayedSnapshot?.repository?.coordinate ?: "仓库 Skill",
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = skillQuery,
                                    onValueChange = { skillQuery = it },
                                    label = { Text("查询 Skill") },
                                    placeholder = { Text("名称、目录或描述") },
                                    singleLine = true,
                                    enabled = displayedSnapshot != null && !isBusy,
                                    modifier = Modifier.width(280.dp),
                                )
                            }
                            HorizontalDivider()
                            val filteredSkills = displayedSnapshot?.let { current ->
                                filterRepositorySkills(current.skills, skillQuery)
                            }.orEmpty()
                            when {
                                isBusy && displayedSnapshot == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                                displayedSnapshot == null -> Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        "选择启用的仓库并点击“刷新”。",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                displayedSnapshot.skills.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("仓库中没有发现 Skill。")
                                }
                                filteredSkills.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        "没有匹配的 Skill。",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    items(filteredSkills, key = DiscoverableRepositorySkill::directory) { skill ->
                                        RepositorySkillRow(
                                            skill = skill,
                                            state = centralStates[skill.directory] ?: RepositorySkillCentralState.NOT_DOWNLOADED,
                                            isBusy = isBusy,
                                            onView = {
                                                val url = githubSkillManifestUrl(displayedSnapshot, skill)
                                                runCatching { uriHandler.openUri(url) }
                                                    .onFailure { error ->
                                                        errorMessage = error.message ?: "打开 GitHub Skill 页面失败。"
                                                    }
                                            },
                                            onDownload = {
                                                /*
                                                 * 回调绑定渲染该行的稳定仓库身份，不能在执行时重新读取
                                                 * selectedRepositoryId，否则快速切换可能把旧行请求发给新仓库。
                                                 */
                                                val repositoryId = displayedSnapshot.repository.id
                                                downloadSkill(repositoryId, skill)
                                            },
                                        )
                                        HorizontalDivider()
                                    }
                                }
                            }
                        }
                    }
                }

                statusMessage?.let { Text(it, color = MaterialTheme.colorScheme.primary, fontSize = AppTextSize.body) }
                errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = AppTextSize.body) }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss, enabled = !isBusy) { Text("关闭") }
                }
                }
            }
        }
    }
    pendingImport?.let { pending ->
        CentralSkillImportConfirmationDialog(
            conflict = pending.conflict,
            onDismiss = { pendingImport = null },
            onConfirm = {
                pendingImport = null
                downloadSkill(pending.repositoryId, pending.skill, pending.conflict.approval())
            },
        )
    }
}

/**
 * 返回确实属于当前选中仓库的远程快照。
 *
 * 仓库切换会从会话缓存恢复该仓库的旧快照，但 Compose 快照提交和 Lazy 列表区间计算可能跨越
 * 同一个指针事件。通过仓库稳定 ID 再做关联，可以拒绝展示其它仓库的缓存数据，并让调用方只捕获
 * 不可空的局部值。该函数纯粹筛选内存模型，不访问网络、数据库或中央制品库。
 *
 * @param snapshot 最近一次成功刷新的仓库快照；尚未刷新或切换中时可空。
 * @param selectedRepositoryId 左侧当前选中的仓库稳定 ID；没有仓库时可空。
 * @return 身份匹配的快照；任一参数为空或仓库不匹配时返回 `null`。
 */
internal fun repositorySnapshotForSelection(
    snapshot: SkillRepositorySnapshot?,
    selectedRepositoryId: String?,
): SkillRepositorySnapshot? = snapshot?.takeIf { candidate ->
    selectedRepositoryId != null && candidate.repository.id == selectedRepositoryId
}

/**
 * 从当前弹窗会话缓存恢复选中仓库最近一次成功刷新的快照。
 *
 * 缓存键和快照内部仓库 ID 必须同时匹配；即使内存映射因未来代码缺陷放错条目，也不会把 A 仓库
 * 的 Skill 展示在 B 仓库下。关闭弹窗后 Compose 状态销毁，因此本函数不会跨会话返回陈旧数据。
 */
internal fun repositorySnapshotFromCache(
    cache: Map<String, SkillRepositorySnapshot>,
    selectedRepositoryId: String?,
): SkillRepositorySnapshot? {
    val selectedId = selectedRepositoryId ?: return null
    return repositorySnapshotForSelection(cache[selectedId], selectedId)
}

/**
 * 按仓库 Skill 的名称、安装名、相对目录和说明执行不区分大小写的本地查询。
 *
 * 查询只作用于最近一次成功刷新的内存快照，不触发 GitHub 请求，也不会修改仓库或中央制品。多个
 * 空白分隔词采用 AND 语义，使 `java review` 可以缩小到同时包含两个词的条目；空查询保留原顺序。
 */
internal fun filterRepositorySkills(
    skills: List<DiscoverableRepositorySkill>,
    query: String,
): List<DiscoverableRepositorySkill> {
    val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotBlank)
    if (terms.isEmpty()) return skills
    return skills.filter { skill ->
        val searchable = listOf(skill.displayName, skill.installName, skill.directory, skill.description)
            .joinToString("\n")
            .lowercase(Locale.ROOT)
        terms.all(searchable::contains)
    }
}

/**
 * 构造某个仓库 Skill 的 GitHub `SKILL.md` 网页地址。
 *
 * owner、仓库名和分支已在持久化前通过白名单校验；Skill 目录来自受限 ZIP 解压结果。这里仍使用
 * [URI] 的分层构造器编码空格、Unicode 和保留字符，避免把仓库内容直接拼成可注入的浏览器 URL。
 */
internal fun githubSkillManifestUrl(
    snapshot: SkillRepositorySnapshot,
    skill: DiscoverableRepositorySkill,
): String {
    require(skill.repositoryId == snapshot.repository.id) { "Skill 不属于当前仓库：${skill.displayName}" }
    val skillDirectory = skill.directory.trim('/').let { directory ->
        if (directory.isEmpty()) "" else "/$directory"
    }
    val path = "/${snapshot.repository.owner}/${snapshot.repository.name}/blob/${snapshot.resolvedBranch}" +
        "$skillDirectory/SKILL.md"
    return URI("https", "github.com", path, null).toASCIIString()
}

/**
 * 构造不含分支、凭据和查询参数的标准 GitHub 仓库主页。
 *
 * owner 和仓库名已经通过严格 ASCII 白名单校验，这里仍使用 [URI] 分层构造器形成唯一 HTTPS 地址。
 * 调用方只有在用户明确点击“查看”时才把返回值交给系统浏览器，本函数自身不访问网络。
 */
internal fun githubRepositoryUrl(repository: SkillRepository): String =
    URI("https", "github.com", "/${repository.owner}/${repository.name}", null).toASCIIString()

/** 单个仓库 Skill 卡片；查看只打开 GitHub 网页，下载按钮只发出应用服务请求。 */
@Composable
private fun RepositorySkillRow(
    skill: DiscoverableRepositorySkill,
    state: RepositorySkillCentralState,
    isBusy: Boolean,
    onView: () -> Unit,
    onDownload: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(skill.displayName, fontWeight = FontWeight.SemiBold)
            Text(
                skill.directory.ifBlank { "仓库根目录" },
                fontFamily = FontFamily.Monospace,
                fontSize = AppTextSize.micro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (skill.description.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    skill.description,
                    fontSize = AppTextSize.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "SHA-256 ${skill.contentHash.take(12)}… · ${state.displayName}",
                fontSize = AppTextSize.micro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = onView, enabled = !isBusy) {
            Text("查看")
        }
        Button(
            onClick = onDownload,
            enabled = !isBusy && state != RepositorySkillCentralState.CURRENT,
        ) {
            Text(if (state == RepositorySkillCentralState.UPDATE_AVAILABLE) "更新中央" else "下载")
        }
    }
}
