import hashlib
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import release


class ReleaseTests(unittest.TestCase):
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
