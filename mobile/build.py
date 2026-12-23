"""Build a signed APK on Windows using the official SDK tools, without Gradle."""
import hashlib
import os
import secrets
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile
from pathlib import Path

from brand import APK_NAME

BASE = Path(__file__).resolve().parent
ANDROID = BASE / "android"
USER = Path(os.environ["LOCALAPPDATA"])
CACHE = Path(os.environ.get("YJ_TOOLS", USER / "Temp/yaojin-android-tools"))
SIGNING = Path(os.environ.get("YJ_SIGNING", USER / "YaojinCamera/signing"))
FILES = {
    "platform.zip": ("https://dl.google.com/android/repository/platform-35_r02.zip",
                     "0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0"),
    "build-tools.zip": ("https://dl.google.com/android/repository/build-tools_r35_windows.zip",
                        "5753c679a1b90bcf6fbc9945a2ce39dfb9e74f1df0831a1e1866ae5b594326f0"),
    "jdk.zip": ("https://download.visualstudio.microsoft.com/download/pr/0c51dbc9-60e3-4f86-8bb5-c028c9b7fc63/b628e110a3ef603aa695752b657879ae/microsoft-jdk-17.0.21.1-windows-x64.zip",
                "364901796b376c427b4a0ff1caebc7ed37c0b055d6a1846b2e2258fc3b166683"),
    "zxing.jar": ("https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar",
                  "8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82"),
}


def tools():
    CACHE.mkdir(exist_ok=True, parents=True)
    for name, (url, expected) in FILES.items():
        path = CACHE / name
        if not path.is_file():
            urllib.request.urlretrieve(url, path)
        with path.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                raise RuntimeError(f"{name} 校验失败，请检查缓存")
        if name.endswith(".zip") and not path.with_suffix("").exists():
            with zipfile.ZipFile(path) as z:
                z.extractall(path.with_suffix(""))


def build(temp):
    tools()
    sdk = CACHE / "build-tools/android-15"
    platform = CACHE / "platform/android-35/android.jar"
    java = CACHE / "jdk/jdk-17.0.21.1+2/bin"
    zxing = CACHE / "zxing.jar"
    keystore = SIGNING / "camera.p12"
    password = SIGNING / "store-password"
    SIGNING.mkdir(parents=True, exist_ok=True)
    if not keystore.exists():
        if not password.exists():
            password.write_text(secrets.token_hex(24), encoding="ascii")
        subprocess.run([java / "keytool.exe", "-genkeypair", "-keystore", keystore, "-storetype", "PKCS12",
                        "-storepass:file", password, "-alias", "yaojin", "-keyalg", "RSA", "-keysize", "3072",
                        "-validity", "10000", "-dname", "CN=Yaojin Camera"], check=True)

    def run(*args):
        subprocess.run(args, check=True, cwd=temp)

    classes = temp / "classes"
    classes.mkdir()
    run(java / "javac.exe", "-J-Duser.language=en", "-source", "8", "-target", "8", "-encoding", "UTF-8",
        "-bootclasspath", f"{sdk / 'core-lambda-stubs.jar'};{platform}", "-cp", zxing,
        "-d", classes, *sorted((ANDROID / "src").glob("*.java")))
    run(java / "jar.exe", "cf", "app.jar", "-C", classes, ".")
    run(java / "java.exe", "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
        "--release", "--min-api", "26", "--lib", platform, "--output", temp, "app.jar", zxing)
    # aapt2 on Windows may misinterpret non-ASCII absolute paths.
    shutil.copytree(ANDROID / "res", temp / "res")
    shutil.copyfile(ANDROID / "AndroidManifest.xml", temp / "AndroidManifest.xml")
    run(sdk / "aapt2.exe", "compile", "--dir", "res", "-o", "res.zip")
    run(sdk / "aapt2.exe", "link", "-o", "app.apk", "-I", platform, "--manifest",
        "AndroidManifest.xml", "res.zip")
    with zipfile.ZipFile(temp / "app.apk", "a") as archive:
        archive.write(temp / "classes.dex", "classes.dex")
    run(sdk / "zipalign.exe", "-f", "4", "app.apk", "aligned.apk")
    signer = [java / "java.exe", "-jar", sdk / "lib/apksigner.jar"]
    run(*signer, "sign", "--ks", keystore, "--ks-pass", "file:" + str(password),
        "--out", "signed.apk", "aligned.apk")
    run(*signer, "verify", "--verbose", "--print-certs", "signed.apk")
    run(sdk / "zipalign.exe", "-c", "4", "signed.apk")
    target = BASE / APK_NAME
    shutil.copyfile(temp / "signed.apk", target)
    print(f"{target}  {target.stat().st_size} bytes")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="yaojin-build-") as work:
        build(Path(work))
