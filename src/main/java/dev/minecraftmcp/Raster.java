package dev.minecraftmcp;

import java.util.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import net.minecraft.client.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.*;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Raster {
    final Call call;
    private final boolean depth;
    private final int w,h,range,left,front,spanX,spanZ;
    private final Vec3 from;
    private final Camera.NearPlane plane;
    private final int[] pixels;
    private int i;

    Raster(Minecraft mc, Call c) {
        call=c;
        var a=c.args();
        depth="depth".equals(str(a,"op",""));
        if(!depth&&a.has("from")){
            var lo=CameraTools.point(a,"from");
            var hi=CameraTools.point(a,"to");
            left=(int)Math.min(lo.x,hi.x);front=(int)Math.min(lo.z,hi.z);
            spanX=(int)Math.max(lo.x,hi.x)-left+1;spanZ=(int)Math.max(lo.z,hi.z)-front+1;
            check(spanX<=4096&&spanZ<=4096,"Map limit 4096x4096");
            int edge=num(a,"width",320,8,512);
            double scale=Math.min(1.,(double)edge/Math.max(spanX,spanZ));
            w=Math.max(1,(int)Math.round(scale*spanX));h=Math.max(1,(int)Math.round(scale*spanZ));
        }else{
            w=num(a,"width",depth?64:128,8,depth?160:512);
            h=num(a,"height",depth?w*9/16:w,4,depth?120:512);
            var center=a.has("pos")?CameraTools.point(a,"pos"):mc.player.position();
            left=(int)Math.floor(center.x)-w/2;front=(int)Math.floor(center.z)-h/2;
            spanX=w;spanZ=h;
        }
        range=num(a,"range",64,1,128);
        var camera=mc.gameRenderer.getMainCamera();
        from=depth?camera.position():a.has("pos")?CameraTools.point(a,"pos"):mc.player.position();
        plane=camera.getNearPlane(camera.getFov());
        pixels=new int[w*h];
    }

    private int sample(Minecraft mc,int x,int y) {
        var level=mc.level;
        if(!depth) {
            int bx=left+(2*x+1)*spanX/(2*w),bz=front+(2*y+1)*spanZ/(2*h);
            if(level.getChunkSource().getChunkNow(bx>>4,bz>>4)==null)return 0x471342;
            int by=level.getHeight(Heightmap.Types.WORLD_SURFACE,bx,bz)-1;
            var p=new BlockPos(bx,by,bz);
            int rgb=level.getBlockState(p).getMapColor(level,p).col;
            int delta=y==0||level.getChunkSource().getChunkNow(bx>>4,(bz-1)>>4)==null?0:by+1-level.getHeight(Heightmap.Types.WORLD_SURFACE,bx,bz-1);
            double shade=delta==0?0.86:delta>0?1:0.68;
            return ((int)((rgb>>16&255)*shade)<<16)|((int)((rgb>>8&255)*shade)<<8)|(int)((rgb&255)*shade);
        }
        var dir=plane.getPointOnPlane((x+.5f)*2/w-1,1-(y+.5f)*2/h).normalize();
        var hit=level.clip(new ClipContext(from,from.add(dir.scale(range)),ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,mc.player));
        int v=hit.getType()==HitResult.Type.MISS?0:Math.clamp(Math.round(255*(1-from.distanceTo(hit.getLocation())/range)),1,255);
        return v*0x010101;
    }
    boolean tick(Minecraft mc) {
        if(call.expired())return true;
        try {
            long end=System.nanoTime()+1800000;
            do {
                pixels[i]=sample(mc,i%w,i/w);i++;
            } while(i<pixels.length && System.nanoTime()<end);
            if(i<pixels.length)return false;
            Thread.startVirtualThread(()->{
                try {
                    var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
                    image.setRGB(0,0,w,h,pixels,0,w);
                    var bytes=new ByteArrayOutputStream();
                    ImageIO.write(image,"png",bytes);
                    call.result().complete(Map.of("png",Base64.getEncoder().encodeToString(bytes.toByteArray())));
                }catch(Exception e){call.fail(e.toString());}
            });
        }catch(Exception e){call.fail(e.toString());}
        return true;
    }
}
