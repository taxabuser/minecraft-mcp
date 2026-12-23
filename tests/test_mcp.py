"""Protocol checks; live test only reads the running game."""
import base64
import json
from pathlib import Path
import subprocess
import sys
import unittest
import os

ROOT = Path(__file__).resolve().parents[1]

class MCP(unittest.TestCase):
    def setUp(self):
        self.p = subprocess.Popen(["node", ROOT / "bridge/main.js"],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.n = 0
        version = "2025-11-25"
        hello = self.rpc("initialize", protocolVersion=version, capabilities={},
                         clientInfo={"name":"test","version":"1"})
        self.assertEqual(hello["result"]["protocolVersion"], version)
        self.p.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n')

    def tearDown(self):
        self.p.stdin.close()
        self.p.wait(timeout=5)
        self.p.stdout.close()
        self.assertEqual(self.p.returncode, 0)

    def rpc(self, method, **params):
        self.n += 1
        self.p.stdin.write(json.dumps(dict(jsonrpc="2.0", id=self.n, method=method, params=params))+"\n")
        self.p.stdin.flush()
        msg = json.loads(self.p.stdout.readline())
        self.assertEqual(msg["id"], self.n)
        return msg

    def call(self, name, **args):
        return self.rpc("tools/call", name=name, arguments=args)["result"]

    def test_protocol(self):
        self.assertEqual(self.rpc("ping")["result"], {})
        tools = self.rpc("tools/list")["result"]["tools"]
        self.assertEqual(len(tools), len(set(t["name"] for t in tools)))
        self.assertTrue(all(t["inputSchema"]["type"]=="object" for t in tools))
        self.assertEqual(self.rpc("unknown")["error"]["code"], -32601)
        self.assertEqual(self.rpc("tools/call",name="missing")["error"]["code"], -32602)
        for name, args in [("block",dict(pos=[1,2])), ("actions",dict(steps=[dict(op="slot")])),
                           ("edit",dict(boxes=[])), ("state",dict(inventory=1)),
                           ("actions",dict(steps=[dict(op="typo")]))]:
            self.assertTrue(self.call(name,**args)["isError"])

    @unittest.skipUnless(os.getenv("MCP_LIVE"), "requires running game")
    def test_game(self):
        def query(name, **args):
            result = self.call(name, **args)
            self.assertNotIn("isError", result)
            return json.loads(result["content"][0]["text"])
        state = query("state",inventory=True)
        self.assertTrue(state["world"])
        self.assertIn("slots",state["inventory"])
        self.assertIn("minecraft:stone",query("registry",filter="minecraft:stone",kind="block"))
        import math
        pos = [math.floor(x) for x in state["pos"]]
        self.assertIn("block",query("block",pos=pos))
        for mode in ("counts","height","rle","find"):
            res = query("scan",**{"from":pos,"to":pos,"mode":mode})
            self.assertTrue(res)
        self.assertTrue(self.call("scan",**{"from":[0,0,0],"to":[199,199,199]})["isError"])
        for name in ("entities","recipes","screen","inventory"):
            query(name)
        img = self.call("screenshot",width=240)["content"][0]
        self.assertEqual(img["type"], "image")
        self.assertTrue(base64.b64decode(img["data"]).startswith(b"\x89PNG"))

if __name__ == "__main__":
    unittest.main()
