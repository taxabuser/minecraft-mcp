package dev.minecraftmcp;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.*;
import net.minecraft.server.commands.*;
import net.minecraft.server.level.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Geography {
    static Object run(ServerPlayer player,String op,JsonObject a)throws Exception {
        var level=player.level();
        var server=level.getServer();
        var reg=level.registryAccess();
        var out=new LinkedHashMap<String,Object>();
        if(op.equals("dimensions")){
            var dimensions=new TreeMap<String,Object>();
            for(var world:server.getAllLevels()){
                var type=world.dimensionType();
                dimensions.put(world.dimension().identifier().toString(),List.of(world.getMinY(),world.getMaxY(),
                    type.coordinateScale(),type.hasSkyLight(),type.hasCeiling(),DimensionType.getTeleportationScale(level.dimensionType(),type)));
            }
            return Map.of("current",level.dimension().identifier().toString(),"worlds",dimensions,"portalCooldown",player.getPortalCooldown());
        }
        if(op.equals("generation")){
            var registry=switch(str(a,"kind","feature")){
                case "feature"->reg.lookupOrThrow(Registries.CONFIGURED_FEATURE);
                case "structure"->reg.lookupOrThrow(Registries.STRUCTURE);
                case "biome"->reg.lookupOrThrow(Registries.BIOME);
                default->throw new IllegalArgumentException("Expected feature, structure or biome");
            };
            String filter=str(a,"filter","");
            return registry.keySet().stream().map(Object::toString).filter(k->k.contains(filter)).sorted()
                .skip(num(a,"offset",0,0,1000000)).limit(num(a,"limit",32,1,128)).toList();
        }
        var p=pos(a.get("pos"));
        if(op.equals("project")||op.equals("travel")){
            var dimension=ResourceKey.create(Registries.DIMENSION,Identifier.parse(str(a,"dimension","")));
            var dest=server.getLevel(dimension);
            check(dest!=null,"Unknown dimension");
            double scale=DimensionType.getTeleportationScale(level.dimensionType(),dest.dimensionType());
            if(op.equals("project")){
                check(level.isInWorldBounds(p),"Source outside world");
                p=BlockPos.containing((p.getX()+.5)*scale,p.getY(),(p.getZ()+.5)*scale);
                out.put("scale",scale);
            }
            out.put("dimension",dimension.identifier().toString());
            out.put("pos",View.xyz(p));
            boolean valid=dest.isInWorldBounds(p)&&dest.isInWorldBounds(p.above())&&dest.getWorldBorder().isWithinBounds(p);
            out.put("inBounds",valid);
            boolean loaded=valid&&dest.hasChunkAt(p);
            out.put("loaded",loaded);
            if(loaded)out.put("blocks",List.of(p.below(),p,p.above()).stream().map(b->BlockStateParser.serialize(dest.getBlockState(b))).toList());
            if(op.equals("travel")&&!flag(a,"preview")){
                check(valid,"Destination outside world");
                check(player.teleportTo(dest,p.getX()+.5,p.getY(),p.getZ()+.5,Set.of(),player.getYRot(),player.getXRot(),true),"Travel rejected");
                out.put("moved",true);
            }
            return out;
        }
        Telemetry.loaded(level,p);
        if(op.equals("portal")||op.equals("ignite")){
            var frame=PortalShape.findEmptyPortalShape(level,p,Direction.Axis.X);
            out.put("emptyFrame",frame.isPresent());
            if(op.equals("ignite")){
                check(frame.isPresent(),"Need valid empty Nether frame");
                if(!flag(a,"preview"))frame.get().createPortalBlocks(level);
            }
            out.put("complete",PortalShape.findPortalShape(level,p,PortalShape::isComplete,Direction.Axis.X).isPresent());
            out.put("block",BlockStateParser.serialize(level.getBlockState(p)));
            return out;
        }
        var name=Identifier.parse(str(a,"name",""));
        out.put("name",name.toString());out.put("pos",View.xyz(p));
        boolean preview=flag(a,"preview");
        out.put("preview",preview);
        switch(op){
            case "biome_fill"->{
                var biome=reg.lookupOrThrow(Registries.BIOME).get(name).orElseThrow(()->new IllegalArgumentException("Unknown biome"));
                var q=pos(a.get("to"));Telemetry.loaded(level,q);
                int[] lo=new int[3],hi=new int[3];
                int[] x=View.xyz(p),y=View.xyz(q);
                long cells=1;
                for(int i=0;i<3;i++){
                    lo[i]=Math.min(x[i],y[i])&~3;hi[i]=Math.max(x[i],y[i])|3;
                    cells*=(hi[i]-lo[i]+1)/4;
                }
                check(cells<=65536,"Too many biome cells");
                out.put("bounds",List.of(lo,hi));out.put("cells",cells);
                if(!preview){
                    var result=FillBiomeCommand.fill(level,p,q,biome);
                    if(result.right().isPresent())throw result.right().get();
                    out.put("changed",result.left().orElseThrow());
                }
            }
            case "feature"->{
                var f=reg.lookupOrThrow(Registries.CONFIGURED_FEATURE).get(name).orElseThrow(()->new IllegalArgumentException("Unknown feature"));
                if(!preview)out.put("result",PlaceCommand.placeFeature(player.createCommandSourceStack(),f,p));
            }
            case "structure"->{
                var s=reg.lookupOrThrow(Registries.STRUCTURE).get(name).orElseThrow(()->new IllegalArgumentException("Unknown structure"));
                if(!preview)out.put("result",PlaceCommand.placeStructure(player.createCommandSourceStack(),s,p));
            }
            default->throw new IllegalArgumentException("Unknown geography operation");
        }
        return out;
    }
}
