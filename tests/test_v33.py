"""Private integrated-server tests for Minecraft MCP 3.3."""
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
    q=test_v3.Live.q

    def cmd(self,text):
        return self.q("command",text=text)

    def w(self,op,**kw):
        return self.q("world",op=op,**kw)

    def act(self,op,**kw):
        return self.q("actions",steps=[dict(op=op,ticks=5,**kw)])

    def setUp(self):
        test_v3.Live.setUp(self)
        self.saved=self.q("state")["pos"]
        self.cmd("fill -20 221 -10 -4 221 6 iron_block")
        self.cmd("tp @s -11.5 222 3.5 180 20")
        time.sleep(.25)

    def tearDown(self):
        if self.q("state")["screen"]:self.act("close")
        for text in ("kill @e[tag=mcp33]", "fill -20 221 -10 -4 239 6 air","tp @s "+" ".join(map(str,self.saved))):
            server.game("command",dict(text=text))
        time.sleep(.25)

    def test_all_menus(self):
        registered=set(self.q("registry",kind="menu",filter="minecraft:",limit=128))
        seen=set()
        def verify(kind):
            try:
                inv=self.q("inventory",layout=True)
                self.assertEqual(inv["type"],"minecraft:"+kind)
                screen=self.q("screen")
                self.assertTrue(screen["screen"])
                if kind=="lectern":  # The book is a logical slot, not a clickable item.
                    self.assertEqual((len(screen.get("slots",[])),len(inv["layout"])),(0,1))
                else:self.assertEqual(len(screen["slots"]),len(inv["layout"]))
                for i,row in enumerate(inv["layout"]):
                    self.assertEqual((row[0],len(row)),(i,8))
                seen.add(inv["type"])
            finally:
                if self.q("state")["screen"]:self.act("close")
        self.assertEqual(self.q("inventory",layout=True)["type"],"player")
        for rows in range(1,7):
            self.cmd("mcp_test_chest "+str(rows))
            time.sleep(.25)
            verify("generic_9x"+str(rows))
        self.cmd("item replace entity @s weapon.mainhand with air")
        blocks={"generic_3x3":"dispenser","crafter_3x3":"crafter","crafting":"crafting_table",
                "enchantment":"enchanting_table","smithing":"smithing_table",
                "lectern":'lectern[has_book=true]{Book:{id:"minecraft:writable_book",count:1,components:{"minecraft:writable_book_content":{pages:["test"]}}}}'}
        for kind in sorted(k.split(":")[1] for k in registered-seen-{"minecraft:merchant"}):
            with self.subTest(kind=kind):
                self.cmd("setblock -12 222 0 "+blocks.get(kind,kind))
                time.sleep(.25)
                self.act("interact",pos=[-12,222,0],face="south")
                verify(kind)
        self.cmd("setblock -12 222 0 air")
        self.cmd('summon villager -11.5 222 0.5 {Tags:["mcp33"],NoAI:1b,VillagerData:{profession:"minecraft:farmer",level:2,type:"minecraft:plains"},Offers:{Recipes:[{buy:{id:"minecraft:emerald",count:1},sell:{id:"minecraft:bread",count:2},maxUses:5,uses:2}]}}')
        time.sleep(.3)
        vid=self.q("entities",filter="villager",radius=5)[0][0]
        self.assertEqual(self.w("offers",entity=vid)["offers"][0][4],2)
        self.assertEqual(self.w("restock",entity=vid)["offers"][0][4],0)
        self.cmd("give @s emerald 8")
        time.sleep(.25)
        self.act("interact",entity=vid)
        self.act("trade",index=0)
        self.assertIn("bread",self.q("inventory")["slots"]["2"][0])
        self.act("slot",slot=2,mode="quick_move")
        verify("merchant")
        offer=self.w("offers",entity=vid)["offers"][0]
        self.assertEqual(offer[4:6],[5,5])
        self.assertTrue(offer[-1])
        self.assertEqual(seen,registered)

    def test_circuit(self):
        points=[[-15+i,222,0] for i in range(5)]
        self.cmd("setblock -14 222 0 redstone_wire")
        self.cmd("setblock -13 222 0 repeater[facing=west,delay=2]")
        self.cmd("setblock -12 222 0 repeater[facing=west,delay=2]")
        self.cmd("setblock -11 222 0 redstone_lamp")
        trace=server.game("world",dict(op="trace",points=points,ticks=36))
        time.sleep(.25)
        self.cmd("setblock -15 222 0 redstone_block")
        trace=self.q("jobs",op="status",job=trace["job"])
        self.assertEqual(trace["samples"],36)
        self.assertFalse(trace["truncated"])
        self.assertEqual([r[1] for r in trace["changes"][:5]],list(range(5)))
        power={i:min(r[0] for r in trace["changes"] if r[1]==i and r[4]>0) for i in (0,1,2,3)}
        # A command can arrive between ticks. Compare two scheduled block ticks.
        self.assertEqual(power[3]-power[2],4)
        self.assertLess(power[1],power[2])
        self.assertTrue(any("lit=true" in trace["palette"][r[2]] for r in trace["changes"] if r[1]==4))
        circuit=self.w("circuit",pos=points[0],to=points[-1])
        self.assertEqual(circuit["count"],5)
        self.assertIn([2,"east",15,15],circuit["faces"])
        self.assertTrue(self.w("circuit",pos=points[0],to=points[-1],limit=1)["truncated"])

    def test_fluids_and_gravity(self):
        p=[-13,222,-3]
        self.cmd("fill -15 222 -5 -11 222 -1 glass")
        self.cmd("fill -14 222 -4 -12 222 -2 air")
        dry=self.w("fluid",pos=p,name="water",preview=True)
        self.assertNotIn("fluid",dry)
        self.assertIn("error",server.game("world",dict(op="fluid",pos=p,name="water",expected="minecraft:stone")))
        wet=self.w("fluid",pos=p,name="water",expected=dry["before"])
        self.assertTrue(wet["fluid"]["source"])
        self.w("schedule",pos=p,kind="fluid",ticks=2)
        time.sleep(.5)
        self.assertFalse(self.w("physics",pos=[-12,222,-3])["fluid"]["source"])
        self.w("fluid",pos=p,name="empty")
        self.cmd("setblock -13 222 -3 stone_slab")
        self.assertIn("waterlogged=true",self.w("fluid",pos=p,name="water")["block"])
        self.assertIn("error",server.game("world",dict(op="fluid",pos=p,name="lava")))
        self.cmd("setblock -9 226 -3 sand")
        time.sleep(1.2)
        sand=self.w("schedule",pos=[-9,222,-3],kind="block",ticks=4)
        self.assertTrue(sand["gravityBlock"] and not sand["freeBelow"])
        self.assertEqual(sand["pending"],1)

    def test_mobs_and_village(self):
        self.cmd('summon cow -10 222 0 {Tags:["mcp33"]}')
        time.sleep(.3)
        eid=self.q("entities",filter="cow",radius=8)[0][0]
        goal=[-16,222,0]
        self.assertTrue(self.w("behavior",entity=eid)["ai"])
        self.assertEqual(self.w("home",entity=eid,pos=goal,radius=6)["home"],[goal,6])
        self.w("face",entity=eid,pos=goal)
        self.assertTrue(self.w("aggressive",entity=eid,enabled=True)["aggressive"])
        self.assertTrue(self.w("navigate",entity=eid,pos=goal,preview=True)["canReach"])
        self.assertTrue(self.w("navigate",entity=eid,pos=goal,speed=1.1)["accepted"])
        self.assertFalse(self.w("halt",entity=eid)["moving"])
        self.assertNotIn("home",self.w("clear_home",entity=eid))
        self.cmd("time set day")
        self.cmd("setblock -12 222 0 composter")
        self.cmd("setblock -13 222 0 bell")
        self.cmd('summon villager -11.5 222 1.5 {Tags:["mcp33"]}')
        for _ in range(60):
            time.sleep(.2)
            v=self.w("village",pos=[-12,222,0],radius=10)
            if v["isVillage"]:break
        self.assertGreaterEqual(v["count"],2)
        self.assertEqual(v["population"],1)
        self.assertTrue(v["isVillage"],v)
        self.assertEqual(self.w("raid_start",value=2)["omen"],2)
        self.assertTrue(self.w("raid")["raid"])
        self.assertTrue(self.w("raid_stop")["stopped"])

    def test_generation(self):
        for kind,name in [("structure","igloo"),("feature","oak"),("biome","desert")]:
            self.assertIn("minecraft:"+name,self.w("generation",kind=kind,filter=name))
        p=[-12,222,0]
        self.assertTrue(self.w("structure",name="igloo",pos=p,preview=True)["preview"])
        self.assertEqual(self.w("structure",name="igloo",pos=[32,90,32])["result"],1)
        args=dict(pos=[-18,216,-7],to=[-6,229,6],name="desert")
        b=self.w("biome_fill",preview=True,**args)
        self.assertEqual(b["bounds"],[[-20,216,-8],[-5,231,7]])
        self.assertEqual(self.w("biome_fill",**args)["changed"],b["cells"])
        self.assertIn("desert",self.w("inspect",pos=p)["biome"])
        self.cmd("setblock -12 221 0 dirt")
        self.assertTrue(self.w("feature",name="oak",pos=p,preview=True)["preview"])
        self.assertEqual(self.w("feature",name="oak",pos=p)["result"],1)
        self.assertIn("oak_log",self.w("physics",pos=p)["block"])

    def test_portals(self):
        p=[-13,222,-2]
        self.cmd("fill -14 221 -2 -11 225 -2 obsidian")
        self.cmd("fill -13 222 -2 -12 224 -2 air")
        self.assertTrue(self.w("portal",pos=p)["emptyFrame"])
        self.assertFalse(self.w("ignite",pos=p,preview=True)["complete"])
        self.assertTrue(self.w("ignite",pos=p)["complete"])
        self.assertEqual(self.w("portals",pos=p,radius=4)["count"],6)
        self.assertIn("minecraft:the_end",self.w("dimensions")["worlds"])
        dest=dict(dimension="the_nether",pos=[-9,90,8])
        self.assertEqual(self.w("project",**dest)["pos"],[-2,90,1])
        self.assertEqual(self.w("travel",preview=True,**dest)["pos"],dest["pos"])
        self.assertEqual(self.w("dimensions")["current"],"minecraft:overworld")

    def test_trace_cancel(self):
        points=[[-13,221,-2]]
        task=server.game("world",dict(op="trace",points=points,ticks=200))
        self.assertEqual(task["type"],"trace")
        job=task["job"]
        time.sleep(.2)
        self.assertEqual(server.game("jobs",dict(op="pause",job=job))["status"],"paused")
        self.assertEqual(server.game("jobs",dict(op="resume",job=job))["status"],"running")
        self.q("stop")
        time.sleep(.2)
        self.assertEqual(server.game("jobs",dict(op="status",job=job))["status"],"cancelled")
        self.assertEqual(self.w("trace",points=points,ticks=2)["samples"],2)

    def test_travel(self):
        def arrive(dim):
            for _ in range(120):
                time.sleep(.25)
                state=server.game("state",{})
                if state.get("dimension")==dim and not state["screen"]:return
            self.fail(str(state))
        self.assertTrue(self.w("travel",dimension="the_nether",pos=[2,140,2])["moved"])
        arrive("the_nether")
        self.assertEqual(self.w("dimensions")["current"],"minecraft:the_nether")
        self.assertTrue(self.w("travel",dimension="overworld",pos=[-12,222,3])["moved"])
        arrive("overworld")

    def test_player_menus(self):
        def show(screen,kind):
            self.act("inventory")
            self.assertEqual(self.q("screen")["screen"],screen)
            self.assertEqual(self.q("inventory",layout=True)["type"],kind)
            self.act("close")
        show("CreativeModeInventoryScreen","creative")
        self.cmd("gamemode survival")
        try:
            time.sleep(.25)
            show("InventoryScreen","player")
            self.cmd('summon horse ~ ~ ~ {Tags:["mcp33"],Tame:1b,NoAI:1b}')
            self.cmd("ride @s mount @e[tag=mcp33,type=horse,limit=1]")
            time.sleep(.25)
            show("HorseInventoryScreen","horse")
            self.cmd("ride @s dismount")
        finally:
            if self.q("state")["screen"]:self.act("close")
            self.cmd("gamemode creative")
