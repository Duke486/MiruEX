"""Comprehensive pytest suite for the MediaLib-VR Zero-Leak Mock Sandbox."""

from __future__ import annotations

import struct
import xml.etree.ElementTree as ET
from urllib.parse import quote

import pytest
from fastapi.testclient import TestClient

import main
from generate_fixtures import FIXTURES_DIR, generate_video_fixtures

DAV_NS = {"D": "DAV:"}
USER_ID = main.DEFAULT_USER_ID


@pytest.fixture(scope="session", autouse=True)
def ensure_fixtures() -> None:
    generate_video_fixtures(FIXTURES_DIR, force=False, allow_fallback=True)


@pytest.fixture(autouse=True)
def clean_server_state() -> None:
    main.reset_state()


@pytest.fixture
def client() -> TestClient:
    return TestClient(main.app)


def _png_dimensions(data: bytes) -> tuple[int, int]:
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "Invalid PNG signature"
    chunk_len, chunk_type = struct.unpack(">I4s", data[8:16])
    assert chunk_type == b"IHDR" and chunk_len == 13
    width, height = struct.unpack(">II", data[16:24])
    return width, height


# ---------------------------------------------------------------------------
# 1. Mock Emby API Tests
# ---------------------------------------------------------------------------

def test_emby_authenticate_by_name(client: TestClient) -> None:
    resp = client.post(
        "/Users/AuthenticateByName",
        json={"Username": "QuestViewer", "Pw": "mock-secret"},
        headers={"X-Emby-Authorization": 'MediaBrowser Client="MediaLibVR", Device="Quest3"'},
    )
    assert resp.status_code == 200
    body = resp.json()
    assert body["AccessToken"] == main.DEFAULT_ACCESS_TOKEN
    assert body["ServerId"] == main.SERVER_ID
    assert body["User"]["Id"] == USER_ID
    assert body["User"]["Name"] == "QuestViewer"

    bad = client.post("/Users/AuthenticateByName", json={"Username": "", "Pw": ""})
    assert bad.status_code == 401


def test_emby_views(client: TestClient) -> None:
    resp = client.get(f"/Users/{USER_ID}/Views")
    assert resp.status_code == 200
    data = resp.json()
    names = [v["Name"] for v in data["Items"]]
    assert names == ["Movies", "TV Shows", "VR Theater"]
    assert data["TotalRecordCount"] == 3


def test_emby_items_catalog_filtering_sorting_and_pagination(client: TestClient) -> None:
    # Full top-level catalog has 18+ rich items
    all_resp = client.get(f"/Users/{USER_ID}/Items")
    assert all_resp.status_code == 200
    all_data = all_resp.json()
    assert all_data["TotalRecordCount"] >= 18
    assert len(all_data["Items"]) == all_data["TotalRecordCount"]

    sample = all_data["Items"][0]
    for required_field in ("Id", "Name", "Overview", "Genres", "CommunityRating", "ProductionYear", "Path", "UserData"):
        assert required_field in sample

    # ParentId filter (VR Theater)
    vr_resp = client.get(f"/Users/{USER_ID}/Items", params={"ParentId": "view-vr"})
    assert vr_resp.status_code == 200
    vr_items = vr_resp.json()["Items"]
    assert len(vr_items) >= 6
    assert all(it["ParentId"] == "view-vr" for it in vr_items)

    # Pagination (StartIndex + Limit preserves TotalRecordCount)
    page = client.get(f"/Users/{USER_ID}/Items", params={"ParentId": "view-movies", "StartIndex": 2, "Limit": 3})
    assert page.status_code == 200
    page_data = page.json()
    assert page_data["TotalRecordCount"] == 9
    assert len(page_data["Items"]) == 3
    assert page_data["StartIndex"] == 2

    # SearchTerm
    search = client.get(f"/Users/{USER_ID}/Items", params={"SearchTerm": "Aurora"})
    assert search.status_code == 200
    assert any("Aurora" in it["Name"] for it in search.json()["Items"])

    # SortBy CommunityRating Descending
    sorted_resp = client.get(
        f"/Users/{USER_ID}/Items",
        params={"ParentId": "view-movies", "SortBy": "CommunityRating", "SortOrder": "Descending"},
    )
    ratings = [it["CommunityRating"] for it in sorted_resp.json()["Items"]]
    assert ratings == sorted(ratings, reverse=True)

    # IncludeItemTypes
    series_only = client.get(f"/Users/{USER_ID}/Items", params={"IncludeItemTypes": "Series"})
    assert series_only.status_code == 200
    series_items = series_only.json()["Items"]
    assert len(series_items) == 5
    assert all(it["Type"] == "Series" for it in series_items)

    # Filters=IsResumable
    resumable = client.get(f"/Users/{USER_ID}/Items", params={"Filters": "IsResumable"})
    assert resumable.status_code == 200
    resumable_ids = {it["Id"] for it in resumable.json()["Items"]}
    assert "movie-001" in resumable_ids
    assert "movie-009" in resumable_ids
    assert all(it["UserData"]["PlaybackPositionTicks"] > 0 for it in resumable.json()["Items"])


def test_emby_item_detail_and_seasons_episodes(client: TestClient) -> None:
    detail = client.get(f"/Users/{USER_ID}/Items/movie-003")
    assert detail.status_code == 200
    assert detail.json()["Name"] == "Depths of Europa 3D"
    assert "3D.SBS" in detail.json()["Path"]

    assert client.get(f"/Users/{USER_ID}/Items/does-not-exist").status_code == 404

    seasons_resp = client.get("/Shows/series-001/Seasons")
    assert seasons_resp.status_code == 200
    seasons = seasons_resp.json()["Items"]
    assert len(seasons) == 2
    s1_id = seasons[0]["Id"]

    all_eps = client.get("/Shows/series-001/Episodes")
    assert all_eps.status_code == 200
    assert all_eps.json()["TotalRecordCount"] == 5

    s1_eps = client.get("/Shows/series-001/Episodes", params={"SeasonId": s1_id})
    assert s1_eps.status_code == 200
    assert s1_eps.json()["TotalRecordCount"] == 3
    assert all(ep["SeasonId"] == s1_id for ep in s1_eps.json()["Items"])


def test_emby_images_primary_and_backdrop_respect_max_width(client: TestClient) -> None:
    primary = client.get("/Items/movie-001/Images/Primary", params={"maxWidth": 240})
    assert primary.status_code == 200
    assert primary.headers["content-type"] == "image/png"
    pw, ph = _png_dimensions(primary.content)
    assert pw == 240
    assert ph == 360

    backdrop = client.get("/Items/vr-001/Images/Backdrop", params={"maxWidth": 480})
    assert backdrop.status_code == 200
    assert backdrop.headers["content-type"] == "image/png"
    bw, bh = _png_dimensions(backdrop.content)
    assert bw == 480
    assert bh == 270


def test_emby_playback_info_and_subtitles(client: TestClient) -> None:
    pb = client.post("/Items/vr-001/PlaybackInfo", json={"DeviceProfile": {"Name": "Quest3"}})
    assert pb.status_code == 200
    data = pb.json()
    assert data["PlaySessionId"].startswith("ps-")
    assert len(data["MediaSources"]) == 1

    ms = data["MediaSources"][0]
    assert ms["SupportsDirectPlay"] is True
    assert ms["DirectStreamUrl"].startswith("/Videos/vr-001/stream?static=true&MediaSourceId=")

    streams = ms["MediaStreams"]
    stream_types = {s["Type"] for s in streams}
    assert {"Video", "Audio", "Subtitle"}.issubset(stream_types)

    sub_stream = next(s for s in streams if s["Type"] == "Subtitle")
    assert sub_stream["Codec"] == "srt"
    assert sub_stream["IsExternal"] is True

    srt_resp = client.get(sub_stream["DeliveryUrl"])
    assert srt_resp.status_code == 200
    assert "00:00:00,200 --> 00:00:01,900" in srt_resp.text
    assert "MediaLib-VR" in srt_resp.text


def test_emby_playback_progress_persistence(client: TestClient) -> None:
    target = "movie-002"

    # Initially not in IsResumable
    before = client.get(f"/Users/{USER_ID}/Items", params={"Filters": "IsResumable"}).json()
    assert target not in {it["Id"] for it in before["Items"]}

    # Start playing
    assert client.post("/Sessions/Playing", json={"ItemId": target, "PositionTicks": 5_000_000}).status_code == 204

    # Report progress halfway
    assert (
        client.post(
            "/Sessions/Playing/Progress",
            json={"ItemId": target, "PositionTicks": 18_500_000, "IsPaused": False},
        ).status_code
        == 204
    )

    detail = client.get(f"/Users/{USER_ID}/Items/{target}").json()
    assert detail["UserData"]["PlaybackPositionTicks"] == 18_500_000
    assert detail["UserData"]["Played"] is False

    # Appears in Continue Watching (Filters=IsResumable)
    after = client.get(f"/Users/{USER_ID}/Items", params={"Filters": "IsResumable"}).json()
    assert target in {it["Id"] for it in after["Items"]}

    # Stop near completion (>= 90% of 4s = 40_000_000 ticks) -> marks Played & clears resumable
    assert (
        client.post(
            "/Sessions/Playing/Stopped",
            json={"ItemId": target, "PositionTicks": 38_000_000},
        ).status_code
        == 204
    )
    done = client.get(f"/Users/{USER_ID}/Items/{target}").json()
    assert done["UserData"]["Played"] is True
    assert done["UserData"]["PlaybackPositionTicks"] == 0
    assert done["UserData"]["PlayCount"] == 1

    final_resumable = client.get(f"/Users/{USER_ID}/Items", params={"Filters": "IsResumable"}).json()
    assert target not in {it["Id"] for it in final_resumable["Items"]}


# ---------------------------------------------------------------------------
# 2. Mock 302 STRM, UA Enforcement, Expiry, Auth-Leak & Range 206 Tests
# ---------------------------------------------------------------------------

def test_302_redirect_and_cdn_range_byte_accuracy(client: TestClient) -> None:
    # Step 1: /Videos/{id}/stream returns 302 Location -> /cdn/stream/{token}?item_id={id}
    redir = client.get(
        "/Videos/movie-001/stream",
        params={"static": "true", "MediaSourceId": "ms-movie-001"},
        follow_redirects=False,
    )
    assert redir.status_code == 302
    location = redir.headers["location"]
    assert location.startswith("/cdn/stream/tok-")
    assert "item_id=movie-001" in location

    raw_file = (FIXTURES_DIR / "sample_2d_1080p.mp4").read_bytes()
    total = len(raw_file)
    assert total > 4096

    # Step 2: Full GET on CDN returns 200 + Accept-Ranges
    full = client.get(location)
    assert full.status_code == 200
    assert full.headers["accept-ranges"] == "bytes"
    assert int(full.headers["content-length"]) == total
    assert full.content == raw_file

    # Step 3: Explicit Range bytes=0-1023
    r1 = client.get(location, headers={"Range": "bytes=0-1023"})
    assert r1.status_code == 206
    assert r1.headers["accept-ranges"] == "bytes"
    assert r1.headers["content-range"] == f"bytes 0-1023/{total}"
    assert int(r1.headers["content-length"]) == 1024
    assert r1.content == raw_file[:1024]

    # Step 4: Middle Range bytes=1024-4095
    r2 = client.get(location, headers={"Range": "bytes=1024-4095"})
    assert r2.status_code == 206
    assert r2.headers["content-range"] == f"bytes 1024-4095/{total}"
    assert r2.content == raw_file[1024:4096]

    # Step 5: Open-ended Range bytes=4096-
    r3 = client.get(location, headers={"Range": "bytes=4096-"})
    assert r3.status_code == 206
    assert r3.headers["content-range"] == f"bytes 4096-{total - 1}/{total}"
    assert r3.content == raw_file[4096:]

    # Step 6: Suffix Range bytes=-512
    r4 = client.get(location, headers={"Range": "bytes=-512"})
    assert r4.status_code == 206
    assert r4.headers["content-range"] == f"bytes {total - 512}-{total - 1}/{total}"
    assert r4.content == raw_file[-512:]

    # Step 7: Invalid Range -> 416
    r_bad = client.get(location, headers={"Range": f"bytes={total + 100}-{total + 200}"})
    assert r_bad.status_code == 416
    assert r_bad.headers["content-range"] == f"bytes */{total}"


def test_cdn_ua_enforcement(client: TestClient) -> None:
    expected_ua = "MediaLibVR-Quest3/1.0"
    cfg = client.post("/admin/config", json={"expected_ua": expected_ua})
    assert cfg.status_code == 200
    assert cfg.json()["expected_ua"] == expected_ua

    redir = client.get("/Videos/vr-001/stream", follow_redirects=False)
    cdn_url = redir.headers["location"]

    # Wrong UA -> 403
    wrong = client.get(cdn_url, headers={"User-Agent": "WrongClient/0.1"})
    assert wrong.status_code == 403
    assert wrong.json()["code"] == "UA_MISMATCH"

    # Exact UA -> 206
    ok = client.get(cdn_url, headers={"User-Agent": expected_ua, "Range": "bytes=0-255"})
    assert ok.status_code == 206
    assert len(ok.content) == 256

    # Query-level ?require_ua=... also enforces UA independently
    client.post("/admin/config", json={"expected_ua": ""})
    q_fail = client.get(f"{cdn_url}&require_ua=CustomPanUA/2.0", headers={"User-Agent": "OtherUA"})
    assert q_fail.status_code == 403
    q_ok = client.get(f"{cdn_url}&require_ua=CustomPanUA/2.0", headers={"User-Agent": "CustomPanUA/2.0"})
    assert q_ok.status_code == 200


def test_cdn_403_expiry_toggle_and_query(client: TestClient) -> None:
    redir = client.get("/Videos/movie-003/stream", follow_redirects=False)
    cdn_url = redir.headers["location"]

    # Query param force_expire=1 -> 403
    exp_q = client.get(f"{cdn_url}&force_expire=1")
    assert exp_q.status_code == 403
    assert exp_q.json()["code"] == "LINK_EXPIRED"

    # Server toggle -> 403
    t1 = client.post("/admin/toggle-expire")
    assert t1.status_code == 200
    assert t1.json()["expire_cdn_links"] is True

    exp_s = client.get(cdn_url)
    assert exp_s.status_code == 403
    assert exp_s.json()["code"] == "LINK_EXPIRED"

    # Toggle back off -> 200 (simulating client refresh/recovery)
    t2 = client.post("/admin/toggle-expire")
    assert t2.json()["expire_cdn_links"] is False
    recovered = client.get(cdn_url)
    assert recovered.status_code == 200


def test_cdn_strict_no_auth_header_leak_rejection(client: TestClient) -> None:
    cfg = client.post("/admin/config", json={"strict_no_auth": True})
    assert cfg.status_code == 200
    assert cfg.json()["strict_no_auth"] is True

    redir = client.get("/Videos/movie-001/stream", follow_redirects=False)
    cdn_url = redir.headers["location"]

    # Sending X-Emby-Token to CDN -> rejected with 403
    leak_token = client.get(cdn_url, headers={"X-Emby-Token": "mock-token-zero-leak-001"})
    assert leak_token.status_code == 403
    assert leak_token.json()["code"] == "AUTH_HEADER_LEAK"

    # Sending Authorization to CDN -> rejected with 403
    leak_auth = client.get(cdn_url, headers={"Authorization": "Bearer secret"})
    assert leak_auth.status_code == 403
    assert leak_auth.json()["code"] == "AUTH_HEADER_LEAK"

    # Clean request without sensitive auth headers -> 206
    clean = client.get(cdn_url, headers={"Range": "bytes=0-127"})
    assert clean.status_code == 206
    assert len(clean.content) == 128


# ---------------------------------------------------------------------------
# 3. Mock WebDAV Service Tests
# ---------------------------------------------------------------------------

def test_webdav_propfind_and_standard_layout(client: TestClient) -> None:
    # OPTIONS
    opt = client.options("/webdav/")
    assert opt.status_code == 200
    assert "PROPFIND" in opt.headers["allow"]

    # PROPFIND root (Depth: 1)
    root_pf = client.request("PROPFIND", "/webdav/", headers={"Depth": "1"})
    assert root_pf.status_code == 207
    root_xml = ET.fromstring(root_pf.content)
    assert root_xml.tag == "{DAV:}multistatus"

    display_names = [
        el.text
        for el in root_xml.findall("D:response/D:propstat/D:prop/D:displayname", DAV_NS)
    ]
    for folder in ("Movies", "TV Shows", "VR180", "Anime"):
        assert folder in display_names

    # PROPFIND inside standard movie folder
    movie_dir = "/webdav/Movies/" + quote("Orbital Horizon (2024)") + "/"
    pf_movie = client.request("PROPFIND", movie_dir, headers={"Depth": "1"})
    assert pf_movie.status_code == 207
    movie_xml = ET.fromstring(pf_movie.content)
    movie_files = {
        el.text
        for el in movie_xml.findall("D:response/D:propstat/D:prop/D:displayname", DAV_NS)
    }
    assert {
        "Orbital Horizon (2024).mp4",
        "Orbital Horizon (2024).nfo",
        "Orbital Horizon (2024).srt",
        "poster.png",
        "fanart.png",
    }.issubset(movie_files)

    # PROPFIND messy Anime folder
    pf_anime = client.request("PROPFIND", "/webdav/Anime/", headers={"Depth": "1"})
    assert pf_anime.status_code == 207
    anime_xml = ET.fromstring(pf_anime.content)
    anime_names = {
        el.text
        for el in anime_xml.findall("D:response/D:propstat/D:prop/D:displayname", DAV_NS)
    }
    assert "[MockSub] 星际旅人 - 01 [1080p HEVC 10bit].mkv" in anime_names
    assert "【幻樱字幕组】【苍穹之翼】【03话】【GB_MP4】【1080P】.mp4" in anime_names


def test_webdav_get_nfo_srt_png_and_ranged_video(client: TestClient) -> None:
    base = "/webdav/Movies/" + quote("Orbital Horizon (2024)")

    # .nfo XML
    nfo_resp = client.get(f"{base}/{quote('Orbital Horizon (2024).nfo')}")
    assert nfo_resp.status_code == 200
    nfo_xml = ET.fromstring(nfo_resp.content)
    assert nfo_xml.tag == "movie"
    assert nfo_xml.findtext("title") == "Orbital Horizon"
    assert nfo_xml.findtext("tmdbid") == "900101"
    assert nfo_xml.findtext("year") == "2024"

    # .srt subtitle
    srt_resp = client.get(f"{base}/{quote('Orbital Horizon (2024).srt')}")
    assert srt_resp.status_code == 200
    assert "MediaLib-VR" in srt_resp.text

    # poster.png
    poster_resp = client.get(f"{base}/poster.png")
    assert poster_resp.status_code == 200
    assert poster_resp.headers["content-type"] == "image/png"
    w, h = _png_dimensions(poster_resp.content)
    assert (w, h) == (342, 513)

    # Ranged video GET on VR180 clip
    vr_path = "/webdav/VR180/Kyoto_Bamboo_Walk_180_180x180_3dh.mp4"
    raw_vr = (FIXTURES_DIR / "sample_vr180_sbs.mp4").read_bytes()
    r = client.get(vr_path, headers={"Range": "bytes=100-611"})
    assert r.status_code == 206
    assert r.headers["content-range"] == f"bytes 100-611/{len(raw_vr)}"
    assert r.content == raw_vr[100:612]

    # URL-encoded messy CJK anime video GET
    anime_file = quote("[MockSub] 星际旅人 - 01 [1080p HEVC 10bit].mkv")
    anime_resp = client.get(f"/webdav/Anime/{anime_file}", headers={"Range": "bytes=0-63"})
    assert anime_resp.status_code == 206
    assert len(anime_resp.content) == 64

    # Missing WebDAV path -> 404
    assert client.request("PROPFIND", "/webdav/DoesNotExist/").status_code == 404
