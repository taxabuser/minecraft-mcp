package dev.minecraftmcp;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.*;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.gui.screens.inventory.*;
import net.minecraft.client.input.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.phys.*;
import net.minecraft.network.protocol.game.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.crafting.display.RecipeDisplayId;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Controls {
    private Call active;
    private JsonArray steps;
    private Program program;
    private int totalSteps;
    private int index, remaining;
    private Object owner;
    private boolean suspended;
    private final Set<KeyMapping> held=new HashSet<>();

    boolean busy(){return active!=null;}
    void start(Minecraft mc,Call c) {
        check(active==null,"Another action batch is running");
        index=remaining=0;
        if(c.args().has("program")){
            program=new Program(c.args().getAsJsonObject("program"));
            totalSteps=program.max;
        }else{
            program=null;
            steps=c.args().getAsJsonArray("steps");
            check(steps.size()>0 && steps.size()<=10000,"Use 1..10000 steps");
            int total=0;
            for(var el:steps)total+=num(el.getAsJsonObject(),"ticks",1,1,72000);
            check(c.task()!=null || total<=240,"Use background for >240 ticks");
            totalSteps=steps.size();
        }
        c.progress(0,totalSteps);
        active=c;
        owner=mc.player;

        tick(mc);
    }

    private void release() {
        for (var key:held) key.isDown=false;
        held.clear(); suspended=false;
    }
    void stop(String reason) {
        release();
        if (active!=null) {
            if (reason!=null) {
                Freshness.wrote();
                active.fail("Step "+index+": "+reason);
            }
            active=null; owner=null; steps=null; program=null;
        }
    }

    void tick(Minecraft mc) {
        if (active==null) return;
        try {
            mc.lastActiveTime=net.minecraft.util.Util.getMillis();
            if (active.task()!=null && active.task().cancel) {stop("Cancelled");return;}
            check(!active.expired() && owner==mc.player,"Expired or player changed");
            if (active.paused()) {
                if (!suspended) { for(var key:held)key.isDown=false; suspended=true; }
                return;
            }
            if (suspended) {for(var key:held)key.isDown=true; suspended=false;}
            if (!held.isEmpty() && mc.screen!=null) release();
            if (--remaining>0) return;
            release();
            active.progress(index,totalSteps);
            JsonObject step=program!=null?program.next(mc):index<totalSteps?steps.get(index).getAsJsonObject():null;
            if(step==null && program!=null && !program.done())return;
            if(step==null){
                active.progress(index,index);
                var reply=new LinkedHashMap<String,Object>();
                reply.put("steps",index);
                if(program!=null&&!program.variables().isEmpty())reply.put("vars",program.variables());
                reply.put("pos",View.vec(mc.player.position()));
                reply.put("tick",mc.level.getGameTime());
                var after=str(active.args(),"after","");
                if (!after.isEmpty()) {
                    check(Set.of("state","inventory","screen","entities").contains(after),"Invalid after field");
                    reply.put(after,View.read(mc,after,new JsonObject()));
                }
                Freshness.wrote();
                active.result().complete(reply);
                stop(null);
                return;
            }
            check(++index<=totalSteps,"Program exceeded step limit");
            remaining=num(step,"ticks",1,1,72000);
            action(mc,step);
        } catch (Exception e) { stop(e.toString()); }
    }

    private void press(KeyMapping k) {
        check(k!=null,"Unknown binding");
        if (!k.isDown) { held.add(k);k.isDown=true; }
        k.clickCount++;
    }

    private static double number(JsonObject a,String key,double def) {
        double n=a.has(key)?a.get(key).getAsDouble():def;
        check(Double.isFinite(n) && Math.abs(n)<=30000000,"Invalid "+key);
        return n;
    }

    private void action(Minecraft mc,JsonObject a) {
        var p=mc.player;
        var o=mc.options;
        var menu=p.containerMenu;
        var op=str(a,"op","");
        if (a.has("menu")) check(menu.containerId==a.get("menu").getAsInt(),"Menu changed");
        if (a.has("revision")) check(menu.getStateId()==a.get("revision").getAsInt(),"Inventory changed");
        if (op.equals("wait")) return;
        if (op.equals("resume")) {
            if (mc.screen instanceof PauseScreen) mc.setScreen(null);
            return;
        }
        if (op.equals("respawn")) {
            check(p.isDeadOrDying(),"Player is alive");
            p.respawn();return;
        }
        check(!mc.isPaused() || !(mc.screen instanceof PauseScreen),"Use resume first");
        switch(op) {
            case "bind" -> {
                check(mc.screen==null && mc.getOverlay()==null,"Close the screen first");
                var k=KeyMapping.get(str(a,"binding",""));
                check(k!=null && !k.getCategory().equals(KeyMapping.Category.DEBUG),"Unknown or debug binding");
                press(k);
            }
            case "pause" -> mc.pauseGame(false);
            case "look","look_at" -> {
                double yaw=number(a,"yaw",p.getYRot()), pitch=number(a,"pitch",p.getXRot());
                if (op.equals("look_at")) {
                    Vec3 target;
                    if (a.has("entity")) {
                        var e=mc.level.getEntity(a.get("entity").getAsInt());
                        check(e!=null,"Entity not loaded");
                        target=e.getEyePosition();
                    } else {
                        var v=a.getAsJsonArray("pos");
                        target=new Vec3(v.get(0).getAsDouble(),v.get(1).getAsDouble(),v.get(2).getAsDouble());
                        if (flag(a,"center")) target=target.add(0.5,0.5,0.5);
                    }
                    var d=target.subtract(p.getEyePosition());
                    check(Double.isFinite(d.lengthSqr()) && d.lengthSqr()>0,"Invalid target");
                    yaw=Math.toDegrees(Math.atan2(-d.x,d.z));
                    pitch=-Math.toDegrees(Math.atan2(d.y,d.horizontalDistance()));
                }
                p.setYRot((float)(yaw%360));p.setXRot((float)Math.clamp(pitch,-90,90));
                p.setYHeadRot(p.getYRot());
                p.setOldRot();
            }
            case "equip","move_stack","split","merge" -> {
                check(!(mc.screen instanceof CreativeModeInventoryScreen)&&menu.getCarried().isEmpty(),"Close creative menu and clear cursor");
                int src=-1;
                if(a.has("item")) {
                    String item=View.id(a.get("item").getAsString());
                    for(int i=0;i<menu.slots.size();i++) {
                        var slot=menu.getSlot(i);
                        if(slot.hasItem()&&View.id(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(slot.getItem().getItem())).equals(item)
                            && (slot.container==p.getInventory() || !op.equals("equip"))) {src=i;break;}
                    }
                    check(src>=0,"Item not found");
                }else src=num(a,"slot",-1,0,menu.slots.size()-1);
                var from=menu.getSlot(src);
                check(from.hasItem() && from.mayPickup(p),"Source unavailable");
                if(op.equals("equip")) {
                    int hotbar=num(a,"dest",p.getInventory().getSelectedSlot(),0,8);
                    if(from.container!=p.getInventory()||from.getContainerSlot()!=hotbar)
                        mc.gameMode.handleContainerInput(menu.containerId,src,hotbar,ContainerInput.SWAP,p);
                    p.getInventory().setSelectedSlot(hotbar);
                    return;
                }
                int dst=num(a,"dest",-1,0,menu.slots.size()-1);
                var to=menu.getSlot(dst);
                var item=from.getItem();
                check(src!=dst&&to.mayPlace(item)&&from.mayPlace(item),"Invalid transfer");
                check(!to.hasItem()||net.minecraft.world.item.ItemStack.isSameItemSameComponents(item,to.getItem()),"Incompatible items");
                int room=to.getMaxStackSize(item)-to.getItem().getCount();
                check(room>0,"Destination full");
                mc.gameMode.handleContainerInput(menu.containerId,src,op.equals("split")?1:0,ContainerInput.PICKUP,p);
                mc.gameMode.handleContainerInput(menu.containerId,dst,0,ContainerInput.PICKUP,p);
                if(!menu.getCarried().isEmpty())mc.gameMode.handleContainerInput(menu.containerId,src,0,ContainerInput.PICKUP,p);
            }
            case "release_use" -> {if(p.isUsingItem())mc.gameMode.releaseUsingItem(p);}
            case "swing" -> p.swing(flag(a,"offhand")?net.minecraft.world.InteractionHand.OFF_HAND:net.minecraft.world.InteractionHand.MAIN_HAND);
            case "select" -> p.getInventory().setSelectedSlot(num(a,"slot",-1,0,8));
            case "drop" -> { check(mc.screen==null,"Close menu first");p.drop(flag(a,"all")); }
            case "move","keys","attack","mine","use","place","interact","pick","swap","inventory","perspective","jump","sneak","sprint" -> {
                check(mc.screen==null && mc.getOverlay()==null,"Close the current screen first");
                if (a.has("entity") || a.has("pos")) {
                    check(Set.of("attack","mine","use","place","interact","pick").contains(op),"Unexpected target");
                    var look=a.deepCopy();
                    look.addProperty("op","look_at");
                    if (a.has("face")) {
                        var dir=net.minecraft.core.Direction.byName(str(a,"face",""));
                        check(dir!=null && a.has("pos")&&!a.has("entity"),"Expected block and face");
                        var target=Vec3.atCenterOf(pos(a.get("pos"))).add(dir.getUnitVec3().scale(0.499));
                        if(a.has("offset")) {
                            var delta=CameraTools.point(a,"offset");
                            check(Math.max(Math.max(Math.abs(delta.x),Math.abs(delta.y)),Math.abs(delta.z))<0.5
                                && delta.dot(dir.getUnitVec3())==0,"Offset must be tangent to face, each < 0.5");
                            target=target.add(delta);
                        }
                        look.addProperty("center",false);look.add("pos",JSON.toJsonTree(View.vec(target)));
                    } else if (!look.has("center")) look.addProperty("center",true);
                    action(mc,look);
                    var hit=p.raycastHitResult(1f,p);
                    if (a.has("entity"))
                        check(hit instanceof EntityHitResult e && e.getEntity().getId()==a.get("entity").getAsInt(),"Entity out of reach or obstructed");
                    else check(hit instanceof BlockHitResult b && b.getType()==HitResult.Type.BLOCK && b.getBlockPos().equals(pos(a.get("pos"))),"Block out of reach or obstructed");
                }
                if(a.has("face")) {
                    var hit=p.raycastHitResult(1f,p);
                    check(hit instanceof BlockHitResult b&&b.getType()==HitResult.Type.BLOCK&&b.getDirection().getName().equals(str(a,"face","")),"Wrong face");
                }
                if(flag(a,"offhand")) {
                    check(Set.of("use","place","interact").contains(op),"Offhand supports item use");
                    var hand=net.minecraft.world.InteractionHand.OFF_HAND;
                    var hit=p.raycastHitResult(1f,p);
                    var result=hit instanceof BlockHitResult b && b.getType()==HitResult.Type.BLOCK
                        ?mc.gameMode.useItemOn(p,hand,b):hit instanceof EntityHitResult ent
                        ?mc.gameMode.interact(p,ent.getEntity(),ent,hand):mc.gameMode.useItem(p,hand);
                    if(result.consumesAction())p.swing(hand);
                    return;
                }
                var names=new ArrayList<String>();
                if (a.has("keys")) for (var k:a.getAsJsonArray("keys")) names.add(k.getAsString());
                if (!op.equals("keys") && !op.equals("move")) names.add(op);
                if (op.equals("move") && names.isEmpty()) names.add("forward");
                check(!names.isEmpty() && names.size()<=12,"Expected 1..12 keys");
                var bindings=new LinkedHashSet<KeyMapping>();
                for (String name:names) bindings.add(switch(name) {
                    case "forward" -> o.keyUp;
                    case "back" -> o.keyDown;
                    case "left" -> o.keyLeft;
                    case "right" -> o.keyRight;
                    case "jump" -> o.keyJump;
                    case "sneak" -> o.keyShift;
                    case "sprint" -> o.keySprint;
                    case "attack","mine" -> o.keyAttack;
                    case "use","place","interact" -> o.keyUse;
                    case "pick" -> o.keyPickItem;
                    case "swap" -> o.keySwapOffhand;
                    case "inventory" -> o.keyInventory;
                    case "perspective" -> o.keyTogglePerspective;
                    case "advancements" -> o.keyAdvancements;
                    case "player_list" -> o.keyPlayerList;
                    case "smooth_camera" -> o.keySmoothCamera;
                    default -> throw new IllegalArgumentException("Unknown key: "+name);
                });
                bindings.forEach(this::press);
            }
            case "close" -> {
                if (mc.screen!=null) {
                    check(mc.screen.shouldCloseOnEsc(),"Cannot close this screen");
                    mc.screen.onClose();
                } else if (menu!=p.inventoryMenu) p.closeContainer();
            }
            case "slot" -> {
                check(!(mc.screen instanceof CreativeModeInventoryScreen),"Close creative menu for player slots, or use ui");
                int slot=num(a,"slot",-1,0,menu.slots.size()-1);
                var type=ContainerInput.valueOf(str(a,"mode","pickup").toUpperCase(Locale.ROOT));
                check(type!=ContainerInput.QUICK_CRAFT,"Use pickup for crafting");
                int button=num(a,"button",type==ContainerInput.CLONE?2:0,0,40);
                check(type==ContainerInput.SWAP ? button<=8 || button==40 : type==ContainerInput.CLONE ? button==2 : button<=1,"Invalid slot button");
                mc.gameMode.handleContainerInput(menu.containerId,slot,button,type,p);
            }
            case "rename" -> {
                check(menu instanceof AnvilMenu&&a.has("text"),"Open an anvil and supply text");
                var text=str(a,"text","");
                check(text.length()<=50&&text.chars().noneMatch(Character::isISOControl),"Use 0..50 printable characters");
                check(((AnvilMenu)menu).setItemName(text),"Name unchanged or rejected");
                p.connection.send(new ServerboundRenameItemPacket(text));
            }
            case "crafter" -> {
                int slot=num(a,"slot",-1,0,8);
                check(menu instanceof CrafterMenu&&a.has("enabled")&&!menu.getSlot(slot).hasItem(),"Open crafter with empty slot and supply enabled");
                boolean enabled=flag(a,"enabled");
                ((CrafterMenu)menu).setSlotState(slot,enabled);
                p.connection.send(new ServerboundContainerSlotStateChangedPacket(slot,menu.containerId,enabled));
            }
            case "book" -> {
                check(p.getMainHandItem().is(net.minecraft.world.item.Items.WRITABLE_BOOK),"Hold writable book");
                var pages=new ArrayList<String>();
                for(var el:a.getAsJsonArray("pages")){
                    var page=el.getAsString();check(page.length()<=1024,"Page too long");pages.add(page);
                }
                check(!pages.isEmpty()&&pages.size()<=100,"Use 1..100 pages");
                var title=str(a,"title","");
                check(!a.has("title")||(!title.isBlank()&&title.length()<=16),"Signing requires a 1..16 character title");
                p.connection.send(new ServerboundEditBookPacket(p.getInventory().getSelectedSlot(),pages,
                    a.has("title")?Optional.of(title):Optional.empty()));
            }
            case "beacon" -> {
                check(menu instanceof BeaconMenu b&&b.hasPayment(),"Open a funded beacon");
                var primary=BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(str(a,"primary",""))).orElseThrow();
                Optional<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>> secondary=Optional.empty();
                if(a.has("secondary"))secondary=Optional.of(BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(str(a,"secondary",""))).orElseThrow());
                var levels=((BeaconMenu)menu).getLevels();
                var tiers=net.minecraft.world.level.block.entity.BeaconBlockEntity.BEACON_EFFECTS;
                check(tiers.stream().limit(Math.min(levels,3)).anyMatch(tier->tier.contains(primary)),"Primary unavailable");
                if(secondary.isPresent())check(levels==4&&(secondary.get().equals(primary)||tiers.get(3).contains(secondary.get())),"Secondary unavailable");
                p.connection.send(new ServerboundSetBeaconPacket(Optional.of(primary),secondary));
            }
            case "button" -> {
                int button=num(a,"button",-1,0,32767);
                check(menu!=p.inventoryMenu && !(mc.screen instanceof CreativeModeInventoryScreen),"Open a container");
                check(menu.clickMenuButton(p,button),"Button rejected");
                mc.gameMode.handleInventoryButtonClick(menu.containerId,button);
            }
            case "trade" -> {
                check(menu instanceof MerchantMenu,"Open a merchant");
                var m=(MerchantMenu)menu;
                int trade=num(a,"index",-1,0,m.getOffers().size()-1);
                m.setSelectionHint(trade);m.tryMoveItems(trade);
                p.connection.send(new ServerboundSelectTradePacket(trade));
            }
            case "recipe" -> {
                check(menu instanceof RecipeBookMenu,"Open a recipe menu");
                int n=num(a,"index",-1,0,Integer.MAX_VALUE);
                var id=new RecipeDisplayId(n);
                check(p.getRecipeBook().getCollections().stream().flatMap(g->g.getRecipes().stream()).anyMatch(r->r.id().equals(id)),"Unknown recipe");
                mc.gameMode.handlePlaceRecipe(menu.containerId,id,flag(a,"all"));
            }
            case "command" -> {
                var server=mc.getSingleplayerServer();
                check(server!=null && !server.isPublished(),"Commands require private singleplayer");
                String cmd=str(a,"text","").strip();
                if (cmd.startsWith("/")) cmd=cmd.substring(1);
                check(!cmd.isEmpty() && cmd.length()<=2048 && cmd.chars().noneMatch(Character::isISOControl),"Invalid command");
                String root=cmd.split(" ",2)[0];
                check(p.connection.getCommands().getRoot().getChild(root)!=null,"Command unavailable, check permissions");
                p.connection.sendCommand(cmd);
            }
            case "ui" -> ui(mc,a);
            default -> throw new IllegalArgumentException("Unknown action: "+op);
        }
    }

    private void ui(Minecraft mc,JsonObject a) {
        var s=mc.screen;
        check(s instanceof AbstractContainerScreen<?> || s instanceof AbstractSignEditScreen || s instanceof BookEditScreen
            || s instanceof BookSignScreen || s instanceof AbstractCommandBlockEditScreen || s instanceof StructureBlockEditScreen
            || s instanceof JigsawBlockEditScreen,"Expected an in-game editor or container");
        double x=number(a,"x",0),y=number(a,"y",0);
        check(x>=0&&y>=0&&x<s.width&&y<s.height,"Outside GUI");
        switch(str(a,"mode","click")) {
            case "click","drag" -> {
                var info=new MouseButtonInfo(num(a,"button",0,0,2),0);
                var event=new MouseButtonEvent(x,y,info);
                s.mouseClicked(event,false);
                if ("drag".equals(str(a,"mode","")) && mc.screen==s) {
                    double tx=number(a,"toX",x),ty=number(a,"toY",y);
                    event=new MouseButtonEvent(tx,ty,info);
                    s.mouseDragged(event,tx-x,ty-y);
                }
                if(mc.screen==s) s.mouseReleased(event);
            }
            case "scroll" -> s.mouseScrolled(x,y,0,num(a,"amount",1,-32,32));
            case "text" -> str(a,"text","").codePoints().limit(256).filter(cp->!Character.isISOControl(cp))
                .forEach(cp->{ if (mc.screen==s) s.charTyped(new CharacterEvent(cp)); });
            case "key" -> {
                var key=new KeyEvent(num(a,"key",-1,32,348),0,0);
                s.keyPressed(key);
                if (mc.screen==s) s.keyReleased(key);
            }
            default -> throw new IllegalArgumentException("Unsupported UI mode");
        }
    }
}
