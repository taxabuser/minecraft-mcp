"""Stateless request optimizations, live cases only in the throwaway profile."""
import base64
import json
import os
from pathlib import Path
import struct
import sys
import unittest

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server
import test_v3

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in isolated smoke profile")
class Live(unittest.TestCase):
    setUp=test_v3.Live.setUp
    q=test_v3.Live.q

    def test_reads(self):
        self.assertEqual(set(self.q("state",fields=["pos","mspt"])),{"pos","mspt"})
        self.assertEqual(set(self.q("inventory",layout=True,pick=["size","type"])),{"size","type"})
        out=self.q("inventory",layout=True,maxBytes=256)
        self.assertTrue(out["overBudget"])
        self.assertLessEqual(len(server.encode(out).encode()),256)
        points=[[0,250,0],[1,250,1],[110000,94,0],[0,250,0]]
        reply=server.invoke("read",dict(tool="block",args=dict(points=points,pick=["data"],loadChunks=False)))
        data=json.loads(reply["content"][0]["text"])
        self.assertEqual(data["unloaded"],1)
        self.assertEqual(data["data"],[0,0,-1,0])
        self.assertEqual(data["palette"],[self.q("block",pos=points[0])["block"]])
        self.assertIn("error",server.game("block",dict(pos=points[2],loadChunks=False)))
        self.assertIn("error",server.game("scan",{"from":points[2],"to":points[2],"loadChunks":False}))

    def test_wait(self):
        task=server.game("world",dict(op="trace",points=[[0,250,0]],ticks=12,waitMs=5))
        self.assertEqual(task["status"],"running")
        done=server.game("jobs",dict(op="status",job=task["job"],waitMs=4000,pick=["samples"]))
        self.assertEqual(done["status"],"done")
        self.assertEqual(done["result"],dict(samples=12,truncated=False))
        self.assertTrue(self.q("jobs",op="status",job=task["job"])["changes"])
        short=server.game("actions",dict(do="wait 2",background=True,waitMs=3000))
        self.assertEqual(short["status"],"done")
        bad=server.game("world",dict(op="trace",points=[[0,251,0]]*2,waitMs=3000,pick=["samples"]))
        self.assertEqual(bad["status"],"failed")
        self.assertIn("Duplicate",bad["reason"])

    def test_mask(self):
        region={"from":[-6,251,-4],"to":[5,251,3]}
        mask=dict(only=["air"],where="(x+z)%2==0")
        before=server.game("scan",dict(region,mode="counts",mask=mask,waitMs=3000))
        self.assertEqual(before["status"],"done")
        self.assertEqual(before["result"]["data"],{"air":48})
        rnd=dict(where="noise(x,y,z)<.35",seed=77)
        hits=self.q("scan",mode="find",mask=rnd,**region)["data"]
        self.assertTrue(0<len(hits)<96)
        self.assertEqual(hits,self.q("scan",mode="find",mask=rnd,**region)["data"])
        args=dict(boxes=[dict(region,block="stone")],mask=mask)
        self.assertEqual(self.q("edit",preview=True,**args)["wouldChange"],48)
        result=self.q("edit",**args)
        try:
            self.assertEqual(result["changed"],48)
            self.assertEqual(self.q("scan",mode="counts",background=True,**region)["data"]["stone"],48)
        finally:
            self.assertEqual(self.q("undo",waitMs=2000)["changed"],48)
        self.assertIn("error",server.game("edit",dict(args,preview=True,mask={"where":"rand()"})))

    def test_crop(self):
        def size(**args):
            png=base64.b64decode(self.q("screenshot",width=240,**args)["png"])
            return struct.unpack(">II",png[16:24])
        w,h=size()
        cw,ch=size(crop=[0,.25,1,.5])
        self.assertEqual(w,cw)
        self.assertAlmostEqual(ch,h/2,delta=2)

    def test_remote_reads(self):
        import time
        q=self.q
        p=[-1500,252,1740]
        before=q("state",fields=["pos","dimension"])
        self.assertFalse(q("world",op="chunk",pos=p,loadChunks=False)["loaded"])
        previous=[job["job"] for job in q("jobs",op="list")]
        chunk=q("world",op="chunk",pos=p)
        self.assertFalse(chunk["wasLoaded"])
        self.assertNotIn("chunk",[job["type"] for job in q("jobs",op="list") if job["job"] not in previous])
        self.assertTrue(chunk["loaded"])
        self.assertEqual([chunk["x"],chunk["z"]],[p[0]//16,p[2]//16])
        self.assertEqual(q("block",pos=p)["block"],"minecraft:air")
        self.assertEqual(q("world",op="inspect",pos=p,pick=["block"]),{"block":"minecraft:air"})
        a=q("block",points=[p,[p[0]+16,p[1],p[2]]])
        self.assertEqual(a["data"],[0,0])
        self.assertEqual(a["unloaded"],0)
        s=q("scan",mode="counts",**{"from":p,"to":[p[0]+17,252,p[2]+2]},waitMs=5000)
        self.assertEqual(s["data"],{"air":54})
        self.assertEqual(s["unloaded"],0)
        self.assertEqual(q("state",fields=["pos","dimension"]),before)
        self.assertIn("error",server.game("command",dict(text="forceload query -1500 1740")))
        for _ in range(50):
            time.sleep(.1)
            if not q("world",op="chunk",pos=p,loadChunks=False)["loaded"]:break
        else:self.fail("Remote read retained a chunk ticket")

    def test_terrain_load(self):
        preview=self.q("edit",origin=[1901,115,1578],preview=True,loadChunks=True,terrain=dict(radius=3),
                       scene=[dict(kind="block",block="glass",snap=True)])
        self.assertEqual(preview["unloaded"],0)
        self.assertEqual(preview["processed"],1)

    def test_load_guards(self):
        points=[[2000+i*16,220,1500] for i in range(17)]
        self.assertIn("error",server.game("block",dict(points=points)))
        self.assertEqual(self.q("block",points=points,loadChunks=False)["unloaded"],17)
        with self.assertRaises(ValueError):
            server.game("world",dict(op="lever",loadChunks=True,pos=points[0]))
