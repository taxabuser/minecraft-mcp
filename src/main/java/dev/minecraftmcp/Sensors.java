package dev.minecraftmcp;

import java.util.*;
import com.google.gson.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Sensors {
    private static final Set<String> kinds=new HashSet<>();
    private static final Map<BlockPos,Integer> blocks=new LinkedHashMap<>();
    private static final ArrayDeque<List<Object>> log=new ArrayDeque<>();
    private static final Set<Integer> nearby=new HashSet<>();
    private static final Map<Integer,Integer> items=new HashMap<>();
    private static long seq;
    private static float health;
    private static long lastTick;
    private static int interval,radius;
    static void reset() {
        kinds.clear();blocks.clear();log.clear();nearby.clear();items.clear();
        lastTick=-1;health=-1;
    }
    static void emit(String event,Object details) {
        if(log.size()==2048)log.removeFirst();
        log.add(List.of(++seq,lastTick,event,details));
    }
    static Object manage(Minecraft mc,JsonObject a) {
        String op=str(a,"op","poll");
        if(op.equals("stop")||op.equals("watch"))reset();
        if(op.equals("watch")) {
            interval=num(a,"interval",1,1,1200);radius=num(a,"radius",24,1,128);
            check(a.has("types"),"Supply event types");
            for(var k:a.getAsJsonArray("types"))kinds.add(k.getAsString());
            if(a.has("positions")) {
                var arr=a.getAsJsonArray("positions");
                check(arr.size()<=256,"At most 256 positions");
                for(var b:arr)blocks.put(pos(b),-1);
            }
            tick(mc);
        }
        long since=a.has("since")?a.get("since").getAsLong():0;
        int limit=num(a,"limit",64,1,512);
        var rows=log.stream().filter(r->(long)r.get(0)>since).limit(limit).toList();
        return Map.of("events",rows,"next",rows.isEmpty()?seq:rows.getLast().get(0),"latest",seq,
            "gap",!log.isEmpty()&&since>0&&since+1<(long)log.getFirst().get(0),"watch",List.copyOf(kinds));
    }
    static void tick(Minecraft mc) {
        if(kinds.isEmpty()||mc.level==null||mc.player==null)return;
        long tick=mc.level.getGameTime();
        if(lastTick>=0 && tick>=lastTick && tick-lastTick<interval)return;
        lastTick=tick;
        var p=mc.player;
        if(kinds.contains("health") && health!=p.getHealth()){health=p.getHealth();emit("health",health);}
        if(kinds.contains("inventory")) {
            var inv=p.getInventory();
            for(int i=0;i<inv.getContainerSize();i++) {
                var s=inv.getItem(i);
                int hash=Objects.hash(s.getItem(),s.getCount(),s.getComponentsPatch());
                var prev=items.put(i,hash);
                if(prev==null?!s.isEmpty():prev!=hash)emit("inventory",List.of(i,View.stack(s)));
            }
        }
        if(kinds.contains("entities")) {
            Set<Integer> now=new HashSet<>();
            for(var e:mc.level.getEntities(p,p.getBoundingBox().inflate(radius))) {
                now.add(e.getId());
                if(!nearby.contains(e.getId()))emit("enter",List.of(e.getId(),e.getType().toString(),View.vec(e.position())));
            }
            for(int id:nearby)if(!now.contains(id))emit("leave",id);
            nearby.clear();nearby.addAll(now);
        }
        blocks.replaceAll((b,old)->{
            if(!mc.level.isInWorldBounds(b)||!mc.level.hasChunkAt(b))return -1;
            var state=mc.level.getBlockState(b);
            int id=Block.getId(state),signal=0;
            if(kinds.contains("redstone")) {
                signal=mc.level.getBestNeighborSignal(b);
                for(var d:net.minecraft.core.Direction.values())signal=Math.max(signal,mc.level.getSignal(b,d));
            }
            if(kinds.contains("block") && (old>>4)!=id)emit("block",List.of(View.xyz(b),BlockStateParser.serialize(state)));
            if(kinds.contains("redstone") && (old<0||(old&15)!=signal))emit("redstone",List.of(View.xyz(b),signal));
            return id*16+signal;
        });
    }
}
