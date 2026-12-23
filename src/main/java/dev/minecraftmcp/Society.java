package dev.minecraftmcp;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.*;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.phys.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Society {
    // PathNavigation.createPath changes the current target and resets stuck timers.
    private static Path probe(Mob mob,BlockPos goal){
        float range=(float)Math.clamp(mob.getAttributeValue(Attributes.FOLLOW_RANGE),16,128);
        int r=(int)range+8;
        var origin=mob.blockPosition();
        var region=new PathNavigationRegion(mob.level(),origin.offset(-r,-r,-r),origin.offset(r,r,r));
        var finder=new PathFinder(mob.getNavigation().getNodeEvaluator(),(int)(range*16));
        return finder.findPath(region,mob,Set.of(goal),range,0,1.0f);
    }
    static Object mob(ServerPlayer p,Entity e,String op,JsonObject a){
        check(e instanceof Mob,"Select a loaded mob by entity id");
        var mob=(Mob)e;
        var nav=mob.getNavigation();
        var out=new LinkedHashMap<String,Object>();
        var level=p.level();
        switch(op){
            case "navigate","face","home"->{
                var goal=pos(a.get("pos"));Telemetry.loaded(level,goal);
                check(mob.blockPosition().distSqr(goal)<=128*128,"Target beyond 128 blocks");
                if(op.equals("navigate")){
                    check(!mob.isNoAi(),"Mob AI disabled");
                    double speed=a.has("speed")?a.get("speed").getAsDouble():1;
                    check(speed>0&&speed<=3,"Speed must be >0 and <=3");
                    var path=flag(a,"preview")?probe(mob,goal):nav.createPath(goal,0);
                    out.put("pathFound",path!=null);
                    out.put("canReach",path!=null&&path.canReach());
                    if(path!=null)out.put("nodes",path.getNodeCount());
                    if(!flag(a,"preview"))out.put("accepted",path!=null&&nav.moveTo(path,speed));
                }else if(op.equals("face")){
                    mob.getLookControl().setLookAt(Vec3.atCenterOf(goal));
                }else mob.setHomeTo(goal,num(a,"radius",12,1,128));
            }
            case "halt"->nav.stop();
            case "clear_home"->mob.clearHome();
            case "aggressive"->{check(a.has("enabled"),"Provide enabled");mob.setAggressive(flag(a,"enabled"));}
            case "offers","restock"->{
                check(mob instanceof Merchant,"Need a merchant");
                var merchant=(Merchant)mob;
                if(op.equals("restock")){
                    check(mob instanceof Villager&&merchant.getTradingPlayer()==null,"Need villager with no open trade");
                    ((Villager)mob).restock();
                }
                var offers=merchant.getOffers();
                int start=num(a,"offset",0,0,offers.size()),end=Math.min(offers.size(),start+num(a,"limit",16,1,128));
                var rows=new ArrayList<Object>();
                for(int i=start;i<end;i++){
                    var t=offers.get(i);
                    rows.add(List.of(i,View.stack(t.getCostA()),View.stack(t.getCostB()),View.stack(t.getResult()),
                        t.getUses(),t.getMaxUses(),t.getDemand(),t.getSpecialPriceDiff(),t.getXp(),t.isOutOfStock()));
                }
                out.put("offers",rows);out.put("total",offers.size());
            }
            case "behavior"->{}
            default->throw new IllegalArgumentException("Invalid mob operation");
        }
        out.put("id",e.getId());out.put("pos",View.vec(e.position()));
        out.put("ai",!mob.isNoAi());out.put("aggressive",mob.isAggressive());
        out.put("moving",nav.isInProgress());out.put("stuck",nav.isStuck());
        if(nav.isInProgress()&&nav.getTargetPos()!=null)out.put("destination",View.xyz(nav.getTargetPos()));
        if(mob.getTarget()!=null)out.put("target",mob.getTarget().getId());
        if(mob.hasHome())out.put("home",List.of(View.xyz(mob.getHomePosition()),mob.getHomeRadius()));
        out.put("activities",mob.getBrain().getActiveActivities().stream().map(Object::toString).sorted().toList());
        if(mob instanceof Villager v){
            var data=v.getVillagerData();
            out.put("profession",data.profession().getRegisteredName());out.put("level",data.level());
            out.put("xp",v.getVillagerXp());out.put("reputation",v.getPlayerReputation(p));
            out.put("sleeping",v.isSleeping());out.put("canRestock",v.canRestock());
            for(var key:List.of(MemoryModuleType.HOME,MemoryModuleType.JOB_SITE,MemoryModuleType.MEETING_POINT))
                v.getBrain().getMemory(key).ifPresent(g->out.put(View.id(BuiltInRegistries.MEMORY_MODULE_TYPE.getKey(key))+"Poi",
                    List.of(g.dimension().identifier().toString(),View.xyz(g.pos()))));
        }
        return out;
    }
    static Object local(ServerPlayer p,String op,JsonObject a){
        var level=p.level();
        var at=a.has("pos")?pos(a.get("pos")):p.blockPosition();
        Telemetry.loaded(level,at);
        int radius=num(a,"radius",24,1,64),limit=num(a,"limit",16,1,128);
        var out=new LinkedHashMap<String,Object>();
        if(op.equals("village")||op.equals("portals")){
            boolean portal=op.equals("portals");
            String filter=str(a,"filter","");
            var records=level.getPoiManager().getInRange(h->(!portal||h.is(PoiTypes.NETHER_PORTAL))&&h.getRegisteredName().contains(filter),
                at,radius,PoiManager.Occupancy.ANY).filter(r->level.hasChunkAt(r.getPos()))
                .sorted(Comparator.comparingDouble(r->r.getPos().distSqr(at))).toList();
            out.put("count",records.size());
            out.put("sites",records.stream().limit(limit).map(r->List.of(View.xyz(r.getPos()),r.getPoiType().getRegisteredName(),
                r.isOccupied(),r.getFreeTickets())).toList());
            if(portal)return out;
            out.put("isVillage",level.isVillage(at));out.put("sectionsToVillage",level.sectionsToVillage(SectionPos.of(at)));
            var people=level.getEntitiesOfClass(Villager.class,new AABB(at).inflate(radius),v->v.blockPosition().distSqr(at)<=radius*radius);
            out.put("population",people.size());
            out.put("villagers",people.stream().limit(limit).map(v->List.of(v.getId(),View.xyz(v.blockPosition()),
                v.getVillagerData().profession().getRegisteredName(),v.getVillagerData().level(),v.isBaby())).toList());
        }
        Raid raid=level.getRaidAt(at);
        if(op.equals("raid_start")){
            int omen=num(a,"value",1,1,5);
            check(raid==null,"Raid already near this point");
            check(!level.getDifficulty().equals(net.minecraft.world.Difficulty.PEACEFUL),"Peaceful difficulty");
            raid=level.getRaids().createOrExtendRaid(p,at);
            check(raid!=null,"Raid cannot start here");
            raid.setRaidOmenLevel(omen);level.getRaids().setDirty();
        }else if(op.equals("raid_stop")){
            check(raid!=null,"No raid here");
            raid.stop();level.getRaids().setDirty();
        }
        if(raid==null){out.put("raid",false);return out;}
        out.put("raid",true);out.put("center",View.xyz(raid.getCenter()));
        out.put("active",raid.isActive());out.put("stopped",raid.isStopped());out.put("victory",raid.isVictory());out.put("loss",raid.isLoss());
        out.put("waves",raid.getGroupsSpawned());out.put("betweenWaves",raid.isBetweenWaves());
        out.put("omen",raid.getRaidOmenLevel());out.put("alive",raid.getTotalRaidersAlive());
        out.put("raiders",raid.getAllRaiders().stream().limit(limit).map(Entity::getId).toList());
        return out;
    }
}
