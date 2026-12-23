package dev.minecraftmcp;

import com.google.gson.*;
import it.unimi.dsi.fastutil.longs.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;
import static java.lang.Math.*;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Scene {
    record Paint(String name,int turns,boolean flipped,Direction along,Direction horizontal,boolean downhill) {
        BlockState orient(BlockState state){
            if(flipped)state=state.mirror(Mirror.FRONT_BACK);
            state=state.rotate(Rotation.values()[turns]);
            if(along!=null){
                if(state.hasProperty(AXIS))state=state.setValue(AXIS,along.getAxis());
                if(state.hasProperty(FACING))state=state.setValue(FACING,along);
            }
            if(horizontal!=null){
                if(state.hasProperty(HORIZONTAL_AXIS))state=state.setValue(HORIZONTAL_AXIS,horizontal.getAxis());
                if(state.hasProperty(HORIZONTAL_FACING))state=state.setValue(HORIZONTAL_FACING,
                    downhill&&state.getBlock() instanceof StairBlock?horizontal.getOpposite():horizontal);
            }
            return state;
        }
    }
    private Long2IntLinkedOpenHashMap cells=new Long2IntLinkedOpenHashMap();
    private short[] materials;
    private final boolean loadChunks;
    int styleAt(int index){return materials==null?cells.get(order[index]):materials[index];}
    int styleFor(long pos){return cells.get(pos);}
    void releaseIndex(){cells=null;}
    final List<Paint> paints=new ArrayList<>();
    final Map<Paint,Integer> keys=new HashMap<>();
    final Set<Long> chunks=new LinkedHashSet<>();
    final int[] lo={Integer.MAX_VALUE,2048,Integer.MAX_VALUE},hi={Integer.MIN_VALUE,-2049,Integer.MIN_VALUE};
    long[] order;
    int overlaps;
    private final JsonObject defs;
    private final JsonArray palette;
    private final Random rng;
    private final Call call;
    private Frame frame;
    private long work;
    private int nodes;
    private final boolean orient;
    private final int originY;
    int scattered,requested,collisions;
    List<Integer> stages;
    private boolean drape;
    private int anchorDepth=-1;

    private Scene(Call call,Ground terrain) {
        this.call=call;
        var a=call.args();
        defs=a.has("defs")?a.getAsJsonObject("defs"):new JsonObject();
        palette=a.has("palette")?a.getAsJsonArray("palette"):new JsonArray();
        rng=new Random(num(a,"seed",0,Integer.MIN_VALUE,Integer.MAX_VALUE));
        var origin=vector(a,"origin",BlockPos.ZERO,30000000);
        math=new Formula(num(a,"seed",0,Integer.MIN_VALUE,Integer.MAX_VALUE),rng);
        math.terrain=terrain;
        originY=origin.getY();
        orient=flag(a,"autoOrient");
        loadChunks=flag(a,"loadChunks");
        cells.defaultReturnValue(-1);
        var root=new Frame(new double[]{1,0,0,origin.getX(),0,1,0,origin.getY(),0,0,1,origin.getZ()},0,false);
        if(a.has("pipeline")){
            var pipeline=new Pipeline(call,terrain,rng,math);
            stages=pipeline.counts;
            int index=0;
            for(int site:pipeline.sites){
                math.clear();
                pipeline.bind(site);
                math.env.put("site",(double)index++);
                math.env.put("sites",(double)pipeline.sites.size());
                var anchor=root.child(new double[]{math.x-origin.getX(),math.y-originY,math.z-origin.getZ()},ZERO,0,false);
                anchorDepth=0;
                for(var item:a.getAsJsonArray("scene"))draw(item.getAsJsonObject(),anchor,1);
            }
        }else{
            for(var item:a.getAsJsonArray("scene"))draw(item.getAsJsonObject(),root,0);
            check(!cells.isEmpty(),"Empty scene");
        }
        order=cells.keySet().toLongArray();
        LongArrays.quickSort(order,(u,v)->Integer.compare(BlockPos.getY(u),BlockPos.getY(v)));
        if(!orient){
            materials=new short[order.length];
            for(int i=0;i<order.length;i++)materials[i]=(short)cells.get(order[i]);
            releaseIndex();
        }
    }
    static Scene compile(Call call,Ground terrain){return new Scene(call,terrain);}
    private static BlockPos vector(JsonObject a,String key,BlockPos fallback,int max){
        if(!a.has(key)){check(fallback!=null,"Missing "+key);return fallback;}
        var p=pos(a.get(key));
        check(abs((long)p.getX())<=max&&abs((long)p.getY())<=max&&abs((long)p.getZ())<=max,"Vector outside limit: "+key);
        return p;
    }
    private int paint(JsonObject a,String key,String fallback){
        String name=fallback;
        if(a.has(key)){
            var val=a.getAsJsonPrimitive(key);
            if(val.isNumber())name=palette.get(num(a,key,-1,0,palette.size()-1)).getAsString();
            else name=val.getAsString();
        }
        check(name!=null&&!name.isBlank()&&name.length()<=2048,"Expected "+key);
        var style=new Paint(name,frame.turns,frame.flipped,null,null,false);
        return styleIndex(style);
    }
    private int styleIndex(Paint style){
        return keys.computeIfAbsent(style,p->{check(paints.size()<4096,"Too many materials");paints.add(p);return paints.size()-1;});
    }
    private JsonElement selector;
    private int[] colors;
    private int select(int fallback){
        if(selector==null)return fallback;
        long index=round(math.number(selector));
        check(index>=0&&index<colors.length,"Formula index outside palette");
        int i=(int)index;
        if(colors[i]==0)colors[i]=1+paint(new JsonObject(),"block",palette.get(i).getAsString());
        return colors[i]-1;
    }
    private void budget(){
        if((++work&4095)==0)check(work<=12000000&&!call.expired()&&!Thread.currentThread().isInterrupted(),"Scene cancelled or work budget exceeded");
    }
    private void put(double i,double j,double k,int color){
        budget();
        int x=(int)round(frame.map(0,i,j,k,true)),y=(int)round(frame.map(1,i,j,k,true)),z=(int)round(frame.map(2,i,j,k,true));
        if(drape)y+=math.ground(x,z)-originY;
        voxel(x,y,z,color);
    }
    private void voxel(int x,int y,int z,int color){
        check(abs((long)x)<30000000&&abs((long)z)<30000000&&y>=-2048&&y<=2047,"Invalid scene coordinates");
        long index=BlockPos.asLong(x,y,z);
        int previous=cells.put(index,color);
        if(previous>=0){
            overlaps++;
            if(!paints.get(previous).name.equals(paints.get(color).name))collisions++;
        }
        check(cells.size()<=1048576,"Scene exceeds 1048576 distinct blocks");
        lo[0]=min(lo[0],x);lo[1]=min(lo[1],y);lo[2]=min(lo[2],z);
        hi[0]=max(hi[0],x);hi[1]=max(hi[1],y);hi[2]=max(hi[2],z);
        if(loadChunks){
            chunks.add(BlockPos.asLong(x>>4,0,z>>4));
            check(chunks.size()<=256,"Automatic loading limited to 256 chunks");
        }
    }
    private record Frame(double[] a,int turns,boolean flipped){
        double map(int row,double x,double y,double z,boolean point){
            int k=row*4;
            return a[k]*x+a[k+1]*y+a[k+2]*z+(point?a[k+3]:0);
        }
        Frame child(double[] at,double[] angles,int turn,boolean flip){
            double ax=toRadians(angles[0]),ay=toRadians(angles[1]+turn*90.),az=toRadians(angles[2]);
            double[] m=new double[12];
            for(int axis=0;axis<3;axis++){
                double x=axis==0?(flip?-1:1):0,y=axis==1?1:0,z=axis==2?1:0;
                double b=y*cos(ax)-z*sin(ax),c=y*sin(ax)+z*cos(ax);
                double l=x*cos(ay)-c*sin(ay),n=x*sin(ay)+c*cos(ay);
                for(int row=0;row<3;row++){
                    m[row*4+axis]=map(row,l*cos(az)-b*sin(az),l*sin(az)+b*cos(az),n,false);
                    m[row*4+3]=map(row,at[0],at[1],at[2],true);
                }
            }
            return new Frame(m,floorMod(turns+(flipped?-turn:turn),4),flipped^flip);
        }
    }
    private final Formula math;
    private static final double[] ZERO={0,0,0};
    private double[] vec(JsonElement el){
        if(el==null)return ZERO;
        var a=el.getAsJsonArray();
        check(a.size()==3,"Use [x,y,z]");
        double[] p={math.number(a.get(0)),math.number(a.get(1)),math.number(a.get(2))};
        for(double d:p)check(abs(d)<=1000000,"Vector too large");
        return p;
    }
    private int integer(JsonObject a,String key,int fallback,int low,int high){
        long v=a.has(key)?round(math.number(a.get(key))):fallback;
        check(v>=low&&v<=high,key+" out of range");return (int)v;
    }
    private void draw(JsonObject a,Frame parent,int depth){
        check(depth<=24,"Scene recursion exceeds 24 levels. Add a terminating when condition.");
        var inherited=math.env;
        math.clear();
        int count=integer(a,"repeat",1,0,4096);
        List<int[]> sites=null;
        if(a.has("scatter")){
            requested+=count;
            sites=poisson(vec(a.get("scatter")),count);
            scattered+=sites.size();count=sites.size();
        }
        for(int i=0;i<count;i++){
            check(++nodes<=32768&&!call.expired(),"Scene cancelled or >32768 instances");
            math.clear();
            math.env=new HashMap<>(inherited);
            math.env.put("i",(double)i);math.env.put("n",(double)count);math.env.put("depth",(double)depth);
            if(a.has("let")){
                var vars=a.getAsJsonObject("let");
                check(vars.size()<=64,"Use at most 64 variables");
                for(var entry:vars.entrySet()){
                    var k=entry.getKey();
                    check(k.matches("[A-Za-z_][A-Za-z_0-9]{0,31}")&&!Set.of("x","y","z","u","v","t","i","n","pi","tau","depth","seed","wx","wy","wz").contains(k),"Invalid variable "+k);
                    math.env.put(k,math.number(entry.getValue()));
                }
            }
            if(a.has("when")&&math.number(a.get("when"))==0)continue;
            double[] at=vec(a.get("at")).clone(),step=vec(a.get("step"));
            if(sites!=null){at[0]+=sites.get(i)[0];at[2]+=sites.get(i)[1];}
            for(int j=0;j<3;j++){
                at[j]+=i*step[j];check(abs(at[j])<=30000000,"Offset too large");
            }
            int rotation=integer(a,"rotate",0,-360,360),spin=integer(a,"spin",0,-360,360);
            check(rotation%90==0&&spin%90==0,"Use angles for continuous rotation");
            frame=parent.child(at,vec(a.get("angles")),(rotation+spin*i)/90,flag(a,"mirror"));
            boolean snap=flag(a,"snap");
            if(snap){
                check(anchorDepth<0,"Nested surface offsets are ambiguous");
                anchorDepth=depth;
                frame.a[7]+=math.ground(frame.a[3],frame.a[11])-originY;
            }
            if(a.has("use")){
                var key=str(a,"use","");
                check(defs.has(key),"Missing definition "+key);
                draw(defs.getAsJsonObject(key),frame,depth+1);
            }else if(a.has("group")){
                var local=frame;
                for(var el:a.getAsJsonArray("group"))draw(el.getAsJsonObject(),local,depth+1);
            }else primitive(a);
            if(snap)anchorDepth=-1;
        }
        math.env=inherited;
    }
    private void sample(double x,double y,double z){
        math.x=x;math.y=y;math.z=z;
        math.wx=frame.map(0,x,y,z,true);
        math.wy=frame.map(1,x,y,z,true);
        math.wz=frame.map(2,x,y,z,true);
    }
    private void primitive(JsonObject a){
        drape=flag(a,"drape");
        check(!drape||anchorDepth<0,"Use snap or drape once per branch");
        sample(0,0,0);
        String type=str(a,"kind","");
        String name=a.get("block").getAsString();
        selector=name.startsWith("=")?new JsonPrimitive(name.substring(1)):null;
        colors=selector==null?null:new int[palette.size()];
        int c=selector==null?paint(a,"block",null):-1;
        int d=a.has("trim")?paint(a,"trim",null):c;
        double[] size=a.has("size")?vec(a.get("size")):new double[]{1,1,1};
        int w=(int)round(size[0]),h=(int)round(size[1]),l=(int)round(size[2]);
        check(w>0&&h>0&&l>0&&max(max(w,h),l)<=4096,"Use positive dimensions up to 4096");
        int t=integer(a,"thickness",1,1,128);
        switch(type){
            case "lsystem"->turtle(a,c);
            case "block"->put(0,0,0,select(c));
            case "box","frame","hollow","walls","ellipsoid","dome","shell","cone","pyramid","cylinder","tube","field","heightfield" -> {
                check((long)w*h*l<=8000000,"Shape bounds exceed 8M");
                boolean circular=Set.of("ellipsoid","dome","shell","cylinder","tube","cone").contains(type);
                for(int x=0;x<w;x++)for(int z=0;z<l;z++){
                    budget();
                    double a1=(2*x+1.-w)/w,b1=(2*z+1.-l)/l,rad=hypot(a1,b1);
                    sample(x,0,z);math.t=0;
                    math.u=(double)x/max(1,w-1);math.v=(double)z/max(1,l-1);
                    int top=h;
                    if(type.equals("heightfield"))top=(int)clamp(round(math.number(a.get("height"))),0L,(long)h);
                    int base=type.equals("heightfield")&&!flag(a,"solid")?max(0,top-t):0;
                    for(int y=base;y<top;y++){
                        budget();
                        sample(x,y,z);math.t=(double)y/max(1,h-1);
                        if(a.has("where")&&math.number(a.get("where"))==0)continue;
                        double q=(2*y+1.-h)/h;
                        int ex=min(x,w-1-x)<t?1:0,ey=min(y,h-1-y)<t?1:0,ez=min(z,l-1-z)<t?1:0;
                        if(type.equals("frame")&&ex+ey+ez<2||type.equals("walls")&&ex+ez==0||type.equals("hollow")&&ex+ey+ez==0)continue;
                        if(type.equals("pyramid")&&max(abs(a1),abs(b1))>1.-(double)y/h)continue;
                        if(circular){
                            double f=switch(type){
                                case "dome"->hypot(rad,(double)y/h);
                                case "ellipsoid","shell"->hypot(rad,q);
                                case "cone"->rad+(double)y/h;
                                default->rad;
                            };
                            if(f>1||((type.equals("tube")||type.equals("shell"))&&f<1-2.*t/min(w,l)))continue;
                        }
                        int color=a.has("alt")&&math.number(a.get("alt"))!=0?d:select(c);
                        put(x,y,z,color);
                    }
                }
            }
            case "line","bezier","spline","polyline","polygon"->path(a,type,c);
            case "curve","surface"->{
                int samples=integer(a,"samples",64,1,32768),rows=type.equals("surface")?integer(a,"rows",32,1,2048):0;
                check((long)(samples+1)*(rows+1)<=1048576,"Parametric sample budget exceeded");
                check(a.has("xyz"),"Specify xyz functions");
                for(int j=0;j<=rows;j++)for(int i=0;i<=samples;i++){
                    math.t=math.u=(double)i/samples;math.v=(double)j/max(1,rows);
                    budget();
                    sample(0,0,0);
                    double[] pt=vec(a.get("xyz"));
                    sample(pt[0],pt[1],pt[2]);
                    if(a.has("where")&&math.number(a.get("where"))==0)continue;
                    stamp(pt[0],pt[1],pt[2],integer(a,"radius",0,0,24),a.has("alt")&&math.number(a.get("alt"))!=0?d:select(c));
                }
            }

            case "revolve"->{
                var profile=a.getAsJsonArray("profile");
                check(profile.size()>=2&&profile.size()<=256,"Use 2..256 [height,radius] pairs");
                int prev=-1,pr=0;
                for(var pair:profile){
                    var v=pair.getAsJsonArray();
                    int y=v.get(0).getAsBigDecimal().intValueExact(),radius=v.get(1).getAsBigDecimal().intValueExact();
                    check(y>prev&&y<=2047&&radius>=0&&radius<=256,"Invalid increasing revolution profile");
                    if(prev==-1){prev=y-1;pr=radius;}
                    for(int j=prev+1;j<=y;j++){
                        double m=pr+(radius-pr)*(double)(j-prev)/(y-prev);
                        int bound=(int)ceil(m);
                        for(int x=-bound;x<=bound;x++)for(int z=-bound;z<=bound;z++){
                            budget();double f=hypot(x,z);
                            if(f<=m+.4&&(flag(a,"solid")||f>m-t+.4)){ sample(x,j,z);put(x,j,z,j==y&&a.has("trim")?d:select(c)); }
                        }
                    }
                    prev=y;pr=radius;
                }
            }
            default->throw new IllegalArgumentException("Unknown scene kind "+type);
        }
    }
    private void path(JsonObject a,String type,int c){
        var points=a.getAsJsonArray("points");
        check(points!=null&&points.size()>=2&&points.size()<=256,"Need 2..256 local points");
        int n=points.size();
        double[][] v=new double[n][3];
        for(int i=0;i<n;i++){
            v[i]=vec(points.get(i));
            for(double d:v[i])check(abs(d)<=32768,"Path coordinate outside +/-32768");
        }
        if(type.equals("polygon")){
            check(n>=3,"Polygon requires 3 points");
            int low=32768,high=-32768;
            for(var p:v){
                check(p[1]==v[0][1],"Use a horizontal polygon");
                low=min(low,(int)p[2]);high=max(high,(int)p[2]);
            }
            int depth=integer(a,"height",1,1,1024);
            var crosses=new double[n];
            for(int z=low;z<high;z++){
                int count=0;
                for(int j=0;j<n;j++){
                    budget();
                    var p=v[j];var q=v[(j+1)%n];
                    if((p[2]>z)!=(q[2]>z))crosses[count++]=p[0]+(z-p[2])*(q[0]-p[0])/(q[2]-p[2]);
                }
                Arrays.sort(crosses,0,count);
                for(int j=0;j+1<count;j+=2)for(int x=(int)ceil(crosses[j]);x<crosses[j+1];x++)
                    for(int h=0;h<depth;h++){ sample(x,v[0][1]+h,z);put(x,math.y,z,select(c)); }
            }
            return;
        }
        boolean bezier=type.equals("bezier"),spline=type.equals("spline");
        check(!bezier||n==3||n==4,"Bezier needs three or four points");
        var q=new double[3];
        for(int segment=0;segment<(bezier?1:n-1);segment++){
            double[] p0=v[max(0,segment-1)],p1=v[segment],p2=v[segment+1],p3=v[min(n-1,segment+2)];
            int samples=1;
            for(int k=0;k<3;k++){
                double len=abs(p1[k]-p2[k]);
                if(bezier)for(int j=2;j<n;j++)len+=abs(v[j][k]-v[j-1][k]);
                if(spline)len+=abs(p0[k]-p1[k])+abs(p3[k]-p2[k]);
                samples=max(samples,(int)ceil(3*len));
            }
            for(int s=0;s<=samples;s++){
                budget();
                double t=(double)s/samples,u=1-t;
                for(int k=0;k<3;k++){
                    double a0=p0[k],b=p1[k],e=p2[k],f=p3[k];
                    if(bezier)q[k]=n==3?u*u*b+2*u*t*e+t*t*f:
                        u*u*u*b+3*u*u*t*e+3*u*t*t*f+t*t*t*v[3][k];
                    else if(spline)q[k]=b+.5*t*((e-a0)+t*(2*a0-5*b+4*e-f+t*(3*b-a0-3*e+f)));
                    else q[k]=b*u+e*t;
                }
                double dx=p2[0]-p1[0],dy=p2[1]-p1[1],dz=p2[2]-p1[2];
                if(spline||bezier){
                    double[] delta=new double[3];
                    for(int k=0;k<3;k++){
                        double a0=p0[k],b=p1[k],e=p2[k],f=p3[k];
                        delta[k]=spline?.5*((e-a0)+2*t*(2*a0-5*b+4*e-f)+3*t*t*(3*b-a0-3*e+f)):
                            n==3?2*(u*(e-b)+t*(f-e)):3*(u*u*(e-b)+2*u*t*(f-e)+t*t*(v[3][k]-f));
                    }
                    dx=delta[0];dy=delta[1];dz=delta[2];
                }
                sample(q[0],q[1],q[2]);
                math.t=math.u=bezier?t:(segment+t)/(n-1);
                int color=direct(select(c),dx,dy,dz);
                if(a.has("section"))section(a,q,dx,dy,dz,color);
                else stamp(q[0],q[1],q[2],integer(a,"radius",0,0,24),color);
            }
        }
    }
    private int direct(int c,double x,double y,double z){
        if(!orient)return c;
        double dx=frame.map(0,x,y,z,false),dy=frame.map(1,x,y,z,false),dz=frame.map(2,x,y,z,false);
        if(hypot(hypot(dx,dz),dy)<1.e-8)return c;
        Direction side=hypot(dx,dz)<1.e-8?null:abs(dx)>abs(dz)?(dx>0?Direction.EAST:Direction.WEST):(dz>0?Direction.SOUTH:Direction.NORTH);
        Direction along=abs(dy)>max(abs(dx),abs(dz))?(dy>0?Direction.UP:Direction.DOWN):side;
        Paint base=paints.get(c);
        return styleIndex(new Paint(base.name,base.turns,base.flipped,along,side,dy< -1.e-8));
    }
    private void section(JsonObject a,double[] q,double dx,double dy,double dz,int c){
        double flat=hypot(dx,dz),len=hypot(flat,dy);
        if(len<1.e-8)return;
        double rx=flat<1.e-8?1:dz/flat,rz=flat<1.e-8?0:-dx/flat;
        double ux=dy*rz/len,uy=flat/len,uz=-dy*rx/len;
        var section=a.getAsJsonArray("section");
        int width=Math.toIntExact(round(math.number(section.get(0)))),height=Math.toIntExact(round(math.number(section.get(1))));
        check(width>=1&&width<=128&&height>=1&&height<=128,"Section must be 1..128");
        for(int i=0;i<width;i++)for(int j=0;j<height;j++){
            budget();
            double r=i-width/2,b=j-height/2;
            if(flag(a,"oval")&&pow((2.*i+1-width)/width,2)+pow((2.*j+1-height)/height,2)>1)continue;
            put(q[0]+rx*r+ux*b,q[1]+uy*b,q[2]+rz*r+uz*b,c);
        }
    }
    private List<int[]> poisson(double[] cfg,int count){
        int w=(int)round(cfg[0]),d=(int)round(cfg[1]);
        double space=cfg[2],cell=space/sqrt(2);
        check(w>0&&d>0&&space>=1,"scatter needs width, depth and minimum spacing >=1");
        var grid=new HashMap<Long,int[]>();
        var result=new ArrayList<int[]>();
        candidates:for(int trial=0;trial<64*count&&result.size()<count;trial++){
            budget();
            int x=rng.nextInt(w),z=rng.nextInt(d),gx=(int)(x/cell),gz=(int)(z/cell);
            for(int i=gx-2;i<=gx+2;i++)for(int j=gz-2;j<=gz+2;j++){
                budget();
                var other=grid.get(((long)i<<32)^(j&0xffffffffL));
                if(other!=null&&hypot(x-other[0],z-other[1])<space)continue candidates;
            }
            int[] p={x,z};grid.put(((long)gx<<32)^(gz&0xffffffffL),p);result.add(p);
        }
        return result;
    }
    // Bridge diagonal transitions so a thin branch stays face-connected.
    private void strand(double step,int n,int color){
        int[] last=new int[3];
        for(int j=0;j<=n;j++){
            budget();
            for(int axis=0;axis<3;axis++){
                int next=(int)round(frame.map(axis,0,step*j/n,0,true));
                if(j>0&&next==last[axis])continue;
                last[axis]=next;
                if(j>0||axis==2)voxel(last[0],last[1],last[2],color);
            }
        }
    }
    private void turtle(JsonObject a,int c){
        String text=str(a,"axiom","");
        var rules=a.getAsJsonObject("rules");
        int passes=integer(a,"iterations",1,0,12);
        check(!text.isEmpty()&&text.length()<=65536,"Invalid axiom");
        for(int n=0;n<passes;n++){
            var out=new StringBuilder();
            for(int i=0;i<text.length();i++){
                budget();
                String key=text.substring(i,i+1);
                String part=rules!=null&&rules.has(key)?rules.get(key).getAsString():key;
                check(out.length()+part.length()<=65536,"L-system exceeds 65536 symbols");
                out.append(part);
            }
            text=out.toString();
        }
        var stack=new ArrayDeque<Frame>();
        for(int i=0;i<text.length();i++){
            budget();
            math.env.put("branch",(double)stack.size());
            math.t=math.u=(double)i/max(1,text.length()-1);
            sample(0,0,0);
            char token=text.charAt(i);
            switch(token){
                case '['->{check(stack.size()<128,"Branch stack exceeds 128");stack.push(frame);}
                case ']'->{check(!stack.isEmpty(),"Unmatched ]");frame=stack.pop();}
                case 'F','f'->{
                    double step=a.has("length")?math.number(a.get("length")):1;
                    check(step>0&&step<=4096,"Invalid segment length");
                    if(token=='F'){
                        int n=(int)ceil(step*2);
                        int color=direct(select(c),0,1,0),radius=integer(a,"radius",0,0,24);
                        if(radius==0&&!drape)strand(step,n,color);
                        else for(int j=0;j<=n;j++)stamp(0,step*j/n,0,radius,color);
                    }
                    frame=frame.child(new double[]{0,step,0},ZERO,0,false);
                }
                case '+','-','&','^','/','\\'->{
                    double angle=a.has("angle")?math.number(a.get("angle")):25;
                    if(token=='-'||token=='^'||token=='\\')angle=-angle;
                    var rotation=new double[3];
                    rotation[token=='+'||token=='-'?2:token=='&'||token=='^'?0:1]=angle;
                    frame=frame.child(ZERO,rotation,0,false);
                }
                default->check(Character.isLetter(token)||Character.isWhitespace(token),"Invalid turtle symbol");
            }
        }
        check(stack.isEmpty(),"Unclosed [");
    }
    private void stamp(double x,double y,double z,int r,int c){
        if(r==0){put(x,y,z,c);return;}
        for(int i=-r;i<=r;i++)for(int j=-r;j<=r;j++)for(int k=-r;k<=r;k++){
            budget();if(i*i+j*j+k*k<=r*r)put(x+i,y+j,z+k,c);
        }
    }
}
