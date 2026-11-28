package com.example.vibecodedpausemod;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraft.world.storage.WorldInfo;
import org.apache.logging.log4j.Logger;

@Mod(
    modid = VibeCodedPauseMod.MODID,
    name = VibeCodedPauseMod.NAME,
    version = VibeCodedPauseMod.VERSION,
    acceptableRemoteVersions = "*"
)
public class VibeCodedPauseMod {

    public static final String MODID = "vibecodedpausemod";
    public static final String NAME = "Vibe Coded Pause Mod";
    public static final String VERSION = "1.4.2";

    // 20 tickow = 1 sekunda -> 600 tickow = 30 sekund
    private static final int PAUSE_DELAY_TICKS = 600;

    private static Logger logger;
    private int emptyTicks = 0;
    private boolean isPaused = false;

    private static final class WorldStateSnapshot {
        final long worldTime;
        final boolean raining;
        final int rainTime;
        final boolean thundering;
        final int thunderTime;

        WorldStateSnapshot(WorldInfo info) {
            this.worldTime = info.getWorldTime();
            this.raining = info.isRaining();
            this.rainTime = info.getRainTime();
            this.thundering = info.isThundering();
            this.thunderTime = info.getThunderTime();
        }

        void applyTo(WorldInfo info) {
            info.setWorldTime(this.worldTime);
            info.setRaining(this.raining);
            info.setRainTime(this.rainTime);
            info.setThundering(this.thundering);
            info.setThunderTime(this.thunderTime);
        }
    }

    private final Map<Integer, WorldStateSnapshot> frozenStates = new HashMap<Integer, WorldStateSnapshot>();

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        logger = event.getModLog();
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        FMLCommonHandler.instance().bus().register(this);
        logger.info("VibeCodedPause loaded - server will pause after " + (PAUSE_DELAY_TICKS / 20) + "s of being empty.");
    }

@SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return;
        }

        String playerName = event.player.getCommandSenderName();

        if ("MatiSob5090".equalsIgnoreCase(playerName)) {
            server.getCommandManager().executeCommand(server, "say Witam Prezesa " + playerName);
        } else if ("Swistak_SPK".equalsIgnoreCase(playerName)) {
            server.getCommandManager().executeCommand(server, "say Witaj Sasiedzie " + playerName);
        } else {
            server.getCommandManager().executeCommand(server, "say Welcome Back " + playerName);
        }

        if (emptyTicks > 0 || isPaused) {
            logger.info("Player " + playerName + " connected - server time and weather RESUMED.");
            emptyTicks = 0;
            isPaused = false;
            frozenStates.clear();
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }

        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return;
        }

        if (server.getCurrentPlayerCount() <= 0) {
            if (emptyTicks < PAUSE_DELAY_TICKS) {
                emptyTicks++;
                if (emptyTicks == 1) {
                    logger.info("Server is empty - pausing in " + (PAUSE_DELAY_TICKS / 20) + " seconds...");
                }
            } else if (!isPaused) {
                isPaused = true;
                logger.info("Delay elapsed - server time and weather PAUSED.");
            }
        } else {
            // Zabezpieczenie na wypadek, gdyby gracz byl juz na serwerze przed odpaleniem eventu logowania
            emptyTicks = 0;
            isPaused = false;
            frozenStates.clear();
        }
    }

    @SubscribeEvent
    public void onWorldTick(TickEvent.WorldTickEvent event) {
        if (event.side != Side.SERVER || event.phase != TickEvent.Phase.START) {
            return;
        }
        if (!(event.world instanceof WorldServer)) {
            return;
        }

        WorldServer worldServer = (WorldServer) event.world;
        WorldInfo info = worldServer.getWorldInfo();
        int dimId = worldServer.provider.dimensionId;

        if (isPaused) {
            if (!frozenStates.containsKey(dimId)) {
                frozenStates.put(dimId, new WorldStateSnapshot(info));
            }
            frozenStates.get(dimId).applyTo(info);
        }
    }
}