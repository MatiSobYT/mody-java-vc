package com.example.vcautoplantingmod;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.IPlantable;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.oredict.OreDictionary;
import org.apache.logging.log4j.Logger;

@Mod(
    modid = VCAutoPlantingMod.MODID,
    name = VCAutoPlantingMod.NAME,
    version = VCAutoPlantingMod.VERSION,
    acceptableRemoteVersions = "*"
)
public class VCAutoPlantingMod {

    public static final String MODID = "vcautoplantingmod";
    public static final String NAME = "VCAutoPlantingMod";
    public static final String VERSION = "1.2.0d";

    // Run scan every 20 server ticks (1 second at 20 TPS)
    private static final int CHECK_INTERVAL_TICKS = 20;
    private static final boolean DEBUG = true;

    private static Logger logger;
    private int tickCounter = 0;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        logger = event.getModLog();
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        FMLCommonHandler.instance().bus().register(this);
        logger.info(NAME + " " + VERSION + " initialized (server-side auto-plant active).");
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }

        tickCounter++;
        if (tickCounter < CHECK_INTERVAL_TICKS) {
            return;
        }
        tickCounter = 0;

        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.worldServers == null) {
            return;
        }

        for (WorldServer world : server.worldServers) {
            if (world == null) {
                continue;
            }
            scanWorldItems(world);
        }
    }

    private void scanWorldItems(WorldServer world) {
        List<Object> snapshot = new ArrayList<Object>(world.loadedEntityList);

        for (int i = 0; i < snapshot.size(); i++) {
            Object obj = snapshot.get(i);
            if (!(obj instanceof EntityItem)) {
                continue;
            }

            EntityItem entityItem = (EntityItem) obj;
            if (entityItem.isDead) {
                continue;
            }

            ItemStack stack = entityItem.getEntityItem();
            if (stack == null || stack.stackSize <= 0) {
                continue;
            }

            if (!isSaplingAny(stack)) {
                continue;
            }

            if (!entityItem.onGround) {
                if (DEBUG) {
                    logger.info("Sapling item airborne (onGround=false): " + stack.getDisplayName()
                        + " x" + stack.stackSize + " at (" + entityItem.posX + ", " + entityItem.posY + ", " + entityItem.posZ + ")");
                }
                continue;
            }

            tryPlantSapling(world, entityItem, stack);
        }
    }

    private boolean isSaplingAny(ItemStack stack) {
        int saplingOreId = OreDictionary.getOreID("treeSapling");
        int[] oreIds = OreDictionary.getOreIDs(stack);
        for (int id : oreIds) {
            if (id == saplingOreId) {
                return true;
            }
        }
        return false;
    }

    private boolean isBigTreeSapling(Block saplingBlock, int metadata) {
        if (saplingBlock != Blocks.sapling) {
            return false;
        }
        int type = metadata & 7;
        return type == 1 || type == 3 || type == 5;
    }

    private boolean isReplaceableFoliage(World world, int x, int y, int z) {
        if (world.isAirBlock(x, y, z)) {
            return true;
        }
        Block current = world.getBlock(x, y, z);
        if (current == Blocks.tallgrass
            || current == Blocks.red_flower
            || current == Blocks.yellow_flower
            || current == Blocks.snow_layer) {
            return true;
        }
        Material mat = current.getMaterial();
        return mat == Material.vine || mat == Material.plants;
    }

    private boolean canPlaceSaplingAt(World world, Block saplingBlock, int x, int y, int z) {
        if (!isReplaceableFoliage(world, x, y, z)) {
            return false;
        }
        Block soil = world.getBlock(x, y - 1, z);
        if (saplingBlock instanceof IPlantable) {
            return soil.canSustainPlant(world, x, y - 1, z, ForgeDirection.UP, (IPlantable) saplingBlock);
        }
        return saplingBlock.canPlaceBlockAt(world, x, y, z);
    }

    private void tryPlantSapling(World world, EntityItem entityItem, ItemStack stack) {
        if (!(stack.getItem() instanceof ItemBlock)) {
            if (DEBUG) {
                logger.info("Skipped non-ItemBlock sapling: " + stack.getItem());
            }
            return;
        }

        ItemBlock itemBlock = (ItemBlock) stack.getItem();
        Block saplingBlock = itemBlock.field_150939_a;
        if (saplingBlock == null) {
            return;
        }

        int x = MathHelper.floor_double(entityItem.posX);
        int y = MathHelper.floor_double(entityItem.posY);
        int z = MathHelper.floor_double(entityItem.posZ);
        int metadata = itemBlock.getMetadata(stack.getItemDamage());

        int targetY = y;
        if (!canPlaceSaplingAt(world, saplingBlock, x, targetY, z)
            && canPlaceSaplingAt(world, saplingBlock, x, y - 1, z)) {
            targetY = y - 1;
        }

        if (stack.stackSize >= 4 && isBigTreeSapling(saplingBlock, metadata)) {
            if (tryPlant2x2(world, entityItem, stack, saplingBlock, metadata, x, targetY, z)) {
                return;
            }
        }

        if (!canPlaceSaplingAt(world, saplingBlock, x, targetY, z)) {
            if (DEBUG) {
                logger.info("Cannot plant " + stack.getDisplayName() + " at (" + x + ", " + targetY + ", " + z + ")"
                    + " block=" + world.getBlock(x, targetY, z).getUnlocalizedName()
                    + " soil=" + world.getBlock(x, targetY - 1, z).getUnlocalizedName());
            }
            return;
        }

        if (world.setBlock(x, targetY, z, saplingBlock, metadata, 3)) {
            logger.info("Planted 1x1 " + stack.getDisplayName() + " at (" + x + ", " + targetY + ", " + z + ")");
            consumeSaplings(entityItem, stack, 1);
        }
    }

    private boolean tryPlant2x2(World world, EntityItem entityItem, ItemStack stack,
                                Block saplingBlock, int metadata, int x, int y, int z) {
        int[][] cornerOffsets = {
            { 0,  0},
            {-1,  0},
            { 0, -1},
            {-1, -1}
        };

        for (int[] offset : cornerOffsets) {
            int startX = x + offset[0];
            int startZ = z + offset[1];

            if (canPlaceSaplingAt(world, saplingBlock, startX,     y, startZ)
             && canPlaceSaplingAt(world, saplingBlock, startX + 1, y, startZ)
             && canPlaceSaplingAt(world, saplingBlock, startX,     y, startZ + 1)
             && canPlaceSaplingAt(world, saplingBlock, startX + 1, y, startZ + 1)) {

                world.setBlock(startX,     y, startZ,     saplingBlock, metadata, 3);
                world.setBlock(startX + 1, y, startZ,     saplingBlock, metadata, 3);
                world.setBlock(startX,     y, startZ + 1, saplingBlock, metadata, 3);
                world.setBlock(startX + 1, y, startZ + 1, saplingBlock, metadata, 3);

                logger.info("Planted 2x2 " + stack.getDisplayName() + " starting at (" + startX + ", " + y + ", " + startZ + ")");
                consumeSaplings(entityItem, stack, 4);
                return true;
            }
        }
        return false;
    }

    private void consumeSaplings(EntityItem entityItem, ItemStack stack, int amount) {
        stack.stackSize -= amount;
        if (stack.stackSize <= 0) {
            entityItem.setDead();
        } else {
            entityItem.setEntityItemStack(stack);
        }
    }
}