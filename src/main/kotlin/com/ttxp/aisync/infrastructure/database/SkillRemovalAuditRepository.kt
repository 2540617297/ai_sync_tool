package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SkillRemovalAuditRecord
import java.nio.file.Path
import java.time.Instant

/**
 * Skill 物理副本移除的持久化审计边界。
 *
 * 仓储只写 SQLite，不访问目标或备份目录；应用服务负责确保 STARTED 先于文件操作落库，并在安全
 * writer 返回后提交终态。默认空实现仅用于不关心审计的隔离单元测试，生产必须注入 SQLite 实现。
 */
interface SkillRemovalAuditRepository {
    /** 新建一条 STARTED 记录；ID 重复或状态非法时失败，不覆盖既有历史。 */
    fun create(record: SkillRemovalAuditRecord)

    /** 把 STARTED 记录更新为成功，并保存已经过 writer 校验的目录备份路径。 */
    fun markSucceeded(id: String, backupPath: Path, completedAt: Instant)

    /** 把 STARTED 记录更新为失败；错误必须是应用层生成的无换行有界摘要。 */
    fun markFailed(id: String, errorMessage: String, completedAt: Instant, backupPath: Path? = null)

    /** 按创建时间倒序返回最近记录；limit 必须大于零。 */
    fun listRecent(limit: Int = 100): List<SkillRemovalAuditRecord>

    /** 按稳定审计 ID 查询；不存在时返回 null。 */
    fun findById(id: String): SkillRemovalAuditRecord?

    companion object {
        /** 供纯应用层测试显式使用的无副作用实现；桌面应用不得使用。 */
        val NONE: SkillRemovalAuditRepository = object : SkillRemovalAuditRepository {
            override fun create(record: SkillRemovalAuditRecord) = Unit
            override fun markSucceeded(id: String, backupPath: Path, completedAt: Instant) = Unit
            override fun markFailed(id: String, errorMessage: String, completedAt: Instant, backupPath: Path?) = Unit
            override fun listRecent(limit: Int): List<SkillRemovalAuditRecord> = emptyList()
            override fun findById(id: String): SkillRemovalAuditRecord? = null
        }
    }
}
