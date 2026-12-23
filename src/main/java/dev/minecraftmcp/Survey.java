package dev.minecraftmcp;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.tags.FluidTags;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Survey {
    private static final int AIR=1,CLEAR=2,DANGER=4,LIQUID=8,FLOOR=16;
    final int w,h,d,plane,limit;
    final BlockPos min,origin;
    final int start,goal;
    final String filter;
    final byte[] cells;
    final int[] top;
    final Map<String,Integer> counts=new HashMap<>(),biomes=new HashMap<>();
    final Map<BlockState,String> ids=new IdentityHashMap<>();
    final List<Object> containers=new ArrayList<>(),hazards=new ArrayList<>(),power=new ArrayList<>();
    final BlockMask mask;
    final Call call;
    final Vision vision;
    record Hit(double dist,int index,String id){}
    final PriorityQueue<Hit> nearest=new PriorityQueue<>(Comparator.comparingDouble(Hit::dist).reversed());
    int air,fluid,danger,lit,redstone,entities,matches,lights;
    Survey(Volume.Shape region,Call call){
        this.call=call;
        var a=call.args();
        min=region.start;w=region.dx;h=region.dy;d=region.dz;plane=w*h;
        cells=new byte[region.n];top=new int[w*d];Arrays.fill(top,-1);
        limit=num(a,"limit",8,1,128);
        filter=str(a,"filter","").toLowerCase(Locale.ROOT).replace("minecraft:","");
        mask=a.has("mask")?new BlockMask(a.getAsJsonObject("mask")):null;
        origin=a.has("origin")?pos(a.get("origin")):min.offset(w/2,h/2,d/2);
        check(a.has("start")==a.has("goal"),"Supply both start and goal");
        start=a.has("start")?index(pos(a.get("start"))):-1;
        vision=flag(a,"analysis")?new Vision(this):null;
        goal=a.has("goal")?index(pos(a.get("goal"))):-1;
    }
    private int index(BlockPos p){
        int x=p.getX()-min.getX(),y=p.getY()-min.getY(),z=p.getZ()-min.getZ();
        check(x>=0&&y>=0&&z>=0&&x<w&&y<h&&z<d,"Route endpoints outside survey");
        return x+y*w+z*plane;
    }
    private int[] xyz(int i){return new int[]{min.getX()+i%w,min.getY()+i/w%h,min.getZ()+i/plane};}
    void sample(ServerLevel level,BlockPos p,BlockState s,int i){
        int x=i%w,y=i/w%h,z=i/plane;
        if((x|y|z)%4==0)biomes.merge(View.id(level.getBiome(p).unwrapKey().orElseThrow().identifier()),1,Integer::sum);
        String id=ids.computeIfAbsent(s,b->View.id(BuiltInRegistries.BLOCK.getKey(b.getBlock())));
        boolean empty=s.isAir();
        if(empty){cells[i]=AIR|CLEAR;air++;}
        else {
            counts.merge(id,1,Integer::sum);
            var f=s.getFluidState();
            if(!f.isEmpty()){cells[i]|=LIQUID;fluid++;}
            if(f.is(FluidTags.LAVA)||s.is(Blocks.FIRE)||s.is(Blocks.SOUL_FIRE)||s.is(Blocks.CACTUS)||s.is(Blocks.MAGMA_BLOCK)
                ||s.is(Blocks.POWDER_SNOW)||s.is(Blocks.SWEET_BERRY_BUSH)||s.is(Blocks.WITHER_ROSE)||s.getBlock() instanceof CampfireBlock){
                cells[i]|=DANGER;danger++;if(hazards.size()<limit)hazards.add(List.of(xyz(i),id));
            }
            if(s.getCollisionShape(level,p).isEmpty()){
                if((cells[i]&(LIQUID|DANGER))==0)cells[i]|=CLEAR;
            }else{
                if(s.isCollisionShapeFullBlock(level,p)&&(cells[i]&(LIQUID|DANGER))==0)cells[i]|=FLOOR;
                int col=x+z*w;top[col]=Math.max(top[col],y);
            }
            if(s.hasBlockEntity()){entities++;if(containers.size()<limit)containers.add(List.of(xyz(i),id));}
            if(s.isSignalSource()||s.hasAnalogOutputSignal()||s.getBlock() instanceof PistonBaseBlock){
                redstone++;
                if(power.size()<limit)power.add(List.of(xyz(i),id,level.getBestNeighborSignal(p),s.getAnalogOutputSignal(level,p,net.minecraft.core.Direction.NORTH)));
            }
            if(s.getLightEmission()>0)lights++;
            if(vision!=null)vision.capture(id,s,x,y,z,(cells[i]&DANGER)!=0);
        }
        if((mask!=null||!filter.isEmpty())&&id.contains(filter)&&(mask==null||mask.accepts(level,p,s))){
            matches++;
            double distance=origin.distSqr(p);
            if(nearest.size()<limit||distance<nearest.element().dist){
                if(nearest.size()==limit)nearest.remove();
                nearest.add(new Hit(distance,i,id));
            }
        }
        if(y>0&&(cells[i-w]&FLOOR)!=0&&(cells[i]&CLEAR)!=0&&level.getBrightness(LightLayer.BLOCK,p)==0)lit++;
    }
    private Map<String,Integer> most(Map<String,Integer> items){
        var m=new LinkedHashMap<String,Integer>();
        items.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .limit(limit).forEach(e->m.put(e.getKey(),e.getValue()));
        return m;
    }
    Object analyze(){
        var out=new LinkedHashMap<String,Object>();
        out.put("size",new int[]{w,h,d});out.put("air",air);out.put("materials",most(counts));out.put("biomeSamples",most(biomes));
        out.put("fluids",fluid);out.put("hazards",danger);out.put("examples",hazards);
        out.put("lightSources",lights);out.put("unlitAboveFloor",lit);
        out.put("blockEntities",entities);out.put("devices",containers);out.put("signalBlocks",redstone);out.put("signals",power);
        if(mask!=null||!filter.isEmpty()){
            out.put("matches",matches);
            out.put("nearest",nearest.stream().sorted(Comparator.comparingDouble(Hit::dist)).map(a->List.of(xyz(a.index),a.id,Math.round(Math.sqrt(a.dist)*10)/10.)).toList());
        }
        int minY=h,maxY=-1,cliff=0,columns=0,walk=0;
        for(int i=0;i<top.length;i++)if(top[i]>=0){
            columns++;minY=Math.min(minY,top[i]);maxY=Math.max(maxY,top[i]);
            if(i%w>0&&top[i-1]>=0&&Math.abs(top[i]-top[i-1])>1)cliff++;
            if(i>=w&&top[i-w]>=0&&Math.abs(top[i]-top[i-w])>1)cliff++;
        }
        if(columns>0)out.put("terrain",Map.of("columns",columns,"min",minY+min.getY(),"max",maxY+min.getY(),"steepEdges",cliff));
        int[] queue=new int[cells.length];
        for(int i=0;i<cells.length;i++)if(stand(i))walk++;
        out.put("standable",walk);
        rooms(out,queue);
        if(vision!=null)out.put("analysis",vision.analyze());
        if(start>=0)out.put("route",route(queue));
        return out;
    }
    private void rooms(Map<String,Object> out,int[] q){
        var seen=new BitSet(cells.length);
        int isolated=0;
        var examples=new ArrayList<Object>();
        for(int i=0;i<cells.length;i++){
            if((cells[i]&AIR)==0||seen.get(i))continue;
            int n=1;q[0]=i;seen.set(i);
            boolean edge=false;
            for(int j=0;j<n;j++){
                if((j&8191)==0)check(!call.expired(),"Cancelled");
                int k=q[j],x=k%w,y=k/w%h,z=k/plane;
                edge|=x==0||x==w-1||z==0||z==d-1||y==0||y==h-1;
                for(int dir=0;dir<6;dir++){
                    int next=switch(dir){
                        case 0->x==0?-1:k-1;case 1->x==w-1?-1:k+1;
                        case 2->y==0?-1:k-w;case 3->y==h-1?-1:k+w;
                        case 4->z==0?-1:k-plane;default->z==d-1?-1:k+plane;
                    };
                    if(next>=0&&!seen.get(next)&&(cells[next]&AIR)!=0){seen.set(next);q[n++]=next;}
                }
            }
            if(!edge){isolated++;if(examples.size()<limit)examples.add(List.of(xyz(i),n));}
        }
        out.put("rooms",Map.of("count",isolated,"examples",examples));
    }
    private boolean stand(int i){
        int y=i/w%h;
        return y>0&&y+1<h&&(cells[i]&CLEAR)!=0&&(cells[i+w]&CLEAR)!=0&&(cells[i-w]&FLOOR)!=0;
    }
    private Object route(int[] queue){
        if(!stand(start)||!stand(goal))return Map.of("reachable",false,"reason","Need two clear blocks over a full floor at both feet positions");
        int[] parent=new int[cells.length];Arrays.fill(parent,-1);
        parent[start]=start;queue[0]=start;int total=1;
        for(int head=0;head<total&&parent[goal]<0;head++){
            int i=queue[head],x=i%w,z=i/plane,y=i/w%h;
            for(int side=0;side<4;side++){
                int k=switch(side){
                    case 0->x==0?-1:i-1;case 1->x==w-1?-1:i+1;
                    case 2->z==0?-1:i-plane;default->z==d-1?-1:i+plane;
                };
                if(k<0)continue;
                for(int step=-1;step<=1;step++){
                    int next=k+w*step;
                    if(!stand(next)||parent[next]>=0)continue;
                    if(step==1&&(y+2>=h||(cells[i+2*w]&CLEAR)==0))continue;
                    if(step==-1&&(cells[k+w]&CLEAR)==0)continue;
                    queue[total++]=next;parent[next]=i;
                }
            }
        }
        if(parent[goal]<0)return Map.of("reachable",false,"visited",total);
        int length=0;
        for(int i=goal;i!=start;i=parent[i])queue[length++]=i;
        var corners=new ArrayList<int[]>();int prev=0,last=start;
        for(int j=length-1;j>=0;j--){
            int delta=queue[j]-last;
            if(delta!=prev&&corners.size()<limit)corners.add(xyz(last));
            prev=delta;last=queue[j];
        }
        corners.add(xyz(goal));
        return Map.of("reachable",true,"steps",length,"turnsSample",corners);
    }
}
