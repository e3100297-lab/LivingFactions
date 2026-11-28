package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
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

    private record BlockOp(int x, int y, int z, Material mat) {}

    private static class BuildJob {
        final World world;
        final List<BlockOp> ops;
        final Runnable onComplete;
        int index = 0;

        BuildJob(World world, List<BlockOp> ops, Runnable onComplete) {
            this.world = world;
            this.ops = ops;
            this.onComplete = onComplete;
        }
    }

    private static final Queue<BuildJob> JOB_QUEUE = new ArrayDeque<>();
    private static BukkitTask queueTask;
    private static Plugin pluginRef;

    public static void init(Plugin plugin) {
        pluginRef = plugin;
    }

    public static int radius(WealthTier t) {
        return switch (t) {
            case POOR -> 22;     // 45x45 Frontier Camp
            case SETTLER -> 34;  // 69x69 Walled Town
            case RICH -> 48;     // 97x97 Grand City
            case EMPIRE -> 64;   // 129x129 Imperial Kingdom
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
        list.add(new Location(w, bx - 11.5, by + 1, bz - 8.5));
        if (f.tier().ordinal() >= WealthTier.RICH.ordinal()) {
            list.add(new Location(w, bx - 21.5, by + 1, bz - 8.5));
        }
        return list;
    }

    public static Location getWitchLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int off = f.tier().ordinal() >= WealthTier.RICH.ordinal() ? 16 : 11;
        return new Location(h.getWorld(), h.getBlockX() + off + 0.5, h.getBlockY() + 1, h.getBlockZ() - off + 0.5);
    }

    public static Location getHouseBrokerLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int off = f.tier() == WealthTier.POOR ? 7 : 12;
        return new Location(h.getWorld(), h.getBlockX() + off + 0.5, h.getBlockY() + 1, h.getBlockZ() + 5.5);
    }

    public static Location getLumberYardLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int r = radius(f.tier());
        return new Location(h.getWorld(), h.getBlockX() - (r - 8) + 0.5, h.getBlockY() + 1, h.getBlockZ() - (r - 10) + 0.5);
    }

    public static Location getMineLocation(Faction f) {
        Location h = f.home();
        if (h == null) return null;
        int r = radius(f.tier());
        return new Location(h.getWorld(), h.getBlockX() + (r - 8) + 0.5, h.getBlockY() + 1, h.getBlockZ() - (r - 10) + 0.5);
    }

    public static Location getPlotCenter(Faction f, int plotIndex) {
        Location h = f.home();
        if (h == null) return null;
        int[][] offsets = switch (f.tier()) {
            case POOR -> new int[][]{{-8, 14}, {-16, 8}, {8, 14}, {16, 8}};
            case SETTLER -> new int[][]{{-11, 13}, {-22, 13}, {11, 13}, {22, 13}};
            case RICH -> new int[][]{{-14, 15}, {-29, 15}, {14, 15}, {29, 15}};
            case EMPIRE -> new int[][]{{-18, 18}, {-38, 18}, {18, 18}, {38, 18}};
        };
        int idx = Math.max(0, Math.min(3, plotIndex));
        return new Location(h.getWorld(),
                h.getBlockX() + offsets[idx][0] + 0.5,
                h.getBlockY() + 1,
                h.getBlockZ() + offsets[idx][1] + 0.5);
    }

    public static List<Location> getCivilianHangouts(Faction f) {
        Location h = f.home();
        if (h == null) return Collections.emptyList();
        int kh = keepHalf(f.tier());
        int bx = h.getBlockX(), by = h.getBlockY(), bz = h.getBlockZ();
        World w = h.getWorld();
        List<Location> list = new ArrayList<>();
        list.add(new Location(w, bx + 0.5, by + 1, bz + kh + 5.5)); // Central Fountain Plaza
        list.addAll(getTraderLocations(f));
        list.add(getHouseBrokerLocation(f));
        for (int i = 0; i < 4; i++) list.add(getPlotCenter(f, i));
        return list;
    }

    // --------------------------------------------------------- Kingdom Generation

    public static void buildOrUpgradeBase(Faction f) {
        Location home = f.home();
        if (home == null) return;
        World w = home.getWorld();
        int bx = home.getBlockX(), by = home.getBlockY(), bz = home.getBlockZ();
        WealthTier tier = f.tier();
        int r = radius(tier);
        int kh = keepHalf(tier);

        Material wallMat = switch (tier) {
            case POOR -> Material.OAK_LOG;
            case SETTLER -> Material.STONE_BRICKS;
            case RICH -> Material.DEEPSLATE_BRICKS;
            case EMPIRE -> Material.POLISHED_BLACKSTONE_BRICKS;
        };
        Material trimMat = switch (tier) {
            case POOR -> Material.SPRUCE_PLANKS;
            case SETTLER -> Material.CRACKED_STONE_BRICKS;
            case RICH -> Material.GOLD_BLOCK;
            case EMPIRE -> Material.CRYING_OBSIDIAN;
        };
        Material roadMat = switch (tier) {
            case POOR -> Material.DIRT_PATH;
            case SETTLER -> Material.COBBLESTONE;
            case RICH -> Material.STONE_BRICKS;
            case EMPIRE -> Material.DEEPSLATE_TILES;
        };
        Material groundMat = switch (tier) {
            case POOR, SETTLER -> Material.GRASS_BLOCK;
            case RICH -> Material.MOSS_BLOCK;
            case EMPIRE -> Material.GRASS_BLOCK;
        };

        List<BlockOp> ops = new ArrayList<>(40000);

        // 1. Level open-air terrain & build wide avenues
        int roadHalf = tier.ordinal() >= WealthTier.RICH.ordinal() ? 2 : 1;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                int wx = bx + x, wz = bz + z;
                for (int y = 1; y <= 18; y++) {
                    if (w.getBlockAt(wx, by + y, wz).getType() != Material.AIR) {
                        ops.add(new BlockOp(wx, by + y, wz, Material.AIR));
                    }
                }
                for (int d = -2; d <= 0; d++) {
                    Material floor = d < 0 ? Material.DIRT : groundMat;
                    if (d == 0 && (Math.abs(x) <= roadHalf || Math.abs(z) <= roadHalf
                            || Math.abs(Math.abs(x) - (r - 5)) <= 1 || Math.abs(Math.abs(z) - (r - 5)) <= 1)) {
                        floor = roadMat;
                    }
                    if (w.getBlockAt(wx, by + d, wz).getType() != floor) {
                        ops.add(new BlockOp(wx, by + d, wz, floor));
                    }
                }
            }
        }

        // 2. Central Plaza Fountain South of Keep
        int plazaZ = bz + kh + 5;
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                if (x * x + z * z <= 18) ops.add(new BlockOp(bx + x, by, plazaZ + z, roadMat));
            }
        }
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                ops.add(new BlockOp(bx + x, by, plazaZ + z, wallMat));
                ops.add(new BlockOp(bx + x, by + 1, plazaZ + z, (x == 0 && z == 0) ? trimMat : Material.WATER));
            }
        }
        ops.add(new BlockOp(bx, by + 2, plazaZ, trimMat));
        ops.add(new BlockOp(bx, by + 3, plazaZ, Material.LANTERN));

        // 3. Outer Perimeter Wall, Wide Open Gates, Corner Bastion Towers & Armory Stashes
        int wallH = switch (tier) { case POOR -> 3; case SETTLER -> 5; case RICH -> 7; case EMPIRE -> 9; };
        int gateHalf = tier.ordinal() >= WealthTier.RICH.ordinal() ? 4 : 3;
        for (int i = -r; i <= r; i++) {
            boolean isGate = Math.abs(i) <= gateHalf;
            for (int y = 1; y <= wallH; y++) {
                if (isGate && y <= wallH - 1) continue;
                if (tier == WealthTier.POOR && !isGate && y == wallH && (i % 2 == 0)) continue; // jagged frontier stakes
                ops.add(new BlockOp(bx + i, by + y, bz - r, wallMat));
                ops.add(new BlockOp(bx + i, by + y, bz + r, wallMat));
                ops.add(new BlockOp(bx - r, by + y, bz + i, wallMat));
                ops.add(new BlockOp(bx + r, by + y, bz + i, wallMat));
            }
            if (!isGate && Math.abs(i) % 2 == 0) {
                ops.add(new BlockOp(bx + i, by + wallH + 1, bz - r, trimMat));
                ops.add(new BlockOp(bx + i, by + wallH + 1, bz + r, trimMat));
                ops.add(new BlockOp(bx - r, by + wallH + 1, bz + i, trimMat));
                ops.add(new BlockOp(bx + r, by + wallH + 1, bz + i, trimMat));
            }
            if (!isGate && Math.abs(i) % 8 == 0) {
                ops.add(new BlockOp(bx + i, by + wallH + 2, bz - r, Material.LANTERN));
                ops.add(new BlockOp(bx + i, by + wallH + 2, bz + r, Material.LANTERN));
            }
        }
        // 4 Corner Bastion Watchtowers
        int[][] corners = {{-r + 2, -r + 2}, {r - 2, -r + 2}, {-r + 2, r - 2}, {r - 2, r - 2}};
        for (int[] c : corners) {
            buildWatchtower(ops, bx + c[0], by, bz + c[1], wallH + 4, wallMat, trimMat);
        }

        // 4. Spacious Multi-Floor Central Keep + Collector Storage Vaults
        int keepH = switch (tier) { case POOR -> 6; case SETTLER -> 9; case RICH -> 13; case EMPIRE -> 16; };
        for (int x = -kh; x <= kh; x++) {
            for (int z = -kh; z <= kh; z++) {
                ops.add(new BlockOp(bx + x, by, bz + z, roadMat));
                boolean edge = Math.abs(x) == kh || Math.abs(z) == kh;
                boolean door = z == kh && Math.abs(x) <= 1;
                for (int y = 1; y <= keepH; y++) {
                    if (edge) {
                        if (door && y <= 3) continue;
                        if (!door && (y == 3 || y == 8) && (Math.abs(x) == 2 || Math.abs(z) == 2)) {
                            ops.add(new BlockOp(bx + x, by + y, bz + z, Material.GLASS_PANE));
                        } else {
                            ops.add(new BlockOp(bx + x, by + y, bz + z, (y == keepH && (x + z) % 2 == 0) ? trimMat : wallMat));
                        }
                    } else if (y == keepH || (tier.ordinal() >= WealthTier.RICH.ordinal() && y == 6 && (Math.abs(x) > 1 || Math.abs(z) > 1))) {
                        ops.add(new BlockOp(bx + x, by + y, bz + z, Material.DARK_OAK_PLANKS));
                    }
                }
            }
        }
        // Collector Vault Chests inside Keep (West & East interior walls)
        for (int z = -1; z <= 1; z++) {
            ops.add(new BlockOp(bx - kh + 1, by + 1, bz + z, Material.CHEST));
            ops.add(new BlockOp(bx + kh - 1, by + 1, bz + z, Material.CHEST));
        }
        ops.add(new BlockOp(bx, by + 1, bz - kh + 1, trimMat));
        ops.add(new BlockOp(bx, by + 2, bz - kh + 1, Material.ENCHANTING_TABLE));
        ops.add(new BlockOp(bx - 2, by + 4, bz, Material.LANTERN));
        ops.add(new BlockOp(bx + 2, by + 4, bz, Material.LANTERN));

        // 5. Market Bazaar (North-West District)
        buildMarketStall(ops, bx - 11, by, bz - 9, Material.RED_WOOL, Material.WHITE_WOOL);
        if (tier.ordinal() >= WealthTier.RICH.ordinal()) {
            buildMarketStall(ops, bx - 21, by, bz - 9, Material.BLUE_WOOL, Material.YELLOW_WOOL);
        }

        // 6. Arcane Witch Hut / Sanctum (North-East District)
        Location witchLoc = getWitchLocation(f);
        buildWitchSanctum(ops, witchLoc.getBlockX(), by, witchLoc.getBlockZ(), tier);

        // 7. Real Estate / House Broker Pavilion (South-East Plaza)
        Location brokerLoc = getHouseBrokerLocation(f);
        buildBrokerBooth(ops, brokerLoc.getBlockX(), by, brokerLoc.getBlockZ(), trimMat);

        // 8. Lumber & Supply Camp (Outer North-West)
        Location lumber = getLumberYardLocation(f);
        buildLumberYard(ops, lumber.getBlockX(), by, lumber.getBlockZ());

        // 9. Quarry & Mine Shaft (Outer North-East)
        Location mine = getMineLocation(f);
        buildMineShaft(ops, mine.getBlockX(), by, mine.getBlockZ(), tier);

        // 10. 4 Purchasable Residential Plots (+ Pre-built Civilian Townhomes on higher tiers)
        for (int i = 0; i < 4; i++) {
            Location plot = getPlotCenter(f, i);
            if (f.houseOwners.containsKey(i)) {
                appendPlayerHouseOps(ops, plot.getBlockX(), by, plot.getBlockZ(), i, f.houseOwnerNames.getOrDefault(i, "Owner"));
            } else {
                appendEmptyPlotOps(ops, plot.getBlockX(), by, plot.getBlockZ(), i);
            }
        }
        if (tier.ordinal() >= WealthTier.SETTLER.ordinal()) {
            appendPlayerHouseOps(ops, bx - 11, by, bz + 24, 0, "Citizen");
            appendPlayerHouseOps(ops, bx + 11, by, bz + 24, 1, "Citizen");
        }
        if (tier.ordinal() >= WealthTier.RICH.ordinal()) {
            appendPlayerHouseOps(ops, bx - 28, by, bz + 30, 1, "Guardhouse");
            appendPlayerHouseOps(ops, bx + 28, by, bz + 30, 2, "Artisan");
        }
        if (tier == WealthTier.EMPIRE) {
            appendPlayerHouseOps(ops, bx - 38, by, bz + 38, 2, "Noble");
            appendPlayerHouseOps(ops, bx + 38, by, bz + 38, 3, "Commander");
        }

        // 11. Hidden Stash Barrels around the Kingdom
        Map<Location, StashType> stashes = getStashLocations(f);
        for (Location sLoc : stashes.keySet()) {
            ops.add(new BlockOp(sLoc.getBlockX(), sLoc.getBlockY(), sLoc.getBlockZ(), Material.BARREL));
        }

        enqueueJob(new BuildJob(w, ops, () -> {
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
        List<BlockOp> ops = new ArrayList<>();
        appendPlayerHouseOps(ops, center.getBlockX(), f.home().getBlockY(), center.getBlockZ(), plotIndex, ownerName);
        enqueueJob(new BuildJob(center.getWorld(), ops, () -> writeHouseSign(center, plotIndex, ownerName)));
    }

    // --------------------------------------------------------- District Builders

    private static void buildWatchtower(List<BlockOp> ops, int cx, int by, int cz, int h, Material wall, Material trim) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                boolean edge = Math.abs(x) == 2 || Math.abs(z) == 2;
                for (int y = 1; y <= h; y++) {
                    if (edge) {
                        if (y <= 2 && x == 0 && z == 2) continue;
                        ops.add(new BlockOp(cx + x, by + y, cz + z, (y == h && (x + z) % 2 == 0) ? trim : wall));
                    } else if (y == h - 1) {
                        ops.add(new BlockOp(cx + x, by + y, cz + z, Material.OAK_PLANKS));
                    }
                }
            }
        }
        ops.add(new BlockOp(cx, by + h, cz, Material.LANTERN));
    }

    private static void buildMarketStall(List<BlockOp> ops, int cx, int by, int cz, Material woolA, Material woolB) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -1; z <= 1; z++) {
                ops.add(new BlockOp(cx + x, by, cz + z, Material.COBBLESTONE));
                boolean corner = Math.abs(x) == 2 && Math.abs(z) == 1;
                if (corner) {
                    ops.add(new BlockOp(cx + x, by + 1, cz + z, Material.OAK_FENCE));
                    ops.add(new BlockOp(cx + x, by + 2, cz + z, Material.OAK_FENCE));
                }
                ops.add(new BlockOp(cx + x, by + 3, cz + z, (x % 2 == 0) ? woolA : woolB));
            }
        }
        ops.add(new BlockOp(cx - 1, by + 1, cz + 1, Material.CRAFTING_TABLE));
        ops.add(new BlockOp(cx + 1, by + 1, cz + 1, Material.BARREL));
        ops.add(new BlockOp(cx, by + 2, cz + 1, Material.LANTERN));
    }

    private static void buildWitchSanctum(List<BlockOp> ops, int cx, int by, int cz, WealthTier tier) {
        int r = tier.ordinal() >= WealthTier.RICH.ordinal() ? 4 : 3;
        int h = tier.ordinal() >= WealthTier.RICH.ordinal() ? 8 : 5;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                ops.add(new BlockOp(cx + x, by, cz + z, Material.MOSSY_COBBLESTONE));
                boolean edge = Math.abs(x) == r || Math.abs(z) == r;
                boolean door = z == r && x == 0;
                for (int y = 1; y <= h; y++) {
                    if (edge) {
                        if (door && y <= 2) continue;
                        ops.add(new BlockOp(cx + x, by + y, cz + z,
                                (y == h || Math.abs(x) == r && Math.abs(z) == r) ? Material.DARK_OAK_LOG : Material.PURPLE_TERRACOTTA));
                    } else if (y == h) {
                        ops.add(new BlockOp(cx + x, by + y, cz + z, Material.DARK_OAK_PLANKS));
                    }
                }
            }
        }
        // Pointed witch roof
        for (int x = -r + 1; x <= r - 1; x++) {
            for (int z = -r + 1; z <= r - 1; z++) {
                ops.add(new BlockOp(cx + x, by + h + 1, cz + z, Material.AMETHYST_BLOCK));
            }
        }
        ops.add(new BlockOp(cx, by + h + 2, cz, Material.CRYING_OBSIDIAN));
        ops.add(new BlockOp(cx, by + h + 3, cz, Material.SOUL_LANTERN));
        ops.add(new BlockOp(cx - 1, by + 1, cz - 1, Material.BREWING_STAND));
        ops.add(new BlockOp(cx + 1, by + 1, cz - 1, Material.CAULDRON));
        ops.add(new BlockOp(cx, by + 1, cz - 1, Material.ENCHANTING_TABLE));
    }

    private static void buildBrokerBooth(List<BlockOp> ops, int cx, int by, int cz, Material trim) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                ops.add(new BlockOp(cx + x, by, cz + z, Material.SMOOTH_STONE));
                if (Math.abs(x) == 2 && Math.abs(z) == 2) {
                    ops.add(new BlockOp(cx + x, by + 1, cz + z, Material.SPRUCE_FENCE));
                    ops.add(new BlockOp(cx + x, by + 2, cz + z, Material.SPRUCE_FENCE));
                }
                ops.add(new BlockOp(cx + x, by + 3, cz + z, (Math.abs(x) <= 1 && Math.abs(z) <= 1) ? trim : Material.DARK_OAK_SLAB));
            }
        }
        ops.add(new BlockOp(cx, by + 1, cz - 1, Material.LECTERN));
        ops.add(new BlockOp(cx + 1, by + 2, cz + 2, Material.LANTERN));
    }

    private static void buildLumberYard(List<BlockOp> ops, int cx, int by, int cz) {
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                ops.add(new BlockOp(cx + x, by, cz + z, Material.COARSE_DIRT));
            }
        }
        for (int x = -2; x <= 0; x++) {
            ops.add(new BlockOp(cx + x, by + 1, cz - 2, Material.OAK_LOG));
            ops.add(new BlockOp(cx + x, by + 1, cz - 1, Material.OAK_LOG));
            ops.add(new BlockOp(cx + x, by + 2, cz - 2, Material.SPRUCE_LOG));
        }
        ops.add(new BlockOp(cx + 2, by + 1, cz - 2, Material.HAY_BLOCK));
        ops.add(new BlockOp(cx + 2, by + 1, cz - 1, Material.HAY_BLOCK));
        ops.add(new BlockOp(cx + 2, by + 1, cz + 1, Material.CAMPFIRE));
        ops.add(new BlockOp(cx - 2, by + 1, cz + 2, Material.CRAFTING_TABLE));
    }

    private static void buildMineShaft(List<BlockOp> ops, int cx, int by, int cz, WealthTier tier) {
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                ops.add(new BlockOp(cx + x, by, cz + z, Material.COBBLESTONE));
            }
        }
        // Stone mound + ore veins around mine mouth
        for (int x = -3; x <= 3; x++) {
            for (int y = 1; y <= 4; y++) {
                if (Math.abs(x) <= 1 && y <= 2) continue;
                Material m = Material.STONE;
                if ((x + y) % 5 == 0) m = Material.IRON_ORE;
                if (tier.ordinal() >= WealthTier.RICH.ordinal() && x == 2 && y == 2) m = Material.GOLD_ORE;
                if (tier == WealthTier.EMPIRE && x == -2 && y == 2) m = Material.DIAMOND_ORE;
                ops.add(new BlockOp(cx + x, by + y, cz - 3, m));
            }
        }
        ops.add(new BlockOp(cx - 1, by + 1, cz - 2, Material.OAK_FENCE));
        ops.add(new BlockOp(cx + 1, by + 1, cz - 2, Material.OAK_FENCE));
        ops.add(new BlockOp(cx - 1, by + 2, cz - 2, Material.OAK_FENCE));
        ops.add(new BlockOp(cx + 1, by + 2, cz - 2, Material.OAK_FENCE));
        ops.add(new BlockOp(cx, by + 3, cz - 2, Material.LANTERN));
        ops.add(new BlockOp(cx, by + 1, cz, Material.RAIL));
        ops.add(new BlockOp(cx, by + 1, cz - 1, Material.RAIL));
        ops.add(new BlockOp(cx + 2, by + 1, cz + 2, Material.BLAST_FURNACE));
    }

    private static void appendEmptyPlotOps(List<BlockOp> ops, int cx, int by, int cz, int plotIndex) {
        int r = 3;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                for (int y = 1; y <= 7; y++) ops.add(new BlockOp(cx + x, by + y, cz + z, Material.AIR));
                ops.add(new BlockOp(cx + x, by, cz + z, Material.GRASS_BLOCK));
                if (Math.abs(x) == r || Math.abs(z) == r) {
                    if (!(z == r && Math.abs(x) <= 1)) {
                        ops.add(new BlockOp(cx + x, by + 1, cz + z, Material.OAK_FENCE));
                    }
                }
            }
        }
        ops.add(new BlockOp(cx - r, by + 2, cz + r, Material.TORCH));
        ops.add(new BlockOp(cx + r, by + 2, cz + r, Material.TORCH));
        ops.add(new BlockOp(cx, by + 1, cz + r + 1, Material.OAK_SIGN));
    }

    private static void appendPlayerHouseOps(List<BlockOp> ops, int cx, int by, int cz, int plotIndex, String owner) {
        int r = 3;
        int h = 4 + Math.min(3, plotIndex);
        Material wall = switch (plotIndex) {
            case 0 -> Material.OAK_PLANKS;
            case 1 -> Material.STONE_BRICKS;
            case 2 -> Material.BRICKS;
            default -> Material.DEEPSLATE_BRICKS;
        };
        Material roof = switch (plotIndex) {
            case 0 -> Material.SPRUCE_PLANKS;
            case 1 -> Material.DARK_OAK_PLANKS;
            case 2 -> Material.MANGROVE_PLANKS;
            default -> Material.QUARTZ_BLOCK;
        };
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                ops.add(new BlockOp(cx + x, by, cz + z, Material.SPRUCE_PLANKS));
                boolean edge = Math.abs(x) == r || Math.abs(z) == r;
                boolean door = z == r && x == 0;
                for (int y = 1; y <= h; y++) {
                    if (edge) {
                        if (door && y <= 2) continue;
                        if (!door && y == 2 && (x == 0 || z == 0)) {
                            ops.add(new BlockOp(cx + x, by + y, cz + z, Material.GLASS_PANE));
                        } else {
                            ops.add(new BlockOp(cx + x, by + y, cz + z, (Math.abs(x) == r && Math.abs(z) == r) ? Material.OAK_LOG : wall));
                        }
                    } else if (y == h) {
                        ops.add(new BlockOp(cx + x, by + y, cz + z, roof));
                    } else {
                        ops.add(new BlockOp(cx + x, by + y, cz + z, Material.AIR));
                    }
                }
            }
        }
        ops.add(new BlockOp(cx - 2, by + 1, cz - 2, Material.RED_BED));
        ops.add(new BlockOp(cx + 2, by + 1, cz - 2, Material.CHEST));
        ops.add(new BlockOp(cx + 1, by + 1, cz - 2, Material.CRAFTING_TABLE));
        ops.add(new BlockOp(cx - 1, by + 1, cz - 2, Material.FURNACE));
        ops.add(new BlockOp(cx, by + 3, cz, Material.LANTERN));
        ops.add(new BlockOp(cx + 1, by + 1, cz + r + 1, Material.OAK_SIGN));
    }

    private static void writeForSaleSign(Location center, int plotIndex) {
        if (center == null) return;
        Block b = center.getWorld().getBlockAt(center.getBlockX(), center.getBlockY(), center.getBlockZ() + 4);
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
        map.put(new Location(w, witch.getBlockX() + 2, by + 1, witch.getBlockZ() - 2), StashType.WITCH);

        map.put(new Location(w, bx - 13, by + 1, bz - 10), StashType.MERCHANT);
        map.put(new Location(w, bx - r + 3, by + 1, bz - r + 3), StashType.ARMORY);
        map.put(new Location(w, bx + r - 3, by + 1, bz + r - 3), StashType.SMUGGLER);

        if (f.tier().ordinal() >= WealthTier.SETTLER.ordinal()) {
            map.put(new Location(w, bx - r + 3, by + 1, bz + r - 3), StashType.SMUGGLER);
        }
        if (f.tier().ordinal() >= WealthTier.RICH.ordinal()) {
            map.put(new Location(w, bx + r - 3, by + 1, bz - r + 3), StashType.ARMORY);
            map.put(new Location(w, bx - 23, by + 1, bz - 10), StashType.MERCHANT);
        }
        if (f.tier() == WealthTier.EMPIRE) {
            map.put(new Location(w, bx - 4, by + 1, bz + 12), StashType.SMUGGLER);
            map.put(new Location(w, bx + 4, by + 1, bz - 14), StashType.ARMORY);
        }
        return map;
    }

    public static void refillKeepChests(Faction f) {
        Location h = f.home();
        if (h == null) return;
        WealthTier tier = f.tier();
        Random rng = new Random();

        // Keep chests: add modest base supplies only if nearly empty so collector deposits aren't wiped
        for (Location cLoc : getCollectorChestLocations(f)) {
            Block b = cLoc.getBlock();
            if (b.getState() instanceof Container chest) {
                Inventory inv = chest.getInventory();
                if (inv.firstEmpty() != -1 && countItems(inv) < 4) {
                    fillKeepSupplies(inv, tier, rng);
                }
            }
        }

        // Hidden Stash Barrels around the kingdom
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

    // --------------------------------------------------------- Batched Block Queue

    private static void enqueueJob(BuildJob job) {
        if (pluginRef == null || !pluginRef.isEnabled()) {
            for (BlockOp op : job.ops) job.world.getBlockAt(op.x, op.y, op.z).setType(op.mat, false);
            if (job.onComplete != null) job.onComplete.run();
            return;
        }
        JOB_QUEUE.add(job);
        if (queueTask == null || queueTask.isCancelled()) {
            queueTask = Bukkit.getScheduler().runTaskTimer(pluginRef, () -> {
                int budget = 4500;
                while (budget > 0 && !JOB_QUEUE.isEmpty()) {
                    BuildJob cur = JOB_QUEUE.peek();
                    while (budget > 0 && cur.index < cur.ops.size()) {
                        BlockOp op = cur.ops.get(cur.index++);
                        Block b = cur.world.getBlockAt(op.x, op.y, op.z);
                        if (b.getType() != op.mat) {
                            b.setType(op.mat, false);
                            budget--;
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
