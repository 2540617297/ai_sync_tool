package com.ttxp.aisync.infrastructure

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.DWORDByReference
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser

/**
 * 当前用户环境变量的最小持久化边界。
 *
 * 实现不得把变量值拼入命令行、日志或异常。抽象接口用于测试注入内存实现，避免测试污染开发机环境。
 */
interface UserEnvironmentVariableStore {
    /** 读取当前用户持久环境变量；不存在时返回 null。 */
    fun read(name: String): String?

    /** 创建或覆盖当前用户环境变量；调用方已在交互层取得明确授权。 */
    fun write(name: String, value: String)

    /** 删除当前用户环境变量；只用于导入失败后的补偿恢复。 */
    fun remove(name: String)

    /**
     * 通知 Windows 和长期运行的 Shell 重新读取持久化环境变量。
     *
     * 默认空实现仅供不依赖 Windows 注册表的测试替身使用。生产实现必须在一批 [write] / [remove]
     * 完成后广播一次；调用方据此把“注册表写入”和“后续新进程可见”纳入同一个补偿边界。
     */
    fun publishChanges() = Unit
}

/**
 * 直接通过 Windows HKCU\Environment 管理用户变量，避免 `setx` 或 PowerShell 命令行泄露实际值。
 *
 * 注册表 API 的失败异常只包含键名和系统错误码，不包含写入值。调用方完成一批修改后必须调用
 * [publishChanges]，通过 `WM_SETTINGCHANGE` 让 Explorer 等长期运行进程刷新后续子进程使用的环境块；
 * 当前 Java 进程的 `System.getenv()` 不会被反射修改。
 */
class WindowsUserEnvironmentVariableStore : UserEnvironmentVariableStore {
    override fun read(name: String): String? {
        requireValidName(name)
        return if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, ENVIRONMENT_KEY, name)) {
            Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, ENVIRONMENT_KEY, name)
        } else {
            null
        }
    }

    override fun write(name: String, value: String) {
        requireValidName(name)
        require('\u0000' !in value) { "用户环境变量值不能包含 NUL 字符" }
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, ENVIRONMENT_KEY, name, value)
    }

    override fun remove(name: String) {
        requireValidName(name)
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, ENVIRONMENT_KEY, name)) {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, ENVIRONMENT_KEY, name)
        }
    }

    /**
     * 广播用户环境变化，确保之后从 Explorer、开始菜单或其它监听该消息的宿主启动的工具读取新值。
     *
     * `SendMessageTimeout` 使用 `SMTO_ABORTIFHUNG`，避免某个无响应窗口无限阻塞导入。返回 0 时不能
     * 声称新环境已经对后续进程可见，因此抛出不含任何变量值的异常，由应用服务触发注册表补偿。
     */
    override fun publishChanges() {
        val environmentSection = Memory(((ENVIRONMENT_SECTION.length + 1) * Native.WCHAR_SIZE).toLong())
        environmentSection.setWideString(0L, ENVIRONMENT_SECTION)
        val result = User32.INSTANCE.SendMessageTimeout(
            WinUser.HWND_BROADCAST,
            WM_SETTINGCHANGE,
            WPARAM(0L),
            LPARAM(Pointer.nativeValue(environmentSection)),
            WinUser.SMTO_ABORTIFHUNG,
            BROADCAST_TIMEOUT_MILLIS,
            DWORDByReference(),
        )
        check(result != null && result.toLong() != 0L) {
            "广播 Windows 用户环境变量变更失败，系统错误码 ${Native.getLastError()}"
        }
    }

    /** Windows 变量名不能包含 `=` 或 NUL；dotenv 解析已进一步限制为可移植标识符。 */
    private fun requireValidName(name: String) {
        require(name.isNotBlank() && '=' !in name && '\u0000' !in name) { "用户环境变量名无效" }
    }

    private companion object {
        const val ENVIRONMENT_KEY = "Environment"
        const val ENVIRONMENT_SECTION = "Environment"
        /** Win32 `WM_SETTINGCHANGE`；JNA 5.19 的 WinUser 未公开该消息常量。 */
        const val WM_SETTINGCHANGE = 0x001A
        /** 单个顶层窗口处理广播的最长等待时间；超时窗口会被跳过而不会无限卡住导入。 */
        const val BROADCAST_TIMEOUT_MILLIS = 2_000
    }
}
