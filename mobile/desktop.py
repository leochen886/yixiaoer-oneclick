"""Local-only pairing window. The network service binds exclusively to Tailscale."""
import ctypes
import logging
import os
import queue
import sys
import threading
import time
import tkinter as tk
from tkinter import messagebox
from pathlib import Path

import qrcode
from PIL import ImageTk
from brand import APK_NAME, APP_NAME
from receiver import HOME, PORT, Inbox, Maitian, Server, tailscale_ip, installer

WINDOW_TITLE = f"{APP_NAME}  ·  电脑接收端"


class Window:
    def __init__(self, root):
        self.ui = root
        self.store = Inbox(HOME, Maitian())
        self.server = None
        self.download = None
        self.updates = queue.Queue()
        self.show_code = not self.paired()
        root.title(WINDOW_TITLE)
        root.configure(bg="#11151b", padx=32, pady=24)
        root.resizable(False, False)
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.label(WINDOW_TITLE, 17, "#ffffff", True)
        self.state = self.label("正在连接 Tailscale…", 11, "#85e3c3")
        self.qr = self.label("", 11, "#ffffff")
        self.help = self.label("", 10, "#ced6df")
        self.jobs = self.label("", 10, "#ffffff")
        actions = tk.Frame(root, bg="#11151b")
        actions.pack(fill="x", pady=(15, 0))
        for caption, action in [("安装手机端", self.install), ("刷新配对码", self.rotate), ("原片与日志", lambda: os.startfile(HOME)),
                                ("登录时启动", self.startup), ("最小化", root.iconify)]:
            tk.Button(actions, text=caption, command=action, bg="#263541", fg="#ffffff",
                      font=("Microsoft YaHei UI", 10), relief="flat", padx=10, pady=7).pack(side="left", padx=3)
        threading.Thread(target=self.store.work, daemon=True).start()
        threading.Thread(target=self.watch, daemon=True).start()
        self.tick()

    def label(self, text, size, color, bold=False):
        widget = tk.Label(self.ui, text=text, bg="#11151b", fg=color, wraplength=520,
                          font=("Microsoft YaHei UI", size, "bold" if bold else "normal"))
        widget.pack(pady=5)
        return widget

    def paired(self):
        return bool(self.store.one("SELECT id FROM phone"))

    def watch(self):
        while not self.store.stop.is_set():
            try:
                self.updates.put(tailscale_ip())
            except Exception:
                self.updates.put(None)
            self.store.stop.wait(8)

    def startup(self):
        startup = Path(os.environ["APPDATA"]) / "Microsoft/Windows/Start Menu/Programs/Startup"
        cmd = startup / "YaojinCamera.cmd"
        if cmd.exists():
            if messagebox.askyesno("登录时启动", f"取消登录 Windows 时启动{APP_NAME}？"):
                cmd.unlink()
            return
        python = Path(sys.executable).with_name("pythonw.exe")
        cmd.write_text(f'@echo off\nchcp 65001 >nul\nstart "" "{python}" -X utf8 "{Path(__file__).resolve()}" --minimized\n',
                       encoding="utf-8")
        messagebox.showinfo("已设置", "下次登录 Windows 后会自动启动接收端。")

    def install(self):
        if not self.server:
            messagebox.showinfo("等待联网", "请先在电脑上登录 Tailscale。")
            return
        if not Path(__file__).with_name(APK_NAME).is_file():
            messagebox.showerror("找不到安装包", "请先运行 mobile/build.py 生成安装包。")
            return
        if self.download:
            self.download.lift()
            return
        ip = self.server.server_address[0]
        try:
            share = installer(ip)
        except OSError:
            messagebox.showerror("暂时不能扫码下载", f"请将 mobile 文件夹里的{APK_NAME} 直接复制到手机。")
            return
        dialog = self.download = tk.Toplevel(self.ui)
        dialog.title(f"安装{APP_NAME}")
        dialog.configure(bg="#11151b", padx=28, pady=28)
        url = f"http://{ip}:{PORT + 1}{share.url_path}"
        qr = qrcode.QRCode(box_size=6, border=4)
        qr.add_data(url)
        dialog.photo = ImageTk.PhotoImage(qr.make_image().convert("RGB"))
        tk.Label(dialog, image=dialog.photo, bd=0).pack()
        tk.Label(dialog, text=f"用手机浏览器扫码下载，10 分钟有效。\n请先连接 Tailscale。更新后保留原配对，首次安装请用{APP_NAME}扫码配对。",
                 fg="white", bg="#11151b", font=("Microsoft YaHei UI", 11)).pack(pady=12)
        def close():
            share.shutdown()
            share.server_close()
            dialog.destroy()
            self.download = None
            if not self.paired() and self.server:
                self.rotate()
        tk.Button(dialog, text="已安装，返回配对", command=close).pack()
        dialog.protocol("WM_DELETE_WINDOW", close)
        dialog.after(600000, close)

    def rotate(self):
        if not self.server:
            messagebox.showinfo("等待联网", "请先在电脑上登录 Tailscale，连接后会自动刷新。")
            return
        self.show_code = True
        ip = self.server.server_address[0]
        value = f"YJ1|{ip}|{self.server.pin}|{self.store.rotate_ticket()}"
        qr = qrcode.QRCode(box_size=5, border=4)
        qr.add_data(value)
        self.image = ImageTk.PhotoImage(qr.make_image().convert("RGB"))
        self.qr.config(image=self.image, text="")
        self.help.config(text=f"首次使用先点下方「安装手机端」。\n用{APP_NAME}的「连接电脑」扫上方配对码，10 分钟内有效。\n只给自己的手机扫码，配对成功后原设备将失效。")

    def connect(self, ip):
        if self.server and ip == self.server.server_address[0]:
            return
        if self.server:
            self.server.shutdown()
            self.server.server_close()
            self.server = None
        if not ip:
            self.state.config(text="等待 Tailscale 连接")
            self.qr.config(image="", text="")
            self.help.config(text="请在手机和电脑上用同一个账号登录 Tailscale。\n电脑上线后这里会自动显示配对状态。")
            return
        try:
            self.server = Server((ip, PORT), self.store)
        except OSError:
            self.state.config(text="接收端口暂不可用，正在重试")
            return
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.state.config(text="已连接 Tailscale   ·   " + ip)
        if self.show_code:
            self.rotate()

    def tick(self):
        while not self.updates.empty():
            self.connect(self.updates.get())
        if self.server:
            if self.store.ticket and time.time() >= self.store.expires:
                self.qr.config(image="", text="配对码已过期")
                self.help.config(text="需要配对时，请点击「刷新配对码」。")
            if self.paired() and not self.store.ticket:
                self.show_code = False
                self.qr.config(image="", text="手机已配对")
                self.help.config(text="可最小化窗口。在手机上点「发送」会自动剪辑并公开发布。")
        with self.store.lock:
            recent = self.store.db.execute("SELECT * FROM jobs ORDER BY updated DESC LIMIT 4").fetchall()
        self.jobs.config(text="\n".join(time.strftime("%m/%d %H:%M", time.localtime(j["updated"])) +
                                       "    " + (j["message"] or "正在接收原片") for j in recent))
        self.ui.after(1000, self.tick)

    def close(self):
        if self.store.one("SELECT 1 FROM jobs WHERE state='publishing'"):
            self.ui.iconify()
            return
        if messagebox.askyesno("退出接收端", "退出后无法接收新视频。现在退出吗？\n日常使用建议最小化。"):
            self.store.stop.set()
            self.ui.destroy()


if __name__ == "__main__":
    ctypes.windll.user32.SetProcessDPIAware()
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateMutexW.restype = ctypes.c_void_p
    mutex = kernel.CreateMutexW(None, False, "Local\\YaojinCameraInbox")
    if ctypes.get_last_error() == 183:
        # The existing receiver may still be open under its pre-rename title.
        hwnd = (ctypes.windll.user32.FindWindowW(None, WINDOW_TITLE) or
                ctypes.windll.user32.FindWindowW(None, "咬金拍  ·  电脑接收端"))
        if hwnd:
            ctypes.windll.user32.ShowWindow(hwnd, 9)
            ctypes.windll.user32.SetForegroundWindow(hwnd)
        sys.exit()
    HOME.mkdir(parents=True, exist_ok=True)
    logging.basicConfig(filename=HOME / "receiver.log", encoding="utf-8", level=logging.INFO)
    root = tk.Tk()
    Window(root)
    if "--minimized" in sys.argv:
        root.iconify()
    root.mainloop()
