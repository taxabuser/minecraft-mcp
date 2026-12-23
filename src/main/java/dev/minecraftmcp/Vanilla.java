package dev.minecraftmcp;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.core.component.DataComponents;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Vanilla {
    private static <T extends Comparable<T>> BlockState property(BlockState state,Property<T> p,String value){
        return state.setValue(p,p.getValue(value).orElseThrow(()->new IllegalArgumentException("Invalid "+p.getName()+"="+value)));
    }
    static Map<String,List<String>> properties(BlockState state){
        var props=new TreeMap<String,List<String>>();
        for(var prop:state.getProperties())props.put(prop.getName(),prop.getAllValues().map(v->v.valueName()).limit(64).toList());
        return props;
    }
    static Object inspect(ServerPlayer player,BlockPos pos,JsonObject a){
        var level=player.level();
        var out=new LinkedHashMap<String,Object>();
        var state=level.getBlockState(pos);
        String before=BlockStateParser.serialize(state);
        if("configure".equals(str(a,"op",""))){
            var props=a.getAsJsonObject("properties");
            check(props!=null&&!props.isEmpty(),"Supply properties, e.g. {delay:4}");
            check(!a.has("expected")||before.equals(str(a,"expected","")),"Block changed");
            var target=state;
            for(var kv:props.entrySet()){
                var prop=state.getBlock().getStateDefinition().getProperty(kv.getKey());
                check(prop!=null,"Unknown property "+kv.getKey());
                target=property(target,prop,kv.getValue().getAsString());
            }
            check(target.canSurvive(level,pos),"Invalid support for state");
            out.put("before",before);out.put("requested",BlockStateParser.serialize(target));
            if(!flag(a,"preview")&&state!=target){
                check(level.setBlockAndUpdate(pos,target),"State update rejected");
                state=level.getBlockState(pos);
            }
        }
        out.put("block",BlockStateParser.serialize(state));
        out.put("properties",properties(state));
        out.put("tags",state.typeHolder().tags().limit(32).map(t->t.location().toString()).toList());
        out.put("biome",level.getBiome(pos).getRegisteredName());
        out.put("light",List.of(level.getBrightness(LightLayer.SKY,pos),level.getBrightness(LightLayer.BLOCK,pos)));
        out.put("sky",level.canSeeSky(pos));out.put("rain",level.isRainingAt(pos));
        out.put("hardness",state.getDestroySpeed(level,pos));out.put("tool",player.hasCorrectToolForDrops(state));
        float progress=state.getDestroyProgress(player,level,pos);
        out.put("progressPerTick",state.isAir()?0f:Float.isFinite(progress)?Math.clamp(progress,0f,1f):1f);
        out.put("replaceable",state.canBeReplaced());out.put("supported",state.canSurvive(level,pos));
        var f=state.getFluidState();
        if(!f.isEmpty())out.put("fluid",List.of(BuiltInRegistries.FLUID.getKey(f.getType()).toString(),f.getAmount(),f.isSource()));
        var near=new LinkedHashMap<String,Object>();
        for(var dir:Direction.values()){
            var q=pos.relative(dir);
            if(!level.hasChunkAt(q))continue;
            var neighbor=level.getBlockState(q);
            near.put(dir.getName(),List.of(BlockStateParser.serialize(neighbor),level.getSignal(q,dir),
                level.getDirectSignal(q,dir),neighbor.getAnalogOutputSignal(level,q,dir)));
        }
        out.put("neighbors",near);
        if(state.getBlock() instanceof CropBlock crop)out.put("crop",List.of(crop.getAge(state),crop.getMaxAge(),crop.isMaxAge(state)));
        if(state.getBlock() instanceof BonemealableBlock plant)out.put("bonemeal",plant.isValidBonemealTarget(level,pos,state));
        var be=level.getBlockEntity(pos);
        if(be instanceof BeehiveBlockEntity hive)out.put("bees",hive.getOccupantCount());
        if(be instanceof CrafterBlockEntity crafter)out.put("disabled",java.util.stream.IntStream.range(0,9).filter(crafter::isSlotDisabled).toArray());
        if(be instanceof net.minecraft.world.Container c)out.put("slots",c.getContainerSize());
        if(be instanceof AbstractFurnaceBlockEntity||be instanceof BrewingStandBlockEntity||be instanceof HopperBlockEntity
                ||be instanceof BeaconBlockEntity||be instanceof CampfireBlockEntity||be instanceof LecternBlockEntity){
            var n=be.saveWithFullMetadata(level.registryAccess());
            var timing=new TreeMap<String,String>();
            for(var k:n.keySet()){
                String key=k.toLowerCase(Locale.ROOT);
                if(key.contains("time")||key.contains("fuel")||key.contains("level")||key.contains("page")||key.contains("cooldown")){
                    String text=n.get(k).toString();timing.put(k,text.substring(0,Math.min(text.length(),240)));
                }
            }
            out.put("device",timing);
        }
        return out;
    }
    static void living(ServerPlayer player,LivingEntity entity,Map<String,Object> out){
        var equipment=new LinkedHashMap<String,Object>();
        for(var slot:EquipmentSlot.values()){
            var item=entity.getItemBySlot(slot);
            if(!item.isEmpty())equipment.put(slot.getName(),View.stack(item));
        }
        out.put("gear",equipment);out.put("maxHp",entity.getMaxHealth());out.put("armor",entity.getArmorValue());
        out.put("air",entity.getAirSupply());out.put("absorption",entity.getAbsorptionAmount());
        out.put("effects",entity.getActiveEffects().stream().map(f->List.of(f.getEffect().getRegisteredName(),f.getAmplifier(),f.getDuration())).toList());
        if(entity instanceof AgeableMob a)out.put("age",a.getAge());
        if(entity instanceof Animal a){
            out.put("canBreed",a.canFallInLove()&&a.getAge()==0);
            out.put("loveTicks",a.getInLoveTime());out.put("acceptsHeldFood",a.isFood(player.getMainHandItem()));
        }
        if(entity instanceof TamableAnimal a){out.put("tame",a.isTame());out.put("sitting",a.isOrderedToSit());}
        if(entity==player){
            out.put("saturation",player.getFoodData().getSaturationLevel());
            out.put("xp",List.of(player.experienceLevel,player.experienceProgress,player.totalExperience));
            out.put("attackReady",player.getAttackStrengthScale(0));
        }
    }
    static Object player(ServerPlayer p,String op,JsonObject a){
        int offset=num(a,"offset",0,0,1000000),limit=num(a,"limit",32,1,128);
        String filter=str(a,"filter","");
        if(op.equals("advancements")){
            var all=p.level().getServer().getAdvancements().getAllAdvancements();
            var out=new ArrayList<Object>();
            for(var adv:all){
                if(!adv.id().toString().contains(filter)||offset-->0)continue;
                var progress=p.getAdvancements().getOrStartProgress(adv);
                var remaining=new ArrayList<String>();
                for(var criterion:progress.getRemainingCriteria())if(remaining.size()<8)remaining.add(criterion);
                out.add(List.of(adv.id().toString(),progress.getPercent(),remaining));
                if(out.size()>=limit)break;
            }
            return out;
        }
        if(op.equals("stats")){
            var id=Identifier.parse(str(a,"name",""));
            int value=switch(str(a,"kind","custom")){
                case "mined"->p.getStats().getValue(Stats.BLOCK_MINED,BuiltInRegistries.BLOCK.getOptional(id).orElseThrow());
                case "used"->p.getStats().getValue(Stats.ITEM_USED,BuiltInRegistries.ITEM.getOptional(id).orElseThrow());
                case "crafted"->p.getStats().getValue(Stats.ITEM_CRAFTED,BuiltInRegistries.ITEM.getOptional(id).orElseThrow());
                case "killed"->p.getStats().getValue(Stats.ENTITY_KILLED,BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElseThrow());
                default->p.getStats().getValue(Stats.CUSTOM,BuiltInRegistries.CUSTOM_STAT.getOptional(id).orElseThrow());
            };
            return Map.of("value",value);
        }
        var book=p.getMainHandItem();
        var signed=book.get(DataComponents.WRITTEN_BOOK_CONTENT);
        var draft=book.get(DataComponents.WRITABLE_BOOK_CONTENT);
        check(signed!=null||draft!=null,"Hold a book with pages in the main hand");
        var pages=signed!=null?signed.getPages(false).stream().map(c->c.getString()).toList():draft.getPages(false).toList();
        return Map.of("pages",pages.size(),"signed",signed!=null,"text",pages.stream().skip(offset).limit(Math.min(8,limit)).toList());
    }
}
