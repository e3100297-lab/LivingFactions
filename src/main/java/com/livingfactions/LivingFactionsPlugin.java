package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public class LivingFactionsPlugin extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {

    private static final String GUI_TITLE = "Living Factions";
    private FactionManager fm;
    private BotManager bm;
    private WarAndAudioManager wam;
    private KingdomNpcUI npcUI;
    private FactionDialogUI dialogUI;

    @Override
    public void onEnable() {
        BaseBuilder.init(this);
        fm = new FactionManager(this);
        fm.start();
        bm = new BotManager(this, fm);
        npcUI = new KingdomNpcUI(fm);
        bm.setNpcUI(npcUI);
        bm.start();
        wam = new WarAndAudioManager(this, fm, bm);
        wam.start();
        dialogUI = new FactionDialogUI(this, fm, bm, wam, npcUI);

        PluginCommand cmd = getCommand("lf");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("LivingFactions enabled!");
    }

    @Override
    public void onDisable() {
        if (wam != null) wam.stop();
        if (bm != null) bm.stop();
        if (fm != null) fm.stop();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can use /lf.");
            return true;
        }
        List<String> a = Arrays.asList(args);
        if (a.isEmpty()) {
            if (FactionDialogUI.isBedrock(p)) openChestGui(p);
            else dialogUI.openMainMenu(p);
            return true;
        }

        String sub = a.get(0).toLowerCase(Locale.ROOT);
        switch (sub) {
            case "gui" -> openChestGui(p);
            case "dialog" -> dialogUI.openMainMenu(p);
            case "kit" -> npcUI.giveStarterKit(p);
            case "create" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf create <name>"); return true; }
                String err = fm.create(p, a.get(1));
                p.sendMessage(err != null ? "§c" + err : "§aCreated faction §e" + a.get(1) + "§a!");
            }
            case "join" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf join <faction>"); return true; }
                String err = fm.join(p, a.get(1));
                p.sendMessage(err != null ? "§c" + err : "§aJoined §e" + a.get(1) + "§a!");
            }
            case "leave" -> {
                String err = fm.leave(p);
                p.sendMessage(err != null ? "§c" + err : "§eYou left your faction.");
            }
            case "war" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf war <faction>"); return true; }
                String err = wam.declareWar(p, a.get(1));
                if (err != null) p.sendMessage("§c" + err);
            }
            case "peace" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf peace <faction>"); return true; }
                String err = wam.makePeace(p, a.get(1));
                if (err != null) p.sendMessage("§c" + err);
            }
            case "coup" -> {
                String err = wam.startCoup(p);
                if (err != null) p.sendMessage("§c" + err);
            }
            case "claim" -> {
                Faction f = fm.getPlayerFaction(p.getUniqueId());
                if (f == null) { p.sendMessage("§cYou are not in a faction."); return true; }
                String err = fm.claim(f, p.getLocation());
                p.sendMessage(err != null ? "§c" + err : "§aClaimed chunk for §e" + f.name + "§a!");
            }
            case "sethome" -> {
                Faction f = fm.getPlayerFaction(p.getUniqueId());
                if (f == null || (f.leaderId != null && !f.leaderId.equals(p.getUniqueId()))) {
                    p.sendMessage("§cOnly a faction leader can set the faction home.");
                    return true;
                }
                f.setHome(p.getLocation());
                BaseBuilder.buildOrUpgradeBase(f);
                fm.save();
                p.sendMessage("§aFaction home updated & base built!");
            }
            case "buildbase" -> {
                Faction f = a.size() > 1 ? fm.get(a.get(1)) : fm.getPlayerFaction(p.getUniqueId());
                if (f == null) { p.sendMessage("§cFaction not found."); return true; }
                BaseBuilder.buildOrUpgradeBase(f);
                p.sendMessage("§aBuilt/upgraded " + f.tier().display + " castle for §e" + f.name + "§a!");
            }
            case "tp" -> {
                if (!p.isOp()) { p.sendMessage("§cAdmin only."); return true; }
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf tp <faction>"); return true; }
                Faction f = fm.get(a.get(1));
                if (f == null || f.home() == null) { p.sendMessage("§cFaction not found."); return true; }
                Location outside = f.home().clone().add(0, 1, 22);
                outside.setY(outside.getWorld().getHighestBlockYAt(outside) + 1);
                p.teleport(outside);
                p.sendMessage("§aTeleported outside §e" + f.name + "§a's castle!");
            }
            case "music" -> {
                boolean enabled = wam.toggleMusic(p);
                p.sendMessage(enabled ? "§aDynamic battle & boss music enabled." : "§eDynamic battle & boss music muted.");
            }
            case "info" -> {
                Faction f = a.size() > 1 ? fm.get(a.get(1)) : fm.getPlayerFaction(p.getUniqueId());
                if (f == null) { p.sendMessage("§cFaction not found (or you aren't in one)."); return true; }
                p.sendMessage("§6§l=== " + f.name + " ===");
                p.sendMessage("§7Tier: §e" + f.tier().display + " §7| Treasury: §a$" + (int) f.treasury);
                p.sendMessage("§7Leader: §f" + f.leaderName + (f.isPlayerLed() ? " §b(Player)" : " §c(AI Boss)"));
                p.sendMessage("§7Active Bots: §e" + bm.countBots(f) + " §7| Wars: §c" + (f.wars.isEmpty() ? "None" : String.join(", ", f.wars)));
                if (f.home() != null) {
                    p.sendMessage("§7Home Coords: §f" + (int) f.hx + ", " + (int) f.hy + ", " + (int) f.hz);
                }
            }
            default -> {
                p.sendMessage("§6§lLivingFactions Commands:");
                p.sendMessage("§e/lf §7- Open Factions Journal | §e/lf kit §7- Starter PvP & Food Kit | §e/lf gui §7- Chest Menu");
                p.sendMessage("§e/lf create <name> §7| §e/lf join <faction> §7| §e/lf leave §e| §e/lf coup");
                p.sendMessage("§e/lf war <faction> §7| §e/lf peace <faction> §7| §e/lf claim §7| §e/lf sethome");
                p.sendMessage("§e/lf buildbase §7| §e/lf tp <faction> §7| §e/lf music");
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> a = Arrays.asList(args);
        if (a.size() == 1) {
            return List.of("create", "join", "leave", "war", "peace", "coup", "claim", "sethome", "buildbase", "tp", "info", "music", "kit", "gui", "dialog");
        }
        if (a.size() == 2 && List.of("join", "war", "peace", "info", "buildbase", "tp").contains(a.get(0).toLowerCase(Locale.ROOT))) {
            List<String> names = new ArrayList<>();
            for (Faction f : fm.all()) names.add(f.name);
            return names;
        }
        return Collections.emptyList();
    }

    public void openChestGui(Player p) {
        Inventory inv = Bukkit.createInventory(null, 36, Component.text(GUI_TITLE, NamedTextColor.DARK_RED, TextDecoration.BOLD));
        Faction playerFac = fm.getPlayerFaction(p.getUniqueId());

        int slot = 0;
        for (Faction f : fm.all()) {
            if (slot >= 27) break;
            Material icon = switch (f.tier()) {
                case POOR -> Material.LEATHER_CHESTPLATE;
                case SETTLER -> Material.IRON_CHESTPLATE;
                case RICH -> Material.DIAMOND_CHESTPLATE;
                case EMPIRE -> Material.NETHERITE_CHESTPLATE;
            };
            ItemStack item = new ItemStack(icon);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Component.text(f.name + " [" + f.tier().display + "]", f.tier().color, TextDecoration.BOLD));

            List<Component> lore = new ArrayList<>();
            lore.add(Component.text("Leader: " + f.leaderName + (f.isPlayerLed() ? " (Player)" : " (AI Boss)"), NamedTextColor.GRAY));
            lore.add(Component.text("Treasury: $" + (int) f.treasury, NamedTextColor.GREEN));
            lore.add(Component.text("Active Bots: " + bm.countBots(f), NamedTextColor.AQUA));
            lore.add(Component.text("Wars: " + (f.wars.isEmpty() ? "Peaceful" : String.join(", ", f.wars)), NamedTextColor.RED));
            lore.add(Component.empty());
            if (playerFac == null) lore.add(Component.text("Tap to JOIN this faction", NamedTextColor.YELLOW));
            else if (playerFac == f) lore.add(Component.text("Your Faction! Use /lf coup to challenge leader", NamedTextColor.GOLD));
            else if (fm.isAtWar(playerFac, f)) lore.add(Component.text("AT WAR! Tap to make peace", NamedTextColor.RED));
            else lore.add(Component.text("Tap to DECLARE WAR on this faction", NamedTextColor.RED));
            meta.lore(lore);
            item.setItemMeta(meta);
            inv.setItem(slot++, item);
        }

        inv.setItem(30, button(Material.GOLDEN_SWORD, "Start Leadership Coup (/lf coup)", NamedTextColor.GOLD));
        inv.setItem(31, button(Material.NOTE_BLOCK, "Toggle Battle Music (/lf music)", NamedTextColor.AQUA));
        inv.setItem(32, button(Material.BARRIER, "Leave Current Faction (/lf leave)", NamedTextColor.RED));
        p.openInventory(inv);
    }

    private ItemStack button(Material mat, String label, NamedTextColor color) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(label, color, TextDecoration.BOLD));
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent e) {
        String title = PlainTextComponentSerializer.plainText().serialize(e.getView().title());
        if (!title.equals(GUI_TITLE)) return;
        e.setCancelled(true);

        if (!(e.getWhoClicked() instanceof Player p) || e.getCurrentItem() == null) return;
        int slot = e.getRawSlot();
        if (slot < 0 || slot >= 36) return;

        if (slot == 30) { p.closeInventory(); p.performCommand("lf coup"); return; }
        if (slot == 31) { p.closeInventory(); p.performCommand("lf music"); return; }
        if (slot == 32) { p.closeInventory(); p.performCommand("lf leave"); return; }

        List<Faction> list = new ArrayList<>(fm.all());
        if (slot >= list.size()) return;
        Faction clicked = list.get(slot);
        Faction playerFac = fm.getPlayerFaction(p.getUniqueId());
        p.closeInventory();

        if (playerFac == null) p.performCommand("lf join " + clicked.name);
        else if (playerFac == clicked) p.performCommand("lf info");
        else if (fm.isAtWar(playerFac, clicked)) p.performCommand("lf peace " + clicked.name);
        else p.performCommand("lf war " + clicked.name);
    }
}
