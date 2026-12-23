package dev.minecraftmcp;
import net.minecraft.world.level.block.piston.PistonBaseBlock;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.*;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Telemetry {
    private static Telemetry active;
    private static final Direction[] SIDES=Direction.values();
    private final ServerPlayer player;
    private final ServerLevel level;
    private final Call call;
    private final int ticks;
    private final BlockPos[] points;
    private final Reading[] previous;
    private final Map<BlockState,Integer> palette=new LinkedHashMap<>();
    private final List<Object> changes=new ArrayList<>();
    private int elapsed;
    private long first,last;
    private record Reading(int state,int incoming,int outgoing,int direct,int analog,int pending){}

    private Telemetry(ServerPlayer player,Call call){
        this.player=player;this.level=player.level();this.call=call;
        var a=call.args();
        ticks=num(a,"ticks",40,1,1200);
        var list=a.getAsJsonArray("points");
        check(list!=null&&list.size()>0&&list.size()<=64,"Use 1..64 probes");
        points=new BlockPos[list.size()];
        for(int i=0;i<points.length;i++){
            points[i]=pos(list.get(i));loaded(level,points[i]);
        }
        check(new HashSet<>(Arrays.asList(points)).size()==points.length,"Duplicate probe");
        previous=new Reading[points.length];
        call.progress(0,ticks);
    }
    static void start(ServerPlayer p,Call c){
        check(active==null,"Trace busy");
        active=new Telemetry(p,c);
    }
    static void reset(MinecraftServer server){
        if(active!=null&&active.level.getServer()==server){active.call.fail("Server closed");active=null;}
    }
    static void tick(MinecraftServer server){
        var t=active;
        if(t==null||t.level.getServer()!=server)return;
        try{
            check(!t.call.expired()&&!server.isPublished()&&server.getWorldData().isAllowCommands()
                &&t.player.level()==t.level&&!t.player.isRemoved(),"Trace stopped");
            if(t.call.paused())return;
            if(t.capture())active=null;
        }catch(Exception e){t.call.fail(e.toString());active=null;}
    }
    private static int pending(ServerLevel level,BlockPos p,BlockState s){
        var f=s.getFluidState();
        return (level.getBlockTicks().hasScheduledTick(p,s.getBlock())?1:0)|
            (!f.isEmpty()&&level.getFluidTicks().hasScheduledTick(p,f.getType())?2:0);
    }
    private boolean capture(){
        long now=level.getGameTime();
        if(elapsed>0&&now==last)return false;
        last=now;
        if(elapsed==0)first=now;
        for(int i=0;i<points.length;i++){
            var p=points[i];loaded(level,p);
            var s=level.getBlockState(p);
            int state=palette.computeIfAbsent(s,key->palette.size());
            int out=0,direct=0,analog=0;
            for(var side:SIDES){
                out=Math.max(out,level.getSignal(p,side));
                direct=Math.max(direct,level.getDirectSignal(p,side));
                if(s.hasAnalogOutputSignal())analog=Math.max(analog,s.getAnalogOutputSignal(level,p,side));
            }
            var value=new Reading(state,level.getBestNeighborSignal(p),out,direct,analog,pending(level,p,s));
            if(!value.equals(previous[i])){
                changes.add(List.of(now-first,i,state,value.incoming,out,direct,analog,value.pending));
                previous[i]=value;
            }
        }
        call.progress(++elapsed,ticks);
        if(elapsed<ticks&&changes.size()<4096)return false;
        call.result().complete(Map.of("firstTick",first,"samples",elapsed,"truncated",elapsed<ticks,
            "points",call.args().get("points"),"palette",palette.keySet().stream().map(BlockStateParser::serialize).toList(),
            "changes",changes));
        return true;
    }
    static void loaded(ServerLevel l,BlockPos p){
        check(l.isInWorldBounds(p)&&l.hasChunkAt(p),"Position outside loaded world");
    }
    static Object circuit(ServerLevel l,JsonObject a){
        var lo=pos(a.get("pos"));var hi=pos(a.get("to"));
        loaded(l,lo);loaded(l,hi);
        long volume=(Math.abs(lo.getX()-hi.getX())+1L)*(Math.abs(lo.getY()-hi.getY())+1L)*(Math.abs(lo.getZ()-hi.getZ())+1L);
        check(volume<=4096,"Circuit region exceeds 4096 cells");
        int limit=num(a,"limit",128,1,512),found=0;
        var rows=new ArrayList<Object>();
        var palette=new LinkedHashMap<BlockState,Integer>();
        var contacts=new ArrayList<Object>();
        for(var p:BlockPos.betweenClosed(lo,hi)){
            loaded(l,p);
            var s=l.getBlockState(p);
            if(s.isAir())continue;
            int input=l.getBestNeighborSignal(p);
            if(!s.isSignalSource()&&!s.hasAnalogOutputSignal()&&input==0&&!(s.getBlock() instanceof PistonBaseBlock)
                &&!s.hasProperty(BlockStateProperties.POWERED)&&!s.is(Blocks.REDSTONE_LAMP))continue;
            if(++found>limit)continue;
            int index=rows.size();
            int analog=0;
            for(var face:SIDES){
                var towardsSource=face.getOpposite();
                int signal=l.getSignal(p,towardsSource),direct=l.getDirectSignal(p,towardsSource);
                if(signal!=0||direct!=0)contacts.add(List.of(index,face.getName(),signal,direct));
                if(s.hasAnalogOutputSignal())analog=Math.max(analog,s.getAnalogOutputSignal(l,p,towardsSource));
            }
            rows.add(List.of(View.xyz(p),palette.computeIfAbsent(s,k->palette.size()),input,analog,pending(l,p,s)));
        }
        return Map.of("tick",l.getGameTime(),"count",found,"truncated",found>limit,
            "palette",palette.keySet().stream().map(BlockStateParser::serialize).toList(),"nodes",rows,"faces",contacts);
    }
    static Object physics(ServerLevel l,String op,JsonObject a){
        var p=pos(a.get("pos"));loaded(l,p);
        var state=l.getBlockState(p);
        var out=new LinkedHashMap<String,Object>();
        String before=BlockStateParser.serialize(state);
        check(!a.has("expected")||before.equals(str(a,"expected","")),"Block changed");
        if(op.equals("fluid")){
            var id=str(a,"name","");
            check(Set.of("water","lava","empty").contains(id),"Choose water/lava/empty");
            BlockState next;
            if(state.hasProperty(BlockStateProperties.WATERLOGGED)){
                check(!id.equals("lava"),"Cannot waterlog with lava");
                next=state.setValue(BlockStateProperties.WATERLOGGED,id.equals("water"));
            }else{
                check(state.isAir()||state.is(Blocks.WATER)||state.is(Blocks.LAVA),"Only air, water, lava or waterloggable blocks");
                next=(id.equals("water")?Blocks.WATER:id.equals("lava")?Blocks.LAVA:Blocks.AIR).defaultBlockState();
            }
            out.put("before",before);out.put("requested",BlockStateParser.serialize(next));
            if(!flag(a,"preview")&&state!=next){
                check(l.setBlockAndUpdate(p,next),"Change rejected");
                state=l.getBlockState(p);
                if(!state.getFluidState().isEmpty())l.scheduleTick(p,state.getFluidState().getType(),state.getFluidState().getType().getTickDelay(l));
            }
        }
        var fluid=state.getFluidState();
        if(op.equals("schedule")){
            int delay=num(a,"ticks",1,1,72000);
            String kind=str(a,"kind","block");
            check(kind.equals("fluid")||kind.equals("block"),"Specify block or fluid");
            if(kind.equals("fluid")){
                check(!fluid.isEmpty(),"No fluid here");
                l.scheduleTick(p,fluid.getType(),delay);
            }else{
                check(!state.isAir(),"No block here");
                l.scheduleTick(p,state.getBlock(),delay);
            }
        }
        out.put("block",BlockStateParser.serialize(state));
        out.put("supported",state.canSurvive(l,p));out.put("pending",pending(l,p,state));
        out.put("gravityBlock",state.getBlock() instanceof FallingBlock);
        out.put("freeBelow",FallingBlock.isFree(l.getBlockState(p.below())));
        out.put("pushReaction",state.getPistonPushReaction().name());
        out.put("collisionBoxes",state.getCollisionShape(l,p).toAabbs().stream().limit(16)
            .map(b->new double[]{b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ}).toList());
        if(!fluid.isEmpty())out.put("fluid",Map.of("id",fluid.typeHolder().getRegisteredName(),"source",fluid.isSource(),
            "amount",fluid.getAmount(),"height",fluid.getHeight(l,p),"flow",View.vec(fluid.getFlow(l,p)),
            "falling",fluid.hasProperty(FlowingFluid.FALLING)&&fluid.getValue(FlowingFluid.FALLING),
            "tickDelay",fluid.getType().getTickDelay(l)));
        return out;
    }
}
