"""MCP 3.2 procedural geometry and compact spatial analysis."""
import json
import math
import os
import unittest
from pathlib import Path
import sys

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server
import test_v3

def arc():
    return json.loads((ROOT/"examples/arc.json").read_text())

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in isolated smoke profile")
class Live(unittest.TestCase):
    setUp=test_v3.Live.setUp
    q=test_v3.Live.q

    def scan(self,p,q,**kw):
        return self.q("scan",mode="survey",analysis=True,**{"from":p,"to":q},**kw)["survey"]

    def test_arc(self):
        q=self.q
        args=dict(arc(),origin=[0,147,0])
        r=q("edit",**args)
        self.assertGreater(r["processed"],20000)
        self.assertGreater(r["materialOverwrites"],0)
        self.assertEqual(r["scatter"],[58,58])
        self.assertEqual(r["occupied"],0)
        ref=r["sceneRef"]
        made=q("edit",sceneRef=ref,preview=False)
        try:
            self.assertEqual(made["changed"],r["processed"])
            verified=q("scan",mode="verify",sceneRef=ref)
            self.assertEqual(verified["verification"],"match")
            self.assertEqual(verified["checked"],made["changed"])
            self.assertEqual(q("edit",sceneRef=ref)["wouldChange"],0)
            a=self.scan([-48,131,-21],[48,184,20])
            self.assertEqual(a["analysis"]["filled"],r["processed"])
            self.assertEqual(a["analysis"]["bounds"],r["bounds"])
            self.assertEqual(a["analysis"]["size"],[hi-lo+1 for lo,hi in zip(*r["bounds"])])
            view=q("camera",op="scout",index=0,**{"from":r["bounds"][0],"to":r["bounds"][1]})
            self.assertGreater(view["views"][0][1],0)
            self.assertFalse(q("camera")["attached"])
        finally:
            q("camera",op="reset")
            self.assertEqual(q("undo")["changed"],made["changed"])

    def test_formulas(self):
        q=self.q
        def count(expr):
            return q("edit",origin=[0,255,0],preview=True,scene=[
                dict(kind="field",size=[9]*3,where=expr,block="stone")])["wouldChange"]
        box="box(x-4,y-4,z-4,2,2,2)"
        sph="sphere(x-4,y-4,z-4,1)"
        self.assertEqual(count(f"intersect({box},{sph},0)<=0"),7)
        self.assertEqual(count(f"subtract({box},{sph},0)<=0"),124)
        self.assertEqual(count(f"union({box},{sph},0)<=0"),125)
        self.assertEqual(count("edge(x,y,z)>=0&&voronoi(x,y,z)>=0&&warp(x,y,z,1)<=1"),729)
        for node in (dict(kind="lsystem",axiom="[F"),dict(kind="block",when="ground(0,0)"),
                     dict(kind="lsystem",axiom="F",rules={"F":"FFFF"},iterations=10),
                     dict(kind="block",scatter=[2,3,0])):
            with self.assertRaisesRegex(AssertionError,"failed"):
                q("edit",scene=[dict(node,block="stone")],origin=[5,254,0])

    def test_terrain(self):
        q=self.q
        origin=[25,238,25]
        q("edit",origin=origin,scene=[dict(kind="heightfield",size=[6,7,5],height="1+x",solid=True,block="stone")])
        try:
            args=dict(origin=origin,terrain=dict(radius=6,mode="surface"),scene=[
                dict(kind="box",size=[6,1,1],block="glass",drape=True),
                dict(kind="block",at=[3,0,1],block="gold_block",snap=True),
                dict(kind="field",at=[0,0,2],size=[6,8,1],block="quartz_block",where="wy==ground(wx,wz)")])
            ref=q("edit",**args,preview=True)["sceneRef"]
            self.assertEqual(q("edit",sceneRef=ref,preview=False)["changed"],13)
            try:
                self.assertEqual(q("edit",sceneRef=ref)["matching"],13)
                self.assertEqual(q("edit",**args,preview=True)["matching"],0)
                for pos,b in [([28,242,26],"gold_block"),([30,244,25],"glass"),([26,240,27],"quartz_block")]:
                    self.assertIn(b,q("world",op="inspect",pos=pos)["block"])
            finally:q("undo")
        finally:q("undo")

    def test_scatter(self):
        q=self.q
        r=q("edit",origin=[0,257,0],seed=9,scene=[dict(kind="block",block="lapis_block",repeat=26,scatter=[35,35,5])])
        try:
            self.assertEqual(r["scatter"],[26,26])
            hits=self.scan([0,257,0],[34,257,34],filter="lapis",limit=32)["nearest"]
            self.assertEqual(len(hits),26)
            for i,(p,_,_) in enumerate(hits):
                for v,_,_ in hits[:i]:self.assertGreaterEqual(math.dist(p,v),5)
        finally:q("undo")

    def test_shapes(self):
        q=self.q
        a=dict(origin=[-4,252,4],autoOrient=True,scene=[
            dict(kind="line",block="quartz_stairs",points=[[0,0,0],[4,2,0]]),
            dict(kind="line",block="oak_log",points=[[0,0,2],[4,0,2]]),
            dict(kind="line",block="oak_fence",points=[[0,0,4],[4,0,4]]),
            dict(kind="box",block="stone",at=[0,0,7],size=[1,4,1]),
            dict(kind="box",block="ladder",at=[1,0,7],size=[1,4,1]),
            dict(kind="spline",block="glass",at=[0,0,15],section=["3+4*t",3],oval=True,
                 points=[[0,0,0],[4,0,0],[8,0,0]])])
        made=q("edit",**a)
        try:
            for p,token in [([-4,252,4],"facing=east"),([-3,252,8],"west=true"),([-3,252,11],"facing=east"),
                            ([-3,252,6],"axis=x"),([4,252,22],"glass"),([-4,252,22],"air")]:
                self.assertIn(token,q("world",op="inspect",pos=p)["block"])
            self.assertEqual(q("edit",preview=True,**a)["wouldChange"],0)
        finally:self.assertEqual(q("undo")["changed"],made["changed"])

    def test_verify_openings(self):
        q=self.q
        a=dict(origin=[0,255,0],scene=[
            dict(kind="field",size=[9,5,1],block="stone",where="x!=6||y>=3"),
            dict(kind="block",block="air",at=[2,2,0])])
        ref=q("edit",**a,preview=True)["sceneRef"]
        def verify():return q("scan",mode="verify",sceneRef=ref,limit=1)
        self.assertEqual(verify()["diff"]["missing"],41)
        q("edit",sceneRef=ref,preview=False)
        try:
            self.assertEqual(verify()["verification"],"match")
            q("edit",origin=a["origin"],scene=[dict(kind="block",at=[6,0,0],block="glass")])
            try:self.assertEqual(verify()["verification"],"match")
            finally:q("undo")
            q("edit",origin=a["origin"],scene=[dict(kind="block",at=[2,2,0],block="glass"),
                                             dict(kind="block",at=[0,1,0],block="air")])
            try:
                result=verify()
                self.assertEqual(result["verification"],"different")
                self.assertEqual(result["diff"],dict(missing=1,expectedAir=1,wrongState=0,wrongBlock=0))
                self.assertEqual(len(result["sampleDifferences"]),1)
                self.assertEqual(result,verify())
            finally:q("undo")
            self.assertEqual(verify()["verification"],"match")
        finally:q("undo")

    def test_verify_scope(self):
        q=self.q
        a=dict(origin=[0,255,0],scene=[dict(kind="box",size=[2,1,1],block="glass")])
        r=q("edit",**a,preview=True,mask=dict(only=["stone"]))
        self.assertEqual(q("scan",mode="verify",sceneRef=r["sceneRef"])["verification"],"empty")
        r=q("edit",**a,preview=True,mask=dict(airOnly=True))
        q("edit",sceneRef=r["sceneRef"],preview=False)
        try:
            self.assertEqual(q("scan",mode="verify",sceneRef=r["sceneRef"])["checked"],2)
        finally:q("undo")
        self.assertEqual(q("scan",mode="verify",sceneRef=r["sceneRef"])["diff"]["missing"],2)
        remote=q("edit",origin=[9000,255,9000],preview=True,scene=a["scene"])
        check=q("scan",mode="verify",sceneRef=remote["sceneRef"])
        self.assertEqual(check["verification"],"incomplete")
        self.assertEqual(check["diff"]["missing"],0)
        self.assertEqual(check["unloadedAtPreview"],2)
        with self.assertRaisesRegex(AssertionError,"failed"):
            q("scan",mode="verify",sceneRef=r["sceneRef"])

    def test_map_and_diff(self):
        q=self.q
        origin=[0,246,0]
        a=dict(origin=origin,palette=["stone","oak_planks"],scene=[
            dict(kind="box",block="=x%2",size=[9,5,1]),dict(kind="block",block="air",at=[4,2,0]),
            dict(kind="block",block="sea_lantern",at=[4,6,0])])
        made=q("edit",**a)
        try:
            r=self.scan([-1,246,-1],[9,253,1],resolution=16)
            v=r["analysis"]
            self.assertEqual(set(v),{"bounds","size","filled","semantic"})
            self.assertTrue({"offBase","components","largest","detached"}.isdisjoint(r))
            self.assertEqual(v["filled"],45)
            self.assertEqual(v["size"],[9,7,1])
            self.assertEqual(v["semantic"]["counts"][0],r["air"])
            self.assertIn("L","".join(v["semantic"]["layers"]))
            q("edit",origin=origin,scene=[dict(kind="block",block=b,at=pos) for b,pos in
                [("air",[0,0,0]),("glass",[1,0,0]),("glass",[4,2,0])]])
            try:
                diff=q("edit",preview=True,**a)["diff"]
                self.assertEqual(diff,dict(missing=1,wrongBlock=1,expectedAir=1,wrongState=0))
            finally:q("undo")
        finally:self.assertEqual(q("undo")["changed"],made["changed"])
