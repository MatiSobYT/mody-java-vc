package com.example.vcautoplantingmod;

import com.mojang.authlib.GameProfile;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameData;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.IPlantable;
import net.minecraftforge.common.util.FakePlayerFactory;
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
    public static final String VERSION = "1.3.3";

    private static final int CHECK_INTERVAL_TICKS = 20;
    private static final boolean DEBUG = false;
    private static final GameProfile FAKE_PLAYER_PROFILE = new GameProfile(
        UUID.fromString("11111111-2222-3333-4444-555555555555"),
        "[VCAutoPlantingMod]"
    );

    private static Logger logger;
    private int tickCounter = 0;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        logger = event.getModLog();
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        FMLCommonHandler.instance().bus().register(this);
        logger.info(NAME + " " + VERSION + " initialized (server-side auto-plant with NBT preservation active).");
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

    @SuppressWarnings("unchecked")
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

            if (!isValidSapling(stack)) {
                continue;
            }

            if (!entityItem.onGround) {
                continue;
            }

            tryPlantSapling(world, entityItem, stack);
        }
    }

    private boolean isValidSapling(ItemStack stack) {
        int saplingOreId = OreDictionary.getOreID("treeSapling");
        int[] oreIds = OreDictionary.getOreIDs(stack);
        for (int id : oreIds) {
            if (id == saplingOreId) {
                return true;
            }
        }

        Item item = stack.getItem();
        if (item == null) {
            return false;
        }

        String registryName = GameData.getItemRegistry().getNameForObject(item);
        if (registryName == null) {
            return false;
        }

        int meta = stack.getItemDamage();

        if ("TConstruct:slime.sapling".equals(registryName) && meta == 0) {
            return true;
        }
        if ("ForbiddenMagic:TaintSapling".equals(registryName)) {
            return true;
        }
        if ("TwilightForest:tile.TFSapling".equals(registryName)) {
            return true;
        }
        if ("GalaxySpace:barnardaCsapling".equals(registryName)) {
            return true;
        }
        if ("thaumicbases:goldenOakSapling".equals(registryName)) {
            return true;
        }
        if ("Forestry:sapling".equals(registryName)) {
            return true;
        }
        if (registryName.startsWith("harvestcraft:pam") && registryName.endsWith("Sapling")) {
            return true;
        }

        return false;
    }

    private boolean isForestrySapling(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return false;
        }
        String registryName = GameData.getItemRegistry().getNameForObject(stack.getItem());
        return "Forestry:sapling".equals(registryName);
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

    private boolean canPlaceForestrySaplingAt(World world, int x, int y, int z) {
        if (!isReplaceableFoliage(world, x, y, z)) {
            return false;
        }
        Block soil = world.getBlock(x, y - 1, z);
        return soil == Blocks.dirt || soil == Blocks.grass
            || soil.canSustainPlant(world, x, y - 1, z, ForgeDirection.UP, (IPlantable) Blocks.sapling);
    }

    private ItemStack createSingleSaplingCopy(ItemStack source) {
        ItemStack single = source.copy();
        single.stackSize = 1;
        return single;
    }

    private EntityPlayer getServerPlayer(World world) {
        if (world instanceof WorldServer) {
            return FakePlayerFactory.get((WorldServer) world, FAKE_PLAYER_PROFILE);
        }
        return null;
    }

    private boolean tryPlantForestrySapling(World world, EntityItem entityItem, ItemStack stack, int x, int y, int z) {
        int targetY = y;
        if (!canPlaceForestrySaplingAt(world, x, targetY, z)
            && canPlaceForestrySaplingAt(world, x, y - 1, z)) {
            targetY = y - 1;
        }

        if (!canPlaceForestrySaplingAt(world, x, targetY, z)) {
            return false;
        }

        if (!world.isAirBlock(x, targetY, z) && isReplaceableFoliage(world, x, targetY, z)) {
            world.setBlockToAir(x, targetY, z);
        }

        EntityPlayer fakePlayer = getServerPlayer(world);
        if (fakePlayer == null) {
            return false;
        }

        ItemStack singleCopy = createSingleSaplingCopy(stack);

        try {
            Class<?> treeManagerClass = Class.forName("forestry.api.arboriculture.TreeManager");
            Field treeRootField = treeManagerClass.getField("treeRoot");
            Object treeRoot = treeRootField.get(null);
            if (treeRoot != null) {
                Method getMemberMethod = treeRoot.getClass().getMethod("getMember", ItemStack.class);
                Object tree = getMemberMethod.invoke(treeRoot, singleCopy);
                if (tree != null) {
                    Method plantMethod = null;
                    for (Method m : tree.getClass().getMethods()) {
                        if ("plantSapling".equals(m.getName()) && m.getParameterTypes().length == 5) {
                            plantMethod = m;
                            break;
                        }
                    }
                    if (plantMethod != null) {
                        Object res = plantMethod.invoke(tree, world, fakePlayer.getGameProfile(), x, targetY, z);
                        boolean planted = !(res instanceof Boolean) || ((Boolean) res).booleanValue();
                        if (planted && !world.isAirBlock(x, targetY, z)) {
                            if (DEBUG) {
                                logger.info("Planted Forestry sapling via TreeManager at (" + x + ", " + targetY + ", " + z + ")");
                            }
                            consumeSaplings(entityItem, stack, 1);
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (DEBUG) {
                logger.info("Forestry TreeManager reflection fallback: " + t.getMessage());
            }
        }

        try {
            boolean used = stack.getItem().onItemUse(
                singleCopy,
                fakePlayer,
                world,
                x,
                targetY - 1,
                z,
                1,
                0.5F,
                1.0F,
                0.5F
            );
            if (used && !world.isAirBlock(x, targetY, z)) {
                if (DEBUG) {
                    logger.info("Planted Forestry sapling via onItemUse at (" + x + ", " + targetY + ", " + z + ")");
                }
                consumeSaplings(entityItem, stack, 1);
                return true;
            }
        } catch (Throwable t) {
            if (DEBUG) {
                logger.warn("Forestry onItemUse failed safely: " + t.getMessage());
            }
        }

        return false;
    }

    private boolean placeSingleSaplingPreservingNbt(World world, ItemBlock itemBlock,
                                                   Block saplingBlock, ItemStack sourceStack,
                                                   int metadata, int x, int y, int z) {
        ItemStack singleCopy = createSingleSaplingCopy(sourceStack);
        EntityPlayer fakePlayer = getServerPlayer(world);
        boolean placed = itemBlock.placeBlockAt(
            singleCopy,
            fakePlayer,
            world,
            x,
            y,
            z,
            1, // Top face (ForgeDirection.UP)
            0.5F,
            1.0F,
            0.5F,
            metadata
        );

        if (!placed) {
            placed = world.setBlock(x, y, z, saplingBlock, metadata, 3);
        }

        if (placed && sourceStack.hasTagCompound()) {
            TileEntity te = world.getTileEntity(x, y, z);
            if (te != null) {
                NBTTagCompound tag = new NBTTagCompound();
                te.writeToNBT(tag);
                NBTTagCompound itemTag = (NBTTagCompound) sourceStack.getTagCompound().copy();
                for (Object keyObj : itemTag.func_150296_c()) {
                    String key = (String) keyObj;
                    tag.setTag(key, itemTag.getTag(key).copy());
                }
                tag.setInteger("x", x);
                tag.setInteger("y", y);
                tag.setInteger("z", z);
                te.readFromNBT(tag);
                te.markDirty();
                world.markBlockForUpdate(x, y, z);
            }
        }

        return placed;
    }

    private void tryPlantSapling(World world, EntityItem entityItem, ItemStack stack) {
        int x = MathHelper.floor_double(entityItem.posX);
        int y = MathHelper.floor_double(entityItem.posY);
        int z = MathHelper.floor_double(entityItem.posZ);

        if (isForestrySapling(stack)) {
            tryPlantForestrySapling(world, entityItem, stack, x, y, z);
            return;
        }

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

        int metadata = itemBlock.getMetadata(stack.getItemDamage());

        int targetY = y;
        if (!canPlaceSaplingAt(world, saplingBlock, x, targetY, z)
            && canPlaceSaplingAt(world, saplingBlock, x, y - 1, z)) {
            targetY = y - 1;
        }

        if (stack.stackSize >= 4 && isBigTreeSapling(saplingBlock, metadata)) {
            if (tryPlant2x2(world, entityItem, stack, itemBlock, saplingBlock, metadata, x, targetY, z)) {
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

        if (placeSingleSaplingPreservingNbt(world, itemBlock, saplingBlock, stack, metadata, x, targetY, z)) {
            if (DEBUG) {
                logger.info("Planted 1x1 " + stack.getDisplayName() + " at (" + x + ", " + targetY + ", " + z + ")");
            }
            consumeSaplings(entityItem, stack, 1);
        }
    }

    private boolean tryPlant2x2(World world, EntityItem entityItem, ItemStack stack,
                                ItemBlock itemBlock, Block saplingBlock, int metadata,
                                int x, int y, int z) {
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

                placeSingleSaplingPreservingNbt(world, itemBlock, saplingBlock, stack, metadata, startX,     y, startZ);
                placeSingleSaplingPreservingNbt(world, itemBlock, saplingBlock, stack, metadata, startX + 1, y, startZ);
                placeSingleSaplingPreservingNbt(world, itemBlock, saplingBlock, stack, metadata, startX,     y, startZ + 1);
                placeSingleSaplingPreservingNbt(world, itemBlock, saplingBlock, stack, metadata, startX + 1, y, startZ + 1);

                if (DEBUG) {
                    logger.info("Planted 2x2 " + stack.getDisplayName() + " starting at (" + startX + ", " + y + ", " + startZ + ")");
                }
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