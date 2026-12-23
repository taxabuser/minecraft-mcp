package dev.minecraftmcp;

import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import static dev.minecraftmcp.MinecraftMcp.*;

final class GameCommand implements CommandSource {
    private final List<String> messages=new ArrayList<>();
    private int successes, failures;
    private long result;

    public void sendSystemMessage(Component msg) {
        if (messages.size()<12) {
            String s=msg.getString();
            messages.add(s.substring(0,Math.min(1024,s.length())));
        }
    }
    public boolean acceptsSuccess() { return true; }
    public boolean acceptsFailure() { return true; }
    public boolean shouldInformAdmins() { return false; }

    static void run(Minecraft mc, Call c) {
        var server=mc.getSingleplayerServer();
        check(server!=null && !server.isPublished(),"Private singleplayer only");
        var uuid=mc.player.getUUID();
        String text=str(c.args(),"text","").strip();
        check(!text.isEmpty() && text.length()<=2048 && text.chars().noneMatch(Character::isISOControl),"Invalid command");
        server.execute(()->{
            if (c.expired()) return;
            try {
                var player=server.getPlayerList().getPlayer(uuid);
                check(player!=null && !server.isPublished(),"Player disconnected or LAN enabled");
                var reply=new GameCommand();
                var source=player.createCommandSourceStack().withSource(reply).withCallback((success,n)->{
                    if (success) { reply.successes++;reply.result+=n; }
                    else reply.failures++;
                });
                try{server.getCommands().performPrefixedCommand(source,text);}
                finally{Freshness.wrote();}
                var info=Map.of("successes",reply.successes,"failures",reply.failures,
                    "result",reply.result,"messages",List.copyOf(reply.messages));
                if (reply.successes==0 && (reply.failures>0 || !reply.messages.isEmpty())) c.fail(JSON.toJson(info));
                else c.result().complete(info);
            } catch (Exception ex) { c.fail(ex.toString()); }
        });
    }
}
