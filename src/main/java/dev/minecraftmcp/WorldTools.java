package dev.minecraftmcp;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.Container;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.PlayerInventoryWrapper;
import net.neoforged.neoforge.transfer.transaction.Transaction;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import static dev.minecraftmcp.MinecraftMcp.*;

final class WorldTools {
    static void run(Minecraft mc,Call c) {
        var server=mc.getSingleplayerServer();
        check(server!=null&&!server.isPublished(),"Private singleplayer only");
        var uuid=mc.player.getUUID();
        server.execute(()->{
            if(c.expired()){c.fail("Request expired");return;}
            try {
                var player=server.getPlayerList().getPlayer(uuid);
                check(player!=null&&!server.isPublished(),"Player disconnected or LAN open");
                var a=c.args();
                String op=str(a,"op","");
                if(op.equals("usage")) {
                    var src=player.createCommandSourceStack();
                    var d=server.getCommands().getDispatcher();
                    var root=d.getRoot().getChild(str(a,"name",""));
                    check(root!=null&&root.canUse(src),"Command not available");
                    c.result().complete(Arrays.stream(d.getAllUsage(root,src,true)).limit(128).toList());
                    return;
                }
                check(server.getWorldData().isAllowCommands(),"Enable commands in this world");
                if(op.equals("trace")){Telemetry.start(player,c);return;}
                Object result;
                try{result=apply(player,op,a);}
                finally{if(!LOADING_READS.contains(op))Freshness.wrote();}
                c.result().complete(result);
            }catch(Exception e){c.fail(e.toString());}
        });
    }
    private static void items(ServerPlayer p,ResourceHandler<ItemResource> box,String op,JsonObject a,Map<String,Object> result) {
        int start=num(a,"offset",0,0,box.size());
        if(op.equals("transfer")) {
            var player=PlayerInventoryWrapper.of(p);
            ResourceHandler<ItemResource> src=flag(a,"out")?box:player;
            ResourceHandler<ItemResource> dst=flag(a,"out")?player:box;
            int i=num(a,"slot",-1,0,src.size()-1),j=num(a,"dest",-1,0,dst.size()-1);
            var origin=src.getResource(i);
            check(!origin.isEmpty(),"Empty slot");
            int available=src.getAmountAsInt(i);
            int n=num(a,"count",available,1,available);
            try(var tx=Transaction.openRoot()){
                check(src.extract(i,origin,n,tx)==n,"Source rejected transfer");
                check(dst.insert(j,origin,n,tx)==n,"Destination rejected transfer");
                tx.commit();
            }
            result.put("moved",n);
        }
        var slots=new TreeMap<Integer,Object>();
        int end=start+Math.min(256,box.size()-start);
        for(int i=start;i<end;i++) {
            var item=box.getResource(i);
            if(item.isEmpty())continue;
            var stack=item.toStack();
            var row=new ArrayList<Object>();
            row.add(View.id(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem())));
            row.add(box.getAmountAsLong(i));
            if(stack.isDamaged())row.add(stack.getDamageValue());
            slots.put(i,row);
        }
        result.put("slots",slots);result.put("size",box.size());
        result.put("next",end==box.size()?-1:end);
        result.put("handler","neoforge");
    }
    private static double value(JsonObject a,double low,double high) {
        double n=a.get("value").getAsDouble();
        check(n>=low&&n<=high,"Value outside "+low+".."+high);
        return n;
    }
    private static boolean toggle(JsonObject a) {
        check(a.has("enabled"),"Supply enabled");return flag(a,"enabled");
    }
    static final Set<String> LOADING_READS=Set.of("chunk","height","inspect","physics","signals","block_nbt","sign_read","container","circuit");
    static Object readLoaded(ServerPlayer player,JsonObject a)throws Exception {
        String op=str(a,"op","");
        check(LOADING_READS.contains(op),"Unsupported read");
        return apply(player,op,a);
    }
    private static Object apply(ServerPlayer p,String op,JsonObject a)throws Exception {
        ServerLevel level=p.level();
        var e=a.has("entity")?level.getEntity(a.get("entity").getAsInt()):p;
        check(e!=null,"Missing entity");
        var result=new LinkedHashMap<String,Object>();
        switch(op){
            case "circuit"->{return Telemetry.circuit(level,a);}
            case "physics","fluid","schedule"->{return Telemetry.physics(level,op,a);}
            case "behavior","navigate","face","home","clear_home","halt","aggressive","offers","restock"->{return Society.mob(p,e,op,a);}
            case "village","portals","raid","raid_start","raid_stop"->{return Society.local(p,op,a);}
            case "dimensions","project","travel","portal","ignite","generation","biome_fill","feature","structure"->{return Geography.run(p,op,a);}
        }
        if(Set.of("stats","advancements","book").contains(op))return Vanilla.player(p,op,a);
        if(a.has("pos")) {
            var b=pos(a.get("pos"));
            check(level.isInWorldBounds(b),"Point outside world");
            if(op.equals("chunk"))return Map.of("x",b.getX()>>4,"z",b.getZ()>>4,"loaded",level.hasChunkAt(b));
            if(op.equals("force_chunk"))return Map.of("changed",level.setChunkForced(b.getX()>>4,b.getZ()>>4,toggle(a)));
            check(level.hasChunkAt(b),"Unloaded chunk");
            var state=level.getBlockState(b);
            var be=level.getBlockEntity(b);
            switch(op) {
                case "inspect","configure" -> {return Vanilla.inspect(p,b,a);}
                case "height" -> {
                    for(var h:List.of(Heightmap.Types.WORLD_SURFACE,Heightmap.Types.OCEAN_FLOOR,
                        Heightmap.Types.MOTION_BLOCKING,Heightmap.Types.MOTION_BLOCKING_NO_LEAVES))
                        result.put(h.name(),level.getHeight(h,b.getX(),b.getZ()));
                }
                case "signals" -> {
                    for(var d:Direction.values())result.put(d.getName(),List.of(level.getSignal(b,d),
                        level.getDirectSignal(b,d),state.getAnalogOutputSignal(level,b,d)));
                    result.put("incoming",level.getBestNeighborSignal(b));
                }
                case "lever" -> {check(state.getBlock() instanceof LeverBlock,"Need lever");((LeverBlock)state.getBlock()).pull(state,level,b,p);}
                case "button" -> {check(state.getBlock() instanceof ButtonBlock,"Need button");((ButtonBlock)state.getBlock()).press(state,level,b,p);}
                case "update" -> level.updateNeighborsAt(b,state.getBlock());
                case "block_nbt" -> {
                    check(be!=null,"No block entity");
                    String text=be.saveWithFullMetadata(level.registryAccess()).toString();
                    int start=num(a,"offset",0,0,text.length()),end=Math.min(start+16384,text.length());
                    return Map.of("snbt",text.substring(start,end),"next",end==text.length()?-1:end);
                }
                case "sign_read","sign_write" -> {
                    check(be instanceof SignBlockEntity,"Need sign");
                    var sign=(SignBlockEntity)be;
                    boolean front=!flag(a,"back");var text=sign.getText(front);
                    if(op.equals("sign_write")) {
                        var lines=a.getAsJsonArray("lines");
                        check(lines.size()<=4,"Max four lines");
                        for(int i=0;i<lines.size();i++)text=text.setMessage(i,Component.literal(lines.get(i).getAsString()));
                        sign.setText(text,front);
                    }
                    result.put("lines",Arrays.stream(text.getMessages(false)).map(Component::getString).toList());
                }
                case "container","transfer" -> {
                    if(!(be instanceof Container)||a.has("side")) {
                        Direction side=a.has("side")?Direction.byName(str(a,"side","")):null;
                        check(side!=null||!a.has("side"),"Invalid side");
                        var handler=level.getCapability(Capabilities.Item.BLOCK,b,side);
                        check(handler!=null,"No item handler on this side");
                        items(p,handler,op,a,result);
                        break;
                    }
                    var box=(Container)be;
                    if(op.equals("transfer")) {
                        Container src=flag(a,"out")?box:p.getInventory();
                        Container dst=flag(a,"out")?p.getInventory():box;
                        int i=num(a,"slot",-1,0,src.getContainerSize()-1),j=num(a,"dest",-1,0,dst.getContainerSize()-1);
                        var origin=src.getItem(i);var target=dst.getItem(j);
                        check(!origin.isEmpty()&&src.canTakeItem(dst,i,origin)&&dst.canPlaceItem(j,origin),"Slot rejected");
                        check(target.isEmpty()||ItemStack.isSameItemSameComponents(origin,target),"Different item");
                        int n=num(a,"count",origin.getCount(),1,origin.getCount());
                        check(target.getCount()+n<=dst.getMaxStackSize(origin),"Insufficient space");
                        var moved=src.removeItem(i,n);
                        check(!moved.isEmpty(),"Nothing removed");
                        dst.setItem(j,moved.copyWithCount(target.getCount()+moved.getCount()));
                        src.setChanged();dst.setChanged();
                        result.put("moved",moved.getCount());
                    }
                    var slots=new TreeMap<Integer,Object>();
                    for(int i=0;i<box.getContainerSize();i++)if(!box.getItem(i).isEmpty())slots.put(i,View.stack(box.getItem(i)));
                    result.put("slots",slots);result.put("size",box.getContainerSize());
                }
                default -> throw new IllegalArgumentException("Invalid block operation");
            }
            result.put("block",net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(level.getBlockState(b)));
            return result;
        }
        switch(op) {
            case "entity" -> {}
            case "freeze" -> {check(e instanceof Mob,"Need mob");((Mob)e).setNoAi(toggle(a));}
            case "target" -> {
                check(e instanceof Mob,"Need mob");
                var target=a.has("target")?level.getEntity(a.get("target").getAsInt()):null;
                check(!a.has("target")||target instanceof LivingEntity,"Missing target");((Mob)e).setTarget((LivingEntity)target);
            }
            case "health" -> {check(e instanceof LivingEntity,"Not living");var l=(LivingEntity)e;l.setHealth((float)value(a,0,l.getMaxHealth()));}
            case "age" -> {check(e instanceof AgeableMob,"Need ageable mob");((AgeableMob)e).setAge((int)value(a,-1000000,1000000));}
            case "name" -> e.setCustomName(Component.literal(str(a,"name","")));
            case "name_visible" -> e.setCustomNameVisible(toggle(a));
            case "fire" -> e.setRemainingFireTicks((int)value(a,0,72000));
            case "gravity" -> e.setNoGravity(!toggle(a));
            case "silent" -> e.setSilent(toggle(a));
            case "glow" -> e.setGlowingTag(toggle(a));
            case "invisible" -> e.setInvisible(toggle(a));
            case "invulnerable" -> e.setInvulnerable(toggle(a));
            case "dismount" -> e.stopRiding();
            case "mount" -> {
                var vehicle=level.getEntity(a.get("target").getAsInt());
                check(vehicle!=null&&e!=vehicle&&e.startRiding(vehicle,true,true),"Mount rejected");
            }
            case "velocity","push" -> {
                Vec3 v=CameraTools.point(a,"vector");
                if(op.equals("push"))v=v.add(e.getDeltaMovement());
                check(v.lengthSqr()<=100,"Max velocity 10");e.setDeltaMovement(v);e.hurtMarked=true;
            }
            case "air" -> e.setAirSupply((int)value(a,0,e.getMaxAirSupply()));
            case "xp" -> p.giveExperiencePoints((int)value(a,-1000000,1000000));
            case "levels" -> p.giveExperienceLevels((int)value(a,-10000,10000));
            case "hunger" -> p.getFoodData().setFoodLevel((int)value(a,0,20));
            case "saturation" -> p.getFoodData().setSaturation((float)value(a,0,20));
            case "flight","fly_speed","walk_speed" -> {
                var ab=p.getAbilities();
                if(op.equals("flight")) {check(ab.mayfly,"Current mode disallows flight");ab.flying=toggle(a);}
                else if(op.equals("fly_speed"))ab.setFlyingSpeed((float)value(a,0.001,1));
                else ab.setWalkingSpeed((float)value(a,0.001,1));
                p.onUpdateAbilities();
            }
            default -> throw new IllegalArgumentException("Unknown operation or missing pos");
        }
        result.put("id",e.getId());result.put("uuid",e.getUUID().toString());
        result.put("name",e.getName().getString());result.put("pos",View.vec(e.position()));
        result.put("velocity",View.vec(e.getDeltaMovement()));result.put("gravity",!e.isNoGravity());
        result.put("glow",e.hasGlowingTag());result.put("invisible",e.isInvisible());result.put("silent",e.isSilent());
        result.put("invulnerable",e.isInvulnerable());result.put("fire",e.getRemainingFireTicks());
        result.put("passengers",e.getPassengers().stream().map(Entity::getId).toList());
        if(e instanceof LivingEntity living)result.put("hp",living.getHealth());
        if(op.equals("entity")&&e instanceof LivingEntity living)Vanilla.living(p,living,result);
        if(e instanceof Mob m){result.put("frozen",m.isNoAi());if(m.getTarget()!=null)result.put("target",m.getTarget().getId());}
        return result;
    }
}
