package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.FactionRole;
import com.livingfactions.FactionManager.QuestProgress;
import com.livingfactions.FactionManager.QuestType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;

import java.time.Duration;
import java.util.*;

public class KingdomMechanicsManager implements Listener {

    public enum TradeGood {
        LOGS("Oak Logs", Material.OAK_LOG, 6.0),
        COAL("Coal", Material.COAL, 7.0),
        IRON("Iron Ingots", Material.IRON_INGOT, 18.0),
        GOLD("Gold Ingots", Material.GOLD_INGOT, 30.0),
        DIAMONDS("Diamonds", Material.DIAMOND, 110.0),
        EMERALDS("Emeralds", Material.EMERALD, 45.0),
        FOOD("Cooked Beef", Material.COOKED_BEEF, 8.0),
        TREASURY("Treasury ($)", null, 1.0);

        public final String display;
        public final Material material;
        public final double unitValue;

        TradeGood(String display, Material material, double unitValue) {
            this.display = display;
            this.material = material;
            this.unitValue = unitValue;
        }
    }

    public static class TradeOffer {
        public final String id;
        public final String fromFaction;
        public final String toFaction;
        public final UUID proposerId;
        public final TradeGood offerGood;
        public final int offerAmount;
        public final TradeGood requestGood;
        public final int requestAmount;
        public final long expiresAt;

        public TradeOffer(String id, String fromFaction, String toFaction, UUID proposerId,
                          TradeGood offerGood, int offerAmount, TradeGood requestGood, int requestAmount) {
            this.id = id;
            this.fromFaction = fromFaction;
            this.toFaction = toFaction;
            this.proposerId = proposerId;
            this.offerGood = offerGood;
            this.offerAmount = offerAmount;
            this.requestGood = requestGood;
            this.requestAmount = requestAmount;
            this.expiresAt = System.currentTimeMillis() + 5 * 60_000L;
        }
    }

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private BotManager bm;

    private final Map<UUID, String> lastTerritory = new HashMap<>();
    private final Map<UUID, Long> stealthMissionUntil = new HashMap<>();
    private final Map<UUID, Long> lastHeistLootAt = new HashMap<>();
    private final Map<String, TradeOffer> pendingTrades = new LinkedHashMap<>();
    private final Random rng = new Random();

    public KingdomMechanicsManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
    }

    public void setBotManager(BotManager bm) {
        this.bm = bm;
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    // =========================================================================
    // STEALTH MISSION HELPERS
    // =========================================================================

    public void markStealthMission(UUID playerId, long durationMs) {
        stealthMissionUntil.put(playerId, System.currentTimeMillis() + durationMs);
    }

    public boolean isStealthActive(Player p) {
        if (p == null) return false;
        return p.hasPotionEffect(PotionEffectType.INVISIBILITY)
                || stealthMissionUntil.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private void revealStealth(Player p, Faction owner) {
        stealthMissionUntil.remove(p.getUniqueId());
        p.removePotionEffect(PotionEffectType.INVISIBILITY);
        p.sendMessage(Component.text("👁 You were SPOTTED by " + owner.name + " guards! Cover blown!", NamedTextColor.RED, TextDecoration.BOLD));
        if (bm != null) {
            bm.addThreat(owner, p, 35);
            bm.triggerAlarm(owner, p.getLocation(), p);
        }
    }

    private boolean isSpottedByGuard(Faction owner, Location loc) {
        if (bm == null) return false;
        for (Entity e : loc.getWorld().getNearbyEntities(loc, 6.0, 4.0, 6.0)) {
            if (e instanceof LivingEntity le && bm.getBotFaction(le) == owner && bm.isGuardBot(le)) {
                return true;
            }
        }
        return false;
    }

    // =========================================================================
    // CHUNK BLOCK, GRIEF & EXPLOSION PROTECTION
    // =========================================================================

    /** Shared rule for bucket/ignite/armor-stand/item-frame actions: Members of the owner, or active war. */
    private boolean mayBuildAt(Player p, Location loc) {
        if (p.isOp()) return true;
        Faction owner = fm.getFactionAt(loc);
        if (owner == null) return true;
        Faction pFac = fm.getPlayerFaction(p.getUniqueId());
        if (pFac == owner) return owner.hasRole(p.getUniqueId(), FactionRole.MEMBER);
        return fm.isAtWar(pFac, owner);
    }

    private void denyProtected(Player p, Location loc) {
        Faction owner = fm.getFactionAt(loc);
        p.sendActionBar(Component.text("⛔ Protected by " + (owner == null ? "this kingdom" : owner.name) + "!", NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (p.isOp()) return;

        Location loc = e.getBlock().getLocation();
        Faction owner = fm.getFactionAt(loc);
        if (owner == null) return;

        Faction pFac = fm.getPlayerFaction(p.getUniqueId());
        if (pFac == owner) {
            if (!owner.hasRole(p.getUniqueId(), FactionRole.MEMBER)) {
                e.setCancelled(true);
                p.sendActionBar(Component.text("⛔ Recruits cannot break kingdom blocks! Complete Quest Lv.1 (/lf quest).", NamedTextColor.RED));
                return;
            }
            // Protect Keep vault blocks from accidental breaking unless General+
            Location home = owner.home();
            if (home != null && home.getWorld().equals(loc.getWorld()) && loc.distanceSquared(home) <= 120
                    && !owner.hasRole(p.getUniqueId(), FactionRole.GENERAL)) {
                e.setCancelled(true);
                p.sendActionBar(Component.text("⛔ Only Generals & Leader can modify the Central Keep!", NamedTextColor.YELLOW));
            }
            return;
        }

        if (fm.isAtWar(pFac, owner)) {
            // At war: allow siege breaching!
            if (bm != null) {
                bm.addThreat(owner, p, 5);
                Location home = owner.home();
                if (home != null && home.getWorld().equals(loc.getWorld()) && loc.distanceSquared(home) <= 900) {
                    bm.triggerAlarm(owner, loc, p);
                }
            }
            return;
        }

        e.setCancelled(true);
        p.sendActionBar(Component.text("⛔ Protected by " + owner.name + " (Declare war to breach walls!)", NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (p.isOp()) return;

        Location loc = e.getBlock().getLocation();
        Faction owner = fm.getFactionAt(loc);
        if (owner == null) return;

        Faction pFac = fm.getPlayerFaction(p.getUniqueId());
        if (pFac == owner) {
            if (!owner.hasRole(p.getUniqueId(), FactionRole.MEMBER)) {
                e.setCancelled(true);
                p.sendActionBar(Component.text("⛔ Recruits cannot build inside faction territory! Complete Quest Lv.1 (/lf quest).", NamedTextColor.RED));
            }
            return;
        }

        if (fm.isAtWar(pFac, owner)) return; // Sieges can place ladders/TNT/blocks

        e.setCancelled(true);
        p.sendActionBar(Component.text("⛔ Protected by " + owner.name + "!", NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        if (mayBuildAt(e.getPlayer(), e.getBlock().getLocation())) return;
        e.setCancelled(true);
        denyProtected(e.getPlayer(), e.getBlock().getLocation());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (mayBuildAt(e.getPlayer(), e.getBlock().getLocation())) return;
        e.setCancelled(true);
        denyProtected(e.getPlayer(), e.getBlock().getLocation());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        Player igniter = e.getPlayer();
        if (igniter != null) {
            if (mayBuildAt(igniter, e.getBlock().getLocation())) return;
            e.setCancelled(true);
            denyProtected(igniter, e.getBlock().getLocation());
            return;
        }
        // Lava / spreading fire must not burn peaceful kingdoms
        BlockIgniteEvent.IgniteCause cause = e.getCause();
        if (cause == BlockIgniteEvent.IgniteCause.SPREAD || cause == BlockIgniteEvent.IgniteCause.LAVA) {
            Faction owner = fm.getFactionAt(e.getBlock().getLocation());
            if (owner != null && owner.wars.isEmpty()) e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        Faction owner = fm.getFactionAt(e.getBlock().getLocation());
        if (owner != null && owner.wars.isEmpty()) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        if (!(e.getRemover() instanceof Player p)) return;
        if (mayBuildAt(p, e.getEntity().getLocation())) return;
        e.setCancelled(true);
        denyProtected(p, e.getEntity().getLocation());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent e) {
        if (mayBuildAt(e.getPlayer(), e.getRightClicked().getLocation())) return;
        e.setCancelled(true);
        denyProtected(e.getPlayer(), e.getRightClicked().getLocation());
    }

    /** Only deliberate siege weapons (TNT, TNT minecarts, end crystals) can blast a kingdom at war. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        Entity src = e.getEntity();
        boolean siegeWeapon = src instanceof TNTPrimed || src instanceof ExplosiveMinecart || src instanceof EnderCrystal;
        filterProtectedExplosion(e.blockList(), siegeWeapon);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        filterProtectedExplosion(e.blockList(), true); // respawn anchors / beds count as siege tools
    }

    private void filterProtectedExplosion(List<Block> blocks, boolean siegeWeapon) {
        blocks.removeIf(b -> {
            Faction owner = fm.getFactionAt(b.getLocation());
            if (owner == null) return false;
            return !(siegeWeapon && !owner.wars.isEmpty());
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onContainerInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (e.getHand() != EquipmentSlot.HAND) return; // the event fires once per hand
        if (!(e.getClickedBlock().getState(false) instanceof Container)) return;

        Player p = e.getPlayer();
        if (p.isOp()) return;
        Location loc = e.getClickedBlock().getLocation();
        Faction owner = fm.getFactionAt(loc);
        if (owner == null) return;

        Faction pFac = fm.getPlayerFaction(p.getUniqueId());
        if (pFac == owner) return;

        boolean atWar = fm.isAtWar(pFac, owner);
        boolean stealth = isStealthActive(p);

        if (!atWar && !stealth) {
            e.setCancelled(true);
            p.sendActionBar(Component.text("⛔ Locked by " + owner.name + "! Start a War or Stealth Mission to rob them.", NamedTextColor.RED));
            return;
        }

        // Stealth or War Looting!
        if (stealth) {
            if (isSpottedByGuard(owner, loc)) {
                revealStealth(p, owner);
                e.setCancelled(true); // cover blown: the vault stays shut this time
            } else {
                long now = System.currentTimeMillis();
                if (now - lastHeistLootAt.getOrDefault(p.getUniqueId(), 0L) >= 12_000L) {
                    lastHeistLootAt.put(p.getUniqueId(), now);
                    double stolen = pFac != null
                            ? fm.lootTreasury(pFac, owner, 0.04)
                            : Math.min(owner.treasury, 120.0);
                    if (pFac == null) {
                        owner.treasury = Math.max(0, owner.treasury - stolen);
                        fm.save();
                    }
                    p.getInventory().addItem(new ItemStack(Material.EMERALD, 2 + rng.nextInt(3)));
                    p.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.3f);
                    p.sendMessage(Component.text("🥷 Stealth Heist! Quietly siphoned $" + (int) stolen + " + Emeralds from " + owner.name + "!",
                            NamedTextColor.DARK_AQUA, TextDecoration.BOLD));
                    recordQuestProgress(p, QuestType.STEALTH_PLUNDER, 1);
                }
            }
        } else {
            // Open war looting triggers alarm
            if (bm != null) {
                bm.addThreat(owner, p, 25);
                bm.triggerAlarm(owner, loc, p);
            }
            recordQuestProgress(p, QuestType.STEALTH_PLUNDER, 1);
        }
    }

    // =========================================================================
    // TERRITORY BORDER TITLE POPUPS
    // =========================================================================

    @EventHandler(ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent e) {
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null) return;
        // Cheap chunk comparison (no Chunk objects) - this event fires constantly
        if ((from.getBlockX() >> 4) == (to.getBlockX() >> 4)
                && (from.getBlockZ() >> 4) == (to.getBlockZ() >> 4)
                && from.getWorld().equals(to.getWorld())) {
            return;
        }

        Player p = e.getPlayer();
        Faction nowFac = fm.getFactionAt(to);
        String nowName = nowFac == null ? "" : nowFac.name;
        String prevName = lastTerritory.getOrDefault(p.getUniqueId(), "");

        if (nowName.equals(prevName)) return;
        lastTerritory.put(p.getUniqueId(), nowName);

        if (nowFac == null) {
            p.sendActionBar(Component.text("🌲 Entering Unclaimed Wilderness", NamedTextColor.DARK_GREEN));
            return;
        }

        Faction pFac = fm.getPlayerFaction(p.getUniqueId());
        Component main;
        Component sub;
        if (pFac == nowFac) {
            main = Component.text("⚔ " + nowFac.name, NamedTextColor.GREEN, TextDecoration.BOLD);
            sub = Component.text("Home Kingdom [" + nowFac.tier().display + "] — Rank: " + nowFac.getRole(p.getUniqueId()).display, NamedTextColor.GRAY);
        } else if (fm.isAllied(pFac, nowFac)) {
            main = Component.text("🤝 " + nowFac.name, NamedTextColor.AQUA, TextDecoration.BOLD);
            sub = Component.text("Allied Territory [" + nowFac.tier().display + "]", NamedTextColor.GRAY);
        } else if (fm.isAtWar(pFac, nowFac)) {
            main = Component.text("☠ " + nowFac.name, NamedTextColor.RED, TextDecoration.BOLD);
            sub = Component.text("⚠ WAR ZONE — Sieges & PvP Active!", NamedTextColor.YELLOW);
        } else {
            main = Component.text("⚑ " + nowFac.name, nowFac.tier().color, TextDecoration.BOLD);
            sub = Component.text("Protected Territory [" + nowFac.tier().display + "]", NamedTextColor.GRAY);
        }

        p.showTitle(Title.title(main, sub, Title.Times.times(
                Duration.ofMillis(250), Duration.ofMillis(1700), Duration.ofMillis(450))));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        lastTerritory.remove(id);
        stealthMissionUntil.remove(id);
        lastHeistLootAt.remove(id);
    }

    // =========================================================================
    // SCALING QUESTS & RANK-UP SYSTEM
    // =========================================================================

    public void recordQuestProgress(Player p, QuestType type, int amount) {
        if (p == null || amount <= 0) return;
        QuestProgress qp = fm.getOrAssignQuest(p.getUniqueId());
        if (qp.type != type) return;

        qp.progress = Math.min(qp.target, qp.progress + amount);
        fm.setQuest(p.getUniqueId(), qp);

        if (qp.isComplete()) {
            completeQuestAndPromote(p, qp);
        } else {
            p.sendActionBar(Component.text("📜 Quest Lv." + qp.level + " (" + qp.type.title + "): "
                    + qp.progress + "/" + qp.target, NamedTextColor.GOLD));
        }
    }

    public String turnInSupplies(Player p) {
        QuestProgress qp = fm.getOrAssignQuest(p.getUniqueId());
        if (qp.type != QuestType.DELIVER_SUPPLIES) {
            return "Your current quest is '" + qp.type.title + "', not Quartermaster Run.";
        }
        int needed = Math.max(1, qp.target - qp.progress);
        int turnedIn = takeAnySupplies(p, needed);
        if (turnedIn <= 0) {
            return "Bring Iron Ingots, Oak/Spruce Logs, or Coal in your inventory to turn in!";
        }
        Faction f = fm.getPlayerFaction(p.getUniqueId());
        if (f != null) {
            f.treasury += turnedIn * 12.0;
            fm.save();
        }
        p.sendMessage(Component.text("📦 Turned in " + turnedIn + " supplies!", NamedTextColor.GREEN));
        recordQuestProgress(p, QuestType.DELIVER_SUPPLIES, turnedIn);
        return null;
    }

    private void completeQuestAndPromote(Player p, QuestProgress qp) {
        int lvl = qp.level;
        int emeralds = 3 + lvl * 2;
        p.getInventory().addItem(new ItemStack(Material.EMERALD, emeralds));
        p.giveExp(30 * lvl);
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.15f);

        Faction f = fm.getPlayerFaction(p.getUniqueId());
        if (f != null) {
            f.treasury += 150.0 * lvl;
            FactionRole current = f.getRole(p.getUniqueId());
            FactionRole promotedTo = null;

            if (lvl == 1 && current == FactionRole.RECRUIT) {
                f.setRole(p.getUniqueId(), FactionRole.MEMBER);
                promotedTo = FactionRole.MEMBER;
            } else if (lvl == 2 && current.power < FactionRole.OFFICER.power) {
                f.setRole(p.getUniqueId(), FactionRole.OFFICER);
                promotedTo = FactionRole.OFFICER;
            } else if (lvl == 3 && current.power < FactionRole.GENERAL.power) {
                f.setRole(p.getUniqueId(), FactionRole.GENERAL);
                promotedTo = FactionRole.GENERAL;
            } else if (lvl >= 4) {
                f.bonusCitizens = Math.min(20, f.bonusCitizens + 1);
            }
            fm.save();

            p.sendMessage(Component.text("🏆 QUEST LV." + lvl + " COMPLETE! ", NamedTextColor.GOLD, TextDecoration.BOLD)
                    .append(Component.text("+" + emeralds + " Emeralds, +$" + (150 * lvl) + " Treasury"
                            + (lvl >= 4 ? ", +1 Bonus Citizen!" : "!"), NamedTextColor.GREEN)));
            if (promotedTo != null) {
                Bukkit.broadcast(Component.text("🎖 RANK UP: ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text(p.getName() + " was promoted to " + promotedTo.display
                                + " in " + f.name + "!", promotedTo.color)));
            }
        } else {
            p.sendMessage(Component.text("🏆 QUEST LV." + lvl + " COMPLETE! +" + emeralds + " Emeralds!", NamedTextColor.GOLD));
        }

        QuestProgress next = fm.createNextQuest(lvl + 1);
        fm.setQuest(p.getUniqueId(), next);
        p.sendMessage(Component.text("📜 New Quest Lv." + next.level + ": ", NamedTextColor.AQUA)
                .append(Component.text(next.type.title + " (" + next.target + ") — " + next.type.description, NamedTextColor.GRAY)));
    }

    private int takeAnySupplies(Player p, int maxAmount) {
        Material[] accepted = {Material.IRON_INGOT, Material.OAK_LOG, Material.SPRUCE_LOG, Material.COAL};
        PlayerInventory inv = p.getInventory();
        int totalTaken = 0;
        for (int i = 0; i < inv.getSize() && totalTaken < maxAmount; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null) continue;
            boolean ok = false;
            for (Material m : accepted) if (it.getType() == m) { ok = true; break; }
            if (!ok) continue;

            int take = Math.min(maxAmount - totalTaken, it.getAmount());
            totalTaken += take;
            if (take >= it.getAmount()) inv.setItem(i, null);
            else it.setAmount(it.getAmount() - take);
        }
        return totalTaken;
    }

    // =========================================================================
    // INTER-FACTION RESOURCE TRADING
    // =========================================================================

    public List<TradeOffer> getPendingTradesFor(Faction f) {
        long now = System.currentTimeMillis();
        pendingTrades.values().removeIf(t -> t.expiresAt < now);
        List<TradeOffer> list = new ArrayList<>();
        for (TradeOffer t : pendingTrades.values()) {
            if (t.toFaction.equalsIgnoreCase(f.name)) list.add(t);
        }
        return list;
    }

    public String proposeTrade(Player sender, Faction target, TradeGood offerGood, int offerAmt,
                               TradeGood reqGood, int reqAmt) {
        Faction mine = fm.getPlayerFaction(sender.getUniqueId());
        if (mine == null) return "Join a faction first.";
        if (!mine.hasRole(sender.getUniqueId(), FactionRole.OFFICER)) return "Only Officers, Generals, or Leaders can trade for the faction.";
        if (target == null || target == mine) return "Choose a different target faction.";
        if (fm.isAtWar(mine, target)) return "Cannot trade with an enemy faction while at war!";
        if (offerAmt <= 0 || reqAmt <= 0) return "Trade amounts must be positive.";

        long nowMs = System.currentTimeMillis();
        pendingTrades.values().removeIf(t -> t.expiresAt < nowMs);

        // Verify sender/faction actually has the offered good
        if (!hasGood(sender, mine, offerGood, offerAmt)) {
            return "Insufficient " + offerGood.display + " (need " + offerAmt + ").";
        }

        // AI-led Faction evaluates deal automatically.
        // The AI always buys low and sells high (allies trade at fair value), so no buy/sell loop can print money.
        if (target.bot && !target.isPlayerLed()) {
            boolean allied = fm.isAllied(mine, target);
            double offerVal = offerAmt * offerGood.unitValue * (allied ? 1.00 : 0.90);
            double reqVal = reqAmt * reqGood.unitValue * (allied ? 1.00 : 1.10);
            if (reqGood == TradeGood.TREASURY && target.treasury < reqAmt) {
                return target.name + " doesn't have $" + reqAmt + " in its treasury right now.";
            }
            if (offerVal < reqVal) {
                return target.name + " rejected the deal! (They value your offer at $" + (int) offerVal
                        + " but want $" + (int) reqVal + " for theirs)";
            }

            takeGood(sender, mine, offerGood, offerAmt);
            giveGood(sender, mine, reqGood, reqAmt);
            if (offerGood == TradeGood.TREASURY) target.treasury += offerAmt;
            else target.treasury += offerAmt * offerGood.unitValue * 0.5;
            if (reqGood == TradeGood.TREASURY) target.treasury = Math.max(0, target.treasury - reqAmt);
            fm.save();

            sender.playSound(sender.getLocation(), Sound.ENTITY_VILLAGER_TRADE, 1.0f, 1.1f);
            Bukkit.broadcast(Component.text("🤝 TRADE DEAL: ", NamedTextColor.GOLD)
                    .append(Component.text(mine.name + " traded " + offerAmt + "x " + offerGood.display
                            + " to " + target.name + " for " + reqAmt + "x " + reqGood.display + "!", NamedTextColor.GREEN)));
            return null;
        }

        // Player-led Faction receives live trade proposal
        String id;
        do {
            id = "T" + (1000 + rng.nextInt(9000));
        } while (pendingTrades.containsKey(id));
        TradeOffer offer = new TradeOffer(id, mine.name, target.name, sender.getUniqueId(), offerGood, offerAmt, reqGood, reqAmt);
        pendingTrades.put(id, offer);

        for (UUID uid : target.members) {
            Player online = Bukkit.getPlayer(uid);
            if (online != null && target.hasRole(uid, FactionRole.OFFICER)) {
                online.sendMessage(Component.text("📦 TRADE OFFER [" + id + "] from " + mine.name + ": ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text("They give " + offerAmt + "x " + offerGood.display
                                + " for your " + reqAmt + "x " + reqGood.display
                                + ". Accept via /lf or /lf trade accept " + id, NamedTextColor.YELLOW)));
            }
        }
        sender.sendMessage(Component.text("Sent Trade Offer [" + id + "] to " + target.name + "!", NamedTextColor.GREEN));
        return null;
    }

    public String acceptTrade(Player acceptor, String tradeId) {
        TradeOffer offer = pendingTrades.get(tradeId);
        if (offer == null || offer.expiresAt < System.currentTimeMillis()) {
            pendingTrades.remove(tradeId);
            return "Trade offer expired or not found.";
        }
        Faction toFac = fm.get(offer.toFaction);
        Faction fromFac = fm.get(offer.fromFaction);
        if (toFac == null || fromFac == null) {
            pendingTrades.remove(tradeId);
            return "Faction no longer exists.";
        }
        if (fm.getPlayerFaction(acceptor.getUniqueId()) != toFac || !toFac.hasRole(acceptor.getUniqueId(), FactionRole.OFFICER)) {
            return "Only Officers+ of " + toFac.name + " can accept this trade.";
        }
        if (fm.isAtWar(fromFac, toFac)) {
            pendingTrades.remove(tradeId);
            return "Cannot trade while the factions are at war.";
        }

        // Any physical item in the deal needs the proposer online, otherwise items would vanish
        boolean physical = offer.offerGood != TradeGood.TREASURY || offer.requestGood != TradeGood.TREASURY;
        Player proposer = Bukkit.getPlayer(offer.proposerId);
        if (physical && (proposer == null || !proposer.isOnline())) {
            return "The proposing player must be online to complete a trade that involves items.";
        }
        if (!hasGood(proposer, fromFac, offer.offerGood, offer.offerAmount)) {
            return fromFac.name + " no longer has " + offer.offerAmount + "x " + offer.offerGood.display + "!";
        }
        if (!hasGood(acceptor, toFac, offer.requestGood, offer.requestAmount)) {
            return "You don't have " + offer.requestAmount + "x " + offer.requestGood.display + "!";
        }

        takeGood(proposer, fromFac, offer.offerGood, offer.offerAmount);
        takeGood(acceptor, toFac, offer.requestGood, offer.requestAmount);
        giveGood(acceptor, toFac, offer.offerGood, offer.offerAmount);
        giveGood(proposer, fromFac, offer.requestGood, offer.requestAmount);
        pendingTrades.remove(tradeId);
        fm.save();

        acceptor.playSound(acceptor.getLocation(), Sound.ENTITY_VILLAGER_TRADE, 1.0f, 1.0f);
        Bukkit.broadcast(Component.text("🤝 TRADE COMPLETED: ", NamedTextColor.GOLD)
                .append(Component.text(fromFac.name + " ⇄ " + toFac.name + " (" + offer.offerAmount + "x "
                        + offer.offerGood.display + " for " + offer.requestAmount + "x " + offer.requestGood.display + ")", NamedTextColor.GREEN)));
        return null;
    }

    private boolean hasGood(Player p, Faction f, TradeGood good, int amt) {
        if (good == TradeGood.TREASURY) return f != null && f.treasury >= amt;
        if (p == null) return false;
        int c = 0;
        for (ItemStack it : p.getInventory().getContents()) {
            if (it != null && it.getType() == good.material) c += it.getAmount();
        }
        return c >= amt;
    }

    private void takeGood(Player p, Faction f, TradeGood good, int amt) {
        if (good == TradeGood.TREASURY) {
            f.treasury = Math.max(0, f.treasury - amt);
            return;
        }
        PlayerInventory inv = p.getInventory();
        int left = amt;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null || it.getType() != good.material) continue;
            int take = Math.min(left, it.getAmount());
            left -= take;
            if (take >= it.getAmount()) inv.setItem(i, null);
            else it.setAmount(it.getAmount() - take);
        }
    }

    private void giveGood(Player p, Faction f, TradeGood good, int amt) {
        if (good == TradeGood.TREASURY) {
            f.treasury += amt;
            return;
        }
        if (p == null) return;
        int remaining = amt;
        while (remaining > 0) {
            int stack = Math.min(64, remaining);
            remaining -= stack;
            Map<Integer, ItemStack> left = p.getInventory().addItem(new ItemStack(good.material, stack));
            for (ItemStack extra : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), extra);
        }
    }
}
