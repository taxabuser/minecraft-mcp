package dev.minecraftmcp;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import java.nio.file.*;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@EventBusSubscriber(modid="minecraftmcp")
public final class Smoke {
    static boolean started;
    static volatile long activeUntil;
    @SubscribeEvent public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("mcp_test_active")
            .then(Commands.argument("seconds",IntegerArgumentType.integer(0,4000)).executes(ctx->{
                activeUntil=System.nanoTime()+IntegerArgumentType.getInteger(ctx,"seconds")*1_000_000_000L;
                return 1;
            })));
        event.getDispatcher().register(Commands.literal("mcp_test_gc").executes(ctx->{
            System.gc();
            return 1;
        }));
        event.getDispatcher().register(Commands.literal("mcp_test_chest")
            .then(Commands.argument("rows",IntegerArgumentType.integer(1,6)).executes(ctx->{
                int rows=IntegerArgumentType.getInteger(ctx,"rows");
                ctx.getSource().getPlayerOrException().openMenu(new SimpleMenuProvider((id,inv,user)->switch(rows){
                    case 1->ChestMenu.oneRow(id,inv);
                    case 2->ChestMenu.twoRows(id,inv);
                    case 3->ChestMenu.threeRows(id,inv);
                    case 4->ChestMenu.fourRows(id,inv);
                    case 5->ChestMenu.fiveRows(id,inv);
                    default->ChestMenu.sixRows(id,inv);
                },Component.literal("MCP menu test")));
                return 1;
            })));
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance();
        if(System.nanoTime()<activeUntil)mc.getFramerateLimitTracker().onInputReceived();
        if (!started && mc.screen instanceof TitleScreen title && mc.getOverlay()==null) {
            started=true;
            var id="MCP-Test-"+System.currentTimeMillis();
            var settings=new LevelSettings(id,GameType.CREATIVE,LevelSettings.DifficultySettings.DEFAULT,true,WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(id,settings,new WorldOptions(1337L,false,false),WorldPresets::createNormalWorldDimensions,title);
        }
        if (Files.exists(Path.of("mcp-smoke-stop"))) mc.stop();
    }
}
