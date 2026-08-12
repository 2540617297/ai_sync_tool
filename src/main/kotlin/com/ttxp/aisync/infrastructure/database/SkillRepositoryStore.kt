package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SkillRepository

/**
 * Skill 仓库配置的持久化边界。
 *
 * 仓储只保存公开 GitHub 坐标和启用状态，不访问网络、不下载 ZIP，也不保存认证凭据。网络发现和
 * 中央导入由应用服务编排，以免数据库层越过协议边界写文件。
 */
interface SkillRepositoryStore {
    /** 返回全部仓库，按 owner/name/branch 稳定排序。 */
    fun list(): List<SkillRepository>

    /** 新增或完整更新一条已经完成业务校验的仓库配置。 */
    fun save(repository: SkillRepository): SkillRepository

    /** 删除仓库配置；已下载的中央 Skill 和 Revision 保持不变。 */
    fun delete(repositoryId: String): Boolean
}
