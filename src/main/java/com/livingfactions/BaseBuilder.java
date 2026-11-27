package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import org.bukkit.Axis;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.type.Lantern;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Builds tiered faction bases: Poor = palisade camp, Settler = timber-and-cobble fort,
 * Rich = stone castle, Empire = deepslate citadel.
 * Never uses gravity blocks (sand, gravel, concrete powder, anvils) and always fills a solid
 * foundation down to real ground, so builds never collapse over water, caves or ravines.
 */
public class BaseBuilder {

    private static final Random RNG = new Random();
    private static final int MAX_FOUNDATION = 24;
    private static final Material[] FLOWERS = {
            Material.POPPY, Material.DANDELION, Material.AZURE_BLUET, Material.CORNFLOWER,
            Material.ALLIUM, Material.OXEYE_DAISY, Material.RED_TULIP, Material.LILY_OF_THE_VALLEY
    };

    // ------------------------------------------------------------------ styles

    private record Style(WealthTier tier, int radius, int wallHeight, int wallThick,
                         int towerSize, int towerExtra,
                         Material wall, Material altA, Material altB,
                         Material trim, Material accent,
                         Material floorA, Material floorB,
                         Material stairs, Material roofStairs, Material roofSlab,
                         Material foundation, Material lamp) {

        /** Slightly weathered wall block (mossy / cracked variants) for a lived-in look. */
        Material pick(Random rng) {
            double d = rng.nextDouble();
            if (d < 0.12) return altA;
            if (d < 0.22) return altB;
            return wall;
        }
    }

    private static Style styleFor(WealthTier tier) {
        return switch (tier) {
            case POOR -> new Style(tier, 6, 4, 1, 0, 0,
                    Material.OAK_LOG, Material.OAK_LOG, Material.OAK_LOG,
                    Material.STRIPPED_OAK_LOG, Material.OAK_LOG,
                    Material.OAK_PLANKS, Material.SPRUCE_PLANKS,
                    Material.OAK_STAIRS, Material.SPRUCE_STAIRS, Material.SPRUCE_SLAB,
                    Material.COBBLESTONE, Material.LANTERN);
            case SETTLER -> new Style(tier, 9, 5, 1, 3, 3,
                    Material.COBBLESTONE, Material.MOSSY_COBBLESTONE, Material.STONE,
                    Material.SPRUCE_LOG, Material.SPRUCE_LOG,
                    Material.SPRUCE_PLANKS, Material.DARK_OAK_PLANKS,
                    Material.COBBLESTONE_STAIRS, Material.SPRUCE_STAIRS, Material.SPRUCE_SLAB,
                    Material.COBBLESTONE, Material.LANTERN);
            case RICH -> new Style(tier, 13, 7, 2, 5, 3,
                    Material.STONE_BRICKS, Material.MOSSY_STONE_BRICKS, Material.CRACKED_STONE_BRICKS,
                    Material.CHISELED_STONE_BRICKS, Material.POLISHED_ANDESITE,
                    Material.STONE_BRICKS, Material.POLISHED_ANDESITE,
                    Material.STONE_BRICK_STAIRS, Material.DARK_OAK_STAIRS, Material.DARK_OAK_SLAB,
                    Material.STONE_BRICKS, Material.LANTERN);
            case EMPIRE -> new Style(tier, 17, 10, 2, 7, 5,
                    Material.DEEPSLATE_BRICKS, Material.CRACKED_DEEPSLATE_BRICKS, Material.DEEPSLATE_TILES,
                    Material.CHISELED_DEEPSLATE, Material.CRYING_OBSIDIAN,
                    Material.POLISHED_DEEPSLATE, Material.DEEPSLATE_TILES,
                    Material.DEEPSLATE_BRICK_STAIRS, Material.DEEPSLATE_TILE_STAIRS, Material.DEEPSLATE_TILE_SLAB,
                    Material.DEEPSLATE_BRICKS, Material.SOUL_LANTERN);
        };
    }

    // ------------------------------------------------------------------ entry point

    public static void buildOrUpgradeBase(Faction f) {
        Location home = f.home();
        if (home == null || home.getWorld() == null) return;

        WealthTier tier = f.tier();
        Style st = styleFor(tier);
        Painter p = new Painter(home.getWorld(), home.getBlockX(), home.getBlockY(), home.getBlockZ(),
                new Random(Objects.hash(f.name, home.getBlockX(), home.getBlockZ())));

        prepareSite(p, st);
        if (tier == WealthTier.POOR) buildOutpost(p, st);
        else buildCastle(p, st);
        p.flush();
    }

    // ------------------------------------------------------------------ painter

    private static boolean isSupport(Material m) {
        return m.isSolid() && !m.hasGravity()
                && !Tag.LEAVES.isTagged(m) && !Tag.LOGS.isTagged(m) && !Tag.ICE.isTagged(m);
    }

    /** Relative-coordinate block painter anchored at the faction home. */
    private static final class Painter {
        final World w;
        final int cx, cy, cz;
        final Random rng;
        private final List<int[]> barQueue = new ArrayList<>();

        Painter(World w, int cx, int cy, int cz, Random rng) {
            this.w = w;
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
            this.rng = rng;
        }

        Block at(int x, int y, int z) {
            return w.getBlockAt(cx + x, cy + y, cz + z);
        }

        void set(int x, int y, int z, Material m) {
            at(x, y, z).setType(m, false);
        }

        void data(int x, int y, int z, BlockData d) {
            at(x, y, z).setBlockData(d, false);
        }

        void stairs(int x, int y, int z, Material m, BlockFace facing) {
            BlockData d = m.createBlockData();
            if (d instanceof Stairs s) s.setFacing(facing);
            data(x, y, z, d);
        }

        void axis(int x, int y, int z, Material m, Axis axis) {
            BlockData d = m.createBlockData();
            if (d instanceof Orientable o) o.setAxis(axis);
            data(x, y, z, d);
        }

        void facing(int x, int y, int z, Material m, BlockFace face) {
            BlockData d = m.createBlockData();
            if (d instanceof Directional dir && dir.getFaces().contains(face)) dir.setFacing(face);
            data(x, y, z, d);
        }

        void hanging(int x, int y, int z, Material lamp) {
            BlockData d = lamp.createBlockData();
            if (d instanceof Lantern l) l.setHanging(true);
            data(x, y, z, d);
        }

        /** Iron bars are placed last, with physics, so they connect to walls and each other. */
        void bars(int x, int y, int z) {
            barQueue.add(new int[]{x, y, z});
        }

        void flush() {
            for (int[] b : barQueue) at(b[0], b[1], b[2]).setType(Material.IRON_BARS, true);
            barQueue.clear();
        }

        /** Sets the surface block, then fills a solid foundation down to real ground. */
        void ground(int x, int z, Material top, Material foundation) {
            set(x, -1, z, top);
            int minY = Math.max(w.getMinHeight() + 1, cy - 1 - MAX_FOUNDATION);
            for (int y = cy - 2; y >= minY; y--) {
                Block b = w.getBlockAt(cx + x, y, cz + z);
                if (isSupport(b.getType())) break;
                b.setType(foundation, false);
            }
        }
    }

    // ------------------------------------------------------------------ site preparation

    private static void prepareSite(Painter p, Style st) {
        int reach = st.radius() + 2;
        int clearH = st.wallHeight() + st.towerExtra() + 14;
        for (int x = -reach; x <= reach; x++) {
            for (int z = -reach; z <= reach; z++) {
                for (int y = 0; y <= clearH; y++) {
                    Block b = p.at(x, y, z);
                    if (!b.getType().isAir()) b.setType(Material.AIR, false);
                }
                p.ground(x, z, surface(p, st, x, z), st.foundation());
            }
        }
    }

    private static Material surface(Painter p, Style st, int x, int z) {
        int ax = Math.abs(x);
        int d = Math.max(ax, Math.abs(z));
        boolean road = ax <= 1; // the gate road runs north-south
        if (d > st.radius()) return road ? Material.DIRT_PATH : Material.GRASS_BLOCK;
        if (st.tier() == WealthTier.POOR || st.tier() == WealthTier.SETTLER) {
            if (road) return Material.DIRT_PATH;
            return p.rng.nextInt(6) == 0 ? Material.COARSE_DIRT : Material.GRASS_BLOCK;
        }
        if (!road && d >= st.radius() - st.wallThick() - 1) return Material.GRASS_BLOCK; // garden strip
        return Math.floorMod(x + z, 2) == 0 ? st.floorA() : st.floorB();
    }

    // ------------------------------------------------------------------ POOR: palisade camp

    private static void buildOutpost(Painter p, Style st) {
        int r = st.radius();

        // Palisade of logs with a jagged top and lantern-topped gate posts
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                if (Math.abs(x) != r && Math.abs(z) != r) continue;
                if (Math.abs(x) <= 1 && Math.abs(z) == r) continue; // gate openings
                boolean gatePost = Math.abs(x) == 2 && Math.abs(z) == r;
                boolean corner = Math.abs(x) == r && Math.abs(z) == r;
                int height = gatePost ? 5 : (Math.floorMod(x + z, 2) == 0 ? 4 : 3);
                for (int y = 0; y < height; y++) p.set(x, y, z, Material.OAK_LOG);
                if (gatePost || corner) p.set(x, height, z, st.lamp());
            }
        }
        for (int x = -1; x <= 1; x++) {
            p.axis(x, 3, -r, Material.STRIPPED_OAK_LOG, Axis.X);
            p.axis(x, 3, r, Material.STRIPPED_OAK_LOG, Axis.X);
        }

        // Tent: ridge along Z, open end faces the south gate
        for (int z = -3; z <= 3; z++) {
            for (int x = -2; x <= 2; x++) p.set(x, -1, z, Material.SPRUCE_PLANKS);
            for (int s = -1; s <= 1; s += 2) {
                BlockFace up = s > 0 ? BlockFace.WEST : BlockFace.EAST; // stairs rise toward the ridge
                p.set(s * 3, 0, z, Material.OAK_PLANKS);
                p.stairs(s * 3, 1, z, st.roofStairs(), up);
                p.stairs(s * 2, 2, z, st.roofStairs(), up);
                p.stairs(s, 3, z, st.roofStairs(), up);
            }
            p.axis(0, 4, z, Material.STRIPPED_OAK_LOG, Axis.Z);
        }
        for (int x = -2; x <= 2; x++) { // striped back wall
            for (int y = 0; y < 4 - Math.abs(x); y++) {
                p.set(x, y, -3, Math.floorMod(x, 2) == 0 ? Material.RED_WOOL : Material.WHITE_WOOL);
            }
        }

        // Tent furnishings
        p.facing(-2, 0, -2, Material.BARREL, BlockFace.UP);
        p.facing(2, 0, -2, Material.BARREL, BlockFace.UP);
        p.set(-2, 0, -1, Material.HAY_BLOCK);
        p.set(2, 0, -1, Material.CRAFTING_TABLE);
        p.set(-2, 1, -2, st.lamp());
        p.hanging(0, 3, 1, st.lamp());

        // Campfire with log seats
        p.set(4, 0, 4, Material.CAMPFIRE);
        p.stairs(2, 0, 4, Material.OAK_STAIRS, BlockFace.WEST);
        p.stairs(4, 0, 2, Material.OAK_STAIRS, BlockFace.NORTH);

        // Supply corner
        p.facing(-4, 0, 4, Material.BARREL, BlockFace.UP);
        p.facing(-5, 0, 4, Material.BARREL, BlockFace.UP);
        p.set(-5, 0, 3, Material.HAY_BLOCK);
        p.set(-4, 1, 4, st.lamp());

        // Training scarecrow
        p.set(4, 0, -4, Material.HAY_BLOCK);
        p.set(4, 1, -4, Material.HAY_BLOCK);
        p.facing(4, 2, -4, Material.CARVED_PUMPKIN, BlockFace.SOUTH);

        // Workbench corner
        p.set(-4, 0, -4, Material.CRAFTING_TABLE);
        p.facing(-5, 0, -4, Material.FURNACE, BlockFace.SOUTH);

        placeTreasure(p, st.tier());
    }

    // ------------------------------------------------------------------ SETTLER / RICH / EMPIRE

    private static void buildCastle(Painter p, Style st) {
        walls(p, st);
        gatehouse(p, st, -1);
        gatehouse(p, st, 1);
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) tower(p, st, sx, sz);
        }
        if (st.wallThick() >= 2) ramps(p, st);
        keep(p, st);
        courtyard(p, st);
        placeTreasure(p, st.tier());
    }

    private static int gateHeight(Style st) {
        return st.tier() == WealthTier.SETTLER ? 3 : 4;
    }

    private static int keepRadius(Style st) {
        return Math.max(3, st.radius() / 3);
    }

    private static void walls(Painter p, Style st) {
        int r = st.radius();
        int h = st.wallHeight();
        int t = st.wallThick();
        int gateH = gateHeight(st);
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                int d = Math.max(Math.abs(x), Math.abs(z));
                if (d < r - t + 1) continue;
                boolean gate = Math.abs(x) <= 1 && Math.abs(z) >= r - t + 1;
                for (int y = gate ? gateH : 0; y < h; y++) p.set(x, y, z, st.pick(p.rng));
                if (d == r && !gate && Math.floorMod(x + z, 2) == 0) { // battlements
                    p.set(x, h, z, st.wall());
                    if (st.tier() == WealthTier.EMPIRE) p.set(x, h + 1, z, st.wall());
                }
            }
        }
    }

    private static void gatehouse(Painter p, Style st, int side) {
        int r = st.radius();
        int t = st.wallThick();
        int h = st.wallHeight();
        int gateH = gateHeight(st);
        int outer = side * r;

        for (int k = 0; k < t; k++) {
            int z = side * (r - k);
            for (int s = -1; s <= 1; s += 2) {
                for (int y = 0; y < h; y++) p.set(s * 2, y, z, st.trim());
            }
            for (int x = -1; x <= 1; x++) p.set(x, gateH, z, st.trim()); // lintel
        }
        for (int s = -1; s <= 1; s += 2) {
            p.set(s * 2, h, outer, st.accent());
            p.set(s * 2, h + 1, outer, st.lamp());
        }
        if (st.tier() != WealthTier.SETTLER) { // raised portcullis
            for (int x = -1; x <= 1; x++) {
                p.bars(x, gateH - 1, outer);
                if (st.tier() == WealthTier.EMPIRE) p.bars(x, gateH - 2, outer);
            }
        }
    }

    private static void tower(Painter p, Style st, int sx, int sz) {
        int ts = st.towerSize();
        int r = st.radius();
        int x1 = sx > 0 ? r - ts + 1 : -r;
        int x2 = sx > 0 ? r : -r + ts - 1;
        int z1 = sz > 0 ? r - ts + 1 : -r;
        int z2 = sz > 0 ? r : -r + ts - 1;
        int th = st.wallHeight() + st.towerExtra();

        for (int x = x1; x <= x2; x++) {
            for (int z = z1; z <= z2; z++) {
                boolean xEdge = x == x1 || x == x2;
                boolean zEdge = z == z1 || z == z2;
                boolean inside = !xEdge && !zEdge;
                if (inside) p.set(x, -1, z, st.floorA());
                for (int y = 0; y < th; y++) {
                    if (inside) p.set(x, y, z, Material.AIR);
                    else p.set(x, y, z, xEdge && zEdge ? st.trim() : st.pick(p.rng));
                }
            }
        }

        int midX = (x1 + x2) / 2;
        int midZ = (z1 + z2) / 2;
        int doorX = sx > 0 ? x1 : x2; // door faces the courtyard
        p.set(doorX, 0, midZ, Material.AIR);
        p.set(doorX, 1, midZ, Material.AIR);
        p.set(midX, 0, midZ, st.lamp());

        int outX = sx > 0 ? x2 : x1;
        int outZ = sz > 0 ? z2 : z1;
        for (int y : new int[]{3, th - 3}) { // arrow slits
            p.bars(outX, y, midZ);
            p.bars(midX, y, outZ);
        }

        int cap = pyramid(p, x1 - 1, z1 - 1, x2 + 1, z2 + 1, th - 1, st.roofStairs(), st.trim());
        p.set(midX, cap + 1, midZ, st.lamp());
    }

    /** Stair-pyramid roof over an odd square; returns the y of the cap block. */
    private static int pyramid(Painter p, int x1, int z1, int x2, int z2, int y, Material stair, Material cap) {
        while (x1 < x2 && z1 < z2) {
            for (int x = x1; x <= x2; x++) {
                p.stairs(x, y, z1, stair, BlockFace.SOUTH);
                p.stairs(x, y, z2, stair, BlockFace.NORTH);
            }
            for (int z = z1 + 1; z < z2; z++) {
                p.stairs(x1, y, z, stair, BlockFace.EAST);
                p.stairs(x2, y, z, stair, BlockFace.WEST);
            }
            x1++;
            z1++;
            x2--;
            z2--;
            y++;
        }
        if (x1 == x2 && z1 == z2) {
            p.set(x1, y, z1, cap);
            return y;
        }
        return y - 1;
    }

    /** Stair ramps up to the wall-walk (thick-walled tiers only). */
    private static void ramps(Painter p, Style st) {
        int h = st.wallHeight();
        int z0 = -(h / 2);
        for (int s = -1; s <= 1; s += 2) {
            int x = s * (st.radius() - st.wallThick());
            for (int k = 0; k < h; k++) {
                int z = z0 + k;
                for (int y = 0; y < k; y++) p.set(x, y, z, st.wall());
                p.stairs(x, k, z, st.stairs(), BlockFace.SOUTH);
            }
        }
    }

    private static void keep(Painter p, Style st) {
        int kr = keepRadius(st);
        int kh = st.wallHeight() + 2;
        boolean grand = st.tier() != WealthTier.SETTLER;
        int doorHalf = grand ? 1 : 0;
        int doorH = grand ? 4 : 3;

        for (int x = -kr; x <= kr; x++) {
            for (int z = -kr; z <= kr; z++) {
                boolean edge = Math.abs(x) == kr || Math.abs(z) == kr;
                boolean corner = Math.abs(x) == kr && Math.abs(z) == kr;
                boolean door = z == kr && Math.abs(x) <= doorHalf;
                p.set(x, -1, z, Math.floorMod(x + z, 2) == 0 ? st.floorA() : st.floorB());
                if (!edge) continue;
                for (int y = 0; y < kh; y++) {
                    if (door && y < doorH) p.set(x, y, z, Material.AIR);
                    else p.set(x, y, z, corner ? st.trim() : st.pick(p.rng));
                }
            }
        }

        // Barred windows on the north, east and west walls, flanking the door on the south
        int[] offs = kr == 3 ? new int[]{0} : new int[]{-(kr - 2), kr - 2};
        for (int o : offs) {
            for (int y = 2; y <= 3; y++) {
                p.bars(o, y, -kr);
                p.bars(kr, y, o);
                p.bars(-kr, y, o);
            }
        }
        for (int s = -1; s <= 1; s += 2) {
            for (int y = 2; y <= 3; y++) p.bars(s * (kr - 1), y, kr);
        }

        // Lamp pillars, throne-room carpet and treasure dais
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                int px = sx * (kr - 1);
                int pz = sz * (kr - 1);
                p.set(px, 0, pz, st.trim());
                p.set(px, 1, pz, st.trim());
                p.set(px, 2, pz, st.lamp());
            }
        }
        for (int z = 1; z < kr; z++) p.set(0, 0, z, Material.RED_CARPET);
        if (grand) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    boolean gold = dx == 0 && dz == 0 && st.tier() == WealthTier.EMPIRE;
                    p.set(dx, -1, dz, gold ? Material.GOLD_BLOCK : st.trim());
                }
            }
        }

        int cap = pyramid(p, -kr - 1, -kr - 1, kr + 1, kr + 1, kh - 1, st.roofStairs(), st.trim());
        p.set(0, cap + 1, 0, st.lamp());
    }

    // ------------------------------------------------------------------ courtyard life

    private static void courtyard(Painter p, Style st) {
        int r = st.radius();
        int t = st.wallThick();
        int kr = keepRadius(st);
        int f = switch (st.tier()) {
            case SETTLER -> 5;
            case RICH -> 7;
            default -> 8;
        };

        if (st.tier() == WealthTier.SETTLER) {
            well(p, st, f, -f);
            stall(p, st, -f, -f, Material.CRAFTING_TABLE, Material.BARREL, Material.LOOM);
            forge(p, st, f, f);
            stall(p, st, -f, f, Material.HAY_BLOCK, Material.BARREL, Material.HAY_BLOCK);
        } else {
            int obeliskH = st.tier() == WealthTier.EMPIRE ? 6 : 4;
            fountain(p, st, f, -f);
            garden(p, -f, -f);
            forge(p, st, f, f);
            stall(p, st, -f, f, Material.CRAFTING_TABLE, Material.BARREL, Material.FLETCHING_TABLE);
            obelisk(p, st, f, 0, obeliskH);
            obelisk(p, st, -f, 0, obeliskH);
        }

        for (int dz = kr + 3; dz < r - t; dz += 3) { // lamp posts along the road
            for (int sz = -1; sz <= 1; sz += 2) {
                for (int sx = -1; sx <= 1; sx += 2) {
                    for (int y = 0; y < 3; y++) p.set(sx * 2, y, sz * dz, st.trim());
                    p.set(sx * 2, 3, sz * dz, st.lamp());
                }
            }
        }
    }

    private static void well(Painter p, Style st, int wx, int wz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                boolean center = dx == 0 && dz == 0;
                p.set(wx + dx, -1, wz + dz, center ? Material.WATER : Material.COBBLESTONE);
                if (!center) p.set(wx + dx, 0, wz + dz, Material.COBBLESTONE);
                if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
                    p.set(wx + dx, 1, wz + dz, st.trim());
                    p.set(wx + dx, 2, wz + dz, st.trim());
                }
                p.set(wx + dx, 3, wz + dz, st.roofSlab());
            }
        }
        p.hanging(wx, 2, wz, st.lamp());
    }

    private static void fountain(Painter p, Style st, int fx, int fz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                boolean center = dx == 0 && dz == 0;
                p.set(fx + dx, -1, fz + dz, center ? Material.WATER : st.trim());
                p.set(fx + dx, 0, fz + dz, center ? Material.WATER : st.wall());
                if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
                    p.set(fx + dx, 1, fz + dz, st.trim());
                    p.set(fx + dx, 2, fz + dz, st.lamp());
                }
            }
        }
    }

    private static void garden(Painter p, int gx, int gz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                p.set(gx + dx, -1, gz + dz, Material.GRASS_BLOCK);
                if (dx == 0 && dz == 0) {
                    BlockData bush = Material.FLOWERING_AZALEA_LEAVES.createBlockData();
                    if (bush instanceof Leaves leaves) leaves.setPersistent(true);
                    p.data(gx, 0, gz, bush);
                    p.data(gx, 1, gz, bush);
                } else if (p.rng.nextInt(100) < 70) {
                    p.set(gx + dx, 0, gz + dz, FLOWERS[p.rng.nextInt(FLOWERS.length)]);
                }
            }
        }
    }

    private static void forge(Painter p, Style st, int fx, int fz) {
        int back = fz > 0 ? fz + 1 : fz - 1;
        BlockFace toward = fz > 0 ? BlockFace.NORTH : BlockFace.SOUTH;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) p.set(fx + dx, -1, fz + dz, st.floorB());
        }
        p.facing(fx - 1, 0, back, Material.FURNACE, toward);
        p.facing(fx, 0, back, Material.BLAST_FURNACE, toward);
        p.set(fx + 1, 0, back, Material.SMITHING_TABLE);
        for (int y = 1; y <= 4; y++) p.set(fx, y, back, st.wall()); // chimney
        p.set(fx, 5, back, Material.CAMPFIRE);                      // smoke
        p.set(fx, 0, fz, Material.CAULDRON);
        p.facing(fx - 1, 0, fz, Material.BARREL, BlockFace.UP);
    }

    private static void stall(Painter p, Style st, int sx, int sz, Material center, Material left, Material right) {
        for (int dx = -1; dx <= 1; dx += 2) {
            for (int dz = -1; dz <= 1; dz += 2) {
                for (int y = 0; y < 3; y++) p.set(sx + dx, y, sz + dz, st.trim());
            }
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) p.set(sx + dx, 3, sz + dz, st.roofSlab());
        }
        p.set(sx, 0, sz, center);
        p.set(sx - 1, 0, sz, left);
        p.set(sx + 1, 0, sz, right);
        p.hanging(sx, 2, sz, st.lamp());
    }

    private static void obelisk(Painter p, Style st, int x, int z, int height) {
        for (int y = 0; y < height; y++) p.set(x, y, z, y == 0 ? st.wall() : st.trim());
        p.set(x, height, z, st.accent());
        p.set(x, height + 1, z, st.lamp());
    }

    // ------------------------------------------------------------------ treasure

    private static void placeTreasure(Painter p, WealthTier tier) {
        p.facing(0, 0, 0, Material.CHEST, BlockFace.SOUTH);
        fillLootChest(p.at(0, 0, 0), tier);
        if (tier == WealthTier.RICH || tier == WealthTier.EMPIRE) {
            p.facing(1, 0, 0, Material.CHEST, BlockFace.SOUTH);
            fillLootChest(p.at(1, 0, 0), tier);
        }
    }

    public static void fillLootChest(Block block, WealthTier tier) {
        if (!(block.getState() instanceof Chest chest)) return;
        Inventory inv = chest.getBlockInventory();
        inv.clear();

        int count = switch (tier) {
            case POOR -> 4;
            case SETTLER -> 6;
            case RICH -> 9;
            case EMPIRE -> 12;
        };

        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < inv.getSize(); i++) slots.add(i);
        Collections.shuffle(slots, RNG);
        for (int i = 0; i < Math.min(count, slots.size()); i++) {
            inv.setItem(slots.get(i), randomLoot(tier));
        }
    }

    private static ItemStack randomLoot(WealthTier tier) {
        return switch (tier) {
            case POOR -> switch (RNG.nextInt(4)) {
                case 0 -> new ItemStack(Material.IRON_INGOT, 3 + RNG.nextInt(5));
                case 1 -> new ItemStack(Material.COOKED_BEEF, 6 + RNG.nextInt(8));
                case 2 -> new ItemStack(Material.EMERALD, 1 + RNG.nextInt(3));
                default -> new ItemStack(Material.GOLDEN_APPLE, 1);
            };
            case SETTLER -> switch (RNG.nextInt(4)) {
                case 0 -> new ItemStack(Material.DIAMOND, 1 + RNG.nextInt(3));
                case 1 -> new ItemStack(Material.GOLDEN_APPLE, 2 + RNG.nextInt(2));
                case 2 -> new ItemStack(Material.EXPERIENCE_BOTTLE, 8 + RNG.nextInt(8));
                default -> enchanted(Material.IRON_SWORD, Enchantment.SHARPNESS, 2);
            };
            case RICH -> switch (RNG.nextInt(4)) {
                case 0 -> new ItemStack(Material.DIAMOND, 4 + RNG.nextInt(6));
                case 1 -> new ItemStack(Material.GOLDEN_APPLE, 4 + RNG.nextInt(4));
                case 2 -> new ItemStack(Material.TOTEM_OF_UNDYING, 1);
                default -> enchanted(Material.DIAMOND_CHESTPLATE, Enchantment.PROTECTION, 3);
            };
            case EMPIRE -> switch (RNG.nextInt(5)) {
                case 0 -> new ItemStack(Material.NETHERITE_SCRAP, 1 + RNG.nextInt(3));
                case 1 -> new ItemStack(Material.ENCHANTED_GOLDEN_APPLE, 1);
                case 2 -> new ItemStack(Material.TOTEM_OF_UNDYING, 1);
                case 3 -> new ItemStack(Material.DIAMOND_BLOCK, 1 + RNG.nextInt(2));
                default -> enchanted(Material.NETHERITE_SWORD, Enchantment.SHARPNESS, 4);
            };
        };
    }

    private static ItemStack enchanted(Material mat, Enchantment ench, int lvl) {
        ItemStack item = new ItemStack(mat);
        item.addUnsafeEnchantment(ench, lvl);
        return item;
    }
}
