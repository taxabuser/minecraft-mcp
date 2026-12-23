package dev.minecraftmcp;

import com.google.gson.*;
import net.minecraft.nbt.*;
import com.mojang.brigadier.StringReader;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Editor {
    private final Deque<Journal> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
    private final Map<String,Volume> blueprints=new LinkedHashMap<>();
    private volatile Job writer,reader;
    private record Preview(String ref,MinecraftServer server,net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,JsonObject args,Ground ground,
                           long[] positions,BlockState[] targets,int masked,int unknown){}
    private volatile Preview preview;
    private static final class Job {
        final MinecraftServer server;
        final net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension;
        final Call call;
        final boolean back,forward,read,dry;
        final Deque<Volume.Shape> regions=new ArrayDeque<>();
        final Map<String,BlockState> parsed=new HashMap<>();
        final Map<String,Integer> counts=new LinkedHashMap<>();
        final List<Object> found=new ArrayList<>();
        final Map<BlockState,String> names=new IdentityHashMap<>();
        int processed,total,changed,skipped,missing,boxIndex,limit,conflicts,withData;
        Journal src,dst;
        boolean ready,planned;
        Ground ground;
        Scene scene;
        CompletableFuture<Scene> compilation;
        Survey survey;
        CompletableFuture<Object> analysis;
        BlockState[] styles,targets;
        Preview verify;
        BlockMask mask;
        BitSet rejected;
        int checked,oriented,absent,wrong,extra,properties;
        BlockState[] orientedStates;
        long[] sorted;
        int regular,attachments;
        BitSet reorderedMask;
        it.unimi.dsi.fastutil.longs.LongOpenHashSet excluded;
        ChunkLease lease;
        UUID queryPlayer;
        boolean loadedBefore;
        int masked,matching,occupied;
        final List<Object> differences=new ArrayList<>();
        volatile boolean cancelled;
        Volume volume;
        String mode,filter,name;
        Job(Minecraft mc,Call c) {
            server=mc.getSingleplayerServer();dimension=mc.level.dimension();call=c;
            back=c.name().equals("undo");forward=c.name().equals("redo");
            read=c.name().equals("copy")||c.name().equals("scan")||c.name().equals("block")||c.name().equals("world");
            dry=flag(c.args(),"preview");
        }
    }

    boolean busy() {return writer!=null || reader!=null;}
    void submit(Minecraft mc,Call c){submit(mc,c,false);}
    void submit(Minecraft mc,Call c,boolean remote) {
        check(mc.getSingleplayerServer()!=null && !mc.isPaused(),"Resume private singleplayer first");
        Ground snapshot=null;
        if(c.name().equals("edit")&&c.args().has("sceneRef")){
            var last=preview;
            check(last!=null&&last.ref().equals(str(c.args(),"sceneRef",""))
                &&last.server()==mc.getSingleplayerServer()&&last.dimension().equals(mc.level.dimension()),"Scene preview expired");
            if(!c.args().has("origin"))snapshot=last.ground();
            var params=new JsonObject();
            for(var kv:last.args().entrySet())params.add(kv.getKey(),kv.getValue());
            for(var key:List.of("origin","seed","preview"))
                if(c.args().has(key))params.add(key,c.args().get(key));
            c=new Call(c.name(),params,c.result(),c.deadline(),c.task());
        }
        var j=new Job(mc,c);j.ground=snapshot;
        if(remote){
            j.lease=new ChunkLease(true);
            if(!c.name().equals("scan"))j.queryPlayer=mc.player.getUUID();
        }
        if(c.name().equals("scan")&&"verify".equals(str(c.args(),"mode",""))){
            var last=preview;
            check(last!=null&&last.ref().equals(str(c.args(),"sceneRef",""))
                &&last.server()==j.server&&last.dimension().equals(j.dimension),"Scene preview expired");
            check(writer==null,"Wait for the edit to finish before verifying");
            j.verify=last;
            j.total=last.positions().length;
            j.limit=num(c.args(),"limit",8,1,128);
            j.planned=j.ready=true;
        }
        if(j.read) {check(reader==null,"Scan busy");reader=j;}
        else {
            var active=reader;
            check(writer==null&&(active==null||active.verify==null),"Editor busy");
            writer=j;
        }
    }
    void cancel() {
        var w=writer;var r=reader;
        if(w!=null)w.cancelled=true;
        if(r!=null)r.cancelled=true;
    }
    private void clear(Deque<Journal> list) {while(!list.isEmpty())list.pop().close();}
    void reset(MinecraftServer server) {
        for(var j:new Job[]{writer,reader})if(j!=null&&j.server==server) {
            j.cancelled=true;
            if(j.lease!=null)j.lease.close(server.getLevel(j.dimension));
            if(j.dst!=null)j.dst.close();
            j.call.fail("Server closed");
        }
        preview=null;writer=reader=null;clear(undo);clear(redo);blueprints.clear();
    }
    void inspect(Minecraft mc,Call c) {
        var server=mc.getSingleplayerServer();
        check(server!=null,"Private world required");
        server.execute(()->{
            if(c.expired())return;
            try {
                var a=c.args();
                String name=str(a,"name","");
                String op=str(a,"op","list");
                if(op.equals("save")||op.equals("load")) {
                    check(!server.isPublished()&&server.getWorldData().isAllowCommands(),"Private editing required");
                    Schematics.run(server,c,name,blueprints.get(name),decoded->{
                        var v=decoded.volume();
                        capacity(name,v.cells.length);
                        try {
                            for(String key:decoded.palette()) {
                                var r=new StringReader(key);
                                var state=BlockStateParser.parseForBlock(server.registryAccess().lookupOrThrow(Registries.BLOCK),r,false).blockState();
                                check(!r.canRead(),"Invalid state");
                                v.palette.add(state);
                            }
                        } catch(Exception e){throw new IllegalArgumentException(e);}
                        register(name,v);
                        c.result().complete(Map.of("name",name,"size",List.of(v.x,v.y,v.z),"blockEntityCount",v.tags.size()));
                    });
                    return;
                }
                if(op.equals("export")) {
                    var v=blueprints.get(name);
                    check(v!=null,"Unknown blueprint");
                    c.result().complete(v.page(num(a,"offset",0,0,1048575),num(a,"limit",8192,1,32768),flag(a,"includeData")));
                    return;
                }
                if(op.equals("import")) {
                    check(!server.isPublished() && server.getWorldData().isAllowCommands(),"Private creative editing required");
                    var size=pos(a.get("size"));
                    var v=new Volume(size.getX(),size.getY(),size.getZ());
                    capacity(name,v.cells.length);
                    var colors=a.getAsJsonArray("palette");
                    check(!colors.isEmpty() && colors.size()<=1024,"Expected 1..1024 colors");
                    for(var key:colors) {
                        var r=new StringReader(key.getAsString());
                        var state=BlockStateParser.parseForBlock(server.registryAccess().lookupOrThrow(Registries.BLOCK),r,false).blockState();
                        check(!r.canRead(),"Invalid block state");
                        v.palette.add(state);
                    }
                    var data=a.getAsJsonArray("data");
                    var encoding=str(a,"encoding","rle");
                    if(encoding.equals("ids")||encoding.equals("repeat_ids")){
                        int repeat=encoding.equals("repeat_ids")?num(a,"repeat",-1,1,v.cells.length):1;
                        check(!data.isEmpty()&&data.size()<=131072&&(long)data.size()*repeat==v.cells.length,"Wrong ID count");
                        for(int i=0;i<data.size();i++){
                            int id=data.get(i).getAsBigDecimal().intValueExact();
                            check(id>=0&&id<colors.size(),"Invalid palette index");
                            v.cells[i]=id;
                        }
                        for(int i=data.size();i<v.cells.length;i+=data.size())System.arraycopy(v.cells,0,v.cells,i,data.size());
                    }else{
                        check(encoding.equals("rle"),"Invalid encoding");
                        check(data.size()%2==0 && data.size()<=131072,"Too many or unpaired runs");
                        int pos=0;
                        for(int i=0;i<data.size();i+=2) {
                            int id=data.get(i).getAsBigDecimal().intValueExact(),n=data.get(i+1).getAsBigDecimal().intValueExact();
                            check(id>=0&&id<colors.size()&&n>0&&n<=v.cells.length-pos,"Invalid RLE");
                            Arrays.fill(v.cells,pos,pos+n,id);
                            pos+=n;
                        }
                        check(pos==v.cells.length,"Incomplete RLE");
                    }
                    if(a.has("blockEntities"))for(var el:a.getAsJsonArray("blockEntities")){
                        var pair=el.getAsJsonArray();
                        var tag=TagParser.parseCompoundFully(pair.get(1).getAsString());
                        tag.remove("x");tag.remove("y");tag.remove("z");
                        v.putTag(pair.get(0).getAsBigDecimal().intValueExact(),tag);
                    }
                    register(name,v);
                }
                if(op.equals("forget"))blueprints.remove(name);
                var catalog=new TreeMap<String,Object>();
                blueprints.forEach((k,v)->catalog.put(k,List.of(v.x,v.y,v.z)));
                c.result().complete(Map.of("undo",undo.stream().map(h->h.count).toList(),
                    "redo",redo.stream().map(h->h.count).toList(),"blueprints",catalog));
            } catch(Exception e){c.fail(e.toString());}
        });
    }
    private BlockState parse(Job j,ServerLevel level,String value)throws Exception {
        var cached=j.parsed.get(value);
        if(cached!=null)return cached;
        var reader=new StringReader(value);
        var state=BlockStateParser.parseForBlock(level.registryAccess().lookupOrThrow(Registries.BLOCK),reader,false).blockState();
        check(!reader.canRead() && !state.hasBlockEntity(),"Use plain block states without block entities");
        j.parsed.put(value,state);return state;
    }
    private void register(String name,Volume v){
        capacity(name,v.cells.length);
        long occupied=blueprints.entrySet().stream().filter(e->!e.getKey().equals(name)).mapToLong(e->e.getValue().bytes).sum();
        check(occupied+v.bytes<=67108864,"Blueprint NBT memory full; forget unused blueprints");
        v.validateTags();
        blueprints.put(name,v);
    }
    private void capacity(String name,int size) {
        check(name.matches("[a-zA-Z0-9_-]{1,48}"),"Give blueprint a short alphanumeric name");
        int used=blueprints.entrySet().stream().filter(e->!e.getKey().equals(name)).mapToInt(e->e.getValue().cells.length).sum();
        check(used+size<=8388608 && (blueprints.size()<32||blueprints.containsKey(name)),"Blueprint memory full; history forget");
    }
    private void prepare(Job j,ServerLevel level,long end)throws Exception {
        var a=j.call.args();
        String dim=level.dimension().identifier().toString();
        if(j.planned){j.ready=j.lease==null||j.lease.ready(level);return;}
        if(a.has("mask")&&j.mask==null&&(!j.read||!"survey".equals(str(a,"mode",""))))j.mask=new BlockMask(a.getAsJsonObject("mask"));
        if(flag(a,"loadChunks")&&j.lease==null)j.lease=new ChunkLease(j.read);
        if(j.queryPlayer!=null){
            if(j.call.name().equals("block")&&a.has("points")){
                var points=a.getAsJsonArray("points");
                check(points.size()>0&&points.size()<=256,"Use 1..256 points");
                for(var point:points){
                    var at=pos(point);
                    check(level.isInWorldBounds(at)&&level.getWorldBorder().isWithinBounds(at),"Outside world");
                    j.lease.add(at.getX()>>4,at.getZ()>>4);
                }
            }else{
                var from=pos(a.get("pos"));
                var to="circuit".equals(str(a,"op",""))?pos(a.get("to")):from;
                check(level.isInWorldBounds(from)&&level.isInWorldBounds(to)&&level.getWorldBorder().isWithinBounds(from)
                    &&level.getWorldBorder().isWithinBounds(to),"Outside world");
                long volume=(Math.abs(from.getX()-to.getX())+1L)*(Math.abs(from.getY()-to.getY())+1L)*(Math.abs(from.getZ()-to.getZ())+1L);
                check(volume<=4096,"Circuit region exceeds 4096 cells");
                j.loadedBefore=level.hasChunkAt(from);
                j.lease.range(from,to);
            }
        }else if(!j.read&&a.has("scene")&&!j.back&&!j.forward){
            if(a.has("terrain")){
                if(j.ground==null){
                    j.ground=new Ground(a);
                    if(j.lease!=null){
                        var corner=new BlockPos(j.ground.left,0,j.ground.front);
                        j.lease.range(corner,corner.offset(j.ground.side-1,0,j.ground.side-1));
                    }
                }
                if(j.lease!=null&&!j.lease.ready(level))return;
                if(!j.ground.capture(level,end))return;
            }
            if(j.compilation==null){
                j.compilation=CompletableFuture.supplyAsync(()->Scene.compile(j.call,j.ground),Thread::startVirtualThread);
                return;
            }
            if(!j.compilation.isDone())return;
            if(j.scene==null){
                var scene=j.scene=j.compilation.join();
                var lo=new BlockPos(scene.lo[0],scene.lo[1],scene.lo[2]);
                var hi=new BlockPos(scene.hi[0],scene.hi[1],scene.hi[2]);
                check(scene.order.length==0||(level.isInWorldBounds(lo)&&level.isInWorldBounds(hi)
                    &&level.getWorldBorder().isWithinBounds(lo)&&level.getWorldBorder().isWithinBounds(hi)),"Scene outside world");
                j.styles=new BlockState[scene.paints.size()];
                j.total=scene.order.length;
                if(j.dry&&scene.stages==null)j.targets=new BlockState[j.total];
                if(j.lease!=null)for(long k:scene.chunks)j.lease.add(BlockPos.getX(k),BlockPos.getZ(k));
            }
            while(j.boxIndex<j.styles.length){
                var paint=j.scene.paints.get(j.boxIndex);
                j.styles[j.boxIndex++]=paint.orient(parse(j,level,paint.name()));
                if(System.nanoTime()>=end)return;
            }
        }else if(j.back||j.forward) {
            j.src=(j.back?undo:redo).peek();
            check(j.src!=null && j.src.dimension.equals(dim),"No matching history in this dimension");
            j.total=j.src.count;
            if(j.lease!=null)for(long k:j.src.chunks)j.lease.add(BlockPos.getX(k),BlockPos.getZ(k));
        } else if(j.read) {
            var region=new Volume.Shape(a,new BlockState[0],null,null);
            check(level.isInWorldBounds(region.start)&&level.isInWorldBounds(region.at(region.n-1)),"Out of bounds");
            j.mode=j.call.name().equals("copy")?"copy":str(a,"mode","counts");
            check(j.mask==null||j.mode.equals("counts")||j.mode.equals("find"),"Mask requires counts, find or survey");
            j.name=str(a,"name","last_scan");
            if(j.lease!=null){
                check(level.getWorldBorder().isWithinBounds(region.start)&&level.getWorldBorder().isWithinBounds(region.at(region.n-1)),"Outside world border");
                j.lease.range(region.start,region.at(region.n-1));
            }
            if(j.mode.equals("survey"))j.survey=new Survey(region,j.call);
            if(j.mode.equals("copy")||j.mode.equals("rle")) {
                capacity(j.name,region.n);
                j.volume=new Volume(region.dx,region.dy,region.dz);
            }
            if(j.mode.equals("height"))check(region.dy==1&&region.n<=65536,"Height requires one Y and <=65536 columns");
            j.limit=num(a,"limit",256,1,4096);j.filter=str(a,"filter","");
            j.total=region.n;j.regions.add(region);
        } else {
            var boxes=a.getAsJsonArray("boxes");
            check(!boxes.isEmpty()&&boxes.size()<=4096,"Use 1..4096 boxes");
            while(j.boxIndex<boxes.size()) {
                var b=boxes.get(j.boxIndex++).getAsJsonObject();
                Volume src=null;
                var palette=new ArrayList<BlockState>();
                if(b.has("paste")) {
                    src=blueprints.get(str(b,"paste",""));
                    check(src!=null,"Unknown blueprint");
                } else if(b.has("palette")) {
                    var colors=b.getAsJsonArray("palette");
                    check(colors.size()>0&&colors.size()<=256,"Palette size 1..256");
                    for(var color:colors)palette.add(parse(j,level,color.getAsString()));
                } else palette.add(parse(j,level,str(b,"block","")));
                var replace=b.has("replace")?parse(j,level,str(b,"replace","")):null;
                var region=new Volume.Shape(b,palette.toArray(BlockState[]::new),replace,src);
                var last=region.at(region.n-1);
                check(level.isInWorldBounds(region.start)&&level.isInWorldBounds(last)&&level.getWorldBorder().isWithinBounds(region.start)
                    &&level.getWorldBorder().isWithinBounds(last),"Outside world");
                if(j.lease!=null)j.lease.range(region.start,last);
                if(region.type.equals("smooth"))region.terrain(level);
                j.total+=region.n;
                check(j.total<=1048576,"Max 1048576 cells");
                j.regions.add(region);
                if(System.nanoTime()>=end)return;
            }
        }
        if(!j.read&&!j.dry&&j.total>0)j.dst=new Journal(dim);
        j.planned=true;
        j.ready=j.lease==null||j.lease.ready(level);
        j.call.progress(0,j.total);
    }

    private void sample(Job j,ServerLevel level,BlockPos pos,BlockState state) {
        if(j.survey!=null){j.survey.sample(level,pos,state,j.processed);return;}
        if(j.volume!=null) {
            j.volume.put(j.processed,state);
            if(state.hasBlockEntity()&&(j.mode.equals("copy")?!flag(j.call.args(),"statesOnly"):flag(j.call.args(),"includeData")))
                j.volume.putTag(j.processed,BlockData.snapshot(level,pos));
            return;
        }
        String id=j.names.computeIfAbsent(state,s->flag(j.call.args(),"properties")?BlockStateParser.serialize(s):
            View.id(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock())));
        if(!id.contains(j.filter))return;
        if(j.mode.equals("find")) {
            if(j.found.size()<j.limit)j.found.add(List.of(View.xyz(pos),id));
        } else j.counts.merge(id,1,Integer::sum);
    }
    private static boolean sameLeaves(BlockState a,BlockState b){
        return a.getBlock() instanceof LeavesBlock && a.is(b.getBlock())
            && a.setValue(LeavesBlock.DISTANCE,b.getValue(LeavesBlock.DISTANCE))==b;
    }
    private static void compare(Job j,BlockPos p,BlockState old,BlockState target,int limit){
        if(old==target||old.isAir()&&target.isAir()||sameLeaves(old,target))j.matching++;
        else {
            if(!old.isAir())j.occupied++;
            if(old.isAir())j.absent++;
            else if(target.isAir())j.extra++;
            else if(old.getBlock()==target.getBlock())j.properties++;
            else j.wrong++;
            if(j.differences.size()<limit)j.differences.add(List.of(View.xyz(p),BlockStateParser.serialize(old),BlockStateParser.serialize(target)));
        }
    }
    private static Map<String,Integer> diff(Job j){
        return Map.of("missing",j.absent,"wrongBlock",j.wrong,"wrongState",j.properties,"expectedAir",j.extra);
    }
    private void cell(Job j,ServerLevel level)throws Exception {
        if(j.verify!=null){
            // Mask eligibility and orientation belong to the preview, not today's neighbors.
            var target=j.verify.targets()[j.processed];
            if(target==null)return;
            var at=BlockPos.of(j.verify.positions()[j.processed]);
            if(!level.hasChunkAt(at)){j.missing++;return;}
            compare(j,at,level.getBlockState(at),target,j.limit);
            return;
        }
        BlockPos p;
        BlockState expected=null,target=null;
        Volume.Shape shape=null;
        CompoundTag expectedTag=null,targetTag=null;
        if(j.src!=null) {
            var entry=j.src.last();
            p=entry.pos();expected=entry.expected();target=entry.target();
            expectedTag=entry.expectedTag();targetTag=entry.targetTag();
        } else if(j.scene!=null){
            long k=j.scene.order[j.processed];
            p=BlockPos.of(k);
            target=j.orientedStates==null?j.styles[j.scene.styleAt(j.processed)]:j.orientedStates[j.processed];
        } else {
            var region=j.regions.getFirst();
            int i=region.i++;
            p=region.at(i);
            if(region.i==region.n)j.regions.removeFirst();
            if(!j.read) {
                target=region.get(i);expected=region.replace;
                if(target==null){j.skipped++;return;}
                shape=region;
                if(target.hasBlockEntity()){
                    if(region.source!=null)targetTag=region.source.tags.get(region.sourceIndex);
                    if(targetTag==null){j.skipped++;return;}
                }
            }
        }
        if(!level.hasChunkAt(p)) {
            check(j.survey==null && j.volume==null && !"height".equals(j.mode),"Unloaded chunk in volume");
            j.missing++;return;
        }
        if(j.read&&"height".equals(j.mode)){
            j.found.add(level.getHeight(Heightmap.Types.WORLD_SURFACE,p.getX(),p.getZ()));return;
        }
        var old=level.getBlockState(p);
        if(j.read) {
            if(j.mask!=null&&!j.mask.accepts(level,p,old)){j.masked++;return;}
            sample(j,level,p,old);return;
        }
        if(j.scene!=null)compare(j,p,old,target,8);
        if(j.mask!=null&&(j.rejected!=null?j.rejected.get(j.processed):!j.mask.accepts(level,p,old))){j.masked++;j.skipped++;return;}
        if(j.targets!=null)j.targets[j.processed]=target;
        if(expected!=null&&old!=expected&&!(j.src!=null&&(sameLeaves(old,expected)||Orientation.dynamicMatch(old,expected)))){j.skipped++;return;}
        if(old.hasBlockEntity()||target.hasBlockEntity()){
            if(old.hasBlockEntity()&&j.src==null&&(shape==null||!shape.overwrite)){
                j.skipped++;j.conflicts++;return;
            }
            CompoundTag oldTag=old.hasBlockEntity()?BlockData.snapshot(level,p):null;
            if(j.src!=null && !Objects.equals(expectedTag,oldTag)){j.skipped++;j.conflicts++;return;}
            if(j.dry){j.changed++;return;}
            BlockPos fixed=p.immutable();
            if(targetTag!=null)BlockData.validate(target,targetTag);
            try {
                BlockData.place(level,fixed,target,targetTag,shape);
                var actual=level.getBlockState(fixed);
                check(actual.getBlock()==target.getBlock(),"Block removed by neighbor update");
                var newTag=actual.hasBlockEntity()?BlockData.snapshot(level,fixed):null;
                j.dst.addData(fixed,old,actual,oldTag,newTag);
            } catch(Exception failure) {
                try {BlockData.place(level,fixed,old,oldTag,null);}
                catch(Exception rollback){throw new IllegalStateException("Restore failed at "+fixed+": "+rollback+" after "+failure);}
                throw failure;
            }
            j.changed++;j.withData++;return;
        }
        if(old==target||j.scene!=null&&(sameLeaves(old,target)||old.isAir()&&target.isAir())) {j.skipped++;return;}
        if(j.dry) {j.changed++;return;}
        if(level.setBlockAndUpdate(p,target)) {
            j.dst.add(p,old,target);j.changed++;
        } else j.skipped++;
    }
    void tick(MinecraftServer server) {
        long ms=server.getAverageTickTimeNanos()/1000000;
        long budget=ms>=45?400000:ms>=30?1200000:3500000;
        process(server,writer,budget);
        process(server,reader,budget/2);
    }
    private void process(MinecraftServer server,Job j,long budget) {
        if(j==null || server!=j.server)return;
        try {
            check(!j.cancelled&&!j.call.expired(),"Stopped");
            if(j.call.paused())return;
            ServerLevel level=server.getLevel(j.dimension);
            check(level!=null&&!server.isPublished()&&server.getWorldData().isAllowCommands(),"Private world with commands enabled required");
            long end=System.nanoTime()+budget;
            if(!j.ready)prepare(j,level,end);
            if(!j.ready)return;
            if(j.queryPlayer!=null){
                var player=server.getPlayerList().getPlayer(j.queryPlayer);
                check(player!=null&&player.level()==level,"Player changed world");
                var a=j.call.args();
                Object response;
                if(j.call.name().equals("block"))response=View.blocks(level,a);
                else if("chunk".equals(str(a,"op",""))){
                    var at=pos(a.get("pos"));
                    response=Map.of("x",at.getX()>>4,"z",at.getZ()>>4,"loaded",level.hasChunkAt(at),"wasLoaded",j.loadedBefore);
                }else response=WorldTools.readLoaded(player,a);
                j.lease.close(level);
                reader=null;
                j.call.result().complete(response);
                return;
            }
            // Do not let an earlier scene voxel change eligibility of later neighbors.
            boolean orient=j.scene!=null&&flag(j.call.args(),"autoOrient");
            if(j.scene!=null&&j.mask!=null&&(orient||j.mask.exposed||j.mask.adjacent!=null)){
                if(j.rejected==null)j.rejected=new BitSet(j.total);
                while(j.checked<j.total){
                    var p=BlockPos.of(j.scene.order[j.checked]);
                    if(!level.hasChunkAt(p)||!j.mask.accepts(level,p,level.getBlockState(p))){
                        j.rejected.set(j.checked);
                        if(orient){
                            if(j.excluded==null)j.excluded=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
                            j.excluded.add(p.asLong());
                        }
                    }
                    if((++j.checked&15)==0&&System.nanoTime()>=end)return;
                }
            }
            if(orient&&j.oriented<j.total){
                if(j.sorted==null){
                    j.sorted=new long[j.total];j.orientedStates=new BlockState[j.total];
                    if(j.excluded!=null)j.reorderedMask=new BitSet(j.total);
                }
                while(j.oriented<j.total){
                    long k=j.scene.order[j.oriented++];
                    var s=j.styles[j.scene.styleFor(k)];
                    boolean ladder=s.getBlock() instanceof net.minecraft.world.level.block.LadderBlock;
                    int at=ladder?j.total-1-j.attachments++:j.regular++;
                    j.sorted[at]=k;
                    if(j.excluded!=null&&j.excluded.contains(k))j.reorderedMask.set(at);
                    else {
                        s=Orientation.resolve(level,BlockPos.of(k),s,q->{
                            long key=q.asLong();
                            int style=j.scene.styleFor(key);
                            if(style>=0&&(j.excluded==null||!j.excluded.contains(key)))return j.styles[style];
                            return level.hasChunkAt(q)?level.getBlockState(q):net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
                        });
                    }
                    j.orientedStates[at]=s;
                    if(j.oriented<j.total&&(j.oriented&15)==0&&System.nanoTime()>=end)return;
                }
                j.scene.order=j.sorted;
                j.scene.releaseIndex();
                if(j.excluded!=null){j.rejected=j.reorderedMask;j.excluded=null;}
            }
            for(int i=0;j.processed<j.total && i<(j.read?32768:4096);i++) {
                if(i>0 && (i%16==0||!j.read)&&System.nanoTime()>=end)break;
                cell(j,level);
                if(j.src!=null)j.src.count--;
                j.processed++;
            }
            j.call.progress(j.processed,j.total);
            if(j.processed==j.total){
                if(j.survey!=null){
                    if(j.analysis==null)j.analysis=CompletableFuture.supplyAsync(j.survey::analyze,Thread::startVirtualThread);
                    if(!j.analysis.isDone())return;
                    j.analysis.join();
                }
                finish(j,null);
            }
        }catch(Exception e){finish(j,e.toString());}
    }
    private void finish(Job j,String error) {
        if(!j.read&&!j.dry)Freshness.wrote();
        if(j.lease!=null)j.lease.close(j.server.getLevel(j.dimension));
        if(j.src!=null && j.src.count==0) {
            (j.back?undo:redo).pop().close();
        }
        if(j.dst!=null) {
            if(j.dst.count>0) {
                if(!j.forward&&!j.back)clear(redo);
                var list=j.back?redo:undo;
                list.push(j.dst);
                while(list.size()>50)list.removeLast().close();
            } else j.dst.close();
        }
        if(j.read)reader=null;else writer=null;
        if(error!=null){j.call.fail(error+"; changed="+j.changed);return;}
        var out=new LinkedHashMap<String,Object>();
        out.put("processed",j.processed);out.put("unloaded",j.missing);
        if(j.verify!=null){
            int differences=j.absent+j.wrong+j.properties+j.extra;
            int checked=j.matching+differences;
            boolean complete=j.verify.unknown()==0&&j.missing==0;
            out.put("verification",!complete?"incomplete":checked==0?"empty":differences>0?"different":"match");
            out.put("checked",checked);out.put("matching",j.matching);
            out.put("masked",j.verify.masked());out.put("unloadedAtPreview",j.verify.unknown());
            out.put("diff",diff(j));out.put("sampleDifferences",j.differences);
        } else if(j.volume!=null) {
            register(j.name,j.volume);
            out.put("blockEntityCount",j.volume.tags.size());
            out.put("name",j.name);out.put("size",List.of(j.volume.x,j.volume.y,j.volume.z));
            out.put("paletteSize",j.volume.palette.size());
        } else if(j.survey!=null)out.put("survey",j.analysis.join());
        else if(j.read){
            if(j.mask!=null)out.put("masked",j.masked);
            out.put("data",j.mode.equals("counts")?j.counts:j.found);
        }
        else {
            out.put(j.dry?"wouldChange":"changed",j.changed);
            if(j.mask!=null)out.put("masked",j.masked);
            if(j.scene!=null){
                if(j.total>0)out.put("bounds",List.of(j.scene.lo,j.scene.hi));
                if(j.scene.stages!=null)out.put("stages",j.scene.stages);
                out.put("overlaps",j.scene.overlaps);
                out.put("materialOverwrites",j.scene.collisions);
                if(j.scene.requested>0)out.put("scatter",List.of(j.scene.scattered,j.scene.requested));
                out.put("diff",diff(j));
                out.put("matching",j.matching);out.put("occupied",j.occupied);
                if(j.dry&&j.scene.stages==null){
                    var ref=Long.toUnsignedString(ThreadLocalRandom.current().nextLong(),36);
                    preview=new Preview(ref,j.server,j.dimension,j.call.args(),j.ground,j.scene.order,j.targets,j.masked,j.missing);
                    out.put("sceneRef",ref);
                    out.put("sampleDifferences",j.differences);
                }
            }
            out.put("withData",j.withData);out.put("conflicts",j.conflicts);
            out.put("skipped",j.skipped);out.put("history",undo.size());out.put("redo",redo.size());
        }
        j.call.result().complete(out);
    }
}
