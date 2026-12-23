"""Verify and prepare the two public files for a camera release. Never upload anything."""
import hashlib
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET

from build import ANDROID, BASE, CACHE
from brand import APK_NAME, APP_NAME

ID = "cn.yaojin.camera"
REPO = "leochen886/yixiaoer-oneclick"
# Public certificate from the installed 0.1.0 APK. No private signing material here.
SIGNER = "3c6f54c0c6357527cadabef50134365b79b3e91dbb2ab402d436d3a9c198b127"
APK = BASE / APK_NAME
DIST = BASE.parent / ".check" / "releases"


def package_identity():
    root = ET.parse(ANDROID / "AndroidManifest.xml").getroot()
    attr = "{http://schemas.android.com/apk/res/android}"
    name, code = root.attrib[attr+"versionName"], int(root.attrib[attr+"versionCode"])
    if root.get("package") != ID or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", name) or not 1 < code <= 2100000000:
        raise ValueError("请核对安卓包名、版本名和版本号")
    return name, code


def verify(apk, name, code):
    sdk = CACHE / "build-tools/android-15"
    java = CACHE / "jdk/jdk-17.0.21.1+2/bin/java.exe"
    signer = subprocess.check_output([java, "-jar", sdk / "lib/apksigner.jar", "verify", "--print-certs", apk])
    matches = re.findall(rb"Signer #\d+ certificate SHA-256 digest: ([a-f0-9]{64})", signer)
    if matches != [SIGNER.encode()]:
        raise ValueError("签名与旧版不同，不能覆盖升级")
    manifest = subprocess.check_output([sdk / "aapt2.exe", "dump", "badging", apk]).decode("utf-8")
    if not manifest.startswith(f"package: name='{ID}' versionCode='{code}' versionName='{name}' "):
        raise ValueError("安装包和源码版本不一致，请重新构建")
    if f"application-label:'{APP_NAME}'" not in manifest.splitlines():
        raise ValueError("安装包应用名称不符，请检查后重新构建")
    return hashlib.sha256(apk.read_bytes()).hexdigest()


def prepare():
    name, code = package_identity()
    # 0.2.x clients construct this URL. A new display name must not break upgrades.
    tag, asset = f"camera-v{name}+{code}", f"YaojinCamera-{name}.apk"
    DIST.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=DIST) as temp:
        copy = Path(temp) / asset
        shutil.copyfile(APK, copy)
        digest = verify(copy, name, code)
        folder = DIST / tag
        folder.mkdir(exist_ok=True)
        files = {asset: copy.read_bytes(), "SHA256SUMS.txt": f"{digest}  {asset}\n".encode()}
        if any(item.name not in files or not item.is_file() or item.read_bytes() != files[item.name]
               for item in folder.iterdir()):
            raise ValueError("此标签的暂存目录已有不同内容，请另选版本号，保留旧版本")
        for filename, content in files.items():
            dest = folder / filename
            if not dest.exists():
                with dest.open("xb") as stream:
                    stream.write(content)
    return folder, tag, asset, digest


if __name__ == "__main__":
    out, tag, asset, digest = prepare()
    print("已在本机校验并暂存，未上传或创建标签。")
    print(out)
    print(f"{REPO}  {tag}  {asset}\nSHA-256  {digest}")
    print("下载地址将在发布后生效")
    print(f"https://github.com/{REPO}/releases/download/{tag.replace('+','%2B')}/{asset}")
