"""Offline tests. No running Resolve, audio device or Python packages are needed."""
from fractions import Fraction
from pathlib import Path
import base64
import tempfile
import unittest
import zlib

import prorec_markers as importer


class Clip:
    def __init__(self, path, rate):
        self.path = path
        self.fps = rate
        self.markers = {}

    def GetClipProperty(self):
        return {"File Path": str(self.path), "FPS": self.fps}

    def GetMarkers(self):
        return self.markers.copy()

    def AddMarker(self, frame, color, name, note, duration, key):
        assert frame not in self.markers and duration == 1
        self.markers[frame] = {"name": name, "color": color, "customData": key, "note": note}
        return True


class MarkerTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.audio = Path(folder.name) / "Лес & вода.wav"
        self.audio.touch()
        self.xml = self.audio.with_suffix(".xml")
        self.clip = Clip(self.audio, 25)

    def prepare(self, samples):
        parts = [
            '<xmeml><project><children><clip id="masterclip-1"><name>Лес &amp; вода.wav</name>',
            '<rate><timebase>25</timebase><ntsc>FALSE</ntsc></rate><file><name>Лес &amp; вода.wav</name>',
            '<samplecharacteristics><samplerate>48000</samplerate></samplecharacteristics></file>'
        ]
        for n in samples:
            parts.append(
                '<marker><name>Дубль {0}</name><comment>prorec · {0}/48000 s · 480000 frames</comment>'
                '<color><red>0</red><green>255</green><blue>0</blue></color></marker>'.format(n))
        parts.append('</clip></children></project></xmeml>')
        self.xml.write_text("".join(parts), encoding="utf-8")

    def test_exact_fps_and_independent_clip_origin(self):
        self.assertEqual(importer.video_rate("29,97 DF"), Fraction(30000, 1001))
        self.assertEqual(importer.video_rate("23.976"), Fraction(24000, 1001))
        self.assertIsNone(importer.video_rate("unknown"))
        self.prepare([0, 48000, 201600, 480000])
        self.assertEqual(importer.add_to_clip(self.clip, "60"), (4, 0, 0))
        self.assertEqual(list(self.clip.markers), [0, 25, 105, 249])
        self.assertEqual(self.clip.markers[105]["color"], "Green")
        self.assertEqual(self.clip.markers[105]["name"], "Дубль 201600")
        self.assertEqual(importer.add_to_clip(self.clip), (0, 4, 0))

    def test_occupied_frame_and_moved_marker_are_preserved(self):
        self.clip.markers = {100: {"name": "мой текст", "customData": "prorec:48000/48000"},
                             105: {"name": "мой цвет"}}
        self.prepare([48000, 201600])
        self.assertEqual(importer.add_to_clip(self.clip), (0, 2, 0))
        self.assertEqual(self.clip.markers[105], {"name": "мой цвет"})
        self.assertEqual(self.clip.markers[100]["name"], "мой текст")

    def test_late_invalid_marker_or_mismatched_name_aborts_before_modification(self):
        self.prepare([48, 480001])
        with self.assertRaises(ValueError):
            importer.add_to_clip(self.clip)
        self.prepare([48, 4800])
        self.xml.write_text(self.xml.read_text(encoding="utf-8").replace("Лес", "Ветер"), encoding="utf-8")
        with self.assertRaises(ValueError):
            importer.add_to_clip(self.clip)
        self.assertFalse(self.clip.markers)

    def test_merge_and_rescale_to_project_if_audio_has_no_rate(self):
        self.clip.fps = ""
        self.prepare([10, 20, 48000, 480000])
        self.assertEqual(importer.add_to_clip(self.clip, "29.97 DF"), (3, 0, 0))
        self.assertEqual(list(self.clip.markers), [0, 30, 299])
        self.assertEqual(self.clip.markers[0]["name"], "Дубль 10 / Дубль 20")

    def test_no_xml_no_change(self):
        with self.assertRaises(FileNotFoundError):
            importer.add_to_clip(self.clip)
        self.assertFalse(self.clip.markers)

    def test_audio_pair_is_checked_before_writing_any_marker(self):
        self.prepare([100, 8000, 9600])
        payload = b"fixture" * 200000
        signature = "<!--prorec audio {} {:08x}-->".format(len(payload), zlib.crc32(payload))
        xml = self.xml.read_text(encoding="utf-8").replace("</clip>", signature + "</clip>")
        self.xml.write_text(xml, encoding="utf-8")
        for bad in [payload[:-1], payload + b"x", payload[:-1] + b"\x00"]:
            self.audio.write_bytes(bad)
            with self.assertRaises(ValueError):
                importer.add_to_clip(self.clip)
            self.assertFalse(self.clip.markers)
        self.audio.write_bytes(payload)
        self.assertEqual(importer.add_to_clip(self.clip), (3, 0, 0))

    def test_inconsistent_audio_lengths_abort_import(self):
        self.prepare([2400, 4800])
        data = self.xml.read_text(encoding="utf-8").replace("480000 frames", "479999 frames", 1)
        self.xml.write_text(data, encoding="utf-8")
        with self.assertRaises(ValueError):
            importer.add_to_clip(self.clip)
        self.assertFalse(self.clip.markers)

    def test_coincident_source_marks_split_again_at_higher_fps(self):
        self.prepare([1800])
        # 34 and 50 milliseconds share frame 1 at 25 fps, but not at 60 fps.
        pair = ["1632:ffbf80:" + base64.b64encode("Авто".encode()).decode(),
                "2400:00ff00:" + base64.b64encode("Старт & стоп".encode()).decode()]
        signature = "<!--prorec group {}-->".format(" ".join(pair))
        xml = self.xml.read_text(encoding="utf-8").replace("1800", "2400")
        self.xml.write_text(xml.replace("</marker>", signature + "</marker>"), encoding="utf-8")
        at_25 = importer.load_points(self.audio, Fraction(25))
        self.assertEqual(list(at_25), [1])
        self.assertEqual(at_25[1][:2], ["Green", "Авто / Старт & стоп"])
        self.assertEqual(at_25[1][3], "prorec:2400/48000")
        self.clip.fps = 60
        self.assertEqual(importer.add_to_clip(self.clip), (2, 0, 0))
        self.assertEqual(self.clip.markers[2]["name"], "Авто")
        self.assertEqual(self.clip.markers[3]["name"], "Старт & стоп")
        self.assertEqual(importer.add_to_clip(self.clip), (0, 2, 0))


if __name__ == "__main__":
    unittest.main()
