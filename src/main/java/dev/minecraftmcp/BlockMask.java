package dev.minecraftmcp;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.state.BlockState;
import static dev.minecraftmcp.MinecraftMcp.*;

final class BlockMask {
    private static final Direction[] SIDES=Direction.values();
    private final Formula formula;
    private final Formula.Expr where;
    final int min,max;
    final boolean air,exposed;
    final Predicate<BlockState> only,except,adjacent;
    private static Predicate<BlockState> filter(JsonObject a,String key){
        if(!a.has(key))return null;
        List<Predicate<BlockState>> tests=new ArrayList<>();
        for(var item:a.getAsJsonArray(key)){
            String s=item.getAsString();
            if(s.startsWith("#")){
                var tag=TagKey.create(Registries.BLOCK,Identifier.parse(s.substring(1)));
                tests.add(b->b.is(tag));
            }else{
                var block=BuiltInRegistries.BLOCK.getOptional(Identifier.parse(s)).orElseThrow(()->new IllegalArgumentException("Unknown block "+s));
                tests.add(b->b.is(block));
            }
        }
        check(!tests.isEmpty()&&tests.size()<=64,"Mask expects 1..64 IDs/tags");
        return b->{for(var test:tests)if(test.test(b))return true;return false;};
    }
    BlockMask(JsonObject a){
        check(!a.has("seed")||a.has("where"),"Mask seed requires where");
        formula=a.has("where")?new Formula(num(a,"seed",0,Integer.MIN_VALUE,Integer.MAX_VALUE),null):null;
        where=formula==null?null:formula.compile(a.get("where").getAsString());
        min=num(a,"minY",-2048,-2048,2047);max=num(a,"maxY",2047,min,2047);
        air=flag(a,"airOnly");exposed=flag(a,"exposed");
        only=filter(a,"only");except=filter(a,"except");adjacent=filter(a,"near");
    }
    boolean accepts(ServerLevel level,BlockPos p,BlockState b){
        if(p.getY()<min||p.getY()>max||air&&!b.isAir()||only!=null&&!only.test(b)||except!=null&&except.test(b))return false;
        if(where!=null){
            formula.x=formula.wx=p.getX();
            formula.y=formula.wy=p.getY();
            formula.z=formula.wz=p.getZ();
            if(where.eval()==0)return false;
        }
        if(!exposed&&adjacent==null)return true;
        boolean open=!exposed,near=adjacent==null;
        for(var side:SIDES){
            var q=p.relative(side);
            if(!level.hasChunkAt(q))continue;
            var state=level.getBlockState(q);
            open|=state.isAir();
            if(!near)near=adjacent.test(state);
            if(open&&near)return true;
        }
        return false;
    }
}
