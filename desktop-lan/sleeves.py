"""Resolve adjacent artwork from YesPlayMusic without playing tracks."""
import io
import sys
import http.client
import ssl
import certifi
from PIL import Image
import base64
from collections import OrderedDict
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import threading
import time
from urllib.parse import unquote, urlsplit

_SUPPORT = Path.home() / "Library/Application Support/YesPlayMusic"
_LOCAL = Path.home() / "Library/Caches/YesPlayMusic/covers"
if sys.platform == "win32":
    _SUPPORT = Path(os.environ.get("APPDATA", Path.home())) / "YesPlayMusic"
    _LOCAL = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "YesPlayMusic/Cache/covers"
elif sys.platform != "darwin":
    _SUPPORT = Path(os.environ.get("XDG_DATA_HOME") or Path.home()/".local/share") / "YesPlayMusic"
    _LOCAL = Path(os.environ.get("XDG_CACHE_HOME") or Path.home()/".cache") / "YesPlayMusic/covers"
_TAG_NAME = re.compile(r"[0-9a-f]{16}-([0-9a-f]{64})\.(?:jpg|png|webp)")
_MIB = 1 << 20


def _ident(value):
    if type(value) not in (str, int):
        return ""
    s = str(value)
    return s if 0 < len(s) <= 4096 else ""


def _identity(track):
    return _ident(track.get("source")), _ident(track.get("id"))


def _keys(track):
    source, item = _identity(track)
    if not source or not item:
        return ()
    keys = [(source, "track", item)]
    album = _ident(track.get("albumId"))
    if album not in ("", "0", "-1"):
        keys.append((source, "album", album))
    return tuple(keys)


def _read(root, names, limit):
    """Open fixed directory components without following symlinks."""
    if sys.platform == "win32":
        path = root
        for component in ("", *names):
            path = path / component
            if path.lstat().st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT:
                raise ValueError("redirected file")
        with path.open("rb") as stream:
            st = os.fstat(stream.fileno())
            if not stat.S_ISREG(st.st_mode) or st.st_nlink != 1 or not 0 < st.st_size <= limit:
                raise ValueError("invalid file")
            return stream.read(limit)
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    directory = os.open(root, flags | os.O_DIRECTORY)
    try:
        for name in names[:-1]:
            child = os.open(name, flags | os.O_DIRECTORY, dir_fd=directory)
            os.close(directory)
            directory = child
        fd = os.open(names[-1], flags, dir_fd=directory)
        with os.fdopen(fd, "rb") as stream:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= limit:
                raise ValueError("unsupported cache file")
            data = stream.read(limit + 1)
            if len(data) != info.st_size:
                raise ValueError("cache changed")
            return data
    finally:
        os.close(directory)


def _lookup(wanted):
    # v3.1.1 lib/state.dart _playerSnapshot and music/models.dart Track.toJson.
    data = json.loads(_read(_SUPPORT, ("player.json",), 16 * _MIB))
    tracks = data.get("tracks") if isinstance(data, dict) else None
    if not isinstance(tracks, list):
        return {}
    result = {}
    for track in tracks:
        if not isinstance(track, dict):
            continue
        key = _identity(track)
        if key not in wanted:
            continue
        album = track.get("album")
        if not isinstance(album, dict):
            continue
        expected = wanted[key]
        if expected and _ident(album.get("id")) not in ("", expected):
            continue
        url = album.get("imageUrl")
        if isinstance(url, str) and 0 < len(url) <= 8192:
            result[key] = url
            if len(result) == len(wanted):
                break
    return result


def _cached_bytes(url):
    if url.startswith(("https://", "http://")):
        # Identical to ImageDiskCache._path. Preserve the exact UTF-8 bytes
        # (query and percent encoding included), using the URL only as a key.
        h = hashlib.sha1(url.encode("utf-8")).hexdigest()
        return _read(_SUPPORT, ("cache", "images", h[:2], h + ".img"), 8 * _MIB)
    if url.startswith("file://"):
        # Embedded art extracted by LocalSource._saveCover. Never open
        # arbitrary sidecar images, file paths or even the source audio file.
        parts = urlsplit(url)
        path = Path(unquote(parts.path).lstrip("/") if sys.platform=="win32" else unquote(parts.path))
        match = _TAG_NAME.fullmatch(path.name)
        if not parts.netloc and path.parent == _LOCAL and match:
            raw = _read(_LOCAL, (path.name,), 8 * _MIB)
            if hashlib.sha256(raw).hexdigest() == match[1]:
                return raw
    return None


def _thumbnail(raw):
    with Image.open(io.BytesIO(raw), formats=("JPEG","PNG","WEBP")) as pic:
        if pic.width * pic.height > 24000000 or max(pic.size)>8192:
            return None
        pic.thumbnail((360,360))
        buf = io.BytesIO()
        clean = pic.convert("RGB")
        clean.info.clear()
        clean.save(buf, "JPEG", quality=82)
        return "data:image/jpeg;base64," + base64.b64encode(buf.getvalue()).decode("ascii")


def _get(host, path, limit):
    conn = http.client.HTTPSConnection(host, timeout=3, context=ssl.create_default_context(cafile=certifi.where()))
    try:
        conn.request("GET", path, headers={"Referer":"https://music.163.com/", "User-Agent":"Mozilla/5.0"})
        response = conn.getresponse()
        if response.status == 200:
            raw = response.read(limit+1)
            if len(raw) <= limit:
                return raw
    finally:
        conn.close()


def _cdn(url):
    p = urlsplit(url)
    if (p.scheme not in ("http","https") or not re.fullmatch(r"p[0-9]+[a-z]*\.music\.126\.net",p.netloc.lower())
            or not p.path.startswith("/") or p.path.startswith("//")):
        return None
    return _get(p.hostname, p.path + "?" + (p.query or "param=360y360"), 8*_MIB)


def _detail(keys):
    source, _, song = keys[0]
    if source.lower() not in ("netease","neteasecloudmusic","ncm","netease-cloud-music","wy","music163") or not re.fullmatch("[1-9][0-9]{0,17}",song):
        return None
    raw = _get("music.163.com","/api/song/detail/?id="+song+"&ids=%5B"+song+"%5D",256*1024)
    if raw:
        for track in json.loads(raw).get("songs",[]):
            album = track.get("album") or track.get("al") or {}
            if str(track.get("id")) == song and (len(keys)==1 or str(album.get("id"))==keys[1][2]):
                return album.get("picUrl")


def _resolve(keys,url):
    if url:
        try:
            raw = _cached_bytes(url)
            if raw:
                thumb = _thumbnail(raw)
                if thumb:
                    return thumb
        except Exception:
            pass
        try:
            raw = _cdn(url)
            if raw:
                return _thumbnail(raw)
        except Exception:
            pass
    alternative = _detail(keys)
    if alternative and alternative != url:
        raw = _cdn(alternative)
        if raw:
            return _thumbnail(raw)


class _ArtworkCache:
    def __init__(self):
        self.lock = threading.Lock()
        self.pool = ThreadPoolExecutor(max_workers=4, thread_name_prefix="cover")
        self.lru = OrderedDict()
        self.pending = set()
        self.retry = OrderedDict()

    def _put(self, keys, thumb):
        for key in keys:
            self.lru[key] = thumb
            self.lru.move_to_end(key)
        while len(self.lru) > 64:
            self.lru.popitem(last=False)
        self.retry.pop(keys[0], None)

    def _load(self, items):
        wanted = {(k[0][0], k[0][2]): k[1][2] if len(k) > 1 else "" for k in items}
        try:
            urls = _lookup(wanted)
        except Exception:
            urls = {}
        for keys in items:
            key = keys[0]
            self.pool.submit(self._one, keys, urls.get((key[0],key[2])))

    def _one(self, keys, url):
        key = keys[0]
        try:
            thumb = _resolve(keys, url)
        except Exception:
            thumb = None
        with self.lock:
            self.pending.discard(key)
            if thumb:
                self._put(keys, thumb)
            else:
                self.retry[key] = time.monotonic() + 15
                while len(self.retry) > 64:
                    self.retry.popitem(last=False)

    def artworks(self, tracks):
        result, todo = {}, []
        with self.lock:
            for track in tracks[:17]:
                keys, index = _keys(track), track.get("index")
                if not keys or type(index) is not int or index < 0:
                    continue
                cached = next((k for k in keys if k in self.lru), None)
                if cached:
                    self.lru.move_to_end(cached)
                    result[index] = self.lru[cached]
                    continue
                key = keys[0]
                if (len(self.pending) >= 24 or key in self.pending or time.monotonic() < self.retry.get(key, 0)):
                    continue
                self.pending.add(key)
                todo.append(keys)
            if todo:
                self.pool.submit(self._load, todo)
        return result


_store = _ArtworkCache()
artworks = _store.artworks
