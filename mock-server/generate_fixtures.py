"""Fixture generator and pure-Python PNG encoder for the MediaLib-VR Mock Sandbox.

Generates zero-leak, synthetic, playable MP4 test clips via ffmpeg, bilingual SRT
subtitles, and crisp poster/backdrop PNGs using only the Python standard library
(zlib + struct).
"""

from __future__ import annotations

import shutil
import struct
import subprocess
import zlib
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
FIXTURES_DIR = BASE_DIR / "fixtures"

SAMPLE_SRT_CONTENT = """1
00:00:00,200 --> 00:00:01,900
Welcome to MediaLib-VR Spatial Cinema
欢迎来到 MediaLib-VR 空间影院

2
00:00:02,050 --> 00:00:03,850
Zero-Leak Mock Sandbox — Subtitle Sync OK
零泄露本地沙盒 — 双语字幕同步正常
"""


def _png_chunk(chunk_type: bytes, data: bytes) -> bytes:
    """Build a single PNG chunk with length, type, payload, and CRC32."""
    crc = zlib.crc32(chunk_type + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + chunk_type + data + struct.pack(">I", crc)


def generate_png_bytes(
    width: int,
    height: int,
    primary_rgb: tuple[int, int, int],
    accent_rgb: tuple[int, int, int],
    style: str = "poster",
) -> bytes:
    """Generate a valid, crisp RGB PNG image using pure Python (zlib + struct).

    Produces a smooth vertical gradient with a subtle geometric accent band and
    clean border so posters and backdrops look distinct and legible in VR UI.
    """
    width = max(16, min(int(width), 1920))
    height = max(16, min(int(height), 1920))

    r1, g1, b1 = primary_rgb
    r2, g2, b2 = accent_rgb
    border_r = min(255, int(r2 * 1.15) + 20)
    border_g = min(255, int(g2 * 1.15) + 20)
    border_b = min(255, int(b2 * 1.15) + 20)
    border_px = max(2, min(width, height) // 48)

    band_top = int(height * (0.62 if style == "poster" else 0.70))
    band_bottom = int(height * (0.76 if style == "poster" else 0.82))
    accent_bar_x0 = int(width * 0.12)
    accent_bar_x1 = int(width * 0.88)

    border_row = b"\x00" + bytes([border_r, border_g, border_b]) * width
    scanlines = bytearray()

    denom = max(1, height - 1)
    for y in range(height):
        if y < border_px or y >= height - border_px:
            scanlines.extend(border_row)
            continue

        t = y / denom
        base_r = int(r1 + (r2 - r1) * t)
        base_g = int(g1 + (g2 - g1) * t)
        base_b = int(b1 + (b2 - b1) * t)

        row = bytearray(1 + width * 3)
        row[0] = 0  # Filter type 0 (None)

        if band_top <= y < band_bottom:
            hi_r = min(255, base_r + 36)
            hi_g = min(255, base_g + 36)
            hi_b = min(255, base_b + 36)
            left_px = bytes([border_r, border_g, border_b]) * border_px
            pre_bar = bytes([base_r, base_g, base_b]) * max(0, accent_bar_x0 - border_px)
            bar_px = bytes([hi_r, hi_g, hi_b]) * max(0, accent_bar_x1 - accent_bar_x0)
            post_bar = bytes([base_r, base_g, base_b]) * max(0, width - border_px - accent_bar_x1)
            right_px = bytes([border_r, border_g, border_b]) * border_px
            row[1:] = left_px + pre_bar + bar_px + post_bar + right_px
        else:
            inner_len = max(0, width - 2 * border_px)
            row[1:] = (
                bytes([border_r, border_g, border_b]) * border_px
                + bytes([base_r, base_g, base_b]) * inner_len
                + bytes([border_r, border_g, border_b]) * border_px
            )

        scanlines.extend(row)

    ihdr_data = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    idat_data = zlib.compress(bytes(scanlines), level=6)

    return (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr_data)
        + _png_chunk(b"IDAT", idat_data)
        + _png_chunk(b"IEND", b"")
    )


def _write_synthetic_mp4_stub(path: Path, tag: str, payload_size: int = 16384) -> None:
    """Write a deterministic ISO-BMFF MP4 stub for headless HTTP/Range tests without ffmpeg."""
    ftyp = b"\x00\x00\x00\x18ftypisom\x00\x00\x02\x00isommp41"
    seed = f"MediaLib-VR:{tag}:".encode("utf-8")
    payload = (seed * ((payload_size // len(seed)) + 1))[:payload_size]
    mdat = struct.pack(">I4s", 8 + len(payload), b"mdat") + payload
    path.write_bytes(ftyp + mdat)


def _run_ffmpeg(args: list[str]) -> None:
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg not found in PATH; install ffmpeg to generate MP4 fixtures.")
    cmd = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error", *args]
    subprocess.run(cmd, check=True)


def generate_video_fixtures(
    fixtures_dir: Path = FIXTURES_DIR,
    force: bool = False,
    allow_fallback: bool = False,
) -> dict[str, Path]:
    """Generate the 3 synthetic MP4 clips and bilingual SRT file into fixtures_dir."""
    fixtures_dir.mkdir(parents=True, exist_ok=True)

    outputs = {
        "2d": fixtures_dir / "sample_2d_1080p.mp4",
        "3d_sbs": fixtures_dir / "sample_3d_sbs.mp4",
        "vr180_sbs": fixtures_dir / "sample_vr180_sbs.mp4",
        "srt": fixtures_dir / "sample.srt",
    }

    has_ffmpeg = shutil.which("ffmpeg") is not None

    # 1. sample_2d_1080p.mp4 (1280x720, 4s, H.264 yuv420p + AAC 440Hz tone, testsrc2)
    if force or not outputs["2d"].exists():
        if not has_ffmpeg and allow_fallback:
            _write_synthetic_mp4_stub(outputs["2d"], "2d_1080p")
        else:
            _run_ffmpeg([
                "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=24:duration=4",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=4",
                "-c:v", "libx264", "-preset", "faster", "-crf", "28",
                "-pix_fmt", "yuv420p", "-profile:v", "main",
                "-c:a", "aac", "-b:a", "96k", "-ac", "2",
                "-movflags", "+faststart",
                "-shortest",
                str(outputs["2d"]),
            ])

    # 2. sample_3d_sbs.mp4 (1280x720, 4s, left blue / right red split + AAC tone)
    if force or not outputs["3d_sbs"].exists():
        if not has_ffmpeg and allow_fallback:
            _write_synthetic_mp4_stub(outputs["3d_sbs"], "3d_sbs")
        else:
            filter_complex = (
                "color=c=0x1D4ED8:s=640x720:r=24:d=4,drawgrid=w=80:h=80:t=2:c=white@0.45[left];"
                "color=c=0xDC2626:s=640x720:r=24:d=4,drawgrid=w=80:h=80:t=2:c=white@0.45[right];"
                "[left][right]hstack=inputs=2[v]"
            )
            _run_ffmpeg([
                "-filter_complex", filter_complex,
                "-f", "lavfi", "-i", "sine=frequency=523:sample_rate=48000:duration=4",
                "-map", "[v]", "-map", "0:a",
                "-c:v", "libx264", "-preset", "faster", "-crf", "26",
                "-pix_fmt", "yuv420p", "-profile:v", "main",
                "-c:a", "aac", "-b:a", "96k", "-ac", "2",
                "-movflags", "+faststart",
                "-shortest",
                str(outputs["3d_sbs"]),
            ])

    # 3. sample_vr180_sbs.mp4 (1280x640, 4s, side-by-side equirectangular grid pattern + AAC tone)
    if force or not outputs["vr180_sbs"].exists():
        if not has_ffmpeg and allow_fallback:
            _write_synthetic_mp4_stub(outputs["vr180_sbs"], "vr180_sbs")
        else:
            filter_complex = (
                "color=c=0x0F766E:s=640x640:r=24:d=4,"
                "drawgrid=w=64:h=64:t=2:c=0xE2E8F0@0.75,"
                "drawbox=x=0:y=316:w=640:h=8:color=0xFACC15@0.9:t=fill[left];"
                "color=c=0x6D28D9:s=640x640:r=24:d=4,"
                "drawgrid=w=64:h=64:t=2:c=0xE2E8F0@0.75,"
                "drawbox=x=0:y=316:w=640:h=8:color=0xFACC15@0.9:t=fill[right];"
                "[left][right]hstack=inputs=2[v]"
            )
            _run_ffmpeg([
                "-filter_complex", filter_complex,
                "-f", "lavfi", "-i", "sine=frequency=659:sample_rate=48000:duration=4",
                "-map", "[v]", "-map", "0:a",
                "-c:v", "libx264", "-preset", "faster", "-crf", "26",
                "-pix_fmt", "yuv420p", "-profile:v", "main",
                "-c:a", "aac", "-b:a", "96k", "-ac", "2",
                "-movflags", "+faststart",
                "-shortest",
                str(outputs["vr180_sbs"]),
            ])

    # 4. sample.srt
    if force or not outputs["srt"].exists():
        outputs["srt"].write_text(SAMPLE_SRT_CONTENT, encoding="utf-8")

    return outputs


def main() -> None:
    outputs = generate_video_fixtures(force=True)
    for key, path in outputs.items():
        size = path.stat().st_size
        print(f"[OK] {key:10s} -> {path.name} ({size:,} bytes)")


if __name__ == "__main__":
    main()
