package dev.minecraftmcp;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Ground {
    final int left,front,side;
    final int[] y;
    final Heightmap.Types type;
    int cursor;
    Ground(JsonObject args){
        var origin=args.has("origin")?pos(args.get("origin")):BlockPos.ZERO;
        var cfg=args.getAsJsonObject("terrain");
        check(Math.abs((long)origin.getX())<30000000&&Math.abs((long)origin.getZ())<30000000,"Invalid terrain center");
        int radius=num(cfg,"radius",32,1,127);
        left=origin.getX()-radius;front=origin.getZ()-radius;side=radius*2+1;
        y=new int[side*side];
        type=switch(str(cfg,"mode","ground")){
            case "ground"->Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
            case "surface"->Heightmap.Types.WORLD_SURFACE;
            case "floor"->Heightmap.Types.OCEAN_FLOOR;
            default->throw new IllegalArgumentException("Invalid terrain mode");
        };
    }
    boolean capture(ServerLevel level,long end){
        while(cursor<y.length){
            int x=left+cursor%side,z=front+cursor/side;
            check(level.hasChunk(x>>4,z>>4),"Load terrain window before using terrain");
            y[cursor++]=level.getHeight(type,x,z);
            if((cursor&31)==0&&System.nanoTime()>=end)return false;
        }
        return true;
    }
    int at(double x,double z){
        long i=Math.round(x)-left,j=Math.round(z)-front;
        check(i>=0&&i<side&&j>=0&&j<side,"Point outside terrain snapshot");
        return y[(int)(i+side*j)];
    }
}
