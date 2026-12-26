"""Add prorec clip markers to selected Media Pool audio. Never changes the timeline."""
from fractions import Fraction
from pathlib import Path
import re
import xml.etree.ElementTree as ET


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


def load_points(audio, fps):
    """Parse the entire companion file before making any change to the selected clip."""
    if audio.suffix.lower() not in (".wav", ".flac") or not audio.is_file():
        raise ValueError("нужен распакованный WAV или FLAC")
    with audio.with_suffix(".xml").open("rb") as source:
        data = source.read(8_000_001)
    if len(data) > 8_000_000 or b"<!ENTITY" in data.upper() or b"\x00" in data:
        raise ValueError("недопустимый XML")
    root = ET.fromstring(data)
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
    for mark in clip.findall("marker"):
        note = mark.findtext("comment", "")
        match = re.fullmatch(r"prorec · ([0-9]+)/([0-9]+) s · ([0-9]+) frames", note)
        if not match:
            raise ValueError("нужен новый экспорт из prorec 1.2 или выше")
        sample, rate, length = map(int, match.groups())
        if rate != hz or not 0 <= sample <= length or length <= 0:
            raise ValueError("позиция метки за границей аудио")
        # Use the actual audio sample at the target rate. Never apply the EDL offset here.
        last = (length * target_fps.numerator - 1) // (rate * target_fps.denominator)
        frame = min(last, int(sample * target_fps / rate + Fraction(1, 2)))
        rgb = tuple(int(mark.findtext("color/" + key, "0")) for key in ("red", "green", "blue"))
        name = mark.findtext("name", "").strip() or "Метка"
        if frame in points:
            points[frame][1] += " / " + name
        else:
            points[frame] = [COLORS.get(rgb, "Yellow"), name, note, "prorec:{}/{}".format(sample, rate)]
    return points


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
