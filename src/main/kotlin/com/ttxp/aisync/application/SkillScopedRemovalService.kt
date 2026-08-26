package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.SkillRemovalAuditRecord
import com.ttxp.aisync.domain.SkillRemovalAuditStatus
import com.ttxp.aisync.domain.SkillRemovalScope
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.SkillDirectoryRemovalRequest
import com.ttxp.aisync.infrastructure.SkillDirectoryRemovalFailedException
import com.ttxp.aisync.infrastructure.SkillDirectoryRemovalResult
import com.ttxp.aisync.infrastructure.SkillSafeRemovalWriter
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SkillRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSkillRemovalAuditRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

/**
 * 待用户确认的 Skill 物理副本移除计划。
 *
 * 计划保存明确作用域、受信根、目标与目录 Hash，不携带文件正文。执行阶段仍会重新建立项目登记或
 * 用户标准目录身份并复核实时 Hash，因此确认弹窗不是覆盖并发修改的授权。
 */
data class SkillScopedRemovalPlan(
    val scope: SkillRemovalScope,
    val skillName: String,
    val targetPath: Path,
    val rootPath: Path,
    val expectedDirectoryHash: String,
    val projectId: String? = null,
    val projectName: String? = null,
)

/**
 * 待用户确认的一组 Skill 物理副本移除计划。
 *
 * 批量计划只是把多个已经逐项复核过的 [SkillScopedRemovalPlan] 绑定到同一个确认弹窗；执行时仍逐项
 * 调用 [execute]，从而为每个目录保留独立审计、备份、Hash 复核和失败边界。
 */
data class SkillScopedRemovalBatchPlan(
    val plans: List<SkillScopedRemovalPlan>,
) {
    init {
        require(plans.isNotEmpty()) { "批量移除至少需要一个 Skill 来源。" }
        require(plans.map { it.targetPath.toAbsolutePath().normalize() }.distinct().size == plans.size) {
            "批量移除中存在重复 Skill 目录。"
        }
    }

    /** 批量中是否包含项目级副本，用于删除成功后精确刷新项目扫描缓存。 */
    val projectIds: Set<String> = plans.mapNotNull(SkillScopedRemovalPlan::projectId).toSet()

    /** 批量中是否包含用户级副本，用于删除成功后刷新当前用户环境快照。 */
    val containsUserScope: Boolean = plans.any { it.scope == SkillRemovalScope.USER }
}

/**
 * 在中部“全部副本”列表中安全移除项目级或用户级 Skill 目录。
 *
 * 项目计划必须同时命中登记项目、当前扫描缓存与实时目录 Hash；用户计划必须重新扫描标准用户 Skill
 * 根并命中同一路径/Hash。真实写盘委托 [SkillSafeRemovalWriter]，它负责备份、严格原子移动、读回
 * 校验和可证明的失败恢复。审计先于写盘创建，且不会保存 Skill 正文或修改中央制品。
 */
class SkillScopedRemovalService(
    private val projectRepository: ProjectRepository,
    private val artifactRepository: CentralArtifactRepository,
    private val userEnvironmentService: UserEnvironmentDiscoveryService,
    private val writer: SkillSafeRemovalWriter = SkillSafeRemovalWriter(),
    private val auditRepository: SkillRemovalAuditRepository = SkillRemovalAuditRepository.NONE,
    private val fileHasher: FileHasher = FileHasher(),
    private val now: () -> Instant = Instant::now,
) {
    /**
     * 从当前 UI 强类型来源生成短生命周期计划。
     *
     * @param source 中部列表被右击的项目级或用户级来源；中央来源不允许进入本服务。
     * @throws IllegalStateException 来源已从缓存/标准目录消失或 Hash 已变化时抛出。
     */
    fun planRemoval(source: SkillVariantSource): SkillScopedRemovalPlan = when (source) {
        is SkillVariantSource.Project -> planProjectRemoval(source.occurrence)
        is SkillVariantSource.User -> {
            val expectedHash = source.artifact.contentFingerprint
                ?: error("用户级 Skill 缺少安全 Hash，请重新扫描后重试。")
            val snapshot = userEnvironmentService.scan()
            val current = snapshot.artifacts.firstOrNull { artifact ->
                artifact.type == ArtifactType.SKILL &&
                    artifact.path.toAbsolutePath().normalize() == source.artifact.path.toAbsolutePath().normalize()
            } ?: error("用户级 Skill 已不存在或不再位于标准目录，请刷新后重试。")
            check(current.contentFingerprint == expectedHash) { "用户级 Skill 内容已变化，请刷新后重试。" }
            SkillScopedRemovalPlan(
                scope = SkillRemovalScope.USER,
                skillName = current.name,
                targetPath = current.path.toAbsolutePath().normalize(),
                rootPath = snapshot.userHome.toAbsolutePath().normalize(),
                expectedDirectoryHash = expectedHash,
            )
        }
        is SkillVariantSource.Central -> error("中央 Skill 必须从右侧中央制品库移除。")
    }

    /**
     * 为右键批量移除生成短生命周期计划。
     *
     * @param sources UI 根据“被右击行 + 当前勾选项”整理出的项目级或用户级来源，顺序即确认弹窗顺序。
     * @return 每个来源都已通过 [planRemoval] 复核的批量计划。
     * @throws IllegalArgumentException 来源为空或包含重复路径时抛出。
     * @throws IllegalStateException 任一来源已漂移、消失或属于中央来源时抛出；此时不会创建审计或写盘。
     */
    fun planRemovals(sources: List<SkillVariantSource>): SkillScopedRemovalBatchPlan {
        require(sources.isNotEmpty()) { "请选择至少一个要移除的 Skill 副本。" }
        return SkillScopedRemovalBatchPlan(sources.map(::planRemoval))
    }

    /** 项目级计划重新读取登记根与扫描缓存，禁止用页面旧对象删除任意项目内目录。 */
    private fun planProjectRemoval(occurrence: SkillOccurrence): SkillScopedRemovalPlan {
        val project = projectRepository.findProject(occurrence.projectId)
            ?: error("项目已不在登记列表中，请刷新后重试。")
        val root = project.rootPath.toAbsolutePath().normalize()
        val target = occurrence.path.toAbsolutePath().normalize()
        require(target.startsWith(root) && target != root) { "项目 Skill 路径越过登记项目边界：$target" }
        val cached = artifactRepository.listSkillOccurrences().firstOrNull { current ->
            current.projectId == occurrence.projectId &&
                current.tool == occurrence.tool &&
                current.path.toAbsolutePath().normalize() == target
        } ?: error("项目 Skill 已不在扫描缓存中，请刷新后重试。")
        check(cached.checksum == occurrence.checksum) { "项目 Skill 扫描缓存已变化，请刷新后重试。" }
        require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
            "项目 Skill 目录已不存在或形态已变化：$target"
        }
        check(fileHasher.hash(target) == occurrence.checksum) { "项目 Skill 内容已变化，请刷新后重试。" }
        return SkillScopedRemovalPlan(
            scope = SkillRemovalScope.PROJECT,
            skillName = occurrence.name,
            targetPath = target,
            rootPath = root,
            expectedDirectoryHash = occurrence.checksum,
            projectId = project.id,
            projectName = project.name,
        )
    }

    /**
     * 执行用户已确认的移除计划。
     *
     * 审计创建失败时不会触碰目录；writer 失败会尽力恢复目标并落 FAILED。成功后若终态审计写入失败，
     * 不会把已经完成的文件结果误称为删除失败，而是保留 STARTED 供操作日志提示人工核对。
     */
    fun execute(plan: SkillScopedRemovalPlan): SkillDirectoryRemovalResult {
        revalidatePlanIdentity(plan)
        val auditId = UUID.randomUUID().toString()
        auditRepository.create(
            SkillRemovalAuditRecord(
                id = auditId,
                scope = plan.scope,
                skillName = plan.skillName,
                targetPath = plan.targetPath,
                projectId = plan.projectId,
                projectName = plan.projectName,
                expectedDirectoryHash = plan.expectedDirectoryHash,
                status = SkillRemovalAuditStatus.STARTED,
                createdAt = now(),
                completedAt = null,
                backupPath = null,
                errorMessage = null,
            ),
        )
        val result = try {
            writer.remove(
                SkillDirectoryRemovalRequest(
                    rootPath = plan.rootPath,
                    targetPath = plan.targetPath,
                    skillName = plan.skillName,
                    expectedDirectoryHash = plan.expectedDirectoryHash,
                    auditId = auditId,
                    scopeDisplayName = plan.projectName ?: USER_ENVIRONMENT_BACKUP_SEGMENT,
                ),
            )
        } catch (error: Exception) {
            val backupPath = (error as? SkillDirectoryRemovalFailedException)?.backupPath
            runCatching { auditRepository.markFailed(auditId, safeAuditError(error), now(), backupPath) }
                .exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
        try {
            auditRepository.markSucceeded(auditId, result.backupPath, now())
        } catch (auditError: Exception) {
            throw IllegalStateException("Skill 已移除，但操作日志未能完成：${safeAuditError(auditError)}", auditError)
        }
        return result
    }

    /** 执行前重新确认根身份未漂移；Hash 的最终复核由 writer 紧邻原子移动执行。 */
    private fun revalidatePlanIdentity(plan: SkillScopedRemovalPlan) {
        when (plan.scope) {
            SkillRemovalScope.PROJECT -> {
                val project = projectRepository.findProject(requireNotNull(plan.projectId))
                    ?: error("项目已不在登记列表中，请刷新后重试。")
                check(project.rootPath.toAbsolutePath().normalize() == plan.rootPath) { "项目根在确认后已变化。" }
            }
            SkillRemovalScope.USER -> {
                val snapshot = userEnvironmentService.scan()
                check(snapshot.userHome.toAbsolutePath().normalize() == plan.rootPath) { "用户主目录在确认后已变化。" }
                check(snapshot.artifacts.any { artifact ->
                    artifact.type == ArtifactType.SKILL &&
                        artifact.path.toAbsolutePath().normalize() == plan.targetPath &&
                        artifact.contentFingerprint == plan.expectedDirectoryHash
                }) { "用户级 Skill 在确认后已变化，请刷新后重试。" }
            }
        }
    }

    /** 普通日志错误只保留单行有界摘要，不序列化异常或 Skill 正文。 */
    private fun safeAuditError(error: Exception): String = (error.message ?: error::class.simpleName ?: "未知错误")
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .take(MAX_AUDIT_ERROR_LENGTH)

    companion object {
        /** 桌面应用默认实例复用同一数据库，并把用户目录扫描和写入安全协议保持在应用层。 */
        fun createDefault(userEnvironmentService: UserEnvironmentDiscoveryService): SkillScopedRemovalService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return SkillScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                artifactRepository = SqliteCentralArtifactRepository(database),
                userEnvironmentService = userEnvironmentService,
                auditRepository = SqliteSkillRemovalAuditRepository(database),
            )
        }

        /** 日志错误摘要上限，避免第三方文件系统消息无界写入 SQLite。 */
        private const val MAX_AUDIT_ERROR_LENGTH = 500
        /** 用户级备份目录使用的稳定可读片段，不伪造项目名称。 */
        private const val USER_ENVIRONMENT_BACKUP_SEGMENT = "current-user-environment"
    }
}
