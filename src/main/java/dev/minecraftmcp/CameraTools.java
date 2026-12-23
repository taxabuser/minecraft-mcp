package dev.minecraftmcp;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.*;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.phys.*;
import net.minecraft.world.level.ClipContext;
import net.minecraft.core.BlockPos;
import static dev.minecraftmcp.MinecraftMcp.*;

final class CameraTools {
    static Vec3 point(JsonObject a,String key) {
        var v=a.getAsJsonArray(key);
        check(v!=null&&v.size()==3,"Missing vector "+key);
        var p=new Vec3(v.get(0).getAsDouble(),v.get(1).getAsDouble(),v.get(2).getAsDouble());
        check(Double.isFinite(p.lengthSqr())&&Math.abs(p.x)<30000000&&Math.abs(p.z)<30000000&&Math.abs(p.y)<100000,"Invalid vector");
        return p;
    }
    record Viewpoint(Vec3 eye,float yaw,float pitch,int seen,int blocked,double score){
        Object describe(){
            return Map.of("op","free","pos",View.vec(eye),"yaw",yaw,"pitch",pitch);
        }
    }
    static boolean loaded(Minecraft mc,BlockPos at){
        return mc.level.getChunkSource().getChunkNow(at.getX()>>4,at.getZ()>>4)!=null;
    }
    static List<Viewpoint> choices(Minecraft mc,JsonObject a){
        Vec3 lo=point(a,"from"),hi=point(a,"to");
        var bounds=new AABB(lo,hi).expandTowards(1,1,1);
        var center=bounds.getCenter();
        double radius=.5*new Vec3(bounds.getXsize(),bounds.getYsize(),bounds.getZsize()).length();
        double aspect=(double)mc.getWindow().getWidth()/Math.max(1,mc.getWindow().getHeight());
        double vertical=Math.tan(Math.toRadians(mc.options.fov().get()*.5)),horizontal=vertical*aspect;
        double range=a.has("range")?num(a,"range",32,2,256):0;
        check(radius<=256,"Use smaller bounds");
        var choices=new ArrayList<Viewpoint>();
        for(int i=0;i<16;i++)for(int tilt:new int[]{10,30}){
            double angle=i*Math.PI/8,pitch=Math.toRadians(tilt);
            var outward=new Vec3(Math.sin(angle)*Math.cos(pitch),Math.sin(pitch),-Math.cos(angle)*Math.cos(pitch));
            var right=new Vec3(Math.cos(angle),0,Math.sin(angle));
            var up=right.cross(outward);
            double fit=4;
            for(int j=0;j<8;j++){
                var corner=new Vec3(((j&1)-.5)*bounds.getXsize(),((j>>1&1)-.5)*bounds.getYsize(),((j>>2&1)-.5)*bounds.getZsize());
                double side=Math.abs(corner.dot(right))/horizontal,top=Math.abs(corner.dot(up))/vertical;
                fit=Math.max(fit,corner.dot(outward)+1.12*Math.max(side,top));
            }
            double dist=range==0?fit:range;
            if(dist>256)continue;
            var eye=center.add(outward.scale(dist));
            var pos=BlockPos.containing(eye);
            if(!loaded(mc,pos)||!mc.level.getBlockState(pos).isAir()||!mc.level.getFluidState(pos).isEmpty())continue;
            if(bounds.contains(eye))continue;
            int seen=0,blocked=0;
            for(int j=-1;j<=1;j++)for(int k=-1;k<=1;k++){
                var target=center.add(j*.32*bounds.getXsize()*Math.cos(angle),k*.32*bounds.getYsize(),j*.32*bounds.getZsize()*Math.sin(angle));
                boolean loaded=true;
                int steps=Math.max(1,(int)Math.ceil(eye.distanceTo(target)));
                for(int step=0;step<=steps;step++)
                    if(!loaded(mc,BlockPos.containing(eye.lerp(target,(double)step/steps)))){loaded=false;break;}
                if(!loaded){blocked++;continue;}
                var hit=mc.level.clip(new ClipContext(eye,target,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,mc.player));
                if(hit.getType()==HitResult.Type.MISS)continue;
                if(bounds.inflate(.001).contains(hit.getLocation()))seen++;else blocked++;
            }
            if(blocked==9||seen==0)continue;
            double breadth=(bounds.getXsize()*Math.abs(Math.cos(angle))+bounds.getZsize()*Math.abs(Math.sin(angle)))/(2*radius);
            choices.add(new Viewpoint(eye,(float)Math.toDegrees(angle),tilt,seen,blocked,seen*.32-2*blocked+8*breadth-tilt*.06-12*Math.max(0,fit/dist-1)));
        }
        choices.sort(Comparator.comparingDouble(Viewpoint::score).reversed());
        check(!choices.isEmpty(),"No accessible viewpoints, check range and loaded chunks");
        return choices;
    }
    private static Object scout(Minecraft mc,JsonObject a){
        var choices=choices(mc,a);
        var out=new LinkedHashMap<String,Object>();
        out.put("views",choices.stream().limit(5).map(v->List.of(v.describe(),v.seen,v.blocked)).toList());
        if(a.has("index")){
            int index=num(a,"index",0,0,Math.min(4,choices.size()-1));
            var config=new Gson().toJsonTree(choices.get(index).describe()).getAsJsonObject();
            run(mc,config);out.put("selected",index);
        }
        return out;
    }
    static Object run(Minecraft mc,JsonObject a) {
        var camera=mc.gameRenderer.getMainCamera();
        String op=str(a,"op","info");
        if(op.equals("ray")||op.equals("distance")) {
            var from=a.has("from")?point(a,"from"):mc.player.getEyePosition();
            var to=point(a,"to");
            double d=from.distanceTo(to);
            if(op.equals("distance"))return Map.of("distance",d,"delta",View.vec(to.subtract(from)));
            check(d<=512,"Ray exceeds 512 blocks");
            for(int i=0;i<=Math.ceil(d);i++)check(loaded(mc,BlockPos.containing(from.lerp(to,i/Math.max(1,Math.ceil(d))))),"Unloaded ray");
            var hit=mc.level.clip(new ClipContext(from,to,ClipContext.Block.OUTLINE,
                flag(a,"fluids")?ClipContext.Fluid.ANY:ClipContext.Fluid.NONE,mc.player));
            return Map.of("clear",hit.getType()==HitResult.Type.MISS,"hit",View.vec(hit.getLocation()),
                "block",View.xyz(hit.getBlockPos()),"face",hit.getDirection().getName(),"distance",from.distanceTo(hit.getLocation()));
        }
        if(!op.equals("info"))check(mc.hasSingleplayerServer()&&!mc.getSingleplayerServer().isPublished(),"Private singleplayer camera only");
        switch(op) {
            case "scout" -> {return scout(mc,a);}
            case "reset" -> {mc.setCameraEntity(mc.player);mc.options.setCameraType(CameraType.FIRST_PERSON);mc.options.hideGui=false;}
            case "follow" -> {
                var entity=mc.level.getEntity(num(a,"entity",-1,0,Integer.MAX_VALUE));
                check(entity!=null,"Missing entity");
                mc.setCameraEntity(entity);
            }
            case "free","top" -> {
                var v=point(a,"pos");
                check(loaded(mc,BlockPos.containing(v)),"Camera outside loaded area");
                var eye=new RemotePlayer(mc.level,mc.player.getGameProfile());
                float yaw=a.has("yaw")?a.get("yaw").getAsFloat():0;
                float pitch=op.equals("top")?90:a.has("pitch")?a.get("pitch").getAsFloat():0;
                check(Float.isFinite(yaw)&&Math.abs(pitch)<=90,"Invalid rotation");
                eye.snapTo(v.x,v.y-eye.getEyeHeight(),v.z,yaw,pitch);
                eye.setYHeadRot(yaw);
                eye.yHeadRotO=yaw;
                eye.setYBodyRot(yaw);
                eye.yBodyRotO=yaw;
                eye.setOldPosAndRot();
                mc.options.setCameraType(CameraType.FIRST_PERSON);
                mc.setCameraEntity(eye);
            }
            case "hud" -> mc.options.hideGui=!flag(a,"visible");
            case "perspective" -> mc.options.setCameraType(CameraType.values()[num(a,"index",0,0,2)]);
            case "visible" -> {
                var out=new ArrayList<Object>();
                for(var e:mc.level.entitiesForRendering()) {
                    if(e==mc.getCameraEntity()||e.isInvisibleTo(mc.player)||!camera.getCullFrustum().isVisible(e.getBoundingBox()))continue;
                    var pt=e.getBoundingBox().getCenter();
                    var hit=mc.level.clip(new ClipContext(camera.position(),pt,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,mc.player));
                    if(hit.getType()==HitResult.Type.MISS)out.add(List.of(e.getId(),View.vec(pt),e.getName().getString()));
                    if(out.size()>=256)break;
                }
                return out;
            }
            case "info" -> {}
            default -> throw new IllegalArgumentException("Invalid camera operation");
        }
        return Map.of("framePosition",View.vec(camera.position()),"yaw",camera.yRot(),"pitch",camera.xRot(),
            "hud",!mc.options.hideGui,"perspective",mc.options.getCameraType().name(),"attached",mc.getCameraEntity()==mc.player);
    }
}
