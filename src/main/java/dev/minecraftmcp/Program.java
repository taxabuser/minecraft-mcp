package dev.minecraftmcp;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Program {
    private static final class Frame {
        final JsonArray body;
        int pc,loops;
        Frame(JsonArray body,int loops){this.body=body;this.loops=loops;}
    }
    private final Deque<Frame> stack=new ArrayDeque<>();
    private final Map<String,Double> vars=new LinkedHashMap<>();
    private int instructions;
    final int max;
    Program(JsonObject program){
        max=num(program,"steps",-1,0,10000);
        stack.push(new Frame(program.getAsJsonArray("code"),1));
    }
    Map<String,Double> variables(){return Map.copyOf(vars);}
    private double read(Minecraft mc,JsonElement value){
        double n;
        if(value.getAsJsonPrimitive().isNumber())n=value.getAsDouble();
        else {
            var p=mc.player;
            String name=value.getAsString().substring(1);
            n=switch(name) {
                case "hp"->p.getHealth();case "hunger"->p.getFoodData().getFoodLevel();
                case "air"->p.getAirSupply();case "xp"->p.experienceLevel;
                case "x"->p.getX();case "y"->p.getY();case "z"->p.getZ();
                case "pitch"->p.getXRot();case "yaw"->p.getYRot();
                case "count"->p.getMainHandItem().getCount();
                case "selected"->p.getInventory().getSelectedSlot();
                case "tick"->mc.level.getGameTime();
                case "paused"->mc.isPaused()?1:0;case "ground"->p.onGround()?1:0;
                case "flying"->p.getAbilities().flying?1:0;case "using"->p.isUsingItem()?1:0;
                default->{check(vars.containsKey(name),"Unset variable "+name);yield vars.get(name);}
            };
        }
        check(Double.isFinite(n)&&Math.abs(n)<=1e12,"Numeric limit");
        return n;
    }
    private boolean test(Minecraft mc,JsonArray condition){
        double a=read(mc,condition.get(0)),b=read(mc,condition.get(2));
        return switch(condition.get(1).getAsString()){
            case "=="->a==b;case "!="->a!=b;case "<"->a<b;case ">"->a>b;
            case "<="->a<=b;case ">="->a>=b;
            default->throw new IllegalArgumentException("Invalid comparison");
        };
    }
    boolean done(){return stack.isEmpty();}
    JsonObject next(Minecraft mc) {
        for(int budget=0;budget<256&&!stack.isEmpty();budget++){
            Frame f=stack.peek();
            if(f.pc==f.body.size()){
                if(--f.loops==0)stack.pop();else f.pc=0;
                continue;
            }
            check(++instructions<=40000&&stack.size()<=9,"Program budget exceeded");
            JsonObject inst=f.body.get(f.pc++).getAsJsonObject();
            if(inst.has("repeat")){
                stack.push(new Frame(inst.getAsJsonArray("body"),num(inst,"repeat",-1,1,10000)));
            }else if(inst.has("test")){
                stack.push(new Frame(inst.getAsJsonArray(test(mc,inst.getAsJsonArray("test"))?"yes":"no"),1));
            }else if(inst.has("let")||inst.has("add")){
                String k=inst.get(inst.has("let")?"let":"add").getAsString();
                check(!inst.has("add")||vars.containsKey(k),"Unset variable "+k);
                double v=read(mc,inst.get("value"))+(inst.has("add")?vars.get(k):0);
                check(Math.abs(v)<=1e12,"Variable overflow");
                vars.put(k,v);
            }else{
                var action=inst.deepCopy();
                for(var key:List.of("ticks","yaw","pitch","slot","dest","index","button"))
                    if(inst.has(key))action.addProperty(key,read(mc,inst.get(key)));
                if(inst.has("pos")){
                    var pos=new JsonArray();
                    for(var el:inst.getAsJsonArray("pos"))pos.add(read(mc,el));
                    action.add("pos",pos);
                }
                if(str(action,"op","").equals("turn")){
                    action.addProperty("op","look");
                    action.addProperty("yaw",mc.player.getYRot()+action.get("yaw").getAsDouble());
                    action.addProperty("pitch",mc.player.getXRot()+action.get("pitch").getAsDouble());
                }
                return action;
            }
        }
        return null;
    }
}
