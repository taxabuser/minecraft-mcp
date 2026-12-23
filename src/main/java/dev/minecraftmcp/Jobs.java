package dev.minecraftmcp;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.concurrent.*;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Jobs {
    static final class Task {
        final long id;
        final String name;
        final long created=System.nanoTime();
        volatile long processed,total,ended;
        volatile boolean paused,cancel,delivered;
        volatile Object output;
        volatile String error;
        Task(long id,String name) {this.id=id;this.name=name;}
        private final CountDownLatch completion=new CountDownLatch(1);
        Object reply(int waitMs,long deadline,boolean direct)throws InterruptedException {
            long remaining=Math.min(TimeUnit.MILLISECONDS.toNanos(waitMs),deadline-System.nanoTime());
            if(remaining>0&&!paused&&!cancel)completion.await(remaining,TimeUnit.NANOSECONDS);
            if(direct&&ended!=0){
                delivered=true;
                return error==null?output:Map.of("error",error);
            }
            return info(true);
        }
        Map<String,Object> info(boolean result) {
            var m=new LinkedHashMap<String,Object>();
            long end=ended;
            m.put("job",id);
            m.put("type",name);
            m.put("status",end!=0?(error==null?"done":cancel?"cancelled":"failed"):cancel?"stopping":paused?"paused":"running");
            m.put("processed",processed);
            m.put("total",total);
            m.put("ms",((end==0?System.nanoTime():end)-created)/1000000);
            if(end!=0 && result) {
                if(error!=null)m.put("reason",error);
                if(output!=null)m.put("result",output);
            }
            return m;
        }
    }

    private long next=1;
    private final Map<Long,Task> tasks=new LinkedHashMap<>();
    void prune(){
        for(var it=tasks.values().iterator();it.hasNext();)if(it.next().delivered)it.remove();
    }
    Call detach(Call request) {
        while(tasks.size()>=24) {
            var old=tasks.values().stream().filter(t->t.ended!=0).findFirst().orElseThrow(()->new IllegalStateException("Too many jobs"));
            tasks.remove(old.id);
        }
        String type=request.name().equals("world")?str(request.args(),"op","world"):request.name();
        var task=new Task(next++,type);
        tasks.put(task.id,task);
        var future=new CompletableFuture<Object>();
        future.whenComplete((v,e)->{
            if(e!=null)task.error=e.toString();
            else if(v instanceof Map<?,?> m && m.get("error") instanceof String err)task.error=err;
            else task.output=v;
            task.ended=System.nanoTime();
            task.completion.countDown();
        });
        return new Call(request.name(),request.args(),future,Long.MAX_VALUE,task);
    }

    void cancelTraces() {
        for(var t:tasks.values()) if(t.name.equals("trace")&&t.ended==0)t.cancel=true;
    }
    void reset() {
        for(var t:tasks.values()){
            t.cancel=true;
            t.completion.countDown();
        }
        tasks.clear();
    }
    Object manage(JsonObject args) {
        String op=str(args,"op","list");
        if(op.equals("list"))return tasks.values().stream().map(t->t.info(false)).toList();
        var task=tasks.get(args.get("job").getAsLong());
        check(task!=null,"Job not found in this session");
        if(task.ended==0) switch(op) {
            case "pause" -> task.paused=true;
            case "resume" -> task.paused=false;
            case "cancel" -> task.cancel=true;
        }
        return op.equals("status")?task:task.info(true);
    }
}
