package dev.minecraftmcp;

import com.google.gson.JsonObject;
import net.minecraft.world.item.crafting.display.*;
import net.minecraft.client.*;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.*;
import java.util.*;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import static dev.minecraftmcp.MinecraftMcp.*;

final class View {
    private static double r(double n) { return Math.round(n*1000)/1000d; }
    static double[] vec(Vec3 v) { return new double[]{r(v.x),r(v.y),r(v.z)}; }
    static int[] xyz(BlockPos p) { return new int[]{p.getX(),p.getY(),p.getZ()}; }
    static String id(Object k) { String s=k.toString();return s.startsWith("minecraft:")?s.substring(10):s; }
    static Object stack(ItemStack s) {
        if (s.isEmpty()) return List.of();
        var values = new ArrayList<Object>();
        values.add(id(BuiltInRegistries.ITEM.getKey(s.getItem())));
        values.add(s.getCount());
        if (s.isDamaged()) values.add(s.getDamageValue());
        return values;
    }

    static Object blocks(net.minecraft.world.level.Level level,JsonObject a){
        var out=new LinkedHashMap<String,Object>();
        if(a.has("points")){
            var points=a.getAsJsonArray("points");
            check(points.size()>0&&points.size()<=256&&!a.has("pos")&&!a.has("nbt"),"Use 1..256 points without pos or nbt");
            var ids=new LinkedHashMap<net.minecraft.world.level.block.state.BlockState,Integer>();
            int[] data=new int[points.size()];
            int unloaded=0;
            for(int i=0;i<points.size();i++){
                var at=pos(points.get(i));
                check(level.isInWorldBounds(at),"Point outside world");
                // ClientLevel.hasChunk returns true even for the placeholder EmptyLevelChunk.
                var chunk=level.getChunkSource().getChunkNow(at.getX()>>4,at.getZ()>>4);
                if(chunk==null){data[i]=-1;unloaded++;continue;}
                data[i]=ids.computeIfAbsent(chunk.getBlockState(at),state->ids.size());
            }
            return Map.of("palette",ids.keySet().stream().map(BlockStateParser::serialize).toList(),"data",data,"unloaded",unloaded);
        }
        var b=pos(a.get("pos"));
        check(level.isInWorldBounds(b)&&level.getChunkSource().getChunkNow(b.getX()>>4,b.getZ()>>4)!=null,"Outside loaded world");
        out.put("block",BlockStateParser.serialize(level.getBlockState(b)));
        out.put("light",level.getMaxLocalRawBrightness(b));
        out.put("signal",level.getBestNeighborSignal(b));
        out.put("biome",level.getBiome(b).getRegisteredName());
        if (flag(a,"nbt") && level.getBlockEntity(b)!=null) {
            var tag=level.getBlockEntity(b).saveWithFullMetadata(level.registryAccess()).toString();
            out.put(level.isClientSide()?"clientNbt":"serverNbt",tag.substring(0,Math.min(tag.length(),8192)));
        }
        return out;
    }

    private static boolean wanted(Set<String> fields,String key){return fields==null||fields.contains(key);}

    static Object read(Minecraft mc,String name,JsonObject a) {
        var p = mc.player;
        var level = mc.level;
        var out = new LinkedHashMap<String,Object>();
        String filter = str(a,"filter","");
        int limit = num(a,"limit",48,1,name.equals("entities")?4096:256);
        int start = num(a,"offset",0,0,1000000);
        switch (name) {
            case "state" -> {
                Set<String> fields=null;
                if(a.has("fields")){
                    fields=new HashSet<>();
                    for(var k:a.getAsJsonArray("fields"))fields.add(k.getAsString());
                }
                if(fields!=null&&fields.contains("perf")){
                    var runtime=Runtime.getRuntime();
                    long gc=0,millis=0;
                    for(var bean:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()){
                        gc+=Math.max(0,bean.getCollectionCount());millis+=Math.max(0,bean.getCollectionTime());
                    }
                    var proc=ProcessHandle.current();
                    out.put("perf",Map.of("heap",runtime.totalMemory()-runtime.freeMemory(),"committed",runtime.totalMemory(),
                        "max",runtime.maxMemory(),"gc",gc,"gcMs",millis,"cpuMs",proc.info().totalCpuDuration().map(java.time.Duration::toMillis).orElse(-1L),
                        "pid",proc.pid(),"nanos",System.nanoTime(),"fpsLimit",mc.getFramerateLimitTracker().getFramerateLimit(),
                        "throttle",mc.getFramerateLimitTracker().getThrottleReason().name()));
                }
                if(wanted(fields,"world"))out.put("world",level != null && p != null);
                if(wanted(fields,"paused"))out.put("paused",mc.isPaused());
                if(wanted(fields,"screen"))out.put("screen",mc.screen==null ? "" : mc.screen.getClass().getSimpleName());
                if(wanted(fields,"fps"))out.put("fps",mc.getFps());
                if(wanted(fields,"version"))out.put("version",version);
                if (level==null || p==null || mc.gameMode==null) return out;
                if(wanted(fields,"dimension"))out.put("dimension",id(level.dimension().identifier()));
                if(wanted(fields,"tick"))out.put("tick",level.getGameTime());
                if(wanted(fields,"time"))out.put("time",level.getOverworldClockTime());
                if(wanted(fields,"weather"))out.put("weather",level.isThundering()?"thunder":level.isRaining()?"rain":"clear");
                if(wanted(fields,"biome"))out.put("biome",level.getBiome(p.blockPosition()).getRegisteredName());
                if(wanted(fields,"mode"))out.put("mode",mc.gameMode.getPlayerMode().getName());
                if(wanted(fields,"pos"))out.put("pos",vec(p.position()));
                if(wanted(fields,"eye"))out.put("eye",vec(p.getEyePosition()));
                if(wanted(fields,"velocity"))out.put("velocity",vec(p.getDeltaMovement()));
                if(wanted(fields,"yaw"))out.put("yaw",r(p.getYRot()));
                if(wanted(fields,"pitch"))out.put("pitch",r(p.getXRot()));
                if(wanted(fields,"hp"))out.put("hp",p.getHealth());
                if(wanted(fields,"hunger"))out.put("hunger",p.getFoodData().getFoodLevel());
                if(wanted(fields,"xp"))out.put("xp",p.experienceLevel);
                if(wanted(fields,"air"))out.put("air",p.getAirSupply());
                if(wanted(fields,"ground"))out.put("ground",p.onGround());
                if(wanted(fields,"flying"))out.put("flying",p.getAbilities().flying);
                if(wanted(fields,"using"))out.put("using",p.isUsingItem());
                if(wanted(fields,"selected"))out.put("selected",p.getInventory().getSelectedSlot());
                if(wanted(fields,"main"))out.put("main",stack(p.getMainHandItem()));
                if(wanted(fields,"off"))out.put("off",stack(p.getOffhandItem()));
                if(wanted(fields,"effects"))out.put("effects",p.getActiveEffects().stream().map(f->List.of(f.getEffect().getRegisteredName(),f.getAmplifier(),f.getDuration())).toList());
                if (wanted(fields,"vehicle")&&p.getVehicle()!=null) out.put("vehicle",p.getVehicle().getId());
                if (wanted(fields,"target")&&mc.hitResult instanceof BlockHitResult b && b.getType()==HitResult.Type.BLOCK)
                    out.put("target",List.of(xyz(b.getBlockPos()),b.getDirection().getName(),BlockStateParser.serialize(level.getBlockState(b.getBlockPos()))));
                if (wanted(fields,"entity")&&mc.hitResult instanceof EntityHitResult h) out.put("entity",h.getEntity().getId());
                var server = mc.getSingleplayerServer();
                if (wanted(fields,"mspt")&&server!=null) out.put("mspt",r(server.getAverageTickTimeNanos()/1e6));
                if (flag(a,"inventory")) out.put("inventory",read(mc,"inventory",new JsonObject()));
                if (flag(a,"messages")) synchronized(messages) { out.put("messages",List.copyOf(messages)); }
            }
            case "inventory" -> {
                var menu=p.containerMenu;
                out.put("menu",menu.getClass().getSimpleName());
                if(flag(a,"layout")){
                    String type;
                    try{type=BuiltInRegistries.MENU.getKey(menu.getType()).toString();}
                    catch(UnsupportedOperationException ex){
                        if(menu==p.inventoryMenu)type="player";
                        else if(menu instanceof HorseInventoryMenu)type="horse";
                        else if(mc.screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen)type="creative";
                        else type="unregistered";
                    }
                    out.put("type",type);
                    var layout=new ArrayList<Object>();
                    for(int i=0;i<menu.slots.size();i++){
                        var slot=menu.getSlot(i);
                        layout.add(List.of(i,slot.container==p.getInventory()?"player":"menu",slot.getContainerSlot(),
                            slot.x,slot.y,slot.isActive(),slot.mayPickup(p),slot.getMaxStackSize()));
                    }
                    out.put("layout",layout);
                }
                out.put("id",menu.containerId);
                out.put("revision",menu.getStateId());
                out.put("cursor",stack(menu.getCarried()));
                out.put("size",menu.slots.size());
                var slots=new TreeMap<Integer,Object>();
                for (int i=0;i<menu.slots.size();i++) {
                    var s=menu.slots.get(i);
                    if (s.hasItem()) slots.put(i,stack(s.getItem()));
                }
                out.put("slots",slots);
                if (a.has("slot")) {
                    int i=num(a,"slot",-1,0,menu.slots.size()-1);
                    var item=menu.getSlot(i).getItem();
                    out.put("name",item.getHoverName().getString());
                    var patch=item.getComponentsPatch().toString();
                    out.put("components",patch.substring(0,Math.min(4096,patch.length())));
                }
                if (menu instanceof AbstractFurnaceMenu f) out.put("furnace",List.of(f.getBurnProgress(),f.getLitProgress()));
                if(menu instanceof BrewingStandMenu b)out.put("brewing",List.of(b.getFuel(),b.getBrewingTicks()));
                if(menu instanceof StonecutterMenu s)out.put("stonecutter",List.of(s.getSelectedRecipeIndex(),
                    s.getVisibleRecipes().entries().stream().limit(128).map(e->e.recipe().optionDisplay().resolveForStacks(SlotDisplayContext.fromLevel(level)).stream().map(View::stack).toList()).toList()));
                if(menu instanceof LoomMenu l)out.put("loom",List.of(l.getSelectedBannerPatternIndex(),l.getSelectablePatterns().stream().map(h->h.getRegisteredName()).toList()));
                if(menu instanceof CrafterMenu c)out.put("crafter",List.of(c.isPowered(),java.util.stream.IntStream.range(0,9).filter(c::isSlotDisabled).toArray()));
                if(menu instanceof BeaconMenu b)out.put("beacon",List.of(b.getLevels(),b.hasPayment(),
                    b.getPrimaryEffect()==null?"":b.getPrimaryEffect().getRegisteredName(),b.getSecondaryEffect()==null?"":b.getSecondaryEffect().getRegisteredName()));
                if(menu instanceof LecternMenu l)out.put("page",l.getPage());
                if (menu instanceof AnvilMenu anvil) out.put("cost",anvil.getCost());
                if (menu instanceof EnchantmentMenu ench) out.put("enchant",List.of(ench.costs,ench.enchantClue,ench.levelClue));
                if (menu instanceof MerchantMenu m) out.put("trades",m.getOffers().stream().map(o->
                    List.of(stack(o.getCostA()),stack(o.getCostB()),stack(o.getResult()),o.isOutOfStock())).toList());
            }
            case "screen" -> {
                var s=mc.screen;
                if (s==null) return Map.of("screen","");
                out.put("screen",s.getClass().getSimpleName());
                out.put("title",s.getTitle().getString());
                out.put("size",List.of(s.width,s.height));
                var widgets=new ArrayList<Object>();
                for (var child:s.children()) if (child instanceof AbstractWidget w && w.visible)
                    widgets.add(List.of(w.getMessage().getString(),w.getX()+w.getWidth()/2,w.getY()+w.getHeight()/2,w.active));
                out.put("widgets",widgets);
                if (s instanceof AbstractContainerScreen<?> inv)
                    out.put("slots",inv.getMenu().slots.stream().map(slot->List.of(inv.getLeftPos()+slot.x+8,inv.getTopPos()+slot.y+8)).toList());
            }
            case "entities" -> {
                int radius=num(a,"radius",24,1,512);
                var list=level.getEntities(p,p.getBoundingBox().inflate(radius),e->e.distanceToSqr(p)<=radius*radius
                    && (filter.isEmpty() || BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().contains(filter)));
                list.sort(Comparator.comparingDouble(e->e.distanceToSqr(p)));
                return list.stream().skip(start).limit(limit).map(e->List.of(e.getId(),id(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType())),
                    vec(e.position()),e instanceof LivingEntity l ? l.getHealth() : e instanceof ItemEntity item ? stack(item.getItem()) : "",
                    e.getName().getString())).toList();
            }
            case "block" -> {return blocks(level,a);}
            case "scan" -> {
                BlockPos first=pos(a.get("from")),last=pos(a.get("to"));
                var lo=BlockPos.min(first,last);
                var hi=BlockPos.max(first,last);
                String mode=str(a,"mode","counts");
                check(level.isInWorldBounds(lo)&&level.isInWorldBounds(hi),"Out of bounds");
                int dx=hi.getX()-lo.getX()+1,dy=hi.getY()-lo.getY()+1,dz=hi.getZ()-lo.getZ()+1;
                check(dx>0&&dy>0&&dz>0&&(long)dx*dy*dz<=16384,"Max 16384 blocks without background");
                if (mode.equals("height")) check(dy==1 && dx*dz<=4096,"Height uses a single Y layer, max 4096 columns");
                var palette=new LinkedHashMap<String,Integer>();
                var counts=new LinkedHashMap<String,Integer>();
                var data=new ArrayList<Object>();
                var keys=new IdentityHashMap<net.minecraft.world.level.block.state.BlockState,String>();
                int prev=-1,run=0;
                net.minecraft.world.level.chunk.LevelChunk chunk=null;
                for (var b: BlockPos.betweenClosed(lo,hi)) {
                    int cx=b.getX()>>4,cz=b.getZ()>>4;
                    if(chunk==null||chunk.getPos().x()!=cx||chunk.getPos().z()!=cz){
                        chunk=level.getChunkSource().getChunkNow(cx,cz);
                        check(chunk!=null,"Unloaded chunk");
                    }
                    if (mode.equals("height")) {
                        data.add(level.getHeight(Heightmap.Types.WORLD_SURFACE,b.getX(),b.getZ()));
                        continue;
                    }
                    var state=chunk.getBlockState(b);
                    String key=keys.computeIfAbsent(state,s->flag(a,"properties")?BlockStateParser.serialize(s):id(BuiltInRegistries.BLOCK.getKey(s.getBlock())));
                    if (mode.equals("rle")) {
                        int n=palette.computeIfAbsent(key,k->palette.size());
                        if (n!=prev) {
                            if (run>0) { data.add(prev);data.add(run); }
                            prev=n;run=0;
                        }
                        run++;
                    } else if (key.contains(filter)) {
                        if (mode.equals("find")) {
                            data.add(List.of(xyz(b),key));
                            if (data.size()==limit) break;
                        } else counts.merge(key,1,Integer::sum);
                    }
                }
                if (run>0) { data.add(prev);data.add(run);out.put("palette",palette.keySet()); }
                if (mode.equals("counts")) return counts;
                out.put("data",data);
            }
            case "registry" -> {
                String kind=str(a,"kind","item");
                if (kind.equals("binding"))
                    return Arrays.stream(mc.options.keyMappings).filter(k->!k.getCategory().equals(KeyMapping.Category.DEBUG))
                        .map(KeyMapping::getName).filter(k->k.contains(filter)).skip(start).limit(limit).toList();
                if (kind.equals("syntax")) {
                    check(p!=null,"Open a world");
                    var d=p.connection.getCommands();
                    return d.getRoot().getChildren().stream().flatMap(root->Arrays.stream(d.getAllUsage(root,p.connection.getSuggestionsProvider(),false))
                        .map(t->(root.getName()+" "+t).strip())).filter(t->t.contains(filter)).skip(start).limit(limit).toList();
                }
                if (kind.equals("command")) {
                    check(p!=null,"Open a world");
                    return p.connection.getCommands().getRoot().getChildren().stream().map(n->n.getName())
                        .filter(n->n.contains(filter)).skip(start).limit(limit).toList();
                }
                if(kind.equals("states")){
                    return BuiltInRegistries.BLOCK.keySet().stream().filter(k->k.toString().contains(filter))
                        .skip(start).limit(limit).map(k->{
                            var b=BuiltInRegistries.BLOCK.getOptional(k).orElseThrow();
                            var state=b.defaultBlockState();
                            return List.of(BlockStateParser.serialize(state),b.getStateDefinition().getPossibleStates().size(),
                                state.hasBlockEntity(),Vanilla.properties(state));
                        }).toList();
                }
                if(kind.equals("block_tag")||kind.equals("item_tag")){
                    check(level!=null,"Open a world");
                    var tags=kind.equals("block_tag")?BuiltInRegistries.BLOCK.getTags().map(t->t.key().location()):
                        BuiltInRegistries.ITEM.getTags().map(t->t.key().location());
                    return tags.map(k->"#"+k).filter(k->k.contains(filter)).skip(start).limit(limit).toList();
                }
                if(Set.of("biome","enchantment","damage","banner","trim_pattern","trim_material","dimension_type").contains(kind))
                    check(level!=null,"Open a world");
                var reg=switch(kind) {
                    case "potion" -> BuiltInRegistries.POTION;
                    case "fluid" -> BuiltInRegistries.FLUID;
                    case "attribute" -> BuiltInRegistries.ATTRIBUTE;
                    case "block_entity" -> BuiltInRegistries.BLOCK_ENTITY_TYPE;
                    case "component" -> BuiltInRegistries.DATA_COMPONENT_TYPE;
                    case "profession" -> BuiltInRegistries.VILLAGER_PROFESSION;
                    case "menu" -> BuiltInRegistries.MENU;
                    case "recipe_type" -> BuiltInRegistries.RECIPE_TYPE;
                    case "stat" -> BuiltInRegistries.CUSTOM_STAT;
                    case "biome" -> level.registryAccess().lookupOrThrow(Registries.BIOME);
                    case "enchantment" -> level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
                    case "damage" -> level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE);
                    case "banner" -> level.registryAccess().lookupOrThrow(Registries.BANNER_PATTERN);
                    case "trim_material" -> level.registryAccess().lookupOrThrow(Registries.TRIM_MATERIAL);
                    case "trim_pattern" -> level.registryAccess().lookupOrThrow(Registries.TRIM_PATTERN);
                    case "dimension_type" -> level.registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE);
                    case "block" -> BuiltInRegistries.BLOCK;
                    case "entity" -> BuiltInRegistries.ENTITY_TYPE;
                    case "effect" -> BuiltInRegistries.MOB_EFFECT;
                    case "sound" -> BuiltInRegistries.SOUND_EVENT;
                    case "particle" -> BuiltInRegistries.PARTICLE_TYPE;
                    default -> BuiltInRegistries.ITEM;
                };
                return reg.keySet().stream().map(Object::toString).filter(k->k.contains(filter)).skip(start).limit(limit).toList();
            }
            case "recipes" -> {
                var context=SlotDisplayContext.fromLevel(level);
                var rows=new ArrayList<Object>();
                int skipped=0;
                outer: for (var group:p.getRecipeBook().getCollections()) for (var recipe:group.getRecipes()) {
                    var items=recipe.resultItems(context);
                    if (!filter.isEmpty() && items.stream().noneMatch(s->BuiltInRegistries.ITEM.getKey(s.getItem()).toString().contains(filter))) continue;
                    if (skipped++<start) continue;
                    var row=new ArrayList<Object>(List.of(recipe.id().index(),recipe.display().getClass().getSimpleName(),items.stream().map(View::stack).toList()));
                    if(flag(a,"ingredients")) {
                        var display=recipe.display();
                        List<SlotDisplay> recipeSlots=switch(display) {
                            case ShapedCraftingRecipeDisplay s -> s.ingredients();
                            case ShapelessCraftingRecipeDisplay s -> s.ingredients();
                            case FurnaceRecipeDisplay s -> List.of(s.ingredient());
                            case SmithingRecipeDisplay s -> List.of(s.template(),s.base(),s.addition());
                            case StonecutterRecipeDisplay s -> List.of(s.input());
                            default -> List.of();
                        };
                        row.add(recipeSlots.stream().map(slot->slot.resolveForStacks(context).stream().limit(16).map(View::stack).toList()).toList());
                        if(display instanceof ShapedCraftingRecipeDisplay s)row.add(List.of(s.width(),s.height()));
                    }
                    rows.add(row);
                    if (rows.size()>=limit) break outer;
                }
                return rows;
            }
            default -> throw new IllegalArgumentException("Unknown tool "+name);
        }
        return out;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean capturing=new java.util.concurrent.atomic.AtomicBoolean();
    static void screenshot(Minecraft mc,Call c) {
        int max=num(c.args(),"width",960,160,1920);
        check(capturing.compareAndSet(false,true),"Screenshot busy");
        c.result().whenComplete((v,e)->capturing.set(false));
        Screenshot.takeScreenshot(mc.getMainRenderTarget(),image->Thread.startVirtualThread(()->{
            try (image) {
                int left=0,top=0,width=image.getWidth(),height=image.getHeight();
                if(c.args().has("crop")){
                    var r=c.args().getAsJsonArray("crop");
                    check(r.size()==4,"Use crop [left,top,width,height] in fractions of frame");
                    double x=r.get(0).getAsDouble(),y=r.get(1).getAsDouble(),dx=r.get(2).getAsDouble(),dy=r.get(3).getAsDouble();
                    check(x>=0&&y>=0&&dx>0&&dy>0&&x+dx<=1&&y+dy<=1,"Crop outside frame");
                    left=(int)(x*width);top=(int)(y*height);
                    width=Math.max(1,(int)Math.ceil((x+dx)*width)-left);
                    height=Math.max(1,(int)Math.ceil((y+dy)*height)-top);
                }
                double scale=Math.min(1.0,Math.min((double)max/width,3840.0/height));
                int w=Math.max(1,(int)(width*scale)), h=Math.max(1,(int)(height*scale));
                var rgb=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
                for (int y=0;y<h;y++) for (int x=0;x<w;x++)
                    rgb.setRGB(x,y,image.getPixel(left+x*width/w,top+y*height/h));
                var bytes=new ByteArrayOutputStream();
                ImageIO.write(rgb,"png",bytes);
                c.result().complete(Map.of("png",Base64.getEncoder().encodeToString(bytes.toByteArray())));
            } catch (Exception ex) { c.fail(ex.toString()); }
        }));
    }
}
