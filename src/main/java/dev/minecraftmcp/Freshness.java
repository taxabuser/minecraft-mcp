package dev.minecraftmcp;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;

final class Freshness {
    private static final long DELIVERY=5_000_000,LIMIT=1_000_000_000;
    private record Sent(long writes,long at){}
    private static final AtomicLong written=new AtomicLong();
    private static volatile Sent sent=new Sent(0,0);
    private static long started; // server thread
    private static Sent arriving; // client thread, as the fields below
    private static long seen,frame;

    static void wrote(){written.incrementAndGet();}
    static long mark(){return written.get();}

    // A full server tick sends block, entity and inventory updates for everything written before it began.
    static void serverTickStarted(){started=written.get();}
    static void serverTickEnded(){if(sent.writes!=started)sent=new Sent(started,System.nanoTime());}

    /** After each frame. Packets are handled at the start of a frame, so the previous one must have ended after delivery. */
    static void frameEnded(){
        if(arriving!=null&&arriving.at+DELIVERY<=frame){seen=arriving.writes;arriving=null;}
        if(arriving==null&&sent.writes!=seen)arriving=sent;
        frame=System.nanoTime();
    }
    static boolean ready(Minecraft mc,long mark,long arrived){
        return seen>=mark||mc.isPaused()||!mc.hasSingleplayerServer()||System.nanoTime()-arrived>LIMIT;
    }
}
