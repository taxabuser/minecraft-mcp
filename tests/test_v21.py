"""v2.1 portable tests and explicitly opt-in tests in the isolated developer world."""
import json
import os
from pathlib import Path
import sys
import time
import unittest

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in isolated smoke profile")
class Live(unittest.TestCase):
    def setUp(self):
        self.assertEqual(server.SOCKET.resolve(),ROOT/"run-smoke/minecraft-mcp/v3.sock")
        state=self.q("state")
        self.assertTrue(state["world"])
        if state["paused"] and state["screen"]=="PauseScreen":
            self.q("actions",steps=[dict(op="resume",ticks=2)])

    def q(self,method,**args):
        r=server.game(method,args)
        self.assertNotIn("error",r)
        if "job" in r:
            deadline=time.monotonic()+25
            while r["status"] in ("running","paused","stopping"):
                self.assertLess(time.monotonic(),deadline)
                time.sleep(.1)
                r=server.game("jobs",dict(job=r["job"],op="status"))
            self.assertEqual(r["status"],"done",r)
            return r["result"]
        return r

    def test_script(self):
        q=self.q
        q("actions",do="sel 0")
        q("actions",do="let n 0;repeat 4 { if $hp >= 1 {add n 1} else {wait} };sel $n",save="v21",check=True)
        args=dict(fields=["selected","version"],delta=True)
        self.assertEqual(q("state",**args)["selected"],0)
        self.assertEqual(q("state",**args),{})
        self.assertEqual(q("actions",macro="v21")["vars"]["n"],4)
        self.assertEqual(q("state",**args),{"selected":4})
        for tool,method,params in [("read","inventory",{}),("run","world",{"op":"height","pos":[0,80,0]})]:
            r=server.invoke(tool,dict(tool=method,args=params))
            self.assertTrue(json.loads(r["content"][0]["text"]))

    def test_ids(self):
        q=self.q
        q("history",op="import",name="stripe",encoding="repeat_ids",size=[64,1,1],palette=["glass","air"],repeat=32,data=[0,1])
        out=q("history",op="export",name="stripe",compact=True)
        self.assertEqual((out["repeat"],out["data"]),(32,[0,1]))
        self.assertEqual(q("edit",preview=True,palette=["glass","air"],boxes=[{"block":0,"replace":1,"from":[1,216,1]}])["wouldChange"],1)
        self.assertIn("error",server.game("history",dict(op="import",name="invalid",size=[1,1,1],palette=["stone"],data=[0,1],
                            blockEntities=[[0,'{id:"minecraft:chest"}']])))

    def test_schematic(self):
        self.roundtrip(["chest","barrel","oak_sign","furnace"],200)

    @unittest.skipUnless(os.getenv("MCP_MODS")=="1","needs optional mod fixtures")
    def test_modded(self):
        self.roundtrip(["ironchest:iron_chest","ironfurnaces:iron_furnace",
                        "barrel","storagedrawers:oak_full_drawers_1"],210)

    def roundtrip(self,blocks,y):
        q=self.q
        def command(t):self.assertGreater(q("command",text=t)["successes"],0)
        def capture(name,z,**opt):
            q("history",op="copy",name=name,**{"from":[0,y-1,z],"to":[6,y,z]},**opt)
            return q("history",op="export",name=name,includeData=True)
        server.game("command",dict(text=f"fill 0 {y-1} 0 12 {y} 7 air"))
        command(f"fill 0 {y-1} 0 6 {y-1} 0 stone")
        for i,block in enumerate(blocks):
            x=i*2
            pos=[x,y,0]
            command(f"setblock {x} {y} 0 {block}")
            if block=="oak_sign":
                q("world",op="sign_write",pos=pos,lines=["Héllo", "MCP"])
            elif block.startswith("storagedrawers"):
                command("item replace entity @s hotbar.0 with diamond 8")
                a=dict(op="transfer",pos=pos,slot=0,dest=0)
                self.assertEqual(q("world",**a,count=5)["slots"]["0"],["diamond",5])
                self.assertEqual(q("world",**a,count=2,out=True)["slots"]["0"],["diamond",3])
                command("item replace entity @s hotbar.0 with dirt 1")
                self.assertIn("error",server.game("world",dict(a,count=1,out=True)))
                self.assertEqual(q("world",op="container",pos=pos)["slots"]["0"],["diamond",3])
            else:command(f"item replace block {x} {y} 0 container.0 with diamond {i+1}")
        before=capture("original",0)
        self.assertEqual(before["blockEntityCount"],4)
        self.assertNotIn("blockEntities",q("history",op="export",name="original"))
        self.assertNotIn("blockEntities",capture("plain",0,statesOnly=True))
        stem="data_"+str(time.time_ns())
        q("history",op="save",name="original",file=stem)
        q("history",op="load",name="decoded",file=stem)
        self.assertEqual(before,q("history",op="export",name="decoded",includeData=True))
        q("history",op="import",name="manual",**{k:before[k] for k in ("size","palette","data","blockEntities")})
        self.assertEqual(before,q("history",op="export",name="manual",includeData=True))
        box={"from":[0,y-1,4],"paste":"decoded"}
        self.assertEqual(q("edit",boxes=[box])["withData"],4)
        if y==210:
            self.assertEqual(q("world",op="container",pos=[4,y,4])["slots"]["0"],["diamond",3])
            self.assertEqual(q("world",op="container",pos=[6,y,4])["slots"]["0"],["diamond",3])
        self.assertEqual(before,capture("after",4))
        self.assertEqual(q("edit",boxes=[box],preview=True)["conflicts"],4)
        for op in ("undo","redo"):
            self.assertEqual(q("history",op=op)["withData"],4)
        self.assertEqual(before,capture("redone",4))
        command(f"item replace block 0 {y} 4 container.0 with emerald 2")
        self.assertEqual(q("undo")["conflicts"],1)
        self.assertEqual(q("world",op="container",pos=[0,y,4])["slots"]["0"],["emerald",2])
        self.assertEqual(q("edit",boxes=[dict(box,overwriteEntities=True)])["withData"],4)
        q("undo")
        self.assertEqual(q("world",op="container",pos=[0,y,4])["slots"]["0"],["emerald",2])
        self.assertEqual(q("edit",boxes=[{"from":[10,y-1,0],"paste":"manual","rotate":90}])["withData"],4)
        self.assertEqual(q("world",op="container",pos=[10,y,0])["slots"]["0"],["diamond",1])
        if "oak_sign" in blocks:self.assertEqual(q("world",op="sign_read",pos=[10,y,4])["lines"][0],"Héllo")
        q("undo")
