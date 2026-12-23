package dev.minecraftmcp;

import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.StairsShape;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;

final class Orientation {
    static BlockState resolve(ServerLevel level,BlockPos p,BlockState s,Function<BlockPos,BlockState> get){
        var b=s.getBlock();
        if(b instanceof LadderBlock){
            var facing=s.getValue(HORIZONTAL_FACING);
            for(int i=0;i<4;i++,facing=facing.getClockWise()){
                var q=p.relative(facing.getOpposite());
                if(get.apply(q).isFaceSturdy(level,q,facing))return s.setValue(HORIZONTAL_FACING,facing);
            }
            throw new IllegalArgumentException("Ladder needs support at "+p);
        }
        if(b instanceof FenceBlock||b instanceof IronBarsBlock){
            for(var side:Direction.Plane.HORIZONTAL){
                var q=p.relative(side);
                var neighbor=get.apply(q);
                var back=side.getOpposite();
                boolean full=neighbor.isFaceSturdy(level,q,back);
                boolean link=b instanceof FenceBlock fence?fence.connectsTo(neighbor,full,back):
                    ((IronBarsBlock)b).attachsTo(neighbor,full);
                s=s.setValue(CrossCollisionBlock.PROPERTY_BY_DIRECTION.get(side),link);
            }
        }
        if(b instanceof StairBlock){
            var facing=s.getValue(HORIZONTAL_FACING);
            for(boolean outer:new boolean[]{true,false}){
                var next=get.apply(p.relative(outer?facing:facing.getOpposite()));
                if(!(next.getBlock() instanceof StairBlock)||next.getValue(HALF)!=s.getValue(HALF))continue;
                var bend=next.getValue(HORIZONTAL_FACING);
                if(facing.getAxis()==bend.getAxis())continue;
                var side=get.apply(p.relative(outer?bend.getOpposite():bend));
                if(side.getBlock() instanceof StairBlock&&side.getValue(HALF)==s.getValue(HALF)
                    &&side.getValue(HORIZONTAL_FACING)==facing)continue;
                boolean left=bend==facing.getCounterClockWise();
                return s.setValue(STAIRS_SHAPE,outer?(left?StairsShape.OUTER_LEFT:StairsShape.OUTER_RIGHT):
                    (left?StairsShape.INNER_LEFT:StairsShape.INNER_RIGHT));
            }
            return s.setValue(STAIRS_SHAPE,StairsShape.STRAIGHT);
        }
        return s;
    }
    static boolean dynamicMatch(BlockState current,BlockState expected){
        var b=current.getBlock();
        if(b!=expected.getBlock())return false;
        if(b instanceof StairBlock)return current.setValue(STAIRS_SHAPE,expected.getValue(STAIRS_SHAPE))==expected;
        if(b instanceof FenceBlock||b instanceof IronBarsBlock){
            for(var side:Direction.Plane.HORIZONTAL){
                var key=CrossCollisionBlock.PROPERTY_BY_DIRECTION.get(side);
                current=current.setValue(key,expected.getValue(key));
            }
            return current==expected;
        }
        return false;
    }
}
