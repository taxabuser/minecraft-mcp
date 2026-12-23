package dev.minecraftmcp;

import java.util.*;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import static dev.minecraftmcp.MinecraftMcp.*;
import static java.lang.Math.*;

final class Vision {
    private final Survey s;
    private final int[] grid;
    private final int[] low,high={-1,-1,-1};
    private final String codes=".BTVWLRD!";
    private final int[][] votes;
    private final int[] totals;
    private int filled;
    Vision(Survey s){
        this.s=s;
        int resolution=num(s.call.args(),"resolution",12,4,32);
        low=new int[]{s.w,s.h,s.d};
        int scale=(max(max(s.w,s.h),s.d)+resolution-1)/resolution;
        grid=Arrays.stream(low).map(n->(n+scale-1)/scale).toArray();
        votes=new int[codes.length()][grid[0]*grid[1]*grid[2]];
        totals=new int[codes.length()];
    }
    void capture(String id,BlockState b,int x,int y,int z,boolean hazard){
        int category;
        if(hazard)category=8;
        else if(b.hasBlockEntity())category=7;
        else if(b.isSignalSource()||b.hasAnalogOutputSignal()||b.getBlock() instanceof PistonBaseBlock)category=6;
        else if(b.getLightEmission()>0)category=5;
        else if(!b.getFluidState().isEmpty())category=4;
        else if(b.is(BlockTags.LEAVES)||b.is(BlockTags.LOGS)||b.is(BlockTags.FLOWERS)||b.is(BlockTags.CROPS)
            ||id.contains("grass")&&!id.equals("grass_block")||id.endsWith("_sapling"))category=3;
        else if(b.is(BlockTags.DIRT)||b.is(BlockTags.SAND)||b.is(BlockTags.BASE_STONE_OVERWORLD)
            ||b.is(BlockTags.BASE_STONE_NETHER)||id.endsWith("_ore")||id.equals("gravel"))category=2;
        else category=1;
        totals[category]++;
        int bin=x*grid[0]/s.w+grid[0]*(y*grid[1]/s.h+grid[1]*(z*grid[2]/s.d));
        votes[category][bin]++;
        filled++;
        low[0]=min(low[0],x);low[1]=min(low[1],y);low[2]=min(low[2],z);
        high[0]=max(high[0],x);high[1]=max(high[1],y);high[2]=max(high[2],z);
    }
    private Object map(){
        var layers=new ArrayList<String>();
        for(int y=0;y<grid[1];y++){
            var layer=new StringBuilder();
            for(int z=0;z<grid[2];z++){
                if(z!=0)layer.append('/');
                for(int x=0;x<grid[0];x++){
                    int i=x+grid[0]*(y+grid[1]*z),winner=0;
                    for(int t=1;t<codes.length();t++)if(votes[t][i]>votes[winner][i])winner=t;
                    layer.append(codes.charAt(winner));
                }
            }
            layers.add(layer.toString());
        }
        totals[0]=s.air;
        return Map.of("grid",grid,"layers",layers,"legend",".air Bother Tterrain Vvegetation Wfluid Llight Rsignal Ddevice !risk","counts",totals);
    }
    Object analyze(){
        if(filled==0)return Map.of("semantic",map(),"filled",0);
        int[] lo=View.xyz(s.min),hi=lo.clone(),size=new int[3];
        for(int j=0;j<3;j++){
            lo[j]+=low[j];hi[j]+=high[j];
            size[j]=high[j]-low[j]+1;
        }
        return Map.of("semantic",map(),"filled",filled,"bounds",List.of(lo,hi),"size",size);
    }
}
