"""Drives the bridge over stdio for the live tests. Needs Node.js."""
import itertools
import json
import os
from pathlib import Path
import subprocess
import threading

ROOT=Path(__file__).resolve().parents[1]
COMMAND=["node",ROOT/"bridge/main.js"]
SOCKET=Path(os.environ.get("MINECRAFT_GAME_DIR",ROOT/"run"))/"minecraft-mcp/v3.sock"
SCHEMA=json.loads((ROOT/"bridge/schema.json").read_text())
SCENE_KINDS=set(SCHEMA["sceneKinds"])

def encode(value):
    return json.dumps(value,ensure_ascii=False,separators=(",",":"))

class Client:
    def __init__(self):
        self.ids=itertools.count(1)
        self.lock=threading.Lock()
        self.waiting={}
        self.process=subprocess.Popen(COMMAND,stdin=subprocess.PIPE,stdout=subprocess.PIPE)
        threading.Thread(target=self.read,daemon=True).start()

    def read(self):
        for line in self.process.stdout:
            reply=json.loads(line)
            event,box=self.waiting.pop(reply["id"])
            box.append(reply)
            event.set()

    def request(self,method,**params):
        key,event,box=next(self.ids),threading.Event(),[]
        self.waiting[key]=event,box
        with self.lock:
            self.process.stdin.write((encode(dict(jsonrpc="2.0",id=key,method=method,params=params))+"\n").encode())
            self.process.stdin.flush()
        if not event.wait(60):raise TimeoutError(method)
        return box[0]

_client=None
_start=threading.Lock()

def invoke(name,args):
    """The MCP result as a client receives it."""
    global _client
    with _start:
        if _client is None:_client=Client()
    return _client.request("tools/call",name=name,arguments=args)["result"]

def game(name,args):
    """Decoded reply. ValueError means the bridge rejected the call, {"error":...} came from the game."""
    result=invoke(name,args)
    first=result["content"][0]
    if result.get("isError"):
        if result.get("_meta",{}).get("rejected"):raise ValueError(first["text"])
        return {"error":first["text"]}
    if first["type"]=="image":return dict(result.get("_meta",{}),png=first["data"])
    return json.loads(first["text"])
