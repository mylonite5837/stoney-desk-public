"""Stoney Desk local-network companion. Only the selected subnet and loopback MCP."""
import argparse
import base64
from collections import OrderedDict
import getpass
import hashlib
import hmac
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import math
import re
import secrets
import socket
import sys
import threading
import time

import psutil
import sleeves
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM


PORT = 8766
NETWORKS = tuple(map(ipaddress.IPv4Network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))
PATH = "/desk/v1"
MIME = "application/octet-stream"
MAX_BODY = 16_000_000
ACTIONS = {"play", "pause", "prev", "next", "volume", "seek"}


def interfaces():
    stats = psutil.net_if_stats()
    candidates = {}
    for name, addresses in psutil.net_if_addrs().items():
        if name not in stats or not stats[name].isup:
            continue
        for a in addresses:
            if a.family != socket.AF_INET or not a.netmask or a.ptp:
                continue
            try:
                iface = ipaddress.IPv4Interface(f"{a.address}/{a.netmask}")
            except ValueError:
                continue
            if any(iface.network.subnet_of(n) for n in NETWORKS) and iface.network.prefixlen < 31:
                candidates[iface] = name
    return candidates


def encode(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf8")


def key(code, purpose):
    return hmac.digest(code.encode("ascii"), b"StoneyDesk-LAN-v1/" + purpose, "sha256")


class Pairing:
    """Each command must use a live, one-use challenge for the requesting host.

    The request carries a fresh client nonce independent of the (untrusted)
    challenge. Responses authenticate the challenge and the request nonce.
    """
    def __init__(self, code):
        self.up = AESGCM(key(code, b"request"))
        self.down = AESGCM(key(code, b"response"))
        self.pending = OrderedDict()
        self.lock = threading.Lock()

    def issue(self, peer):
        ticket = secrets.token_bytes(16)
        with self.lock:
            while len(self.pending) >= 512:
                self.pending.popitem(last=False)
            self.pending[(peer, ticket)] = time.monotonic()+12
        return ticket

    def open(self, peer, packet):
        if not 44 <= len(packet) <= 2048:
            raise InvalidTag()
        ticket, nonce = packet[:16], packet[16:28]
        with self.lock:
            expiry = self.pending.pop((peer, ticket), 0)
        if expiry <= time.monotonic():
            raise InvalidTag()
        return packet[:28], self.up.decrypt(nonce, packet[28:], ticket)

    def seal(self, request_id, payload):
        nonce = secrets.token_bytes(12)
        return nonce + self.down.encrypt(nonce, payload, request_id)


class Failure(Exception):
    """An error represented only by a numeric status outside this process."""


def identity(track):
    return hashlib.sha256(encode([track.get(k) for k in ("source", "id", "title", "artist", "album")])).hexdigest()[:24]


def text(value):
    return value[:4096] if isinstance(value, str) else ""


class Player:
    """Address fixed to loopback. Artwork lookup uses only the local player snapshot and cache plus NetEase."""
    def __init__(self, port, token):
        self.port, self.token = port, token
        self.lock = threading.Lock()
        self.covers = OrderedDict()
        self.retry = 0
        self.current = ""

    def call(self, name, **arguments):
        payload = dict(jsonrpc="2.0", id=1, method="tools/call",
                       params=dict(name=name, arguments=arguments))
        headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request("POST", "/mcp", encode(payload), headers)
            res = conn.getresponse()
            if res.status in (401, 403):
                raise Failure(403)
            if res.status != 200:
                raise Failure(502)
            raw = res.read(MAX_BODY+1)
            if len(raw) > MAX_BODY:
                raise Failure(502)
            result = json.loads(raw)["result"]
            if result.get("isError"):
                raise Failure(502)
            return result["content"]
        finally:
            conn.close()

    def info(self, name, **arguments):
        return json.loads(self.call(name, **arguments)[0]["text"])

    def artwork(self, track_id):
        if self.current == track_id and time.monotonic() < self.retry:
            return self.covers.get(track_id)
        self.current = track_id
        self.retry = time.monotonic()+18
        items = self.call("get_now_playing", includeArtwork=True)
        if identity(json.loads(items[0]["text"]).get("track") or {}) == track_id:
            for img in items:
                mime = img.get("mimeType")
                data = img.get("data")
                if (img.get("type") == "image" and mime in ("image/png", "image/webp", "image/jpeg")
                        and isinstance(data, str) and 0 < len(data) <= 9_000_000):
                    self.covers[track_id] = "data:"+mime+";base64,"+data
                    self.covers.move_to_end(track_id)
                    self.retry = time.monotonic()+300
                    while len(self.covers) > 32 or sum(map(len,self.covers.values())) > 24_000_000:
                        self.covers.popitem(last=False)
                    break
        return self.covers.get(track_id)

    def page(self, offset, limit):
        return self.info("manage_queue", action="list", offset=offset, limit=limit)

    def queue(self, state, tag, focus=None):
        if focus is not None and (type(focus) not in (float,int) or not 0 <= focus < 2**31 or int(focus)!=focus):
            raise Failure(400)
        radius = 24 if focus is not None else 2
        pivot = int(focus) if focus is not None else max(0,state.get("queueIndex",0))
        page = self.page(max(0, pivot-radius), 2*radius+1)
        total = page["total"]
        index = page["index"] if total else -1
        tracks = []
        if index!=state.get("queueIndex",0) and total or focus is not None and pivot>=total:
            raise Failure(409)
        sides = sorted((t for t in page["tracks"] if t["index"]!=index and abs(t["index"]-pivot)<=min(8,radius)),key=lambda t:abs(t["index"]-pivot))
        budget=12000000
        images = sleeves.artworks(sides)
        for t in page["tracks"]:
            i = t["index"]
            if abs(i-pivot) > radius:
                continue
            item = dict(index=i, trackId=identity(t), title=text(t.get("title")), artist=text(t.get("artist")))
            art = images.get(i) or self.covers.get(item["trackId"])
            if i != index and abs(i-pivot)<=8 and art and len(art) <= min(1_500_000,budget):
                budget-=len(art)
                item["cover"] = art
            tracks.append(item)
        if (total and not 0 <= index < total) or [t["index"] for t in tracks] != list(range(max(0,pivot-radius),min(total,pivot+radius+1))):
            raise Failure(409)
        if total and abs(pivot-index)>radius:
            current=state["track"]
            tracks.append(dict(index=index,trackId=identity(current),title=text(current.get("title")),artist=text(current.get("artist"))))
        count = sum("cover" in item for item in tracks)
        status = (index, count, len(sides))
        if status != getattr(self, "_last_status", None):
            self._last_status = status
            try:
                print(f"第 {index+1} 首  ·  预取封面 {count} / {len(sides)}",flush=True)
            except (OSError,UnicodeError):
                pass
        body = dict(index=index, total=total, tracks=tracks)
        body["tag"] = hashlib.sha256(encode(body)).hexdigest()[:24]
        if tag == body["tag"]:
            del body["tracks"]
        return body

    def lyrics(self, track):
        args = {k: str(track[k]) for k in ("source", "id") if track.get(k)}
        data = self.info("get_lyrics", format="lines", **args) if track.get("title") else {}
        lines = []
        for line in data.get("lines", [])[:4000]:
            ms = line.get("startMs")
            if isinstance(ms, (int,float)) and math.isfinite(ms) and text(line.get("text")):
                lines.append(dict(time=max(0, ms/1000), text=text(line["text"]),
                                  translation=text(line.get("translation"))))
        return dict(trackId=identity(track), lines=sorted(lines, key=lambda l:l["time"]))

    def dispatch(self, request):
        if not isinstance(request, dict):
            raise Failure(400)
        action, value = request.get("name"), request.get("value")
        tag = request.get("tag", "")
        if not isinstance(action, str) or action not in ACTIONS | {"state","queue","play-at","lyrics"}:
            raise Failure(400)
        if action in ("volume","seek","play-at"):
            limit = {"volume":1, "seek":604800, "play-at":2**31-1}[action]
            if type(value) not in (float,int) or not 0 <= value <= limit:
                raise Failure(400)
        if not self.lock.acquire(timeout=3):
            raise Failure(503)
        try:
            if action in ACTIONS:
                args = {"value":value} if action in ("seek","volume") else {}
                self.call("control_playback", action=action, **args)
            elif action == "play-at":
                expected = request.get("expected")
                if int(value) != value or not isinstance(expected,str) or not re.fullmatch("[a-f0-9]{24}",expected):
                    raise Failure(400)
                index = int(value)
                page = self.page(index,1)
                targets = page["tracks"]
                if (len(targets) != 1 or targets[0]["index"] != index or
                        identity(targets[0]) != expected or index==page["index"]):
                    raise Failure(409)
                self.call("manage_queue", action="play_at", index=index)
            state = self.info("get_now_playing", includeArtwork=False)
            track = state.get("track") or {}
            if action == "queue":
                return self.queue(state, tag, value)
            if action == "lyrics":
                return self.lyrics(track)
            track_id = identity(track)
            cover = None
            if track.get("title"):
                try:
                    cover = self.artwork(track_id)
                except Exception:
                    cover = self.covers.get(track_id)
            length = state.get("queueLength",0)
            body = dict(version=3, trackId=track_id, title=text(track.get("title")),
                        artist=text(track.get("artist")), playing=bool(state.get("playing")),
                        queueLength=length, queueIndex=state.get("queueIndex",-1) if length else -1,
                        position=state.get("position"), duration=state.get("duration"), volume=state.get("volume",1))
            fingerprint = hashlib.sha256((track_id+(cover or "")).encode()).hexdigest()[:24]
            if fingerprint != tag:
                body.update(cover=cover,tag=fingerprint)
            return body
        finally:
            self.lock.release()


class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass

    def send_packet(self, status, body=b""):
        self.send_response(status)
        self.send_header("Content-Type", MIME)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path != PATH+"/ticket" or self.headers.get("Origin"):
            return self.send_packet(404)
        self.send_packet(200,self.server.pair.issue(self.client_address[0]))

    def do_POST(self):
        if self.path != PATH or self.headers.get("Origin") or self.headers.get("Content-Type") != MIME:
            return self.send_packet(404)
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 44 <= size <= 2048 or self.headers.get("Transfer-Encoding"):
                return self.send_packet(400)
            rid, data = self.server.pair.open(self.client_address[0],self.rfile.read(size))
        except (ValueError, InvalidTag):
            return self.send_packet(401)
        try:
            result = self.server.player.dispatch(json.loads(data))
            payload = encode(result)
            if len(payload) > MAX_BODY:
                raise Failure(502)
        except Failure as exc:
            payload = encode({"error":exc.args[0]})
        except Exception:
            payload = encode({"error":502})
        self.send_packet(200,self.server.pair.seal(rid,payload))


class Server(ThreadingHTTPServer):
    allow_reuse_address = False
    def __init__(self, interface, port, player, code):
        self.network = interface.network
        self.player, self.pair = player, Pairing(code)
        self.slots = threading.BoundedSemaphore(12)
        super().__init__((str(interface.ip),port),Handler)

    def verify_request(self, request, addr):
        return ipaddress.IPv4Address(addr[0]) in self.network

    def process_request(self, request, addr):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        request.settimeout(6)
        try:
            super().process_request(request,addr)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, addr):
        try:
            super().process_request_thread(request,addr)
        finally:
            self.slots.release()

    def handle_error(self,request,addr):
        pass  # Never log request bodies, authentication values, or local MCP errors.


def port(value):
    v=int(value)
    if not 1 <= v <= 65535:
        raise argparse.ArgumentTypeError("端口应在 1 至 65535 之间")
    return v


def main():
    # Redirected Windows consoles may use a legacy code page without Chinese.
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure") and not stream.isatty():
            stream.reconfigure(encoding="utf-8")
    parser=argparse.ArgumentParser(description="Stoney Desk 同一网络连接")
    parser.add_argument("--address", help="指定本机的局域网 IPv4 地址")
    parser.add_argument("--port",type=port,default=PORT,help="局域网服务端口")
    parser.add_argument("--mcp-port",type=port,default=18888,help="电脑本机播放器的 MCP 端口")
    parser.add_argument("--token",action="store_true",help="启动时安全输入播放器令牌")
    args=parser.parse_args()
    try:
        options=interfaces()
    except (OSError,psutil.Error):
        raise SystemExit("无法读取本机网络信息，请在电脑上检查网络权限。") from None
    if not options:
        raise SystemExit("未检测到局域网地址，请连接家庭网络后重试。")
    print("Stoney Desk  ·  同一网络 0.5.5\n请选择和安卓设备在同一个家庭网络的地址。")
    if args.address:
        matches=[i for i in options if str(i.ip)==args.address]
        if len(matches)!=1:
            raise SystemExit("指定的地址不是可用的本机局域网地址。")
        selected=matches[0]
    else:
        for n,(i,name) in enumerate(options.items(),1):
            print(f"  {n}   {i.ip}   {name}")
        while True:
            choice=input("输入地址序号，直接回车使用第一个地址　").strip() or "1"
            if choice.isdecimal() and 1<=int(choice)<=len(options):
                selected=list(options)[int(choice)-1]
                break
            print("请选择列表中的序号。")
    player=Player(args.mcp_port,"")
    try:
        player.info("get_now_playing",includeArtwork=False)
    except Failure as e:
        if e.args[0]==403:
            args.token=True
        else:
            print("请确认已启动 YesPlayMusic 并开启 MCP 服务。")
    except Exception:
        print("暂时无法连接播放器，可在开启 YesPlayMusic 的 MCP 服务后继续使用。")
    if args.token:
        player.token=getpass.getpass("请输入本机播放器的 MCP 令牌（不回显）　").strip()
    code=base64.b32encode(secrets.token_bytes(13)).decode("ascii")[:20]
    try:
        server=Server(selected,args.port,player,code)
    except OSError:
        raise SystemExit("无法使用所选地址或端口，可用 --port 指定其他端口。") from None
    print(f"\n电脑地址　{selected.ip}:{args.port}")
    print("本次配对码　"+"-".join(code[i:i+5] for i in range(0,20,5)))
    print("在平板上打开「媒体连接 → 同一网络」，输入以上两项。")
    print("仅在可信家庭网络使用。请勿分享配对码。关闭此窗口或按 Ctrl+C 停止。",flush=True)
    with server:
        server.serve_forever()


if __name__=="__main__":
    try:
        main()
    except (KeyboardInterrupt,EOFError):
        print("\n已停止。")
