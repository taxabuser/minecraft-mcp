package dev.minecraftmcp;

import com.google.gson.*;
import net.minecraft.nbt.CompoundTag;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Volume {
    final int x,y,z;
    final int[] cells;
    final NavigableMap<Integer,CompoundTag> tags=new TreeMap<>();
    int bytes;
    void putTag(int index,CompoundTag tag) {
        check(index>=0&&index<cells.length&&!tags.containsKey(index),"Invalid or duplicate block entity position");
        int size=tag.sizeInBytes();
        check(size>0&&size<=2097152&&bytes+size<=16777216&&tags.size()<16384,"Block entity data limit exceeded");
        bytes+=size;
        tags.put(index,tag);
    }
    void validateTags(){
        tags.forEach((i,t)->BlockData.validate(palette.get(cells[i]),t));
    }
    final List<BlockState> palette=new ArrayList<>();
    final Map<BlockState,Integer> ids=new IdentityHashMap<>();
    Volume(int x,int y,int z) {
        check(x>0 && y>0 && z>0 && x<=1048576 && y<=1048576 && z<=1048576 && (long)x*y*z<=1048576,"Invalid volume");
        this.x=x;this.y=y;this.z=z;cells=new int[x*y*z];
    }
    void put(int i,BlockState state) {
        cells[i]=ids.computeIfAbsent(state,k->{palette.add(k);return palette.size()-1;});
    }
    Object page(int offset,int limit,boolean includeTags) {
        check(offset>=0 && offset<cells.length,"Page offset outside volume");
        var data=new ArrayList<Integer>();
        int end=Math.min(cells.length,offset+limit);
        for(int i=offset;i<end;) {
            int k=cells[i],j=i+1;
            while(j<end && cells[j]==k)j++;
            data.add(k);data.add(j-i);i=j;
        }
        var out=new LinkedHashMap<String,Object>();
        out.put("size",List.of(x,y,z));out.put("palette",palette.stream().map(BlockStateParser::serialize).toList());
        out.put("offset",offset);out.put("next",end==cells.length?-1:end);out.put("data",data);
        if(!tags.isEmpty()){
            out.put("blockEntityCount",tags.size());
            if(includeTags){
                var entries=new ArrayList<Object>();
                int length=0;
                for(var entry:tags.subMap(offset,true,end,false).entrySet()){
                    var text=entry.getValue().toString();
                    length+=text.length();
                    check(length<=2097152,"Use smaller export page or save .schem");
                    entries.add(List.of(entry.getKey(),text));
                }
                out.put("blockEntities",entries);
            }
        }
        return out;
    }

    static final class Shape {
        final BlockPos start;
        final int dx,dy,dz,n,thickness,scale;
        final String type;
        final BlockState[] states;
        final BlockState replace;
        final Volume source;
        final Rotation turn;
        final Mirror mirror;
        final boolean skipAir;
        final boolean overwrite;
        int sourceIndex;
        final BlockPos.MutableBlockPos cursor=new BlockPos.MutableBlockPos();
        int i;
        int[] heights;
        void terrain(net.minecraft.server.level.ServerLevel level) {
            check((long)dx*dz<=4096,"Terrain smoothing supports 4096 columns per box");
            heights=new int[dx*dz];
            for(int z=0;z<dz;z++)for(int x=0;x<dx;x++) {
                int bx=start.getX()+x,bz=start.getZ()+z;
                check(level.hasChunk(bx>>4,bz>>4),"Load terrain first");
                heights[x+z*dx]=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,bx,bz);
            }
        }
        BlockState smooth(int x,int y,int z) {
            int sum=0,count=0;
            for(int k=Math.max(0,z-1);k<=Math.min(dz-1,z+1);k++)
                for(int l=Math.max(0,x-1);l<=Math.min(dx-1,x+1);l++){sum+=heights[l+k*dx];count++;}
            int next=Math.round(sum/(float)count),old=heights[x+z*dx],worldY=start.getY()+y;
            if(worldY>=old&&worldY<next)return states[0];
            return worldY<old&&worldY>=next?Blocks.AIR.defaultBlockState():null;
        }

        Shape(JsonObject a,BlockState[] states,BlockState replace,Volume source) {
            this.source=source;
            this.replace=replace;
            type=source==null?str(a,"shape","fill"):"paste";
            skipAir=flag(a,"skipAir");
            overwrite=flag(a,"overwriteEntities");
            scale=num(a,"scale",1,1,32);
            thickness=num(a,"thickness",1,1,512);
            int angle=num(a,"rotate",0,0,270);
            check(angle%90==0,"Use multiples of 90 degrees");
            turn=Rotation.values()[angle/90];
            mirror=switch(str(a,"mirror","none")) {
                case "x"->Mirror.FRONT_BACK;case "z"->Mirror.LEFT_RIGHT;
                case "none"->Mirror.NONE;default->throw new IllegalArgumentException("Invalid mirror");
            };
            var p=pos(a.get("from"));
            var q=a.has("to")?pos(a.get("to")):p;
            if(source!=null) {
                check(scale==1||source.tags.isEmpty(),"Cannot scale a blueprint with block entity data. Use a states-only copy.");
                this.states=source.palette.stream().map(s->s.mirror(mirror).rotate(turn)).toArray(BlockState[]::new);
                start=p;
                dx=(angle%180==0?source.x:source.z)*scale;
                dy=source.y*scale;
                dz=(angle%180==0?source.z:source.x)*scale;
            } else {
                check(Set.of("fill","walls","hollow","sphere","dome","shell","cylinder","tube","line","checker","gradient","pattern","pyramid","cone","floor","cross","stairs","frame","diamond","smooth","arch","roof","ring","disc","outline","grid").contains(type),"Unknown shape");
                this.states=states;
                boolean line=type.equals("line");
                start=line?p:new BlockPos(Math.min(p.getX(),q.getX()),Math.min(p.getY(),q.getY()),Math.min(p.getZ(),q.getZ()));
                dx=span(p.getX(),q.getX(),line);dy=span(p.getY(),q.getY(),line);dz=span(p.getZ(),q.getZ(),line);
            }
            if(type.equals("line"))n=1+Math.max(Math.abs(dx),Math.max(Math.abs(dy),Math.abs(dz)));
            else {
                check(dx>0&&dy>0&&dz>0&&dx<=1048576&&dy<=1048576&&dz<=1048576,"Invalid dimensions");
                long count=(long)dx*dy*dz;
                check(count>0 && count<=1048576,"Too many cells");
                n=(int)count;
            }
        }
        private int span(int a,int b,boolean line) {
            long diff=(long)b-a;
            check(Math.abs(diff)<1048576,"Span too large");
            return line?(int)diff:(int)Math.abs(diff)+1;
        }
        private int step(int d,int j) {return n<=1?0:(int)Math.round((double)d*j/(n-1));}
        BlockPos at(int j) {
            if(type.equals("line"))return cursor.set(start.getX()+step(dx,j),start.getY()+step(dy,j),start.getZ()+step(dz,j));
            return cursor.set(start.getX()+j%dx,start.getY()+j/dx%dy,start.getZ()+j/dx/dy);
        }
        BlockState get(int j) {
            if(type.equals("fill")||type.equals("line"))return states[0];
            int x=j%dx,y=j/dx%dy,z=j/dx/dy;
            if(source!=null) {
                int u=x/scale,v=z/scale;
                int a=switch(turn) {
                    case NONE->u;case CLOCKWISE_90->v;case CLOCKWISE_180->source.x-1-u;case COUNTERCLOCKWISE_90->source.x-1-v;};
                int b=switch(turn) {
                    case NONE->v;case CLOCKWISE_90->source.z-1-u;case CLOCKWISE_180->source.z-1-v;case COUNTERCLOCKWISE_90->u;};
                if(mirror==Mirror.FRONT_BACK)a=source.x-1-a;
                if(mirror==Mirror.LEFT_RIGHT)b=source.z-1-b;
                sourceIndex=a+source.x*(y/scale+source.y*b);
                var state=states[source.cells[sourceIndex]];
                return skipAir&&state.isAir()?null:state;
            }
            boolean ex=Math.min(x,dx-1-x)<thickness,ey=Math.min(y,dy-1-y)<thickness,ez=Math.min(z,dz-1-z)<thickness;
            double a=(2.*x+1-dx)/dx,b=(2.*y+1-dy)/dy,c=(2.*z+1-dz)/dz;
            double disk=a*a+c*c,r=disk+b*b;
            double inner=Math.max(0,1-2.*thickness/Math.min(dx,dz));
            double taper=1-y/(double)dy;
            return switch(type) {
                case "smooth"->smooth(x,y,z);
                case "roof"->y==(int)Math.round((1-Math.abs(a))*(dy-1))?states[0]:null;
                case "arch"->b>=0&&a*a+b*b<=1&&a*a+b*b>=Math.pow(Math.max(0,1-2.*thickness/Math.min(dx,dy)),2)?states[0]:null;
                case "ring"->y==0&&disk<=1&&disk>=inner*inner?states[0]:null;
                case "disc"->y==0&&disk<=1?states[0]:null;
                case "outline"->y==0&&(ex||ez)?states[0]:null;
                case "grid"->x%thickness==0||z%thickness==0?states[0]:null;
                case "checker"->states[(x+y+z)%states.length];
                case "pattern"->states[j%states.length];
                case "gradient"->states[(int)((long)y*states.length/dy)];
                case "walls"->ex||ez?states[0]:null;
                case "frame"->(ex?1:0)+(ey?1:0)+(ez?1:0)>=2?states[0]:null;
                case "hollow"->ex||ey||ez?states[0]:null;
                case "sphere"->r<=1?states[0]:null;
                case "shell"->r<=1&&r>=inner*inner?states[0]:null;
                case "dome"->r<=1&&b>=0?states[0]:null;
                case "cylinder"->disk<=1?states[0]:null;
                case "tube"->disk<=1&&disk>=inner*inner?states[0]:null;
                case "pyramid"->Math.max(Math.abs(a),Math.abs(c))<=taper?states[0]:null;
                case "cone"->disk<=taper*taper?states[0]:null;
                case "floor"->y<thickness?states[0]:null;
                case "cross"->x==dx/2 || z==dz/2?states[0]:null;
                case "diamond"->Math.abs(a)+Math.abs(b)+Math.abs(c)<=1?states[0]:null;
                case "stairs"->y==(int)((long)x*dy/dx)?states[0]:null;
                default->throw new IllegalStateException();
            };
        }
    }
}
