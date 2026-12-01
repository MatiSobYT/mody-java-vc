package com.example.vcstatsmod;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.entity.monster.IMob;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.WorldSavedData;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.oredict.OreDictionary;
import org.apache.logging.log4j.Logger;

@Mod(
    modid = VCStatsMod.MODID,
    name = VCStatsMod.NAME,
    version = VCStatsMod.VERSION,
    acceptableRemoteVersions = "*"
)
public class VCStatsMod {

    public static final String MODID = "vcstatsmod";
    public static final String NAME = "VCStatsMod";
    public static final String VERSION = "1.1.1";

    private static final String DATA_NAME = "vcstats_data";
    private static final String TRIGGER_PREFIX = "bro give me stats about ";

    // Configurable delay (in server ticks; 20 ticks = ~1 second at 20 TPS) before sending stat replies
    private static final int CHAT_REPLY_DELAY_TICKS = 10;
    private static final int LINE_STAGGER_TICKS = 1;

    private static Logger logger;
    private int statsTickCounter = 0;

    // Transient per-session position cache for distance tracking
    private final Map<String, double[]> lastPositions = new HashMap<String, double[]>();

    // Queued chat lines waiting for their tick countdown in onServerTick
    private final List<PendingChatMessage> pendingMessages = new ArrayList<PendingChatMessage>();

    private static class PendingChatMessage {
        int remainingTicks;
        final String text;

        PendingChatMessage(int remainingTicks, String text) {
            this.remainingTicks = Math.max(0, remainingTicks);
            this.text = text;
        }
    }

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        logger = event.getModLog();
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance().bus().register(this);
        logger.info(NAME + " " + VERSION + " initialized (GTNH server-side stats tracker active, chat delay="
            + CHAT_REPLY_DELAY_TICKS + "t).");
    }

    // --- Event Tracking & Delayed Chat Flush ---

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }

        // Flush delayed chat messages every tick so short delays stay accurate
        flushPendingMessages();

        statsTickCounter++;
        if (statsTickCounter < 20) {
            return;
        }
        statsTickCounter = 0;

        StatsWorldData data = getStatsData();
        if (data == null) {
            return;
        }

        data.worldPlaySeconds++;

        MinecraftServer server = MinecraftServer.getServer();
        if (server != null && server.getConfigurationManager() != null) {
            @SuppressWarnings("unchecked")
            List<EntityPlayerMP> players = server.getConfigurationManager().playerEntityList;
            for (EntityPlayerMP player : players) {
                String name = player.getCommandSenderName();
                PlayerStats ps = data.getOrCreatePlayer(name);
                ps.playSeconds++;
                ps.visitedDimensions.add(player.dimension);
                data.worldVisitedDimensions.add(player.dimension);

                // Track horizontal distance traveled per second (ignoring teleports >= 100 blocks/s)
                String key = name.toLowerCase(Locale.ROOT);
                double[] prev = lastPositions.get(key);
                if (prev != null && (int) prev[0] == player.dimension) {
                    double dx = player.posX - prev[1];
                    double dz = player.posZ - prev[2];
                    double dist = Math.sqrt(dx * dx + dz * dz);
                    if (dist > 0.1 && dist < 100.0) {
                        long meters = Math.round(dist);
                        ps.blocksTraveled += meters;
                        data.worldBlocksTraveled += meters;
                    }
                }
                lastPositions.put(key, new double[]{player.dimension, player.posX, player.posZ});
            }
        }
        data.markDirty();
    }

    private void flushPendingMessages() {
        if (pendingMessages.isEmpty()) {
            return;
        }

        Iterator<PendingChatMessage> it = pendingMessages.iterator();
        while (it.hasNext()) {
            PendingChatMessage msg = it.next();
            if (msg.remainingTicks <= 0) {
                it.remove();
                broadcast(msg.text);
            } else {
                msg.remainingTicks--;
            }
        }
    }

    private void queueBroadcast(String text, int delayTicks) {
        pendingMessages.add(new PendingChatMessage(delayTicks, text));
    }

    private void queueStatBlock(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            int delay = CHAT_REPLY_DELAY_TICKS + (i * LINE_STAGGER_TICKS);
            queueBroadcast(lines.get(i), delay);
        }
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.player == null || event.player.worldObj.isRemote) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data != null) {
            PlayerStats ps = data.getOrCreatePlayer(event.player.getCommandSenderName());
            ps.joins++;
            ps.visitedDimensions.add(event.player.dimension);
            data.markDirty();
        }
    }

    @SubscribeEvent
    public void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.player != null) {
            lastPositions.remove(event.player.getCommandSenderName().toLowerCase(Locale.ROOT));
        }
    }

    @SubscribeEvent
    public void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.player == null || event.player.worldObj.isRemote) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data != null) {
            PlayerStats ps = data.getOrCreatePlayer(event.player.getCommandSenderName());
            ps.visitedDimensions.add(event.toDim);
            data.worldVisitedDimensions.add(event.toDim);
            lastPositions.remove(event.player.getCommandSenderName().toLowerCase(Locale.ROOT));
            data.markDirty();
        }
    }

    @SubscribeEvent
    public void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        if (event.player == null || event.player.worldObj.isRemote || event.crafting == null) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data != null) {
            int craftedCount = Math.max(1, event.crafting.stackSize);
            PlayerStats ps = data.getOrCreatePlayer(event.player.getCommandSenderName());
            ps.itemsCrafted += craftedCount;
            data.worldItemsCrafted += craftedCount;
            data.markDirty();
        }
    }

    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        if (event.world == null || event.world.isRemote || event.getPlayer() == null) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data != null) {
            data.worldBlocksBroken++;
            PlayerStats ps = data.getOrCreatePlayer(event.getPlayer().getCommandSenderName());
            ps.blocksBroken++;

            if (isOreBlock(event.block, event.blockMetadata)) {
                ps.oresMined++;
                data.worldOresMined++;
            }
            data.markDirty();
        }
    }

    @SubscribeEvent
    public void onBlockPlace(BlockEvent.PlaceEvent event) {
        if (event.world == null || event.world.isRemote || event.player == null || event.block == null) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data != null) {
            data.worldBlocksPlaced++;
            PlayerStats ps = data.getOrCreatePlayer(event.player.getCommandSenderName());
            ps.blocksPlaced++;

            String blockId = GameData.getBlockRegistry().getNameForObject(event.block);
            TileEntity te = event.world.getTileEntity(event.x, event.y, event.z);

            if (isGregTechBlockOrTile(blockId, te)) {
                ps.gtMachinesPlaced++;
                data.worldGtMachinesPlaced++;
            } else if (isTechAutomationBlock(blockId)) {
                ps.techBlocksPlaced++;
                data.worldTechBlocksPlaced++;
            }
            data.markDirty();
        }
    }

    @SubscribeEvent
    public void onItemPickup(EntityItemPickupEvent event) {
        if (event.entityPlayer == null || event.entityPlayer.worldObj.isRemote || event.item == null) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data != null && event.item.getEntityItem() != null) {
            int count = event.item.getEntityItem().stackSize;
            PlayerStats ps = data.getOrCreatePlayer(event.entityPlayer.getCommandSenderName());
            ps.itemsPickedUp += count;
            data.markDirty();
        }
    }

    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event) {
        if (event.entityLiving == null || event.entityLiving.worldObj.isRemote) {
            return;
        }
        StatsWorldData data = getStatsData();
        if (data == null) {
            return;
        }

        if (event.entityLiving instanceof EntityPlayer) {
            EntityPlayer victim = (EntityPlayer) event.entityLiving;
            data.worldPlayerDeaths++;
            PlayerStats victimStats = data.getOrCreatePlayer(victim.getCommandSenderName());
            victimStats.deaths++;
            data.markDirty();
        }

        if (event.source != null && event.source.getEntity() instanceof EntityPlayer) {
            EntityPlayer killer = (EntityPlayer) event.source.getEntity();
            PlayerStats killerStats = data.getOrCreatePlayer(killer.getCommandSenderName());
            if (event.entityLiving instanceof EntityPlayer) {
                killerStats.playerKills++;
            } else if (event.entityLiving instanceof IMob) {
                killerStats.mobKills++;
                data.worldMobsKilled++;
            }
            data.markDirty();
        }
    }

    // --- GTNH Classification Helpers ---

    private boolean isOreBlock(Block block, int meta) {
        if (block == null) {
            return false;
        }
        String regName = GameData.getBlockRegistry().getNameForObject(block);
        if (regName != null && (regName.startsWith("gregtech:gt.blockores") || regName.contains("ore"))) {
            return true;
        }
        ItemStack stack = new ItemStack(block, 1, meta);
        if (stack.getItem() != null) {
            int[] oreIds = OreDictionary.getOreIDs(stack);
            for (int id : oreIds) {
                String oreName = OreDictionary.getOreName(id);
                if (oreName != null && oreName.startsWith("ore")) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isGregTechBlockOrTile(String blockId, TileEntity te) {
        if (te != null) {
            String teClass = te.getClass().getName();
            if (teClass.startsWith("gregtech.") || teClass.startsWith("tectech.")
                || teClass.startsWith("bartworks.") || teClass.startsWith("goodgenerator.")
                || teClass.startsWith("gtnhlanth.") || teClass.startsWith("ggfab.")) {
                return true;
            }
        }
        if (blockId == null) {
            return false;
        }
        return blockId.startsWith("gregtech:")
            || blockId.startsWith("tectech:")
            || blockId.startsWith("bartworks:")
            || blockId.startsWith("GoodGenerator:")
            || blockId.startsWith("gtnhlanth:")
            || blockId.startsWith("ggfab:");
    }

    private boolean isTechAutomationBlock(String blockId) {
        if (blockId == null) {
            return false;
        }
        return blockId.startsWith("appliedenergistics2:")
            || blockId.startsWith("ae2fc:")
            || blockId.startsWith("EnderIO:")
            || blockId.startsWith("IC2:")
            || blockId.startsWith("LogisticsPipes:")
            || blockId.startsWith("StevesFactoryManager:")
            || blockId.startsWith("Galacticraft");
    }

    // --- Chat Command Listener ---

    @SubscribeEvent
    public void onServerChat(ServerChatEvent event) {
        if (event.message == null) {
            return;
        }

        String raw = event.message.trim();
        String lower = raw.toLowerCase(Locale.ROOT);

        if (!lower.startsWith(TRIGGER_PREFIX)) {
            return;
        }

        String target = raw.substring(TRIGGER_PREFIX.length()).trim();
        if (target.isEmpty()) {
            return;
        }

        StatsWorldData data = getStatsData();
        if (data == null) {
            return;
        }

        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return;
        }

        if ("the world".equalsIgnoreCase(target) || "world".equalsIgnoreCase(target)) {
            queueWorldStats(server, data);
        } else if ("top".equalsIgnoreCase(target) || "leaderboard".equalsIgnoreCase(target)) {
            queueLeaderboardStats(data);
        } else {
            queuePlayerStats(server, data, target);
        }
    }

    private void queueWorldStats(MinecraftServer server, StatsWorldData data) {
        WorldServer overworld = DimensionManager.getWorld(0);
        long worldDays = overworld != null ? (overworld.getWorldTime() / 24000L) : 0L;
        int loadedChunks = 0;
        int loadedEntities = 0;
        int activeDims = 0;
        if (server.worldServers != null) {
            for (WorldServer ws : server.worldServers) {
                if (ws != null) {
                    activeDims++;
                    loadedChunks += ws.getChunkProvider().getLoadedChunkCount();
                    loadedEntities += ws.loadedEntityList.size();
                }
            }
        }

        List<String> lines = new ArrayList<String>();
        lines.add(EnumChatFormatting.GOLD + "========== [ GTNH World Stats ] ==========");
        lines.add(EnumChatFormatting.YELLOW + "In-Game Days Passed: " + EnumChatFormatting.WHITE + worldDays
            + EnumChatFormatting.GRAY + " (Active Dims: " + activeDims + " / Explored: " + data.worldVisitedDimensions.size() + ")");
        lines.add(EnumChatFormatting.YELLOW + "Tracked Server Time: " + EnumChatFormatting.WHITE + formatDuration(data.worldPlaySeconds));
        lines.add(EnumChatFormatting.YELLOW + "Unique Players Tracked: " + EnumChatFormatting.WHITE + data.players.size());
        lines.add(EnumChatFormatting.YELLOW + "Blocks Broken / Placed: " + EnumChatFormatting.WHITE + data.worldBlocksBroken + " / " + data.worldBlocksPlaced);
        lines.add(EnumChatFormatting.YELLOW + "Ores Mined / Items Crafted: " + EnumChatFormatting.WHITE + data.worldOresMined + " / " + data.worldItemsCrafted);
        lines.add(EnumChatFormatting.YELLOW + "GT Machines / Tech Placed: " + EnumChatFormatting.WHITE + data.worldGtMachinesPlaced + " / " + data.worldTechBlocksPlaced);
        lines.add(EnumChatFormatting.YELLOW + "Mobs Killed / Player Deaths: " + EnumChatFormatting.WHITE + data.worldMobsKilled + " / " + data.worldPlayerDeaths);
        lines.add(EnumChatFormatting.YELLOW + "Loaded: " + EnumChatFormatting.WHITE + loadedChunks + " chunks, " + loadedEntities + " entities");
        lines.add(EnumChatFormatting.GOLD + "==========================================");
        queueStatBlock(lines);
    }

    private void queuePlayerStats(MinecraftServer server, StatsWorldData data, String targetNick) {
        PlayerStats ps = data.findPlayerIgnoreCase(targetNick);
        List<String> lines = new ArrayList<String>();
        if (ps == null) {
            lines.add(EnumChatFormatting.RED + "[Stats] No recorded stats found for player: " + EnumChatFormatting.WHITE + targetNick);
            queueStatBlock(lines);
            return;
        }

        EntityPlayerMP onlinePlayer = server.getConfigurationManager().func_152612_a(ps.name);
        String status = (onlinePlayer != null)
            ? (EnumChatFormatting.GREEN + "ONLINE (Dim " + onlinePlayer.dimension + ")")
            : (EnumChatFormatting.GRAY + "OFFLINE");

        lines.add(EnumChatFormatting.AQUA + "====== [ GTNH Stats: " + ps.name + " ] ======");
        lines.add(EnumChatFormatting.YELLOW + "Status: " + status);
        lines.add(EnumChatFormatting.YELLOW + "Playtime: " + EnumChatFormatting.WHITE + formatDuration(ps.playSeconds)
            + EnumChatFormatting.GRAY + " (Joins: " + ps.joins + ")");
        lines.add(EnumChatFormatting.YELLOW + "Distance / Dims Visited: " + EnumChatFormatting.WHITE + formatDistance(ps.blocksTraveled)
            + EnumChatFormatting.GRAY + " (" + ps.visitedDimensions.size() + " dims)");
        lines.add(EnumChatFormatting.YELLOW + "Blocks Broken / Placed: " + EnumChatFormatting.WHITE + ps.blocksBroken + " / " + ps.blocksPlaced);
        lines.add(EnumChatFormatting.YELLOW + "Ores Mined / Crafted: " + EnumChatFormatting.WHITE + ps.oresMined + " / " + ps.itemsCrafted);
        lines.add(EnumChatFormatting.YELLOW + "GT Machines / Tech Placed: " + EnumChatFormatting.WHITE + ps.gtMachinesPlaced + " / " + ps.techBlocksPlaced);
        lines.add(EnumChatFormatting.YELLOW + "Mob Kills / PvP / Deaths: " + EnumChatFormatting.WHITE + ps.mobKills + " / " + ps.playerKills + " / " + ps.deaths);
        lines.add(EnumChatFormatting.YELLOW + "Items Picked Up: " + EnumChatFormatting.WHITE + ps.itemsPickedUp);
        lines.add(EnumChatFormatting.AQUA + "=========================================");
        queueStatBlock(lines);
    }

    private void queueLeaderboardStats(StatsWorldData data) {
        List<String> lines = new ArrayList<String>();
        if (data.players.isEmpty()) {
            lines.add(EnumChatFormatting.RED + "[Stats] No player data recorded yet.");
            queueStatBlock(lines);
            return;
        }

        PlayerStats topTime = null;
        PlayerStats topOres = null;
        PlayerStats topGt = null;
        PlayerStats topKills = null;

        for (PlayerStats ps : data.players.values()) {
            if (topTime == null || ps.playSeconds > topTime.playSeconds) topTime = ps;
            if (topOres == null || ps.oresMined > topOres.oresMined) topOres = ps;
            if (topGt == null || ps.gtMachinesPlaced > topGt.gtMachinesPlaced) topGt = ps;
            if (topKills == null || ps.mobKills > topKills.mobKills) topKills = ps;
        }

        lines.add(EnumChatFormatting.LIGHT_PURPLE + "======= [ GTNH Server Leaders ] =======");
        lines.add(EnumChatFormatting.YELLOW + "Most Playtime: " + EnumChatFormatting.WHITE + topTime.name + " (" + formatDuration(topTime.playSeconds) + ")");
        lines.add(EnumChatFormatting.YELLOW + "Most Ores Mined: " + EnumChatFormatting.WHITE + topOres.name + " (" + topOres.oresMined + ")");
        lines.add(EnumChatFormatting.YELLOW + "Most GT Machines Placed: " + EnumChatFormatting.WHITE + topGt.name + " (" + topGt.gtMachinesPlaced + ")");
        lines.add(EnumChatFormatting.YELLOW + "Most Mob Kills: " + EnumChatFormatting.WHITE + topKills.name + " (" + topKills.mobKills + ")");
        lines.add(EnumChatFormatting.LIGHT_PURPLE + "=======================================");
        queueStatBlock(lines);
    }

    private void broadcast(String text) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server != null && server.getConfigurationManager() != null) {
            server.getConfigurationManager().sendChatMsg(new ChatComponentText(text));
        }
    }

    private static String formatDuration(long totalSeconds) {
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        return String.format("%dh %dm %ds", hours, minutes, seconds);
    }

    private static String formatDistance(long blocks) {
        if (blocks >= 1000L) {
            return String.format(Locale.US, "%.2f km", blocks / 1000.0);
        }
        return blocks + " m";
    }

    private static StatsWorldData getStatsData() {
        WorldServer overworld = DimensionManager.getWorld(0);
        if (overworld == null) {
            return null;
        }
        StatsWorldData data = (StatsWorldData) overworld.loadItemData(StatsWorldData.class, DATA_NAME);
        if (data == null) {
            data = new StatsWorldData(DATA_NAME);
            overworld.setItemData(DATA_NAME, data);
        }
        return data;
    }

    // --- Persistent WorldSavedData & Player Model ---

    public static class PlayerStats {
        public String name;
        public long playSeconds;
        public int joins;
        public long blocksBroken;
        public long blocksPlaced;
        public long oresMined;
        public long itemsCrafted;
        public long gtMachinesPlaced;
        public long techBlocksPlaced;
        public long blocksTraveled;
        public long mobKills;
        public int playerKills;
        public int deaths;
        public long itemsPickedUp;
        public final Set<Integer> visitedDimensions = new HashSet<Integer>();

        public PlayerStats(String name) {
            this.name = name;
        }
    }

    public static class StatsWorldData extends WorldSavedData {

        public long worldPlaySeconds = 0L;
        public long worldBlocksBroken = 0L;
        public long worldBlocksPlaced = 0L;
        public long worldOresMined = 0L;
        public long worldItemsCrafted = 0L;
        public long worldGtMachinesPlaced = 0L;
        public long worldTechBlocksPlaced = 0L;
        public long worldBlocksTraveled = 0L;
        public long worldMobsKilled = 0L;
        public long worldPlayerDeaths = 0L;
        public final Set<Integer> worldVisitedDimensions = new HashSet<Integer>();

        public final Map<String, PlayerStats> players = new HashMap<String, PlayerStats>();

        public StatsWorldData(String name) {
            super(name);
        }

        public PlayerStats getOrCreatePlayer(String name) {
            String key = name.toLowerCase(Locale.ROOT);
            PlayerStats ps = players.get(key);
            if (ps == null) {
                ps = new PlayerStats(name);
                players.put(key, ps);
            } else {
                ps.name = name;
            }
            return ps;
        }

        public PlayerStats findPlayerIgnoreCase(String name) {
            return players.get(name.toLowerCase(Locale.ROOT));
        }

        private static int[] toIntArray(Set<Integer> set) {
            int[] arr = new int[set.size()];
            int idx = 0;
            for (Integer val : set) {
                arr[idx++] = val.intValue();
            }
            return arr;
        }

        private static void loadIntSet(int[] arr, Set<Integer> target) {
            target.clear();
            if (arr != null) {
                for (int v : arr) {
                    target.add(v);
                }
            }
        }

        @Override
        public void readFromNBT(NBTTagCompound nbt) {
            worldPlaySeconds = nbt.getLong("worldPlaySeconds");
            worldBlocksBroken = nbt.getLong("worldBlocksBroken");
            worldBlocksPlaced = nbt.getLong("worldBlocksPlaced");
            worldOresMined = nbt.getLong("worldOresMined");
            worldItemsCrafted = nbt.getLong("worldItemsCrafted");
            worldGtMachinesPlaced = nbt.getLong("worldGtMachinesPlaced");
            worldTechBlocksPlaced = nbt.getLong("worldTechBlocksPlaced");
            worldBlocksTraveled = nbt.getLong("worldBlocksTraveled");
            worldMobsKilled = nbt.getLong("worldMobsKilled");
            worldPlayerDeaths = nbt.getLong("worldPlayerDeaths");
            loadIntSet(nbt.getIntArray("worldVisitedDimensions"), worldVisitedDimensions);

            players.clear();
            NBTTagList list = nbt.getTagList("players", Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound tag = list.getCompoundTagAt(i);
                String name = tag.getString("name");
                if (name != null && !name.isEmpty()) {
                    PlayerStats ps = new PlayerStats(name);
                    ps.playSeconds = tag.getLong("playSeconds");
                    ps.joins = tag.getInteger("joins");
                    ps.blocksBroken = tag.getLong("blocksBroken");
                    ps.blocksPlaced = tag.getLong("blocksPlaced");
                    ps.oresMined = tag.getLong("oresMined");
                    ps.itemsCrafted = tag.getLong("itemsCrafted");
                    ps.gtMachinesPlaced = tag.getLong("gtMachinesPlaced");
                    ps.techBlocksPlaced = tag.getLong("techBlocksPlaced");
                    ps.blocksTraveled = tag.getLong("blocksTraveled");
                    ps.mobKills = tag.getLong("mobKills");
                    ps.playerKills = tag.getInteger("playerKills");
                    ps.deaths = tag.getInteger("deaths");
                    ps.itemsPickedUp = tag.getLong("itemsPickedUp");
                    loadIntSet(tag.getIntArray("visitedDimensions"), ps.visitedDimensions);
                    players.put(name.toLowerCase(Locale.ROOT), ps);
                }
            }
        }

        @Override
        public void writeToNBT(NBTTagCompound nbt) {
            nbt.setLong("worldPlaySeconds", worldPlaySeconds);
            nbt.setLong("worldBlocksBroken", worldBlocksBroken);
            nbt.setLong("worldBlocksPlaced", worldBlocksPlaced);
            nbt.setLong("worldOresMined", worldOresMined);
            nbt.setLong("worldItemsCrafted", worldItemsCrafted);
            nbt.setLong("worldGtMachinesPlaced", worldGtMachinesPlaced);
            nbt.setLong("worldTechBlocksPlaced", worldTechBlocksPlaced);
            nbt.setLong("worldBlocksTraveled", worldBlocksTraveled);
            nbt.setLong("worldMobsKilled", worldMobsKilled);
            nbt.setLong("worldPlayerDeaths", worldPlayerDeaths);
            nbt.setTag("worldVisitedDimensions", new NBTTagIntArray(toIntArray(worldVisitedDimensions)));

            NBTTagList list = new NBTTagList();
            for (PlayerStats ps : players.values()) {
                NBTTagCompound tag = new NBTTagCompound();
                tag.setString("name", ps.name);
                tag.setLong("playSeconds", ps.playSeconds);
                tag.setInteger("joins", ps.joins);
                tag.setLong("blocksBroken", ps.blocksBroken);
                tag.setLong("blocksPlaced", ps.blocksPlaced);
                tag.setLong("oresMined", ps.oresMined);
                tag.setLong("itemsCrafted", ps.itemsCrafted);
                tag.setLong("gtMachinesPlaced", ps.gtMachinesPlaced);
                tag.setLong("techBlocksPlaced", ps.techBlocksPlaced);
                tag.setLong("blocksTraveled", ps.blocksTraveled);
                tag.setLong("mobKills", ps.mobKills);
                tag.setInteger("playerKills", ps.playerKills);
                tag.setInteger("deaths", ps.deaths);
                tag.setLong("itemsPickedUp", ps.itemsPickedUp);
                tag.setTag("visitedDimensions", new NBTTagIntArray(toIntArray(ps.visitedDimensions)));
                list.appendTag(tag);
            }
            nbt.setTag("players", list);
        }
    }
}