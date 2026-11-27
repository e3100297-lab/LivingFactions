package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Random;

/** Builds procedural tiered faction bases/castles with lootable treasury chests. */
public class BaseBuilder {

    private static final Random RNG = new Random();

    public static void buildOrUpgradeBase(Faction f) {
        Location home = f.home();
        if (home == null || home.getWorld() == null) return;
        World w = home.getWorld();
        int cx = home.getBlockX();
        int cy = home.getBlockY();
        int cz = home.getBlockZ();

        WealthTier tier = f.tier();
        int radius = switch (tier) {
            case POOR -> 6;
            case SETTLER -> 9;
            case RICH -> 13;
            case EMPIRE -> 17;
        };
        int wallHeight = switch (tier) {
            case POOR -> 3;
            case SETTLER -> 5;
            case RICH -> 7;
            case EMPIRE -> 10;
        };
        Material wallMat = switch (tier) {
            case POOR -> Material.OAK_LOG;
            case SETTLER -> Material.COBBLESTONE;
            case RICH -> Material.STONE_BRICKS;
            case EMPIRE -> Material.DEEPSLATE_BRICKS;
        };
        Material trimMat = switch (tier) {
            case POOR -> Material.OAK_PLANKS;
            case SETTLER -> Material.SPRUCE_PLANKS;
            case RICH -> Material.CHISELED_STONE_BRICKS;
            case EMPIRE -> Material.CRYING_OBSIDIAN;
        };

        // Flatten courtyard floor & clear interior air
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                w.getBlockAt(cx + x, cy - 1, cz + z).setType(
                        (Math.abs(x) <= 2 || Math.abs(z) <= 2) ? Material.GRAVEL : Material.GRASS_BLOCK, false);
                for (int y = 0; y <= wallHeight + 5; y++) {
                    w.getBlockAt(cx + x, cy + y, cz + z).setType(Material.AIR, false);
                }
            }
        }

        // Outer castle walls with battlements & open gates on North/South
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                boolean onEdge = Math.abs(x) == radius || Math.abs(z) == radius;
                boolean isCorner = Math.abs(x) >= radius - 1 && Math.abs(z) >= radius - 1;
                boolean isGate = (Math.abs(z) == radius && Math.abs(x) <= 1);

                if (isCorner) {
                    for (int y = 0; y <= wallHeight + 2; y++) {
                        w.getBlockAt(cx + x, cy + y, cz + z).setType(trimMat, false);
                    }
                    w.getBlockAt(cx + x, cy + wallHeight + 3, cz + z).setType(Material.LANTERN, false);
                } else if (onEdge && !isGate) {
                    for (int y = 0; y < wallHeight; y++) {
                        w.getBlockAt(cx + x, cy + y, cz + z).setType(wallMat, false);
                    }
                    if ((x + z) % 2 == 0) {
                        w.getBlockAt(cx + x, cy + wallHeight, cz + z).setType(trimMat, false);
                    }
                }
            }
        }
              // Central Keep / Treasury Room
        int keepR = Math.max(3, radius / 3);
        int keepH = wallHeight + 2;
        for (int x = -keepR; x <= keepR; x++) {
            for (int z = -keepR; z <= keepR; z++) {
                w.getBlockAt(cx + x, cy - 1, cz + z).setType(trimMat, false);
                boolean edge = Math.abs(x) == keepR || Math.abs(z) == keepR;
                boolean door = (z == keepR && x == 0);
                if (edge && !door) {
                    for (int y = 0; y < keepH; y++) {
                        w.getBlockAt(cx + x, cy + y, cz + z).setType(wallMat, false);
                    }
                }
                w.getBlockAt(cx + x, cy + keepH, cz + z).setType(trimMat, false);
            }
        }

        // Lighting & Lootable Treasury Chests inside the Keep
        w.getBlockAt(cx, cy + keepH - 1, cz).setType(Material.LANTERN, false);
        Block chestBlock = w.getBlockAt(cx, cy, cz);
        chestBlock.setType(Material.CHEST, false);
        fillLootChest(chestBlock, tier);

        if (tier == WealthTier.RICH || tier == WealthTier.EMPIRE) {
            Block bonusChest = w.getBlockAt(cx + 1, cy, cz);
            bonusChest.setType(Material.CHEST, false);
            fillLootChest(bonusChest, tier);
        }
    }

    public static void fillLootChest(Block block, WealthTier tier) {
        if (!(block.getState() instanceof Chest chest)) return;
        Inventory inv = chest.getInventory();
        inv.clear();

        int count = switch (tier) {
            case POOR -> 4;
            case SETTLER -> 6;
            case RICH -> 9;
            case EMPIRE -> 12;
        };

        for (int i = 0; i < count; i++) {
            int slot = RNG.nextInt(inv.getSize());
            inv.setItem(slot, randomLoot(tier));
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
