package com.ttxp.aisync.infrastructure

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.platform.win32.BaseTSD
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Windows Job Object 的最小受控封装。
 *
 * CLI 根进程加入设置了 `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` 的 Job 后，关闭 Job 句柄会由 Windows
 * 内核终止其中全部后代，能够覆盖 `.cmd` 包装器先退出、Node 子进程脱离普通父子枚举的情况。
 * 创建或分配失败时返回 `null`，调用方必须继续使用 ProcessHandle 回退并验证存活状态。
 */
internal class WindowsJobObject private constructor(
    private val jobHandle: WinNT.HANDLE,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    /** 关闭 Job；重复调用幂等。运行中关闭会终止 Job 内全部进程。 */
    override fun close() {
        if (closed.compareAndSet(false, true)) JOB_API.CloseHandle(jobHandle)
    }

    companion object {
        /** 为刚启动的进程创建并分配 Job；非 Windows 或任何原生调用失败时安全回退为空。 */
        fun attach(processId: Long): WindowsJobObject? {
            if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return null
            return runCatching {
                val job = JOB_API.CreateJobObjectW(null, null) ?: return null
                val information = JobObjectExtendedLimitInformation().apply {
                    basicLimitInformation.limitFlags = WinDef.DWORD(JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE.toLong())
                    write()
                }
                if (!JOB_API.SetInformationJobObject(job, JOB_OBJECT_EXTENDED_LIMIT_INFORMATION, information.pointer, information.size())) {
                    JOB_API.CloseHandle(job)
                    return null
                }
                val process = JOB_API.OpenProcess(PROCESS_ASSIGN_RIGHTS, false, processId.toInt())
                if (process == null) {
                    JOB_API.CloseHandle(job)
                    return null
                }
                try {
                    if (!JOB_API.AssignProcessToJobObject(job, process)) {
                        JOB_API.CloseHandle(job)
                        return null
                    }
                } finally {
                    JOB_API.CloseHandle(process)
                }
                WindowsJobObject(job)
            }.getOrNull()
        }

        private const val JOB_OBJECT_EXTENDED_LIMIT_INFORMATION = 9
        private const val JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000
        private const val PROCESS_TERMINATE = 0x0001
        private const val PROCESS_SET_QUOTA = 0x0100
        private const val PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
        private const val PROCESS_ASSIGN_RIGHTS = PROCESS_TERMINATE or PROCESS_SET_QUOTA or PROCESS_QUERY_LIMITED_INFORMATION
        private val JOB_API: JobKernel32 = Native.load("kernel32", JobKernel32::class.java)
    }
}

/** Kernel32 中 JNA Platform 未声明的 Job Object API；签名直接对应 Win32 原生函数。 */
private interface JobKernel32 : Library {
    fun CreateJobObjectW(jobAttributes: Pointer?, name: WString?): WinNT.HANDLE?
    fun SetInformationJobObject(job: WinNT.HANDLE, informationClass: Int, information: Pointer, length: Int): Boolean
    fun AssignProcessToJobObject(job: WinNT.HANDLE, process: WinNT.HANDLE): Boolean
    fun OpenProcess(desiredAccess: Int, inheritHandle: Boolean, processId: Int): WinNT.HANDLE?
    fun CloseHandle(handle: WinNT.HANDLE): Boolean
}

/** Win32 `JOBOBJECT_BASIC_LIMIT_INFORMATION` 的 JNA 内存布局。 */
@Structure.FieldOrder(
    "perProcessUserTimeLimit",
    "perJobUserTimeLimit",
    "limitFlags",
    "minimumWorkingSetSize",
    "maximumWorkingSetSize",
    "activeProcessLimit",
    "affinity",
    "priorityClass",
    "schedulingClass",
)
private open class JobObjectBasicLimitInformation : Structure() {
    @JvmField var perProcessUserTimeLimit: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var perJobUserTimeLimit: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var limitFlags: WinDef.DWORD = WinDef.DWORD(0)
    @JvmField var minimumWorkingSetSize: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
    @JvmField var maximumWorkingSetSize: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
    @JvmField var activeProcessLimit: WinDef.DWORD = WinDef.DWORD(0)
    @JvmField var affinity: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
    @JvmField var priorityClass: WinDef.DWORD = WinDef.DWORD(0)
    @JvmField var schedulingClass: WinDef.DWORD = WinDef.DWORD(0)
}

/** Win32 `IO_COUNTERS` 的 JNA 内存布局；这里只为扩展限制结构提供正确偏移。 */
@Structure.FieldOrder(
    "readOperationCount",
    "writeOperationCount",
    "otherOperationCount",
    "readTransferCount",
    "writeTransferCount",
    "otherTransferCount",
)
private open class JobIoCounters : Structure() {
    @JvmField var readOperationCount: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var writeOperationCount: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var otherOperationCount: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var readTransferCount: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var writeTransferCount: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
    @JvmField var otherTransferCount: WinNT.LARGE_INTEGER = WinNT.LARGE_INTEGER()
}

/** Win32 `JOBOBJECT_EXTENDED_LIMIT_INFORMATION`；仅设置 basic.limitFlags，其余字段保持 0。 */
@Structure.FieldOrder(
    "basicLimitInformation",
    "ioInfo",
    "processMemoryLimit",
    "jobMemoryLimit",
    "peakProcessMemoryUsed",
    "peakJobMemoryUsed",
)
private class JobObjectExtendedLimitInformation : Structure() {
    @JvmField var basicLimitInformation: JobObjectBasicLimitInformation = JobObjectBasicLimitInformation()
    @JvmField var ioInfo: JobIoCounters = JobIoCounters()
    @JvmField var processMemoryLimit: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
    @JvmField var jobMemoryLimit: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
    @JvmField var peakProcessMemoryUsed: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
    @JvmField var peakJobMemoryUsed: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0)
}
