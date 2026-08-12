package com.ttxp.aisync.ui.components

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WinNT.HRESULT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.Dialog
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * 使用 Windows/macOS 原生窗口选择单个既有目录。
 *
 * Windows 直接调用现代 `IFileOpenDialog + FOS_PICKFOLDERS`，提供 Explorer 面包屑、可编辑地址栏、
 * 搜索和常用位置；macOS 使用 AWT 对系统原生目录面板的桥接。该组件不使用 Swing `JFileChooser`，
 * 也不创建或修改用户选择的目录。
 */
object NativeDirectoryChooser {
    /**
     * 打开系统原生单目录选择窗口。
     *
     * @param title 原生窗口标题，不可为空白。
     * @param initialDirectory 初始目录，可空；不存在或不是目录时由系统恢复最近位置。
     * @return 用户确认的规范化绝对目录，取消时返回 `null`。
     * @throws IllegalStateException 平台不受支持或原生 API 调用失败时抛出。
     * 该方法显示模态窗口并阻塞调用线程；没有文件系统写入副作用。
     */
    fun chooseDirectory(title: String, initialDirectory: Path? = null): Path? {
        require(title.isNotBlank()) { "目录选择器标题不能为空。" }
        val normalizedInitial = initialDirectory
            ?.toAbsolutePath()
            ?.normalize()
            ?.takeIf(Files::isDirectory)
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val selected = when {
            osName.contains("windows") -> chooseWindowsDirectory(title, normalizedInitial, owner)
            osName.contains("mac") -> chooseMacDirectory(title, normalizedInitial, owner)
            else -> error("目录选择仅支持 Windows 和 macOS，当前系统：${System.getProperty("os.name")}")
        } ?: return null
        require(Files.isDirectory(selected)) { "请选择一个既有目录。" }
        return selected
    }

    /** 在独立 STA 线程显示 Windows 原生目录窗口，避免 Compose EDT 的 COM apartment 状态不确定。 */
    private fun chooseWindowsDirectory(title: String, initialDirectory: Path?, owner: Window?): Path? {
        val ownerPointer = owner?.takeIf(Window::isShowing)?.let(Native::getWindowPointer)
        val task = FutureTask { showWindowsDirectoryDialog(title, initialDirectory, ownerPointer) }
        Thread(task, "native-directory-chooser-sta").apply {
            isDaemon = true
            start()
        }
        return try {
            task.get()
        } catch (error: ExecutionException) {
            val cause = error.cause ?: error
            throw IllegalStateException(cause.message ?: "Windows 原生目录选择器调用失败。", cause)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("等待 Windows 原生目录选择器时线程被中断。", error)
        }
    }

    /** 创建现代 Windows 目录窗口并读取用户确认的文件系统路径。 */
    private fun showWindowsDirectoryDialog(title: String, initialDirectory: Path?, ownerPointer: Pointer?): Path? {
        checkHresult(Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, COINIT_APARTMENTTHREADED), "初始化 Windows COM STA")
        var dialog: FileOpenDialogCom? = null
        try {
            val dialogPointer = PointerByReference()
            checkHresult(
                Ole32.INSTANCE.CoCreateInstance(
                    FILE_OPEN_DIALOG_CLSID,
                    Pointer.NULL,
                    CLSCTX_INPROC_SERVER,
                    FILE_OPEN_DIALOG_IID,
                    dialogPointer,
                ),
                "创建 Windows 目录选择器",
            )
            dialog = FileOpenDialogCom(dialogPointer.value)
            val existingOptions = IntByReference()
            checkHresult(dialog.getOptions(existingOptions), "读取 Windows 目录选择器选项")
            checkHresult(
                dialog.setOptions(
                    existingOptions.value or FOS_PICKFOLDERS or FOS_FORCEFILESYSTEM or
                        FOS_PATHMUSTEXIST or FOS_DONTADDTORECENT,
                ),
                "设置 Windows 目录选择器选项",
            )
            checkHresult(dialog.setTitle(title), "设置 Windows 目录选择器标题")
            checkHresult(dialog.setOkButtonLabel("选择文件夹"), "设置 Windows 目录选择器确认按钮")
            initialDirectory?.let { setWindowsInitialDirectory(dialog, it) }

            val showResult = dialog.show(ownerPointer)
            if (showResult.toInt() == HRESULT_CANCELLED) return null
            checkHresult(showResult, "显示 Windows 目录选择器")

            val resultPointer = PointerByReference()
            checkHresult(dialog.getResult(resultPointer), "读取 Windows 目录选择结果")
            val shellItem = ShellItemCom(resultPointer.value)
            try {
                val displayNamePointer = PointerByReference()
                checkHresult(shellItem.getDisplayName(SIGDN_FILESYSPATH, displayNamePointer), "读取 Windows 目录路径")
                val nativePath = displayNamePointer.value ?: error("Windows 目录选择器返回了空路径。")
                return try {
                    Path.of(nativePath.getWideString(0)).toAbsolutePath().normalize()
                } finally {
                    Ole32.INSTANCE.CoTaskMemFree(nativePath)
                }
            } finally {
                shellItem.Release()
            }
        } finally {
            dialog?.Release()
            Ole32.INSTANCE.CoUninitialize()
        }
    }

    /** 把现有目录转换为 `IShellItem`，作为 Explorer 面包屑的初始位置。 */
    private fun setWindowsInitialDirectory(dialog: FileOpenDialogCom, initialDirectory: Path) {
        val shellItemPointer = PointerByReference()
        checkHresult(
            Shell32Native.INSTANCE.SHCreateItemFromParsingName(
                WString(initialDirectory.toString()),
                Pointer.NULL,
                Guid.REFIID(SHELL_ITEM_IID),
                shellItemPointer,
            ),
            "设置 Windows 目录选择器初始位置",
        )
        val shellItem = ShellItemCom(shellItemPointer.value)
        try {
            checkHresult(dialog.setFolder(shellItem.pointer), "切换 Windows 目录选择器初始位置")
        } finally {
            shellItem.Release()
        }
    }

    /** 使用 macOS 原生目录面板，并在结束后恢复 JVM 全局桥接属性。 */
    private fun chooseMacDirectory(title: String, initialDirectory: Path?, owner: Window?): Path? {
        val propertyName = "apple.awt.fileDialogForDirectories"
        val previousValue = System.getProperty(propertyName)
        System.setProperty(propertyName, "true")
        try {
            val dialog = when (owner) {
                is Frame -> FileDialog(owner, title, FileDialog.LOAD)
                is Dialog -> FileDialog(owner, title, FileDialog.LOAD)
                else -> FileDialog(null as Frame?, title, FileDialog.LOAD)
            }
            initialDirectory?.let { dialog.directory = it.toString() }
            dialog.isMultipleMode = false
            dialog.isVisible = true
            val selectedName = dialog.file ?: return null
            val selectedParent = dialog.directory?.let(Path::of)
                ?: error("macOS 目录选择器没有返回父目录。")
            return selectedParent.resolve(selectedName).toAbsolutePath().normalize()
        } finally {
            if (previousValue == null) System.clearProperty(propertyName) else System.setProperty(propertyName, previousValue)
        }
    }

    /** HRESULT 为负数表示 Win32/COM 失败；用户取消由显示调用单独处理。 */
    private fun checkHresult(result: HRESULT, action: String) {
        check(result.toInt() >= 0) {
            "$action 失败，HRESULT=0x${result.toInt().toUInt().toString(16).uppercase(Locale.ROOT)}"
        }
    }

    /** `IFileOpenDialog` 最小 COM 包装；vtable 序号与 Windows SDK 接口声明严格一致。 */
    private class FileOpenDialogCom(pointer: Pointer) : Unknown(pointer) {
        fun show(owner: Pointer?): HRESULT = invokeHresult(3, pointer, owner)
        fun setOptions(options: Int): HRESULT = invokeHresult(9, pointer, options)
        fun getOptions(options: IntByReference): HRESULT = invokeHresult(10, pointer, options)
        fun setFolder(folder: Pointer): HRESULT = invokeHresult(12, pointer, folder)
        fun setTitle(title: String): HRESULT = invokeHresult(17, pointer, WString(title))
        fun setOkButtonLabel(label: String): HRESULT = invokeHresult(18, pointer, WString(label))
        fun getResult(result: PointerByReference): HRESULT = invokeHresult(20, pointer, result)

        private fun invokeHresult(index: Int, vararg arguments: Any?): HRESULT =
            _invokeNativeObject(index, arguments, HRESULT::class.java) as HRESULT
    }

    /** `IShellItem` 最小 COM 包装，只读取用户确认目录的文件系统显示名。 */
    private class ShellItemCom(pointer: Pointer) : Unknown(pointer) {
        fun getDisplayName(nameType: Int, result: PointerByReference): HRESULT =
            _invokeNativeObject(5, arrayOf(pointer, nameType, result), HRESULT::class.java) as HRESULT
    }

    /** JNA Platform 未暴露的 Shell32 工厂，用于把初始目录转换为 `IShellItem`。 */
    private interface Shell32Native : Library {
        fun SHCreateItemFromParsingName(
            path: WString,
            bindContext: Pointer?,
            shellItemIid: Guid.REFIID,
            result: PointerByReference,
        ): HRESULT

        companion object {
            val INSTANCE: Shell32Native = Native.load("shell32", Shell32Native::class.java)
        }
    }

    private const val COINIT_APARTMENTTHREADED = 0x2
    private const val CLSCTX_INPROC_SERVER = 0x1
    private const val FOS_PICKFOLDERS = 0x20
    private const val FOS_FORCEFILESYSTEM = 0x40
    private const val FOS_PATHMUSTEXIST = 0x800
    private const val FOS_DONTADDTORECENT = 0x02000000
    private const val SIGDN_FILESYSPATH = 0x80058000.toInt()
    private const val HRESULT_CANCELLED = 0x800704C7.toInt()
    private val FILE_OPEN_DIALOG_CLSID = Guid.CLSID("{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}")
    private val FILE_OPEN_DIALOG_IID = Guid.IID("{D57C7288-D4AD-4768-BE02-9D969532D960}")
    private val SHELL_ITEM_IID = Guid.IID("{43826D1E-E718-42EE-BC55-A1E261C37BFE}")
}
