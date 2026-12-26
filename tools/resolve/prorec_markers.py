"""Add prorec clip markers to selected Media Pool audio. Never changes the timeline."""
import base64
from fractions import Fraction
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zlib


COLORS = {
    (0, 255, 0): "Green", (255, 0, 0): "Red", (0, 0, 255): "Blue",
    (153, 0, 255): "Purple", (255, 191, 128): "Sand", (255, 255, 0): "Yellow",
}


def video_rate(value):
    match = re.fullmatch(r"([0-9]+(?:[.,][0-9]+)?)(?:\s*DF)?", str(value).strip(), re.I)
    if not match:
        return None
    fps = Fraction(match.group(1).replace(",", "."))
    if not 1 <= fps <= 120:
        return None
    for base in (24, 30, 60):
        ntsc = Fraction(base * 1000, 1001)
        if abs(ntsc - fps) < Fraction(1, 1000):
            return ntsc
    return fps


def companion(node, key):
    # Standard XML readers ignore comments. Older exports have no verification block.
    values = [child.text for child in node if child.tag is ET.Comment and
              child.text and child.text.startswith("prorec " + key + " ")]
    if len(values) > 1:
        raise ValueError("дублирующиеся данные prorec")
    return values[0].split()[2:] if values else []


def check_audio(audio, stamp):
    if not stamp:
        return
    if len(stamp) != 2 or not re.fullmatch(r"[a-fA-F0-9]{8}", stamp[1]):
        raise ValueError("повреждены данные проверки аудио")
    if audio.stat().st_size != int(stamp[0]):
        raise ValueError("размер аудио не совпадает с XML")
    checksum = 0
    with audio.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum = zlib.crc32(block, checksum)
    if checksum != int(stamp[1], 16):
        raise ValueError("аудио изменилось или взято из другого архива")


def marker_sources(mark, primary):
    """Expand coincidences at the export rate before projecting onto the clip's actual FPS."""
    group = companion(mark, "group")
    if not group:
        rgb = tuple(int(mark.findtext("color/" + key, "0")) for key in ("red", "green", "blue"))
        yield primary, COLORS.get(rgb, "Yellow"), mark.findtext("name", "").strip() or "Метка"
        return
    samples = set()
    for part in group:
        sample, rgb, encoded = part.split(":")
        n = int(sample)
        samples.add(n)
        color = COLORS.get(tuple(bytes.fromhex(rgb)))
        label = base64.b64decode(encoded, validate=True).decode("utf-8")
        if not color or not label or len(label) > 512:
            raise ValueError("неверная группа меток")
        yield n, color, label
    if primary not in samples:
        raise ValueError("в группе нет основной метки")


def load_points(audio, fps):
    """Parse the entire companion file before making any change to the selected clip."""
    if audio.suffix.lower() not in (".wav", ".flac") or not audio.is_file():
        raise ValueError("нужен распакованный WAV или FLAC")
    with audio.with_suffix(".xml").open("rb") as source:
        data = source.read(8_000_001)
    if len(data) > 8_000_000 or b"<!ENTITY" in data.upper() or b"\x00" in data:
        raise ValueError("недопустимый XML")
    parser = ET.XMLParser(target=ET.TreeBuilder(insert_comments=True))
    root = ET.fromstring(data, parser=parser)
    clips = root.findall("./project/children/clip")
    if root.tag != "xmeml" or len(clips) != 1 or clips[0].get("id") != "masterclip-1":
        raise ValueError("выбери XML из одного архива prorec")
    clip = clips[0]
    if clip.findtext("name") != audio.name or clip.findtext(".//file/name") != audio.name:
        raise ValueError("имя аудиофайла не совпадает с XML")
    hz = int(clip.findtext(".//samplecharacteristics/samplerate", "0"))
    base = int(clip.findtext("rate/timebase", "0"))
    if not 8000 <= hz <= 384000 or not 1 <= base <= 120:
        raise ValueError("неверная частота")
    source_fps = Fraction(base * 1000, 1001) if clip.findtext("rate/ntsc") == "TRUE" else Fraction(base)
    target_fps = fps or source_fps
    points = {}
    audio_length = None
    for mark in clip.findall("marker"):
        note = mark.findtext("comment", "")
        match = re.fullmatch(r"prorec · ([0-9]+)/([0-9]+) s · ([0-9]+) frames", note)
        if not match:
            raise ValueError("нужен новый экспорт из prorec 1.2 или выше")
        primary, rate, length = map(int, match.groups())
        if audio_length is not None and audio_length != length:
            raise ValueError("в XML указана разная длина записи")
        audio_length = length
        if rate != hz or not 0 <= primary <= length or length <= 0:
            raise ValueError("позиция метки за границей аудио")
        last = (length * target_fps.numerator - 1) // (rate * target_fps.denominator)
        for sample, color, label in marker_sources(mark, primary):
            if not 0 <= sample <= length:
                raise ValueError("позиция метки за границей аудио")
            frame = min(last, int(sample * target_fps / rate + Fraction(1, 2)))
            points.setdefault(frame, []).append((sample, color, label))

    if points:
        check_audio(audio, companion(clip, "audio"))
    result = {}
    for frame, group in points.items():
        # A manual mark wins over an automatic event in the same frame.
        sample, color, _ = next((p for p in group if p[1] != "Sand"), group[0])
        label = " / ".join(p[2] for p in group)
        note = "prorec · {}/{} s · {} frames".format(sample, hz, audio_length)
        result[frame] = [color, label, note, "prorec:{}/{}".format(sample, hz)]
    return result


def add_to_clip(clip, project_rate=None):
    properties = clip.GetClipProperty() or {}
    path = Path(properties.get("File Path", ""))
    points = load_points(path, video_rate(properties.get("FPS")) or video_rate(project_rate))
    stored = clip.GetMarkers()
    if not isinstance(stored, dict):
        raise ValueError("Resolve не отдал список меток")
    occupied = {int(frame) for frame in stored}
    identifiers = {item.get("customData") for item in stored.values()}
    added = skipped = failed = 0
    for frame, (color, label, note, identifier) in sorted(points.items()):
        if frame in occupied or identifier in identifiers:
            skipped += 1
        elif clip.AddMarker(frame, color, label, note, 1, identifier):
            added += 1
        else:
            failed += 1
    return added, skipped, failed


def run(app):
    project = app.GetProjectManager().GetCurrentProject()
    if not project:
        print("Открой проект и выдели аудио в Media Pool.")
        return
    selected = project.GetMediaPool().GetSelectedClips()
    if not selected:
        print("В Media Pool выдели аудио из распакованного архива prorec.")
        return
    settings = project.GetSettings() if callable(getattr(project, "GetSettings", None)) else project.GetSetting()
    rate = (settings or {}).get("timelineFrameRate")
    for clip in selected:
        try:
            added, skipped, failed = add_to_clip(clip, rate)
            print("{} · добавлено {}, уже занято {}, отказов {}".format(clip.GetName(), added, skipped, failed))
        except (OSError, ValueError, ET.ParseError, TypeError) as exc:
            print("{} · пропуск · {}".format(clip.GetName(), exc))


if __name__ == "__main__":
    app = globals().get("resolve")
    if app is None:
        import DaVinciResolveScript
        app = DaVinciResolveScript.scriptapp("Resolve")
    if app:
        run(app)
    else:
        print("Сначала запусти DaVinci Resolve.")
