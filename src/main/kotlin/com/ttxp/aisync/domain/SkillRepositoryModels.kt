package com.ttxp.aisync.domain

import java.time.Instant

/**
 * 一个由用户显式登记的公开 GitHub Skill 仓库。
 *
 * 仓库是远程发现来源，不是同步目标，也不是中央制品本身。仓库中的 Skill 只有在用户点击下载后，
 * 才会进入 local 中央工作目录和不可变 Revision；删除仓库不会删除已经下载的中央 Skill。
 * 当前版本故意不保存 GitHub Token，只支持无需认证即可读取的公开仓库。
 *
 * @property id 本地 SQLite 中的稳定 UUID。
 * @property owner GitHub 用户或组织名，只允许安全的 ASCII 登录名字符。
 * @property name GitHub 仓库名，不包含 `.git` 后缀、路径或查询参数。
 * @property branch 要读取的分支；允许常见的 `/` 分段，但拒绝路径穿越和 URL 控制字符。
 * @property enabled 是否参与仓库列表和刷新；停用仅保留配置，不触碰中央制品。
 * @property createdAt 首次添加时间。
 * @property updatedAt 最近一次配置变化时间。
 */
data class SkillRepository(
    val id: String,
    val owner: String,
    val name: String,
    val branch: String,
    val enabled: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    /** 面向界面和诊断的稳定坐标，不包含可疑 URL 片段。 */
    val coordinate: String get() = "$owner/$name@$branch"
}

/**
 * 从一次仓库快照中发现的可下载 Skill。
 *
 * @property repositoryId 来源仓库的本地稳定 ID。
 * @property directory 仓库内以 `/` 分隔的 Skill 相对目录；仓库根 Skill 使用空字符串。
 * @property installName 写入中央平铺工作目录的单段目录名。
 * @property displayName `SKILL.md` frontmatter 的名称；缺失时退回 [installName]。
 * @property description `SKILL.md` frontmatter 的安全短描述；缺失时为空。
 * @property contentHash 当前下载快照的完整目录 SHA-256，用于显示已安装/可更新状态，并在安装前复核。
 */
data class DiscoverableRepositorySkill(
    val repositoryId: String,
    val directory: String,
    val installName: String,
    val displayName: String,
    val description: String,
    val contentHash: String,
)

/**
 * 一次公开仓库刷新结果。
 *
 * @property repository 实际刷新的持久化仓库配置。
 * @property resolvedBranch 下载成功的分支；当前实现不会静默切换到其它分支，因此通常等于配置值。
 * @property skills 以仓库相对目录稳定排序的 Skill 列表。
 */
data class SkillRepositorySnapshot(
    val repository: SkillRepository,
    val resolvedBranch: String,
    val skills: List<DiscoverableRepositorySkill>,
)

/** 仓库 Skill 相对当前中央库的只读状态；状态本身不会触发下载或中央写入。 */
enum class RepositorySkillCentralState(val displayName: String) {
    /** 中央库没有同名 Skill。 */
    NOT_DOWNLOADED("未下载"),

    /** 同名中央 ACTIVE Hash 与仓库快照一致。 */
    CURRENT("已在中央"),

    /** 同名中央 Skill 存在，但内容与当前仓库快照不同。 */
    UPDATE_AVAILABLE("可更新"),
}
