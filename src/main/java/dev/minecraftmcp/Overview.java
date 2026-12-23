package dev.minecraftmcp;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import net.minecraft.client.*;
import net.minecraft.world.phys.*;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Overview {
    private final Call call;
    private final CameraType perspective;
    private final boolean hideGui;
    private final List<CameraTools.Viewpoint> views=new ArrayList<>();
    private final BufferedImage sheet;
    private final int tile,rowsize,cols;
    private final AABB bounds;
    private int index,settled;
    private CompletableFuture<Void> frame;
    private boolean restored;

    Overview(Minecraft mc,Call c){
        call=c;
        var a=c.args();
        check(mc.getCameraEntity()==mc.player&&mc.screen==null,"Close menus and reset camera first");
        perspective=mc.options.getCameraType();hideGui=mc.options.hideGui;
        bounds=new AABB(CameraTools.point(a,"from"),CameraTools.point(a,"to")).expandTowards(1,1,1);
        int n=num(a,"views",4,1,4);
        var choices=CameraTools.choices(mc,a);
        views.add(choices.removeFirst());
        while(views.size()<n&&!choices.isEmpty()){
            CameraTools.Viewpoint best=null;
            double score=-Double.MAX_VALUE;
            for(var v:choices){
                double gap=180;
                for(var taken:views)gap=Math.min(gap,Math.abs(Math.IEEEremainder(v.yaw()-taken.yaw(),360)));
                double rank=v.score()+gap*.08+(views.size()==2&&v.pitch()>20?2:0);
                if(gap>=22&&rank>score){best=v;score=rank;}
            }
            if(best==null)break;
            views.add(best);choices.remove(best);
        }
        cols=views.size()==4?2:views.size();
        double edge=Math.max(bounds.getXsize(),Math.max(bounds.getYsize(),bounds.getZsize()));
        int adaptive=Math.clamp((int)Math.ceil(edge/8)*64,224,512);
        tile=num(a,"width",cols*adaptive,192,1536)/cols;
        double aspect=Math.clamp(Math.max(bounds.getXsize(),bounds.getZsize())/(bounds.getYsize()+.25*edge),.8,1.65);
        rowsize=(int)Math.round(tile/aspect);
        sheet=new BufferedImage(cols*tile,views.size()==4?rowsize*2:rowsize,BufferedImage.TYPE_INT_RGB);
    }

    private void restore(Minecraft mc){
        if(restored)return;
        restored=true;
        if(mc.player!=null)mc.setCameraEntity(mc.player);
        mc.options.setCameraType(perspective);
        mc.options.hideGui=hideGui;
    }
    void cancel(Minecraft mc,String reason){restore(mc);call.fail(reason);}

    boolean tick(Minecraft mc){
        try{
            check(!call.expired()&&mc.hasSingleplayerServer()&&!mc.getSingleplayerServer().isPublished()
                &&mc.screen==null,"Overview interrupted");
            mc.lastActiveTime=net.minecraft.util.Util.getMillis();
            if(frame!=null){
                if(!frame.isDone())return false;
                frame.join();frame=null;index++;settled=0;
                if(index==views.size()){
                    restore(mc);
                    Thread.startVirtualThread(()->{
                        try{
                            var bytes=new ByteArrayOutputStream();
                            ImageIO.write(sheet,"png",bytes);
                            call.result().complete(Map.of("png",Base64.getEncoder().encodeToString(bytes.toByteArray()),
                                "views",views.stream().map(CameraTools.Viewpoint::describe).toList()));
                        }catch(Exception e){call.fail(e.toString());}
                    });
                    return true;
                }
            }
            var v=views.get(index);
            if(settled==0){
                mc.options.hideGui=true;
                CameraTools.run(mc,JSON.toJsonTree(v.describe()).getAsJsonObject());
                settled=1;return false;
            }
            var cam=mc.gameRenderer.getMainCamera();
            if(cam.position().distanceToSqr(v.eye())>.04||Math.abs(Math.IEEEremainder(cam.yRot()-v.yaw(),360))>1
                ||Math.abs(cam.xRot()-v.pitch())>1||++settled<5)return false;
            var forward=Vec3.directionFromRotation(cam.xRot(),cam.yRot());
            var side=forward.cross(new Vec3(0,1,0)).normalize();
            var up=side.cross(forward);
            double tangent=Math.tan(Math.toRadians(cam.getFov()*.5));
            double half=0;
            for(int i=0;i<8;i++){
                var d=new Vec3((i&1)==0?bounds.minX:bounds.maxX,(i&2)==0?bounds.minY:bounds.maxY,
                        (i&4)==0?bounds.minZ:bounds.maxZ).subtract(cam.position());
                double depth=d.dot(forward);
                check(depth>0,"Bounds behind camera");
                half=Math.max(half,Math.max(Math.abs(d.dot(side))*rowsize/tile,Math.abs(d.dot(up)))/(depth*tangent));
            }
            double fit=half;
            int destX=index%cols*tile,destY=index/cols*rowsize;
            var done=frame=new CompletableFuture<>();
            Screenshot.takeScreenshot(mc.getMainRenderTarget(),image->Thread.startVirtualThread(()->{
                try(image){
                    int w=image.getWidth(),h=image.getHeight();
                    double fitScale=Math.max(1.,fit*h)/rowsize;
                    double available=Math.min((double)w/tile,(double)h/rowsize);
                    double scale=Math.clamp(available,fitScale,fitScale*1.045);
                    for(int y=0;y<rowsize;y++)for(int x=0;x<tile;x++){
                        double cx=w*.5+(x+.5-tile*.5)*scale;
                        double cy=h*.5+(y+.5-rowsize*.5)*scale;
                        int color=0x171b21;
                        if(cx>=0&&cy>=0&&cx<w&&cy<h&&!(x==0&&destX>0||y==0&&destY>0)){
                            if(scale<=1)color=image.getPixel((int)cx,(int)cy);
                            else{
                                int r=0,g=0,b=0;
                                for(int j=0;j<4;j++){
                                    int px=Math.clamp((int)(cx+((j&1)-.5)*scale*.5),0,w-1);
                                    int py=Math.clamp((int)(cy+((j>>1)-.5)*scale*.5),0,h-1);
                                    int rgb=image.getPixel(px,py);
                                    r+=rgb>>16&255;g+=rgb>>8&255;b+=rgb&255;
                                }
                                color=(r/4<<16)|(g/4<<8)|b/4;
                            }
                        }
                        sheet.setRGB(destX+x,destY+y,color);
                    }
                    done.complete(null);
                }catch(Exception e){done.completeExceptionally(e);}
            }));
            return false;
        }catch(Exception e){cancel(mc,e.toString());return true;}
    }
}
