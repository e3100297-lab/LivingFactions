package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

public class KingdomNpcUI {

    private final FactionManager fm;
    private final Random rng = new Random();

    public KingdomNpcUI(FactionManager fm) {
        this.fm = fm;
    }

    private ClickCallback.Options once() {
        return ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build();
    }

    private DialogAction run(Player p, Consumer<Player> fn) {
        UUID id = p.getUniqueId();
        return DialogAction.customClick((view, audience) -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) fn.accept(player);
        }, once());
    }

    // =========================================================================
    // 1. ARCANE ENCHANTING WITCH (Laugh + Book Shop + Random Enchant Reroller)
    // =========================================================================

    public void openWitchMenu(Player p, Faction f) {
        playWitchLaugh(p);
        WealthTier tier = f.tier();
        ItemStack held = p.getInventory().getItemInMainHand();
        boolean hasItem = held != null && held.getType() != Material.AIR;

        List<DialogBody> body = new ArrayList<>();
        if (hasItem) body.add(DialogBody.item(held.clone(), null, true, true, 16, 16));
        body.add(DialogBody.plainMessage(
                Component.text("\"Hehehe! Bring me Emeralds and XP, mortal...\"\n", NamedTextColor.LIGHT_PURPLE, TextDecoration.ITALIC)
                        .append(Component.text("Held Item: ", NamedTextColor.GRAY))
                        .append(Component.text(hasItem ? held.getType().name() : "Nothing (hold gear to reroll!)", NamedTextColor.AQUA))
                        .append(Component.text("\nYour XP Levels: ", NamedTextColor.GRAY))
                        .append(Component.text(p.getLevel() + "", NamedTextColor.GREEN))
                        .append(Component.text("  |  Emeralds: ", NamedTextColor.GRAY))
                        .append(Component.text(countMat(p, Material.EMERALD) + "", NamedTextColor.GREEN))
        ));

        List<ActionButton> actions = new ArrayList<>();
        actions.add(ActionButton.create(
                Component.text("✦ Reroll Random Enchant (3 XP + 2 Emeralds)", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD),
                Component.text("Replaces enchants on your held item with 1-2 fresh random enchants!"),
                210,
                run(p, player -> {
                    rerollHeldItem(player, f, false);
                    openWitchMenu(player, f);
                })
        ));
        actions.add(ActionButton.create(
                Component.text("✦ Add Bonus Enchant (5 XP + 4 Emeralds)", NamedTextColor.AQUA, TextDecoration.BOLD),
                Component.text("Adds a random compatible non-conflicting enchant to your held item."),
                210,
                run(p, player -> {
                    rerollHeldItem(player, f, true);
                    openWitchMenu(player, f);
                })
        ));

        // Enchanted Book Shop scaled by WealthTier
        addBookOffer(actions, p, f, Enchantment.SHARPNESS, 2, 4);
        addBookOffer(actions, p, f, Enchantment.PROTECTION, 2, 4);
        addBookOffer(actions, p, f, Enchantment.EFFICIENCY, 2, 3);
        addBookOffer(actions, p, f, Enchantment.UNBREAKING, 2, 4);

        if (tier.ordinal() >= WealthTier.SETTLER.ordinal()) {
            addBookOffer(actions, p, f, Enchantment.POWER, 3, 6);
            addBookOffer(actions, p, f, Enchantment.FIRE_ASPECT, 1, 7);
            addBookOffer(actions, p, f, Enchantment.FEATHER_FALLING, 3, 5);
        }
        if (tier.ordinal() >= WealthTier.RICH.ordinal()) {
            addBookOffer(actions, p, f, Enchantment.SHARPNESS, 4, 12);
            addBookOffer(actions, p, f, Enchantment.PROTECTION, 4, 12);
            addBookOffer(actions, p, f, Enchantment.FORTUNE, 3, 10);
            addBookOffer(actions, p, f, Enchantment.LOOTING, 3, 10);
        }
        if (tier == WealthTier.EMPIRE) {
            addBookOffer(actions, p, f, Enchantment.SHARPNESS, 5, 20);
            addBookOffer(actions, p, f, Enchantment.MENDING, 1, 18);
            addBookOffer(actions, p, f, Enchantment.INFINITY, 1, 14);
            addBookOffer(actions, p, f, Enchantment.WIND_BURST, 2, 22);
        }

        ActionButton close = ActionButton.create(Component.text("Close", NamedTextColor.WHITE), null, 140, null);
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(f.name + " — Arcane Witch", NamedTextColor.DARK_PURPLE, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body).build())
                .type(DialogType.multiAction(actions, close, 2)));
        p.showDialog(dialog);
    }

    private void playWitchLaugh(Player p) {
        p.playSound(p.getLocation(), Sound.ENTITY_WITCH_CELEBRATE, 1.0f, 0.9f + rng.nextFloat() * 0.2f);
        p.playSound(p.getLocation(), Sound.ENTITY_WITCH_AMBIENT, 0.7f, 1.1f);
    }

    private void addBookOffer(List<ActionButton> actions, Player p, Faction f, Enchantment ench, int lvl, int emeraldCost) {
        String niceName = formatKey(ench.getKey().getKey()) + " " + roman(lvl);
        actions.add(ActionButton.create(
                Component.text("Book: " + niceName + " (" + emeraldCost + " Em)", NamedTextColor.GOLD),
                null,
                180,
                run(p, player -> {
                    if (!takeMat(player, Material.EMERALD, emeraldCost)) {
                        player.sendMessage(Component.text("Need " + emeraldCost + " Emeralds!", NamedTextColor.RED));
                        return;
                    }
                    ItemStack book = new ItemStack(Material.ENCHANTED_BOOK);
                    if (book.getItemMeta() instanceof EnchantmentStorageMeta meta) {
                        meta.addStoredEnchant(ench, lvl, true);
                        book.setItemMeta(meta);
                    }
                    giveItem(player, book);
                    playWitchLaugh(player);
                    player.sendMessage(Component.text("Bought Enchanted Book (" + niceName + ")!", NamedTextColor.LIGHT_PURPLE));
                    openWitchMenu(player, f);
                })
        ));
    }

    private void rerollHeldItem(Player p, Faction f, boolean addMode) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            p.sendMessage(Component.text("Hold an enchantable weapon, tool, or armor piece in your main hand!", NamedTextColor.RED));
            return;
        }
        int xpCost = addMode ? 5 : 3;
        int emCost = addMode ? 4 : 2;
        if (p.getLevel() < xpCost || countMat(p, Material.EMERALD) < emCost) {
            p.sendMessage(Component.text("Need " + xpCost + " XP Levels and " + emCost + " Emeralds!", NamedTextColor.RED));
            return;
        }

        Registry<Enchantment> reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        List<Enchantment> valid = new ArrayList<>();
        for (Enchantment e : reg) {
            if (e.equals(Enchantment.BINDING_CURSE) || e.equals(Enchantment.VANISHING_CURSE)) continue;
            if (!e.canEnchantItem(hand)) continue;
            if (addMode) {
                boolean conflict = false;
                for (Enchantment existing : hand.getEnchantments().keySet()) {
                    if (existing.equals(e) || existing.conflictsWith(e)) { conflict = true; break; }
                }
                if (conflict) continue;
            }
            valid.add(e);
        }

        if (valid.isEmpty()) {
            p.sendMessage(Component.text("No compatible enchantments available for " + hand.getType().name() + "!", NamedTextColor.RED));
            return;
        }

        p.setLevel(p.getLevel() - xpCost);
        takeMat(p, Material.EMERALD, emCost);

        if (!addMode) {
            for (Enchantment old : new ArrayList<>(hand.getEnchantments().keySet())) {
                hand.removeEnchantment(old);
            }
        }

        Collections.shuffle(valid, rng);
        int rolls = (!addMode && f.tier().ordinal() >= WealthTier.RICH.ordinal() && rng.nextBoolean()) ? 2 : 1;
        List<String> applied = new ArrayList<>();
        for (Enchantment pick : valid) {
            if (applied.size() >= rolls) break;
            boolean conflicts = false;
            for (Enchantment cur : hand.getEnchantments().keySet()) {
                if (cur.conflictsWith(pick)) { conflicts = true; break; }
            }
            if (conflicts) continue;
            int minLvl = pick.getStartLevel();
            int maxLvl = pick.getMaxLevel();
            int lvl = minLvl + rng.nextInt(Math.max(1, maxLvl - minLvl + 1));
            if (f.tier() == WealthTier.EMPIRE && lvl < maxLvl) lvl++;
            hand.addUnsafeEnchantment(pick, lvl);
            applied.add(formatKey(pick.getKey().getKey()) + " " + roman(lvl));
        }

        playWitchLaugh(p);
        p.playSound(p.getLocation(), Sound.BLOCK_ENCHANTMENT_TABLE_USE, 1.0f, 1.1f);
        p.sendMessage(Component.text("The Witch cackles! Rolled: " + String.join(", ", applied), NamedTextColor.LIGHT_PURPLE));
    }

    // =========================================================================
    // 2. MARKET TRADER (Sell Collected Ores/Wood + Buy PvP Supplies & Gear)
    // =========================================================================

    public void openTraderMenu(Player p, Faction f) {
        WealthTier tier = f.tier();
        List<DialogBody> body = List.of(DialogBody.plainMessage(
                Component.text(f.name + " Market Bazaar (" + tier.display + " Tier)\n", tier.color, TextDecoration.BOLD)
                        .append(Component.text("Your Emeralds: ", NamedTextColor.GRAY))
                        .append(Component.text(countMat(p, Material.EMERALD) + "", NamedTextColor.GREEN))
        ));

        List<ActionButton> actions = new ArrayList<>();
        // Sell gathered items for Emeralds
        addSell(actions, p, f, Material.OAK_LOG, 16, 2, "Sell 16 Oak Logs -> +2 Em");
        addSell(actions, p, f, Material.COAL, 16, 2, "Sell 16 Coal -> +2 Em");
        addSell(actions, p, f, Material.RAW_IRON, 12, 4, "Sell 12 Raw Iron -> +4 Em");
        addSell(actions, p, f, Material.IRON_INGOT, 8, 4, "Sell 8 Iron Ingots -> +4 Em");
        addSell(actions, p, f, Material.DIAMOND, 2, 8, "Sell 2 Diamonds -> +8 Em");

        // Buy food & PvP supplies
        addBuy(actions, p, f, new ItemStack(Material.COOKED_BEEF, 16), 2, "Buy 16 Steak (2 Em)");
        addBuy(actions, p, f, new ItemStack(Material.GOLDEN_CARROT, 16), 4, "Buy 16 Golden Carrots (4 Em)");
        addBuy(actions, p, f, new ItemStack(Material.ARROW, 32), 2, "Buy 32 Arrows (2 Em)");
        addBuy(actions, p, f, new ItemStack(Material.GOLDEN_APPLE, 2), 6, "Buy 2 Golden Apples (6 Em)");

        if (tier.ordinal() >= WealthTier.SETTLER.ordinal()) {
            addBuy(actions, p, f, new ItemStack(Material.ENDER_PEARL, 4), 7, "Buy 4 Ender Pearls (7 Em)");
            ItemStack heal = new ItemStack(Material.SPLASH_POTION);
            if (heal.getItemMeta() instanceof PotionMeta pm) { pm.setBasePotionType(PotionType.STRONG_HEALING); heal.setItemMeta(pm); }
            addBuy(actions, p, f, heal, 5, "Buy Splash Healing II (5 Em)");
        }
        if (tier.ordinal() >= WealthTier.RICH.ordinal()) {
            addBuy(actions, p, f, new ItemStack(Material.DIAMOND_SWORD), 10, "Buy Diamond Sword (10 Em)");
            addBuy(actions, p, f, new ItemStack(Material.DIAMOND_CHESTPLATE), 14, "Buy Diamond Chestplate (14 Em)");
        }
        if (tier == WealthTier.EMPIRE) {
            addBuy(actions, p, f, new ItemStack(Material.TOTEM_OF_UNDYING), 24, "Buy Totem of Undying (24 Em)");
            addBuy(actions, p, f, new ItemStack(Material.ENCHANTED_GOLDEN_APPLE), 22, "Buy Enchanted Gap (22 Em)");
        }

        ActionButton close = ActionButton.create(Component.text("Close", NamedTextColor.WHITE), null, 140, null);
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(f.name + " — Market Trader", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body).build())
                .type(DialogType.multiAction(actions, close, 2)));
        p.showDialog(dialog);
    }

    private void addSell(List<ActionButton> actions, Player p, Faction f, Material mat, int amt, int emeralds, String label) {
        actions.add(ActionButton.create(Component.text(label, NamedTextColor.YELLOW), null, 180, run(p, player -> {
            if (!takeMat(player, mat, amt)) {
                player.sendMessage(Component.text("You need " + amt + "x " + mat.name() + "!", NamedTextColor.RED));
                return;
            }
            giveItem(player, new ItemStack(Material.EMERALD, emeralds));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_TRADE, 1.0f, 1.1f);
            openTraderMenu(player, f);
        })));
    }

    private void addBuy(List<ActionButton> actions, Player p, Faction f, ItemStack item, int cost, String label) {
        actions.add(ActionButton.create(Component.text(label, NamedTextColor.GREEN), null, 180, run(p, player -> {
            if (!takeMat(player, Material.EMERALD, cost)) {
                player.sendMessage(Component.text("Need " + cost + " Emeralds!", NamedTextColor.RED));
                return;
            }
            giveItem(player, item.clone());
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_YES, 1.0f, 1.0f);
            openTraderMenu(player, f);
        })));
    }

    // =========================================================================
    // 3. REAL ESTATE HOUSE BROKER (Buy Plots #1-#4 -> Builds Furnished House)
    // =========================================================================

    public void openRealtorMenu(Player p, Faction f) {
        String[] names = {"Plot #1 — Cozy Oak Cottage", "Plot #2 — Stone Townhouse", "Plot #3 — Brick Manor", "Plot #4 — Quartz Estate"};
        int[] emeraldCosts = {10, 18, 28, 40};
        int[] treasuryCosts = {400, 900, 1800, 3200};
        boolean isMember = fm.getPlayerFaction(p.getUniqueId()) == f;

        List<DialogBody> body = List.of(DialogBody.plainMessage(
                Component.text("Buy a residential plot inside " + f.name + "!\n", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Includes a built house, bed, chest, furnace, crafting table & sign.\n", NamedTextColor.GRAY))
                        .append(Component.text("Your Emeralds: " + countMat(p, Material.EMERALD), NamedTextColor.AQUA))
                        .append(Component.text(isMember ? "  |  Faction Treasury: $" + (int) f.treasury : "", NamedTextColor.GOLD))
        ));

        List<ActionButton> actions = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            UUID owner = f.houseOwners.get(i);
            if (owner == null) {
                actions.add(ActionButton.create(
                        Component.text("Buy " + names[i] + " (" + emeraldCosts[i] + " Em)", NamedTextColor.GREEN, TextDecoration.BOLD),
                        Component.text("Pay with Emeralds from your inventory."),
                        200,
                        run(p, player -> {
                            if (!takeMat(player, Material.EMERALD, emeraldCosts[idx])) {
                                player.sendMessage(Component.text("Need " + emeraldCosts[idx] + " Emeralds!", NamedTextColor.RED));
                                return;
                            }
                            finalizeHousePurchase(player, f, idx);
                        })
                ));
                if (isMember) {
                    actions.add(ActionButton.create(
                            Component.text("Buy " + names[i] + " ($" + treasuryCosts[i] + " Treasury)", NamedTextColor.GOLD),
                            Component.text("Use " + f.name + "'s faction treasury."),
                            200,
                            run(p, player -> {
                                if (f.treasury < treasuryCosts[idx]) {
                                    player.sendMessage(Component.text("Faction treasury needs $" + treasuryCosts[idx] + "!", NamedTextColor.RED));
                                    return;
                                }
                                f.treasury -= treasuryCosts[idx];
                                finalizeHousePurchase(player, f, idx);
                            })
                    ));
                }
            } else if (owner.equals(p.getUniqueId())) {
                actions.add(ActionButton.create(
                        Component.text("★ Teleport to Your " + names[i], NamedTextColor.AQUA, TextDecoration.BOLD),
                        null,
                        200,
                        run(p, player -> {
                            Location dest = BaseBuilder.getPlotCenter(f, idx);
                            if (dest != null) player.teleport(dest.clone().add(0, 0.5, 4));
                        })
                ));
            } else {
                String ownerName = f.houseOwnerNames.getOrDefault(i, "Another Player");
                actions.add(ActionButton.create(
                        Component.text(names[i] + " [Owned by " + ownerName + "]", NamedTextColor.GRAY),
                        null, 200, null
                ));
            }
        }

        ActionButton close = ActionButton.create(Component.text("Close", NamedTextColor.WHITE), null, 140, null);
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(f.name + " — House Broker", NamedTextColor.GREEN, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body).build())
                .type(DialogType.multiAction(actions, close, 2)));
        p.showDialog(dialog);
    }

    private void finalizeHousePurchase(Player p, Faction f, int plotIdx) {
        fm.setHouseOwner(f, plotIdx, p);
        BaseBuilder.buildPlayerHouse(f, plotIdx, p.getName());
        Location center = BaseBuilder.getPlotCenter(f, plotIdx);
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.2f);
        p.sendMessage(Component.text("Congratulations! Plot #" + (plotIdx + 1) + " is now yours and being built!", NamedTextColor.GREEN));
        if (center != null) p.teleport(center.clone().add(0, 0.5, 4));
    }

    // =========================================================================
    // 4. FACTION-SCALED PvP & FOOD STARTER KITS (/lf kit)
    // =========================================================================

    public void giveStarterKit(Player p) {
        long rem = fm.getKitCooldownRemainingSec(p.getUniqueId());
        if (rem > 0) {
            p.sendMessage(Component.text("Kit on cooldown! Wait " + rem + "s.", NamedTextColor.RED));
            return;
        }
        Faction f = fm.getPlayerFaction(p.getUniqueId());
        WealthTier tier = f == null ? WealthTier.POOR : f.tier();

        List<ItemStack> items = new ArrayList<>();
        if (f == null) {
            items.add(new ItemStack(Material.STONE_SWORD));
            items.add(new ItemStack(Material.SHIELD));
            items.add(new ItemStack(Material.LEATHER_CHESTPLATE));
            items.add(new ItemStack(Material.BREAD, 16));
            items.add(new ItemStack(Material.COOKED_BEEF, 8));
            items.add(new ItemStack(Material.IRON_PICKAXE));
        } else {
            switch (tier) {
                case POOR -> {
                    items.add(ench(new ItemStack(Material.IRON_SWORD), Enchantment.SHARPNESS, 1));
                    items.add(new ItemStack(Material.BOW));
                    items.add(new ItemStack(Material.ARROW, 32));
                    items.add(new ItemStack(Material.SHIELD));
                    items.add(ench(new ItemStack(Material.LEATHER_HELMET), Enchantment.PROTECTION, 1));
                    items.add(new ItemStack(Material.IRON_CHESTPLATE));
                    items.add(ench(new ItemStack(Material.LEATHER_LEGGINGS), Enchantment.PROTECTION, 1));
                    items.add(new ItemStack(Material.IRON_BOOTS));
                    items.add(new ItemStack(Material.COOKED_BEEF, 16));
                    items.add(new ItemStack(Material.BREAD, 16));
                    items.add(new ItemStack(Material.GOLDEN_APPLE, 1));
                    items.add(new ItemStack(Material.IRON_PICKAXE));
                }
                case SETTLER -> {
                    items.add(ench(new ItemStack(Material.IRON_SWORD), Enchantment.SHARPNESS, 2));
                    items.add(ench(new ItemStack(Material.BOW), Enchantment.POWER, 1));
                    items.add(new ItemStack(Material.ARROW, 48));
                    items.add(new ItemStack(Material.SHIELD));
                    items.add(ench(new ItemStack(Material.IRON_HELMET), Enchantment.PROTECTION, 1));
                    items.add(ench(new ItemStack(Material.IRON_CHESTPLATE), Enchantment.PROTECTION, 1));
                    items.add(ench(new ItemStack(Material.IRON_LEGGINGS), Enchantment.PROTECTION, 1));
                    items.add(ench(new ItemStack(Material.IRON_BOOTS), Enchantment.PROTECTION, 1));
                    items.add(new ItemStack(Material.COOKED_BEEF, 24));
                    items.add(new ItemStack(Material.GOLDEN_CARROT, 16));
                    items.add(new ItemStack(Material.GOLDEN_APPLE, 3));
                    items.add(new ItemStack(Material.WATER_BUCKET));
                    items.add(ench(new ItemStack(Material.IRON_PICKAXE), Enchantment.EFFICIENCY, 2));
                }
                case RICH -> {
                    ItemStack sword = ench(new ItemStack(Material.DIAMOND_SWORD), Enchantment.SHARPNESS, 3);
                    sword.addUnsafeEnchantment(Enchantment.FIRE_ASPECT, 1);
                    items.add(sword);
                    ItemStack bow = ench(new ItemStack(Material.BOW), Enchantment.POWER, 3);
                    bow.addUnsafeEnchantment(Enchantment.PUNCH, 1);
                    items.add(bow);
                    items.add(new ItemStack(Material.ARROW, 64));
                    items.add(ench(new ItemStack(Material.SHIELD), Enchantment.UNBREAKING, 2));
                    items.add(ench(new ItemStack(Material.DIAMOND_HELMET), Enchantment.PROTECTION, 2));
                    items.add(ench(new ItemStack(Material.DIAMOND_CHESTPLATE), Enchantment.PROTECTION, 2));
                    items.add(ench(new ItemStack(Material.DIAMOND_LEGGINGS), Enchantment.PROTECTION, 2));
                    items.add(ench(new ItemStack(Material.DIAMOND_BOOTS), Enchantment.PROTECTION, 2));
                    items.add(new ItemStack(Material.GOLDEN_CARROT, 32));
                    items.add(new ItemStack(Material.COOKED_BEEF, 24));
                    items.add(new ItemStack(Material.GOLDEN_APPLE, 6));
                    items.add(new ItemStack(Material.ENDER_PEARL, 8));
                    ItemStack heal = new ItemStack(Material.SPLASH_POTION, 2);
                    if (heal.getItemMeta() instanceof PotionMeta pm) { pm.setBasePotionType(PotionType.STRONG_HEALING); heal.setItemMeta(pm); }
                    items.add(heal);
                    items.add(ench(new ItemStack(Material.DIAMOND_PICKAXE), Enchantment.EFFICIENCY, 3));
                }
                case EMPIRE -> {
                    ItemStack sword = ench(new ItemStack(Material.NETHERITE_SWORD), Enchantment.SHARPNESS, 4);
                    sword.addUnsafeEnchantment(Enchantment.FIRE_ASPECT, 2);
                    sword.addUnsafeEnchantment(Enchantment.SWEEPING_EDGE, 2);
                    items.add(sword);
                    items.add(ench(new ItemStack(Material.DIAMOND_AXE), Enchantment.SHARPNESS, 3));
                    ItemStack bow = ench(new ItemStack(Material.BOW), Enchantment.POWER, 4);
                    bow.addUnsafeEnchantment(Enchantment.FLAME, 1);
                    bow.addUnsafeEnchantment(Enchantment.INFINITY, 1);
                    items.add(bow);
                    items.add(new ItemStack(Material.ARROW, 1));
                    items.add(ench(new ItemStack(Material.SHIELD), Enchantment.UNBREAKING, 3));
                    items.add(ench(new ItemStack(Material.NETHERITE_HELMET), Enchantment.PROTECTION, 3));
                    items.add(ench(new ItemStack(Material.NETHERITE_CHESTPLATE), Enchantment.PROTECTION, 3));
                    items.add(ench(new ItemStack(Material.NETHERITE_LEGGINGS), Enchantment.PROTECTION, 3));
                    items.add(ench(new ItemStack(Material.NETHERITE_BOOTS), Enchantment.PROTECTION, 3));
                    items.add(new ItemStack(Material.GOLDEN_CARROT, 32));
                    items.add(new ItemStack(Material.COOKED_BEEF, 32));
                    items.add(new ItemStack(Material.GOLDEN_APPLE, 10));
                    items.add(new ItemStack(Material.ENCHANTED_GOLDEN_APPLE, 1));
                    items.add(new ItemStack(Material.ENDER_PEARL, 16));
                    items.add(new ItemStack(Material.TOTEM_OF_UNDYING, 1));
                    ItemStack heal = new ItemStack(Material.SPLASH_POTION, 3);
                    if (heal.getItemMeta() instanceof PotionMeta pm) { pm.setBasePotionType(PotionType.STRONG_HEALING); heal.setItemMeta(pm); }
                    items.add(heal);
                    items.add(ench(new ItemStack(Material.NETHERITE_PICKAXE), Enchantment.EFFICIENCY, 4));
                }
            }
        }

        for (ItemStack it : items) giveItem(p, it);
        fm.markKitClaimed(p.getUniqueId());
        p.playSound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_DIAMOND, 1.0f, 1.0f);
        p.sendMessage(Component.text("Claimed " + (f == null ? "Wanderer" : f.name + " [" + tier.display + "]")
                + " PvP & Food Starter Kit!", tier.color, TextDecoration.BOLD));
    }

    // --------------------------------------------------------- Helpers

    private ItemStack ench(ItemStack item, Enchantment e, int lvl) {
        item.addUnsafeEnchantment(e, lvl);
        return item;
    }

    private int countMat(Player p, Material m) {
        int c = 0;
        for (ItemStack it : p.getInventory().getContents()) if (it != null && it.getType() == m) c += it.getAmount();
        return c;
    }

    private boolean takeMat(Player p, Material m, int needed) {
        if (countMat(p, m) < needed) return false;
        PlayerInventory inv = p.getInventory();
        int left = needed;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null || it.getType() != m) continue;
            int take = Math.min(left, it.getAmount());
            left -= take;
            if (take >= it.getAmount()) inv.setItem(i, null);
            else it.setAmount(it.getAmount() - take);
        }
        return true;
    }

    private void giveItem(Player p, ItemStack item) {
        Map<Integer, ItemStack> left = p.getInventory().addItem(item);
        for (ItemStack extra : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), extra);
    }

    private String formatKey(String key) {
        String[] parts = key.split("_");
        StringBuilder sb = new StringBuilder();
        for (String s : parts) {
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(s.charAt(0))).append(s.substring(1));
        }
        return sb.toString();
    }

    private String roman(int n) {
        return switch (n) { case 1 -> "I"; case 2 -> "II"; case 3 -> "III"; case 4 -> "IV"; case 5 -> "V"; default -> "" + n; };
    }
}
