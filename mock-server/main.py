"""MediaLib-VR Zero-Leak Local Mock Sandbox.

Implements three mock protocols in a single FastAPI application:
  1. Mock Emby REST API (Auth, Views, Items, Seasons/Episodes, PNG Images,
     PlaybackInfo, External SRT Subtitles, Playback Progress persistence).
  2. Mock 302 STRM & UA Verification Chain (/Videos/{id}/stream -> 302 ->
     /cdn/stream/{token} with UA check, 403 expiry toggle, auth-header leak
     rejection, and RFC 9110 HTTP Byte-Range 206 streaming).
  3. Mock WebDAV Service (/webdav/...) with PROPFIND XML multistatus, standard
     directory layout (.nfo, poster.png, .srt), VR180 clips, and messy anime
     filenames for scraper testing.
"""

from __future__ import annotations

import copy
import email.utils
import hashlib
import re
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from functools import lru_cache
from pathlib import Path
from typing import Any
from urllib.parse import quote, unquote, urlencode
from xml.sax.saxutils import escape as xml_escape

from fastapi import FastAPI, HTTPException, Query, Request, Response
from fastapi.responses import JSONResponse
from pydantic import BaseModel

from generate_fixtures import FIXTURES_DIR, SAMPLE_SRT_CONTENT, generate_png_bytes, generate_video_fixtures

# ---------------------------------------------------------------------------
# Constants & Runtime State
# ---------------------------------------------------------------------------

SERVER_ID = "mock-emby-server-001"
SERVER_NAME = "MediaLib-VR Zero-Leak Sandbox"
DEFAULT_USER_ID = "user-mock-001"
DEFAULT_ACCESS_TOKEN = "mock-token-zero-leak-001"
TICKS_PER_SECOND = 10_000_000
LAST_MODIFIED_HTTP = email.utils.formatdate(1735689600, usegmt=True)  # 2025-01-01 GMT


@dataclass
class AdminConfig:
    expire_cdn_links: bool = False
    expected_ua: str | None = None
    strict_no_auth: bool = False


class AdminConfigUpdate(BaseModel):
    expire_cdn_links: bool | None = None
    expected_ua: str | None = None
    strict_no_auth: bool | None = None


class ToggleExpireRequest(BaseModel):
    expired: bool | None = None


# ---------------------------------------------------------------------------
# Rich Zero-Leak Mock Catalog (21 top-level items + 15 TV episodes = 36 items)
# ---------------------------------------------------------------------------

VIEWS: list[dict[str, Any]] = [
    {
        "Id": "view-movies",
        "Name": "Movies",
        "ServerId": SERVER_ID,
        "Type": "CollectionFolder",
        "CollectionType": "movies",
        "IsFolder": True,
    },
    {
        "Id": "view-tv",
        "Name": "TV Shows",
        "ServerId": SERVER_ID,
        "Type": "CollectionFolder",
        "CollectionType": "tvshows",
        "IsFolder": True,
    },
    {
        "Id": "view-vr",
        "Name": "VR Theater",
        "ServerId": SERVER_ID,
        "Type": "CollectionFolder",
        "CollectionType": "movies",
        "IsFolder": True,
    },
]

# Color palettes (primary_rgb, accent_rgb) for deterministic pure-Python PNGs
_PALETTES: list[tuple[tuple[int, int, int], tuple[int, int, int]]] = [
    ((18, 36, 74), (56, 130, 214)),
    ((46, 16, 68), (192, 64, 152)),
    ((12, 64, 72), (34, 184, 166)),
    ((72, 24, 24), (214, 96, 56)),
    ((22, 48, 36), (78, 172, 108)),
    ((34, 34, 58), (132, 112, 224)),
    ((64, 42, 16), (222, 164, 52)),
    ((20, 52, 82), (96, 194, 232)),
]


def _make_item(
    *,
    item_id: str,
    name: str,
    item_type: str,
    parent_id: str,
    year: int,
    rating: float,
    genres: list[str],
    overview: str,
    path: str,
    fixture: str | None = "sample_2d_1080p.mp4",
    runtime_seconds: int = 4,
    position_ticks: int = 0,
    played: bool = False,
    date_created: str = "2025-01-15T12:00:00.0000000Z",
    extra: dict[str, Any] | None = None,
) -> dict[str, Any]:
    item: dict[str, Any] = {
        "Id": item_id,
        "ServerId": SERVER_ID,
        "Name": name,
        "OriginalTitle": name,
        "SortName": name.lower(),
        "Type": item_type,
        "ParentId": parent_id,
        "MediaType": "Video" if item_type in {"Movie", "Episode"} else None,
        "IsFolder": item_type in {"Series", "Season"},
        "ProductionYear": year,
        "CommunityRating": rating,
        "Genres": genres,
        "Overview": overview,
        "Path": path,
        "DateCreated": date_created,
        "RunTimeTicks": runtime_seconds * TICKS_PER_SECOND if fixture else None,
        "PrimaryImageAspectRatio": 0.6667,
        "ImageTags": {"Primary": f"tag-primary-{item_id}"},
        "BackdropImageTags": [f"tag-backdrop-{item_id}"],
        "UserData": {
            "PlaybackPositionTicks": position_ticks,
            "PlayCount": 1 if played else 0,
            "IsFavorite": False,
            "Played": played,
            "LastPlayedDate": "2025-02-01T20:00:00.0000000Z" if (position_ticks > 0 or played) else None,
        },
        "_fixture": fixture,
    }
    if extra:
        item.update(extra)
    return item


def _build_initial_catalog() -> dict[str, dict[str, Any]]:
    items: list[dict[str, Any]] = [
        # --- Movies (9 items) ---
        _make_item(
            item_id="movie-001",
            name="Orbital Horizon",
            item_type="Movie",
            parent_id="view-movies",
            year=2024,
            rating=8.6,
            genres=["Sci-Fi", "Adventure"],
            overview="A deep-space cartographer charts an anomalous wormhole ring at the edge of the Kuiper Belt.",
            path="/media/Movies/Orbital Horizon (2024)/Orbital Horizon (2024).mp4",
            fixture="sample_2d_1080p.mp4",
            position_ticks=15_000_000,
            date_created="2025-02-10T10:00:00Z",
        ),
        _make_item(
            item_id="movie-002",
            name="Neon Rain Over Neo-Kyoto",
            item_type="Movie",
            parent_id="view-movies",
            year=2023,
            rating=8.2,
            genres=["Cyberpunk", "Thriller"],
            overview="During an endless monsoon, an acoustic archivist uncovers encrypted memories hidden in street broadcasts.",
            path="/media/Movies/Neon Rain Over Neo-Kyoto (2023)/Neon.Rain.2023.2160p.HEVC.mp4",
            fixture="sample_2d_1080p.mp4",
            date_created="2025-02-09T10:00:00Z",
        ),
        _make_item(
            item_id="movie-003",
            name="Depths of Europa 3D",
            item_type="Movie",
            parent_id="view-movies",
            year=2024,
            rating=8.4,
            genres=["Sci-Fi", "Documentary"],
            overview="Stereoscopic expedition beneath the fractured ice shell of Jupiter's ocean moon.",
            path="/media/Movies/Depths of Europa (2024)/Depths.of.Europa.2024.3D.SBS.1080p.mp4",
            fixture="sample_3d_sbs.mp4",
            date_created="2025-02-08T10:00:00Z",
        ),
        _make_item(
            item_id="movie-004",
            name="The Glass Observatory",
            item_type="Movie",
            parent_id="view-movies",
            year=2022,
            rating=7.9,
            genres=["Mystery", "Drama"],
            overview="An astronomer inherits a coastal dome whose antique lenses reveal events twelve hours ahead.",
            path="/media/Movies/The Glass Observatory (2022)/The.Glass.Observatory.2022.1080p.mp4",
            fixture="sample_2d_1080p.mp4",
            date_created="2025-02-07T10:00:00Z",
        ),
        _make_item(
            item_id="movie-005",
            name="Alpine Summit 3D",
            item_type="Movie",
            parent_id="view-movies",
            year=2021,
            rating=8.1,
            genres=["Documentary", "Adventure"],
            overview="A stereoscopic winter traverse across granite ridges and high-altitude glaciers.",
            path="/media/Movies/Alpine Summit (2021)/Alpine.Summit.2021.HSBS.mp4",
            fixture="sample_3d_sbs.mp4",
            date_created="2025-02-06T10:00:00Z",
        ),
        _make_item(
            item_id="movie-006",
            name="Silent Meridian",
            item_type="Movie",
            parent_id="view-movies",
            year=2025,
            rating=8.8,
            genres=["Sci-Fi", "Mystery"],
            overview="When global radio silence sweeps across the Pacific, a lighthouse operator decodes an optical beacon.",
            path="/media/Movies/Silent Meridian (2025)/Silent.Meridian.2025.mp4",
            fixture="sample_2d_1080p.mp4",
            date_created="2025-02-12T10:00:00Z",
        ),
        _make_item(
            item_id="movie-007",
            name="Clockwork Harbor",
            item_type="Movie",
            parent_id="view-movies",
            year=2020,
            rating=8.5,
            genres=["Animation", "Fantasy"],
            overview="A young horologist restores the tidal gears that keep a floating port city synchronized with the moon.",
            path="/media/Movies/Clockwork Harbor (2020)/Clockwork.Harbor.2020.mp4",
            fixture="sample_2d_1080p.mp4",
            played=True,
            date_created="2025-02-05T10:00:00Z",
        ),
        _make_item(
            item_id="movie-008",
            name="Crimson Canyon 3D",
            item_type="Movie",
            parent_id="view-movies",
            year=2023,
            rating=7.7,
            genres=["Action", "Adventure"],
            overview="Glider pilots race through towering sandstone mesas captured in top-and-bottom 3D.",
            path="/media/Movies/Crimson Canyon (2023)/Crimson.Canyon.2023.3D.TAB.mp4",
            fixture="sample_3d_sbs.mp4",
            date_created="2025-02-04T10:00:00Z",
        ),
        _make_item(
            item_id="movie-009",
            name="Starlight Sonata",
            item_type="Movie",
            parent_id="view-movies",
            year=2024,
            rating=8.3,
            genres=["Music", "Drama"],
            overview="Two rival cellists collaborate to score a live planetarium performance for an orbital broadcast.",
            path="/media/Movies/Starlight Sonata (2024)/Starlight.Sonata.2024.mp4",
            fixture="sample_2d_1080p.mp4",
            position_ticks=20_000_000,
            date_created="2025-02-03T10:00:00Z",
        ),
        # --- TV Shows (5 Series) ---
        _make_item(
            item_id="series-001",
            name="Chronicles of Helios",
            item_type="Series",
            parent_id="view-tv",
            year=2023,
            rating=8.9,
            genres=["Sci-Fi", "Drama"],
            overview="Engineers aboard the solar relay station Helios navigate political intrigue and coronal storms.",
            path="/media/TV Shows/Chronicles of Helios",
            fixture=None,
            date_created="2025-02-11T10:00:00Z",
        ),
        _make_item(
            item_id="series-002",
            name="Harbor Detective Bureau",
            item_type="Series",
            parent_id="view-tv",
            year=2022,
            rating=8.4,
            genres=["Crime", "Mystery"],
            overview="A sharp maritime investigator solves maritime smuggling mysteries in a fog-shrouded port.",
            path="/media/TV Shows/Harbor Detective Bureau",
            fixture=None,
            date_created="2025-02-02T10:00:00Z",
        ),
        _make_item(
            item_id="series-003",
            name="Mecha Atelier: Zero",
            item_type="Series",
            parent_id="view-tv",
            year=2024,
            rating=8.7,
            genres=["Animation", "Sci-Fi"],
            overview="Apprentice mechanics rebuild salvaged orbital frames in an underground desert workshop.",
            path="/media/TV Shows/Mecha Atelier Zero",
            fixture=None,
            date_created="2025-02-01T10:00:00Z",
        ),
        _make_item(
            item_id="series-004",
            name="Kitchens of the Silk Road",
            item_type="Series",
            parent_id="view-tv",
            year=2021,
            rating=8.6,
            genres=["Documentary", "Food"],
            overview="A culinary travelogue tracing spice routes, hand-pulled noodles, and clay ovens across Eurasia.",
            path="/media/TV Shows/Kitchens of the Silk Road",
            fixture=None,
            date_created="2025-01-28T10:00:00Z",
        ),
        _make_item(
            item_id="series-005",
            name="Quantum Signal",
            item_type="Series",
            parent_id="view-tv",
            year=2025,
            rating=8.5,
            genres=["Thriller", "Sci-Fi"],
            overview="A cryptographic researcher intercepts entangled packets arriving from an unbuilt satellite.",
            path="/media/TV Shows/Quantum Signal",
            fixture=None,
            date_created="2025-02-13T10:00:00Z",
        ),
        # --- VR Theater (7 VR180 / VR360 / 3D-SBS items) ---
        _make_item(
            item_id="vr-001",
            name="Kyoto Bamboo Walk VR180",
            item_type="Movie",
            parent_id="view-vr",
            year=2024,
            rating=9.0,
            genres=["VR180", "Travel"],
            overview="Stereoscopic 180-degree morning stroll through sunlit bamboo groves with spatial ambient sound.",
            path="/media/VR Theater/Kyoto_Bamboo_Walk_180_180x180_3dh.mp4",
            fixture="sample_vr180_sbs.mp4",
            date_created="2025-02-14T10:00:00Z",
        ),
        _make_item(
            item_id="vr-002",
            name="Aurora Borealis VR180 SBS",
            item_type="Movie",
            parent_id="view-vr",
            year=2024,
            rating=9.1,
            genres=["VR180", "Nature"],
            overview="Emerald northern lights dancing across the Arctic sky captured in wide-field stereoscopic VR180.",
            path="/media/VR Theater/Aurora_Borealis_2024_180_SBS.mp4",
            fixture="sample_vr180_sbs.mp4",
            date_created="2025-02-13T12:00:00Z",
        ),
        _make_item(
            item_id="vr-003",
            name="Coral Reef Dive VR180",
            item_type="Movie",
            parent_id="view-vr",
            year=2023,
            rating=8.7,
            genres=["VR180", "Documentary"],
            overview="Immerse yourself alongside manta rays and luminous coral gardens in crisp VR180 stereo.",
            path="/media/VR Theater/Coral_Reef_Dive_VR180_SBS.mp4",
            fixture="sample_vr180_sbs.mp4",
            date_created="2025-02-12T12:00:00Z",
        ),
        _make_item(
            item_id="vr-004",
            name="ISS Cupola Orbit VR360",
            item_type="Movie",
            parent_id="view-vr",
            year=2024,
            rating=8.9,
            genres=["VR360", "Space"],
            overview="Full 360-degree equirectangular view of Earth's curved horizon from low Earth orbit.",
            path="/media/VR Theater/ISS_Cupola_Orbit_360.mp4",
            fixture="sample_vr180_sbs.mp4",
            date_created="2025-02-11T12:00:00Z",
        ),
        _make_item(
            item_id="vr-005",
            name="Patagonia Glaciers VR360 TB",
            item_type="Movie",
            parent_id="view-vr",
            year=2023,
            rating=8.5,
            genres=["VR360", "Nature"],
            overview="Top-bottom stereoscopic 360 flight over turquoise glacial lakes and granite spires.",
            path="/media/VR Theater/Patagonia_Glaciers_360_TB.mp4",
            fixture="sample_vr180_sbs.mp4",
            date_created="2025-02-10T12:00:00Z",
        ),
        _make_item(
            item_id="vr-006",
            name="Tokyo Rooftop Night VR180 TB",
            item_type="Movie",
            parent_id="view-vr",
            year=2024,
            rating=8.6,
            genres=["VR180", "Cityscape"],
            overview="Over-under VR180 twilight panorama over glowing city skylines and distant rail lines.",
            path="/media/VR Theater/Tokyo_Rooftop_Night_180_TB.mp4",
            fixture="sample_vr180_sbs.mp4",
            date_created="2025-02-09T12:00:00Z",
        ),
        _make_item(
            item_id="vr-007",
            name="Grand Canyon Flight 3D SBS",
            item_type="Movie",
            parent_id="view-vr",
            year=2022,
            rating=8.3,
            genres=["3D", "Travel"],
            overview="Side-by-side 3D helicopter flight weaving along red rock amphitheaters at golden hour.",
            path="/media/VR Theater/Grand_Canyon_Flight_3D.SBS.mp4",
            fixture="sample_3d_sbs.mp4",
            date_created="2025-02-08T12:00:00Z",
        ),
    ]

    # --- Seasons & Episodes for TV Shows ---
    series_defs = [
        ("series-001", "Chronicles of Helios", [
            (1, [
                ("Ignition Sequence", "The crew activates Helios Array Sector 7 during an unexpected flare.", 12_000_000),
                ("Lagrange Drift", "A drifting supply pod threatens the outer solar mirror calibration.", 0),
                ("Corona Shadow", "Emergency shielding forces the crew into the lower core deck.", 0),
            ]),
            (2, [
                ("Perihelion", "One year later, a new relay commander arrives with sealed orders.", 0),
                ("Solar Wind", "Telemetry anomalies hint at a hidden mirror beyond Mercury.", 0),
            ]),
        ]),
        ("series-002", "Harbor Detective Bureau", [
            (1, [
                ("Foghorn at Pier 9", "An empty cargo vessel drifts into dock with its logbook torn out.", 0),
                ("Tide Table Cipher", "A retired lighthouse keeper leaves a coded maritime chart.", 0),
                ("The Brass Sextant", "The final clue leads to an abandoned drydock.", 0),
            ]),
        ]),
        ("series-003", "Mecha Atelier: Zero", [
            (1, [
                ("Frame Zero Awakens", "An apprentice activates a century-old hydraulic core.", 0),
                ("Sandstorm Trials", "Field calibration goes awry during a desert gale.", 0),
                ("Orbital Tether", "The workshop races to finish heat-shield plating before launch.", 0),
            ]),
        ]),
        ("series-004", "Kitchens of the Silk Road", [
            (1, [
                ("Saffron & Steam", "Exploring stone mills and fragrant rice dishes in mountain valleys.", 0),
                ("Noodles of Dunhuang", "Master artisans stretch wheat dough into gossamer strands.", 0),
            ]),
        ]),
        ("series-005", "Quantum Signal", [
            (1, [
                ("Entangled Packet", "An impossible timestamp appears inside a cleanroom telemetry log.", 0),
                ("Phase Lock", "The team builds a tabletop receiver to test the next burst.", 0),
            ]),
        ]),
    ]

    for series_id, series_name, seasons in series_defs:
        for season_num, episodes in seasons:
            season_id = f"{series_id}-s{season_num:02d}"
            items.append(
                _make_item(
                    item_id=season_id,
                    name=f"Season {season_num}",
                    item_type="Season",
                    parent_id=series_id,
                    year=2023 + season_num - 1,
                    rating=8.5,
                    genres=["Series"],
                    overview=f"{series_name} — Season {season_num}",
                    path=f"/media/TV Shows/{series_name}/Season {season_num:02d}",
                    fixture=None,
                    extra={
                        "SeriesId": series_id,
                        "SeriesName": series_name,
                        "IndexNumber": season_num,
                    },
                )
            )
            for ep_num, (ep_title, ep_overview, pos_ticks) in enumerate(episodes, start=1):
                ep_id = f"{series_id}-s{season_num:02d}e{ep_num:02d}"
                items.append(
                    _make_item(
                        item_id=ep_id,
                        name=ep_title,
                        item_type="Episode",
                        parent_id=season_id,
                        year=2023 + season_num - 1,
                        rating=8.5,
                        genres=["Episode"],
                        overview=ep_overview,
                        path=f"/media/TV Shows/{series_name}/Season {season_num:02d}/{series_name.replace(' ', '.')}.S{season_num:02d}E{ep_num:02d}.mp4",
                        fixture="sample_2d_1080p.mp4",
                        position_ticks=pos_ticks,
                        extra={
                            "SeriesId": series_id,
                            "SeriesName": series_name,
                            "SeasonId": season_id,
                            "SeasonName": f"Season {season_num}",
                            "ParentIndexNumber": season_num,
                            "IndexNumber": ep_num,
                        },
                    )
                )

    return {item["Id"]: item for item in items}


# ---------------------------------------------------------------------------
# Mock WebDAV Virtual Tree (standard layout + VR180 + messy anime filenames)
# ---------------------------------------------------------------------------

@dataclass
class DavNode:
    name: str
    is_dir: bool
    children: dict[str, "DavNode"] = field(default_factory=dict)
    content_type: str = "application/octet-stream"
    fixture_name: str | None = None
    inline_bytes: bytes | None = None
    png_seed: tuple[tuple[int, int, int], tuple[int, int, int], str] | None = None

    def get_bytes(self) -> bytes:
        if self.inline_bytes is not None:
            return self.inline_bytes
        if self.png_seed is not None:
            c1, c2, style = self.png_seed
            w, h = (342, 513) if style == "poster" else (640, 360)
            return _cached_png(w, h, c1, c2, style)
        if self.fixture_name is not None:
            p = _ensure_fixture(self.fixture_name)
            return p.read_bytes()
        return b""

    def get_size(self) -> int:
        if self.is_dir:
            return 0
        if self.fixture_name is not None:
            return _ensure_fixture(self.fixture_name).stat().st_size
        return len(self.get_bytes())


def _nfo_movie(title: str, year: int, tmdbid: int, rating: float, plot: str, genres: list[str]) -> bytes:
    genre_xml = "\n".join(f"  <genre>{xml_escape(g)}</genre>" for g in genres)
    xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        "<movie>\n"
        f"  <title>{xml_escape(title)}</title>\n"
        f"  <originaltitle>{xml_escape(title)}</originaltitle>\n"
        f"  <year>{year}</year>\n"
        f"  <rating>{rating}</rating>\n"
        f"  <tmdbid>{tmdbid}</tmdbid>\n"
        f"  <plot>{xml_escape(plot)}</plot>\n"
        f"{genre_xml}\n"
        "</movie>\n"
    )
    return xml.encode("utf-8")


def _nfo_tvshow(title: str, year: int, tmdbid: int, plot: str) -> bytes:
    xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        "<tvshow>\n"
        f"  <title>{xml_escape(title)}</title>\n"
        f"  <year>{year}</year>\n"
        f"  <tmdbid>{tmdbid}</tmdbid>\n"
        f"  <plot>{xml_escape(plot)}</plot>\n"
        "</tvshow>\n"
    )
    return xml.encode("utf-8")


def _nfo_episode(title: str, season: int, episode: int, plot: str) -> bytes:
    xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        "<episodedetails>\n"
        f"  <title>{xml_escape(title)}</title>\n"
        f"  <season>{season}</season>\n"
        f"  <episode>{episode}</episode>\n"
        f"  <plot>{xml_escape(plot)}</plot>\n"
        "</episodedetails>\n"
    )
    return xml.encode("utf-8")


def _build_webdav_tree() -> DavNode:
    def dir_node(name: str, items: list[DavNode]) -> DavNode:
        return DavNode(name=name, is_dir=True, children={c.name: c for c in items})

    def video_node(name: str, fixture: str, mime: str = "video/mp4") -> DavNode:
        return DavNode(name=name, is_dir=False, content_type=mime, fixture_name=fixture)

    def bytes_node(name: str, data: bytes, mime: str) -> DavNode:
        return DavNode(name=name, is_dir=False, content_type=mime, inline_bytes=data)

    def png_node(name: str, c1: tuple[int, int, int], c2: tuple[int, int, int], style: str) -> DavNode:
        return DavNode(name=name, is_dir=False, content_type="image/png", png_seed=(c1, c2, style))

    srt_bytes = SAMPLE_SRT_CONTENT.encode("utf-8")

    return dir_node(
        "",
        [
            dir_node(
                "Movies",
                [
                    dir_node(
                        "Orbital Horizon (2024)",
                        [
                            video_node("Orbital Horizon (2024).mp4", "sample_2d_1080p.mp4"),
                            bytes_node(
                                "Orbital Horizon (2024).nfo",
                                _nfo_movie(
                                    "Orbital Horizon",
                                    2024,
                                    900101,
                                    8.6,
                                    "A deep-space cartographer charts an anomalous wormhole ring.",
                                    ["Sci-Fi", "Adventure"],
                                ),
                                "application/xml; charset=utf-8",
                            ),
                            bytes_node("Orbital Horizon (2024).srt", srt_bytes, "application/x-subrip; charset=utf-8"),
                            png_node("poster.png", (18, 36, 74), (56, 130, 214), "poster"),
                            png_node("fanart.png", (18, 36, 74), (56, 130, 214), "backdrop"),
                        ],
                    ),
                    dir_node(
                        "Depths of Europa (2024)",
                        [
                            video_node("Depths.of.Europa.2024.3D.SBS.1080p.mp4", "sample_3d_sbs.mp4"),
                            bytes_node(
                                "Depths.of.Europa.2024.3D.SBS.1080p.nfo",
                                _nfo_movie(
                                    "Depths of Europa 3D",
                                    2024,
                                    900103,
                                    8.4,
                                    "Stereoscopic expedition beneath the ice shell of Europa.",
                                    ["Sci-Fi", "Documentary"],
                                ),
                                "application/xml; charset=utf-8",
                            ),
                            png_node("poster.png", (12, 64, 72), (34, 184, 166), "poster"),
                        ],
                    ),
                ],
            ),
            dir_node(
                "TV Shows",
                [
                    dir_node(
                        "Chronicles of Helios",
                        [
                            bytes_node(
                                "tvshow.nfo",
                                _nfo_tvshow(
                                    "Chronicles of Helios",
                                    2023,
                                    900201,
                                    "Engineers aboard the solar relay station Helios navigate coronal storms.",
                                ),
                                "application/xml; charset=utf-8",
                            ),
                            png_node("poster.png", (72, 24, 24), (214, 96, 56), "poster"),
                            dir_node(
                                "Season 01",
                                [
                                    video_node("Chronicles.of.Helios.S01E01.mp4", "sample_2d_1080p.mp4"),
                                    bytes_node(
                                        "Chronicles.of.Helios.S01E01.nfo",
                                        _nfo_episode("Ignition Sequence", 1, 1, "Activation of Helios Array Sector 7."),
                                        "application/xml; charset=utf-8",
                                    ),
                                    bytes_node(
                                        "Chronicles.of.Helios.S01E01.srt",
                                        srt_bytes,
                                        "application/x-subrip; charset=utf-8",
                                    ),
                                    video_node("Chronicles.of.Helios.S01E02.mp4", "sample_2d_1080p.mp4"),
                                    bytes_node(
                                        "Chronicles.of.Helios.S01E02.nfo",
                                        _nfo_episode("Lagrange Drift", 1, 2, "A drifting pod threatens mirror alignment."),
                                        "application/xml; charset=utf-8",
                                    ),
                                ],
                            ),
                        ],
                    ),
                ],
            ),
            dir_node(
                "VR180",
                [
                    video_node("Kyoto_Bamboo_Walk_180_180x180_3dh.mp4", "sample_vr180_sbs.mp4"),
                    video_node("Aurora_Borealis_2024_180_SBS.mp4", "sample_vr180_sbs.mp4"),
                    video_node("ISS_Cupola_Orbit_360.mp4", "sample_vr180_sbs.mp4"),
                ],
            ),
            dir_node(
                "Anime",
                [
                    video_node("[MockSub] 星际旅人 - 01 [1080p HEVC 10bit].mkv", "sample_2d_1080p.mp4", "video/x-matroska"),
                    video_node(
                        "[ZeroTeam][Mecha Atelier Zero][02][BDRip][1920x1080][CHS_JPN].mp4",
                        "sample_2d_1080p.mp4",
                    ),
                    video_node(
                        "【幻樱字幕组】【苍穹之翼】【03话】【GB_MP4】【1080P】.mp4",
                        "sample_2d_1080p.mp4",
                    ),
                ],
            ),
        ],
    )


# ---------------------------------------------------------------------------
# Helpers (Fixtures, PNG Cache, HTTP Range, Formatting)
# ---------------------------------------------------------------------------

def _ensure_fixture(filename: str) -> Path:
    path = FIXTURES_DIR / filename
    if not path.exists():
        generate_video_fixtures(FIXTURES_DIR, force=False)
    if not path.exists():
        raise HTTPException(status_code=500, detail=f"Fixture missing: {filename}")
    return path


@lru_cache(maxsize=256)
def _cached_png(
    width: int,
    height: int,
    c1: tuple[int, int, int],
    c2: tuple[int, int, int],
    style: str,
) -> bytes:
    return generate_png_bytes(width, height, c1, c2, style=style)


def _palette_for_item(item_id: str) -> tuple[tuple[int, int, int], tuple[int, int, int]]:
    digest = hashlib.sha256(item_id.encode("utf-8")).digest()
    return _PALETTES[digest[0] % len(_PALETTES)]


def _public_item(item: dict[str, Any]) -> dict[str, Any]:
    return {k: copy.deepcopy(v) for k, v in item.items() if not k.startswith("_")}


_RANGE_RE = re.compile(r"^bytes=(\d*)-(\d*)$")


def _parse_byte_range(range_header: str, file_size: int) -> tuple[int, int] | None:
    """Parse a single RFC 9110 HTTP byte range header. Returns (start, end) inclusive or None."""
    if file_size <= 0:
        return None
    match = _RANGE_RE.match(range_header.strip())
    if not match:
        return None
    start_s, end_s = match.group(1), match.group(2)
    if not start_s and not end_s:
        return None

    if not start_s:
        # Suffix range: bytes=-N
        suffix = int(end_s)
        if suffix <= 0:
            return None
        start = max(0, file_size - suffix)
        end = file_size - 1
    else:
        start = int(start_s)
        end = int(end_s) if end_s else file_size - 1
        if start >= file_size:
            return None
        end = min(end, file_size - 1)
        if start > end:
            return None

    return start, end


def _serve_file_with_range(
    path: Path,
    media_type: str,
    range_header: str | None,
    head_only: bool = False,
) -> Response:
    file_size = path.stat().st_size

    if not range_header:
        body = b"" if head_only else path.read_bytes()
        return Response(
            content=body,
            status_code=200,
            media_type=media_type,
            headers={
                "Accept-Ranges": "bytes",
                "Content-Length": str(file_size),
            },
        )

    parsed = _parse_byte_range(range_header, file_size)
    if parsed is None:
        return Response(
            content=b"",
            status_code=416,
            headers={
                "Accept-Ranges": "bytes",
                "Content-Range": f"bytes */{file_size}",
            },
        )

    start, end = parsed
    length = end - start + 1
    if head_only:
        chunk = b""
    else:
        with path.open("rb") as f:
            f.seek(start)
            chunk = f.read(length)

    return Response(
        content=chunk,
        status_code=206,
        media_type=media_type,
        headers={
            "Accept-Ranges": "bytes",
            "Content-Range": f"bytes {start}-{end}/{file_size}",
            "Content-Length": str(length),
        },
    )


def _truthy(val: str | None) -> bool:
    if val is None:
        return False
    return val.strip().lower() in {"1", "true", "yes", "on"}


# ---------------------------------------------------------------------------
# FastAPI App & Mutable State Container
# ---------------------------------------------------------------------------

app = FastAPI(
    title="MediaLib-VR Mock Sandbox",
    version="0.1.0",
    description="Zero-Leak local Mock Emby + 302 STRM/UA + WebDAV test server",
)

CATALOG: dict[str, dict[str, Any]] = _build_initial_catalog()
ADMIN_CONFIG = AdminConfig()
WEBDAV_ROOT = _build_webdav_tree()


def reset_state() -> None:
    global CATALOG, ADMIN_CONFIG
    CATALOG = _build_initial_catalog()
    ADMIN_CONFIG = AdminConfig()


# ---------------------------------------------------------------------------
# Health & Admin Control Endpoints
# ---------------------------------------------------------------------------

@app.get("/health")
def health() -> dict[str, Any]:
    return {"status": "ok", "serverId": SERVER_ID, "items": len(CATALOG)}


@app.get("/System/Info/Public")
def system_info_public() -> dict[str, Any]:
    return {
        "LocalAddress": "http://127.0.0.1:8096",
        "ServerName": SERVER_NAME,
        "Version": "4.8.10.0-mock",
        "Id": SERVER_ID,
    }


@app.get("/admin/config")
def get_admin_config() -> dict[str, Any]:
    return {
        "expire_cdn_links": ADMIN_CONFIG.expire_cdn_links,
        "expected_ua": ADMIN_CONFIG.expected_ua,
        "strict_no_auth": ADMIN_CONFIG.strict_no_auth,
    }


@app.post("/admin/config")
def update_admin_config(payload: AdminConfigUpdate) -> dict[str, Any]:
    data = payload.model_dump(exclude_unset=True)
    if "expire_cdn_links" in data and data["expire_cdn_links"] is not None:
        ADMIN_CONFIG.expire_cdn_links = data["expire_cdn_links"]
    if "expected_ua" in data:
        ADMIN_CONFIG.expected_ua = data["expected_ua"] or None
    if "strict_no_auth" in data and data["strict_no_auth"] is not None:
        ADMIN_CONFIG.strict_no_auth = data["strict_no_auth"]
    return get_admin_config()


@app.post("/admin/toggle-expire")
def toggle_expire(payload: ToggleExpireRequest | None = None) -> dict[str, Any]:
    if payload is not None and payload.expired is not None:
        ADMIN_CONFIG.expire_cdn_links = payload.expired
    else:
        ADMIN_CONFIG.expire_cdn_links = not ADMIN_CONFIG.expire_cdn_links
    return get_admin_config()


@app.post("/admin/reset")
def admin_reset() -> dict[str, Any]:
    reset_state()
    return {"reset": True, **get_admin_config()}


# ---------------------------------------------------------------------------
# 1. Mock Emby API
# ---------------------------------------------------------------------------

@app.post("/Users/AuthenticateByName")
async def authenticate_by_name(request: Request) -> dict[str, Any]:
    try:
        body = await request.json()
    except Exception:
        body = {}

    username = (body.get("Username") or body.get("username") or "").strip()
    pw = body.get("Pw") if "Pw" in body else body.get("Password", "")
    if not username or pw == "__invalid__":
        raise HTTPException(status_code=401, detail="Invalid username or password")

    return {
        "User": {
            "Name": username,
            "ServerId": SERVER_ID,
            "Id": DEFAULT_USER_ID,
            "HasPassword": bool(pw),
            "Policy": {"IsAdministrator": False},
        },
        "SessionInfo": {
            "Id": "session-mock-001",
            "UserId": DEFAULT_USER_ID,
            "UserName": username,
        },
        "AccessToken": DEFAULT_ACCESS_TOKEN,
        "ServerId": SERVER_ID,
    }


@app.get("/Users/{user_id}/Views")
def get_user_views(user_id: str) -> dict[str, Any]:
    return {
        "Items": copy.deepcopy(VIEWS),
        "TotalRecordCount": len(VIEWS),
    }


@app.get("/Users/{user_id}/Items")
def get_user_items(
    user_id: str,
    ParentId: str | None = Query(default=None),
    StartIndex: int = Query(default=0, ge=0),
    Limit: int | None = Query(default=None, ge=1),
    SearchTerm: str | None = Query(default=None),
    SortBy: str | None = Query(default=None),
    SortOrder: str = Query(default="Ascending"),
    Filters: str | None = Query(default=None),
    IncludeItemTypes: str | None = Query(default=None),
    Recursive: bool = Query(default=False),
    Fields: str | None = Query(default=None),
) -> dict[str, Any]:
    _ = (user_id, Fields)
    filter_tokens = {f.strip() for f in (Filters or "").split(",") if f.strip()}
    include_types = {t.strip() for t in (IncludeItemTypes or "").split(",") if t.strip()}

    # Determine candidate pool
    if ParentId:
        if Recursive:
            candidates = [
                item for item in CATALOG.values()
                if item.get("ParentId") == ParentId
                or (
                    ParentId == "view-tv"
                    and item.get("Type") in {"Season", "Episode"}
                )
            ]
        else:
            candidates = [item for item in CATALOG.values() if item.get("ParentId") == ParentId]
    elif "IsResumable" in filter_tokens or include_types or Recursive:
        candidates = list(CATALOG.values())
    else:
        # Default top-level catalog items (Movies, Series, VR items)
        candidates = [
            item for item in CATALOG.values()
            if item.get("ParentId") in {"view-movies", "view-tv", "view-vr"}
        ]

    # Filter by IncludeItemTypes
    if include_types:
        candidates = [item for item in candidates if item.get("Type") in include_types]

    # Filter by Emby Filters (IsResumable, IsPlayed, IsUnplayed)
    if "IsResumable" in filter_tokens:
        candidates = [
            item for item in candidates
            if item.get("UserData", {}).get("PlaybackPositionTicks", 0) > 0
            and not item.get("UserData", {}).get("Played", False)
        ]
    if "IsPlayed" in filter_tokens:
        candidates = [item for item in candidates if item.get("UserData", {}).get("Played", False)]
    if "IsUnplayed" in filter_tokens:
        candidates = [item for item in candidates if not item.get("UserData", {}).get("Played", False)]

    # SearchTerm substring filter
    if SearchTerm:
        needle = SearchTerm.strip().lower()
        candidates = [
            item for item in candidates
            if needle in (item.get("Name") or "").lower()
            or needle in (item.get("Overview") or "").lower()
            or any(needle in g.lower() for g in item.get("Genres", []))
        ]

    # Sorting
    reverse = SortOrder.strip().lower() == "descending"
    primary_sort = (SortBy or "SortName").split(",")[0].strip()

    def _sort_key(item: dict[str, Any]) -> Any:
        if primary_sort in {"ProductionYear", "PremiereDate"}:
            return (item.get("ProductionYear") or 0, item.get("SortName") or "")
        if primary_sort == "CommunityRating":
            return (item.get("CommunityRating") or 0.0, item.get("SortName") or "")
        if primary_sort == "DateCreated":
            return item.get("DateCreated") or ""
        if primary_sort == "DatePlayed":
            return item.get("UserData", {}).get("LastPlayedDate") or ""
        if primary_sort == "RunTimeTicks":
            return item.get("RunTimeTicks") or 0
        return item.get("SortName") or (item.get("Name") or "").lower()

    candidates.sort(key=_sort_key, reverse=reverse)

    total = len(candidates)
    sliced = candidates[StartIndex : StartIndex + Limit] if Limit is not None else candidates[StartIndex:]
    return {
        "Items": [_public_item(it) for it in sliced],
        "TotalRecordCount": total,
        "StartIndex": StartIndex,
    }


@app.get("/Users/{user_id}/Items/{item_id}")
def get_user_item(user_id: str, item_id: str) -> dict[str, Any]:
    _ = user_id
    item = CATALOG.get(item_id)
    if not item:
        raise HTTPException(status_code=404, detail=f"Item not found: {item_id}")
    return _public_item(item)


@app.get("/Shows/{series_id}/Seasons")
def get_show_seasons(series_id: str) -> dict[str, Any]:
    series = CATALOG.get(series_id)
    if not series or series.get("Type") != "Series":
        raise HTTPException(status_code=404, detail=f"Series not found: {series_id}")
    seasons = [
        item for item in CATALOG.values()
        if item.get("Type") == "Season" and item.get("SeriesId") == series_id
    ]
    seasons.sort(key=lambda s: s.get("IndexNumber") or 0)
    return {
        "Items": [_public_item(s) for s in seasons],
        "TotalRecordCount": len(seasons),
    }


@app.get("/Shows/{series_id}/Episodes")
def get_show_episodes(
    series_id: str,
    SeasonId: str | None = Query(default=None),
    Season: int | None = Query(default=None),
    StartIndex: int = Query(default=0, ge=0),
    Limit: int | None = Query(default=None, ge=1),
) -> dict[str, Any]:
    series = CATALOG.get(series_id)
    if not series or series.get("Type") != "Series":
        raise HTTPException(status_code=404, detail=f"Series not found: {series_id}")

    episodes = [
        item for item in CATALOG.values()
        if item.get("Type") == "Episode" and item.get("SeriesId") == series_id
    ]
    if SeasonId:
        episodes = [ep for ep in episodes if ep.get("SeasonId") == SeasonId]
    if Season is not None:
        episodes = [ep for ep in episodes if ep.get("ParentIndexNumber") == Season]

    episodes.sort(key=lambda ep: (ep.get("ParentIndexNumber") or 0, ep.get("IndexNumber") or 0))
    total = len(episodes)
    sliced = episodes[StartIndex : StartIndex + Limit] if Limit is not None else episodes[StartIndex:]
    return {
        "Items": [_public_item(ep) for ep in sliced],
        "TotalRecordCount": total,
        "StartIndex": StartIndex,
    }


def _render_item_image(item_id: str, style: str, max_width: int | None, max_height: int | None) -> Response:
    if item_id not in CATALOG and item_id not in {v["Id"] for v in VIEWS}:
        raise HTTPException(status_code=404, detail=f"Item not found: {item_id}")

    if style == "poster":
        width = max_width if max_width is not None else 342
        width = max(32, min(width, 1920))
        height = max(32, round(width * 3 / 2))
    else:
        width = max_width if max_width is not None else 640
        width = max(32, min(width, 1920))
        height = max(32, round(width * 9 / 16))

    if max_height is not None and height > max_height:
        scale = max(16, max_height) / height
        height = max(16, int(round(height * scale)))
        width = max(16, int(round(width * scale)))

    c1, c2 = _palette_for_item(item_id)
    png_bytes = _cached_png(width, height, c1, c2, style)
    return Response(
        content=png_bytes,
        media_type="image/png",
        headers={"Cache-Control": "public, max-age=86400"},
    )


@app.get("/Items/{item_id}/Images/Primary")
def get_item_primary_image(
    item_id: str,
    maxWidth: int | None = Query(default=None, ge=16, le=3840),
    maxHeight: int | None = Query(default=None, ge=16, le=3840),
) -> Response:
    return _render_item_image(item_id, "poster", maxWidth, maxHeight)


@app.get("/Items/{item_id}/Images/Backdrop")
def get_item_backdrop_image(
    item_id: str,
    maxWidth: int | None = Query(default=None, ge=16, le=3840),
    maxHeight: int | None = Query(default=None, ge=16, le=3840),
) -> Response:
    return _render_item_image(item_id, "backdrop", maxWidth, maxHeight)


@app.api_route("/Items/{item_id}/PlaybackInfo", methods=["POST", "GET"])
async def get_playback_info(item_id: str) -> dict[str, Any]:
    item = CATALOG.get(item_id)
    if not item or not item.get("_fixture"):
        raise HTTPException(status_code=404, detail=f"Playable item not found: {item_id}")

    fixture_name = item["_fixture"]
    fixture_path = _ensure_fixture(fixture_name)
    file_size = fixture_path.stat().st_size
    play_session_id = f"ps-{uuid.uuid4().hex[:16]}"
    media_source_id = f"ms-{item_id}"

    width, height = (1280, 640) if "vr180" in fixture_name else (1280, 720)

    return {
        "PlaySessionId": play_session_id,
        "MediaSources": [
            {
                "Id": media_source_id,
                "Protocol": "Http",
                "Path": item["Path"],
                "Name": item["Name"],
                "Container": "mp4",
                "Size": file_size,
                "RunTimeTicks": item["RunTimeTicks"],
                "SupportsDirectPlay": True,
                "SupportsDirectStream": True,
                "SupportsTranscoding": False,
                "DirectStreamUrl": (
                    f"/Videos/{item_id}/stream?static=true"
                    f"&MediaSourceId={media_source_id}&PlaySessionId={play_session_id}"
                ),
                "MediaStreams": [
                    {
                        "Index": 0,
                        "Type": "Video",
                        "Codec": "h264",
                        "PixelFormat": "yuv420p",
                        "Width": width,
                        "Height": height,
                        "IsDefault": True,
                    },
                    {
                        "Index": 1,
                        "Type": "Audio",
                        "Codec": "aac",
                        "Language": "eng",
                        "DisplayTitle": "English AAC Stereo",
                        "Channels": 2,
                        "SampleRate": 48000,
                        "IsDefault": True,
                    },
                    {
                        "Index": 2,
                        "Type": "Subtitle",
                        "Codec": "srt",
                        "Language": "chi",
                        "DisplayTitle": "Bilingual (ZH/EN) SRT",
                        "IsExternal": True,
                        "IsTextSubtitleStream": True,
                        "DeliveryMethod": "External",
                        "DeliveryUrl": f"/Videos/{item_id}/{media_source_id}/Subtitles/2/Stream.srt",
                        "IsDefault": True,
                    },
                ],
            }
        ],
    }


@app.get("/Videos/{item_id}/{media_source_id}/Subtitles/{index}/Stream.srt")
def get_subtitle_srt(item_id: str, media_source_id: str, index: int) -> Response:
    _ = (media_source_id, index)
    if item_id not in CATALOG:
        raise HTTPException(status_code=404, detail=f"Item not found: {item_id}")
    srt_path = _ensure_fixture("sample.srt")
    return Response(
        content=srt_path.read_bytes(),
        media_type="application/x-subrip; charset=utf-8",
    )


async def _update_playback_progress(request: Request, stopped: bool = False) -> Response:
    try:
        body = await request.json()
    except Exception:
        body = {}

    item_id = body.get("ItemId")
    if not item_id or item_id not in CATALOG:
        raise HTTPException(status_code=404, detail=f"Item not found: {item_id}")

    item = CATALOG[item_id]
    pos_ticks = int(body.get("PositionTicks") or 0)
    runtime_ticks = item.get("RunTimeTicks") or (4 * TICKS_PER_SECOND)
    now_iso = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.0000000Z")

    user_data = item["UserData"]
    user_data["LastPlayedDate"] = now_iso

    if stopped and runtime_ticks > 0 and pos_ticks >= int(runtime_ticks * 0.9):
        user_data["Played"] = True
        user_data["PlayCount"] = int(user_data.get("PlayCount") or 0) + 1
        user_data["PlaybackPositionTicks"] = 0
    else:
        user_data["PlaybackPositionTicks"] = max(0, pos_ticks)
        if pos_ticks > 0:
            user_data["Played"] = False

    return Response(status_code=204)


@app.post("/Sessions/Playing")
async def sessions_playing(request: Request) -> Response:
    return await _update_playback_progress(request, stopped=False)


@app.post("/Sessions/Playing/Progress")
async def sessions_playing_progress(request: Request) -> Response:
    return await _update_playback_progress(request, stopped=False)


@app.post("/Sessions/Playing/Stopped")
async def sessions_playing_stopped(request: Request) -> Response:
    return await _update_playback_progress(request, stopped=True)


# ---------------------------------------------------------------------------
# 2. Mock 302 STRM & UA Verification Chain
# ---------------------------------------------------------------------------

@app.api_route("/Videos/{item_id}/stream", methods=["GET", "HEAD"])
def video_stream_redirect(
    item_id: str,
    static: str | None = Query(default=None),
    MediaSourceId: str | None = Query(default=None),
    PlaySessionId: str | None = Query(default=None),
    force_expire: str | None = Query(default=None),
    require_ua: str | None = Query(default=None),
    strict_no_auth: str | None = Query(default=None),
) -> Response:
    _ = (static, MediaSourceId, PlaySessionId)
    item = CATALOG.get(item_id)
    if not item or not item.get("_fixture"):
        raise HTTPException(status_code=404, detail=f"Streamable item not found: {item_id}")

    token = f"tok-{uuid.uuid4().hex[:12]}"
    params: dict[str, str] = {"item_id": item_id}
    if force_expire is not None:
        params["force_expire"] = force_expire
    if require_ua is not None:
        params["require_ua"] = require_ua
    if strict_no_auth is not None:
        params["strict_no_auth"] = strict_no_auth

    location = f"/cdn/stream/{token}?{urlencode(params)}"
    return Response(
        status_code=302,
        headers={
            "Location": location,
            "Cache-Control": "no-store",
        },
    )


@app.api_route("/cdn/stream/{token}", methods=["GET", "HEAD"])
def cdn_stream(
    token: str,
    request: Request,
    item_id: str | None = Query(default=None),
    force_expire: str | None = Query(default=None),
    require_ua: str | None = Query(default=None),
    strict_no_auth: str | None = Query(default=None),
) -> Response:
    _ = token
    if not item_id or item_id not in CATALOG or not CATALOG[item_id].get("_fixture"):
        raise HTTPException(status_code=404, detail=f"CDN item not found: {item_id}")

    # 1. Expired direct link check
    if ADMIN_CONFIG.expire_cdn_links or _truthy(force_expire):
        return JSONResponse(
            status_code=403,
            content={"detail": "Direct stream link expired", "code": "LINK_EXPIRED"},
        )

    # 2. Sensitive auth header leak check (Emby credentials must be stripped on CDN hop)
    enforce_no_auth = ADMIN_CONFIG.strict_no_auth or _truthy(strict_no_auth)
    if enforce_no_auth:
        leaked = [
            h for h in ("x-emby-token", "authorization", "x-emby-authorization")
            if h in request.headers
        ]
        if leaked:
            return JSONResponse(
                status_code=403,
                content={
                    "detail": f"Sensitive auth header(s) leaked to CDN: {', '.join(leaked)}",
                    "code": "AUTH_HEADER_LEAK",
                },
            )

    # 3. Strict User-Agent verification
    expected_ua = require_ua if require_ua is not None else ADMIN_CONFIG.expected_ua
    if expected_ua:
        actual_ua = request.headers.get("user-agent", "")
        if actual_ua != expected_ua:
            return JSONResponse(
                status_code=403,
                content={
                    "detail": f"User-Agent mismatch (expected '{expected_ua}', got '{actual_ua}')",
                    "code": "UA_MISMATCH",
                },
            )

    fixture_path = _ensure_fixture(CATALOG[item_id]["_fixture"])
    return _serve_file_with_range(
        fixture_path,
        media_type="video/mp4",
        range_header=request.headers.get("range"),
        head_only=(request.method == "HEAD"),
    )


# ---------------------------------------------------------------------------
# 3. Mock WebDAV Service (/webdav/...)
# ---------------------------------------------------------------------------

def _resolve_dav_node(raw_path: str) -> tuple[DavNode | None, list[str]]:
    cleaned = unquote(raw_path).strip("/")
    if not cleaned:
        return WEBDAV_ROOT, []
    segments = [seg for seg in cleaned.split("/") if seg]
    node = WEBDAV_ROOT
    for seg in segments:
        if not node.is_dir or seg not in node.children:
            return None, segments
        node = node.children[seg]
    return node, segments


def _dav_href(segments: list[str], is_dir: bool) -> str:
    if not segments:
        return "/webdav/"
    encoded = "/".join(quote(seg, safe="") for seg in segments)
    return f"/webdav/{encoded}/" if is_dir else f"/webdav/{encoded}"


def _dav_response_xml(node: DavNode, segments: list[str]) -> str:
    href = _dav_href(segments, node.is_dir)
    display_name = xml_escape(node.name or "webdav")
    etag = hashlib.md5(href.encode("utf-8")).hexdigest()[:16]

    if node.is_dir:
        prop_extra = "<D:resourcetype><D:collection/></D:resourcetype>"
    else:
        size = node.get_size()
        prop_extra = (
            "<D:resourcetype/>"
            f"<D:getcontentlength>{size}</D:getcontentlength>"
            f"<D:getcontenttype>{xml_escape(node.content_type)}</D:getcontenttype>"
        )

    return (
        "  <D:response>\n"
        f"    <D:href>{xml_escape(href)}</D:href>\n"
        "    <D:propstat>\n"
        "      <D:prop>\n"
        f"        <D:displayname>{display_name}</D:displayname>\n"
        f"        {prop_extra}\n"
        f"        <D:getlastmodified>{LAST_MODIFIED_HTTP}</D:getlastmodified>\n"
        f'        <D:getetag>"{etag}"</D:getetag>\n'
        "      </D:prop>\n"
        "      <D:status>HTTP/1.1 200 OK</D:status>\n"
        "    </D:propstat>\n"
        "  </D:response>"
    )


def _collect_dav_entries(
    node: DavNode,
    segments: list[str],
    depth: str,
) -> list[tuple[DavNode, list[str]]]:
    entries: list[tuple[DavNode, list[str]]] = [(node, segments)]
    if not node.is_dir or depth == "0":
        return entries

    for child_name, child in node.children.items():
        child_segs = [*segments, child_name]
        if depth == "infinity":
            entries.extend(_collect_dav_entries(child, child_segs, "infinity"))
        else:
            entries.append((child, child_segs))
    return entries


def _handle_webdav(request: Request, subpath: str) -> Response:
    if request.method == "OPTIONS":
        return Response(
            status_code=200,
            headers={
                "DAV": "1, 2",
                "Allow": "OPTIONS, GET, HEAD, PROPFIND",
                "MS-Author-Via": "DAV",
            },
        )

    node, segments = _resolve_dav_node(subpath)
    if node is None:
        raise HTTPException(status_code=404, detail=f"WebDAV resource not found: /{subpath}")

    if request.method == "PROPFIND":
        depth = (request.headers.get("depth") or "1").strip().lower()
        if depth not in {"0", "1", "infinity"}:
            depth = "1"
        entries = _collect_dav_entries(node, segments, depth)
        body_items = "\n".join(_dav_response_xml(n, segs) for n, segs in entries)
        xml_doc = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<D:multistatus xmlns:D="DAV:">\n'
            f"{body_items}\n"
            "</D:multistatus>\n"
        )
        return Response(
            content=xml_doc.encode("utf-8"),
            status_code=207,
            media_type="application/xml; charset=utf-8",
        )

    # GET / HEAD
    if node.is_dir:
        raise HTTPException(status_code=405, detail="Use PROPFIND to list WebDAV directories")

    head_only = request.method == "HEAD"
    if node.fixture_name is not None:
        fixture_path = _ensure_fixture(node.fixture_name)
        return _serve_file_with_range(
            fixture_path,
            media_type=node.content_type,
            range_header=request.headers.get("range"),
            head_only=head_only,
        )

    raw = node.get_bytes()
    range_header = request.headers.get("range")
    if range_header:
        parsed = _parse_byte_range(range_header, len(raw))
        if parsed is None:
            return Response(
                content=b"",
                status_code=416,
                headers={"Accept-Ranges": "bytes", "Content-Range": f"bytes */{len(raw)}"},
            )
        start, end = parsed
        chunk = b"" if head_only else raw[start : end + 1]
        return Response(
            content=chunk,
            status_code=206,
            media_type=node.content_type,
            headers={
                "Accept-Ranges": "bytes",
                "Content-Range": f"bytes {start}-{end}/{len(raw)}",
                "Content-Length": str(end - start + 1),
            },
        )

    return Response(
        content=b"" if head_only else raw,
        status_code=200,
        media_type=node.content_type,
        headers={
            "Accept-Ranges": "bytes",
            "Content-Length": str(len(raw)),
        },
    )


@app.api_route("/webdav", methods=["PROPFIND", "GET", "HEAD", "OPTIONS"])
def webdav_root(request: Request) -> Response:
    return _handle_webdav(request, "")


@app.api_route("/webdav/{subpath:path}", methods=["PROPFIND", "GET", "HEAD", "OPTIONS"])
def webdav_subpath(request: Request, subpath: str) -> Response:
    return _handle_webdav(request, subpath)


if __name__ == "__main__":
    import uvicorn

    generate_video_fixtures(FIXTURES_DIR, force=False)
    uvicorn.run("main:app", host="0.0.0.0", port=8096, reload=False)
