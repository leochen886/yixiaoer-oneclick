"""Single-owner camera inbox. Only the Windows UI starts the live publisher."""
import hashlib
import hmac
import ipaddress
import json
import logging
import os
import re
import secrets
import shutil
import sqlite3
import ssl
import subprocess
import threading
import time
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import quote

from brand import APK_NAME

ROOT = Path(__file__).resolve().parents[1]
HOME = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "YaojinCamera"
PORT = 47621
FULL = "portrait-1080x1920-full-v1"
MAX_CHUNK = 4 * 1024 * 1024
MAX_VIDEO = 8 * 1024**3
CREATE = getattr(subprocess, "CREATE_NO_WINDOW", 0)
TAILSCALE = ipaddress.ip_network("100.64.0.0/10")


def tailscale_ip():
    exe = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Tailscale/tailscale.exe"
    result = subprocess.run([str(exe), "status", "--json"], capture_output=True, timeout=8,
                            creationflags=CREATE)
    if not result.stdout:
        return None
    data = json.loads(result.stdout)
    if data.get("BackendState") == "Running":
        return next((ip for ip in data.get("TailscaleIPs", []) if ipaddress.ip_address(ip) in TAILSCALE), None)


def certificate(home):
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization as ser
    from cryptography.hazmat.primitives.asymmetric import ec
    path = home / "receiver.pem"
    if not path.exists():
        now = datetime.now(timezone.utc)
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Yaojin Camera")])
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(now - timedelta(days=1)).not_valid_after(now + timedelta(days=3650))
                .sign(key, hashes.SHA256()))
        with path.open("xb") as out:
            out.write(cert.public_bytes(ser.Encoding.PEM))
            out.write(key.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.PKCS8, ser.NoEncryption()))
    cert = x509.load_pem_x509_certificate(path.read_bytes())
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(path)
    return ctx, cert.fingerprint(hashes.SHA256()).hex()


class Failure(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def validate_video(path):
    with path.open("rb") as file:
        if file.read(12)[4:8] != b"ftyp":
            raise ValueError("请发送手机录制的 MP4")
    proc = subprocess.run(["ffprobe", "-v", "error", "-protocol_whitelist", "file",
                           "-f", "mov", "-show_streams", "-show_format", "-of", "json", str(path)],
                          timeout=60, capture_output=True, creationflags=CREATE, check=True)
    data = json.loads(proc.stdout)
    streams = data["streams"]
    video = next((s for s in streams if s.get("codec_name") == "h264"), None)
    if not video or not any(s.get("codec_name") == "aac" for s in streams):
        raise ValueError("原片缺少 H.264 画面或 AAC 声音")
    if not 0 < float(data["format"]["duration"]) < 24 * 3600:
        raise ValueError("原片时长无效")
    angle = next((item["rotation"] for item in video.get("side_data_list", []) if "rotation" in item),
                 video.get("tags", {}).get("rotate", 0))
    w, h = video["width"], video["height"]
    if int(angle) % 180 == 90:
        w, h = h, w
    return FULL if h > w else "desktop"


class Maitian:
    def __init__(self):
        self.root = ROOT / "自媒体工作台"

    def env(self, layout):
        return dict(os.environ, KOUBO_FROM_SHORTCUT="1", YAOJIN_LAYOUT=layout, PYTHONUTF8="1")

    def inspect(self, path, layout):
        cmd = ["node", "scripts/koubo-publish.mjs", "inspect", str(path)]
        result = subprocess.run(cmd, cwd=self.root, env=self.env(layout), capture_output=True,
                                timeout=180, creationflags=CREATE, check=True)
        return json.loads(result.stdout)

    def publish(self, path, layout) -> str | None:
        """Return a safe diagnostic on failure. Only inspect() establishes publication."""
        cmd = ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
               str(ROOT / "scripts/oneclick-maitian.ps1"), str(path)]
        with (path.parent / "maitian.log").open("a+b") as log:
            start = log.seek(0, os.SEEK_END)
            code = subprocess.run(cmd, stdin=subprocess.DEVNULL, stdout=log, stderr=log,
                                  cwd=ROOT, env=self.env(layout), creationflags=CREATE).returncode
            if not code:
                return None
            # Older attempts share this log. Never forward raw output or request IDs.
            log.seek(max(start, log.seek(0, os.SEEK_END) - 16384))
            if re.search(rb"(?im)^[ \t]*API Error: 402 Insufficient Balance\b", log.read()):
                return "DeepSeek 余额不足"
            return "电脑发布助手中断"


def progress_message(info):
    """Read milestones only. Never rerun the editor, inspect a video or claim publication."""
    if not info or not info.get("work") or not info.get("project"):
        return None
    project = Path(info["project"])
    cuts = Path(info["work"]) / "初剪"
    try:
        for filename, message in (
            ("发布记录.json", "正在核对各平台回执"),
            ("publish.json", "发布素材已就绪，等待麦田和平台确认"),
            ("原片校验.json", "成片已生成，正在准备平台文案"),
        ):
            if (project / filename).is_file():
                return message
        if next(cuts.glob("*/剪辑记录.json"), None):
            return "初剪完成，正在准备成片和封面"
        if next(cuts.glob("*/render.mp4"), None):
            return "字幕已生成，正在导出视频"
        if next(cuts.glob("*/audio.wav"), None):
            return "已提取声音，正在处理字幕和剪辑"
    except OSError:
        pass
    return None


class Inbox:
    def __init__(self, home, adapter):
        self.home, self.adapter = home, adapter
        home.mkdir(parents=True, exist_ok=True)
        self.lock = threading.RLock()
        self.stop = threading.Event()
        self.in_flight = {}
        self.ticket, self.expires = None, 0
        self.db = sqlite3.connect(home / "inbox.sqlite", isolation_level=None, check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS phone(id INTEGER PRIMARY KEY, digest TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS jobs(
                sha TEXT PRIMARY KEY, total INTEGER NOT NULL, state TEXT NOT NULL,
                message TEXT DEFAULT '', results TEXT DEFAULT '[]', layout TEXT DEFAULT '',
                updated REAL NOT NULL, next_check REAL DEFAULT 0);
            UPDATE jobs SET state='checking', message='正在核对上次发布结果',next_check=0
                WHERE state='publishing';
        """)
        # A crash between writing the final bytes and updating SQLite must not
        # leave a complete file waiting forever, even if the phone is now off.
        for row in self.db.execute("SELECT sha FROM jobs WHERE state='uploading'").fetchall():
            self.status(row["sha"])

    def one(self, sql, params=()):
        with self.lock:
            return self.db.execute(sql, params).fetchone()

    def rotate_ticket(self):
        with self.lock:
            self.ticket = secrets.token_urlsafe(24)
            self.expires = time.time() + 600
            return self.ticket

    def pair(self, ticket):
        with self.lock:
            if not self.ticket or time.time() >= self.expires or not hmac.compare_digest(ticket, self.ticket):
                raise Failure(403, "配对码已失效，请在电脑上刷新")
            token = secrets.token_urlsafe(32)
            self.db.execute("INSERT OR REPLACE INTO phone VALUES(1,?)", (hashlib.sha256(token.encode()).hexdigest(),))
            self.ticket = None
            return {"token": token}

    def authorized(self, token):
        stored = self.one("SELECT digest FROM phone")
        return bool(stored and hmac.compare_digest(stored[0], hashlib.sha256(token.encode()).hexdigest()))

    def folder(self, sha):
        return self.home / "clips" / sha

    def status(self, sha):
        with self.lock:
            row = self.one("SELECT * FROM jobs WHERE sha=?", (sha,))
            if not row:
                return {"state": "new", "offset": 0}
            part = self.folder(sha) / "upload.part"
            offset = row["total"]
            if row["state"] == "uploading":
                offset = part.stat().st_size if part.exists() else 0
                if offset > row["total"]:
                    part.replace(part.with_name("invalid.part"))
                    self.change(sha, "uploading", "分片长度异常，等待重新上传")
                    return self.status(sha)
                if offset == row["total"]:
                    self.change(sha, "queued", "电脑已收齐，等待校验")
                    return self.status(sha)
            message = row["message"]
            if row["state"] == "publishing":
                message = progress_message(self.in_flight.get(sha)) or message
            minutes = int((time.time() - row["updated"]) // 60)
            if row["state"] == "publishing" and minutes >= 1:
                message += f"（已用 {minutes} 分钟）"
                if minutes >= 20:
                    message += "，请查看电脑接收端，勿重复发送"
            return dict(state=row["state"], offset=offset, message=message,
                        results=json.loads(row["results"]))

    def change(self, sha, state, message, *, results=None, layout=None, delay=0):
        with self.lock:
            self.db.execute("""UPDATE jobs SET state=?,message=?,results=COALESCE(?,results),
                layout=COALESCE(?,layout),updated=?,next_check=? WHERE sha=?""",
                            (state, message, json.dumps(results) if results is not None else None,
                             layout, time.time(), time.time() + delay, sha))

    def receive(self, sha, total, offset, data):
        if (not re.fullmatch("[0-9a-f]{64}", sha) or not 0 < len(data) <= MAX_CHUNK
                or not 0 <= offset < offset + len(data) <= total <= MAX_VIDEO):
            raise Failure(400, "分片大小或文件编号无效")
        with self.lock:
            row = self.one("SELECT * FROM jobs WHERE sha=?", (sha,))
            if row and row["total"] != total:
                raise Failure(409, "原片大小不一致，请核对原片")
            if row and row["state"] != "uploading":
                return self.status(sha)
            folder = self.folder(sha)
            part = folder / "upload.part"
            current = part.stat().st_size if part.exists() else 0
            if offset != current:
                return self.status(sha)
            if shutil.disk_usage(self.home).free < total - offset + 512 * 1024**2:
                raise Failure(507, "电脑磁盘空间不足")
            folder.mkdir(parents=True, exist_ok=True)
            if not row:
                self.db.execute("INSERT INTO jobs(sha,total,state,updated) VALUES(?,?,'uploading',?)",
                                (sha, total, time.time()))
            with part.open("ab") as out:
                out.write(data)
                out.flush()
                os.fsync(out.fileno())
            if current + len(data) == total:
                self.change(sha, "queued", "电脑已收齐，等待校验")
            else:
                self.change(sha, "uploading", f"正在接收原片  {(current + len(data)) * 100 // total}%")
            return self.status(sha)

    def report(self, sha, info, *, interrupted=False, failure=None):
        results = [{key: r.get(key, "") for key in ("platform", "name", "state", "label", "url")}
                   for r in info["results"] if r["enabled"]]
        if not results:
            self.change(sha, "blocked", "麦田没有开启发布平台", results=[])
        elif all(r["state"] == "new" for r in results):
            reason = failure or "请检查电脑发布助手"
            self.change(sha, "partial" if interrupted else "blocked",
                        f"电脑已收片，麦田尚未登记。{reason}，无需重传", results=results)
        elif all(r["state"] == "published" for r in results):
            self.change(sha, "done", "已发布到全部开启的平台", results=results)
        elif any(r["state"] in ("pending", "confirming", "verifying", "scheduled", "filled", "awaiting_user",
                                "running", "uploading") for r in results):
            self.change(sha, "checking", "等待平台确认，请留意麦田通知", results=results, delay=180)
        else:
            message = "上次任务中断，请在麦田核对" if interrupted or failure else "未全部发布，请查看麦田"
            self.change(sha, "partial", message, results=results)

    def step(self):
        row = self.one("""SELECT * FROM jobs WHERE state IN ('queued','checking') AND next_check<=?
                        ORDER BY updated LIMIT 1""", (time.time(),))
        if not row:
            return False
        sha = row["sha"]
        folder = self.folder(sha)
        source, part = folder / "raw.mp4", folder / "upload.part"
        try:
            if row["state"] == "checking":
                self.report(sha, self.adapter.inspect(source, row["layout"]), interrupted=True)
                return True
            path = part if part.exists() else source
            with path.open("rb") as f:
                actual = hashlib.file_digest(f, "sha256").hexdigest()
            if actual != sha:
                part.unlink(missing_ok=True)
                self.change(sha, "uploading", "校验失败，等待重新上传")
                return True
            layout = validate_video(path)
            if path == part:
                part.replace(source)
            try:
                before = self.adapter.inspect(source, layout)
            except (OSError, subprocess.SubprocessError, ValueError):
                # No dispatch has happened. Retry only this read-only preflight.
                logging.exception("Preflight %s", sha[:10])
                self.change(sha, "queued", "原片已保存，暂时无法检查麦田，3 分钟后重试",
                            layout=layout, delay=180)
                return True
            if not before["enabledPlatforms"] or any(r["enabled"] and r["state"] not in ("new", "planned")
                                                    for r in before["results"]):
                self.report(sha, before)
                return True
            self.change(sha, "publishing", "电脑正在剪辑和发布", layout=layout)
            with self.lock:
                self.in_flight[sha] = before
            try:
                failure = self.adapter.publish(source, layout)
            finally:
                with self.lock:
                    self.in_flight.pop(sha, None)
            self.report(sha, self.adapter.inspect(source, layout), failure=failure)
        except Exception:
            logging.exception("Job %s", sha[:10])
            if self.status(sha)["state"] in ("publishing", "checking"):
                self.change(sha, "checking", "正在核对麦田结果，避免重复发布", delay=180)
            else:
                self.change(sha, "error", "电脑未能校验原片，请查看接收端日志")
        return True

    def work(self):
        while not self.stop.is_set():
            try:
                if self.step():
                    continue
                self.stop.wait(1)
            except (OSError, sqlite3.Error):
                logging.exception("Inbox temporarily unavailable")
                self.stop.wait(10)


class Server(ThreadingHTTPServer):
    def __init__(self, addr, inbox):
        self.inbox = inbox
        self.ctx, self.pin = certificate(inbox.home)
        super().__init__(addr, Handler)

    def get_request(self):
        sock, addr = super().get_request()
        sock.settimeout(40)
        return self.ctx.wrap_socket(sock, server_side=True, do_handshake_on_connect=False), addr


class Installer(BaseHTTPRequestHandler):
    """Temporary single-file download inside the private network, no inbox access."""
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.connection.settimeout(20)
        if time.time() > self.server.until or self.path != self.server.url_path:
            self.send_error(404)
            return
        data = self.server.apk.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Disposition",
                         f"""attachment; filename="LaigeMedia.apk"; filename*=UTF-8''{quote(self.server.apk.name)}""")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)


def installer(ip):
    server = ThreadingHTTPServer((ip, PORT + 1), Installer)
    server.url_path = "/" + secrets.token_urlsafe(24) + "/YaojinCamera.apk"
    server.apk = ROOT / "mobile" / APK_NAME
    server.until = time.time() + 600
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def handle_one_request(self):
        try:
            super().handle_one_request()
        except (OSError, ssl.SSLError):
            self.close_connection = True

    def route(self):
        store = self.server.inbox
        auth = self.headers.get("Authorization", "")
        if not auth.startswith("Bearer ") or not re.fullmatch(r"[a-zA-Z0-9_-]{28,60}", auth[7:]):
            raise Failure(401, "请先配对")
        if self.path == "/v1/pair" and self.command == "POST":
            return store.pair(auth[7:])
        if not store.authorized(auth[7:]):
            raise Failure(401, "请重新配对")
        if self.path == "/v1/ping" and self.command == "GET":
            return {"online": True}
        match = re.fullmatch(r"/v1/jobs/([a-f0-9]{64})", self.path)
        if not match:
            raise Failure(404, "找不到任务")
        if self.command == "GET":
            return store.status(match[1])
        if self.command != "PUT":
            raise Failure(405, "无效请求")
        try:
            length, total, offset = [int(self.headers.get(k, "")) for k in
                                     ("Content-Length", "X-Total", "X-Offset")]
        except ValueError:
            raise Failure(400, "缺少分片信息")
        if not 0 < length <= MAX_CHUNK:
            raise Failure(413, "分片过大")
        try:
            buf = self.rfile.read(length)
        except TimeoutError:
            raise Failure(408, "网络中断，等待续传")
        if len(buf) != length:
            raise Failure(400, "分片不完整")
        return store.receive(match[1], total, offset, buf)

    def do_GET(self):
        try:
            response, code = self.route(), 200
        except Failure as exc:
            response, code = {"error": str(exc)}, exc.code
        except Exception:
            logging.exception("Request failed")
            response, code = {"error": "电脑接收失败"}, 500
        body = json.dumps(response, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_PUT = do_GET
