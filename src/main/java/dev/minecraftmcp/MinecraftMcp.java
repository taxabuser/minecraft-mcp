package dev.minecraftmcp;

import com.google.gson.*;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import java.util.*;
import java.util.concurrent.*;

@Mod(value="minecraftmcp", dist=Dist.CLIENT)
public final class MinecraftMcp {
    static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    static final ArrayDeque<String> messages = new ArrayDeque<>();
    static String version="";
    static volatile String world="";
    private static final Set<String> TICKED=Set.of("actions","camera","screenshot","stop");
    private static final Set<String> CLIENT=Set.of("state","inventory","entities","block","scan","recipes","screen","events","actions","camera","screenshot");
    private record Pending(Call call,long mark,long arrived) {}
    private final BlockingQueue<Pending> ticked=new ArrayBlockingQueue<>(256),reads=new ArrayBlockingQueue<>(256),framed=new ArrayBlockingQueue<>(256);
    private final Controls input = new Controls();
    private final Jobs jobs=new Jobs();
    private final Editor editor = new Editor();
    private String session=UUID.randomUUID().toString();
    private Object lastLevel;
    private Raster raster;
    private Overview overview;
    private final Link link=new Link(call->{
        boolean client=CLIENT.contains(call.name());
        var queue=TICKED.contains(call.name())?ticked:client?reads:framed;
        return queue.offer(new Pending(call,client?Freshness.mark():0,System.nanoTime()));
    });

    public MinecraftMcp(ModContainer mod) {
        version=mod.getModInfo().getVersion().toString();
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::tick);
        bus.addListener((RenderFrameEvent.Post e) -> {
            Freshness.frameEnded();
            if(framed.isEmpty()&&reads.isEmpty())return;
            var mc=Minecraft.getInstance();
            sync(mc);
            drain(mc,framed);
            drain(mc,reads);
        });
        bus.addListener(this::chat);
        bus.addListener(this::shutdown);
        bus.addListener((net.neoforged.neoforge.event.server.ServerStoppedEvent e) -> {
            Telemetry.reset(e.getServer());
            editor.reset(e.getServer());
        });
        bus.addListener((ServerTickEvent.Pre e) -> Freshness.serverTickStarted());
        bus.addListener((ServerTickEvent.Post e) -> {
            Freshness.serverTickEnded();
            editor.tick(e.getServer());
            Telemetry.tick(e.getServer());
        });
        Thread.ofPlatform().daemon().name("Minecraft MCP").start(link::listen);
    }

    private void chat(ClientChatReceivedEvent e) {
        String msg = e.getMessage().getString();
        synchronized (messages) {
            if (messages.size() >= 32) messages.removeFirst();
            messages.addLast(msg.substring(0, Math.min(msg.length(),512)));
        }
    }

    record Call(String name, JsonObject args, CompletableFuture<Object> result, long deadline, Jobs.Task task) {
        void progress(long n,long total) { if(task!=null) {task.total=total;task.processed=n;} }
        boolean paused() { return task!=null && task.paused && !task.cancel; }
        boolean expired() { return (task!=null && task.cancel) || result.isDone() || System.nanoTime() > deadline; }
        void fail(String error) { result.complete(Map.of("error",error)); }
    }

    private void shutdown(GameShuttingDownEvent e) {
        link.close();
    }

    private void sync(Minecraft mc) {
        if (mc.level != lastLevel) {
            input.stop("World changed");
            if(overview!=null){overview.cancel(mc,"World changed");overview=null;}
            if(raster!=null){raster.call.fail("World changed");raster=null;}
            jobs.reset();
            Sensors.reset();
            synchronized (messages) { messages.clear(); }
            lastLevel = mc.level;
            var server=mc.level==null?null:mc.getSingleplayerServer();
            world=server==null?"":server.getWorldData().getLevelName();
            session=UUID.randomUUID().toString();
        }
    }

    private void tick(ClientTickEvent.Pre e) {
        var mc = Minecraft.getInstance();
        sync(mc);
        if (editor.busy()) mc.lastActiveTime=net.minecraft.util.Util.getMillis();
        input.tick(mc);
        Sensors.tick(mc);
        if(raster!=null&&raster.tick(mc))raster=null;
        if(overview!=null&&overview.tick(mc))overview=null;
        drain(mc,ticked);
        drain(mc,framed);
        drain(mc,reads);
    }

    private void drain(Minecraft mc,BlockingQueue<Pending> queue) {
        if (queue.isEmpty()) return;
        jobs.prune();
        long end = System.nanoTime()+2_000_000;
        while (true) {
            var next = queue.peek();
            if (next == null || !Freshness.ready(mc,next.mark,next.arrived)) break;
            Call c = queue.remove().call;
            if (c.expired()) continue;
            try {
                if (!c.name.equals("stop") && mc.level != null && !mc.hasSingleplayerServer() && !Boolean.getBoolean("minecraftmcp.multiplayer"))
                    throw new IllegalStateException("Multiplayer disabled");
                if (c.name.equals("state") || c.name.equals("registry")) {
                    Object result=View.read(mc,c.name,c.args);
                    if(c.name.equals("state")&&flag(c.args,"delta"))result=Map.of("session",session,"snapshot",result);
                    c.result.complete(result);
                } else {
                    check(mc.player != null && mc.level != null && mc.gameMode != null,"Open a world first");
                    check(overview==null||!Set.of("camera","screenshot","actions").contains(c.name),"Overview in progress");
                    if(c.name.equals("world")&&"trace".equals(str(c.args,"op",""))){
                        var child=jobs.detach(c);
                        try {WorldTools.run(mc,child);}catch(Exception ex){child.fail(ex.toString());}
                        c.result.complete(child.task);
                        continue;
                    }
                    boolean remote=ChunkLease.remote(mc,c);
                    boolean background=flag(c.args,"background") || c.name.equals("copy")
                        || c.name.equals("actions") && c.args.has("steps") && c.args.getAsJsonArray("steps").size()>64;
                    if (remote || background && Set.of("actions","edit","undo","redo","copy","scan").contains(c.name)) {
                        var child=jobs.detach(c);
                        try {
                            if(c.name.equals("actions")) input.start(mc,child);
                            else editor.submit(mc,child,remote);
                        } catch(Exception ex) {child.fail(ex.toString());}
                        c.result.complete(child.task);
                        continue;
                    }
                    switch (c.name) {
                        case "jobs" -> c.result.complete(jobs.manage(c.args));
                        case "events" -> c.result.complete(Sensors.manage(mc,c.args));
                        case "camera" -> {
                            if("overview".equals(str(c.args,"op",""))){
                                check(mc.hasSingleplayerServer()&&!mc.getSingleplayerServer().isPublished()&&raster==null&&!input.busy(),"Private idle camera required");
                                overview=new Overview(mc,c);
                            }else if(Set.of("map","depth").contains(str(c.args,"op",""))) {
                                check(mc.hasSingleplayerServer()&&!mc.getSingleplayerServer().isPublished()&&raster==null,"Private camera busy or unavailable");
                                raster=new Raster(mc,c);
                            }else c.result.complete(CameraTools.run(mc,c.args));
                        }
                        case "world" -> WorldTools.run(mc,c);
                        case "history" -> editor.inspect(mc,c);
                        case "command" -> GameCommand.run(mc,c);
                        case "actions" -> input.start(mc,c);
                        case "stop" -> {
                            if(raster!=null){raster.call.fail("Cancelled");raster=null;}
                            if(overview!=null){overview.cancel(mc,"Cancelled");overview=null;}
                            input.stop("Stopped");
                            editor.cancel();
                            jobs.cancelTraces();
                            c.result.complete(Map.of("stopped",true));
                        }
                        case "screenshot" -> View.screenshot(mc,c);
                        case "edit", "undo", "redo" -> editor.submit(mc,c);
                        default -> c.result.complete(View.read(mc,c.name,c.args));
                    }
                }
            } catch (Exception ex) { c.fail(ex.toString()); }
            if (System.nanoTime() >= end) break;
        }
    }

    static void check(boolean ok, String error) {
        if (!ok) throw new IllegalArgumentException(error);
    }
    static int num(JsonObject a,String key,int fallback,int min,int max) {
        int n = a.has(key) ? a.get(key).getAsBigDecimal().intValueExact() : fallback;
        check(n>=min && n<=max,key+" outside "+min+".."+max);
        return n;
    }
    static String str(JsonObject a,String key,String fallback) {
        return a.has(key) ? a.get(key).getAsString() : fallback;
    }
    static boolean flag(JsonObject a,String key) { return a.has(key) && a.get(key).getAsBoolean(); }
    static net.minecraft.core.BlockPos pos(JsonElement value) {
        var p = value.getAsJsonArray();
        check(p.size()==3,"Expected [x,y,z]");
        return new net.minecraft.core.BlockPos(p.get(0).getAsBigDecimal().intValueExact(),p.get(1).getAsBigDecimal().intValueExact(),p.get(2).getAsBigDecimal().intValueExact());
    }
}
