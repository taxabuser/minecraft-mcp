package dev.minecraftmcp;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.client.Minecraft;
import static dev.minecraftmcp.MinecraftMcp.*;

final class ChunkLease {
    private final TicketType type;
    private final Set<ChunkPos> requested=new LinkedHashSet<>();
    private final List<ChunkPos> held=new ArrayList<>();
    private final Deque<ChunkPos> queue=new ArrayDeque<>();
    private CompletableFuture<?> pending;
    private ChunkPos current;
    private int ticks;
    ChunkLease(boolean read){
        type=new TicketType(read?72001L:72002L,TicketType.FLAG_LOADING);
    }
    static boolean remote(Minecraft mc,Call call){
        var a=call.args();
        String name=call.name();
        if(name.equals("world")){
            if(!WorldTools.LOADING_READS.contains(str(a,"op",""))||!a.has("pos"))return false;
        }else if(!name.equals("block")&&!(name.equals("scan")&&a.has("from")&&a.has("to")))return false;
        if(a.has("loadChunks"))return flag(a,"loadChunks");
        var server=mc.getSingleplayerServer();
        if(server==null||server.isPublished()||!server.getWorldData().isAllowCommands())return false;
        var source=mc.level.getChunkSource();
        if(a.has("points")){
            var distinct=new HashSet<ChunkPos>();
            boolean missing=false;
            for(var point:a.getAsJsonArray("points")){
                var chunk=ChunkPos.containing(pos(point));
                if(distinct.add(chunk)&&source.getChunkNow(chunk.x(),chunk.z())==null)missing=true;
            }
            check(!missing||distinct.size()<=16,"More than 16 chunks: specify loadChunks true or false");
            return missing;
        }
        var first=pos(a.get(name.equals("scan")?"from":"pos"));
        var last=name.equals("scan")||"circuit".equals(str(a,"op",""))?pos(a.get("to")):first;
        int x0=Math.min(first.getX(),last.getX())>>4,x1=Math.max(first.getX(),last.getX())>>4;
        int z0=Math.min(first.getZ(),last.getZ())>>4,z1=Math.max(first.getZ(),last.getZ())>>4;
        if((long)(x1-x0+1)*(z1-z0+1)>16)return false;
        for(int x=x0;x<=x1;x++)for(int z=z0;z<=z1;z++)
            if(source.getChunkNow(x,z)==null)return true;
        return false;
    }
    void add(int x,int z){
        var chunk=new ChunkPos(x,z);
        if(requested.add(chunk))queue.addLast(chunk);
        check(requested.size()<=256,"At most 256 automatic chunks per operation");
    }
    void range(BlockPos a,BlockPos b){
        for(int x=Math.min(a.getX(),b.getX())>>4;x<=Math.max(a.getX(),b.getX())>>4;x++)
            for(int z=Math.min(a.getZ(),b.getZ())>>4;z<=Math.max(a.getZ(),b.getZ())>>4;z++)add(x,z);
    }
    boolean ready(ServerLevel level){
        var src=level.getChunkSource();
        if(pending!=null){
            check(++ticks<1200,"Timed out loading "+current);
            if(!pending.isDone())return false;
            pending.join();
            check(level.hasChunk(current.x(),current.z()),"Unable to load "+current);
            pending=null;
        }
        for(int n=0;n<8&&!queue.isEmpty();n++){
            current=queue.removeFirst();held.add(current);
            if(level.hasChunk(current.x(),current.z()))src.addTicketWithRadius(type,current,0);
            else{
                pending=src.addTicketAndLoadWithRadius(type,current,0);ticks=0;
                return false;
            }
        }
        return queue.isEmpty();
    }
    void close(ServerLevel level){
        if(level!=null)for(var pos:held)level.getChunkSource().removeTicketWithRadius(type,pos,0);
        held.clear();
    }
}
