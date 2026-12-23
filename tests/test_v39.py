"""Pipeline, camera and recovery tests. Live cases require the disposable smoke client."""
import base64
import concurrent.futures
import json
import math
import os
from pathlib import Path
import struct
import sys
import time
import unittest

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server
import test_v3

def example():
    return json.loads((ROOT/"examples/pipeline.json").read_text())

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in isolated smoke profile")
class Live(unittest.TestCase):
    setUp=test_v3.Live.setUp
    q=test_v3.Live.q

    def test_height_filter_scatter_apply(self):
        q=self.q
        q("command",text="fill -8 290 -8 8 290 8 stone")
        q("command",text="setblock 0 291 0 stone")
        try:
            a=dict(origin=[0,80,0],seed=27,waitMs=3000,pipeline=[
                dict(op="heightmap",radius=8),dict(op="filter",where="slope==0 && y==291"),
                dict(op="scatter",count=8,distance=4),dict(op="take",count=6),
                dict(op="apply",scene=[dict(kind="block",block="gold_block"),
                    dict(kind="block",at=[0,1,0],when="site+1==sites && sy==291",block="glass")])])
            ref=q("edit",preview=True,origin=[0,295,0],scene=[dict(kind="block",block="stone")])["sceneRef"]
            p=q("edit",**a)
            self.assertEqual(p["stages"],[289,284,8,6])
            self.assertEqual(p["wouldChange"],7)
            self.assertNotIn("sceneRef",p)
            self.assertEqual(q("edit",sceneRef=ref)["wouldChange"],1)
            self.assertEqual(q("edit",**a),p)
            positions=[]
            for _ in range(2):
                applied=q("edit",preview=False,**a)
                try:
                    self.assertEqual(applied["changed"],7)
                    r=q("scan",mode="find",background=True,filter="gold_block",**{"from":[-8,291,-8],"to":[8,292,8]})
                    sites=[v for v,_ in r["data"]]
                    self.assertEqual(len(sites),6)
                    self.assertTrue(all(math.dist(x,y)>=4 for i,x in enumerate(sites) for y in sites[i+1:]))
                    positions.append(sites)
                finally:self.assertEqual(q("undo")["changed"],7)
            self.assertEqual(*positions)
            a["pipeline"][1]["where"]="0"
            empty=q("edit",**a)
            self.assertEqual(empty["processed"],0)
            self.assertNotIn("bounds",empty)
        finally:q("command",text="fill -8 290 -8 8 292 8 air")

    def test_error_recovery(self):
        a=example()
        a["pipeline"][1]["where"]="sqrt(-1)"
        err=server.game("edit",dict(a,preview=False))
        self.assertEqual(err["status"],"failed",err)
        self.assertIn("changed=0",err["reason"])
        self.assertGreater(self.q("edit",**example())["wouldChange"],0)
        self.assertIn("error",server.game("camera",dict(op="overview",**{"from":[0,250,0],"to":[1,251,1]})))
        self.assertTrue(self.q("camera")["attached"])

    def test_cancel_partial_write(self):
        q=self.q
        box={"from":[-40,230,-40],"to":[39,255,39]}
        n=80*26*80
        self.assertEqual(q("scan",mode="counts",**box)["data"],{"air":n})
        start=server.game("edit",dict(boxes=[dict(box,block="stone")],background=True))
        job=start["job"]
        try:
            for _ in range(80):
                info=server.game("jobs",dict(op="status",job=job))
                if info["processed"]>0:break
                time.sleep(.04)
            self.assertGreater(info["processed"],0)
            self.assertEqual(server.game("jobs",dict(op="pause",job=job))["status"],"paused")
            time.sleep(.2)
            paused=server.game("jobs",dict(op="status",job=job))["processed"]
            time.sleep(.2)
            self.assertEqual(server.game("jobs",dict(op="status",job=job))["processed"],paused)
        finally:
            server.game("jobs",dict(op="cancel",job=job))
            for _ in range(50):
                info=server.game("jobs",dict(op="status",job=job))
                if info["status"] in ("done","cancelled","failed"):break
                time.sleep(.05)
            counts=q("scan",mode="counts",**box)["data"]
            if counts.get("stone"):self.assertEqual(q("undo")["changed"],counts["stone"])
        self.assertEqual(info["status"],"cancelled",info)
        self.assertTrue(0<counts["stone"]<n)
        self.assertEqual(q("scan",mode="counts",**box)["data"],{"air":n})

    def test_camera_overview(self):
        q=self.q
        box={"from":[-6,181,-3],"to":[6,192,3]}
        q("edit",boxes=[dict(box,block="prismarine")])
        try:
            time.sleep(.5)
            q("camera",op="hud",visible=False)
            q("camera",op="perspective",index=1)
            data=q("camera",op="overview",views=4,width=640,**box)
            self.assertEqual(len({v["yaw"] for v in data["views"]}),4)
            png=base64.b64decode(data["png"])
            self.assertEqual(struct.unpack(">I",png[16:20])[0],640)
            info=q("camera")
            self.assertTrue(info["attached"])
            self.assertFalse(info["hud"])
            self.assertEqual(info["perspective"],"THIRD_PERSON_BACK")
            reply=server.invoke("run",dict(tool="camera",args=dict(op="overview",views=1,**box)))
            self.assertEqual(reply["content"][0]["type"],"image",str(reply)[:160])
            adaptive=base64.b64decode(reply["content"][0]["data"])
            self.assertEqual(struct.unpack(">I",adaptive[16:20])[0],224)
            with concurrent.futures.ThreadPoolExecutor(1) as pool:
                shot=pool.submit(server.game,"camera",dict(op="overview",**box))
                time.sleep(.2)
                q("stop")
                self.assertIn("error",shot.result(timeout=5))
            self.assertTrue(q("camera")["attached"])
        finally:
            q("camera",op="reset")
            q("undo")

    def test_area_map(self):
        args={"op":"map","from":[511,100,255],"to":[-512,100,-256],"width":200}
        im=self.q("camera",**args)
        self.assertEqual(struct.unpack(">II",base64.b64decode(im["png"])[16:24]),(200,100))

    def test_perf(self):
        self.assertNotIn("perf",self.q("state"))
        a=self.q("state",fields=["perf"])["perf"]
        b=self.q("state",fields=["perf"])["perf"]
        self.assertGreater(b["nanos"],a["nanos"])
        self.assertGreaterEqual(a["cpuMs"],0)
        self.assertGreater(a["fpsLimit"],0)
        self.assertTrue(0<a["heap"]<=a["committed"]<=a["max"])

    def test_parallel_cancel_and_reuse(self):
        big={"from":[-50,175,-50],"to":[49,274,49]}
        before=self.q("scan",mode="counts",**big)["data"]
        self.assertEqual(sum(before.values()),1000000)
        writer=server.game("edit",dict(boxes=[dict(big,block="stone")],preview=True))
        reader=server.game("scan",dict(big,mode="counts"))
        try:
            self.assertEqual(writer["status"],"running")
            self.assertEqual(reader["status"],"running")
            self.assertNotEqual(writer["job"],reader["job"])
            self.assertTrue(self.q("state",fields=["world"])["world"])
            other=server.game("edit",dict(boxes=[dict(big,block="glass")],preview=True,waitMs=500))
            self.assertEqual(other["status"],"failed",other)
            self.assertIn("busy",other["reason"].lower())
        finally:
            for task in (reader,writer):
                server.game("jobs",dict(op="cancel",job=task["job"]))
        for task in (reader,writer):
            for _ in range(50):
                info=server.game("jobs",dict(op="status",job=task["job"]))
                if info["status"]=="cancelled":break
                time.sleep(.05)
            self.assertEqual(info["status"],"cancelled",info)
        self.assertEqual(self.q("scan",mode="counts",**big)["data"],before)
        self.assertTrue(self.q("edit",**example())["wouldChange"])

    def test_pipeline_block_limit(self):
        a=example()
        a["pipeline"]=[dict(op="heightmap",radius=40),a["pipeline"][-1]]
        response=server.game("edit",dict(a,preview=False))
        self.assertEqual(response["status"],"failed",response)
        self.assertIn("4096",response["reason"])
        self.assertIn("changed=0",response["reason"])
        a["pipeline"].insert(1,dict(op="take",count=2))
        preview=self.q("edit",**a)
        self.assertEqual(preview["stages"],[6561,2])
        self.assertEqual(preview["processed"],9)

    def test_pipeline_chunk_loading(self):
        plan=dict(origin=[12008,80,12008],waitMs=5000,pipeline=[
            dict(op="heightmap",radius=3),dict(op="take",count=2),
            dict(op="apply",scene=[dict(kind="block",block="glass")])])
        unavailable=server.game("edit",dict(plan,loadChunks=False))
        self.assertEqual(unavailable["status"],"failed",unavailable)
        self.assertIn("terrain window",unavailable["reason"])
        result=self.q("edit",loadChunks=True,**plan)
        self.assertEqual(result["stages"],[49,2])
        self.assertEqual(result["processed"],2)
        self.assertEqual(result["unloaded"],0)
        self.assertIn("wouldChange",result)
