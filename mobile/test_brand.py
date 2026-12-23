"""Keep the launcher identity and the 0.2.1 update contract in sync."""
import http.client
import struct
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch
from urllib.parse import quote

import receiver
import release


ROOT = Path(__file__).resolve().parent
ANDROID = ROOT / "android"
XML = "{http://schemas.android.com/apk/res/android}"
NAME = "来哥自媒体"


class BrandTests(unittest.TestCase):
    def test_upgrade_and_visible_label(self):
        manifest = ET.parse(ANDROID / "AndroidManifest.xml").getroot()
        self.assertEqual(manifest.get("package"), "cn.yaojin.camera")
        self.assertGreater(int(manifest.get(XML+"versionCode")), 3)
        app = manifest.find("application")
        self.assertEqual(app.get(XML+"label"), NAME)
        for attr in ("icon", "roundIcon"):
            self.assertEqual(app.get(XML+attr), "@mipmap/ic_launcher")
        self.assertEqual(app.find("activity").get(XML+"name"), ".CameraActivity")
        for java in (ANDROID / "src").glob("*.java"):
            self.assertNotIn("咬金拍", java.read_text(encoding="utf-8"), java.name)
        self.assertEqual(receiver.HOME.name, "YaojinCamera")

    def test_adaptive_launcher_shows_approved_b_viewport(self):
        res = ANDROID / "res"
        adaptive = ET.parse(res / "mipmap-anydpi-v26/ic_launcher.xml").getroot()
        self.assertEqual(adaptive.tag, "adaptive-icon")
        self.assertEqual(adaptive.find("foreground").get(XML+"drawable"), "@drawable/ic_launcher_foreground")
        portrait = ET.parse(res / "drawable/ic_launcher_foreground.xml").getroot()
        self.assertEqual(portrait.find("bitmap").get(XML+"src"), "@drawable/laige_portrait")
        data = (res / "drawable-nodpi/laige_portrait.png").read_bytes()
        self.assertEqual(struct.unpack(">II", data[16:24]), (1200,1200))
        # Check what the launcher sees after its outer 18/108 inset on each side.
        for near, far, start in (("Left","Right",180), ("Top","Bottom",144)):
            a, b = [float(portrait.get(XML+"inset"+s).removesuffix("%")) / 100 for s in (near,far)]
            units = 1200 / (1 - a - b)
            self.assertAlmostEqual((18/108 - a) * units, start, delta=0.01)
            self.assertAlmostEqual(units * 72/108, 870, delta=0.01)

    def test_branded_installer_retains_old_client_compatibility(self):
        self.assertEqual(release.APK, ROOT / (NAME+".apk"))
        self.assertTrue(release.APK.is_file())
        for stem in ("接收端","同网直传"):
            old, new = [ROOT.parent / (brand+stem+".cmd") for brand in ("咬金拍",NAME)]
            self.assertEqual(old.read_bytes(),new.read_bytes())
        with patch.object(receiver, "PORT", -1):
            service = receiver.installer("127.0.0.1")
        try:
            c = http.client.HTTPConnection(*service.server_address, timeout=5)
            try:
                c.request("GET", service.url_path)
                response = c.getresponse()
                self.assertEqual(response.status, 200)
                self.assertIn(quote(NAME+".apk"), response.getheader("Content-Disposition"))
                self.assertEqual(response.read(), release.APK.read_bytes())
            finally:
                c.close()
        finally:
            service.shutdown()
            service.server_close()
