package com.zhaojq.widget;

import com.sun.jna.*;
import com.sun.jna.platform.win32.*;

import com.sun.jna.ptr.IntByReference;

import javafx.application.Platform;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.util.Objects;
import java.nio.file.Files;
import java.nio.file.Path;

/** 将 JavaFX 窗口标为 Windows 工具窗口，系统托盘事件从 AWT 线程转交 FX 线程。 */
final class DesktopShell {
    private TrayIcon icon;
    private static final String RUN = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String APPROVAL = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run";
    private static final String STARTUP_NAME = "DeviceWidget";

    // jpackage 提供实际启动器路径。IDE 中直接运行 Java 时不能把 java.exe 注册为自启程序。
    private static String startupCommand() {
        String launcher = System.getProperty("jpackage.app-path");
        if (launcher == null || !Files.isRegularFile(Path.of(launcher))
                || !Path.of(launcher).getFileName().toString().equalsIgnoreCase("DeviceWidget.exe")) {
            throw new IllegalStateException("请通过 DeviceWidget.exe 启动组件后设置开机自启");
        }
        return "\"" + launcher + "\"";
    }

    private static boolean registered() {
        String command = startupCommand();
        if (!Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN, STARTUP_NAME)) return false;
        String saved = Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, RUN, STARTUP_NAME);
        return command.equalsIgnoreCase(saved) || command.equalsIgnoreCase("\"" + saved + "\"");
    }

    private static boolean disabledByWindows() {
        if (!Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, APPROVAL, STARTUP_NAME)) return false;
        byte[] state = Advapi32Util.registryGetBinaryValue(WinReg.HKEY_CURRENT_USER, APPROVAL, STARTUP_NAME);
        return state.length > 0 && (state[0] == 3 || state[0] == 7);
    }

    static boolean startupEnabled() {
        return registered() && !disabledByWindows();
    }

    static void setStartup(boolean enabled) {
        if (enabled) {
            if (disabledByWindows()) {
                throw new IllegalStateException("请在 Windows 设置 → 应用 → 启动中启用 DeviceWidget");
            }
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN, STARTUP_NAME, startupCommand());
        } else if (registered()) {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN, STARTUP_NAME);
        }
        if (startupEnabled() != enabled) throw new IllegalStateException("Windows 自启设置回读与预期不一致");
    }

    static boolean light(String theme) {
        if (!"自动".equals(theme)) return "浅色".equals(theme);
        try {
            return Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER,
                    "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "AppsUseLightTheme") != 0;
        } catch (Win32Exception error) {
            System.err.println("系统主题读取失败 " + error.getMessage());
            return false;
        }
    }

    private static final WinDef.DWORD PREVIOUS = new WinDef.DWORD(3);
    private WinDef.HWND desktop;
    private final java.util.Map<Stage, WinDef.HWND> handles = new java.util.HashMap<>();

    // 保持 JavaFX 顶层窗口和屏幕坐标，避免跨进程挂载让混合 DPI、透明背景和输入失效。
    void onDesktop(Stage main, Stage audio) {
        if (!main.isShowing()) return;
        User32 user = User32.INSTANCE;
        if (desktop == null || !user.IsWindow(desktop) || !user.IsWindowVisible(desktop)) {
            desktop = null;
            user.EnumWindows((w, data) -> {
                if (user.IsWindowVisible(w) && user.FindWindowEx(w, null, "SHELLDLL_DefView", null) != null) {
                    char[] name = new char[64];
                    user.GetClassName(w, name, name.length);
                    String type = Native.toString(name);
                    if (type.equals("Progman") || type.equals("WorkerW")) {
                        desktop = w;
                        return false;
                    }
                }
                return true;
            }, null);
        }
        if (desktop == null) return;
        WinDef.HWND primary = handles.get(main);
        if (primary == null || !user.IsWindow(primary)) return;
        WinDef.HWND other = audio != null && audio.isShowing() ? handles.get(audio) : null;
        WinDef.HWND above = previousVisible(desktop);
        if (primary.equals(above) && (other == null || other.equals(previousVisible(primary)))) return;
        // 跳过隐藏的系统辅助窗口和同组窗口，按主窗、音量窗的顺序定位。
        while (above != null && (above.equals(primary) || above.equals(other))) above = previousVisible(above);
        if (above == null) return;
        user.SetWindowPos(primary, above, 0, 0, 0, 0, 0x213);
        if (other != null) user.SetWindowPos(other, above, 0, 0, 0, 0, 0x213);
    }

    private static WinDef.HWND previousVisible(WinDef.HWND window) {
        User32 user = User32.INSTANCE;
        WinDef.HWND next = user.GetWindow(window, PREVIOUS);
        while (next != null && !user.IsWindowVisible(next)) next = user.GetWindow(next, PREVIOUS);
        return next;
    }

    void style(Stage stage) {
        User32 user = User32.INSTANCE;
        // 只匹配本进程的窗口，避免误操作同名的其他应用。
        user.EnumWindows((window, unused) -> {
            IntByReference pid = new IntByReference();
            user.GetWindowThreadProcessId(window, pid);
            if (pid.getValue() != Kernel32.INSTANCE.GetCurrentProcessId()) return true;
            char[] title = new char[128];
            user.GetWindowText(window, title, title.length);
            if (!stage.getTitle().equals(Native.toString(title))) return true;
            handles.put(stage, window);
            int old = user.GetWindowLong(window, -20);
            int tools = (old & ~0x40000) | 0x80;
            if (old != tools) {
                user.ShowWindow(window, 0);
                user.SetWindowLong(window, -20, tools);
                user.SetWindowPos(window, null, 0, 0, 0, 0, 0x37);
                user.ShowWindow(window, 8);
            }
            // 仅修改任务栏样式。矩形原生模糊层会盖住 JavaFX 圆角以外的透明像素。
            return false;
        }, null);
    }

    boolean install(Runnable toggle, Runnable sound, Runnable home) {
        if (!SystemTray.isSupported()) return false;
        try {
            PopupMenu menu = new PopupMenu();
            add(menu, "显示 / 隐藏组件", toggle);
            add(menu, "音量控制", sound);
            add(menu, "移回主屏幕", home);
            menu.addSeparator();
            add(menu, "退出", Platform::exit);
            var image = ImageIO.read(Objects.requireNonNull(getClass().getResource("/icon32.png")));
            icon = new TrayIcon(image, "DeviceWidget · 外设与音量", menu);
            icon.setImageAutoSize(true);
            icon.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1 && e.getClickCount() == 1) Platform.runLater(toggle);
                }
            });
            SystemTray.getSystemTray().add(icon);
            return true;
        } catch (IOException | AWTException | RuntimeException error) {
            System.err.println("系统托盘不可用 " + error);
            return false;
        }
    }

    private void add(PopupMenu menu, String label, Runnable action) {
        MenuItem item = new MenuItem(label);
        item.addActionListener(e -> Platform.runLater(action));
        menu.add(item);
    }

    void close() {
        if (icon != null) SystemTray.getSystemTray().remove(icon);
    }
}



