"""No real account, network adapter, or player needed. Only disposable loopback sockets."""
import http.client
import ipaddress
import json
import secrets
import threading
import unittest
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from unittest.mock import patch
from types import SimpleNamespace

import desk_lan as d


CODE="ABCDE23456FGHIJ56723"


class Fixture(BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass

    def do_POST(self):
        if self.path!="/mcp" or self.headers.get("Authorization")!="Bearer mock-secret":
            self.send_error(403)
            return
        payload=json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        assert payload["method"]=="tools/call"
        name=payload["params"]["name"]
        args=payload["params"]["arguments"]
        p=self.server
        p.ops.append((name,args))
        if name=="control_playback":
            act=args["action"]
            if act=="next":
                p.index+=1
            if act=="prev":
                p.index-=1
            if act in ("play","pause"):
                p.playing=act=="play"
            if act in ("volume","seek"):
                setattr(p,act,args["value"])
        if name=="manage_queue" and args["action"]=="play_at":
            p.index=args["index"]

        def track(i):
            return dict(index=i,title=f"隐私曲目 {p.tracks[i]}",artist="演示歌手",id=p.tracks[i],source="local")
        data=dict(playing=p.playing,queueLength=len(p.tracks),queueIndex=p.index,track=track(p.index),
                  position=p.seek,volume=p.volume,duration=240)
        if name=="manage_queue" and args["action"]=="list":
            start=args["offset"]
            data=dict(index=p.index,total=len(p.tracks),tracks=[track(i) for i in range(start,min(len(p.tracks),start+args["limit"]))])
        if name=="get_lyrics":
            data=dict(lines=[dict(startMs=4800,text="乙"),dict(startMs=250,text="甲")])
        items=[dict(type="text",text=json.dumps(data))]
        if args.get("includeArtwork"):
            items.append(dict(type="image",mimeType="image/png",data="QQ=="))
        self.send_response(200)
        self.end_headers()
        self.wfile.write(d.encode({"result":{"content":items}}))


class Protocol(unittest.TestCase):
    def test_android_wire_vectors(self):
        ticket,nonce=bytes(range(16)),bytes(range(12))
        pairing=d.Pairing(CODE)
        ciphertext=pairing.up.encrypt(nonce,b'{"name":"state"}',ticket)
        self.assertEqual(ciphertext.hex(),"43618fd5ee3873fd1f78d5ce4ee27bae6844ea83a6934a97b36f0053896b6a14")
        self.assertEqual(pairing.down.encrypt(nonce,b'{"playing":true}',ticket+nonce).hex(),
                         "2c9eeaec3b3c867071f5ec6d85f447ff199d144d0f3b2a98ed07b82438c724d7")
        with self.assertRaises(d.InvalidTag):
            pairing.up.decrypt(nonce,ciphertext,nonce)

    def test_expiry_and_binding(self):
        p=d.Pairing(CODE)
        with patch.object(d.time,"monotonic",return_value=10):
            ticket=p.issue("peer1")
        nonce=secrets.token_bytes(12)
        packet=ticket+nonce+p.up.encrypt(nonce,b"{}",ticket)
        with self.assertRaises(d.InvalidTag):
            p.open("peer2",packet)
        with patch.object(d.time,"monotonic",return_value=25), self.assertRaises(d.InvalidTag):
            p.open("peer1",packet)

    def test_interface_filter(self):
        def nic(ip,mask="255.255.255.0"):
            return SimpleNamespace(address=ip,netmask=mask,family=d.socket.AF_INET,ptp=None)
        interfaces={"home":[nic("192.168.1.80"),nic("127.0.0.1"),nic("100.83.1.3"),nic("1.1.1.1"),nic("10.0.0.1","0.0.0.0")],
                    "down":[nic("10.0.0.2")]}
        with patch.object(d.psutil,"net_if_addrs",return_value=interfaces),patch.object(d.psutil,
                "net_if_stats",return_value={"home":SimpleNamespace(isup=True),"down":SimpleNamespace(isup=False)}):
            self.assertEqual(list(d.interfaces()),[ipaddress.IPv4Interface("192.168.1.80/24")])


class Integration(unittest.TestCase):
    def start(self,server):
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever,args=(.02,),daemon=True).start()
        return server

    def setUp(self):
        f=self.start(ThreadingHTTPServer(("127.0.0.1",0),Fixture))
        f.index=3
        f.tracks=list(range(7))
        f.playing=True
        f.seek=0
        f.volume=.5
        f.ops=[]
        self.fixture=f
        self.lan=self.start(d.Server(ipaddress.IPv4Interface("127.0.0.1/32"),0,
                                     d.Player(f.server_port,"mock-secret"),CODE))
        self.client=d.Pairing(CODE)

    def http(self,method,path,payload=None,status=200):
        c=http.client.HTTPConnection("127.0.0.1",self.lan.server_port,timeout=5)
        try:
            c.request(method,path,payload,{"Content-Type":d.MIME})
            r=c.getresponse()
            self.assertEqual(r.status,status)
            return r.read()
        finally:
            c.close()

    def prepare(self,name,client=None,**kwargs):
        ticket=self.http("GET",d.PATH+"/ticket")
        nonce=secrets.token_bytes(12)
        body=d.encode(dict(name=name,**kwargs))
        return ticket+nonce+(client or self.client).up.encrypt(nonce,body,ticket)

    def request(self,name,**kwargs):
        packet=self.prepare(name,**kwargs)
        result=self.http("POST",d.PATH,packet)
        self.assertNotIn("隐私曲目".encode(), result)
        self.assertNotIn(b"mock-secret",result)
        return json.loads(self.client.down.decrypt(result[:12],result[12:],packet[:28]))

    def test_replay_tamper_and_authorization(self):
        self.assertFalse(self.lan.verify_request(None,("10.2.3.4",1234)))
        bad=self.prepare("next",client=d.Pairing("wrong"))
        self.http("POST",d.PATH,bad,401)
        msg=self.prepare("next")
        self.http("POST",d.PATH,msg[:-1]+bytes([msg[-1]^1]),401)
        self.assertEqual(self.fixture.ops,[])
        single=self.prepare("next")
        self.http("POST",d.PATH,single)
        self.http("POST",d.PATH,single,401)
        self.assertEqual(self.fixture.index,4)
        self.lan.player.token="invalid"
        self.assertEqual(self.request("state"),{"error":403})

    def test_browse_without_playback(self):
        self.fixture.tracks=list(range(120))
        first=self.request("queue",value=3)
        self.assertEqual(len(first["tracks"]),28)
        window=self.request("queue",value=72)
        self.assertEqual(window["index"],3)
        self.assertEqual(len(window["tracks"]),50)
        self.assertEqual(self.fixture.index,3)
        target=next(t for t in window["tracks"] if t["index"]==72)
        self.assertEqual(self.request("play-at",value=72,expected=target["trackId"])["queueIndex"],72)
        self.assertEqual(self.request("queue",value=-1),{"error":400})

    def test_control_and_queue(self):
        first=self.request("state")
        self.assertEqual(first["title"],"隐私曲目 3")
        self.assertTrue(first["cover"].startswith("data:image/png;base64,"))
        self.assertNotIn("cover",self.request("state",tag=first["tag"]))
        self.assertFalse(self.request("pause")["playing"])
        self.assertTrue(self.request("play")["playing"])
        self.assertEqual(self.request("seek",value=44)["position"],44)
        self.assertEqual(self.request("volume",value=.75)["volume"],.75)
        self.assertEqual(self.request("next")["queueIndex"],4)
        self.assertEqual(self.request("prev")["queueIndex"],3)
        items=self.request("queue")
        self.assertEqual(len(items["tracks"]),5)
        self.assertEqual(items["tracks"][2]["trackId"],first["trackId"])
        self.assertNotIn("tracks",self.request("queue",tag=items["tag"]))
        nxt=items["tracks"][3]
        self.assertIn("cover",nxt)
        self.assertEqual(self.request("play-at",value=4,expected=nxt["trackId"])["queueIndex"],4)
        self.fixture.tracks[2]=9
        stale=self.request("play-at",value=2,expected=items["tracks"][1]["trackId"])
        self.assertEqual(stale,{"error":409})
        lyrics=self.request("lyrics")
        self.assertEqual([l["time"] for l in lyrics["lines"]],[.25,4.8])

    def test_unexpected_commands_do_not_reach_mcp(self):
        for name,value in [("execute",None),("volume",2),("seek",-1),("play-at",.25),("next-any",1),("seek",True)]:
            self.assertEqual(self.request(name,value=value),{"error":400})
        self.assertEqual(self.fixture.ops,[])


if __name__=="__main__":
    unittest.main()
