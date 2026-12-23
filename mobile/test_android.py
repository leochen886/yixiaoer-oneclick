"""Exercise the Java transport, update and backup protocols on the local JDK."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import urllib.request

from build import BASE, CACHE

JSON_JAR = "android-json-0.0.20131108.vaadin1.jar"
JSON_URL = "https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/"


class AndroidProtocolTests(unittest.TestCase):
    def test_protocols(self):
        java = CACHE / "jdk/jdk-17.0.21.1+2/bin"
        platform = CACHE / "platform/android-35/android.jar"
        if not (java / "javac.exe").is_file() or not platform.is_file():
            self.skipTest("运行 mobile/build.py 准备 Android 工具后可测试 Java 协议")
        folder = BASE.parent / ".check"
        folder.mkdir(exist_ok=True)
        jar = folder / JSON_JAR
        if not jar.exists():
            with urllib.request.urlopen(JSON_URL + JSON_JAR, timeout=30) as response:
                jar.write_bytes(response.read())
        self.assertEqual(hashlib.sha256(jar.read_bytes()).hexdigest(),
                         "dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79")
        with tempfile.TemporaryDirectory(dir=folder) as tmp:
            tests = sorted((BASE / "tests").glob("*Test.java"))
            sources = sorted((BASE / "android/src").glob("*.java"))
            cp = os.pathsep.join(map(str, [tmp, jar, platform, CACHE / "zxing.jar"]))
            subprocess.run([java / "javac.exe", "-J-Duser.language=en", "-encoding", "UTF-8",
                            "-cp", cp, "-d", tmp, *sources, *tests],
                           check=True)
            for test in tests:
                with self.subTest(test=test.name):
                    subprocess.run([java / "java.exe", "-ea", "-Djava.io.tmpdir="+tmp,
                                    "-cp", cp, "cn.yaojin.camera."+test.stem], check=True, timeout=90)
