"""Regressions fixed in 4.0 and concurrent use of one connection. Live cases need the disposable smoke client."""
import concurrent.futures
import math
import os
from pathlib import Path
import sys
import time
import unittest

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"tests"))
import client as server
import test_v3

@unittest.skipUnless(os.getenv("MCP_SMOKE")=="1","only in isolated smoke profile")
class Live(unittest.TestCase):
    setUp=test_v3.Live.setUp
    q=test_v3.Live.q

    def test_remainder_across_zero(self):
        region={"from":[-9,280,0],"to":[8,280,0]}
        for axis in ("x%3==1","(0-x)%3==2","x%(0-3)==0-2"):
            with self.subTest(formula=axis):
                self.assertEqual(self.q("scan",mode="find",mask=dict(where=axis),**region)["data"],
                                 [[[x,280,0],"air"] for x in range(-9,9) if x%3==1])

    def test_corner_order(self):
        x,y,z=map(math.floor,self.q("state")["pos"])
        lo,hi=[x-3,y-4,z-2],[x+3,y,z+2]
        for mode in ("counts","rle","find"):
            expected=self.q("scan",**{"from":lo,"to":hi},mode=mode)
            for a,b in ((hi,lo),([lo[0],hi[1],lo[2]],[hi[0],lo[1],hi[2]])):
                self.assertEqual(self.q("scan",**{"from":a,"to":b},mode=mode),expected)

    def test_concurrent_reads(self):
        x,y,z=map(math.floor,self.q("state")["pos"])
        points=[[x+i%8-4,y-1-i//64,z+i//8%8-4] for i in range(256)]
        blocks=self.q("block",points=points)
        expected=[blocks["palette"][k] for k in blocks["data"]]
        with concurrent.futures.ThreadPoolExecutor(64) as pool:
            replies=list(pool.map(lambda p:server.game("block",dict(pos=p)),points*4))
        self.assertEqual([r.get("block") for r in replies],expected*4)

    def test_reads_follow_writes(self):
        q=self.q
        x,_,z=map(math.floor,q("state")["pos"])
        at=[x+2,252,z+2]
        blocks=["minecraft:gold_block","minecraft:dirt"]
        try:
            for i in range(30):
                time.sleep(.004*(i%13))
                q("edit",boxes=[{"from":at,"block":blocks[i%2]}])
                self.assertEqual(q("block",pos=at)["block"],blocks[i%2])
                q("command",text="item replace entity @s hotbar.0 with stone %d"%(i+1))
                self.assertEqual(q("inventory")["slots"]["36"],["stone",i+1])
                q("world",op="hunger",value=5+i%9)
                self.assertEqual(q("state")["hunger"],5+i%9)
                q("undo")
                self.assertEqual(q("scan",**{"from":at,"to":at}),{"air":1})
        finally:
            q("world",op="hunger",value=20)
            q("command",text="item replace entity @s hotbar.0 with air")
            server.game("command",dict(text="setblock %d %d %d air"%tuple(at)))

    @unittest.skipUnless(os.getenv("MCP_MODS")=="1","needs optional mod fixtures")
    def test_drawers_without_a_pause(self):
        q=self.q
        at=[2,215,0]
        server.game("command",dict(text="fill 0 215 0 2 215 0 air"))
        q("command",text="setblock 0 215 0 storagedrawers:oak_full_drawers_1")
        try:
            q("history",op="copy",name="drawer",**{"from":[0,215,0],"to":[0,215,0]})
            self.assertNotIn("Validate",str(q("history",op="export",name="drawer",includeData=True)))
            paste=[{"from":at,"paste":"drawer","overwriteEntities":True}]
            q("edit",boxes=paste)
            for _ in range(8):
                q("edit",boxes=paste)
                self.assertEqual(q("undo")["conflicts"],0)
                self.assertEqual(q("history",op="redo")["conflicts"],0)
        finally:
            server.game("command",dict(text="fill 0 215 0 2 215 0 air"))

    def test_reads_during_actions(self):
        begin=time.monotonic()
        with concurrent.futures.ThreadPoolExecutor(1) as pool:
            action=pool.submit(server.game,"actions",dict(do="repeat 4 { wait 5 }"))
            time.sleep(.1)
            started=time.monotonic()
            for _ in range(20):self.assertIn("hp",server.game("state",{}))
            self.assertLess(time.monotonic()-started,.9)
            self.assertFalse(action.done())
            # Real time: the client clock follows the server and may jump by a tick.
            self.assertEqual(action.result()["steps"],4)
            self.assertGreater(time.monotonic()-begin,.95)

if __name__=="__main__":unittest.main()
