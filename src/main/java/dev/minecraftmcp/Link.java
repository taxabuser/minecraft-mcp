package dev.minecraftmcp;

import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import static dev.minecraftmcp.MinecraftMcp.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Link {
    private static final int PROTOCOL=3,REQUEST_LIMIT=16*1024*1024,REPLY_LIMIT=24*1024*1024,INFLIGHT=256;
    private static final byte OK=0,ERROR=1,CANCEL=2;
    private static final boolean WINDOWS=System.getProperty("os.name").startsWith("Windows");
    private final Predicate<Call> submit;
    private final Semaphore connections=new Semaphore(64);
    private final Semaphore inflight=new Semaphore(INFLIGHT),kilobytes=new Semaphore(65536);
    private volatile Endpoint endpoint;
    private volatile Path announced;

    Link(Predicate<Call> submit){this.submit=submit;}

    void listen(){
        Path dir=Path.of("minecraft-mcp");
        try{
            PrivateDir.open(dir);
            try(var lockFile=FileChannel.open(dir.resolve("v3.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                var lock=lockFile.tryLock()){
                if(lock==null)throw new IOException("Another Minecraft client uses this directory");
                try(var door=Endpoint.open(dir,WINDOWS||Boolean.getBoolean("minecraftmcp.port"))){
                    endpoint=door;
                    LogUtils.getLogger().info("Minecraft MCP ready at {}",door.server.getLocalAddress());
                    var home=System.getProperty("minecraftmcp.home");
                    try{announced=PrivateDir.announce(home!=null?Path.of(home):Path.of(System.getProperty("user.home"),".minecraft-mcp"),Path.of(""));}
                    catch(Exception e){LogUtils.getLogger().warn("Set MINECRAFT_GAME_DIR for the MCP bridge, cannot save the game folder: {}",e.toString());}
                    while(door.server.isOpen()){
                        var client=door.server.accept();
                        if(!connections.tryAcquire()){client.close();continue;}
                        Thread.startVirtualThread(()->{
                            try{serve(client,door);}finally{connections.release();}
                        });
                    }
                }
            }
        }catch(AsynchronousCloseException ignored){
        }catch(Exception e){LogUtils.getLogger().error("Cannot start Minecraft MCP",e);}
    }
    void close(){
        try{
            if(announced!=null)Files.deleteIfExists(announced);
            if(endpoint!=null)endpoint.close();
        }catch(IOException ignored){}
    }

    private static final class Peer {
        final SocketChannel channel;
        private final ReentrantLock lock=new ReentrantLock();
        private volatile long writing=System.nanoTime()|1;
        Peer(SocketChannel channel){this.channel=channel;}
        void send(int id,byte kind,byte[] body)throws IOException{
            var frame=new ByteBuffer[]{ByteBuffer.allocate(9).putInt(body.length).putInt(id).put(kind).flip(),ByteBuffer.wrap(body)};
            lock.lock();
            try{
                writing=System.nanoTime()|1;
                while(frame[1].hasRemaining()||frame[0].hasRemaining())channel.write(frame);
            }finally{writing=0;lock.unlock();}
        }
        void watch(){
            try{
                while(channel.isOpen()){
                    Thread.sleep(5000);
                    long since=writing;
                    if(since!=0&&System.nanoTime()-since>15_000_000_000L)channel.close();
                }
            }catch(InterruptedException|IOException ignored){}
        }
    }
    private static boolean fill(SocketChannel channel,ByteBuffer buffer)throws IOException{
        while(buffer.hasRemaining())if(channel.read(buffer)<0)return false;
        buffer.flip();
        return true;
    }

    private void serve(SocketChannel channel,Endpoint door){
        var peer=new Peer(channel);
        var watchdog=Thread.startVirtualThread(peer::watch);
        var pending=new ConcurrentHashMap<Integer,CompletableFuture<Object>>();
        try(channel){
            if(!door.admits(channel))return;
            var hello=new HashMap<String,Object>(Map.of("protocol",PROTOCOL,"version",version,"world",world));
            if(door.proof!=null)hello.put("proof",door.proof);
            peer.send(0,OK,JSON.toJson(hello).getBytes(UTF_8));
            var head=ByteBuffer.allocate(9);
            while(fill(channel,head.clear())){
                int size=head.getInt(),id=head.getInt();
                if(head.get()==CANCEL){
                    var waiting=pending.get(id);
                    if(waiting!=null)waiting.complete(Map.of("error","Cancelled"));
                    continue;
                }
                if(size<2||size>REQUEST_LIMIT)return;
                int cost=1+size/1024;
                inflight.acquire();
                kilobytes.acquire(cost);
                boolean started=false;
                try{
                    var body=ByteBuffer.allocate(size);
                    if(!fill(channel,body))return;
                    var result=new CompletableFuture<Object>();
                    if(pending.putIfAbsent(id,result)!=null)return;
                    Thread.startVirtualThread(()->{
                        try{answer(peer,id,body.array(),result);}
                        finally{pending.remove(id);kilobytes.release(cost);inflight.release();}
                    });
                    started=true;
                }finally{if(!started){kilobytes.release(cost);inflight.release();}}
            }
        }catch(IOException|InterruptedException e){LogUtils.getLogger().debug("MCP connection closed",e);}
        finally{watchdog.interrupt();}
    }

    private void answer(Peer peer,int id,byte[] data,CompletableFuture<Object> result){
        Object reply;
        byte[] bytes;
        try{
            var req=JsonParser.parseString(new String(data,UTF_8)).getAsJsonObject();
            int waitMs=num(req,"waitMs",0,0,15000);
            var call=new Call(req.get("name").getAsString(),req.getAsJsonObject("arguments"),result,
                System.nanoTime()+TimeUnit.SECONDS.toNanos(19),null);
            if(!submit.test(call))call.fail("Busy");
            reply=result.completeOnTimeout(Map.of("error","Game timeout; check state before retry"),20,TimeUnit.SECONDS).join();
            if(reply instanceof Jobs.Task task){
                boolean direct=call.name().equals("block")||call.name().equals("world")&&!task.name.equals("trace");
                reply=task.reply(direct&&!req.has("waitMs")?8000:waitMs,call.deadline(),direct);
            }
            bytes=JSON.toJson(reply).getBytes(UTF_8);
            check(bytes.length<=REPLY_LIMIT,"larger than 24 MiB, narrow the request");
        }catch(Exception e){
            reply=Map.of("error","Invalid request or result: "+e.getMessage());
            bytes=JSON.toJson(reply).getBytes(UTF_8);
        }
        boolean failed=reply instanceof Map<?,?> m&&m.get("error") instanceof String;
        try{peer.send(id,failed?ERROR:OK,bytes);}
        catch(IOException e){LogUtils.getLogger().debug("MCP reply dropped",e);}
    }
}
