import hashlib
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

import release


class ReleaseTests(unittest.TestCase):
    def test_installer_contains_video_converter_resources(self):
        # A manual AAR build can compile successfully while dropping the shaders used at runtime.
        with zipfile.ZipFile(release.APK) as apk:
            for shader in ("vertex_shader_transformation_es2",
                           "fragment_shader_transformation_sdr_external_es2",
                           "fragment_shader_transformation_external_yuv_es3"):
                with self.subTest(shader=shader):
                    self.assertIn(b"void main", apk.read(f"res/raw/{shader}.glsl"))
            self.assertIn(b"Apache License", apk.read("assets/LICENSE-2.0.txt"))
            notice = apk.read("assets/NOTICE.txt").decode("ascii").splitlines()
            for entry in (release.ANDROID / "video.lock").read_text(encoding="ascii").splitlines():
                self.assertIn(entry.split()[0], notice)

    def test_verified_release_folder_contains_only_the_apk_and_hash(self):
        if not (release.CACHE / "build-tools/android-15/aapt2.exe").is_file():
            self.skipTest("运行 mobile/build.py 安装构建工具后可验证签名")
        with tempfile.TemporaryDirectory() as tmp, patch.object(release, "DIST", Path(tmp)):
            folder, tag, asset, digest = release.prepare()
            name, code = release.package_identity()
            self.assertEqual(tag, f"camera-v{name}+{code}")
            self.assertEqual(asset, f"YaojinCamera-{name}.apk")
            self.assertEqual(sorted(f.name for f in folder.iterdir()), ["SHA256SUMS.txt", asset])
            self.assertEqual((folder / "SHA256SUMS.txt").read_text(), f"{digest}  {asset}\n")
            self.assertEqual(hashlib.sha256(release.APK.read_bytes()).hexdigest(), digest)
            self.assertEqual(release.prepare()[3], digest)
            (folder / "unintended.txt").write_bytes(b"keep")
            with self.assertRaises(ValueError):
                release.prepare()
            self.assertEqual((folder / "unintended.txt").read_bytes(), b"keep")
            with patch.object(release, "SIGNER", "0"*64), self.assertRaises(ValueError):
                release.verify(release.APK, name, code)
            with self.assertRaises(ValueError):
                release.verify(release.APK, name, code+1)
            with patch.object(release, "APP_NAME", "其他应用"), self.assertRaisesRegex(ValueError, "应用名称"):
                release.verify(release.APK, name, code)
