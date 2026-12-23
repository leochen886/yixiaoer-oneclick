"""Opt-in LAN path to an already running receiver. Never opens the inbox or starts a publisher."""
import ipaddress
import json
import re
import select
import socket
import socketserver
import subprocess
import sys
import threading
from contextlib import closing
from brand import APP_NAME
from receiver import CREATE, PORT, TAILSCALE, tailscale_ip

DIRECT = PORT + 2
PRIVATE = tuple(map(ipaddress.ip_network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))


def local_interfaces():
    # Ignore disconnected adapters, virtual machines, VPNs and link-local addresses.
    cmd = ("Get-NetAdapter -Physical | Where-Object Status -eq 'Up' | "
           "ForEach-Object { Get-NetIPAddress -InterfaceIndex $_.ifIndex -AddressFamily IPv4 "
           "-AddressState Preferred } | Select-Object IPAddress,PrefixLength | ConvertTo-Json -Compress")
    proc = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", cmd],
                          capture_output=True, timeout=20, creationflags=CREATE)
    result = json.loads(proc.stdout or b"[]")
    choices = []
    for item in result if isinstance(result, list) else [result]:
        interface = ipaddress.ip_interface(f'{item["IPAddress"]}/{item["PrefixLength"]}')
        if interface.network.prefixlen <= 30 and any(interface.network.subnet_of(net) for net in PRIVATE):
            choices.append(interface)
    return choices


class Discovery(socketserver.BaseRequestHandler):
    def handle(self):
        packet, sock = self.request
        if re.fullmatch(rb"YJQ1 [0-9a-f]{32}", packet):
            # Only echo a fresh challenge. No credentials, filenames or device identifiers.
            sock.sendto(b"YJA1 " + packet[5:], self.client_address)


class Forward(socketserver.BaseRequestHandler):
    def handle(self):
        if not self.server.slots.acquire(blocking=False):
            return
        try:
            # Transparent transport: the phone still authenticates the PC's original TLS certificate.
            with closing(socket.create_connection(self.server.upstream, timeout=4)) as pc:
                self.request.settimeout(45)
                pc.settimeout(45)
                while not self.server.stopped.is_set():
                    ready, _, _ = select.select([self.request, pc], [], [], 50)
                    if not ready:
                        return
                    for src in ready:
                        buf = src.recv(65536)
                        if not buf:
                            return
                        dest = pc if src is self.request else self.request
                        dest.sendall(buf)
        except OSError:
            pass
        finally:
            self.server.slots.release()


class Scope:
    daemon_threads = True

    def verify_request(self, request, addr):
        return ipaddress.ip_address(addr[0]) in self.network and not self.stopped.is_set()


class LocalTCP(Scope, socketserver.ThreadingTCPServer):
    pass


class LocalUDP(Scope, socketserver.UDPServer):
    pass


class Direct:
    def __init__(self, interface, upstream):
        if not any(interface.network.subnet_of(net) for net in PRIVATE):
            raise ValueError("请选择可信的家庭局域网")
        if ipaddress.ip_address(upstream) not in TAILSCALE:
            raise ValueError("请启动电脑接收端和 Tailscale")
        with closing(socket.create_connection((upstream, PORT), timeout=3)):
            pass
        self.start(interface, (upstream, PORT), DIRECT)

    def start(self, interface, upstream, port):
        self.stopped = threading.Event()
        self.tcp = LocalTCP((str(interface.ip), port), Forward)
        self.tcp.upstream = upstream
        self.tcp.slots = threading.BoundedSemaphore(6)
        try:
            # Windows delivers directed broadcast packets on a wildcard UDP listener.
            bind = str(interface.ip) if interface.ip.is_loopback else ""
            self.udp = LocalUDP((bind, self.tcp.server_address[1]), Discovery)
        except OSError:
            self.tcp.server_close()
            raise
        for server in (self.tcp, self.udp):
            server.network, server.stopped = interface.network, self.stopped
            threading.Thread(target=server.serve_forever, args=(.15,), daemon=True).start()

    def close(self):
        self.stopped.set()
        for server in (self.udp, self.tcp):
            server.shutdown()
            server.server_close()


def main(setup=False):
    import tkinter as tk
    from tkinter import ttk, messagebox
    from receiver import installer
    import qrcode
    from PIL import ImageTk

    root = tk.Tk()
    root.title(f"{APP_NAME}  ·  同网直传")
    root.resizable(False, False)
    root.configure(bg="#11151b", padx=24, pady=20)
    direct = share = None
    try:
        networks = local_interfaces()
    except (OSError, subprocess.SubprocessError, ValueError):
        networks = []
    if not networks:
        root.withdraw()
        messagebox.showinfo("未找到局域网", "请将电脑接入家里的路由器后，再打开同网直传。")
        root.destroy()
        return

    def label(text, size=11, color="#d5dde5"):
        item = tk.Label(root, text=text, bg="#11151b", fg=color, font=("Microsoft YaHei UI", size),
                        wraplength=470, justify="left")
        item.pack(anchor="w", pady=6)
        return item

    label("同网直传", 17, "#ffffff")
    label("手机连同一路由器的 Wi-Fi，电脑可以插网线。\n保持原来的接收端和电脑 Tailscale 开着。")
    select_ip = ttk.Combobox(root, state="readonly", width=32, values=[str(n.ip) for n in networks])
    select_ip.current(0)
    select_ip.pack(anchor="w", pady=6)
    status = label("仅在信任的网络中开启。关闭这个窗口即可停止直传。", color="#ffda80")
    buttons = tk.Frame(root, bg="#11151b")
    buttons.pack(anchor="w", pady=6)
    qr = label("")

    def stop_install():
        nonlocal share
        if share:
            share.shutdown()
            share.server_close()
            share = None
        qr.config(image="", text="")
        install.config(state="normal")
        if not direct:
            select_ip.config(state="readonly")

    def show_install():
        nonlocal share
        if share:
            return
        try:
            address = select_ip.get()
            share = installer(address)
            select_ip.config(state="disabled")
            code = qrcode.QRCode(box_size=5, border=4)
            code.add_data(f"http://{address}:{PORT+1}{share.url_path}")
            qr.photo = ImageTk.PhotoImage(code.make_image().convert("RGB"))
            qr.config(image=qr.photo, compound="top", text="手机浏览器扫码下载，10 分钟有效。\n按系统提示覆盖更新，不要卸载。")
            install.config(state="disabled")
            root.after(600000, stop_install)
        except OSError:
            messagebox.showerror("暂时不能下载", "请检查安装端口或通过 USB 复制安装包。")

    def enable():
        nonlocal direct
        try:
            addr = tailscale_ip()
            if not addr:
                raise ValueError()
            direct = Direct(networks[select_ip.current()], addr)
        except (OSError, ValueError, subprocess.SubprocessError):
            status.config(text="请检查电脑 Tailscale、接收端和直传端口，再重试。")
            return
        select_ip.config(state="disabled")
        begin.config(state="disabled")
        status.config(text=f"已开启  ·  {select_ip.get()}\n手机点「发送记录 → 检查连接」。如未自动发现，请在手机设置里填上方地址。", fg="#85e3c3")

    def close():
        stop_install()
        if direct:
            direct.close()
        root.destroy()
    begin = ttk.Button(buttons, text="开启同网直传", command=enable)
    begin.pack(side="left", padx=(0, 12))
    install = ttk.Button(buttons, text="扫码安装手机端", command=show_install)
    install.pack(side="left")
    label("首次使用可能需要允许 Windows 访问当前网络。仅在自己信任的网络中允许。", 10)
    root.protocol("WM_DELETE_WINDOW", close)
    if setup:
        root.after(150, enable)
        root.after(300, show_install)
    root.mainloop()


if __name__ == "__main__":
    main(setup="--setup" in sys.argv)
