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
PLATFORM = CACHE / "platform-36/android-36/android.jar"
D8 = CACHE / "r8-8.13.17.jar"  # Build Tools 35's bundled D8 predates Kotlin 2.2 metadata.
FILES = {
    D8.name: ("https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.13.17/r8-8.13.17.jar",
              "d31fd0dc751d48740009cdd9a485126acb1d0d14c59b9f05579479940f4adf74"),
    "platform-36.zip": ("https://dl.google.com/android/repository/platform-36_r02.zip",
                        "37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e"),
    "build-tools.zip": ("https://dl.google.com/android/repository/build-tools_r35_windows.zip",
                        "5753c679a1b90bcf6fbc9945a2ce39dfb9e74f1df0831a1e1866ae5b594326f0"),
    "jdk.zip": ("https://download.visualstudio.microsoft.com/download/pr/0c51dbc9-60e3-4f86-8bb5-c028c9b7fc63/b628e110a3ef603aa695752b657879ae/microsoft-jdk-17.0.21.1-windows-x64.zip",
                "364901796b376c427b4a0ff1caebc7ed37c0b055d6a1846b2e2258fc3b166683"),
    "zxing.jar": ("https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar",
                  "8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82"),
    "LICENSE-2.0.txt": ("https://www.apache.org/licenses/LICENSE-2.0.txt",
                        "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
}


def verified(path, url, expected):
    def check(file):
        with file.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                raise RuntimeError(f"{path.name} 校验失败，请检查缓存")

    if path.is_file():
        check(path)
        return
    path.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        download = Path(tmp) / "download"
        with urllib.request.urlopen(url, timeout=60) as response, download.open("wb") as output:
            shutil.copyfileobj(response, output)
        check(download)
        download.replace(path)


def tools():
    CACHE.mkdir(exist_ok=True, parents=True)
    for name, (url, expected) in FILES.items():
        path = CACHE / name
        verified(path, url, expected)
        if name.endswith(".zip") and not path.with_suffix("").exists():
            with zipfile.ZipFile(path) as z:
                z.extractall(path.with_suffix(""))


def libraries(temp, resources=False):
    """The pinned AndroidX runtime and its AAR resources. Only the build machine downloads them."""
    jars = [CACHE / "zxing.jar"]
    dependencies = (ANDROID / "video.lock").read_text(encoding="ascii").splitlines()
    for line in dependencies:
        coordinate, digest = line.split()
        group, artifact, version, kind = coordinate.split(":")
        repo = ("https://dl.google.com/dl/android/maven2" if group.startswith("androidx.")
                else "https://repo.maven.apache.org/maven2")
        filename = f"{artifact}-{version}.{kind}"
        path = CACHE / "video" / filename
        verified(path, f"{repo}/{group.replace('.', '/')}/{artifact}/{version}/{filename}", digest)
        if kind == "aar":
            with zipfile.ZipFile(path) as library:
                path = temp / f"{artifact}.jar"
                path.write_bytes(library.read("classes.jar"))
                if resources:
                    for item in library.namelist():
                        if item.startswith("res/") and not item.endswith("/"):
                            target = temp / item
                            if item.startswith("res/values"):
                                target = target.with_name(artifact.replace("-", "_") + "_" + target.name)
                            target.parent.mkdir(parents=True, exist_ok=True)
                            with target.open("xb") as output:
                                output.write(library.read(item))
        jars.append(path)
    if resources:
        assets = temp / "assets"
        assets.mkdir()
        shutil.copyfile(CACHE / "LICENSE-2.0.txt", assets / "LICENSE-2.0.txt")
        (assets / "NOTICE.txt").write_text(
            "Apache License 2.0\ncom.google.zxing:core:3.5.3\n" +
            "".join(line.split()[0] + "\n" for line in dependencies), encoding="ascii")
    return jars


def build(temp):
    tools()
    sdk = CACHE / "build-tools/android-15"
    java = CACHE / "jdk/jdk-17.0.21.1+2/bin"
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
    # aapt2 on Windows may misinterpret non-ASCII absolute paths. Generate shader resource IDs first.
    shutil.copytree(ANDROID / "res", temp / "res")
    shutil.copyfile(ANDROID / "AndroidManifest.xml", temp / "AndroidManifest.xml")
    shutil.copyfile(PLATFORM, temp / "android.jar")
    jars = libraries(temp, resources=True)
    run(sdk / "aapt2.exe", "compile", "--dir", "res", "-o", "res.zip")
    run(sdk / "aapt2.exe", "link", "-o", "app.apk", "-I", "android.jar", "--manifest",
        "AndroidManifest.xml", "-A", "assets", "--java", "gen", "--extra-packages",
        "androidx.media3.effect:androidx.media3.exoplayer", "res.zip")
    run(java / "javac.exe", "-J-Duser.language=en", "-source", "8", "-target", "8", "-encoding", "UTF-8",
        "-bootclasspath", f"{sdk / 'core-lambda-stubs.jar'};{PLATFORM}", "-cp", os.pathsep.join(map(str, jars)),
        "-d", classes, *sorted((temp / "gen").rglob("*.java")), *sorted((ANDROID / "src").glob("*.java")))
    run(java / "jar.exe", "cf", "app.jar", "-C", classes, ".")
    run(java / "java.exe", "-Xmx1536m", "-XX:ActiveProcessorCount=4", "-cp", D8, "com.android.tools.r8.D8",
        "--release", "--min-api", "26", "--lib", PLATFORM, "--output", temp, "app.jar", *jars)
    with zipfile.ZipFile(temp / "app.apk", "a") as archive:
        for dex in sorted(temp.glob("classes*.dex")):
            archive.write(dex, dex.name)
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
