package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.Lantern;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.block.sign.Side;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionType;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public class BaseBuilder {

    public enum StashType { MINER, WITCH, SMUGGLER, ARMORY, MERCHANT }

    private record BlockOp(int x, int y, int z, BlockData data, boolean physics) {}

    private static class BuildJob {
        final World world;
        final int bx, by, bz, clearRadius;
        int clearX, clearZ;
        boolean clearingDone = false;
        final List<BlockOp> ops;
        final Runnable onComplete;
        int index = 0;

        BuildJob(World world, int bx, int by, int bz, int clearRadius, List<BlockOp> ops, Runnable onComplete) {
            this.world = world;
            this.bx = bx;
            this.by = by;
            this.bz = bz;
            this.clearRadius = clearRadius;
            this.clearX = -clearRadius;
            this.clearZ = -clearRadius;
            this.ops = ops;
            this.onComplete = onComplete;
        }
    }

    private static final EnumMap<Material, BlockData> DATA_CACHE = new EnumMap<>(Material.class);
    private static final Queue<BuildJob> JOB_QUEUE = new ArrayDeque<>();
    private static BukkitTask queueTask;
    private static Plugin pluginRef;

    public static void init(Plugin plugin) {
        pluginRef = plugin;
    }

    public static int radius(WealthTier t) {
        return switch (t) {
            case POOR -> 24;     // 49x49 Frontier Outpost
            case SETTLER -> 36;  // 73x73 Medieval Market Town
            case RICH -> 50;     // 101x101 Gothic Citadel
            case EMPIRE -> 66;   // 133x133 Imperial Metropolis
        };
    }

    public static int keepHalf(WealthTier t) {
        return switch (t) {
            case POOR -> 4;
            case SETTLER -> 6;
            case RICH -> 8;
            case EMPIRE -> 10;
        };
    }

    // --------------------------------------------------------- Deterministic District Anchors

    public static Location getKeepStorageCenter(Faction f) {
        Location h = f.home();
        return h == null ? null : h.clone().add(0, 1, 0);
    }

    public static List<Location> getCollectorChestLocations(Faction f) {
        Location h = f.home();
        if (h == null) return Collections.emptyList();
        int kh = keepHalf(f.tier());
        int bx = h.getBlockX(), by = h.getBlockY(), bz = h.getBlockZ();
        World w = h.getWorld();
        List<Location> list = new ArrayList<>();
        for (int z = -1; z <= 1; z++) {
            list.add(new Location(w, bx - kh + 1, by + 1, bz + z));
            list.add(new Location(w, bx + kh - 1, by + 1, bz + z));
        }
        return list;
    }

    public static List<Location> getTraderLocations(Faction f) {
        Location h = f.home();
        if (h == null) return Collections.emptyList();
        int bx = h.getBlockX(), by = h.getBlockY(), bz = h.getBlockZ();
        World w = h.getWorld();
        List<Location> list = new ArrayList<>();
        if (f.tier() == WealthTier.POOR) {
            list.add(new Location(w, bx - 9 + 0.5, by + 1, bz - 7 + 0.5, 0f, 0f));
        } else {
            list.add(new Location(w, bx - 12 + 0.5, by + 1, bz - 9 + 0.5, 0f, 0f));
            if (f.tier().ordinal() >= WealthTier.RICH.ordinal()) {
                list.add(new Location(w, bx - 24 + 0.5, by + 1, bz - 9 + 0.5, 0f, 0f));
            }
        }
        return list;
    }

    public static Location getWitchLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int ox = switch (f.tier()) { case POOR -> 9; case SETTLER -> 13; case RICH -> 18; case EMPIRE -> 20; };
        int oz = switch (f.tier()) { case POOR -> -8; case SETTLER -> -11; case RICH -> -14; case EMPIRE -> -16; };
        return new Location(h.getWorld(), h.getBlockX() + ox + 0.5, h.getBlockY() + 1, h.getBlockZ() + oz + 0.5, 0f, 0f);
    }

    public static Location getHouseBrokerLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int ox = f.tier() == WealthTier.POOR ? 8 : 13;
        int oz = 6;
        return new Location(h.getWorld(), h.getBlockX() + ox + 0.5, h.getBlockY() + 1, h.getBlockZ() + oz + 0.5, 45.0f, 0.0f);
    }

    public static Location getLumberYardLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int ox = switch (f.tier()) { case POOR -> -16; case SETTLER -> -26; case RICH -> -38; case EMPIRE -> -52; };
        int oz = switch (f.tier()) { case POOR -> -15; case SETTLER -> -24; case RICH -> -36; case EMPIRE -> -50; };
        return new Location(h.getWorld(), h.getBlockX() + ox + 0.5, h.getBlockY() + 1, h.getBlockZ() + oz + 0.5);
    }

    public static Location getMineLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int ox = switch (f.tier()) { case POOR -> 16; case SETTLER -> 26; case RICH -> 38; case EMPIRE -> 52; };
        int oz = switch (f.tier()) { case POOR -> -16; case SETTLER -> -24; case RICH -> -36; case EMPIRE -> -50; };
        return new Location(h.getWorld(), h.getBlockX() + ox + 0.5, h.getBlockY() + 1, h.getBlockZ() + oz + 0.5);
    }

    public static Location getPlotCenter(Faction f, int plotIndex) {
        Location h = f.home();
        if (h == null) return null;
        int[][] offsets = switch (f.tier()) {
            case POOR -> new int[][]{{-9, 15}, {-17, 9}, {9, 15}, {17, 9}};
            case SETTLER -> new int[][]{{-12, 14}, {-24, 14}, {12, 14}, {24, 14}};
            case RICH -> new int[][]{{-15, 16}, {-31, 16}, {15, 16}, {31, 16}};
            case EMPIRE -> new int[][]{{-19, 19}, {-40, 19}, {19, 19}, {40, 19}};
        };
        int idx = Math.max(0, Math.min(3, plotIndex));
        return new Location(h.getWorld(),
                h.getBlockX() + offsets[idx][0] + 0.5,
                h.getBlockY() + 1,
                h.getBlockZ() + offsets[idx][1] + 0.5);
    }
private static int plazaOffsetZ(WealthTier tier) {
     return switch (tier) {
         case POOR -> 12;
         case SETTLER -> 15;
         case RICH -> 19;
         case EMPIRE -> 23;
     };
 }
    public static List<Location> getCivilianHangouts(Faction f) {
        Location h = f.home();
        if (h == null) return Collections.emptyList();
        int kh = keepHalf(f.tier());
        int bx = h.getBlockX(), by = h.getBlockY(), bz = h.getBlockZ();
        World w = h.getWorld();
        List<Location> list = new ArrayList<>();
        list.add(new Location(w, bx + 0.5, by + 1, bz + plazaOffsetZ(f.tier()) + 0.5));
        list.addAll(getTraderLocations(f));
        list.add(getHouseBrokerLocation(f));
        for (int i = 0; i < 4; i++) list.add(getPlotCenter(f, i));
        return list;
    }

    // --------------------------------------------------------- Block Canvas & Data Helpers

    private static class Canvas {
        final int bx, by, bz;
        final Map<Long, BlockOp> map = new LinkedHashMap<>(32000);
        final Random rng;

        Canvas(int bx, int by, int bz, long seed) {
            this.bx = bx; this.by = by; this.bz = bz;
            this.rng = new Random(seed);
        }

        private long key(int wx, int wy, int wz) {
            return (((long) (wx - bx + 256)) << 20) | (((long) (wy - by + 64)) << 10) | (long) (wz - bz + 256);
        }

        void set(int wx, int wy, int wz, Material mat) {
            set(wx, wy, wz, simple(mat), false);
        }

        void set(int wx, int wy, int wz, BlockData data, boolean physics) {
            map.put(key(wx, wy, wz), new BlockOp(wx, wy, wz, data, physics));
        }

        void stair(int wx, int wy, int wz, Material mat, BlockFace facing, Bisected.Half half) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Stairs s) {
                s.setFacing(facing);
                s.setHalf(half);
            }
            set(wx, wy, wz, bd, true);
        }

        void slab(int wx, int wy, int wz, Material mat, Slab.Type type) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Slab s) s.setType(type);
            set(wx, wy, wz, bd, false);
        }

        void axis(int wx, int wy, int wz, Material mat, Axis axis) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Orientable o) o.setAxis(axis);
            set(wx, wy, wz, bd, false);
        }

        void trapdoor(int wx, int wy, int wz, Material mat, BlockFace facing, boolean open, Bisected.Half half) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof TrapDoor t) {
                t.setFacing(facing);
                t.setOpen(open);
                t.setHalf(half);
            }
            set(wx, wy, wz, bd, false);
        }

        void lantern(int wx, int wy, int wz, Material mat, boolean hanging) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Lantern l) l.setHanging(hanging);
            set(wx, wy, wz, bd, false);
        }

        void leaves(int wx, int wy, int wz, Material mat) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Leaves l) l.setPersistent(true);
            set(wx, wy, wz, bd, false);
        }

        void facing(int wx, int wy, int wz, Material mat, BlockFace face) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Directional d) d.setFacing(face);
            set(wx, wy, wz, bd, false);
        }

        void door(int wx, int wy, int wz, Material mat, BlockFace facing, Door.Hinge hinge) {
            BlockData btm = mat.createBlockData();
            if (btm instanceof Door d) {
                d.setFacing(facing); d.setHalf(Bisected.Half.BOTTOM); d.setHinge(hinge);
            }
            BlockData top = mat.createBlockData();
            if (top instanceof Door d) {
                d.setFacing(facing); d.setHalf(Bisected.Half.TOP); d.setHinge(hinge);
            }
            set(wx, wy, wz, btm, false);
            set(wx, wy + 1, wz, top, false);
        }

        void bed(int wx, int wy, int wz, Material mat, BlockFace facing) {
            BlockData head = mat.createBlockData();
            if (head instanceof Bed b) { b.setFacing(facing); b.setPart(Bed.Part.HEAD); }
            BlockData foot = mat.createBlockData();
            if (foot instanceof Bed b) { b.setFacing(facing); b.setPart(Bed.Part.FOOT); }
            set(wx, wy, wz, head, false);
            set(wx - facing.getModX(), wy, wz - facing.getModZ(), foot, false);
        }

        void campfire(int wx, int wy, int wz, Material mat, boolean signal) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Campfire c) c.setSignalFire(signal);
            set(wx, wy, wz, bd, false);
        }

        void waterCauldron(int wx, int wy, int wz) {
            BlockData bd = Material.WATER_CAULDRON.createBlockData();
            if (bd instanceof Levelled l) l.setLevel(l.getMaximumLevel());
            set(wx, wy, wz, bd, false);
        }

        void sign(int wx, int wy, int wz, Material mat, BlockFace rot) {
            BlockData bd = mat.createBlockData();
            if (bd instanceof Rotatable r) r.setRotation(rot);
            set(wx, wy, wz, bd, false);
        }

        void connect(int wx, int wy, int wz, Material mat) {
            set(wx, wy, wz, simple(mat), true);
        }

        Material pick(Material... options) {
            return options[rng.nextInt(options.length)];
        }
    }

    private static BlockData simple(Material mat) {
        return DATA_CACHE.computeIfAbsent(mat, Material::createBlockData);
    }

    // --------------------------------------------------------- Tier Palettes

    private record Palette(
            Material base, Material wallA, Material wallB, Material wallC,
            Material pillar, Material trim, Material accent,
            Material wallBlock, Material wallStair, Material wallSlab,
            Material roofStair, Material roofSlab, Material roofTrim,
            Material shutter, Material glass, Material lamp, Material chain,
            Material roadA, Material roadB, Material roadAccent, Material curb,
            Material ground, Material treeLog, Material treeLeafA, Material treeLeafB,
            Material flowerA, Material flowerB
    ) {}

    private static Palette paletteFor(WealthTier t) {
        return switch (t) {
            case POOR -> new Palette(
                    Material.MOSSY_COBBLESTONE, Material.OAK_PLANKS, Material.OAK_PLANKS, Material.SPRUCE_PLANKS,
                    Material.OAK_LOG, Material.STRIPPED_SPRUCE_LOG, Material.HAY_BLOCK,
                    Material.OAK_FENCE, Material.SPRUCE_STAIRS, Material.SPRUCE_SLAB,
                    Material.SPRUCE_STAIRS, Material.SPRUCE_SLAB, Material.OAK_STAIRS,
                    Material.SPRUCE_TRAPDOOR, Material.GLASS_PANE, Material.LANTERN, Material.IRON_CHAIN,
                    Material.DIRT_PATH, Material.COARSE_DIRT, Material.GRAVEL, Material.MOSSY_COBBLESTONE,
                    Material.GRASS_BLOCK, Material.OAK_LOG, Material.OAK_LEAVES, Material.OAK_LEAVES,
                    Material.POPPY, Material.DANDELION
            );
            case SETTLER -> new Palette(
                    Material.COBBLESTONE, Material.STONE_BRICKS, Material.CRACKED_STONE_BRICKS, Material.ANDESITE,
                    Material.STRIPPED_SPRUCE_LOG, Material.CHISELED_STONE_BRICKS, Material.WHITE_TERRACOTTA,
                    Material.STONE_BRICK_WALL, Material.STONE_BRICK_STAIRS, Material.STONE_BRICK_SLAB,
                    Material.DARK_OAK_STAIRS, Material.DARK_OAK_SLAB, Material.SPRUCE_STAIRS,
                    Material.SPRUCE_TRAPDOOR, Material.GLASS_PANE, Material.LANTERN, Material.IRON_CHAIN,
                    Material.COBBLESTONE, Material.ANDESITE, Material.MOSSY_COBBLESTONE, Material.STONE_BRICK_SLAB,
                    Material.GRASS_BLOCK, Material.OAK_LOG, Material.OAK_LEAVES, Material.BIRCH_LEAVES,
                    Material.CORNFLOWER, Material.OXEYE_DAISY
            );
            case RICH -> new Palette(
                    Material.COBBLED_DEEPSLATE, Material.TUFF_BRICKS, Material.TUFF_BRICKS, Material.DEEPSLATE_BRICKS,
                    Material.DEEPSLATE_BRICKS, Material.CHISELED_TUFF_BRICKS, Material.GOLD_BLOCK,
                    Material.TUFF_BRICK_WALL, Material.TUFF_BRICK_STAIRS, Material.TUFF_BRICK_SLAB,
                    Material.OXIDIZED_CUT_COPPER_STAIRS, Material.OXIDIZED_CUT_COPPER_SLAB, Material.GOLD_BLOCK,
                    Material.DARK_OAK_TRAPDOOR, Material.CYAN_STAINED_GLASS_PANE, Material.COPPER_LANTERN, Material.IRON_CHAIN,
                    Material.STONE_BRICKS, Material.POLISHED_ANDESITE, Material.TUFF_BRICKS, Material.WAXED_COPPER_GRATE,
                    Material.MOSS_BLOCK, Material.CHERRY_LOG, Material.AZALEA_LEAVES, Material.CHERRY_LEAVES,
                    Material.BLUE_ORCHID, Material.AZURE_BLUET
            );
            case EMPIRE -> new Palette(
                    Material.BLACKSTONE, Material.POLISHED_BLACKSTONE_BRICKS, Material.DEEPSLATE_TILES, Material.CRACKED_POLISHED_BLACKSTONE_BRICKS,
                    Material.CRYING_OBSIDIAN, Material.GILDED_BLACKSTONE, Material.AMETHYST_BLOCK,
                    Material.POLISHED_BLACKSTONE_BRICK_WALL, Material.POLISHED_BLACKSTONE_BRICK_STAIRS, Material.POLISHED_BLACKSTONE_BRICK_SLAB,
                    Material.RED_NETHER_BRICK_STAIRS, Material.RED_NETHER_BRICK_SLAB, Material.GOLD_BLOCK,
                    Material.CRIMSON_TRAPDOOR, Material.PURPLE_STAINED_GLASS_PANE, Material.SOUL_LANTERN, Material.IRON_CHAIN,
                    Material.DEEPSLATE_TILES, Material.POLISHED_BLACKSTONE_BRICKS, Material.GILDED_BLACKSTONE, Material.DEEPSLATE_TILE_SLAB,
                    Material.GRASS_BLOCK, Material.DARK_OAK_LOG, Material.CHERRY_LEAVES, Material.FLOWERING_AZALEA_LEAVES,
                    Material.WITHER_ROSE, Material.ALLIUM
            );
        };
    }

    // --------------------------------------------------------- Main Kingdom Generation

    public static void buildOrUpgradeBase(Faction f) {
        Location home = f.home();
        if (home == null) return;
        World w = home.getWorld();
        int bx = home.getBlockX(), by = home.getBlockY(), bz = home.getBlockZ();
        WealthTier tier = f.tier();
        int r = radius(tier);
        int kh = keepHalf(tier);
        Palette p = paletteFor(tier);
        Canvas c = new Canvas(bx, by, bz, f.name.hashCode() * 31L + tier.ordinal());

        // 1. Textured Terrain, Wide Curbed Boulevards & Ceremonial Pathways
        int roadHalf = tier.ordinal() >= WealthTier.RICH.ordinal() ? 2 : 1;
        for (int x = -r - 2; x <= r + 2; x++) {
            for (int z = -r - 2; z <= r + 2; z++) {
                int wx = bx + x, wz = bz + z;
                boolean inside = Math.abs(x) <= r && Math.abs(z) <= r;
                c.set(wx, by - 2, wz, Material.DIRT);
                c.set(wx, by - 1, wz, inside ? Material.STONE : Material.DIRT);

                boolean onMainCross = inside && (Math.abs(x) <= roadHalf || Math.abs(z) <= roadHalf);
                boolean onRingRoad = inside && (Math.abs(Math.abs(x) - (r - 6)) <= 1 || Math.abs(Math.abs(z) - (r - 6)) <= 1);
                boolean onRoadCurb = inside && !onMainCross && !onRingRoad && (Math.abs(x) == roadHalf + 1 || Math.abs(z) == roadHalf + 1);

                if (onMainCross || onRingRoad) {
                    if (tier == WealthTier.EMPIRE && (x == 0 || z == 0) && Math.abs(x) + Math.abs(z) > kh) {
                        c.set(wx, by, wz, (Math.abs(x + z) % 4 == 0) ? Material.SEA_LANTERN : Material.PURPLE_CARPET);
                        if ((Math.abs(x + z) % 4 == 0)) {
                            c.set(wx, by, wz, Material.SEA_LANTERN);
                            c.set(wx, by + 1, wz, Material.PURPLE_CARPET);
                        }
                    } else if (tier == WealthTier.RICH && (x == 0 || z == 0) && Math.abs(x + z) % 5 == 0) {
                        c.set(wx, by, wz, Material.GOLD_BLOCK);
                    } else {
                        c.set(wx, by, wz, c.pick(p.roadA, p.roadA, p.roadB, p.roadAccent));
                    }
                } else if (onRoadCurb && tier.ordinal() >= WealthTier.SETTLER.ordinal()) {
                    c.set(wx, by, wz, p.curb);
                    if (tier.ordinal() >= WealthTier.RICH.ordinal() && (Math.abs(x + z) % 7 == 0)) {
                        c.leaves(wx, by + 1, wz, p.treeLeafA); // manicured avenue boxwood bushes
                    }
                } else {
                    c.set(wx, by, wz, inside ? c.pick(p.ground, p.ground, p.ground, Material.GRASS_BLOCK) : Material.GRASS_BLOCK);
                    if (inside && c.rng.nextInt(38) == 0 && Math.abs(x) > kh + 3 && Math.abs(z) > kh + 3) {
                        c.set(wx, by + 1, wz, c.pick(p.flowerA, p.flowerB, Material.SHORT_GRASS));
                    }
                }
            }
        }

        // Tall Avenue Street Lamps
        int lampStep = tier == WealthTier.POOR ? 10 : 9;
        for (int d = kh + 4; d <= r - 8; d += lampStep) {
            placeStreetLamp(c, bx - roadHalf - 1, by, bz + d, p, BlockFace.EAST);
            placeStreetLamp(c, bx + roadHalf + 1, by, bz + d, p, BlockFace.WEST);
            placeStreetLamp(c, bx - roadHalf - 1, by, bz - d, p, BlockFace.EAST);
            placeStreetLamp(c, bx + roadHalf + 1, by, bz - d, p, BlockFace.WEST);
            placeStreetLamp(c, bx + d, by, bz - roadHalf - 1, p, BlockFace.SOUTH);
            placeStreetLamp(c, bx - d, by, bz - roadHalf - 1, p, BlockFace.SOUTH);
        }

        // 2. Central Plaza & Signature Monument / Fountain
        buildGrandPlaza(c, bx, by, bz + plazaOffsetZ(tier), tier, p);

        // 3. Outer Fortress Walls, Buttresses, Gatehouses & Corner Bastion Spires
        buildFortressWallsAndTowers(c, bx, by, bz, r, tier, p);

        // 4. Intricate Multi-Story Central Keep with Buttresses, Gable/Spire Roofs & Collector Vaults
        buildCentralKeep(c, bx, by, bz, kh, tier, p);

        // 5. Market Bazaar (North-West District)
        List<Location> traders = getTraderLocations(f);
        for (int i = 0; i < traders.size(); i++) {
            Location tl = traders.get(i);
            buildMarketStall(c, tl.getBlockX(), by, tl.getBlockZ(),
                    i == 0 ? Material.RED_WOOL : Material.BLUE_WOOL,
                    i == 0 ? Material.WHITE_WOOL : Material.YELLOW_WOOL, p);
        }

        // 6. Crooked Arcane Witch Tower / Sanctum (North-East District)
        Location witchLoc = getWitchLocation(f);
        buildWitchTower(c, witchLoc.getBlockX(), by, witchLoc.getBlockZ(), tier, p);

        // 7. Real Estate Gazebo Booth (South-East Plaza)
        Location brokerLoc = getHouseBrokerLocation(f);
        buildBrokerGazebo(c, brokerLoc.getBlockX(), by, brokerLoc.getBlockZ(), p);

        // 8. Sawmill Lumber & Supply Yard (Outer North-West)
        Location lumber = getLumberYardLocation(f);
        buildLumberYard(c, lumber.getBlockX(), by, lumber.getBlockZ(), p);

        // 9. Sculpted Quarry & Mine Shaft (Outer North-East)
        Location mine = getMineLocation(f);
        buildMineShaft(c, mine.getBlockX(), by, mine.getBlockZ(), tier, p);

        // 10. 4 Residential Plots + Tiered Civilian Townhomes & Landmarks
        for (int i = 0; i < 4; i++) {
            Location plot = getPlotCenter(f, i);
            if (f.houseOwners.containsKey(i)) {
                appendDetailedHouse(c, plot.getBlockX(), by, plot.getBlockZ(), i, f.houseOwnerNames.getOrDefault(i, "Owner"), p);
            } else {
                appendEmptyPlot(c, plot.getBlockX(), by, plot.getBlockZ(), p);
            }
        }
        if (tier.ordinal() >= WealthTier.SETTLER.ordinal()) {
            appendDetailedHouse(c, bx - 12, by, bz + 26, 0, "Citizen", p);
            appendDetailedHouse(c, bx + 12, by, bz + 26, 1, "Blacksmith", p);
            buildBlacksmithForge(c, bx + 20, by, bz + 6, p);
        }
        if (tier.ordinal() >= WealthTier.RICH.ordinal()) {
            appendDetailedHouse(c, bx - 30, by, bz + 30, 1, "Watchman", p);
            appendDetailedHouse(c, bx + 30, by, bz + 30, 2, "Artisan", p);
            appendDetailedHouse(c, bx - 34, by, bz - 20, 2, "Merchant", p);
        }
        if (tier == WealthTier.EMPIRE) {
            appendDetailedHouse(c, bx - 40, by, bz + 38, 2, "Noble", p);
            appendDetailedHouse(c, bx + 40, by, bz + 38, 3, "Marshal", p);
            appendDetailedHouse(c, bx - 40, by, bz - 28, 3, "HighScholar", p);
            appendDetailedHouse(c, bx + 40, by, bz - 28, 3, "Vanguard", p);
            buildImperialArena(c, bx - 22, by, bz + 46, p);
        }

        // 11. Custom Organic Trees (Never tiny vanilla saplings!)
        int[][] treeSpots = switch (tier) {
            case POOR -> new int[][]{{-18, -5}, {18, 2}, {-6, 20}, {6, -18}};
            case SETTLER -> new int[][]{{-18, -16}, {22, -4}, {-18, 28}, {22, 28}, {-6, -24}, {6, 28}};
            case RICH -> new int[][]{{-22, -22}, {28, -22}, {-40, 6}, {40, 6}, {-20, 36}, {20, 36}, {-38, -18}, {38, 20}};
            case EMPIRE -> new int[][]{{-28, -24}, {30, -24}, {-52, 8}, {52, 8}, {-52, 32}, {52, 32}, {26, 46}, {-10, 50}, {10, 50}, {32, -40}};
        };
        for (int[] ts : treeSpots) {
            buildCustomTree(c, bx + ts[0], by, bz + ts[1], p);
        }

        // 12. Hidden Stash Barrels around the Kingdom
        for (Location sLoc : getStashLocations(f).keySet()) {
            c.facing(sLoc.getBlockX(), sLoc.getBlockY(), sLoc.getBlockZ(), Material.BARREL, BlockFace.UP);
        }

        List<BlockOp> ops = new ArrayList<>(c.map.values());
        enqueueJob(new BuildJob(w, bx, by, bz, r + 2, ops, () -> {
            refillKeepChests(f);
            for (int i = 0; i < 4; i++) {
                if (f.houseOwners.containsKey(i)) {
                    writeHouseSign(getPlotCenter(f, i), i, f.houseOwnerNames.getOrDefault(i, "Owner"));
                } else {
                    writeForSaleSign(getPlotCenter(f, i), i);
                }
            }
        }));
    }

    public static void buildPlayerHouse(Faction f, int plotIndex, String ownerName) {
        Location center = getPlotCenter(f, plotIndex);
        if (center == null) return;
        Palette p = paletteFor(f.tier());
        Canvas c = new Canvas(center.getBlockX(), f.home().getBlockY(), center.getBlockZ(), plotIndex * 997L);
        appendDetailedHouse(c, center.getBlockX(), f.home().getBlockY(), center.getBlockZ(), plotIndex, ownerName, p);
        enqueueJob(new BuildJob(center.getWorld(), center.getBlockX(), f.home().getBlockY(), center.getBlockZ(), 6,
                new ArrayList<>(c.map.values()), () -> writeHouseSign(center, plotIndex, ownerName)));
    }

    // --------------------------------------------------------- Street Lamps & Custom Trees

    private static void placeStreetLamp(Canvas c, int x, int by, int z, Palette p, BlockFace armDir) {
        c.set(x, by + 1, z, p.wallBlock);
        c.connect(x, by + 2, z, p.wallBlock);
        c.connect(x, by + 3, z, Material.OAK_FENCE);
        c.connect(x, by + 4, z, Material.OAK_FENCE);
        int ax = x + armDir.getModX(), az = z + armDir.getModZ();
        c.connect(ax, by + 4, az, Material.OAK_FENCE);
        c.lantern(ax, by + 3, az, p.lamp, true);
    }

    private static void buildCustomTree(Canvas c, int tx, int by, int tz, Palette p) {
        int h = 5 + c.rng.nextInt(3);
        // Root flare
        c.set(tx - 1, by + 1, tz, p.treeLog);
        c.set(tx + 1, by + 1, tz, p.treeLog);
        c.set(tx, by + 1, tz - 1, p.treeLog);
        c.set(tx, by + 1, tz + 1, p.treeLog);
        for (int y = 1; y <= h; y++) {
            int ox = y >= 4 ? (c.rng.nextBoolean() ? 1 : 0) : 0;
            c.set(tx + ox, by + y, tz, p.treeLog);
        }
        // Crooked branches + airy canopy
        int topY = by + h;
        for (int dy = -1; dy <= 2; dy++) {
            int rad = dy == 2 ? 1 : (dy == 1 ? 2 : 3);
            for (int x = -rad; x <= rad; x++) {
                for (int z = -rad; z <= rad; z++) {
                    if (x * x + z * z <= rad * rad + 1 && c.rng.nextInt(6) != 0) {
                        c.leaves(tx + x, topY + dy, tz + z, c.pick(p.treeLeafA, p.treeLeafA, p.treeLeafB));
                    }
                }
            }
        }
        c.set(tx, topY, tz, p.treeLog);
        if (c.rng.nextBoolean()) {
            c.lantern(tx + 2, topY - 2, tz, p.lamp, true);
        }
    }

    // --------------------------------------------------------- Plaza Fountain / Monument

    private static void buildGrandPlaza(Canvas c, int cx, int by, int cz, WealthTier tier, Palette p) {
        int pr = tier == WealthTier.POOR ? 3 : (tier == WealthTier.SETTLER ? 4 : 5);
        for (int x = -pr; x <= pr; x++) {
            for (int z = -pr; z <= pr; z++) {
                if (x * x + z * z <= pr * pr + 2) {
                    c.set(cx + x, by, cz + z, c.pick(p.roadA, p.roadB, p.roadAccent));
                }
            }
        }
        if (tier == WealthTier.POOR) {
            // Wishing Well + Campfire Seating
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    c.set(cx + x, by + 1, cz + z, (x == 0 && z == 0) ? Material.WATER : Material.MOSSY_COBBLESTONE);
                }
            }
            c.connect(cx - 1, by + 2, cz - 1, Material.OAK_FENCE);
            c.connect(cx + 1, by + 2, cz - 1, Material.OAK_FENCE);
            c.connect(cx - 1, by + 2, cz + 1, Material.OAK_FENCE);
            c.connect(cx + 1, by + 2, cz + 1, Material.OAK_FENCE);
            c.connect(cx - 1, by + 3, cz - 1, Material.OAK_FENCE);
            c.connect(cx + 1, by + 3, cz - 1, Material.OAK_FENCE);
            c.connect(cx - 1, by + 3, cz + 1, Material.OAK_FENCE);
            c.connect(cx + 1, by + 3, cz + 1, Material.OAK_FENCE);
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    c.slab(cx + x, by + 4, cz + z, Material.SPRUCE_SLAB, Slab.Type.BOTTOM);
                }
            }
            c.set(cx, by + 4, cz, Material.SPRUCE_PLANKS);
            c.lantern(cx, by + 3, cz, Material.LANTERN, true);
            c.campfire(cx - 3, by + 1, cz, Material.CAMPFIRE, false);
            c.axis(cx - 3, by + 1, cz + 2, Material.OAK_LOG, Axis.X);
            return;
        }

        // Tiered Stone / Gold / Amethyst Fountain
        int br = tier.ordinal() >= WealthTier.RICH.ordinal() ? 3 : 2;
        for (int x = -br; x <= br; x++) {
            for (int z = -br; z <= br; z++) {
                boolean rim = Math.abs(x) == br || Math.abs(z) == br;
                if (rim) {
                    c.stair(cx + x, by + 1, cz + z, p.wallStair,
                            x == -br ? BlockFace.WEST : (x == br ? BlockFace.EAST : (z == -br ? BlockFace.NORTH : BlockFace.SOUTH)),
                            Bisected.Half.BOTTOM);
                } else {
                    c.set(cx + x, by, cz + z, (Math.abs(x) <= 1 && Math.abs(z) <= 1 && tier.ordinal() >= 2) ? Material.SEA_LANTERN : p.base);
                    c.set(cx + x, by + 1, cz + z, Material.WATER);
                }
            }
        }
        int spireH = tier == WealthTier.EMPIRE ? 6 : (tier == WealthTier.RICH ? 5 : 3);
        for (int y = 1; y <= spireH; y++) {
            c.set(cx, by + y, cz, (y == spireH - 1) ? p.accent : p.trim);
        }
        c.set(cx, by + spireH + 1, cz, Material.WATER); // cascading fountain top!
        c.lantern(cx, by + spireH + 2, cz, p.lamp, false);

        if (tier.ordinal() >= WealthTier.RICH.ordinal()) {
            for (int sx : new int[]{-4, 4}) {
                for (int sz : new int[]{-4, 4}) {
                    c.set(cx + sx, by + 1, cz + sz, p.trim);
                    c.set(cx + sx, by + 2, cz + sz, p.wallBlock);
                    c.lantern(cx + sx, by + 3, cz + sz, p.lamp, false);
                }
            }
        }
    }

    // --------------------------------------------------------- Buttressed Walls, Gatehouses & Towers

    private static void buildFortressWallsAndTowers(Canvas c, int bx, int by, int bz, int r, WealthTier tier, Palette p) {
        int wallH = switch (tier) { case POOR -> 4; case SETTLER -> 6; case RICH -> 8; case EMPIRE -> 11; };
        int gateHalf = tier.ordinal() >= WealthTier.RICH.ordinal() ? 3 : 2;

        for (int i = -r; i <= r; i++) {
            boolean isGate = Math.abs(i) <= gateHalf;
            boolean isButtress = !isGate && (Math.abs(i) % 4 == 0);

            for (int side = 0; side < 4; side++) {
                int wx = switch (side) { case 0, 1 -> bx + i; case 2 -> bx - r; default -> bx + r; };
                int wz = switch (side) { case 0 -> bz - r; case 1 -> bz + r; default -> bz + i; };
                BlockFace outward = switch (side) { case 0 -> BlockFace.NORTH; case 1 -> BlockFace.SOUTH; case 2 -> BlockFace.WEST; default -> BlockFace.EAST; };
                BlockFace inward = outward.getOppositeFace();
                int ox = outward.getModX(), oz = outward.getModZ();

                if (isGate) {
                    // Arched Gatehouse with Iron Bars Portcullis
                    for (int y = wallH - 1; y <= wallH + 2; y++) {
                        c.set(wx, by + y, wz, (y == wallH + 1) ? p.trim : p.wallA);
                    }
                    c.connect(wx, by + wallH - 2, wz, Material.IRON_BARS); // lowered portcullis teeth
                    if (Math.abs(i) == gateHalf) {
                        for (int y = 1; y <= wallH + 3; y++) {
                            c.set(wx + ox, by + y, wz + oz, (y == 1) ? p.base : p.pillar);
                            c.set(wx, by + y, wz, p.pillar);
                        }
                        c.stair(wx + ox, by + wallH + 3, wz + oz, p.wallStair, inward, Bisected.Half.BOTTOM);
                        c.lantern(wx + ox, by + wallH + 4, wz + oz, p.lamp, false);
                    }
                    continue;
                }

                // Vertical Weathering Gradient Wall
                for (int y = 1; y <= wallH; y++) {
                    Material m;
                    if (tier == WealthTier.POOR) {
                        if (y == wallH && (i % 2 == 0)) continue; // pointed wooden stakes
                        m = (y == 1) ? p.base : (Math.abs(i) % 2 == 0 ? Material.OAK_LOG : Material.SPRUCE_LOG);
                    } else {
                        m = (y <= 2) ? p.base : (y == wallH ? p.trim : c.pick(p.wallA, p.wallA, p.wallB, p.wallC));
                    }
                    c.set(wx, by + y, wz, m);
                }

                // Crenellations & Machicolations
                if (tier != WealthTier.POOR) {
                    if (Math.abs(i) % 2 == 0) {
                        c.set(wx, by + wallH + 1, wz, p.wallBlock);
                        c.slab(wx, by + wallH + 2, wz, p.wallSlab, Slab.Type.BOTTOM);
                    }
                    // Rear Battlement Catwalk
                    c.set(wx - ox, by + wallH - 1, wz - oz, p.wallA);
                    c.set(wx - ox * 2, by + wallH - 1, wz - oz * 2, p.wallSlab);
                    if (Math.abs(i) % 2 == 1) c.connect(wx - ox * 2, by + wallH, wz - oz * 2, p.wallBlock);
                } else {
                    c.slab(wx - ox, by + 2, wz - oz, Material.SPRUCE_SLAB, Slab.Type.TOP);
                }

                // Outer Protruding Buttresses & Lantern Arches
                if (isButtress && tier.ordinal() >= WealthTier.SETTLER.ordinal()) {
                    for (int y = 1; y <= wallH - 1; y++) {
                        c.set(wx + ox, by + y, wz + oz, y == 1 ? p.base : p.pillar);
                    }
                    c.stair(wx + ox, by + wallH, wz + oz, p.wallStair, outward, Bisected.Half.TOP);
                    if (Math.abs(i) % 8 == 0) {
                        c.connect(wx + ox, by + wallH + 1, wz + oz, p.wallBlock);
                        c.lantern(wx + ox, by + wallH + 2, wz + oz, p.lamp, false);
                    }
                } else if (tier.ordinal() >= WealthTier.RICH.ordinal() && Math.abs(i) % 4 == 2) {
                    c.stair(wx + ox, by + wallH - 1, wz + oz, p.wallStair, outward, Bisected.Half.TOP);
                    c.lantern(wx + ox, by + wallH - 2, wz + oz, p.lamp, true);
                }
            }
        }

        // 4 Corner Bastion Towers with Spire Roofs
        int[][] corners = {{-r + 1, -r + 1}, {r - 1, -r + 1}, {-r + 1, r - 1}, {r - 1, r - 1}};
        int towerH = wallH + (tier == WealthTier.POOR ? 3 : 6);
        for (int[] cor : corners) {
            buildCornerTower(c, bx + cor[0], by, bz + cor[1], towerH, tier, p);
        }
    }

    private static void buildCornerTower(Canvas c, int cx, int by, int cz, int h, WealthTier tier, Palette p) {
        int tr = tier.ordinal() >= WealthTier.RICH.ordinal() ? 3 : 2;
        for (int x = -tr; x <= tr; x++) {
            for (int z = -tr; z <= tr; z++) {
                if (tr >= 3 && Math.abs(x) == tr && Math.abs(z) == tr) continue; // chamfered octagonal corners!
                boolean edge = Math.abs(x) == tr || Math.abs(z) == tr || (tr >= 3 && Math.abs(x) + Math.abs(z) >= tr + 2);
                c.set(cx + x, by, cz + z, p.base);
                for (int y = 1; y <= h; y++) {
                    if (edge) {
                        boolean cornerPillar = Math.abs(x) == tr && Math.abs(z) == tr;
                        c.set(cx + x, by + y, cz + z, cornerPillar ? p.pillar : (y <= 2 ? p.base : c.pick(p.wallA, p.wallB, p.wallC)));
                    } else if (y == h) {
                        c.set(cx + x, by + y, cz + z, Material.DARK_OAK_PLANKS);
                    } else {
                        c.set(cx + x, by + y, cz + z, Material.AIR);
                    }
                }
            }
        }
        // Overhanging Pitched Pyramid Spire Roof
        int roofBase = by + h + 1;
        for (int layer = 0; layer <= tr + 1; layer++) {
            int rad = tr + 1 - layer;
            int ry = roofBase + layer;
            for (int x = -rad; x <= rad; x++) {
                for (int z = -rad; z <= rad; z++) {
                    if (rad == 0) {
                        c.set(cx, ry, cz, p.accent);
                        c.connect(cx, ry + 1, cz, p.chain);
                        c.lantern(cx, ry + 2, cz, p.lamp, false);
                    } else if (Math.abs(x) == rad || Math.abs(z) == rad) {
                        BlockFace f = Math.abs(x) >= Math.abs(z) ? (x < 0 ? BlockFace.EAST : BlockFace.WEST) : (z < 0 ? BlockFace.SOUTH : BlockFace.NORTH);
                        c.stair(cx + x, ry, cz + z, p.roofStair, f, Bisected.Half.BOTTOM);
                    } else {
                        c.set(cx + x, ry, cz + z, p.trim);
                    }
                }
            }
        }
    }

    // --------------------------------------------------------- Intricate Central Keep

    private static void buildCentralKeep(Canvas c, int bx, int by, int bz, int kh, WealthTier tier, Palette p) {
        int keepH = switch (tier) { case POOR -> 6; case SETTLER -> 10; case RICH -> 15; case EMPIRE -> 19; };

        // Raised Stepped Stone Plinth on Rich/Empire
        for (int x = -kh - 1; x <= kh + 1; x++) {
            for (int z = -kh - 1; z <= kh + 1; z++) {
                c.set(bx + x, by, bz + z, p.base);
            }
        }

        for (int x = -kh; x <= kh; x++) {
            for (int z = -kh; z <= kh; z++) {
                boolean edge = Math.abs(x) == kh || Math.abs(z) == kh;
                boolean corner = Math.abs(x) == kh && Math.abs(z) == kh;
                boolean southDoor = z == kh && Math.abs(x) <= 1;

                c.set(bx + x, by, bz + z, (Math.abs(x) <= 1) ? p.roadAccent : p.roadA);
                if (tier == WealthTier.EMPIRE && Math.abs(x) <= 1 && z > -kh + 2) {
                    c.set(bx + x, by + 1, bz + z, Material.RED_CARPET);
                }

                for (int y = 1; y <= keepH; y++) {
                    if (edge) {
                        if (southDoor && y <= 3) continue;
                        if (corner) {
                            c.set(bx + x, by + y, bz + z, y <= 2 ? p.base : p.pillar);
                            continue;
                        }
                        // Windows with Shutters
                        boolean win = !southDoor && ((y == 3 || y == 4 || (keepH >= 14 && (y == 9 || y == 10))) && (Math.abs(x) == 2 || Math.abs(z) == 2 || (kh >= 8 && (Math.abs(x) == 5 || Math.abs(z) == 5))));
                        if (win) {
                            c.connect(bx + x, by + y, bz + z, p.glass);
                        } else if (y == 1 || y == 2) {
                            c.set(bx + x, by + y, bz + z, p.base);
                        } else if (y == keepH) {
                            c.set(bx + x, by + y, bz + z, p.trim);
                        } else {
                            c.set(bx + x, by + y, bz + z, c.pick(p.wallA, p.wallA, p.wallB, p.wallC));
                        }
                    } else if (y == keepH || (tier.ordinal() >= WealthTier.RICH.ordinal() && y == 7 && (Math.abs(x) > 2 || Math.abs(z) > 2))) {
                        c.set(bx + x, by + y, bz + z, Material.DARK_OAK_PLANKS);
                    } else {
                        c.set(bx + x, by + y, bz + z, Material.AIR);
                    }
                }
            }
        }

        // Protruding Keep Buttresses, Window Shutters, Planters & Arched Entrance Porch
        for (int i = -kh + 2; i <= kh - 2; i += 3) {
            if (Math.abs(i) > 1) {
                for (int y = 1; y <= keepH - 2; y++) {
                    c.set(bx + i, by + y, bz - kh - 1, p.pillar);
                    c.set(bx + i, by + y, bz + kh + 1, p.pillar);
                    c.set(bx - kh - 1, by + y, bz + i, p.pillar);
                    c.set(bx + kh + 1, by + y, bz + i, p.pillar);
                }
                c.stair(bx + i, by + keepH - 1, bz - kh - 1, p.wallStair, BlockFace.NORTH, Bisected.Half.TOP);
                c.stair(bx + i, by + keepH - 1, bz + kh + 1, p.wallStair, BlockFace.SOUTH, Bisected.Half.TOP);
                c.stair(bx - kh - 1, by + keepH - 1, bz + i, p.wallStair, BlockFace.WEST, Bisected.Half.TOP);
                c.stair(bx + kh + 1, by + keepH - 1, bz + i, p.wallStair, BlockFace.EAST, Bisected.Half.TOP);
            }
        }
        // Grand South Entrance Porch & Double Doors
        c.door(bx - 1, by + 1, bz + kh, Material.DARK_OAK_DOOR, BlockFace.NORTH, Door.Hinge.LEFT);
        c.door(bx + 1, by + 1, bz + kh, Material.DARK_OAK_DOOR, BlockFace.NORTH, Door.Hinge.RIGHT);
        c.stair(bx, by + 4, bz + kh, p.wallStair, BlockFace.SOUTH, Bisected.Half.TOP);
        for (int px : new int[]{-2, 2}) {
            for (int y = 1; y <= 4; y++) c.set(bx + px, by + y, bz + kh + 2, p.pillar);
            c.lantern(bx + px, by + 3, bz + kh + 3, p.lamp, true);
        }
        for (int px = -2; px <= 2; px++) c.slab(bx + px, by + 5, bz + kh + 2, p.roofSlab, Slab.Type.BOTTOM);

        // Keep Roof Architecture (Pitched A-Frame -> Spire Cathedral)
        if (tier.ordinal() <= WealthTier.SETTLER.ordinal()) {
            buildGableRoof(c, bx, by + keepH + 1, bz, kh + 1, kh + 1, true, p);
            // Smoking Stone Chimney
            for (int y = 1; y <= keepH + 5; y++) c.set(bx - kh + 2, by + y, bz - kh + 2, Material.COBBLESTONE);
            c.set(bx - kh + 2, by + keepH + 5, bz - kh + 2, Material.HAY_BLOCK);
            c.campfire(bx - kh + 2, by + keepH + 6, bz - kh + 2, Material.CAMPFIRE, true);
        } else {
            // Gothic / Imperial Crown Roof + Tall Central Spire + 4 Corner Turret Spirelets
            int roofY = by + keepH + 1;
            for (int layer = 0; layer <= kh; layer++) {
                int rad = kh + 1 - layer;
                int ry = roofY + (layer / 2);
                if (layer % 2 == 1 && rad > 3) continue;
                for (int x = -rad; x <= rad; x++) {
                    for (int z = -rad; z <= rad; z++) {
                        if (Math.abs(x) == rad || Math.abs(z) == rad) {
                            BlockFace f = Math.abs(x) >= Math.abs(z) ? (x < 0 ? BlockFace.EAST : BlockFace.WEST) : (z < 0 ? BlockFace.SOUTH : BlockFace.NORTH);
                            c.stair(bx + x, ry, bz + z, p.roofStair, f, Bisected.Half.BOTTOM);
                        } else if (rad <= 3) {
                            c.set(bx + x, ry, bz + z, p.trim);
                        }
                    }
                }
            }
            // Central Spire Needle
            int spireStart = roofY + (kh / 2);
            int spireHeight = tier == WealthTier.EMPIRE ? 11 : 7;
            for (int y = 0; y < spireHeight; y++) {
                int wRad = y < spireHeight / 2 ? 1 : 0;
                for (int x = -wRad; x <= wRad; x++) {
                    for (int z = -wRad; z <= wRad; z++) {
                        c.set(bx + x, spireStart + y, bz + z, (y % 3 == 0) ? p.accent : p.trim);
                    }
                }
            }
            c.set(bx, spireStart + spireHeight, bz, Material.GOLD_BLOCK);
            c.set(bx, spireStart + spireHeight + 1, bz, Material.END_ROD);
            c.set(bx, spireStart + spireHeight + 2, bz, Material.END_ROD);
            // 4 Corner Keep Turrets
            for (int[] cor : new int[][]{{-kh, -kh}, {kh, -kh}, {-kh, kh}, {kh, kh}}) {
                c.set(bx + cor[0], roofY, bz + cor[1], p.trim);
                c.set(bx + cor[0], roofY + 1, bz + cor[1], p.accent);
                c.connect(bx + cor[0], roofY + 2, bz + cor[1], p.wallBlock);
                c.lantern(bx + cor[0], roofY + 3, bz + cor[1], p.lamp, false);
            }
        }

        // Interior Collector Vaults, Throne, Anvil & Chandeliers
        for (int z = -1; z <= 1; z++) {
            c.facing(bx - kh + 1, by + 1, bz + z, Material.CHEST, BlockFace.EAST);
            c.facing(bx + kh - 1, by + 1, bz + z, Material.CHEST, BlockFace.WEST);
        }
        c.set(bx, by + 1, bz - kh + 2, p.trim);
        c.stair(bx, by + 2, bz - kh + 2, p.roofStair, BlockFace.SOUTH, Bisected.Half.BOTTOM);
        c.set(bx - 2, by + 1, bz - kh + 1, Material.ENCHANTING_TABLE);
        c.set(bx + 2, by + 1, bz - kh + 1, Material.ANVIL);
        c.set(bx - 1, by + 1, bz - kh + 1, Material.BOOKSHELF);
        c.set(bx + 1, by + 1, bz - kh + 1, Material.BOOKSHELF);
        // Hanging Chandelier
        c.connect(bx, by + keepH - 1, bz, p.chain);
        c.connect(bx, by + keepH - 2, bz, p.chain);
        c.set(bx, by + keepH - 3, bz, Material.OAK_FENCE);
        c.lantern(bx - 1, by + keepH - 3, bz, p.lamp, true);
        c.lantern(bx + 1, by + keepH - 3, bz, p.lamp, true);
    }

    // --------------------------------------------------------- Pitched Gable Roof Helper

    private static void buildGableRoof(Canvas c, int cx, int baseY, int cz, int rx, int rz, boolean northSouthRidge, Palette p) {
        int span = northSouthRidge ? rx : rz;
        for (int step = 0; step <= span; step++) {
            int ry = baseY + step;
            if (northSouthRidge) {
                int xL = cx - span + step;
                int xR = cx + span - step;
                for (int z = -rz; z <= rz; z++) {
                    if (xL == xR) {
                        c.slab(xL, ry, cz + z, p.roofSlab, Slab.Type.BOTTOM);
                    } else {
                        c.stair(xL, ry, cz + z, p.roofStair, BlockFace.EAST, Bisected.Half.BOTTOM);
                        c.stair(xR, ry, cz + z, p.roofStair, BlockFace.WEST, Bisected.Half.BOTTOM);
                        if (Math.abs(z) == rz - 1 && step < span) {
                            for (int fx = xL + 1; fx <= xR - 1; fx++) c.set(fx, ry, cz + z, p.wallA);
                        }
                    }
                }
            } else {
                int zN = cz - span + step;
                int zS = cz + span - step;
                for (int x = -rx; x <= rx; x++) {
                    if (zN == zS) {
                        c.slab(cx + x, ry, zN, p.roofSlab, Slab.Type.BOTTOM);
                    } else {
                        c.stair(cx + x, ry, zN, p.roofStair, BlockFace.SOUTH, Bisected.Half.BOTTOM);
                        c.stair(cx + x, ry, zS, p.roofStair, BlockFace.NORTH, Bisected.Half.BOTTOM);
                        if (Math.abs(x) == rx - 1 && step < span) {
                            for (int fz = zN + 1; fz <= zS - 1; fz++) c.set(cx + x, ry, fz, p.wallA);
                        }
                    }
                }
            }
        }
    }

    // --------------------------------------------------------- District Structures (Bazaar, Witch Tower, Gazebo, Forge, Mine, Lumber)

    private static void buildMarketStall(Canvas c, int cx, int by, int cz, Material woolA, Material woolB, Palette p) {
        for (int x = -3; x <= 3; x++) {
            for (int z = -2; z <= 2; z++) {
                c.set(cx + x, by, cz + z, c.pick(p.roadA, p.roadB));
                if (Math.abs(x) == 3 && Math.abs(z) == 2) {
                    c.connect(cx + x, by + 1, cz + z, Material.OAK_FENCE);
                    c.connect(cx + x, by + 2, cz + z, Material.OAK_FENCE);
                    c.set(cx + x, by + 3, cz + z, Material.OAK_PLANKS);
                }
            }
        }
        // Sloped Striped Bazaar Canopy
        for (int x = -3; x <= 3; x++) {
            Material w = (Math.abs(x) % 2 == 0) ? woolA : woolB;
            c.set(cx + x, by + 4, cz - 2, w);
            c.set(cx + x, by + 4, cz - 1, w);
            c.set(cx + x, by + 3, cz, w);
            c.set(cx + x, by + 3, cz + 1, w);
            c.slab(cx + x, by + 3, cz + 2, Material.OAK_SLAB, Slab.Type.TOP);
        }
        c.slab(cx - 1, by + 1, cz + 1, Material.OAK_SLAB, Slab.Type.TOP);
        c.slab(cx + 1, by + 1, cz + 1, Material.OAK_SLAB, Slab.Type.TOP);
        c.set(cx - 2, by + 1, cz + 1, Material.CRAFTING_TABLE);
        c.facing(cx + 2, by + 1, cz + 1, Material.BARREL, BlockFace.UP);
        c.set(cx - 2, by + 1, cz - 1, Material.HAY_BLOCK);
        c.lantern(cx, by + 2, cz + 2, p.lamp, true);
    }

    private static void buildWitchTower(Canvas c, int cx, int by, int cz, WealthTier tier, Palette p) {
        int r = tier.ordinal() >= WealthTier.RICH.ordinal() ? 4 : 3;
        int h = tier.ordinal() >= WealthTier.RICH.ordinal() ? 9 : 6;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                if (Math.abs(x) == r && Math.abs(z) == r) continue; // rounded cottage footprint
                c.set(cx + x, by, cz + z, c.pick(Material.MOSSY_COBBLESTONE, Material.COBBLED_DEEPSLATE));
                boolean edge = Math.abs(x) == r || Math.abs(z) == r || (Math.abs(x) + Math.abs(z) >= r + 2);
                boolean door = z == r && x == 0;
                for (int y = 1; y <= h; y++) {
                    if (edge) {
                        if (door && y <= 2) continue;
                        if (y == 3 && (x == 0 || z == 0) && !door) {
                            c.connect(cx + x, by + y, cz + z, Material.PURPLE_STAINED_GLASS_PANE);
                        } else {
                            c.set(cx + x, by + y, cz + z, (y <= 2) ? Material.COBBLED_DEEPSLATE
                                    : (Math.abs(x) == r - 1 && Math.abs(z) == r - 1 ? Material.STRIPPED_DARK_OAK_LOG : Material.PURPLE_TERRACOTTA));
                        }
                    } else if (y == h) {
                        c.set(cx + x, by + y, cz + z, Material.DARK_OAK_PLANKS);
                    } else {
                        c.set(cx + x, by + y, cz + z, Material.AIR);
                    }
                }
            }
        }
        // Crooked Witch-Hat Spire Roof bending subtly at top!
        for (int layer = 0; layer <= r + 3; layer++) {
            int ry = by + h + 1 + layer;
            int rad = Math.max(0, r + 1 - (layer * 2) / 3);
            int shiftX = layer >= r + 1 ? 1 : 0;
            for (int x = -rad; x <= rad; x++) {
                for (int z = -rad; z <= rad; z++) {
                    if (rad == 0) {
                        c.set(cx + shiftX, ry, cz, Material.CRYING_OBSIDIAN);
                    } else if (Math.abs(x) == rad || Math.abs(z) == rad) {
                        BlockFace f = Math.abs(x) >= Math.abs(z) ? (x < 0 ? BlockFace.EAST : BlockFace.WEST) : (z < 0 ? BlockFace.SOUTH : BlockFace.NORTH);
                        c.stair(cx + shiftX + x, ry, cz + z, Material.WARPED_STAIRS, f, Bisected.Half.BOTTOM);
                    } else {
                        c.set(cx + shiftX + x, ry, cz + z, Material.DARK_PRISMARINE);
                    }
                }
            }
        }
        c.connect(cx + 1, by + h + r + 5, cz, Material.IRON_CHAIN);
        c.lantern(cx + 1, by + h + r + 4, cz, Material.SOUL_LANTERN, true);
        // Arcane Interior
        c.set(cx - 1, by + 1, cz - 1, Material.BREWING_STAND);
        c.waterCauldron(cx + 1, by + 1, cz - 1);
        c.set(cx, by + 1, cz - 2, Material.ENCHANTING_TABLE);
        c.set(cx - 2, by + 1, cz - 2, Material.BOOKSHELF);
        c.set(cx + 2, by + 1, cz - 2, Material.AMETHYST_BLOCK);
        c.set(cx + 2, by + 2, cz - 2, Material.AMETHYST_CLUSTER);
        c.lantern(cx - 1, by + 2, cz + r + 1, Material.SOUL_LANTERN, false);
        c.lantern(cx + 1, by + 2, cz + r + 1, Material.SOUL_LANTERN, false);
    }

    private static void buildBrokerGazebo(Canvas c, int cx, int by, int cz, Palette p) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                c.set(cx + x, by, cz + z, Material.SMOOTH_STONE);
                if (Math.abs(x) == 2 && Math.abs(z) == 2) {
                    c.set(cx + x, by + 1, cz + z, p.base);
                    c.connect(cx + x, by + 2, cz + z, Material.SPRUCE_FENCE);
                    c.connect(cx + x, by + 3, cz + z, Material.SPRUCE_FENCE);
                }
            }
        }
        buildGableRoof(c, cx, by + 4, cz, 3, 3, false, p);
        c.facing(cx - 1, by + 1, cz + 1, Material.LECTERN, BlockFace.SOUTH);
        c.set(cx + 1, by + 1, cz - 1, Material.CRAFTING_TABLE);
        c.set(cx + 2, by + 2, cz + 2, Material.FLOWER_POT);
        c.lantern(cx - 2, by + 3, cz + 2, p.lamp, true);
    }

    private static void buildLumberYard(Canvas c, int cx, int by, int cz, Palette p) {
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                c.set(cx + x, by, cz + z, c.pick(Material.COARSE_DIRT, Material.PODZOL, Material.DIRT_PATH));
            }
        }
        // Timber Sawmill Lean-To Canopy
        for (int x = -3; x <= 0; x++) {
            for (int z = -3; z <= -1; z++) {
                if ((x == -3 || x == 0) && (z == -3 || z == -1)) {
                    c.connect(cx + x, by + 1, cz + z, Material.OAK_FENCE);
                    c.connect(cx + x, by + 2, cz + z, Material.OAK_FENCE);
                }
                c.slab(cx + x, by + 3, cz + z, Material.SPRUCE_SLAB, z == -3 ? Slab.Type.BOTTOM : Slab.Type.TOP);
            }
        }
        c.set(cx - 1, by + 1, cz - 2, Material.STONECUTTER);
        // Stacked Horizontal Logs
        for (int i = 0; i < 3; i++) {
            c.axis(cx + 2, by + 1, cz - 2 + i, Material.OAK_LOG, Axis.X);
            c.axis(cx + 3, by + 1, cz - 2 + i, Material.OAK_LOG, Axis.X);
            c.axis(cx + 2, by + 2, cz - 2 + i, Material.SPRUCE_LOG, Axis.X);
        }
        // Wagon Cart & Campfire
        c.set(cx - 2, by + 1, cz + 2, Material.HAY_BLOCK);
        c.set(cx - 1, by + 1, cz + 2, Material.HAY_BLOCK);
        c.trapdoor(cx - 2, by + 1, cz + 3, Material.SPRUCE_TRAPDOOR, BlockFace.SOUTH, true, Bisected.Half.BOTTOM);
        c.trapdoor(cx - 1, by + 1, cz + 3, Material.SPRUCE_TRAPDOOR, BlockFace.SOUTH, true, Bisected.Half.BOTTOM);
        c.campfire(cx + 2, by + 1, cz + 2, Material.CAMPFIRE, false);
        c.lantern(cx, by + 2, cz - 1, p.lamp, true);
    }

    private static void buildMineShaft(Canvas c, int cx, int by, int cz, WealthTier tier, Palette p) {
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                c.set(cx + x, by, cz + z, c.pick(Material.COBBLESTONE, Material.GRAVEL, Material.ANDESITE));
            }
        }
        // Sculpted Craggy Quarry Mound with Embedded Ores
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= -2; z++) {
                int h = 4 - Math.abs(x) / 2;
                for (int y = 1; y <= h; y++) {
                    if (Math.abs(x) <= 1 && y <= 2 && z >= -3) {
                        c.set(cx + x, by + y, cz + z, Material.AIR);
                        continue;
                    }
                    Material m = c.pick(Material.STONE, Material.COBBLESTONE, Material.ANDESITE);
                    if (c.rng.nextInt(7) == 0) m = Material.COAL_ORE;
                    if (c.rng.nextInt(9) == 0) m = Material.IRON_ORE;
                    if (tier.ordinal() >= WealthTier.RICH.ordinal() && c.rng.nextInt(14) == 0) m = Material.GOLD_ORE;
                    if (tier == WealthTier.EMPIRE && c.rng.nextInt(18) == 0) m = Material.DIAMOND_ORE;
                    c.set(cx + x, by + y, cz + z, m);
                }
            }
        }
        // Timber Mine Portal Supports + Rails + Blast Furnace
        for (int y = 1; y <= 3; y++) {
            c.set(cx - 2, by + y, cz - 1, Material.OAK_LOG);
            c.set(cx + 2, by + y, cz - 1, Material.OAK_LOG);
        }
        for (int x = -2; x <= 2; x++) c.axis(cx + x, by + 3, cz - 1, Material.OAK_LOG, Axis.X);
        c.lantern(cx, by + 2, cz - 1, Material.LANTERN, true);
        for (int z = -3; z <= 2; z++) c.set(cx, by + 1, cz + z, Material.RAIL);
        c.facing(cx + 3, by + 1, cz + 2, Material.BLAST_FURNACE, BlockFace.WEST);
        c.set(cx + 3, by + 1, cz + 1, Material.ANVIL);
    }

    private static void buildBlacksmithForge(Canvas c, int cx, int by, int cz, Palette p) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                c.set(cx + x, by, cz + z, Material.COBBLESTONE);
                if (Math.abs(x) == 2 && Math.abs(z) == 2) {
                    c.set(cx + x, by + 1, cz + z, p.base);
                    c.connect(cx + x, by + 2, cz + z, Material.STONE_BRICK_WALL);
                }
            }
        }
        buildGableRoof(c, cx, by + 3, cz, 3, 3, true, p);
        c.set(cx - 1, by + 1, cz - 1, Material.LAVA);
        c.set(cx - 1, by + 1, cz, Material.IRON_BARS);
        c.set(cx - 2, by + 1, cz - 1, Material.STONE_BRICKS);
        c.set(cx - 1, by + 1, cz - 2, Material.STONE_BRICKS);
        c.set(cx + 1, by + 1, cz, Material.ANVIL);
        c.set(cx + 1, by + 1, cz + 1, Material.GRINDSTONE);
        c.facing(cx, by + 1, cz - 1, Material.BLAST_FURNACE, BlockFace.SOUTH);
    }

    private static void buildImperialArena(Canvas c, int cx, int by, int cz, Palette p) {
        int ar = 8;
        for (int x = -ar; x <= ar; x++) {
            for (int z = -ar; z <= ar; z++) {
                double dist = Math.sqrt(x * x + z * z);
                if (dist <= 5.5) {
                    c.set(cx + x, by, cz + z, c.pick(Material.SAND, Material.SAND, Material.RED_SAND));
                } else if (dist <= 7.0) {
                    c.set(cx + x, by, cz + z, p.base);
                    if (Math.abs(x) > 1 && Math.abs(z) > 1) {
                        c.set(cx + x, by + 1, cz + z, Material.POLISHED_BLACKSTONE_BRICKS);
                    }
                } else if (dist <= 8.5) {
                    c.set(cx + x, by + 1, cz + z, p.pillar);
                    c.set(cx + x, by + 2, cz + z, p.trim);
                    if ((x + z) % 4 == 0) c.lantern(cx + x, by + 3, cz + z, p.lamp, false);
                }
            }
        }
    }

    // --------------------------------------------------------- Detailed Residential Plots & Houses

    private static void appendEmptyPlot(Canvas c, int cx, int by, int cz, Palette p) {
        int r = 4;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                c.set(cx + x, by, cz + z, Material.GRASS_BLOCK);
                if (Math.abs(x) == r || Math.abs(z) == r) {
                    if (z == r && Math.abs(x) <= 1) {
                        c.set(cx + x, by, cz + z, p.roadA);
                    } else if (Math.abs(x) == r && Math.abs(z) == r) {
                        c.set(cx + x, by + 1, cz + z, p.base);
                        c.lantern(cx + x, by + 2, cz + z, p.lamp, false);
                    } else {
                        c.connect(cx + x, by + 1, cz + z, Material.OAK_FENCE);
                    }
                } else if (c.rng.nextInt(9) == 0) {
                    c.set(cx + x, by + 1, cz + z, c.pick(p.flowerA, p.flowerB));
                }
            }
        }
        c.sign(cx, by + 1, cz + r + 1, Material.OAK_SIGN, BlockFace.SOUTH);
    }

    private static void appendDetailedHouse(Canvas c, int cx, int by, int cz, int style, String owner, Palette p) {
        int r = 3;
        int h = 4 + (style >= 2 ? 1 : 0);
        Material wall = switch (style) {
            case 0 -> Material.WHITE_TERRACOTTA;
            case 1 -> Material.STONE_BRICKS;
            case 2 -> Material.BRICKS;
            default -> Material.QUARTZ_BRICKS;
        };
        Material pillar = switch (style) {
            case 0 -> Material.STRIPPED_OAK_LOG;
            case 1 -> Material.STRIPPED_SPRUCE_LOG;
            case 2 -> Material.STRIPPED_DARK_OAK_LOG;
            default -> p.pillar;
        };
        Material roofStair = switch (style) {
            case 0 -> Material.SPRUCE_STAIRS;
            case 1 -> Material.DARK_OAK_STAIRS;
            case 2 -> Material.MANGROVE_STAIRS;
            default -> p.roofStair;
        };
        Material roofSlab = switch (style) {
            case 0 -> Material.SPRUCE_SLAB;
            case 1 -> Material.DARK_OAK_SLAB;
            case 2 -> Material.MANGROVE_SLAB;
            default -> p.roofSlab;
        };

        // Lawn & Stone Path to Door
        for (int x = -r - 1; x <= r + 1; x++) {
            for (int z = -r - 1; z <= r + 1; z++) {
                c.set(cx + x, by, cz + z, (z > r && Math.abs(x) <= 1) ? p.roadA : Material.GRASS_BLOCK);
            }
        }

        // Timber-Framed House Body
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                c.set(cx + x, by, cz + z, Material.SPRUCE_PLANKS);
                boolean edge = Math.abs(x) == r || Math.abs(z) == r;
                boolean corner = Math.abs(x) == r && Math.abs(z) == r;
                boolean door = z == r && x == 0;
                for (int y = 1; y <= h; y++) {
                    if (edge) {
                        if (door && y <= 2) continue;
                        if (corner) {
                            c.set(cx + x, by + y, cz + z, y == 1 ? p.base : pillar);
                        } else if (!door && y == 2 && (x == 0 || z == 0)) {
                            c.connect(cx + x, by + y, cz + z, p.glass);
                        } else {
                            c.set(cx + x, by + y, cz + z, y == 1 ? p.base : wall);
                        }
                    } else {
                        c.set(cx + x, by + y, cz + z, Material.AIR);
                    }
                }
            }
        }

        // Window Shutters & Flower Planter Boxes
        c.trapdoor(cx - 1, by + 2, cz + r + 1, Material.SPRUCE_TRAPDOOR, BlockFace.SOUTH, true, Bisected.Half.BOTTOM);
        c.trapdoor(cx + 1, by + 2, cz + r + 1, Material.SPRUCE_TRAPDOOR, BlockFace.SOUTH, true, Bisected.Half.BOTTOM);
        c.set(cx - r - 1, by + 1, cz, Material.GRASS_BLOCK);
        c.trapdoor(cx - r - 2, by + 1, cz, Material.SPRUCE_TRAPDOOR, BlockFace.WEST, true, Bisected.Half.BOTTOM);
        c.set(cx - r - 1, by + 2, cz, p.flowerA);
        c.set(cx + r + 1, by + 1, cz, Material.GRASS_BLOCK);
        c.trapdoor(cx + r + 2, by + 1, cz, Material.SPRUCE_TRAPDOOR, BlockFace.EAST, true, Bisected.Half.BOTTOM);
        c.set(cx + r + 1, by + 2, cz, p.flowerB);

        // Front Door & Lantern Porch
        c.door(cx, by + 1, cz + r, Material.SPRUCE_DOOR, BlockFace.NORTH, Door.Hinge.LEFT);
        c.lantern(cx - 1, by + 3, cz + r + 1, p.lamp, true);
        c.lantern(cx + 1, by + 3, cz + r + 1, p.lamp, true);

        // Pitched Gable Roof with 1-Block Overhang!
        for (int step = 0; step <= r + 1; step++) {
            int ry = by + h + step;
            int xL = cx - (r + 1) + step;
            int xR = cx + (r + 1) - step;
            for (int z = -r - 1; z <= r + 1; z++) {
                if (xL == xR) {
                    c.slab(xL, ry, cz + z, roofSlab, Slab.Type.BOTTOM);
                } else {
                    c.stair(xL, ry, cz + z, roofStair, BlockFace.EAST, Bisected.Half.BOTTOM);
                    c.stair(xR, ry, cz + z, roofStair, BlockFace.WEST, Bisected.Half.BOTTOM);
                    if (Math.abs(z) == r && step < r + 1) {
                        for (int fx = xL + 1; fx <= xR - 1; fx++) c.set(fx, ry, cz + z, wall);
                    }
                }
            }
        }
        // Smoking Brick Chimney
        for (int y = 1; y <= h + 4; y++) c.set(cx + r - 1, by + y, cz - r + 1, Material.BRICKS);
        c.set(cx + r - 1, by + h + 4, cz - r + 1, Material.HAY_BLOCK);
        c.campfire(cx + r - 1, by + h + 5, cz - r + 1, Material.CAMPFIRE, true);

        // Cozy Furnished Interior
        c.bed(cx - 2, by + 1, cz - 2, Material.RED_BED, BlockFace.NORTH);
        c.facing(cx + 2, by + 1, cz - 2, Material.CHEST, BlockFace.SOUTH);
        c.set(cx + 1, by + 1, cz - 2, Material.CRAFTING_TABLE);
        c.facing(cx, by + 1, cz - 2, Material.FURNACE, BlockFace.SOUTH);
        c.set(cx - 2, by + 1, cz + 1, Material.BOOKSHELF);
        c.set(cx, by + 1, cz, Material.RED_CARPET);
        c.lantern(cx, by + h - 1, cz, p.lamp, true);

        c.sign(cx + 1, by + 1, cz + r + 1, Material.OAK_SIGN, BlockFace.SOUTH);
    }

    private static void writeForSaleSign(Location center, int plotIndex) {
        if (center == null) return;
        Block b = center.getWorld().getBlockAt(center.getBlockX(), center.getBlockY(), center.getBlockZ() + 5);
        if (b.getState() instanceof Sign sign) {
            sign.getSide(Side.FRONT).line(0, Component.text("[FOR SALE]", NamedTextColor.GREEN));
            sign.getSide(Side.FRONT).line(1, Component.text("Plot #" + (plotIndex + 1), NamedTextColor.GOLD));
            sign.getSide(Side.FRONT).line(2, Component.text("Talk to Realtor", NamedTextColor.GRAY));
            sign.update();
        }
    }

    private static void writeHouseSign(Location center, int plotIndex, String owner) {
        if (center == null) return;
        Block b = center.getWorld().getBlockAt(center.getBlockX() + 1, center.getBlockY(), center.getBlockZ() + 4);
        if (b.getState() instanceof Sign sign) {
            sign.getSide(Side.FRONT).line(0, Component.text("[Plot #" + (plotIndex + 1) + "]", NamedTextColor.GOLD));
            sign.getSide(Side.FRONT).line(1, Component.text(owner, NamedTextColor.AQUA));
            sign.update();
        }
    }

    // --------------------------------------------------------- Stash Barrels & Chest Refilling

    public static Map<Location, StashType> getStashLocations(Faction f) {
        Map<Location, StashType> map = new LinkedHashMap<>();
        Location h = f.home();
        if (h == null) return map;
        World w = h.getWorld();
        int bx = h.getBlockX(), by = h.getBlockY(), bz = h.getBlockZ();
        int r = radius(f.tier());

        Location mine = getMineLocation(f);
        map.put(new Location(w, mine.getBlockX() - 3, by + 1, mine.getBlockZ() + 2), StashType.MINER);

        Location witch = getWitchLocation(f);
        map.put(new Location(w, witch.getBlockX() + 2, by + 1, witch.getBlockZ() - 3), StashType.WITCH);

        Location trader = getTraderLocations(f).get(0);
        map.put(new Location(w, trader.getBlockX() - 3, by + 1, trader.getBlockZ() - 2), StashType.MERCHANT);

        map.put(new Location(w, bx - r + 4, by + 1, bz - r + 4), StashType.ARMORY);
        map.put(new Location(w, bx + r - 4, by + 1, bz + r - 4), StashType.SMUGGLER);

        if (f.tier().ordinal() >= WealthTier.SETTLER.ordinal()) {
            map.put(new Location(w, bx - r + 4, by + 1, bz + r - 4), StashType.SMUGGLER);
        }
        if (f.tier().ordinal() >= WealthTier.RICH.ordinal()) {
            map.put(new Location(w, bx + r - 4, by + 1, bz - r + 4), StashType.ARMORY);
            map.put(new Location(w, bx - 26, by + 1, bz - 11), StashType.MERCHANT);
        }
        if (f.tier() == WealthTier.EMPIRE) {
            map.put(new Location(w, bx - 4, by + 1, bz + 15), StashType.SMUGGLER);
            map.put(new Location(w, bx + 4, by + 1, bz - 15), StashType.ARMORY);
        }
        return map;
    }

    public static void refillKeepChests(Faction f) {
        Location h = f.home();
        if (h == null) return;
        WealthTier tier = f.tier();
        Random rng = new Random();

        for (Location cLoc : getCollectorChestLocations(f)) {
            Block b = cLoc.getBlock();
            if (b.getState() instanceof Container chest) {
                Inventory inv = chest.getInventory();
                if (inv.firstEmpty() != -1 && countItems(inv) < 4) {
                    fillKeepSupplies(inv, tier, rng);
                }
            }
        }
        for (Map.Entry<Location, StashType> e : getStashLocations(f).entrySet()) {
            Block b = e.getKey().getBlock();
            if (b.getState() instanceof Container barrel) {
                Inventory inv = barrel.getInventory();
                if (inv.isEmpty()) fillStashBarrel(inv, e.getValue(), tier, rng);
            }
        }
    }

    private static int countItems(Inventory inv) {
        int count = 0;
        for (ItemStack it : inv.getContents()) if (it != null && it.getType() != Material.AIR) count++;
        return count;
    }

    private static void fillKeepSupplies(Inventory inv, WealthTier tier, Random rng) {
        inv.addItem(new ItemStack(Material.BREAD, 6 + rng.nextInt(8)));
        inv.addItem(new ItemStack(Material.ARROW, 12 + rng.nextInt(16)));
        switch (tier) {
            case POOR -> {
                inv.addItem(new ItemStack(Material.IRON_INGOT, 3 + rng.nextInt(4)));
                inv.addItem(new ItemStack(Material.OAK_LOG, 8));
            }
            case SETTLER -> {
                inv.addItem(new ItemStack(Material.IRON_INGOT, 6 + rng.nextInt(6)));
                inv.addItem(new ItemStack(Material.EMERALD, 3 + rng.nextInt(5)));
            }
            case RICH -> {
                inv.addItem(new ItemStack(Material.DIAMOND, 2 + rng.nextInt(4)));
                inv.addItem(new ItemStack(Material.GOLDEN_APPLE, 2 + rng.nextInt(3)));
                inv.addItem(new ItemStack(Material.EMERALD, 8 + rng.nextInt(8)));
            }
            case EMPIRE -> {
                inv.addItem(new ItemStack(Material.DIAMOND, 5 + rng.nextInt(6)));
                inv.addItem(new ItemStack(Material.NETHERITE_SCRAP, 1 + rng.nextInt(2)));
                inv.addItem(new ItemStack(Material.GOLDEN_APPLE, 4 + rng.nextInt(4)));
            }
        }
    }

    private static void fillStashBarrel(Inventory inv, StashType type, WealthTier tier, Random rng) {
        int mult = 1 + tier.ordinal();
        switch (type) {
            case MINER -> {
                inv.addItem(new ItemStack(Material.COAL, 8 * mult));
                inv.addItem(new ItemStack(Material.RAW_IRON, 4 * mult));
                inv.addItem(new ItemStack(Material.TNT, 1 + tier.ordinal()));
                if (tier.ordinal() >= 2) inv.addItem(new ItemStack(Material.DIAMOND, 1 + rng.nextInt(3)));
            }
            case WITCH -> {
                inv.addItem(new ItemStack(Material.EXPERIENCE_BOTTLE, 4 * mult));
                inv.addItem(new ItemStack(Material.LAPIS_LAZULI, 6 * mult));
                inv.addItem(new ItemStack(Material.BLAZE_POWDER, 2 * mult));
                inv.addItem(makePotion(PotionType.STRONG_HEALING));
                if (tier.ordinal() >= 2) inv.addItem(enchantedBook(Enchantment.UNBREAKING, 2 + rng.nextInt(2)));
            }
            case SMUGGLER -> {
                inv.addItem(new ItemStack(Material.ENDER_PEARL, 1 + tier.ordinal()));
                inv.addItem(new ItemStack(Material.EMERALD, 4 * mult));
                inv.addItem(new ItemStack(Material.GOLDEN_APPLE, 1 + tier.ordinal()));
                if (tier == WealthTier.EMPIRE) inv.addItem(new ItemStack(Material.TOTEM_OF_UNDYING, 1));
            }
            case ARMORY -> {
                inv.addItem(new ItemStack(Material.ARROW, 16 * mult));
                inv.addItem(new ItemStack(Material.SHIELD, 1));
                inv.addItem(new ItemStack(tier.ordinal() >= 2 ? Material.DIAMOND_SWORD : Material.IRON_SWORD, 1));
                if (tier.ordinal() >= 2) inv.addItem(enchantedBook(Enchantment.SHARPNESS, 2 + rng.nextInt(3)));
            }
            case MERCHANT -> {
                inv.addItem(new ItemStack(Material.EMERALD, 5 * mult));
                inv.addItem(new ItemStack(Material.GOLDEN_CARROT, 6 * mult));
                inv.addItem(new ItemStack(Material.GOLD_INGOT, 3 * mult));
            }
        }
    }

    private static ItemStack makePotion(PotionType type) {
        ItemStack pot = new ItemStack(Material.POTION);
        if (pot.getItemMeta() instanceof PotionMeta pm) {
            pm.setBasePotionType(type);
            pot.setItemMeta(pm);
        }
        return pot;
    }

    private static ItemStack enchantedBook(Enchantment ench, int lvl) {
        ItemStack book = new ItemStack(Material.ENCHANTED_BOOK);
        if (book.getItemMeta() instanceof EnchantmentStorageMeta meta) {
            meta.addStoredEnchant(ench, lvl, true);
            book.setItemMeta(meta);
        }
        return book;
    }

    // --------------------------------------------------------- Lazy Terrain Clear + Batched Block Queue

    private static void enqueueJob(BuildJob job) {
        if (pluginRef == null || !pluginRef.isEnabled()) {
            for (int x = -job.clearRadius; x <= job.clearRadius; x++) {
                for (int z = -job.clearRadius; z <= job.clearRadius; z++) {
                    for (int y = 1; y <= 34; y++) {
                        Block b = job.world.getBlockAt(job.bx + x, job.by + y, job.bz + z);
                        if (b.getType() != Material.AIR) b.setType(Material.AIR, false);
                    }
                }
            }
            for (BlockOp op : job.ops) job.world.getBlockAt(op.x, op.y, op.z).setBlockData(op.data, op.physics);
            if (job.onComplete != null) job.onComplete.run();
            return;
        }

        JOB_QUEUE.add(job);
        if (queueTask == null || queueTask.isCancelled()) {
            queueTask = Bukkit.getScheduler().runTaskTimer(pluginRef, () -> {
                int writeBudget = 4500;
                int scanBudget = 32000;

                while (writeBudget > 0 && scanBudget > 0 && !JOB_QUEUE.isEmpty()) {
                    BuildJob cur = JOB_QUEUE.peek();

                    if (!cur.clearingDone) {
                        while (!cur.clearingDone && writeBudget > 0 && scanBudget > 0) {
                            int wx = cur.bx + cur.clearX;
                            int wz = cur.bz + cur.clearZ;
                            for (int y = 1; y <= 34; y++) {
                                scanBudget--;
                                Block b = cur.world.getBlockAt(wx, cur.by + y, wz);
                                if (b.getType() != Material.AIR) {
                                    b.setType(Material.AIR, false);
                                    writeBudget--;
                                }
                            }
                            cur.clearZ++;
                            if (cur.clearZ > cur.clearRadius) {
                                cur.clearZ = -cur.clearRadius;
                                cur.clearX++;
                                if (cur.clearX > cur.clearRadius) cur.clearingDone = true;
                            }
                        }
                        continue;
                    }

                    while (writeBudget > 0 && scanBudget > 0 && cur.index < cur.ops.size()) {
                        BlockOp op = cur.ops.get(cur.index++);
                        scanBudget--;
                        Block b = cur.world.getBlockAt(op.x, op.y, op.z);
                        if (!b.getBlockData().matches(op.data)) {
                            b.setBlockData(op.data, op.physics);
                            writeBudget--;
                        }
                    }

                    if (cur.index >= cur.ops.size()) {
                        JOB_QUEUE.poll();
                        if (cur.onComplete != null) cur.onComplete.run();
                    }
                }

                if (JOB_QUEUE.isEmpty() && queueTask != null) {
                    queueTask.cancel();
                    queueTask = null;
                }
            }, 1L, 1L);
        }
    }
}
