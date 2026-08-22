package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.CodexRuleDirectoryPolicy
import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
import java.nio.file.Path

/**
 * 应用本地数据的统一路径入口（基础设施层）。
 *
 * ## 为什么需要这个类？
 * 数据库文件、中央制品快照、回收站等都要落在某个固定目录。如果各处散落写
 * `Path.of(System.getProperty("user.home"), ".ai-sync-tool", ...)`，一旦目录名调整就会漏改。
 * 把路径集中到这里，调用方只问“数据库在哪 / 数据根在哪”，不自己拼接字符串。
 *
 * ## 存放位置约定（与 README 一致）
 * - 数据根：默认 `~/.ai-sync-tool`，可由应用设置切换到其它磁盘
 * - SQLite：`~/.ai-sync-tool/sync.db`
 * - 同步备份：`~/.ai-sync-tool/backups/<job-id>/...`
 * - 中央 Skill 工作目录：默认位于数据根的 `registry/local/skills`，允许单独自定义
 *
 * ## 重要约束
 * - 默认路径落在**当前系统用户主目录**；自定义路径也不得使用进程工作目录的相对表达。
 * - 启动时通过 [initialize] 固定一次路径快照；设置页保存的新目录必须重启后生效，防止已创建的
 *   SQLite 仓储与后续调用突然指向两套数据根。
 * - 本对象只**计算** [Path]，不创建目录、不打开文件；真正 `Files.createDirectories` /
 *   建库由 [com.ttxp.aisync.infrastructure.database.SqliteDatabase] 等使用方在需要时完成。
 *
 * Kotlin 的 `object` 表示单例：全进程共用同一份路径规则，无需 `new`。
 */
object AppPaths {
    @Volatile
    private var startupSettings: ApplicationSettings = ApplicationSettings()

    /**
     * 固定本次进程使用的目录设置。
     *
     * 该方法必须在任何数据库或中央制品服务创建之前调用。生产入口每个进程只调用一次；测试可以在
     * 隔离用例结束时恢复默认快照，但不得与并行创建仓储的测试交叉执行。纯路径规则测试应优先调用
     * [resolveDataDirectory] 和 [resolveSkillWorkingDirectory]，避免修改进程状态。
     *
     * @param settings 启动设置仓储读取的完整设置；路径和各工具 Skill 目标根在本进程固定不变。
     */
    @Synchronized
    fun initialize(settings: ApplicationSettings) {
        startupSettings = settings.copy(
            dataDirectory = settings.dataDirectory?.toAbsolutePath()?.normalize(),
            skillWorkingDirectory = settings.skillWorkingDirectory?.toAbsolutePath()?.normalize(),
            cursorUserRulePluginName = CursorUserRulePluginNamePolicy.normalize(settings.cursorUserRulePluginName),
        )
    }

    /**
     * 返回应用数据根目录：`~/.ai-sync-tool`。
     *
     * `System.getProperty("user.home")` 由 JVM 提供，对应当前操作系统登录用户的主目录：
     * - Windows：通常 `C:\Users\<用户名>`
     * - macOS/Linux：通常 `/Users/<用户名>` 或 `/home/<用户名>`
     * 因此不同电脑、不同 Windows 用户之间的数据天然隔离。
     *
     * @return 尚未保证已存在于磁盘上的绝对路径；调用方应在写入前自行创建。
     */
    fun dataDirectory(): Path = resolveDataDirectory(startupSettings)

    /**
     * 根据指定设置计算数据根，供启动逻辑和隔离测试复用。
     *
     * @param settings 待解析设置；自定义目录为空时回退用户主目录。
     * @param userHome 默认目录所基于的用户主目录；生产调用使用 JVM `user.home`。
     * @return 规范化绝对数据根；方法不创建目录。
     */
    fun resolveDataDirectory(
        settings: ApplicationSettings,
        userHome: Path = Path.of(System.getProperty("user.home")),
    ): Path = (settings.dataDirectory ?: userHome.resolve(".ai-sync-tool")).toAbsolutePath().normalize()

    /**
     * 返回 SQLite 数据库文件路径：`~/.ai-sync-tool/sync.db`。
     *
     * `resolve` 表示在父目录下追加相对片段，跨平台自动使用正确分隔符（Windows `\` / Unix `/`）。
     * 首次启动时由数据库层执行 Flyway 风格迁移脚本（`resources/db/migration/V*.sql`）创建表结构。
     *
     * @return 数据库文件路径；文件可能尚不存在，由 [com.ttxp.aisync.infrastructure.database.SqliteDatabase] 懒创建。
     */
    fun databasePath(): Path = dataDirectory().resolve("sync.db")

    /**
     * 返回中央制品不可变 Revision 的统一历史根目录。
     *
     * Skill、MCP、Rule 会在该目录下继续按类型和稳定 storage key 分层；设置页只展示这一层用于
     * 排障，不枚举制品名称或 Revision 内容，避免一次页面渲染触发大目录扫描。
     *
     * @return 尚未保证存在的 `<data-root>/registry/.history` 绝对路径。
     */
    fun registryHistoryDirectory(): Path = resolveRegistryHistoryDirectory(startupSettings)

    /**
     * 返回中央制品删除补偿使用的回收区根目录。
     *
     * 中央清理流程可能先把快照移入该目录再提交 SQLite；设置页只展示根路径帮助定位残留或恢复证据，
     * 不枚举、恢复或删除其中内容。
     *
     * @return 尚未保证存在的 `<data-root>/registry/.trash` 绝对路径。
     */
    fun registryTrashDirectory(): Path = dataDirectory().resolve("registry").resolve(".trash")

    /**
     * 根据指定设置计算 Revision 历史根，供只读设置展示和隔离路径测试复用。
     *
     * @param settings 待解析的数据根设置。
     * @param userHome 默认数据根所基于的用户主目录；生产调用使用 JVM `user.home`。
     * @return 规范化绝对的 `<data-root>/registry/.history` 路径；方法不创建目录。
     */
    fun resolveRegistryHistoryDirectory(
        settings: ApplicationSettings,
        userHome: Path = Path.of(System.getProperty("user.home")),
    ): Path = resolveDataDirectory(settings, userHome).resolve("registry").resolve(".history")

    /**
     * 返回持久化同步备份的根目录：`~/.ai-sync-tool/backups`。
     *
     * 该目录不位于任何被同步项目内，因而不会被项目 Hash 或扫描规则误识别。执行器会按作业 ID、
     * 项目 ID 和订阅 ID 继续分层；本方法只计算根路径，不创建目录。
     *
     * @return 尚未保证存在的备份根目录，调用方必须在写入前创建。
     */
    fun backupsDirectory(): Path = dataDirectory().resolve("backups")

    /**
     * 返回 MCP 预览测试的一次性工作区父目录。
     *
     * 该目录刻意位于应用数据根而不是操作系统临时目录。Codex CLI 会拒绝在 Windows `%TEMP%`
     * 下的 `CODEX_HOME` 创建 PATH 辅助程序；预览器又必须使用独立 `CODEX_HOME`，不能读取或改写
     * 用户真实的 `~/.codex`。因此每次测试在此父目录下创建随机子目录，结束后只删除该子目录。
     *
     * @return 尚未保证存在的 `<data-root>/runtime/mcp-cli-preview` 绝对路径；调用方负责安全创建和清理。
     */
    fun mcpPreviewWorkspaceDirectory(): Path = resolveMcpPreviewWorkspaceDirectory(startupSettings)

    /**
     * 返回本机 MCP 预览测试安全摘要文件。
     *
     * 测试摘要属于当前电脑的运行证据，不是中央制品正文，也不能参与 Revision Hash。因此文件放在
     * 数据根的 `state` 子目录，而不是 `registry`、项目目录或 SQLite 中。调用方只允许保存测试时间、
     * 稳定状态、脱敏说明和 tools/list 的有界工具名，禁止写入认证值、配置正文或 CLI 诊断原文。
     *
     * @return 尚未保证父目录存在的 `<data-root>/state/mcp-test-results.json` 绝对路径。
     */
    fun mcpTestResultsFile(): Path =
        dataDirectory().resolve("state").resolve("mcp-test-results.json").toAbsolutePath().normalize()

    /**
     * 返回用户级 Rule 所有权与激活状态证据的统一目录。
     *
     * 这些文件不参与宿主加载，不应散落在 `~/.codex` 或 Cursor 插件目录中；统一放入应用数据根后，
     * 用户清理整套 AI Sync Tool 数据时可以一并移除。它们仍是覆盖判断所需的安全状态，不属于可在
     * 同步过程中随意丢弃的临时缓存。
     *
     * @return 尚未保证存在的 `<data-root>/state/user-rules` 绝对路径。
     */
    fun userRuleStateDirectory(): Path =
        resolveUserRuleStateDirectory(dataDirectory())

    /**
     * 根据明确应用数据根计算用户级 Rule 状态目录，供隔离测试和应用服务构造时复用。
     *
     * @param dataRoot 已解析的应用数据根；方法只计算路径，不创建目录。
     * @return 规范化的 `<data-root>/state/user-rules` 绝对路径。
     */
    fun resolveUserRuleStateDirectory(dataRoot: Path): Path =
        dataRoot.toAbsolutePath().normalize().resolve("state").resolve("user-rules")

    /**
     * 返回项目级 Rule 所有权清单的统一状态根。
     *
     * 每个已登记项目会继续按稳定项目 ID 建立子目录，项目源码树中不再生成 `.ai-sync-tool`。该目录
     * 保存同步安全证据而非 Rule 正文，删除后不会删除项目 Rule，但后续覆盖或移除会因证据缺失重新
     * 进入保守规划。
     */
    fun projectRuleStateDirectory(): Path =
        resolveProjectRuleStateDirectory(dataDirectory())

    /**
     * 根据明确应用数据根计算项目级 Rule 状态目录。
     *
     * @param dataRoot 已解析的应用数据根；方法只计算路径，不创建目录。
     * @return 规范化的 `<data-root>/state/project-rules` 绝对路径。
     */
    fun resolveProjectRuleStateDirectory(dataRoot: Path): Path =
        dataRoot.toAbsolutePath().normalize().resolve("state").resolve("project-rules")

    /**
     * 根据设置计算 MCP 预览工作区父目录，供生产入口和纯路径测试复用。
     *
     * @param settings 当前启动设置；通常沿用其中的数据根。
     * @param userHome 当前用户主目录；当自定义数据根位于系统临时目录时作为安全回退。
     * @param systemTemp JVM 识别的系统临时目录；用于阻止隔离 `CODEX_HOME` 落入 Codex 拒绝的位置。
     * @return 不位于 [systemTemp] 内的应用私有预览父目录。
     *
     * 若用户主动把整个应用数据根设置在 `%TEMP%` 下，持久数据仍遵循该设置，但预览运行区会单独
     * 回退到默认用户数据根。该例外只影响可随时重建的一次性文件，不改变数据库、Revision 或备份
     * 的存放位置。
     */
    fun resolveMcpPreviewWorkspaceDirectory(
        settings: ApplicationSettings,
        userHome: Path = Path.of(System.getProperty("user.home")),
        systemTemp: Path = Path.of(System.getProperty("java.io.tmpdir")),
    ): Path {
        val normalizedTemp = systemTemp.toAbsolutePath().normalize()
        val configuredDataDirectory = resolveDataDirectory(settings, userHome)
        val runtimeDataDirectory = if (configuredDataDirectory.startsWith(normalizedTemp)) {
            userHome.resolve(".ai-sync-tool").toAbsolutePath().normalize()
        } else {
            configuredDataDirectory
        }
        require(!runtimeDataDirectory.startsWith(normalizedTemp)) {
            "MCP 预览工作区不能位于系统临时目录"
        }
        return runtimeDataDirectory.resolve("runtime").resolve("mcp-cli-preview").toAbsolutePath().normalize()
    }

    /**
     * 返回用户直接复制和编辑 Skill 的中央平铺目录。
     *
     * 自定义值与应用数据根相互独立；用户可以只把经常人工维护的 Skill 放到空间更充足的位置，
     * 而 SQLite、历史 Revision 和备份继续留在数据根。
     */
    fun skillWorkingDirectory(): Path = resolveSkillWorkingDirectory(startupSettings)

    /**
     * 返回本进程统一使用的 Codex 项目 Skill 目标根选项。
     *
     * 设置保存后不会热切换该值；调用方必须重启，确保订阅规划、执行前重规划和恢复诊断不会在同一
     * 进程中分别使用两套路径策略。
     */
    fun codexSkillDirectory(): CodexSkillDirectory = startupSettings.codexSkillDirectory

    /**
     * 返回本进程统一使用的 Cursor 项目 Skill 目标根选项。
     *
     * 与 Codex 目标根相同，该值只在启动时固定。保存新设置后必须重启，保证订阅创建、执行前
     * 重规划和恢复诊断不会在同一进程混用 `.cursor/skills` 与 `.agents/skills`。
     */
    fun cursorSkillDirectory(): CursorSkillDirectory = startupSettings.cursorSkillDirectory

    /**
     * 返回本进程用于新建 Codex Guidance 目标的项目相对目录。
     *
     * 该值与 Skill 目标策略一样在启动时固定；设置保存后必须重启，防止预览、订阅创建和执行前
     * 重规划在同一进程内生成不同路径。既有订阅仍以数据库中的稳定目标路径为准。
     */
    fun codexRuleDirectory(): String = CodexRuleDirectoryPolicy.normalize(startupSettings.codexRuleDirectory)

    /**
     * 返回本进程用于 Cursor 用户级 Rule 的本地插件名称。
     *
     * 设置只在启动时固定；保存新名称后必须重启，保证用户环境发现、计划、执行前重规划和 writer
     * 校验始终指向同一个插件根。父目录仍由协议固定为 `~/.cursor/plugins/local`。
     */
    fun cursorUserRulePluginName(): String =
        CursorUserRulePluginNamePolicy.normalize(startupSettings.cursorUserRulePluginName)

    /**
     * 根据设置计算中央 Skill 工作目录。
     *
     * @param settings 待解析设置。
     * @param userHome 仅在数据根也使用默认值时参与计算。
     * @return 规范化绝对路径；方法不创建或移动目录。
     */
    fun resolveSkillWorkingDirectory(
        settings: ApplicationSettings,
        userHome: Path = Path.of(System.getProperty("user.home")),
    ): Path = (
        settings.skillWorkingDirectory
            ?: resolveDataDirectory(settings, userHome).resolve("registry").resolve("local").resolve("skills")
        ).toAbsolutePath().normalize()
}
