import hashlib
import http.client
import json
import os
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
from contextlib import closing
import unittest
from pathlib import Path

from unittest.mock import patch

from receiver import FULL, Failure, Inbox, Maitian, ROOT, Server, validate_video


class Studio:
    def __init__(self):
        self.calls = []
        self.enabled = True
        self.confirmed = True

    def inspect(self, path, layout):
        state = ("published" if self.confirmed else "confirming") if self.calls else "new"
        return {"enabledPlatforms": ["douyin"] if self.enabled else [],
                "results": [{"platform": "douyin", "state": state, "enabled": self.enabled, "name": "抖音"},
                            {"platform": "x", "state": "skipped", "enabled": False}]}

    def publish(self, file, layout):
        self.calls.append((file, layout))


def sample(path):
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i",
                    "color=green:s=180x320:d=1:r=30,drawbox=0:0:180:12:red:t=fill,"
                    "drawbox=0:308:180:12:blue:t=fill", "-f", "lavfi", "-i",
                    "sine=frequency=420:duration=1", "-c:v", "libx264", "-c:a", "aac", str(path)], check=True)
    return path.read_bytes()


class Tests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with tempfile.TemporaryDirectory() as d:
            cls.video = sample(Path(d) / "raw.mp4")
            cls.sha = hashlib.sha256(cls.video).hexdigest()

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.home = Path(self.temp.name)
        self.studio = Studio()
        self.box = Inbox(self.home, self.studio)

    def tearDown(self):
        self.box.db.close()
        self.temp.cleanup()

    def reopen(self):
        self.box.db.close()
        self.box = Inbox(self.home, self.studio)

    def put(self, offset=0, end=None):
        return self.box.receive(self.sha, len(self.video), offset, self.video[offset:end])

    def test_https_pairing_and_upload(self):
        server = Server(("127.0.0.1", 0), self.box)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            def call(method, path, auth, status, data=b""):
                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx.check_hostname = False
                ctx.load_verify_locations(cafile=str(self.home / "receiver.pem"))
                client = http.client.HTTPSConnection(*server.server_address, context=ctx, timeout=10)
                with closing(client):
                    client.connect()
                    self.assertEqual(hashlib.sha256(client.sock.getpeercert(True)).hexdigest(), server.pin)
                    client.request(method, "/v1/"+path, data, {"Authorization": "Bearer "+auth,
                                   "X-Offset": "0", "X-Total": str(len(self.video))})
                    response = client.getresponse()
                    self.assertEqual(response.status, status)
                    return json.loads(response.read())
            ticket = self.box.rotate_ticket()
            call("GET", "ping", ticket, 401)
            token = call("POST", "pair", ticket, 200)["token"]
            call("POST", "pair", ticket, 403)
            call("GET", "ping", token, 200)
            call("PUT", "jobs/../bad", token, 404)
            call("PUT", "jobs/"+self.sha, token, 200, self.video)
            self.assertEqual(self.studio.calls, [])
            self.box.step()
            res = call("GET", "jobs/"+self.sha, token, 200)
            self.assertEqual(res["state"], "done")
            self.assertEqual(len(res["results"]), 1)
            self.assertEqual(self.studio.calls[0][1], FULL)
            call("POST", "pair", self.box.rotate_ticket(), 200)
            call("GET", "ping", token, 401)
        finally:
            server.shutdown()
            server.server_close()

    def test_resume_and_no_duplicate_after_lost_response(self):
        self.assertEqual(self.put(end=555)["offset"], 555)
        self.assertFalse(self.box.step())
        self.reopen()
        self.assertEqual(self.put(end=555)["offset"], 555)
        self.assertEqual(self.put(556)["offset"], 555)
        self.put(555)
        self.box.step()
        self.assertEqual(self.put()["state"], "done")
        self.assertFalse(self.box.step())
        self.assertEqual(len(self.studio.calls), 1)
        self.assertEqual(self.studio.calls[0][0].read_bytes(), self.video)

    def test_last_chunk_survives_crash_before_queue_commit(self):
        self.put(end=100)
        # Power loss after fsync but before the final SQLite update.
        (self.box.folder(self.sha) / "upload.part").write_bytes(self.video)
        self.reopen()
        self.assertEqual(self.box.status(self.sha)["state"], "queued")
        self.assertTrue(self.box.step())
        self.assertEqual(self.box.status(self.sha)["state"], "done")
        self.assertFalse(self.box.step())
        self.assertEqual(len(self.studio.calls), 1)

    def test_corrupt_or_missing_partial_does_not_claim_delivery(self):
        self.put(end=100)
        path = self.box.folder(self.sha) / "upload.part"
        path.unlink()
        self.assertEqual(self.box.status(self.sha)["offset"], 0)
        self.put(end=200)
        path.write_bytes(self.video + b"unexpected")
        self.assertEqual(self.box.status(self.sha)["offset"], 0)
        self.assertFalse(self.box.step())
        self.put()
        self.box.step()
        self.assertEqual(len(self.studio.calls), 1)

    def test_snapshot_has_partial_progress_and_changes_on_next_chunk(self):
        self.put(end=100)
        first = self.box.one("SELECT updated FROM jobs")[0]
        self.assertIn("接收", self.box.status(self.sha)["message"])
        with patch("receiver.time.time", return_value=first+1):
            self.put(100, 200)
        self.assertGreater(self.box.one("SELECT updated FROM jobs")[0], first)
        self.assertEqual(self.box.status(self.sha)["offset"], 200)

    def test_failed_inspect_retries_before_dispatch(self):
        self.put()
        with patch.object(self.studio, "inspect", side_effect=OSError("offline")), self.assertLogs():
            self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "queued")
        self.assertFalse(self.studio.calls)
        self.assertFalse(self.box.step())
        self.box.db.execute("UPDATE jobs SET next_check=0")
        self.reopen()
        self.box.step()
        self.assertEqual(len(self.studio.calls), 1)

    def test_failed_inspect_after_dispatch_only_rechecks(self):
        self.put()
        pre = self.studio.inspect(None, FULL)
        with patch.object(self.studio, "inspect", side_effect=[pre, OSError("offline")]), self.assertLogs():
            self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "checking")
        self.assertFalse(self.box.step())
        self.box.db.execute("UPDATE jobs SET next_check=0")
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "done")
        self.assertEqual(len(self.studio.calls), 1)

    def test_no_targets(self):
        self.studio.enabled = False
        self.put()
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "blocked")
        self.assertFalse(self.studio.calls)

    def run_assistant(self, output, code, states, *, previous=b""):
        """Run the receiver with a local stand-in for the external publisher."""
        self.put()
        log = self.box.folder(self.sha) / "maitian.log"
        log.write_bytes(previous)
        studio = self.box.adapter = Maitian()
        targets = ["bilibili", "xhs", "douyin", "channels"]

        def receipt(states):
            return {"enabledPlatforms": targets, "results": [
                {"platform": platform, "enabled": True, "state": state}
                for platform, state in zip(targets, states, strict=True)
            ] + [{"platform": "youtube", "enabled": False, "state": "skipped"}]}

        # Keep the actual file redirection, return code and inspect/report sequence.
        real_run = subprocess.run

        def local_run(cmd, **options):
            if cmd[0] == "powershell.exe":
                cmd = [sys.executable, "-c", "import sys; sys.stderr.buffer.write("
                       + repr(output) + "); sys.exit(" + str(code) + ")"]
            elif cmd[0] != "ffprobe":
                raise AssertionError("Unexpected external process")
            return real_run(cmd, **options)

        with patch.object(studio, "inspect", side_effect=[receipt(["new"]*4), receipt(states)]), \
                patch("receiver.subprocess.run", side_effect=local_run):
            self.assertTrue(self.box.step())
        return self.box.status(self.sha)

    def test_balance_failure_before_registration_explains_empty_dashboard(self):
        result = self.run_assistant(
            b"API Error: 402 Insufficient Balance (request_id: private)\r\n", 1, ["new"]*4)
        self.assertIn("余额不足", result["message"])
        self.assertIn("未登记", result["message"])
        self.assertNotIn("private", result["message"])
        self.assertEqual(result["state"], "blocked")
        self.assertEqual(result["offset"], len(self.video))
        self.assertEqual((self.box.folder(self.sha) / "raw.mp4").read_bytes(), self.video)
        self.reopen()
        self.assertFalse(self.box.step())
        self.assertEqual(self.put()["state"], "blocked")

    def test_unregistered_task_does_not_reuse_an_old_balance_error(self):
        result = self.run_assistant(b"other failure\n", 1, ["new"]*4,
                                    previous=b"API Error: 402 Insufficient Balance\n")
        self.assertIn("未登记", result["message"])
        self.assertNotIn("余额", result["message"])
        self.assertNotIn("查看麦田", result["message"])

    def test_zero_exit_does_not_mean_maitian_received_the_video(self):
        result = self.run_assistant(b"finished\n", 0, ["new"]*4)
        self.assertIn("未登记", result["message"])
        self.assertNotIn("查看麦田", result["message"])
        self.assertNotEqual(result["state"], "done")

    def test_platform_receipts_take_priority_over_assistant_error(self):
        result = self.run_assistant(b"API Error: 402 Insufficient Balance\n", 1,
                                    ["published", "new", "new", "new"])
        self.assertEqual(result["state"], "partial")
        self.assertEqual(result["results"][0]["state"], "published")
        self.assertNotIn("未登记", result["message"])

    def test_assistant_error_does_not_stop_pending_receipt_checks(self):
        result = self.run_assistant(b"API Error: 402 Insufficient Balance\n", 1,
                                    ["pending", "new", "new", "new"])
        self.assertEqual(result["state"], "checking")
        self.assertNotIn("未登记", result["message"])

    def test_invalid_and_corrupt_data_are_never_published(self):
        with self.assertRaises(Failure):
            self.box.receive(self.sha, 1, 0, b"two")
        self.box.receive(self.sha, len(self.video), 0, bytes(len(self.video)))
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["offset"], 0)
        self.assertFalse(self.studio.calls)
        self.put()
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "done")

    def test_interrupted_publish_checks_instead_of_resubmission(self):
        self.put()
        self.box.change(self.sha, "publishing", "测试", layout=FULL)
        self.reopen()
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "partial")
        self.assertIn("未登记", self.box.status(self.sha)["message"])
        self.assertFalse(self.studio.calls)

    def test_wait_for_confirmation(self):
        self.studio.confirmed = False
        self.put()
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "checking")
        self.studio.confirmed = True
        self.box.change(self.sha, "checking", "测试")
        self.box.step()
        self.assertEqual(self.box.status(self.sha)["state"], "done")
        self.assertEqual(len(self.studio.calls), 1)

    def test_live_progress_does_not_report_a_publication_from_files_alone(self):
        work = self.home / "work"
        project = self.home / "project"
        project.mkdir()
        edit = work / "初剪" / ".koubo-test"
        edit.mkdir(parents=True)
        original = self.studio.inspect

        def inspect(path, layout):
            return dict(original(path, layout), work=str(work), project=str(project))

        def publish(path, layout):
            for file, milestone in (
                (edit / "audio.wav", "字幕"), (edit / "render.mp4", "导出"),
                (edit / "剪辑记录.json", "封面"), (project / "原片校验.json", "平台文案"),
                (project / "publish.json", "等待麦田"), (project / "发布记录.json", "核对"),
            ):
                file.touch()
                status = self.box.status(self.sha)
                self.assertEqual(status["state"], "publishing")
                self.assertIn(milestone, status["message"])
            self.studio.calls.append((path, layout))

        self.studio.inspect, self.studio.publish = inspect, publish
        self.put()
        self.box.step()
        self.assertFalse(self.box.in_flight)
        self.assertEqual(self.box.status(self.sha)["state"], "done")
        self.assertEqual(len(self.studio.calls), 1)

    def test_pending_platform_is_not_a_terminal_failure(self):
        self.put()
        self.box.report(self.sha, {"results": [{"enabled": True, "state": "pending"}]})
        self.assertEqual(self.box.status(self.sha)["state"], "checking")
        self.assertFalse(self.box.step())
        self.assertFalse(self.studio.calls)

    def test_full_frame_and_rotation(self):
        sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
        import koubo
        raw = self.home / "raw.mp4"
        raw.write_bytes(self.video)
        sideways = self.home / "rotated.mp4"
        subprocess.run(["ffmpeg", "-v", "error", "-i", str(raw), "-c", "copy",
                        "-metadata:s:v:0", "rotate=90", str(sideways)], check=True)
        self.assertEqual(validate_video(sideways), "desktop")
        self.assertEqual(validate_video(raw), FULL)
        cues = [{"start": 0, "end": .7, "text": "保留画面上下边缘"}]
        koubo.write_burn_captions(self.home / "captions.ass", cues, 16, full=True)
        hook = koubo.hook_overlay(self.home, "全屏画面", "户外", full=True)
        index, duration, fps = koubo.probe(raw)
        koubo.render(raw, self.home, index, fps, [(0, 30)], 23, hook, full=True)
        output = self.home / "render.mp4"
        self.assertEqual(koubo.probe(output, with_layout=True)[-2:], (1080, 1920))
        pixels = subprocess.check_output(["ffmpeg", "-v", "error", "-i", str(output),
                                          "-frames:v", "1", "-pix_fmt", "rgb24", "-f", "rawvideo", "-"])
        self.assertGreater(pixels[0], 180)
        self.assertGreater(pixels[-1], 180)

    def test_isolated_maitian_status_and_layout(self):
        # All state and configs are local fixtures. Never run the real hub or editor.
        studio = Maitian()
        studio.root = self.home / "mock"
        work = studio.root / "data" / "口播发布"
        work.mkdir(parents=True)
        script = studio.root / "scripts" / "koubo-publish.mjs"
        script.parent.mkdir()
        code = Path(os.environ.get("YJ_TEST_MAITIAN_SOURCE", ROOT / "自媒体工作台"))
        if not (code / "scripts" / script.name).is_file():
            self.skipTest("设置 YJ_TEST_MAITIAN_SOURCE 指向麦田源码可执行此集成测试")
        shutil.copyfile(code / "scripts" / script.name, script)
        shutil.copytree(code / "src", studio.root / "src")
        (studio.root / "src" / "hub.mjs").write_text("throw Error('no real dispatch')")
        (work / "对话.json").write_text("{}", encoding="utf-8")
        cfg = self.home / "test.json"
        raw = self.home / "raw.mp4"
        raw.write_bytes(self.video)
        targets = ["bilibili", "xhs", "youtube", "instagram", "threads", "x", "channels"]
        config = {"disabled": targets, "rootPath": str(self.home / "projects")}
        cfg.write_text(json.dumps(config))
        with patch.dict(os.environ, MAITIAN_CONFIG=str(cfg), MAITIAN_DB=str(self.home / "hub.db")):
            result = studio.inspect(raw, FULL)
            self.assertEqual(result["enabledPlatforms"], ["douyin"])
            self.assertFalse(Path(result["project"]).exists())
            for idx, layout in enumerate(["portrait-1080x1920-center-4x3-v2", FULL]):
                folder = Path(result["work"]) / "初剪" / str(idx)
                folder.mkdir(parents=True)
                (folder / "raw_cut.mp4").write_bytes(self.video)
                (folder / "raw_cut.srt").write_bytes(b"")
                record = {"source_sha256": self.sha, "video_sha256": self.sha, "source": raw.name,
                          "proofreading": {"srt_sha256": hashlib.sha256(b"").hexdigest()}, "layout": layout}
                (folder / "剪辑记录.json").write_text(json.dumps(record))
            for layout, expected in [(FULL, "1"), ("desktop", "0")]:
                output = subprocess.check_output(["node", str(script), "start", str(raw)],
                                                 cwd=studio.root, env=studio.env(layout))
                self.assertEqual(Path(json.loads(output)["cut"]["report"]).parent.name, expected)
            config["disabled"].append("douyin")
            cfg.write_text(json.dumps(config))
            self.assertEqual(studio.inspect(raw, FULL)["enabledPlatforms"], [])
