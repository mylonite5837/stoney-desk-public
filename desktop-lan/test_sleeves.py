import hashlib
import io
import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch
from PIL import Image
import sleeves as s
import test_desk_lan as wire


def picture(i):
    buf=io.BytesIO()
    Image.new("RGB",(625,625),(30*i,0,20)).save(buf,"PNG")
    return buf.getvalue()


class ColdStart(unittest.TestCase):
    start=wire.Integration.start
    setUp=wire.Integration.setUp
    http=wire.Integration.http
    prepare=wire.Integration.prepare
    request=wire.Integration.request

    def test_four_never_played(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            tracks=[]
            for i in [1,2,4,5]:
                url=f"http://p1.music.126.net/cover/{i}.jpg"
                tracks.append(dict(source="local",id=str(i),album=dict(imageUrl=url)))
                if i % 2 == 0:
                    h=hashlib.sha1(url.encode()).hexdigest()
                    f=root/"cache"/"images"/h[:2]/(h+".img")
                    f.parent.mkdir(parents=True,exist_ok=True)
                    f.write_bytes(picture(i))
            (root/"player.json").write_text(json.dumps(dict(tracks=tracks[::-1])))
            def download(host,path,limit):
                return picture(int(path.split("/")[-1][0]))
            cache=s._ArtworkCache()
            self.addCleanup(cache.pool.shutdown)
            with patch.object(s,"_SUPPORT",root),patch.object(s,"artworks",cache.artworks),patch.object(s,"_get",side_effect=download) as get:
                first=self.request("queue")
                for _ in range(150):
                    if not cache.pending:
                        break
                    time.sleep(.02)
                result=self.request("queue",tag=first["tag"])
                self.assertEqual(get.call_count,2)
                self.assertEqual(len({t["cover"] for t in result["tracks"] if t["index"]!=3}),4)
                self.assertEqual(self.fixture.index,3)
                self.assertTrue(all(n=="get_now_playing" and not a["includeArtwork"] or n=="manage_queue" and a["action"]=="list" for n,a in self.fixture.ops))
                self.assertNotIn("tracks",self.request("queue",tag=result["tag"]))

    def test_detail_fallback(self):
        keys=s._keys(dict(source="netease",id="1002",albumId="25"))
        for song,album,valid in [(1002,25,True),(1001,25,False),(1002,26,False)]:
            data=json.dumps(dict(songs=[dict(id=song,album=dict(id=album,picUrl="http://p2.music.126.net/art.jpg"))])).encode()
            with patch.object(s,"_get",side_effect=[data,picture(2)]) as call:
                self.assertEqual(bool(s._resolve(keys,None)),valid)
                self.assertEqual(call.call_count,1+int(valid))

    def test_untrusted_addresses(self):
        with patch.object(s,"_get") as get:
            for raw in ("http://localhost/x","https://p1.music.126.net.evil.net/x","file:///etc/passwd","https://p1.music.126.net@localhost/x"):
                self.assertIsNone(s._cdn(raw))
            get.assert_not_called()
