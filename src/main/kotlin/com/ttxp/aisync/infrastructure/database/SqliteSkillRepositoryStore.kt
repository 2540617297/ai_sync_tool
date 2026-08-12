package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SkillRepository
import java.time.Instant

/** SQLite 版 Skill 仓库配置仓储；每个方法使用独立短连接并依赖 V1 唯一约束阻止重复仓库。 */
class SqliteSkillRepositoryStore(
    private val database: SqliteDatabase,
) : SkillRepositoryStore {
    /** 查询不返回文件正文或远程缓存，只返回可以安全展示的仓库坐标。 */
    override fun list(): List<SkillRepository> = database.connect().use { connection ->
        connection.prepareStatement(
            """
            SELECT id, owner, name, branch, enabled, created_at, updated_at
            FROM skill_repository
            ORDER BY lower(owner), lower(name), lower(branch)
            """.trimIndent(),
        ).use { statement ->
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            SkillRepository(
                                id = resultSet.getString("id"),
                                owner = resultSet.getString("owner"),
                                name = resultSet.getString("name"),
                                branch = resultSet.getString("branch"),
                                enabled = resultSet.getInt("enabled") != 0,
                                createdAt = Instant.parse(resultSet.getString("created_at")),
                                updatedAt = Instant.parse(resultSet.getString("updated_at")),
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * 使用 ID 冲突更新语义保存配置；owner/name/branch 的业务唯一性仍由数据库唯一约束兜底。
     * 调用方必须先完成 GitHub 坐标校验，本方法不会尝试修正不可信输入。
     */
    override fun save(repository: SkillRepository): SkillRepository = database.connect().use { connection ->
        connection.prepareStatement(
            """
            INSERT INTO skill_repository(id, owner, name, branch, enabled, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                owner = excluded.owner,
                name = excluded.name,
                branch = excluded.branch,
                enabled = excluded.enabled,
                updated_at = excluded.updated_at
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, repository.id)
            statement.setString(2, repository.owner)
            statement.setString(3, repository.name)
            statement.setString(4, repository.branch)
            statement.setInt(5, if (repository.enabled) 1 else 0)
            statement.setString(6, repository.createdAt.toString())
            statement.setString(7, repository.updatedAt.toString())
            statement.executeUpdate()
        }
        repository
    }

    /** 删除仅针对精确 UUID；返回 false 表示配置已被其它窗口删除。 */
    override fun delete(repositoryId: String): Boolean = database.connect().use { connection ->
        connection.prepareStatement("DELETE FROM skill_repository WHERE id = ?").use { statement ->
            statement.setString(1, repositoryId)
            statement.executeUpdate() > 0
        }
    }
}
