"""Prepare an optional arm64 build from a pinned TinyASR checkout and sherpa release files."""
import gzip, hashlib, os, shutil, subprocess, sys
from pathlib import Path

app = Path(__file__).resolve().parents[2]
work = Path(sys.argv[1]).resolve()
tiny = work / "tinyasr"
work.mkdir(parents=True, exist_ok=True)
revision = "39021c5372df3d311c9968583c60331e03ab097b"
if not tiny.exists():
    subprocess.run(["git","clone","--filter=blob:none","--no-checkout","--depth=1",
        "https://github.com/dkaraush/tinyasr.git",tiny],check=True)
    subprocess.run(["git","fetch","--depth=1","--filter=blob:none","origin",revision],cwd=tiny,check=True)
    subprocess.run(["git","sparse-checkout","set","--no-cone","/Cargo.toml","/LICENSE","/include/","/src/",
        "/models/en-ru-uk.tzf.gz","/models/silero_vad.onnx.gz"],cwd=tiny,check=True)
    subprocess.run(["git","checkout","--detach",revision],cwd=tiny,check=True)
if subprocess.check_output(["git","rev-parse","HEAD"],cwd=tiny,text=True).strip() != revision:
    raise ValueError("Unexpected TinyASR revision")

def download(tag, name):
    dest = work / name
    if not dest.exists():
        url = f"https://github.com/k2-fsa/sherpa-onnx/releases/download/{tag}/{name}"
        part = dest.with_suffix(".part")
        subprocess.run(["curl","-fsSL","--retry","2",url,"-o",part],check=True)
        part.replace(dest)
    return dest

download("v1.12.29","sherpa-onnx-static-link-onnxruntime-1.12.29.aar")
download("speaker-recongition-models","wespeaker_en_voxceleb_resnet34_LM.onnx")
folder = "sherpa-onnx-pyannote-segmentation-3-0"
archive = download("speaker-segmentation-models", folder + ".tar.bz2")
if hashlib.sha256(archive.read_bytes()).hexdigest().upper() != "24615EE884C897D9D2BA09BB4D30DA6BB1B15E685065962DB5B02E76E4996488":
    raise ValueError("Unexpected segmentation archive")
if not (work / folder / "model.onnx").exists():
    import tarfile
    (work / folder).mkdir(exist_ok=True)
    with tarfile.open(archive) as tar:
        for name in ("model.onnx","LICENSE"):
            with tar.extractfile(folder+"/"+name) as stream:
                (work/folder/name).write_bytes(stream.read())

out = app / "speech-local"
abi = "aarch64-linux-android"
host = {"win32":"windows", "linux":"linux", "darwin":"darwin"}[sys.platform]
cc = Path(os.environ["ANDROID_HOME"]) / "ndk/25.2.9519653/toolchains/llvm/prebuilt" / (host+"-x86_64") / "bin/clang"
if host == "windows":
    cc = cc.with_suffix(".exe")
for subdir in ["assets", "jniLibs/arm64-v8a"]:
    (out / subdir).mkdir(parents=True, exist_ok=True)

shutil.copyfile(tiny/"LICENSE",out/"assets/TinyASR-LICENSE.txt")
shutil.copyfile(work/folder/"LICENSE",out/"assets/pyannote-LICENSE.txt")
shutil.copyfile(app.parent/"LICENSE",out/"assets/prorec-LICENSE.txt")
shutil.copyfile(app/"src/speech/README.md",out/"assets/speech-notices.txt")

def copy(src, dest, digest):
    path = work / src
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest.lower():
        raise ValueError(f"Unexpected file: {path}")
    with (gzip.open(path,"rb") if src.endswith(".gz") else path.open("rb")) as source:
        with (out / dest).open("wb") as target:
            shutil.copyfileobj(source, target)

copy("tinyasr/models/en-ru-uk.tzf.gz","assets/speech.tzf","5215D4E6C90B9C119F1267862D83833BA5B6EA9C28C5DF4EBEFE4265E26F2F53")
copy("tinyasr/models/silero_vad.onnx.gz","assets/silero.onnx","4F4FD094F7D05A852D037C5C190C91FD2C0B87047F4F788DA63AD7322E7FBC13")
copy("sherpa-onnx-pyannote-segmentation-3-0/model.onnx","assets/turns.onnx","220AD67CA923BEF2FA91F2390C786097BF305BCEB5E261D4AF67B38E938E1079")
copy("wespeaker_en_voxceleb_resnet34_LM.onnx","assets/voice.onnx","CE2C5DB3FB2C438F1D58DE35577C951BC27EA0D41EF74968DE4A480A1A59E39B")
copy("sherpa-onnx-static-link-onnxruntime-1.12.29.aar","sherpa.aar","B01B05AB9B7F36759BF1906BFAC70167D33C56998668E9F7D6FCCF86A2022094")
subprocess.run(["cargo","build","--offline","--release","--lib","--features","c-api","--target",abi],cwd=tiny,check=True)
subprocess.run([cc,"--target="+abi+"29","-fPIC","-shared","-O3","-I",tiny/"include",app/"src/speech/tiny.c",
    tiny/"target"/abi/"release/libtinyasr.a","-landroid","-llog","-lm","-ldl","-Wl,--exclude-libs,ALL",
    "-Wl,-z,max-page-size=16384","-Wl,--no-undefined","-o",out/"jniLibs/arm64-v8a/libprorec_asr.so"],check=True)
