package com.livingfactions;

import com.livingfactions.BotManager.SquadOrder;
import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.FactionRole;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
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
    private KingdomMechanicsManager kmm;
    private FactionDialogUI dialogUI;

    @Override
    public void onEnable() {
        BaseBuilder.init(this);
        fm = new FactionManager(this);
        bm = new BotManager(this, fm);
        fm.setOnBaseChanged(bm::refreshFaction);
        fm.start();

        npcUI = new KingdomNpcUI(fm);
        kmm = new KingdomMechanicsManager(this, fm);
        bm.setNpcUI(npcUI);
        bm.setMechanicsManager(kmm);
        kmm.setBotManager(bm);
        kmm.start();
        bm.start();

        wam = new WarAndAudioManager(this, fm, bm);
        wam.setMechanicsManager(kmm);
        wam.start();
        dialogUI = new FactionDialogUI(this, fm, bm, wam, npcUI, kmm);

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
                p.sendMessage(err != null ? "§c" + err : "§aJoined §e" + a.get(1) + " §7(Rank: Recruit)!");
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
            case "conquest" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf conquest <faction>"); return true; }
                String err = wam.startConquestBoss(p, a.get(1));
                if (err != null) p.sendMessage("§c" + err);
            }
            case "ally" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf ally <faction>"); return true; }
                Faction mine = fm.getPlayerFaction(p.getUniqueId());
                if (mine == null || !mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
                    p.sendMessage("§cOnly the Faction Leader can form alliances!");
                    return true;
                }
                Faction target = fm.get(a.get(1));
                if (target == null) { p.sendMessage("§cFaction not found."); return true; }
                String res = fm.requestAlliance(mine, target);
                if ("ACCEPTED".equals(res)) {
                    Bukkit.broadcast(Component.text("🤝 ALLIANCE: ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text(mine.name + " and " + target.name + " are now Allies!", NamedTextColor.GREEN)));
                } else if (res == null) {
                    p.sendMessage("§aSent alliance request to §b" + target.name + "§a!");
                    for (UUID uid : target.members) {
                        Player online = Bukkit.getPlayer(uid);
                        if (online != null && target.hasRole(uid, FactionRole.LEADER)) {
                            online.sendMessage("§b🤝 " + mine.name + " sent an alliance request! Type §e/lf ally " + mine.name + " §bto accept.");
                        }
                    }
                } else {
                    p.sendMessage("§c" + res);
                }
            }
            case "unally" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf unally <faction>"); return true; }
                Faction mine = fm.getPlayerFaction(p.getUniqueId());
                if (mine == null || !mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
                    p.sendMessage("§cOnly the Faction Leader can break alliances!");
                    return true;
                }
                Faction target = fm.get(a.get(1));
                if (target == null) { p.sendMessage("§cFaction not found."); return true; }
                String err = fm.breakAlliance(mine, target);
                if (err != null) p.sendMessage("§c" + err);
                else Bukkit.broadcast(Component.text("💔 " + mine.name + " ended their alliance with " + target.name + ".", NamedTextColor.YELLOW));
            }
            case "mission" -> {
                if (a.size() < 3) { p.sendMessage("§cUsage: /lf mission <attack|stealth> <faction>"); return true; }
                Faction target = fm.get(a.get(2));
                String type = a.get(1).toLowerCase(Locale.ROOT);
                String err = switch (type) {
                    case "attack" -> bm.startAttackMission(p, target);
                    case "stealth" -> bm.startStealthMission(p, target);
                    default -> "Choose 'attack' or 'stealth'.";
                };
                if (err != null) p.sendMessage("§c" + err);
            }
            case "orders" -> {
                Faction mine = fm.getPlayerFaction(p.getUniqueId());
                if (mine == null || !mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
                    p.sendMessage("§cOnly Officers+ can command faction squads!");
                    return true;
                }
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf orders <patrol|follow|guard_keep|hunt|hold>"); return true; }
                try {
                    SquadOrder ord = SquadOrder.valueOf(a.get(1).toUpperCase(Locale.ROOT));
                    bm.setSquadOrder(mine, ord, p);
                    p.sendMessage("§aSquad order set to §e" + ord.name() + "§a!");
                } catch (IllegalArgumentException ex) {
                    p.sendMessage("§cValid orders: patrol, follow, guard_keep, hunt, hold");
                }
            }
            case "quest" -> {
                if (a.size() >= 2 && a.get(1).equalsIgnoreCase("turnin")) {
                    String err = kmm.turnInSupplies(p);
                    if (err != null) p.sendMessage("§c" + err);
                } else if (a.size() >= 2 && a.get(1).equalsIgnoreCase("reroll")) {
                    String err = kmm.rerollQuest(p);
                    if (err != null) p.sendMessage("§c" + err);
                } else if (FactionDialogUI.isBedrock(p)) {
                    var qp = fm.getOrAssignQuest(p.getUniqueId());
                    p.sendMessage("§6§lQuest Lv." + qp.level + ": §b" + qp.type.title + " §7(" + qp.progress + "/" + qp.target + ")");
                    p.sendMessage("§7" + qp.type.description);
                } else {
                    dialogUI.openQuestDialog(p);
                }
            }
            case "trade" -> {
                if (a.size() >= 3 && a.get(1).equalsIgnoreCase("accept")) {
                    String err = kmm.acceptTrade(p, a.get(2));
                    if (err != null) p.sendMessage("§c" + err);
                } else {
                    dialogUI.openTradeBoard(p);
                }
            }
            case "promote" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf promote <player>"); return true; }
                Faction mine = fm.getPlayerFaction(p.getUniqueId());
                if (mine == null || !mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
                    p.sendMessage("§cOnly Officers+ can promote members!");
                    return true;
                }
                UUID tid = findFactionMember(mine, a.get(1));
                if (tid == null) { p.sendMessage("§cMember not found in " + mine.name + "."); return true; }
                if (!mine.hasRole(p.getUniqueId(), FactionRole.LEADER) && mine.getRole(tid) != FactionRole.RECRUIT) {
                    p.sendMessage("§cOnly the Leader can promote above Member!");
                    return true;
                }
                String err = fm.promoteMember(mine, tid);
                p.sendMessage(err != null ? "§c" + err : "§aPromoted §e" + a.get(1) + " §ato §b" + mine.getRole(tid).display + "!");
            }
            case "demote" -> {
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf demote <player>"); return true; }
                Faction mine = fm.getPlayerFaction(p.getUniqueId());
                if (mine == null || !mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
                    p.sendMessage("§cOnly the Leader can demote members!");
                    return true;
                }
                UUID tid = findFactionMember(mine, a.get(1));
                if (tid == null) { p.sendMessage("§cMember not found in " + mine.name + "."); return true; }
                String err = fm.demoteMember(mine, tid);
                p.sendMessage(err != null ? "§c" + err : "§eDemoted " + a.get(1) + " to " + mine.getRole(tid).display + ".");
            }
            case "claim" -> {
                Faction f = fm.getPlayerFaction(p.getUniqueId());
                if (f == null || !f.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
                    p.sendMessage("§cOnly Officers+ can claim territory!");
                    return true;
                }
                String err = fm.claim(f, p.getLocation());
                p.sendMessage(err != null ? "§c" + err : "§aClaimed chunk for §e" + f.name + "§a!");
            }
            case "sethome" -> {
                Faction f = fm.getPlayerFaction(p.getUniqueId());
                if (f == null || !f.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
                    p.sendMessage("§cOnly the Faction Leader can set the faction home.");
                    return true;
                }
                f.setHome(FactionManager.snapToGround(p.getLocation()));
                BaseBuilder.buildOrUpgradeBase(f);
                bm.refreshFaction(f);
                fm.save();
                p.sendMessage("§aFaction home updated & base built!");
            }
            case "buildbase" -> {
                Faction f = a.size() > 1 ? fm.get(a.get(1)) : fm.getPlayerFaction(p.getUniqueId());
                if (f == null) { p.sendMessage("§cFaction not found."); return true; }
                if (!p.isOp() && (!f.members.contains(p.getUniqueId()) || !f.hasRole(p.getUniqueId(), FactionRole.GENERAL))) {
                    p.sendMessage("§cOnly Generals, Leaders, or Admins can rebuild a kingdom!");
                    return true;
                }
                BaseBuilder.buildOrUpgradeBase(f);
                bm.refreshFaction(f);
                p.sendMessage("§aBuilt/upgraded " + f.tier().display + " kingdom for §e" + f.name + "§a!");
            }
            case "tp" -> {
                if (!p.isOp()) { p.sendMessage("§cAdmin only."); return true; }
                if (a.size() < 2) { p.sendMessage("§cUsage: /lf tp <faction>"); return true; }
                Faction f = fm.get(a.get(1));
                if (f == null || f.home() == null) { p.sendMessage("§cFaction not found."); return true; }
                int dz = BaseBuilder.keepHalf(f.tier()) + 3;
                Location courtyard = f.home().clone().add(0, 1, dz);
                courtyard.setY(f.home().getBlockY() + 1);
                p.teleport(courtyard);
                p.sendMessage("§aTeleported to §e" + f.name + "§a's Keep courtyard!");
            }
            case "music" -> {
                boolean enabled = wam.toggleMusic(p);
                p.sendMessage(enabled ? "§aDynamic battle & boss music enabled." : "§eDynamic battle & boss music muted.");
            }
            case "info" -> {
                Faction f = a.size() > 1 ? fm.get(a.get(1)) : fm.getPlayerFaction(p.getUniqueId());
                if (f == null) { p.sendMessage("§cFaction not found (or you aren't in one)."); return true; }
                p.sendMessage("§6§l=== " + f.name + " ===");
                p.sendMessage("§7Tier: §e" + f.tier().display + " §7| Treasury: §a$" + (int) f.treasury + " §7| Conquests: §6" + f.conquestWins);
                p.sendMessage("§7Leader: §f" + f.leaderName + (f.isPlayerLed() ? " §b(Player)" : " §c(AI Boss)"));
                p.sendMessage("§7Bots: §e" + bm.countBots(f) + " §7(+§a" + f.bonusCitizens + "§7 Bonus) | Claims: §e" + f.claims.size());
                p.sendMessage("§7Allies: §b" + (f.allies.isEmpty() ? "None" : String.join(", ", f.allies))
                        + " §7| Wars: §c" + (f.wars.isEmpty() ? "None" : String.join(", ", f.wars)));
                if (f.home() != null) p.sendMessage("§7Home Coords: §f" + (int) f.hx + ", " + (int) f.hy + ", " + (int) f.hz);
            }
            default -> {
                p.sendMessage("§6§lLivingFactions Commands:");
                p.sendMessage("§e/lf §7- Dynasty Journal | §e/lf kit §7- PvP & Food Kit | §e/lf quest [turnin|reroll]");
                p.sendMessage("§e/lf create <name> §7| §e/lf join <fac> §7| §e/lf leave §7| §e/lf coup");
                p.sendMessage("§e/lf war/peace/ally/unally <fac> §7| §e/lf conquest <fac> §7| §e/lf trade");
                p.sendMessage("§e/lf mission <attack|stealth> <fac> §7| §e/lf orders <mode> §7| §e/lf promote/demote <player>");
                p.sendMessage("§e/lf claim §7| §e/lf sethome §7| §e/lf buildbase §7| §e/lf music §7| §e/lf gui");
            }
        }
        return true;
    }

    private UUID findFactionMember(Faction f, String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null && f.members.contains(online.getUniqueId())) return online.getUniqueId();
        for (UUID uid : f.members) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(uid);
            if (op.getName() != null && op.getName().equalsIgnoreCase(name)) return uid;
        }
        return null;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> a = Arrays.asList(args);
        if (a.size() == 1) {
            return List.of("create", "join", "leave", "war", "peace", "coup", "conquest", "ally", "unally",
                    "mission", "orders", "quest", "trade", "promote", "demote", "claim", "sethome",
                    "buildbase", "tp", "info", "music", "kit", "gui", "dialog");
        }
        String sub = a.get(0).toLowerCase(Locale.ROOT);
        if (a.size() == 2) {
            if (List.of("join", "war", "peace", "ally", "unally", "conquest", "info", "buildbase", "tp").contains(sub)) {
                List<String> names = new ArrayList<>();
                for (Faction f : fm.all()) names.add(f.name);
                return names;
            }
            if (sub.equals("mission")) return List.of("attack", "stealth");
            if (sub.equals("orders")) return List.of("patrol", "follow", "guard_keep", "hunt", "hold");
            if (sub.equals("quest")) return List.of("turnin", "reroll");
            if (sub.equals("trade")) return List.of("accept");
            if ((sub.equals("promote") || sub.equals("demote")) && sender instanceof Player p) {
                Faction mine = fm.getPlayerFaction(p.getUniqueId());
                if (mine != null) {
                    List<String> members = new ArrayList<>();
                    for (UUID uid : mine.members) {
                        OfflinePlayer op = Bukkit.getOfflinePlayer(uid);
                        if (op.getName() != null) members.add(op.getName());
                    }
                    return members;
                }
            }
        }
        if (a.size() == 3 && sub.equals("mission")) {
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
            lore.add(Component.text("Treasury: $" + (int) f.treasury + " | Conquests: " + f.conquestWins, NamedTextColor.GREEN));
            lore.add(Component.text("Bots: " + bm.countBots(f) + " (+" + f.bonusCitizens + " Bonus)", NamedTextColor.AQUA));
            lore.add(Component.text("Allies: " + (f.allies.isEmpty() ? "None" : String.join(", ", f.allies)), NamedTextColor.AQUA));
            lore.add(Component.text("Wars: " + (f.wars.isEmpty() ? "Peaceful" : String.join(", ", f.wars)), NamedTextColor.RED));
            lore.add(Component.empty());
            if (playerFac == null) lore.add(Component.text("Tap to JOIN this faction", NamedTextColor.YELLOW));
            else if (playerFac == f) lore.add(Component.text("Your Faction! Rank: " + playerFac.getRole(p.getUniqueId()).display, NamedTextColor.GOLD));
            else if (fm.isAllied(playerFac, f)) lore.add(Component.text("ALLY! Protected mutual peace", NamedTextColor.AQUA));
            else if (fm.isAtWar(playerFac, f)) lore.add(Component.text("AT WAR! Tap to make peace (Officer+)", NamedTextColor.RED));
            else lore.add(Component.text("Tap to DECLARE WAR (Officer+)", NamedTextColor.RED));
            meta.lore(lore);
            item.setItemMeta(meta);
            inv.setItem(slot++, item);
        }

        inv.setItem(28, button(Material.IRON_CHESTPLATE, "Claim PvP & Food Kit (/lf kit)", NamedTextColor.AQUA));
        inv.setItem(29, button(Material.BOOK, "Quest Info / Turn-In (/lf quest)", NamedTextColor.YELLOW));
        inv.setItem(30, button(Material.GOLDEN_SWORD, "Start Leadership Coup (/lf coup)", NamedTextColor.GOLD));
        inv.setItem(31, button(Material.NOTE_BLOCK, "Toggle Battle Music (/lf music)", NamedTextColor.LIGHT_PURPLE));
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

        if (slot == 28) { p.closeInventory(); p.performCommand("lf kit"); return; }
        if (slot == 29) { p.closeInventory(); p.performCommand("lf quest"); return; }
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
        else if (fm.isAllied(playerFac, clicked)) p.performCommand("lf info " + clicked.name);
        else if (fm.isAtWar(playerFac, clicked)) p.performCommand("lf peace " + clicked.name);
        else p.performCommand("lf war " + clicked.name);
    }
}
