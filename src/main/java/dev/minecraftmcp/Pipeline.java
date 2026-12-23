package dev.minecraftmcp;

import java.util.*;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Pipeline {
    final List<Integer> counts=new ArrayList<>();
    final List<Integer> sites=new ArrayList<>();
    private final Ground ground;
    private final Formula math;

    Pipeline(Call call,Ground ground,Random random,Formula math){
        this.ground=ground;
        this.math=math;
        var stages=call.args().getAsJsonArray("pipeline");
        check(ground!=null&&stages!=null&&stages.size()<=10,"Missing height field or too many stages");
        for(int i=0;i<ground.y.length;i++)sites.add(i);
        counts.add(sites.size());
        for(var element:stages){
            check(!call.expired(),"Pipeline cancelled");
            var stage=element.getAsJsonObject();
            switch(str(stage,"op","")){
                case "filter"->{
                    var test=math.compile(str(stage,"where",""));
                    sites.removeIf(i->{
                        if((i&255)==0)check(!call.expired(),"Pipeline cancelled");
                        bind(i);
                        return test.eval()==0;
                    });
                }
                case "scatter"->{
                    int distance=num(stage,"distance",1,1,512);
                    int count=num(stage,"count",256,1,4096);
                    Collections.shuffle(sites,random);
                    int side=ground.side;
                    var blocked=new BitSet(ground.y.length);
                    int n=0;
                    for(int i=0;i<sites.size()&&n<count;i++){
                        if((i&255)==0)check(!call.expired(),"Pipeline cancelled");
                        int site=sites.get(i);
                        if(blocked.get(site))continue;
                        sites.set(n++,site);
                        int x=site%side,z=site/side;
                        for(int row=Math.max(0,z-distance+1);row<=Math.min(side-1,z+distance-1);row++){
                            int half=(int)Math.sqrt(distance*distance-(row-z)*(row-z)-1);
                            blocked.set(row*side+Math.max(0,x-half),row*side+Math.min(side,x+half+1));
                        }
                    }
                    sites.subList(n,sites.size()).clear();
                }
                case "take"->{
                    int n=num(stage,"count",-1,1,4096);
                    if(n<sites.size())sites.subList(n,sites.size()).clear();
                }
                default->throw new IllegalArgumentException("Invalid pipeline stage");
            }
            counts.add(sites.size());
        }
        check(sites.size()<=4096,"Use scatter or take to select <=4096 sites");
    }

    void bind(int i){
        int w=ground.side,x=i%w,z=i/w,h=ground.y[i];
        int dx=Math.max(Math.abs(h-ground.y[x>0?i-1:i]),Math.abs(h-ground.y[x<w-1?i+1:i]));
        int dz=Math.max(Math.abs(h-ground.y[z>0?i-w:i]),Math.abs(h-ground.y[z<w-1?i+w:i]));
        math.u=(double)x/(w-1);math.v=(double)z/(w-1);
        math.x=math.wx=ground.left+x;
        math.y=math.wy=h;
        math.z=math.wz=ground.front+z;
        math.env.put("slope",(double)Math.max(dx,dz));
        math.env.put("sx",math.x);math.env.put("sy",math.y);math.env.put("sz",math.z);
    }
}
