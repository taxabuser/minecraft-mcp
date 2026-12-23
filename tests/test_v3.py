"""Procedural scene, survey and vanilla regression checks. Never run on a normal save."""
import json
import math
import os
from pathlib import Path
import sys
import time
import unittest

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server

def branching():
    return json.loads((ROOT/"examples/branching.json").read_text())

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in isolated smoke profile")
class Live(unittest.TestCase):
    def setUp(self):
        self.assertEqual(server.SOCKET.resolve(),ROOT/"run-smoke/minecraft-mcp/v3.sock")
        s=self.q("state")
        self.assertTrue(s["world"])
        if s["paused"] and s["screen"]=="PauseScreen":
            self.q("actions",steps=[dict(op="resume",ticks=2)])

    def q(self,method,**args):
        r=server.game(method,args)
        if isinstance(r,dict):
            self.assertNotIn("error",r)
            if "job" in r:
                deadline=time.monotonic()+60
                while r["status"] in ("running","paused","stopping"):
                    self.assertLess(time.monotonic(),deadline)
                    time.sleep(.09)
                    r=server.game("jobs",dict(job=r["job"],op="status"))
                self.assertEqual(r["status"],"done",r)
                return r["result"]
        return r

    def test_primitives(self):
        for k in sorted(server.SCENE_KINDS):
            with self.subTest(kind=k):
                node=dict(kind=k,block="stone")
                if k in ("curve","surface"):node.update(xyz=["t*4","sin(pi*t)","v*4"])
                elif k in ("line","bezier","spline","polyline","polygon"):
                    node.update(points=[[0,0,0],[4,0,3],[0,0,4]])
                elif k=="lsystem":node.update(axiom="F",rules={"F":"F[+F][-F]F"})
                elif k=="revolve":node.update(profile=[[0,3],[3,1]])
                elif k!="block":node.update(size=[5]*3)
                if k=="field":node.update(where="x*x+y*y+z*z<12")
                if k=="heightfield":node.update(height="1+floor(4*noise(u,v,0))")
                r=self.q("edit",scene=[node],preview=True,origin=[0,245,0])
                self.assertGreater(r["wouldChange"],0)
                self.assertEqual(r["processed"],r["wouldChange"])
                if k=="box":self.assertEqual(r["processed"],125)
                if k=="surface":self.assertEqual(r["processed"],35)

    def test_branching(self):
        q=self.q
        a=branching()
        a["origin"]=[0,245,0]
        r=q("edit",**a)
        self.assertGreater(r["wouldChange"],10000)
        first=r.pop("sceneRef")
        same=q("edit",sceneRef=first)
        second=same.pop("sceneRef")
        self.assertEqual(r,same)
        with self.assertRaisesRegex(AssertionError,"failed"):
            q("edit",sceneRef=first,preview=False)
        other=q("edit",sceneRef=second,seed=a["seed"]+1)
        self.assertNotEqual(r["processed"],other["processed"])
        self.assertEqual(q("edit",sceneRef=other["sceneRef"],seed=a["seed"],preview=False)["changed"],r["wouldChange"])
        time.sleep(.6)
        self.assertEqual(q("edit",**a)["wouldChange"],0)
        self.assertEqual(q("undo")["changed"],r["wouldChange"])
        self.assertEqual(q("edit",**a)["wouldChange"],r["wouldChange"])

    def test_guardrails(self):
        q=self.q
        base=dict(kind="block",block="quartz_block")
        for bad in [dict(base,block="nosuchblock"),dict(base,at=["1/0",0,0]),dict(base,at=[0,500,0]),
                    dict(base,repeat=5000),dict(use="loop"),dict(base,when="os(3)")]:
            with self.subTest(node=bad),self.assertRaisesRegex(AssertionError,"failed"):
                q("edit",origin=[4,235,0],defs={"loop":{"use":"loop"}},scene=[base,bad])
        self.assertEqual(q("world",op="inspect",pos=[4,235,0])["block"],"minecraft:air")

    def test_mask_history(self):
        q=self.q
        a=dict(origin=[0,235,0],palette=["oak_planks","oak_log"],
               scene=[dict(kind="box",block="=x%2",size=[6,1,1]),dict(kind="block",block=1)])
        self.assertEqual(q("edit",**a)["overlaps"],1)
        b=dict(origin=a["origin"],mask=dict(only=["#planks"],near=["#logs"],exposed=True),
               scene=[dict(kind="box",block="glass",size=[6,1,1])])
        self.assertEqual(q("edit",**b,preview=True)["masked"],4)
        self.assertEqual(q("edit",**b)["changed"],2)
        self.assertEqual(q("undo")["changed"],2)
        self.assertEqual(q("history",op="redo")["changed"],2)
        self.assertEqual(q("undo")["changed"],2)
        q("command",text="setblock 0 235 0 gold_block")
        self.assertEqual(q("undo")["skipped"],1)
        self.assertIn("gold_block",q("world",op="inspect",pos=a["origin"])["block"])
        q("command",text="setblock 0 235 0 air")

    def test_registry(self):
        q=self.q
        for kind in ("block_tag item_tag potion fluid attribute block_entity component profession menu "
                     "recipe_type stat biome enchantment damage banner trim_pattern trim_material dimension_type").split():
            with self.subTest(kind=kind):
                self.assertTrue(q("registry",kind=kind,limit=1))
        def pages(kind):
            rows=[]
            while True:
                page=q("registry",kind=kind,limit=128,offset=len(rows),filter="minecraft:")
                rows.extend(page)
                if len(page)<128:return rows
        ids=pages("block")
        rows=pages("states")
        self.assertGreater(len(ids),1000)
        self.assertCountEqual(ids,[row[0].split("[")[0] for row in rows])
        for state,count,be,props in rows:
            self.assertEqual(count,math.prod(map(len,props.values())),state)
            self.assertIsInstance(be,bool)
            if state.startswith("minecraft:repeater["):self.assertEqual(set(props["delay"]),set("1234"))

    def test_world_coordinates(self):
        q=self.q
        def tile(offset,width):
            return dict(kind="heightfield",block="=smoothstep(0,1,noise(wx/6,0,wz/6))",size=[width,14,10],
                        at=[offset,0,0],height="2+10*fbm(wx/15,seed,wz/15)",where="length(wx,0,wz)<40")
        a=dict(origin=[-5,230,0],seed=7,palette=["glass","stone"])
        self.assertEqual(q("edit",scene=[tile(0,18)],**a)["changed"],180)
        self.assertEqual(q("edit",scene=[tile(0,8),tile(8,10)],preview=True,**a)["matching"],180)
        self.assertEqual(q("undo")["changed"],180)

    def test_survey(self):
        q=self.q
        a=dict(origin=[0,235,0],scene=[dict(kind="hollow",block="stone",size=[9,6,9])])
        self.assertEqual(q("edit",**a)["changed"],290)
        region={"from":[-1,234,-1],"to":[9,241,9]}
        def survey():return q("scan",mode="survey",filter="stone",origin=[0,235,0],
                              start=[1,236,1],goal=[7,236,7],**region)["survey"]
        r=survey()
        self.assertEqual(r["rooms"]["count"],1)
        self.assertEqual(r["rooms"]["examples"][0][1],196)
        self.assertTrue({"detached","offBase","components","largest","analysis"}.isdisjoint(r))
        self.assertEqual(r["route"]["steps"],12)
        self.assertEqual(r["matches"],290)
        self.assertEqual(r["nearest"][0][2],0)
        q("edit",origin=[4,236,1],scene=[dict(kind="box",block="glass",size=[1,4,7])])
        self.assertFalse(survey()["route"]["reachable"])
        self.assertEqual(survey()["rooms"]["count"],2)
        q("undo")
        q("undo")

    def test_environment(self):
        q=self.q
        def cmd(s):return q("command",text=s)
        cmd("fill 16 239 0 20 241 4 glass")
        cmd("setblock 17 240 1 water")
        cmd("setblock 19 240 3 magma_block")
        cmd("setblock 18 240 2 redstone_block")
        cmd("setblock 18 241 2 redstone_lamp")
        cmd("setblock 16 240 2 barrel")
        try:
            r=q("scan",mode="survey",mask={"only":["water"]},**{"from":[16,239,0],"to":[20,241,4]})["survey"]
            self.assertEqual(r["fluids"],1)
            self.assertEqual(r["hazards"],1)
            self.assertGreater(r["lightSources"],0)
            self.assertGreater(r["signalBlocks"],0)
            self.assertEqual(r["matches"],1)
            self.assertEqual(r["blockEntities"],1)
            self.assertTrue(r["biomeSamples"])
            self.assertEqual(q("world",op="inspect",pos=[18,241,2])["neighbors"]["down"][1],15)
        finally:
            cmd("fill 16 239 0 20 241 4 air")

    def test_temporary_chunks(self):
        q=self.q
        a=dict(origin=[700,239,700],scene=[dict(kind="block",block="glass")],loadChunks=True)
        self.assertEqual(q("edit",**a)["changed"],1)
        self.assertEqual(q("undo",loadChunks=True)["changed"],1)
        self.assertEqual(q("edit",preview=True,**a)["wouldChange"],1)
        self.assertIn("error",server.game("command",dict(text="forceload query 700 700")))

    def test_vanilla(self):
        q=self.q
        def cmd(s):return q("command",text=s)
        p=[4,240,0]
        def inspect():return q("world",op="inspect",pos=p)
        cmd("setblock 4 239 0 stone")
        cmd("setblock 4 240 0 repeater[delay=1]")
        a=inspect()
        self.assertIn("4",a["properties"]["delay"])
        args=dict(op="configure",pos=p,properties={"delay":4},expected=a["block"])
        self.assertIn("delay=4",q("world",preview=True,**args)["requested"])
        self.assertEqual(a["block"],inspect()["block"])
        self.assertIn("delay=4",q("world",**args)["block"])
        self.assertIn("error",server.game("world",args))
        cmd("setblock 4 240 0 air")
        cmd("setblock 4 239 0 farmland[moisture=7]")
        cmd("setblock 4 240 0 wheat[age=7]")
        self.assertEqual(inspect()["crop"],[7,7,True])
        cmd("setblock 4 240 0 furnace")
        self.assertIn("device",inspect())
        cmd("fill 4 239 0 4 240 0 air")
        for kind,name in zip(("custom","mined","crafted","used","killed"),("jump","stone","stick","apple","cow")):
            self.assertGreaterEqual(q("world",op="stats",kind=kind,name=name)["value"],0)
        self.assertEqual(len(q("world",op="advancements",filter="story",limit=1)),1)
        self.assertIn("gear",q("world",op="entity"))
        for op,value in (("xp",3),("levels",1),("levels",-1),("air",300)):q("world",op=op,value=value)

    def test_menus(self):
        q=self.q
        def cmd(s):return q("command",text=s)
        def act(op,**kw):return q("actions",steps=[dict(op=op,ticks=5,**kw)])
        saved=q("state")["pos"]
        cmd("fill -2 219 -2 2 219 4 iron_block")
        cmd("tp @s 0.5 220 3.5 180 20")
        hand="item replace entity @s weapon.mainhand with "
        try:
            cmd(hand+"writable_book")
            time.sleep(.35)
            act("book",pages=["MCP","héllo"])
            self.assertEqual(q("world",op="book")["text"],["MCP","héllo"])
            act("book",pages=["MCP"],title="Test")
            self.assertTrue(q("world",op="book")["signed"])
            cmd(hand+"air")
            for b,key in (("brewing_stand","brewing"),("stonecutter","stonecutter"),("loom","loom"),
                          ("crafter","crafter"),("anvil","cost"),("beacon","beacon")):
                if b in ("anvil","beacon"):cmd(hand+"iron_ingot")
                cmd("setblock 0 220 0 "+b)
                time.sleep(4.5 if b=="beacon" else .25)
                act("interact",pos=[0,220,0],face="south")
                inv=q("inventory")
                self.assertIn(key,inv)
                if b=="crafter":
                    act("crafter",slot=6,enabled=False)
                    self.assertEqual(q("world",op="inspect",pos=[0,220,0])["disabled"],[6])
                if b in ("anvil","beacon"):
                    slot=next(int(i) for i,v in inv["slots"].items() if "iron_ingot" in v[0])
                    act("slot",slot=slot,mode="quick_move")
                    if b=="anvil":
                        act("rename",text="MCP")
                        self.assertEqual(q("inventory",slot=2)["name"],"MCP")
                    else:
                        act("beacon",primary="speed")
                        self.assertIn("minecraft:speed",q("inventory")["beacon"])
                act("close")
        finally:
            if q("state")["screen"]:act("close")
            cmd("tp @s "+" ".join(map(str,saved)))
            cmd("fill -2 219 -2 2 220 4 air")
