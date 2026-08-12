package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ArtifactImportResult
import com.ttxp.aisync.domain.ArtifactOccurrence
import com.ttxp.aisync.domain.ArtifactDeactivationResult
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactRemovalImpact
import com.ttxp.aisync.domain.ArtifactRemovalResult
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.SkillOccurrence
import java.nio.file.Path

/**
 * 中央制品元数据、Revision、激活状态和删除审计的持久化边界。
 *
 * 仓储只操作 SQLite，不移动中央快照文件；文件暂存与数据库事务由 [com.ttxp.aisync.application.CentralArtifactService]
 * 编排，避免基础设施层跨越多个资源边界。
 */
interface CentralArtifactRepository {
    /** 返回扫描缓存中的全部 Skill 副本，用于同名 Hash 归集。 */
    fun listSkillOccurrences(): List<SkillOccurrence>

    /**
     * 返回扫描缓存中指定类型的全部原始副本。
     *
     * @param type Skill/MCP/Rule 类型；查询只读，不访问项目文件。
     */
    fun listArtifactOccurrences(type: ArtifactType): List<ArtifactOccurrence>

    /** 返回指定命名空间的中央制品，包括没有 ACTIVE Revision 的已停用制品。 */
    fun listArtifacts(namespace: ArtifactNamespace): List<CentralArtifact>

    /** 返回制品全部 Revision，按 catalogRevision 降序。 */
    fun listRevisions(artifactId: String): List<ArtifactRevision>

    /**
     * 返回全部 Rule 管理元数据和启用订阅涉及的项目数。
     *
     * 旧 V2 Rule 可能尚无专表记录，因此返回值只包含已经新建、编辑或重新导入过的制品；应用服务负责
     * 从旧快照推导兼容展示信息。查询不读取中央文件。
     */
    fun listRuleMetadata(): List<RuleMetadataRecord>

    /** 导入新 Hash 或重新激活历史 Hash；事务内保证一个制品最多一个 ACTIVE Revision。 */
    fun importAndActivate(command: CentralArtifactImportCommand): ArtifactImportResult

    /** 查询停用或删除前的 Revision 和订阅影响；制品不存在时抛出 [IllegalStateException]。 */
    fun getRemovalImpact(artifactId: String): ArtifactRemovalImpact

    /**
     * 清空 ACTIVE 指针、把当前 Revision 标为 INACTIVE，并停用已有订阅。
     * 重复调用保持幂等，不删除 Revision、同步基线或快照。
     */
    fun deactivateArtifact(artifactId: String): ArtifactDeactivationResult

    /**
     * 事务删除制品元数据并写入独立审计记录。
     *
     * @param artifactId 待删除本地中央制品 ID。
     * @param trashPath 文件层已经移动到的回收路径；原快照缺失时为 `null`。
     * @return 包含级联删除数量和审计时间的结果。
     */
    fun deleteArtifact(artifactId: String, trashPath: Path?): ArtifactRemovalResult
}

/**
 * 中央 Skill 导入并激活命令；所有路径和 Hash 已由应用服务复核，仓储只负责按此命令写数据库。
 *
 * @property namespace 目标命名空间（当前只支持 [ArtifactNamespace.LOCAL]）。
 * @property type 制品类型，当前主要是 [ArtifactType.SKILL]。
 * @property name 展示名称，通常取自项目副本的原始 Skill 名。
 * @property normalizedName 归一化名称（例如统一小写），用于在同命名空间、同类型下判断是否为
 * “同一个”制品，避免因为大小写差异重复创建。
 * @property storageKey 中央库文件系统上使用的目录键，必须满足 `[a-z0-9-]+` 格式（见
 * [com.ttxp.aisync.infrastructure.CentralRegistryStorage] 中的校验）。
 * @property contentHash 本次导入内容的 SHA-256；相同 Hash 会被识别为已有 Revision 并直接复用/重新激活。
 * @property sourceProjectId 从已登记项目导入时的项目主键；手工新建或文件选择器导入时为 null。
 * @property sourcePath 来源项目或用户选择的原始文件路径；纯手工新建时为 null。
 * @property storagePath 内容已被复制到的中央库快照绝对路径（由 [com.ttxp.aisync.infrastructure.CentralRegistryStorage]
 * 计算得出）。
 * @property workingPath Skill 当前平铺中央目录；MCP、Rule 为 null。仓储只保存路径，不读取内容。
 * @property lastRefreshedAt Skill 工作目录 Hash 被调用方确认的时间；只有成功刷新/导入后才写入。
 * @property activationReason 写入激活历史的稳定原因；为空时使用兼容旧行为的默认原因。
 */
data class CentralArtifactImportCommand(
    /** 编辑既有制品时的稳定 ID；null 表示按 namespace/type/normalizedName 新建或匹配。 */
    val artifactId: String? = null,
    val namespace: ArtifactNamespace,
    val type: ArtifactType,
    val name: String,
    val normalizedName: String,
    val storageKey: String,
    val contentHash: String,
    val sourceProjectId: String?,
    val sourcePath: Path?,
    val storagePath: Path,
    val workingPath: Path? = null,
    val lastRefreshedAt: java.time.Instant? = null,
    val activationReason: String? = null,
    /** Rule 专用管理元数据；Skill/MCP 为 null，并与 Revision 激活在同一个 SQLite 事务内保存。 */
    val ruleMetadata: RuleMetadataWrite? = null,
)

/**
 * 随 Rule 导入事务一起写入的可变管理元数据。
 *
 * [kind] 不参与 Revision Hash；[title] 在 Rule 领域中镜像 Rule 名称，本表继续保存它用于无需读取
 * Revision 文件的列表展示与搜索。
 */
data class RuleMetadataWrite(
    val title: String,
    val kind: ManagedRuleKind,
)

/**
 * SQLite 中一条 Rule 管理元数据及部署统计。
 *
 * @property deploymentCount 当前启用订阅覆盖的不同项目数量；订阅不代表文件已经执行写入。
 */
data class RuleMetadataRecord(
    val artifactId: String,
    val title: String,
    val kind: ManagedRuleKind,
    val updatedAt: java.time.Instant,
    val deploymentCount: Int,
)
