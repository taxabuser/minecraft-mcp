"""Protocol normalization tests and opt-in mutation tests for the disposable smoke profile."""
import os
import sys
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in a dedicated smoke world")
class Smoke(unittest.TestCase):
    def setUp(self):
        self.assertEqual(server.SOCKET.resolve(), ROOT/"run-smoke/minecraft-mcp/v3.sock")
        state=self.query("state")
        self.assertTrue(state["world"])
        if state["paused"] and state["screen"]=="PauseScreen":
            self.query("actions",steps=[dict(op="resume",ticks=2)])

    def query(self,name_,**args):
        r=server.game(name_,args)
        if isinstance(r,dict):
            self.assertNotIn("error",r)
            if "job" in r and name_!="jobs":
                deadline=time.monotonic()+120
                while r["status"] in ("running","paused","stopping"):
                    self.assertLess(time.monotonic(),deadline)
                    time.sleep(.15)
                    r=server.game("jobs",dict(op="status",job=r["job"]))
                self.assertEqual(r["status"],"done",r)
                return r["result"]
        return r

    def test_editor(self):
        q=self.query
        b={"from":[0,188,0],"to":[4,190,3]}
        self.assertEqual(q("edit",boxes=[dict(b,shape="checker",palette=["blue_wool","white_wool"])])["changed"],60)
        q("history",op="copy",name="src",**b)
        before=q("history",op="export",name="src")
        stem="roundtrip_"+str(time.time_ns())
        q("history",op="save",name="src",file=stem)
        q("history",op="load",name="dst",file=stem)
        self.assertEqual(before,q("history",op="export",name="dst"))
        self.assertEqual(q("edit",boxes=[{"from":[10,188,0],"paste":"dst","rotate":90,"scale":2}])["changed"],480)
        for op in ("undo","redo","undo"):
            self.assertEqual(q("history",op=op)["changed"],480)
        self.assertEqual(q("undo")["changed"],60)
        self.assertEqual(q("scan",**b),{"air":60})

    def test_camera(self):
        q=self.query
        for op in ("map","depth"):
            result=server.invoke("camera",dict(op=op,width=32,height=24))
            self.assertEqual(result["content"][0]["type"],"image",str(result)[:160])
        self.assertIsInstance(q("camera",op="visible"),list)
        frames=server.invoke("camera",dict(op="panorama",pos=[2,90,4],width=200))
        self.assertEqual(len(frames["content"]),6,str(frames)[:160])
        self.assertTrue(q("camera")["attached"])
        self.assertTrue(q("registry",kind="syntax",filter="time set"))
        self.assertIn("fps",q("state",fields=["fps"]))

    def test_background(self):
        q=self.query
        box={"from":[-50,175,-50],"to":[49,274,49]}
        self.assertEqual(q("scan",**box)["processed"],1000000)
        self.assertEqual(q("edit",boxes=[dict(box,block="stone")],preview=True)["processed"],1000000)
        a=server.game("actions",dict(steps=[dict(op="wait")]*10000))
        self.assertEqual(a["total"],10000)
        q("jobs",op="pause",job=a["job"])
        q("jobs",op="cancel",job=a["job"])
        time.sleep(.4)
        self.assertEqual(q("jobs",op="status",job=a["job"])["status"],"cancelled")

if __name__=="__main__":
    unittest.main()
