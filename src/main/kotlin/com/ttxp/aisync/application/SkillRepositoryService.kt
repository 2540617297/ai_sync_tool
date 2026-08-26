package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportResult
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoverableRepositorySkill
import com.ttxp.aisync.domain.RepositorySkillCentralState
import com.ttxp.aisync.domain.SkillRepository
import com.ttxp.aisync.domain.SkillRepositorySnapshot
import com.ttxp.aisync.domain.SkillCentralImportApproval
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.ApplicationProxySelector
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.infrastructure.GitHubSkillRepositoryClient
import com.ttxp.aisync.infrastructure.JdkGitHubArchiveDownloader
import com.ttxp.aisync.infrastructure.database.SkillRepositoryStore
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteSkillRepositoryStore
import com.ttxp.aisync.infrastructure.validateRepositoryCoordinates
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * 单次应用进程内缓存的一个 Skill 仓库视图。
 *
 * @property snapshot 最近一次成功访问 GitHub 得到的远程发现快照；它仅用于展示，不能授权下载。
 * @property centralStates [snapshot] 中各相对目录对应的实时中央状态；重开弹窗时会重新读取中央库。
 */
data class SkillRepositorySessionView(
    val snapshot: SkillRepositorySnapshot,
    val centralStates: Map<String, RepositorySkillCentralState>,
)

/**
 * 编排公开 GitHub Skill 仓库的配置、发现和“下载到中央库”用例。
 *
 * UI 只能调用本服务：仓库客户端把不可信 ZIP 留在隔离临时目录，[CentralArtifactService] 再使用
 * 现有 Hash、不可变 rN 和严格原子替换协议写中央库。任何路径都不会绕过中央库直接写项目或用户
 * Skill 目录。当前版本只支持公开仓库，不读取、不保存也不记录 GitHub Token。
 *
 * 实例按仓库 ID 维护最近一次成功刷新结果的进程内缓存，使弹窗关闭重开后无需再次访问 GitHub；
 * 缓存不落库且应用退出即销毁。下载和安装属于阻塞 IO，调用方必须放到 IO 调度器并串行化。
 */
class SkillRepositoryService(
    private val store: SkillRepositoryStore,
    private val client: GitHubSkillRepositoryClient,
    private val centralArtifactService: CentralArtifactService,
) {
    /*
     * 缓存归属应用服务实例，而不是 Compose 弹窗。AiSyncApp 在单次进程生命周期内复用同一服务，
     * 因此关闭/重开弹窗仍可恢复；应用退出后实例销毁。锁保护 IO 协程和 UI 重开时可能并发的读写。
     */
    private val sessionCacheLock = Any()
    private val sessionViews = mutableMapOf<String, SkillRepositorySessionView>()

    /** 返回全部持久化仓库配置；本方法不访问网络。 */
    fun listRepositories(): List<SkillRepository> = store.list()

    /**
     * 添加公开 GitHub 仓库，接受 `owner/name` 或标准 GitHub HTTPS URL。
     *
     * @param repositoryInput 用户输入的仓库坐标；`.git` 后缀会被安全移除。
     * @param branch 明确分支，默认由 UI 提供 `main`；不会静默回退到其它分支。
     * @return 新增并启用的仓库配置。
     * @throws IllegalArgumentException URL、owner、repository 或 branch 不符合安全白名单时抛出。
     * @throws java.sql.SQLException 相同 owner/name/branch 已存在时由唯一约束阻断。
     */
    fun addRepository(repositoryInput: String, branch: String): SkillRepository {
        val (owner, name) = parseRepositoryInput(repositoryInput)
        val normalizedBranch = branch.trim()
        validateRepositoryCoordinates(owner, name, normalizedBranch)
        val now = Instant.now()
        return store.save(
            SkillRepository(
                id = UUID.randomUUID().toString(),
                owner = owner,
                name = name,
                branch = normalizedBranch,
                enabled = true,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    /** 启用或停用仓库配置；停用不会删除中央 Skill，也不会触发网络请求。 */
    fun setRepositoryEnabled(repositoryId: String, enabled: Boolean): SkillRepository {
        val current = requireRepository(repositoryId)
        return store.save(current.copy(enabled = enabled, updatedAt = Instant.now()))
    }

    /** 删除精确仓库配置；已经下载到中央库的 Skill、Revision、订阅和项目文件均不受影响。 */
    fun removeRepository(repositoryId: String) {
        check(store.delete(repositoryId)) { "Skill 仓库已被删除：$repositoryId" }
        synchronized(sessionCacheLock) { sessionViews.remove(repositoryId) }
    }

    /**
     * 下载一次仓库快照、计算中央状态并写入单次应用会话缓存。
     *
     * 只有完整下载、发现和中央状态读取都成功后才替换旧缓存；失败保留最近一次成功结果。缓存不写
     * SQLite，也不能替代 [downloadToCentralLibrary] 的执行前重新下载与 Hash 复核。
     */
    fun refreshRepositoryView(repositoryId: String): SkillRepositorySessionView {
        val repository = requireRepository(repositoryId)
        val snapshot = client.download(repository).use { downloaded ->
            SkillRepositorySnapshot(
                repository = repository,
                resolvedBranch = downloaded.resolvedBranch,
                skills = downloaded.skills,
            )
        }
        val view = SkillRepositorySessionView(snapshot, calculateCentralStates(snapshot.skills))
        synchronized(sessionCacheLock) { sessionViews[repositoryId] = view }
        return view
    }

    /** 下载并缓存仓库后返回兼容既有调用方的快照。 */
    fun refreshRepository(repositoryId: String): SkillRepositorySnapshot = refreshRepositoryView(repositoryId).snapshot

    /**
     * 返回当前应用会话中某仓库最近一次成功刷新结果。
     *
     * 远程 Skill 列表沿用缓存，但中央状态每次读取时根据实时中央数据库重新计算，避免弹窗关闭期间
     * 通过其它入口导入或停用 Skill 后仍显示旧状态。本方法不访问 GitHub。
     */
    fun cachedRepositoryView(repositoryId: String): SkillRepositorySessionView? {
        val cachedSnapshot = synchronized(sessionCacheLock) { sessionViews[repositoryId]?.snapshot } ?: return null
        val refreshed = SkillRepositorySessionView(
            snapshot = cachedSnapshot,
            centralStates = calculateCentralStates(cachedSnapshot.skills),
        )
        return synchronized(sessionCacheLock) {
            // 仓库可能在中央状态计算期间被删除；只有缓存仍存在时才更新，不能复活已清理条目。
            if (!sessionViews.containsKey(repositoryId)) return@synchronized null
            sessionViews[repositoryId] = refreshed
            refreshed
        }
    }

    /**
     * 重新下载仓库并把用户选中的精确 Skill 直接导入中央制品库。
     *
     * 重新下载是执行前复核：只有 repositoryId、相对目录和发现阶段 Hash 都一致才允许导入。成功后
     * 临时 ZIP/目录被清理，中央工作目录和 rN 保留；不会自动创建订阅或同步项目。
     *
     * @param repositoryId 用户选中仓库的稳定 ID，执行时会重新查询配置。
     * @param expectedSkill 最近一次成功刷新中用户选中的精确 Skill 与完整内容 Hash。
     * @param approval 更新同名中央 Skill 时的一次性 Diff 确认；确认重试仍会重新下载并复核远端内容。
     * @return 中央 Revision 创建、重新激活或内容不变结果。
     */
    fun downloadToCentralLibrary(
        repositoryId: String,
        expectedSkill: DiscoverableRepositorySkill,
        approval: SkillCentralImportApproval? = null,
    ): ArtifactImportResult {
        val repository = requireRepository(repositoryId)
        val result = client.download(repository).use { downloaded ->
            val currentSkill = downloaded.skills.firstOrNull { candidate ->
                candidate.directory == expectedSkill.directory
            } ?: error("仓库刷新后已找不到 Skill：${expectedSkill.directory}")
            check(currentSkill.contentHash == expectedSkill.contentHash) {
                "仓库 Skill 已更新，请刷新列表并核对新内容后再下载：${expectedSkill.displayName}"
            }
            val sourcePath = downloaded.resolveSkill(expectedSkill)
            centralArtifactService.importRepositorySkill(
                sourceDirectory = sourcePath,
                installName = expectedSkill.installName,
                expectedContentHash = expectedSkill.contentHash,
                approval = approval,
                displaySourceLocation = "GitHub ${repository.coordinate} / " +
                    expectedSkill.directory.ifBlank { "仓库根目录" },
            )
        }
        // 中央导入成功后立即更新应用级缓存，让弹窗关闭再打开时恢复正确的“已在中央”状态。
        cachedRepositoryView(repositoryId)
        return result
    }

    /** 根据实时中央列表计算仓库卡片状态；只比较同名 Skill 和完整内容 Hash。 */
    fun centralState(skill: DiscoverableRepositorySkill): RepositorySkillCentralState {
        return centralStates(listOf(skill)).getValue(skill.directory)
    }

    /** 批量计算一次仓库快照相对中央库的状态，整批只读取一次 SQLite 中央列表。 */
    fun centralStates(skills: List<DiscoverableRepositorySkill>): Map<String, RepositorySkillCentralState> {
        val states = calculateCentralStates(skills)
        val repositoryId = skills.map(DiscoverableRepositorySkill::repositoryId).distinct().singleOrNull()
        if (repositoryId != null) {
            synchronized(sessionCacheLock) {
                val cached = sessionViews[repositoryId]
                if (cached != null) {
                    // centralState(single) 只重算一行，必须合并而不是覆盖整仓库状态；完整列表调用仍会
                    // 覆盖所有现有目录，而远程目录增删只允许由 refreshRepositoryView 替换快照。
                    sessionViews[repositoryId] = cached.copy(centralStates = cached.centralStates + states)
                }
            }
        }
        return states
    }

    /** 读取一次中央列表并计算状态；该核心函数本身不读写会话缓存，供缓存刷新安全复用。 */
    private fun calculateCentralStates(
        skills: List<DiscoverableRepositorySkill>,
    ): Map<String, RepositorySkillCentralState> {
        val centralByName = centralArtifactService.listLocalArtifacts()
            .asSequence()
            .filter { artifact -> artifact.type == ArtifactType.SKILL }
            .associateBy { artifact -> artifact.normalizedName }
        return skills.associate { skill ->
            // 仓库目录名只负责定位下载内容；中央逻辑身份与导入结果统一取 SKILL.md 的 displayName。
            // 否则目录名与声明 name 不同时，刚下载成功的 Skill 仍会被错误显示为“未下载”。
            val artifact = centralByName[normalizeName(skill.displayName)]
            val state = when {
                artifact == null -> RepositorySkillCentralState.NOT_DOWNLOADED
                artifact.activeContentHash == skill.contentHash -> RepositorySkillCentralState.CURRENT
                else -> RepositorySkillCentralState.UPDATE_AVAILABLE
            }
            skill.directory to state
        }
    }

    /** 精确读取最新仓库行，避免 UI 长期持有的已删除/停用对象继续发起下载。 */
    private fun requireRepository(repositoryId: String): SkillRepository = store.list()
        .firstOrNull { repository -> repository.id == repositoryId }
        ?: error("Skill 仓库不存在或已删除：$repositoryId")

    companion object {
        /**
         * 使用统一应用 SQLite、公开 GitHub 客户端和已经存在的中央服务创建生产实例。
         * 构造过程不自动访问网络，也不写入默认仓库，所有远程访问必须由用户显式点击触发。
         */
        fun createDefault(
            centralArtifactService: CentralArtifactService,
            settingsStore: ApplicationSettingsStore = ApplicationSettingsStore(),
        ): SkillRepositoryService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val proxySelector = ApplicationProxySelector(
                // 每次请求重新读取不到 1 KiB 的原子设置文件，让代理保存后立即生效且不持有第二份状态。
                configuredProxyProvider = { settingsStore.load().proxyUrl },
            )
            return SkillRepositoryService(
                store = SqliteSkillRepositoryStore(database),
                client = GitHubSkillRepositoryClient(JdkGitHubArchiveDownloader(proxySelector)),
                centralArtifactService = centralArtifactService,
            )
        }

        /**
         * 解析 `owner/name` 或 `https://github.com/owner/name[.git]`。
         * URL 不接受凭据、端口、查询、fragment 或额外路径，避免把非仓库 URL 带入下载链路。
         */
        internal fun parseRepositoryInput(input: String): Pair<String, String> {
            val trimmed = input.trim()
            require(trimmed.isNotEmpty()) { "请输入 GitHub 仓库，例如 anthropics/skills。" }
            val path = if (trimmed.startsWith("https://", ignoreCase = true)) {
                val uri = java.net.URI.create(trimmed)
                require(uri.scheme.equals("https", ignoreCase = true) && uri.host.equals("github.com", ignoreCase = true)) {
                    "只支持 https://github.com/owner/repository。"
                }
                require(uri.userInfo == null && uri.port == -1 && uri.query == null && uri.fragment == null) {
                    "GitHub 仓库 URL 不能包含凭据、端口、查询参数或 fragment。"
                }
                uri.path.trim('/')
            } else {
                trimmed
            }
            val segments = path.split('/').filter(String::isNotBlank)
            require(segments.size == 2) { "GitHub 仓库必须使用 owner/repository 两段格式。" }
            val owner = segments[0]
            // GitHub 仓库 URL 的 `.git` 后缀大小写不具备业务含义，统一剥离后再进入坐标校验。
            val name = segments[1].let { segment ->
                if (segment.endsWith(".git", ignoreCase = true)) segment.dropLast(4) else segment
            }
            validateRepositoryCoordinates(owner, name, "main")
            return owner to name
        }

        /** 与中央制品服务相同的名称身份规则；空白名称不会进入仓库发现结果。 */
        private fun normalizeName(name: String): String = name.trim().lowercase(Locale.ROOT).also { normalized ->
            require(normalized.isNotEmpty()) { "Skill 名称不能为空。" }
        }
    }
}
