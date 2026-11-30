package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.FactionRole;
import com.livingfactions.FactionManager.QuestType;
import com.livingfactions.FactionManager.WealthTier;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.npc.MemoryNPCDataStore;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.npc.NPCRegistry;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.LookClose;
import net.citizensnpcs.trait.SkinTrait;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.EntityEffect;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;

public class BotManager implements Listener {

    public enum BotRole { GUARD, SCOUT, GATHERER, MINER, CIVILIAN, TRADER, WITCH, REALTOR, RAIDER, STEALTH }
    public enum GuardDuty { GATE_N, GATE_S, GATE_W, GATE_E, TOWER_NW, TOWER_NE, TOWER_SW, TOWER_SE, PATROL, ROYAL_ADD }
    public enum CombatStyle { SWORDSMAN, SHIELD_TANK, AXE_BREAKER, ARCHER }
    public enum SquadOrder { PATROL, FOLLOW, GUARD_KEEP, HUNT, HOLD }

    private static class BotEntry {
        final Faction faction;
        final BotRole role;
        final GuardDuty duty;
        final CombatStyle style;
        final NPC citizensNpc;
        final LivingEntity fallbackMob;
        final Location anchor;
        final boolean isBossAdd;
        final boolean isRaider;
        String raidTargetFaction;
        UUID missionCommanderId;
        long missionExpiresAt = 0L;

        ItemStack meleeWeapon, rangedWeapon, offhandGear;
        boolean holdingRanged = false;
        int gapplesLeft = 0, pearlsLeft = 0;
        boolean hasTotem = false;

        long lastShotMs = 0L, lastEatMs = 0L, lastPearlMs = 0L, lastJumpCritMs = 0L;
        long lastShieldMs = 0L, shieldingUntilMs = 0L, lastStrafeFlipMs = 0L;
        int strafeSign = 1;

        int collectorPhase = 0;
        long nextWorkMs = 0L, phaseStartedMs = System.currentTimeMillis();
        final List<ItemStack> carried = new ArrayList<>();

        Location lastTrackedPos;
        long lastMovedMs = System.currentTimeMillis();
        int stuckStrikes = 0;
        long lastChatterMs = 0L;

        BotEntry(Faction faction, BotRole role, GuardDuty duty, CombatStyle style,
                 NPC citizensNpc, LivingEntity fallbackMob, Location anchor,
                 boolean isBossAdd, boolean isRaider) {
            this.faction = faction;
            this.role = role;
            this.duty = duty;
            this.style = style;
            this.citizensNpc = citizensNpc;
            this.fallbackMob = fallbackMob;
            this.anchor = anchor;
            this.isBossAdd = isBossAdd;
            this.isRaider = isRaider;
            this.lastTrackedPos = anchor == null ? null : anchor.clone();
        }

        LivingEntity entity() {
            if (citizensNpc != null && citizensNpc.isSpawned() && citizensNpc.getEntity() instanceof LivingEntity le) {
                return le.isValid() && !le.isDead() ? le : null;
            }
            if (fallbackMob != null && fallbackMob.isValid() && !fallbackMob.isDead()) return fallbackMob;
            return null;
        }

        boolean isShopNpc() { return role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR; }
        boolean isCombatant() { return role == BotRole.GUARD || role == BotRole.SCOUT || role == BotRole.RAIDER || role == BotRole.STEALTH; }
    }

    private static class BossState {
        final Faction faction;
        final BotEntry entry;
        final List<BotEntry> adds = new ArrayList<>();
        int phase = 1;
        long lastLeapMs = 0L, leapLandCheckAtMs = 0L, lastBarrageMs = 0L;
        boolean leapPendingSlam = false, phase2Triggered = false, phase3Triggered = false;

        BossState(Faction faction, BotEntry entry) {
            this.faction = faction;
            this.entry = entry;
        }
    }

    private static class RaidState {
        final String attacker, defender;
        final long startedAt;
        final List<BotEntry> raiders = new ArrayList<>();
        boolean plundered = false, finished = false;

        RaidState(String attacker, String defender, long startedAt) {
            this.attacker = attacker;
            this.defender = defender;
            this.startedAt = startedAt;
        }
    }

    private static final String[] CIVILIAN_SKINS = {"Grian", "MumboJumbo", "GoodTimesWithScar", "GeminiTay", "fWhip", "Steve", "Alex"};
    private static final String[] GREETINGS = {
            "May our banners fly forever!",
            "The Keep vaults are filling nicely today.",
            "Visit the Market Bazaar for gapples and pearls!",
            "The Arcane Witch can reroll your enchantments!"
    };

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private KingdomNpcUI npcUI;
    private KingdomMechanicsManager kmm;
    private final boolean hasCitizens;
    private NPCRegistry registry;

    private final Map<String, List<BotEntry>> factionBots = new HashMap<>();
    private final Map<UUID, BotEntry> entityLookup = new HashMap<>();
    private final Map<String, BossState> bossByFaction = new HashMap<>();
    private final Map<UUID, BossState> bossByEntity = new HashMap<>();
    private final Map<UUID, UUID> trackedPearls = new HashMap<>();

    private final Map<String, Long> alarmUntil = new HashMap<>();
    private final Map<String, Location> alarmSpot = new HashMap<>();
    private final Map<String, Long> aggroUntil = new HashMap<>();
    private final Map<String, UUID> aggroTarget = new HashMap<>();
    private final Map<String, Map<UUID, Integer>> threatScores = new HashMap<>();
    private final Map<String, SquadOrder> squadOrders = new HashMap<>();
    private final Map<String, UUID> squadCommanders = new HashMap<>();
    private final Map<String, RaidState> activeRaids = new HashMap<>();
    private final Map<String, Long> warStartedAt = new HashMap<>();
    private final Map<String, Integer> warCasualties = new HashMap<>();
    private final Map<UUID, Long> greetingCooldown = new HashMap<>();
    private final Map<UUID, Long> missionCooldown = new HashMap<>();

    private final Random rng = new Random();
    private BukkitTask combatTask, townTask, diplomacyTask;
    private long lastAiDiplomacyMs = System.currentTimeMillis();

    public BotManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
        this.hasCitizens = Bukkit.getPluginManager().isPluginEnabled("Citizens");
        if (hasCitizens) {
            registry = CitizensAPI.createAnonymousNPCRegistry(new MemoryNPCDataStore());
            plugin.getLogger().info("Citizens 2 hooked! Full LivingFactions AI active.");
        } else {
            plugin.getLogger().warning("Citizens not found - using vanilla fallback.");
        }
    }

    public void setNpcUI(KingdomNpcUI npcUI) { this.npcUI = npcUI; }
    public void setMechanicsManager(KingdomMechanicsManager kmm) { this.kmm = kmm; }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        combatTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickCombatAndBosses, 20L, 10L);
        townTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickKingdomsAndTowns, 40L, 25L);
        diplomacyTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickDiplomacyAndThreatDecay, 600L, 600L);
    }

    public void stop() {
        if (combatTask != null) combatTask.cancel();
        if (townTask != null) townTask.cancel();
        if (diplomacyTask != null) diplomacyTask.cancel();
        for (String key : new ArrayList<>(factionBots.keySet())) despawnFaction(key);
        for (String key : new ArrayList<>(bossByFaction.keySet())) {
            Faction f = fm.get(key);
            if (f != null) removeBoss(f);
        }
        cleanupAllRaids();
        entityLookup.clear();
        bossByEntity.clear();
        trackedPearls.clear();
    }

    // --------------------------------------------------------- Public API

    public void refreshFaction(Faction f) {
        if (f == null) return;
        despawnFaction(f.name.toLowerCase(Locale.ROOT));
    }

    public int countBots(Faction f) {
        List<BotEntry> list = factionBots.get(f.name.toLowerCase(Locale.ROOT));
        if (list == null) return 0;
        int c = 0;
        for (BotEntry b : list) if (b.entity() != null && !b.isShopNpc()) c++;
        return c;
    }

    public boolean isBot(Entity e) { return entityLookup.containsKey(e.getUniqueId()); }

    public Faction getBotFaction(Entity e) {
        BotEntry b = entityLookup.get(e.getUniqueId());
        return (b == null || b.isShopNpc()) ? null : b.faction;
    }

    public boolean isBoss(Entity e) { return bossByEntity.containsKey(e.getUniqueId()); }

    public Faction getBossFaction(Entity e) {
        BossState bs = bossByEntity.get(e.getUniqueId());
        return bs == null ? null : bs.faction;
    }

    private Faction getAnyFaction(Entity ent) {
        if (ent == null) return null;
        BotEntry b = entityLookup.get(ent.getUniqueId());
        if (b != null) return b.faction;
        BossState bs = bossByEntity.get(ent.getUniqueId());
        if (bs != null) return bs.faction;
        if (ent instanceof Player p && !p.hasMetadata("NPC")) return fm.getPlayerFaction(p.getUniqueId());
        return null;
    }

    public void setSquadOrder(Faction f, SquadOrder order, Player commander) {
        if (f == null) return;
        String key = f.name.toLowerCase(Locale.ROOT);
        squadOrders.put(key, order);
        if (commander != null) squadCommanders.put(key, commander.getUniqueId());
        for (BotEntry b : factionBots.getOrDefault(key, Collections.emptyList())) {
            if (b.isCombatant() && !b.isRaider) cancelNavigation(b);
        }
    }

    public SquadOrder getSquadOrder(Faction f) {
        return f == null ? SquadOrder.PATROL : squadOrders.getOrDefault(f.name.toLowerCase(Locale.ROOT), SquadOrder.PATROL);
    }

    public int getThreat(Faction f, UUID playerId) {
        Map<UUID, Integer> m = threatScores.get(f.name.toLowerCase(Locale.ROOT));
        return m == null ? 0 : m.getOrDefault(playerId, 0);
    }

    public void addThreat(Faction f, Player p, int amount) {
        if (f == null || p == null || fm.getPlayerFaction(p.getUniqueId()) == f || fm.isAllied(fm.getPlayerFaction(p.getUniqueId()), f)) return;
        String key = f.name.toLowerCase(Locale.ROOT);
        Map<UUID, Integer> map = threatScores.computeIfAbsent(key, k -> new HashMap<>());
        int updated = Math.min(200, map.getOrDefault(p.getUniqueId(), 0) + amount);
        map.put(p.getUniqueId(), updated);
        aggroFaction(f, p);
        if (updated >= 50 && amount >= 20) {
            p.sendActionBar(Component.text("⚠ You are WANTED by " + f.name + "!", NamedTextColor.RED, TextDecoration.BOLD));
        }
    }

    public void triggerAlarm(Faction f, Location spot, Player intruder) {
        if (f == null || spot == null) return;
        String key = f.name.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        boolean fresh = alarmUntil.getOrDefault(key, 0L) < now;
        alarmUntil.put(key, now + 35_000L);
        alarmSpot.put(key, spot.clone());
        if (intruder != null) aggroFaction(f, intruder);
        if (fresh) {
            spot.getWorld().playSound(spot, Sound.ITEM_GOAT_HORN_SOUND_0, 1.4f, 0.95f);
            spot.getWorld().playSound(spot, Sound.BLOCK_BELL_USE, 1.2f, 1.0f);
        }
    }

    public void aggroFaction(Faction f, Player p) {
        if (f == null || p == null) return;
        String key = f.name.toLowerCase(Locale.ROOT);
        aggroUntil.put(key, System.currentTimeMillis() + 65_000L);
        aggroTarget.put(key, p.getUniqueId());
    }

    // --------------------------------------------------------- General+ Army & Stealth Missions

    public String startAttackMission(Player general, Faction target) {
        Faction mine = fm.getPlayerFaction(general.getUniqueId());
        if (mine == null) return "Join a faction first.";
        if (!mine.hasRole(general.getUniqueId(), FactionRole.GENERAL)) return "Only Generals or the Leader can launch army missions!";
        if (target == null || target == mine) return "Choose a valid enemy faction.";
        if (!fm.isAtWar(mine, target)) return "You must declare war on " + target.name + " before launching an assault!";

        long cd = missionCooldown.getOrDefault(general.getUniqueId(), 0L) - System.currentTimeMillis();
        if (cd > 0) return "Mission on cooldown (" + (cd / 1000L + 1) + "s).";
        missionCooldown.put(general.getUniqueId(), System.currentTimeMillis() + 120_000L);

        int count = 4 + mine.tier().ordinal();
        List<BotEntry> list = factionBots.computeIfAbsent(mine.name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
        for (int i = 0; i < count; i++) {
            Location spawn = findSafeStandLocation(general.getLocation().clone().add((i - count / 2.0) * 1.4, 0, -2));
            CombatStyle st = (i == 0) ? CombatStyle.AXE_BREAKER : (i % 3 == 0 ? CombatStyle.ARCHER : CombatStyle.SWORDSMAN);
            BotEntry soldier = spawnRoleNpc(mine, BotRole.RAIDER, GuardDuty.PATROL, st, spawn, i, false, true);
            if (soldier != null) {
                soldier.raidTargetFaction = target.name;
                soldier.missionCommanderId = general.getUniqueId();
                soldier.missionExpiresAt = System.currentTimeMillis() + 150_000L;
                list.add(soldier);
            }
        }
        general.getWorld().playSound(general.getLocation(), Sound.ITEM_GOAT_HORN_SOUND_0, 1.4f, 1.0f);
        Bukkit.broadcast(Component.text("⚔ ASSAULT SQUAD: ", NamedTextColor.RED, TextDecoration.BOLD)
                .append(Component.text(general.getName() + " mobilized " + count + " " + mine.name + " soldiers against " + target.name + "!", NamedTextColor.GOLD)));
        return null;
    }

    public String startStealthMission(Player general, Faction target) {
        Faction mine = fm.getPlayerFaction(general.getUniqueId());
        if (mine == null) return "Join a faction first.";
        if (!mine.hasRole(general.getUniqueId(), FactionRole.GENERAL)) return "Only Generals or the Leader can launch stealth heists!";
        if (target == null || target == mine) return "Choose a different target faction.";
        if (fm.isAllied(mine, target)) return "Cannot heist your ally " + target.name + "!";

        long cd = missionCooldown.getOrDefault(general.getUniqueId(), 0L) - System.currentTimeMillis();
        if (cd > 0) return "Mission on cooldown (" + (cd / 1000L + 1) + "s).";
        missionCooldown.put(general.getUniqueId(), System.currentTimeMillis() + 120_000L);

        int durTicks = 2400;
        general.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, durTicks, 0, false, false));
        general.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, durTicks, 1, false, false));
        general.playSound(general.getLocation(), Sound.ENTITY_WITCH_DRINK, 1.0f, 1.1f);
        if (kmm != null) kmm.markStealthMission(general.getUniqueId(), 120_000L);

        List<BotEntry> list = factionBots.computeIfAbsent(mine.name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
        for (int i = 0; i < 3; i++) {
            Location spawn = findSafeStandLocation(general.getLocation().clone().add((i - 1) * 1.5, 0, -2));
            BotEntry ghost = spawnRoleNpc(mine, BotRole.STEALTH, GuardDuty.PATROL, CombatStyle.SWORDSMAN, spawn, i, false, true);
            if (ghost != null) {
                ghost.raidTargetFaction = target.name;
                ghost.missionCommanderId = general.getUniqueId();
                ghost.missionExpiresAt = System.currentTimeMillis() + 120_000L;
                LivingEntity ge = ghost.entity();
                if (ge != null) {
                    ge.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, durTicks, 0, false, false));
                    ge.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, durTicks, 1, false, false));
                }
                list.add(ghost);
            }
        }
        general.sendMessage(Component.text("🥷 STEALTH HEIST ACTIVE (2m): You & 3 infiltrators are Invisible! Sneak into "
                + target.name + "'s Keep chests/barrels without stepping within 6 blocks of a Guard.", NamedTextColor.DARK_AQUA, TextDecoration.BOLD));
        return null;
    }

    // --------------------------------------------------------- Combat, Water Escape & Boss Tick (0.5s)

    private void tickCombatAndBosses() {
        long now = System.currentTimeMillis();

        for (List<BotEntry> list : factionBots.values()) {
            Iterator<BotEntry> it = list.iterator();
            while (it.hasNext()) {
                BotEntry b = it.next();
                if (b.missionExpiresAt > 0 && now >= b.missionExpiresAt) {
                    destroyEntry(b);
                    it.remove();
                    continue;
                }
                LivingEntity le = b.entity();
                if (le == null) continue;

                if (!b.isShopNpc() && (le.isInWater() || le.getEyeLocation().getBlock().isLiquid())) {
                    rescueFromWater(b, le);
                }

                if (!b.isCombatant()) continue;

                if (b.shieldingUntilMs > 0 && now >= b.shieldingUntilMs) {
                    b.shieldingUntilMs = 0L;
                    le.clearActiveItem();
                }

                if (b.missionCommanderId != null) {
                    Player cmd = Bukkit.getPlayer(b.missionCommanderId);
                    if (b.role == BotRole.STEALTH && cmd != null && cmd.isOnline() && cmd.getWorld().equals(le.getWorld())) {
                        boolean stillHidden = kmm == null || kmm.isStealthActive(cmd);
                        if (stillHidden) {
                            if (le.getLocation().distanceSquared(cmd.getLocation()) > 16.0) navigate(b, cmd.getLocation(), 1.25f);
                            continue;
                        }
                        le.removePotionEffect(PotionEffectType.INVISIBILITY);
                        LivingEntity coverTarget = findBestCombatTarget(b, le, 20.0);
                        if (coverTarget != null) {
                            runPvpCombatAi(b, le, coverTarget, now);
                            continue;
                        }
                    }
                    LivingEntity enemy = findBestCombatTarget(b, le, 26.0);
                    if (enemy != null) runPvpCombatAi(b, le, enemy, now);
                    else if (cmd != null && cmd.isOnline() && cmd.getWorld().equals(le.getWorld())
                            && le.getLocation().distanceSquared(cmd.getLocation()) > 25.0) {
                        navigate(b, cmd.getLocation(), 1.24f);
                    }
                    continue;
                }

                double scanRange = b.isRaider ? 36.0 : (b.role == BotRole.SCOUT ? 30.0 : 24.0);
                LivingEntity enemy = findBestCombatTarget(b, le, scanRange);
                if (enemy != null) runPvpCombatAi(b, le, enemy, now);
                else if (b.holdingRanged) swapWeapon(b, le, false);
            }
        }

        for (BossState bs : new ArrayList<>(bossByFaction.values())) tickBossAi(bs, now);
        tickActiveRaids(now);
    }

    private void rescueFromWater(BotEntry b, LivingEntity le) {
        Location home = b.faction.home();
        Vector push = new Vector(0, 0.38, 0);
        if (home != null && home.getWorld().equals(le.getWorld())) {
            Vector toHome = home.toVector().subtract(le.getLocation().toVector()).setY(0);
            if (toHome.lengthSquared() > 0.2) push.add(toHome.normalize().multiply(0.28));
        }
        le.setVelocity(push);
        le.setRemainingAir(le.getMaximumAir());
    }

    private void runPvpCombatAi(BotEntry b, LivingEntity le, LivingEntity target, long now) {
        double dist = Math.sqrt(le.getLocation().distanceSquared(target.getLocation()));
        faceEntity(b, le, target);

        double maxHp = getMaxHp(le);
        if (b.gapplesLeft > 0 && le.getHealth() < maxHp * 0.42 && (now - b.lastEatMs) >= 14_000L) {
            eatGoldenApple(b, le, now);
            return;
        }
        if (b.pearlsLeft > 0 && dist >= 16.0 && dist <= 38.0 && (now - b.lastPearlMs) >= 18_000L && le.hasLineOfSight(target)) {
            throwEnderPearlAt(b, le, target, now);
        }
        if (b.style == CombatStyle.SHIELD_TANK && dist <= 12.0 && b.offhandGear != null
                && b.offhandGear.getType() == Material.SHIELD && (now - b.lastShieldMs) >= 4_500L) {
            b.lastShieldMs = now;
            b.shieldingUntilMs = now + 1_300L;
            le.startUsingItem(EquipmentSlot.OFF_HAND);
        }

        boolean canShoot = b.rangedWeapon != null && dist >= 9.0 && dist <= 28.0 && le.hasLineOfSight(target);
        if (canShoot) {
            if (!b.holdingRanged) swapWeapon(b, le, true);
            long shootDelay = (b.style == CombatStyle.ARCHER) ? 1_300L : 2_100L;
            if ((now - b.lastShotMs) >= shootDelay) {
                fireArrowAt(le, target, b.faction.tier());
                b.lastShotMs = now;
            }
            if (!isTowerDuty(b.duty)) setCombatChaseTarget(b, target, 1.12f);
            return;
        }

        if (b.holdingRanged) swapWeapon(b, le, false);
        if (isTowerDuty(b.duty) && dist > 6.5) return;
        if (target instanceof Creeper && dist <= 4.5) return;

        float speed = switch (b.faction.tier()) {
            case POOR -> 1.05f;
            case SETTLER -> 1.12f;
            case RICH -> 1.20f;
            case EMPIRE -> 1.28f;
        };
        setCombatChaseTarget(b, target, speed);

        if (dist <= 4.6) {
            if ((now - b.lastStrafeFlipMs) >= 2_200L) { b.lastStrafeFlipMs = now; b.strafeSign = -b.strafeSign; }
            if ((now - b.lastJumpCritMs) >= 2_400L && le.isOnGround()) {
                b.lastJumpCritMs = now;
                Vector dir = target.getLocation().toVector().subtract(le.getLocation().toVector()).setY(0);
                if (dir.lengthSquared() > 0.01) {
                    dir.normalize();
                    Vector side = new Vector(-dir.getZ(), 0, dir.getX()).multiply(0.24 * b.strafeSign);
                    le.setVelocity(le.getVelocity().add(dir.multiply(0.18).add(side).setY(0.36)));
                    le.getWorld().spawnParticle(Particle.CRIT, target.getEyeLocation(), 6, 0.25, 0.25, 0.25, 0.1);
                }
            }
        }
    }

    private void tickBossAi(BossState bs, long now) {
        LivingEntity le = bs.entry.entity();
        if (le == null) return;
        if (le.isInWater()) rescueFromWater(bs.entry, le);
        bs.adds.removeIf(add -> add.entity() == null);

        double hpRatio = le.getHealth() / Math.max(1.0, getMaxHp(le));
        if (!bs.phase2Triggered && hpRatio <= 0.65) {
            bs.phase2Triggered = true;
            bs.phase = 2;
            le.getWorld().playSound(le.getLocation(), Sound.ITEM_GOAT_HORN_SOUND_0, 1.6f, 0.85f);
            le.getWorld().spawnParticle(Particle.FLAME, le.getLocation().add(0, 1, 0), 35, 1.0, 1.0, 1.0, 0.08);
            broadcastNearby(le.getLocation(), 40,
                    Component.text("🔥 " + bs.faction.leaderName + " roared in rage and summoned Royal Guards!", NamedTextColor.GOLD, TextDecoration.BOLD));
            spawnRoyalAdds(bs, le.getLocation(), 2);
        }
        if (!bs.phase3Triggered && hpRatio <= 0.30) {
            bs.phase3Triggered = true;
            bs.phase = 3;
            le.setGlowing(true);
            le.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 200, 0, true, false));
            le.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 200, 0, true, false));
            broadcastNearby(le.getLocation(), 40,
                    Component.text("⚡ " + bs.faction.leaderName + " entered OVERDRIVE!", NamedTextColor.RED, TextDecoration.BOLD));
            if (bs.entry.gapplesLeft > 0) eatGoldenApple(bs.entry, le, now);
        }
        if (bs.phase == 3) le.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, le.getLocation().add(0, 1, 0), 6, 0.4, 0.5, 0.4, 0.02);

        if (bs.leapPendingSlam && now >= bs.leapLandCheckAtMs && (le.isOnGround() || now >= bs.leapLandCheckAtMs + 800L)) {
            bs.leapPendingSlam = false;
            performSeismicSlamImpact(bs, le);
        }

        Player target = findBossTarget(bs.faction, le.getLocation(), 48);
        if (target == null) return;
        double dist = le.getLocation().distance(target.getLocation());

        if (bs.phase >= 2 && !bs.leapPendingSlam && dist >= 6.0 && dist <= 18.0 && (now - bs.lastLeapMs) >= 11_000L) {
            bs.lastLeapMs = now;
            bs.leapPendingSlam = true;
            bs.leapLandCheckAtMs = now + 550L;
            Vector dash = target.getLocation().toVector().subtract(le.getLocation().toVector()).setY(0).normalize().multiply(0.95).setY(0.62);
            le.setVelocity(dash);
            le.getWorld().playSound(le.getLocation(), Sound.ENTITY_ENDER_PEARL_THROW, 1.0f, 0.6f);
            return;
        }
        if (bs.phase == 3 && dist >= 7.0 && dist <= 26.0 && (now - bs.lastBarrageMs) >= 7_000L && le.hasLineOfSight(target)) {
            bs.lastBarrageMs = now;
            fireArrowSpread(le, target, 5, 0.14);
        }
        runPvpCombatAi(bs.entry, le, target, now);
    }

    private void performSeismicSlamImpact(BossState bs, LivingEntity le) {
        Location center = le.getLocation();
        center.getWorld().spawnParticle(Particle.EXPLOSION, center, 3, 0.5, 0.2, 0.5, 0.0);
        center.getWorld().spawnParticle(Particle.FLAME, center, 40, 2.5, 0.3, 2.5, 0.1);
        center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.1f, 0.9f);
        double dmg = 4.5 + bs.faction.tier().ordinal() * 1.8;

        for (Entity e : center.getWorld().getNearbyEntities(center, 5.5, 3.5, 5.5)) {
            if (e instanceof Player p && !p.hasMetadata("NPC")
                    && p.getGameMode() != GameMode.CREATIVE && p.getGameMode() != GameMode.SPECTATOR) {
                p.damage(dmg, le);
                Vector kb = p.getLocation().toVector().subtract(center.toVector()).setY(0);
                if (kb.lengthSquared() < 0.01) kb = new Vector(1, 0, 0);
                p.setVelocity(kb.normalize().multiply(0.85).setY(0.45));
            }
        }
    }

    private void spawnRoyalAdds(BossState bs, Location origin, int count) {
        List<BotEntry> list = factionBots.computeIfAbsent(bs.faction.name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
        for (int i = 0; i < count; i++) {
            Location loc = findSafeStandLocation(origin.clone().add((i == 0 ? -3 : 3), 0, 2));
            BotEntry add = spawnRoleNpc(bs.faction, BotRole.GUARD, GuardDuty.ROYAL_ADD,
                    i == 0 ? CombatStyle.AXE_BREAKER : CombatStyle.SWORDSMAN, loc, i, true, false);
            if (add != null) { bs.adds.add(add); list.add(add); }
        }
    }

    // --------------------------------------------------------- Kingdom & Town Life (1.25s)

    private void tickKingdomsAndTowns() {
        long now = System.currentTimeMillis();
        for (Faction f : fm.all()) {
            Location home = f.home();
            if (home == null || home.getWorld() == null) continue;
            String key = f.name.toLowerCase(Locale.ROOT);
            List<BotEntry> bots = factionBots.computeIfAbsent(key, k -> new ArrayList<>());

            if (!isAnyPlayerNear(home, 165)) {
                if (!bots.isEmpty()) despawnFaction(key);
                continue;
            }

            bots.removeIf(b -> {
                if (b.entity() == null) {
                    if (b.citizensNpc != null) b.citizensNpc.destroy();
                    return true;
                }
                return false;
            });

            ensurePopulation(f, bots, home);
            boolean night = isNight(home.getWorld());
            boolean alarmActive = alarmUntil.getOrDefault(key, 0L) > now;
            SquadOrder order = getSquadOrder(f);

            int followIndex = 0;
            for (BotEntry b : bots) {
                if (b.isRaider || b.missionCommanderId != null) continue;
                tickKingdomNpc(b, f, home, now, night, alarmActive, order, followIndex);
                if (order == SquadOrder.FOLLOW && b.isCombatant()) followIndex++;
            }
        }
    }

    private void ensurePopulation(Faction f, List<BotEntry> bots, Location home) {
        int bonusG = f.bonusCitizens / 2;
        int bonusC = f.bonusCitizens - bonusG;
        int[] counts = switch (f.tier()) {
            case POOR -> new int[]{6 + bonusG, 3, 2, 2, 4 + bonusC};
            case SETTLER -> new int[]{10 + bonusG, 5, 3, 3, 6 + bonusC};
            case RICH -> new int[]{14 + bonusG, 7, 4, 4, 9 + bonusC};
            case EMPIRE -> new int[]{18 + bonusG, 10, 5, 5, 13 + bonusC};
        };

        ensureRole(f, bots, BotRole.GUARD, counts[0], home);
        ensureRole(f, bots, BotRole.SCOUT, counts[1], home);
        ensureRole(f, bots, BotRole.GATHERER, counts[2], home);
        ensureRole(f, bots, BotRole.MINER, counts[3], home);
        ensureRole(f, bots, BotRole.CIVILIAN, counts[4], home);

        List<Location> traders = BaseBuilder.getTraderLocations(f);
        long curTraders = bots.stream().filter(b -> b.role == BotRole.TRADER).count();
        for (int i = (int) curTraders; i < traders.size(); i++) {
            BotEntry t = spawnRoleNpc(f, BotRole.TRADER, GuardDuty.PATROL, CombatStyle.SWORDSMAN, traders.get(i), i, false, false);
            if (t != null) bots.add(t);
        }
        if (bots.stream().noneMatch(b -> b.role == BotRole.WITCH)) {
            BotEntry w = spawnRoleNpc(f, BotRole.WITCH, GuardDuty.PATROL, CombatStyle.SWORDSMAN, BaseBuilder.getWitchLocation(f), 0, false, false);
            if (w != null) bots.add(w);
        }
        if (bots.stream().noneMatch(b -> b.role == BotRole.REALTOR)) {
            BotEntry r = spawnRoleNpc(f, BotRole.REALTOR, GuardDuty.PATROL, CombatStyle.SWORDSMAN, BaseBuilder.getHouseBrokerLocation(f), 0, false, false);
            if (r != null) bots.add(r);
        }
    }

    private void ensureRole(Faction f, List<BotEntry> bots, BotRole role, int needed, Location home) {
        long cur = bots.stream().filter(b -> b.role == role && !b.isBossAdd && !b.isRaider && b.missionCommanderId == null).count();
        for (int i = (int) cur; i < needed; i++) {
            GuardDuty duty = assignGuardDuty(role, i);
            CombatStyle style = assignCombatStyle(role, duty, i);
            BotEntry spawned = spawnRoleNpc(f, role, duty, style, pickInitialSpawn(f, role, duty, home), i, false, false);
            if (spawned != null) bots.add(spawned);
        }
    }

    private GuardDuty assignGuardDuty(BotRole role, int index) {
        if (role != BotRole.GUARD) return GuardDuty.PATROL;
        return switch (index) {
            case 0 -> GuardDuty.GATE_N;
            case 1 -> GuardDuty.GATE_S;
            case 2 -> GuardDuty.GATE_W;
            case 3 -> GuardDuty.GATE_E;
            case 4 -> GuardDuty.TOWER_NW;
            case 5 -> GuardDuty.TOWER_NE;
            case 6 -> GuardDuty.TOWER_SW;
            case 7 -> GuardDuty.TOWER_SE;
            default -> GuardDuty.PATROL;
        };
    }

    private CombatStyle assignCombatStyle(BotRole role, GuardDuty duty, int index) {
        if (isTowerDuty(duty)) return CombatStyle.ARCHER;
        if (role == BotRole.SCOUT) return (index % 3 == 0) ? CombatStyle.AXE_BREAKER : CombatStyle.SWORDSMAN;
        if (role == BotRole.GUARD) {
            return switch (index % 4) {
                case 0 -> CombatStyle.SHIELD_TANK;
                case 1 -> CombatStyle.AXE_BREAKER;
                case 2 -> CombatStyle.ARCHER;
                default -> CombatStyle.SWORDSMAN;
            };
        }
        return CombatStyle.SWORDSMAN;
    }

    private boolean isTowerDuty(GuardDuty duty) {
        return duty == GuardDuty.TOWER_NW || duty == GuardDuty.TOWER_NE || duty == GuardDuty.TOWER_SW || duty == GuardDuty.TOWER_SE;
    }

    private Location pickInitialSpawn(Faction f, BotRole role, GuardDuty duty, Location home) {
        int r = BaseBuilder.radius(f.tier());
        int wallH = switch (f.tier()) { case POOR -> 4; case SETTLER -> 6; case RICH -> 8; case EMPIRE -> 11; };
        int towerTopY = home.getBlockY() + wallH + (f.tier() == WealthTier.POOR ? 3 : 6);
        Location raw;
        if (role == BotRole.GUARD) {
            raw = switch (duty) {
                case GATE_N -> home.clone().add(0, 1, -(r - 3));
                case GATE_S -> home.clone().add(0, 1, +(r - 3));
                case GATE_W -> home.clone().add(-(r - 3), 1, 0);
                case GATE_E -> home.clone().add(+(r - 3), 1, 0);
                case TOWER_NW -> new Location(home.getWorld(), home.getX() - r + 2.5, towerTopY, home.getZ() - r + 2.5);
                case TOWER_NE -> new Location(home.getWorld(), home.getX() + r - 2.5, towerTopY, home.getZ() - r + 2.5);
                case TOWER_SW -> new Location(home.getWorld(), home.getX() - r + 2.5, towerTopY, home.getZ() + r - 2.5);
                case TOWER_SE -> new Location(home.getWorld(), home.getX() + r - 2.5, towerTopY, home.getZ() + r - 2.5);
                default -> home.clone().add(rng.nextInt(14) - 7, 1, rng.nextInt(14) - 7);
            };
        } else if (role == BotRole.SCOUT) {
            double a = rng.nextDouble() * Math.PI * 2;
            raw = home.clone().add(Math.cos(a) * (r + 10 + rng.nextInt(25)), 0, Math.sin(a) * (r + 10 + rng.nextInt(25)));
            raw.setY(raw.getWorld().getHighestBlockYAt(raw, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1);
        } else if (role == BotRole.GATHERER) {
            raw = Optional.ofNullable(BaseBuilder.getLumberYardLocation(f)).orElse(home).clone().add(rng.nextInt(4) - 2, 0, rng.nextInt(4) - 2);
        } else if (role == BotRole.MINER) {
            raw = Optional.ofNullable(BaseBuilder.getMineLocation(f)).orElse(home).clone().add(rng.nextInt(4) - 2, 0, rng.nextInt(4) - 2);
        } else {
            List<Location> hangouts = BaseBuilder.getCivilianHangouts(f);
            raw = hangouts.isEmpty() ? home.clone() : hangouts.get(rng.nextInt(hangouts.size())).clone();
            raw.setY(home.getY() + 1);
        }
        return findSafeStandLocation(raw);
    }

    private Location findSafeStandLocation(Location raw) {
        if (raw == null || raw.getWorld() == null) return raw;
        World w = raw.getWorld();
        int bx = raw.getBlockX(), by = raw.getBlockY(), bz = raw.getBlockZ();

        for (int dy = 0; dy <= 10; dy++) {
            for (int r = 0; r <= 2; r++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        int y = by + dy;
                        if (isStandable(w, bx + dx, y, bz + dz)) {
                            return new Location(w, bx + dx + 0.5, y, bz + dz + 0.5, raw.getYaw(), raw.getPitch());
                        }
                        if (dy > 0 && dy <= 4 && isStandable(w, bx + dx, by - dy, bz + dz)) {
                            return new Location(w, bx + dx + 0.5, by - dy, bz + dz + 0.5, raw.getYaw(), raw.getPitch());
                        }
                    }
                }
            }
        }
        int topY = w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        if (!w.getBlockAt(bx, topY, bz).isLiquid()) {
            return new Location(w, bx + 0.5, topY + 1, bz + 0.5, raw.getYaw(), raw.getPitch());
        }
        return raw;
    }

    private boolean isStandable(World w, int x, int y, int z) {
        Block floor = w.getBlockAt(x, y - 1, z);
        Block feet = w.getBlockAt(x, y, z);
        Block head = w.getBlockAt(x, y + 1, z);
        return floor.getType().isSolid() && !floor.isLiquid()
                && feet.isPassable() && !feet.isLiquid()
                && head.isPassable() && !head.isLiquid();
    }

    private void tickKingdomNpc(BotEntry b, Faction f, Location home, long now, boolean night, boolean alarmActive, SquadOrder order, int followIndex) {
        LivingEntity le = b.entity();
        if (le == null) return;

        if (b.isShopNpc()) {
            if (le.getLocation().distanceSquared(b.anchor) > 2.25) navigate(b, b.anchor, 1.0f);
            else {
                Player nearest = findNearestAnyPlayer(le.getLocation(), 8.0);
                if (nearest != null) faceEntity(b, le, nearest);
                else if (b.citizensNpc != null) b.citizensNpc.faceLocation(b.anchor.clone().add(b.anchor.getDirection().multiply(4)));
                else le.setRotation(b.anchor.getYaw(), 0f);
            }
            return;
        }

        if (b.isCombatant() && findBestCombatTarget(b, le, 18.0) != null) return;

        if (alarmActive) {
            if (!b.isCombatant()) {
                Location keepSafe = home.clone().add(rng.nextInt(5) - 2, 1, rng.nextInt(5) - 2);
                if (le.getLocation().distanceSquared(keepSafe) > 16.0) navigateViaRoad(b, f, keepSafe, 1.32f);
                return;
            }
            Location rally = alarmSpot.get(f.name.toLowerCase(Locale.ROOT));
            if (rally != null && b.duty == GuardDuty.PATROL && le.getLocation().distanceSquared(rally) > 36.0) {
                navigateViaRoad(b, f, rally, 1.25f);
                return;
            }
        }

        if (b.isCombatant() && !b.isBossAdd) {
            if (order == SquadOrder.HOLD) { cancelNavigation(b); return; }
            if (order == SquadOrder.FOLLOW) {
                UUID cmdId = squadCommanders.get(f.name.toLowerCase(Locale.ROOT));
                Player cmd = cmdId == null ? null : Bukkit.getPlayer(cmdId);
                if (cmd != null && cmd.isOnline() && cmd.getWorld().equals(le.getWorld()) && followIndex < 6) {
                    double angle = Math.toRadians(135 + followIndex * 22);
                    Vector behind = cmd.getLocation().getDirection().setY(0).normalize();
                    double cos = Math.cos(angle), sin = Math.sin(angle);
                    Vector offset = new Vector(behind.getX() * cos - behind.getZ() * sin, 0, behind.getX() * sin + behind.getZ() * cos).multiply(3.2 + (followIndex / 2));
                    Location form = findSafeStandLocation(cmd.getLocation().clone().add(offset));
                    if (le.getLocation().distanceSquared(form) > 9.0) navigate(b, form, 1.22f);
                    return;
                }
            } else if (order == SquadOrder.GUARD_KEEP && b.duty != GuardDuty.PATROL) {
                if (le.getLocation().distanceSquared(home) > 225.0) navigateViaRoad(b, f, home.clone().add(rng.nextInt(14) - 7, 1, rng.nextInt(14) - 7), 1.15f);
                return;
            } else if (order == SquadOrder.HUNT) {
                LivingEntity hunt = findBestCombatTarget(b, le, 85.0);
                if (hunt != null) { setCombatChaseTarget(b, hunt, 1.25f); return; }
            }
        }

        if (b.role == BotRole.MINER || b.role == BotRole.GATHERER) {
            tickCollectorWork(b, f, home, now);
            checkStuckRecovery(b, le, now);
            return;
        }

        if (b.role == BotRole.CIVILIAN) {
            if (night) {
                Location shelter = Optional.ofNullable(BaseBuilder.getPlotCenter(f, Math.abs(le.getEntityId()) % 4)).orElse(home);
                if (le.getLocation().distanceSquared(shelter) > 25.0) navigateViaRoad(b, f, shelter, 1.0f);
            } else {
                Player friendly = findNearestFriendlyPlayer(f, le.getLocation(), 5.5);
                if (friendly != null && (now - b.lastChatterMs) >= 35_000L && (now - greetingCooldown.getOrDefault(friendly.getUniqueId(), 0L)) >= 25_000L) {
                    b.lastChatterMs = now;
                    greetingCooldown.put(friendly.getUniqueId(), now);
                    faceEntity(b, le, friendly);
                    friendly.sendActionBar(Component.text("[" + f.name + " Citizen] ", f.tier().color).append(Component.text(GREETINGS[rng.nextInt(GREETINGS.length)], NamedTextColor.WHITE)));
                } else if (rng.nextInt(3) == 0) {
                    List<Location> hangouts = BaseBuilder.getCivilianHangouts(f);
                    if (!hangouts.isEmpty()) navigateViaRoad(b, f, hangouts.get(rng.nextInt(hangouts.size())).clone().add(rng.nextInt(7) - 3, 0, rng.nextInt(7) - 3), 0.92f);
                }
            }
            checkStuckRecovery(b, le, now);
            return;
        }

        if (b.role == BotRole.GUARD) {
            if (isTowerDuty(b.duty) || b.duty.name().startsWith("GATE_")) {
                if (le.getLocation().distanceSquared(b.anchor) > 12.0) navigate(b, b.anchor, 1.05f);
                return;
            }
            if (rng.nextInt(3) == 0) {
                int span = BaseBuilder.radius(f.tier()) - 6;
                navigateViaRoad(b, f, home.clone().add(rng.nextInt(span * 2) - span, 1, rng.nextInt(span * 2) - span), 1.0f);
            }
        } else if (b.role == BotRole.SCOUT && rng.nextInt(3) == 0) {
            int r = BaseBuilder.radius(f.tier());
            double a = rng.nextDouble() * Math.PI * 2;
            Location dest = findSafeStandLocation(home.clone().add(Math.cos(a) * (r + 10 + rng.nextInt(35)), 0, Math.sin(a) * (r + 10 + rng.nextInt(35))));
            navigate(b, dest, 1.08f);
        }
        checkStuckRecovery(b, le, now);
    }

    // --------------------------------------------------------- Collectors & Smelting

    private void tickCollectorWork(BotEntry b, Faction f, Location home, long now) {
        LivingEntity le = b.entity();
        if (le == null) return;
        float speed = !f.wars.isEmpty() ? 1.18f : 1.05f;

        if (b.collectorPhase == 0) {
            Location site = b.role == BotRole.MINER ? BaseBuilder.getMineLocation(f) : BaseBuilder.getLumberYardLocation(f);
            if (site == null) return;
            if (le.getLocation().distanceSquared(site) > 20.0 && (now - b.phaseStartedMs) < 25_000L) {
                navigateViaRoad(b, f, site, speed);
                return;
            }
            if (now < b.nextWorkMs) return;

            le.swingMainHand();
            site.getWorld().playSound(site, b.role == BotRole.MINER ? Sound.BLOCK_STONE_BREAK : Sound.BLOCK_WOOD_BREAK, 0.45f, 1.0f);
            generateCollectedHaul(b, f.tier());
            setEquipmentSlot(b, EquipmentSlot.HAND, b.carried.get(0).clone());
            b.collectorPhase = (b.role == BotRole.MINER && f.tier().ordinal() >= WealthTier.SETTLER.ordinal()) ? 1 : 2;
            b.nextWorkMs = now + 3_500L;
            b.phaseStartedMs = now;
        } else if (b.collectorPhase == 1) {
            Location mine = BaseBuilder.getMineLocation(f);
            Location furnace = mine == null ? home : mine.clone().add(3, 0, 2);
            if (le.getLocation().distanceSquared(furnace) > 14.0 && (now - b.phaseStartedMs) < 12_000L) {
                navigate(b, furnace, speed);
                return;
            }
            if (now < b.nextWorkMs) return;

            smeltCarriedOres(b);
            furnace.getWorld().spawnParticle(Particle.FLAME, furnace.clone().add(0, 1.2, 0), 8, 0.25, 0.25, 0.25, 0.01);
            if (!b.carried.isEmpty()) setEquipmentSlot(b, EquipmentSlot.HAND, b.carried.get(0).clone());
            b.collectorPhase = 2;
            b.nextWorkMs = now + 2_500L;
            b.phaseStartedMs = now;
        } else {
            List<Location> chests = BaseBuilder.getCollectorChestLocations(f);
            if (chests.isEmpty()) return;
            Location chestLoc = chests.get(Math.abs(le.getEntityId()) % chests.size());
            if (le.getLocation().distanceSquared(chestLoc) > 25.0 && (now - b.phaseStartedMs) < 26_000L) {
                navigateViaRoad(b, f, chestLoc, speed);
                return;
            }
            depositIntoKeepChest(chests, b.carried);
            f.treasury += (b.role == BotRole.MINER ? 10 + f.tier().ordinal() * 7 : 7 + f.tier().ordinal() * 5);
            b.carried.clear();
            setEquipmentSlot(b, EquipmentSlot.HAND, b.meleeWeapon);
            b.collectorPhase = 0;
            b.nextWorkMs = now + 3_500L;
            b.phaseStartedMs = now;
        }
    }

    private void generateCollectedHaul(BotEntry b, WealthTier tier) {
        b.carried.clear();
        int mult = 1 + tier.ordinal();
        if (b.role == BotRole.MINER) {
            b.carried.add(new ItemStack(Material.RAW_IRON, 2 + rng.nextInt(2 * mult)));
            b.carried.add(new ItemStack(Material.COAL, 2 + rng.nextInt(3 * mult)));
            if (tier.ordinal() >= 1 && rng.nextBoolean()) b.carried.add(new ItemStack(Material.RAW_GOLD, 1 + rng.nextInt(mult)));
            if (tier.ordinal() >= 2 && rng.nextInt(4) == 0) b.carried.add(new ItemStack(Material.DIAMOND, 1 + rng.nextInt(2)));
        } else {
            b.carried.add(new ItemStack(rng.nextBoolean() ? Material.OAK_LOG : Material.SPRUCE_LOG, 4 + rng.nextInt(4 * mult)));
            b.carried.add(new ItemStack(rng.nextBoolean() ? Material.WHEAT : Material.BREAD, 2 + rng.nextInt(3)));
            if (tier.ordinal() >= 1 && rng.nextInt(3) == 0) b.carried.add(new ItemStack(Material.COOKED_BEEF, 2));
        }
    }

    private void smeltCarriedOres(BotEntry b) {
        List<ItemStack> smelted = new ArrayList<>();
        for (ItemStack it : b.carried) {
            if (it.getType() == Material.RAW_IRON) smelted.add(new ItemStack(Material.IRON_INGOT, it.getAmount()));
            else if (it.getType() == Material.RAW_GOLD) smelted.add(new ItemStack(Material.GOLD_INGOT, it.getAmount()));
            else smelted.add(it);
        }
        b.carried.clear();
        b.carried.addAll(smelted);
    }

    private void depositIntoKeepChest(List<Location> chests, List<ItemStack> items) {
        if (items.isEmpty()) return;
        List<ItemStack> rem = new ArrayList<>(items);
        for (Location cLoc : chests) {
            if (cLoc.getBlock().getState() instanceof Container container) {
                Map<Integer, ItemStack> left = container.getInventory().addItem(rem.toArray(new ItemStack[0]));
                if (left.isEmpty()) return;
                rem = new ArrayList<>(left.values());
            }
        }
    }

    // --------------------------------------------------------- AI Diplomacy, Alliances & Raids

    private void tickDiplomacyAndThreatDecay() {
        long now = System.currentTimeMillis();
        for (Map<UUID, Integer> m : threatScores.values()) {
            m.entrySet().removeIf(e -> { e.setValue(e.getValue() - 6); return e.getValue() <= 0; });
        }
        activeRaids.values().removeIf(r -> r.finished);

        if (now - lastAiDiplomacyMs < 150_000L) return;
        lastAiDiplomacyMs = now;

        List<Faction> all = new ArrayList<>(fm.all());
        if (all.size() < 2) return;

        for (Faction a : all) {
            for (String enemyName : new ArrayList<>(a.wars)) {
                Faction b = fm.get(enemyName);
                if (b == null) continue;
                String wk = warKey(a.name, b.name);
                long started = warStartedAt.getOrDefault(wk, now);
                int casualties = warCasualties.getOrDefault(wk, 0);
                if (a.bot && b.bot && ((now - started) > 540_000L || casualties >= 18)) {
                    fm.makePeace(a, b);
                    warStartedAt.remove(wk);
                    warCasualties.remove(wk);
                    Bukkit.broadcast(Component.text("🕊 AI TREATY: ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text(a.name + " and " + b.name + " signed a peace treaty.", NamedTextColor.GRAY)));
                }
            }
        }

        if (rng.nextInt(4) == 0) {
            Collections.shuffle(all, rng);
            for (int i = 0; i < all.size() - 1; i++) {
                Faction a = all.get(i), b = all.get(i + 1);
                if (a.bot && b.bot && !fm.isAtWar(a, b) && !fm.isAllied(a, b) && a.allies.size() < 2 && b.allies.size() < 2) {
                    fm.formAlliance(a, b);
                    Bukkit.broadcast(Component.text("🤝 AI ALLIANCE: ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text(a.name + " and " + b.name + " formed an alliance!", NamedTextColor.GRAY)));
                    break;
                }
            }
        }

        int activeWars = 0;
        for (Faction f : all) activeWars += f.wars.size();
        if (activeWars / 2 < 2 && rng.nextInt(3) == 0) {
            Collections.shuffle(all, rng);
            Faction atk = null, def = null;
            for (Faction f : all) if (f.bot && f.wars.isEmpty() && f.home() != null) { atk = f; break; }
            if (atk != null) {
                for (Faction f : all) if (f != atk && f.bot && f.wars.isEmpty() && f.home() != null && !fm.isAllied(atk, f)) { def = f; break; }
            }
            if (atk != null && def != null && fm.declareWar(atk, def) == null) {
                warStartedAt.put(warKey(atk.name, def.name), now);
                Bukkit.broadcast(Component.text("⚔ AI WAR DECLARED: ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text(atk.name + " declared war on " + def.name + "!", NamedTextColor.GOLD)));
                launchRaidOrSkirmish(atk, def, now);
            }
        }

        Set<String> seen = new HashSet<>();
        for (Faction a : all) {
            for (String en : new ArrayList<>(a.wars)) {
                String wk = warKey(a.name, en);
                if (!seen.add(wk)) continue;
                Faction b = fm.get(en);
                if (b != null && a.bot && b.bot && !activeRaids.containsKey(wk) && rng.nextBoolean()) {
                    launchRaidOrSkirmish(a, b, now);
                }
            }
        }
    }

    private void launchRaidOrSkirmish(Faction atk, Faction def, long now) {
        if (atk.home() == null || def.home() == null) return;
        String wk = warKey(atk.name, def.name);
        if (isAnyPlayerNear(def.home(), 170)) {
            int defR = BaseBuilder.radius(def.tier());
            double angle = rng.nextDouble() * Math.PI * 2;
            Location staging = findSafeStandLocation(def.home().clone().add(Math.cos(angle) * (defR + 14), 0, Math.sin(angle) * (defR + 14)));

            RaidState raid = new RaidState(atk.name, def.name, now);
            List<BotEntry> list = factionBots.computeIfAbsent(atk.name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
            int size = 3 + atk.tier().ordinal();
            for (int i = 0; i < size; i++) {
                Location spawn = findSafeStandLocation(staging.clone().add(rng.nextInt(5) - 2, 0, rng.nextInt(5) - 2));
                CombatStyle st = (i == 0) ? CombatStyle.AXE_BREAKER : (i == 1 ? CombatStyle.ARCHER : CombatStyle.SWORDSMAN);
                BotEntry r = spawnRoleNpc(atk, BotRole.RAIDER, GuardDuty.PATROL, st, spawn, i, false, true);
                if (r != null) {
                    r.raidTargetFaction = def.name;
                    if (i == 0 && r.entity() != null) r.entity().setGlowing(true);
                    raid.raiders.add(r);
                    list.add(r);
                }
            }
            activeRaids.put(wk, raid);
            triggerAlarm(def, staging, null);
            Bukkit.broadcast(Component.text("🏴 RAID PARTY: ", NamedTextColor.DARK_RED, TextDecoration.BOLD)
                    .append(Component.text(atk.name + " raiders are storming " + def.name + "!", NamedTextColor.GOLD)));
        } else if (atk.bot && def.bot) {
            warCasualties.merge(wk, 3 + rng.nextInt(4), Integer::sum);
            if (rng.nextBoolean()) fm.lootTreasury(atk, def, 0.04);
        }
    }

    private void tickActiveRaids(long now) {
        for (RaidState raid : new ArrayList<>(activeRaids.values())) {
            raid.raiders.removeIf(r -> r.entity() == null);
            Faction def = fm.get(raid.defender), atk = fm.get(raid.attacker);
            if (def == null || atk == null || def.home() == null || !fm.isAtWar(atk, def)
                    || raid.raiders.isEmpty() || (now - raid.startedAt) > 180_000L) {
                for (BotEntry r : raid.raiders) destroyEntry(r);
                raid.finished = true;
                continue;
            }
            for (BotEntry r : raid.raiders) {
                LivingEntity le = r.entity();
                if (le == null) continue;
                if (findBestCombatTarget(r, le, 24.0) == null) navigate(r, def.home(), 1.22f);
                if (!raid.plundered && le.getLocation().distanceSquared(def.home()) <= 64.0) {
                    raid.plundered = true;
                    double loot = fm.lootTreasury(atk, def, 0.10);
                    Bukkit.broadcast(Component.text("💰 RAID PLUNDER: ", NamedTextColor.GOLD, TextDecoration.BOLD)
                            .append(Component.text(atk.name + " breached " + def.name + "'s Keep and stole $" + (int) loot + "!", NamedTextColor.RED)));
                }
            }
        }
    }

    private void cleanupAllRaids() {
        for (RaidState r : activeRaids.values()) for (BotEntry e : r.raiders) destroyEntry(e);
        activeRaids.clear();
    }

    // --------------------------------------------------------- Spawning & Gear

    private BotEntry spawnRoleNpc(Faction f, BotRole role, GuardDuty duty, CombatStyle style,
                                  Location rawLoc, int index, boolean isBossAdd, boolean isRaider) {
        if (rawLoc == null || rawLoc.getWorld() == null) return null;
        Location loc = (role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR)
                ? rawLoc : findSafeStandLocation(rawLoc);

        String display = switch (role) {
            case GUARD -> isBossAdd ? "§c[" + f.name + "] §6Royal Guard"
                    : (isTowerDuty(duty) ? "§7[" + f.name + "] §bTower Archer" : "§7[" + f.name + "] §fGuard");
            case SCOUT -> "§7[" + f.name + "] §eScout";
            case RAIDER -> index == 0 ? "§4§l[" + f.name + "] §cRaid Captain" : "§c[" + f.name + "] §7Raider";
            case STEALTH -> "§3[" + f.name + "] §7Shadow Scout";
            case GATHERER -> "§7[" + f.name + "] §2Gatherer";
            case MINER -> "§7[" + f.name + "] §bOre Collector";
            case CIVILIAN -> "§7[" + f.name + "] §aCitizen";
            case TRADER -> "§6[Trader] §eMerchant";
            case WITCH -> "§5[Witch] §dEnchantress";
            case REALTOR -> "§a[Realtor] §fBroker";
        };
        String skin = switch (role) {
            case GUARD, SCOUT, RAIDER, STEALTH -> f.skin;
            case MINER -> "fWhip";
            case GATHERER -> "GoodTimesWithScar";
            case TRADER -> "Grian";
            case REALTOR -> "MumboJumbo";
            case CIVILIAN -> CIVILIAN_SKINS[Math.abs(index) % CIVILIAN_SKINS.length];
            case WITCH -> "Wemmbu";
        };

        NPC npc = null;
        LivingEntity mob = null;
        LivingEntity spawned = null;

        if (hasCitizens) {
            EntityType type = (role == BotRole.WITCH) ? EntityType.WITCH : EntityType.PLAYER;
            npc = registry.createNPC(type, display);
            if (type == EntityType.PLAYER) npc.getOrAddTrait(SkinTrait.class).setSkinName(skin);
            if (role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR) {
                npc.setProtected(true);
                LookClose lc = npc.getOrAddTrait(LookClose.class);
                lc.lookClose(true);
                lc.setRange(8);
            } else {
                npc.setProtected(false);
                npc.data().setPersistent("protected", false);
            }
            configureNavigatorParams(npc);
            npc.spawn(loc);
            if (npc.getEntity() instanceof LivingEntity le) spawned = le;
        } else {
            EntityType fb = switch (role) {
                case WITCH -> EntityType.WITCH;
                case TRADER, REALTOR, CIVILIAN -> EntityType.VILLAGER;
                default -> EntityType.ZOMBIFIED_PIGLIN;
            };
            Entity raw = loc.getWorld().spawnEntity(loc, fb);
            if (raw instanceof LivingEntity le) {
                mob = le;
                spawned = le;
                le.customName(Component.text(display));
                le.setCustomNameVisible(true);
                le.setRemoveWhenFarAway(false);
                if (role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR) {
                    le.setInvulnerable(true);
                    le.setAI(false);
                    le.setRotation(loc.getYaw(), 0f);
                }
            }
        }
        if (spawned == null) return null;

        BotEntry entry = new BotEntry(f, role, duty, style, npc, mob, loc.clone(), isBossAdd, isRaider);
        equipRole(entry, spawned, index);
        entityLookup.put(spawned.getUniqueId(), entry);
        return entry;
    }

    private void configureNavigatorParams(NPC npc) {
        if (npc == null) return;
        NavigatorParameters def = npc.getNavigator().getDefaultParameters();
        def.range(140.0f);
        def.distanceMargin(1.8);
        def.avoidWater(true);
        NavigatorParameters loc = npc.getNavigator().getLocalParameters();
        loc.range(140.0f);
        loc.distanceMargin(1.8);
        loc.avoidWater(true);
    }

    private void equipRole(BotEntry b, LivingEntity le, int index) {
        WealthTier tier = b.faction.tier();
        setMaxHp(le, b.isCombatant() ? 22.0 * tier.healthScale : (b.role == BotRole.MINER || b.role == BotRole.GATHERER ? 24.0 : 20.0));

        ItemStack main = null, bow = null, off = null, helm = null, chest = null, legs = null, boots = null;
        if (b.role == BotRole.STEALTH) {
            main = enchant(new ItemStack(Material.IRON_SWORD), Enchantment.SHARPNESS, 2);
        } else if (b.isCombatant()) {
            boolean useAxe = b.style == CombatStyle.AXE_BREAKER;
            boolean useShield = b.style == CombatStyle.SHIELD_TANK;
            b.gapplesLeft = tier.ordinal();
            b.pearlsLeft = (tier.ordinal() >= 2 && (b.role == BotRole.SCOUT || b.role == BotRole.RAIDER)) ? 2 : 0;
            b.hasTotem = (tier == WealthTier.EMPIRE && !useShield && index % 4 == 0);
            switch (tier) {
                case POOR -> {
                    main = new ItemStack(useAxe ? Material.IRON_AXE : Material.IRON_SWORD);
                    bow = new ItemStack(Material.BOW);
                    if (useShield) off = new ItemStack(Material.SHIELD);
                    chest = new ItemStack(Material.LEATHER_CHESTPLATE);
                    boots = new ItemStack(Material.IRON_BOOTS);
                }
                case SETTLER -> {
                    main = enchant(new ItemStack(useAxe ? Material.IRON_AXE : Material.IRON_SWORD), Enchantment.SHARPNESS, 1);
                    bow = enchant(new ItemStack(Material.BOW), Enchantment.POWER, 1);
                    if (useShield) off = new ItemStack(Material.SHIELD);
                    helm = new ItemStack(Material.IRON_HELMET);
                    chest = new ItemStack(Material.IRON_CHESTPLATE);
                    legs = new ItemStack(Material.IRON_LEGGINGS);
                    boots = new ItemStack(Material.IRON_BOOTS);
                }
                case RICH -> {
                    main = enchant(new ItemStack(useAxe ? Material.DIAMOND_AXE : Material.DIAMOND_SWORD), Enchantment.SHARPNESS, 2);
                    bow = enchant(new ItemStack(Material.BOW), Enchantment.POWER, 2);
                    if (useShield) off = new ItemStack(Material.SHIELD);
                    helm = new ItemStack(Material.DIAMOND_HELMET);
                    chest = enchant(new ItemStack(Material.DIAMOND_CHESTPLATE), Enchantment.PROTECTION, 1);
                    legs = new ItemStack(Material.DIAMOND_LEGGINGS);
                    boots = new ItemStack(Material.DIAMOND_BOOTS);
                }
                case EMPIRE -> {
                    main = enchant(new ItemStack(useAxe ? Material.NETHERITE_AXE : Material.NETHERITE_SWORD), Enchantment.SHARPNESS, 3);
                    bow = enchant(new ItemStack(Material.BOW), Enchantment.POWER, 3);
                    off = b.hasTotem ? new ItemStack(Material.TOTEM_OF_UNDYING) : (useShield ? new ItemStack(Material.SHIELD) : null);
                    helm = enchant(new ItemStack(Material.NETHERITE_HELMET), Enchantment.PROTECTION, 2);
                    chest = enchant(new ItemStack(Material.NETHERITE_CHESTPLATE), Enchantment.PROTECTION, 2);
                    legs = new ItemStack(Material.NETHERITE_LEGGINGS);
                    boots = new ItemStack(Material.NETHERITE_BOOTS);
                }
            }
        } else if (b.role == BotRole.MINER) {
            main = new ItemStack(tier.ordinal() >= 2 ? Material.DIAMOND_PICKAXE : Material.IRON_PICKAXE);
            helm = new ItemStack(Material.GOLDEN_HELMET);
            chest = new ItemStack(Material.LEATHER_CHESTPLATE);
        } else if (b.role == BotRole.GATHERER) {
            main = new ItemStack(tier.ordinal() >= 2 ? Material.DIAMOND_AXE : Material.IRON_AXE);
            chest = new ItemStack(Material.LEATHER_CHESTPLATE);
            boots = new ItemStack(Material.LEATHER_BOOTS);
        } else if (b.role == BotRole.TRADER) main = new ItemStack(Material.EMERALD);
        else if (b.role == BotRole.REALTOR) main = new ItemStack(Material.OAK_SIGN);

        b.meleeWeapon = main;
        b.rangedWeapon = bow;
        b.offhandGear = off;
        ItemStack initHand = (b.style == CombatStyle.ARCHER && bow != null) ? bow : main;
        b.holdingRanged = (initHand == bow && bow != null);

        if (b.citizensNpc != null) {
            Equipment eq = b.citizensNpc.getOrAddTrait(Equipment.class);
            if (initHand != null) eq.set(Equipment.EquipmentSlot.HAND, initHand);
            if (off != null) eq.set(Equipment.EquipmentSlot.OFF_HAND, off);
            if (helm != null) eq.set(Equipment.EquipmentSlot.HELMET, helm);
            if (chest != null) eq.set(Equipment.EquipmentSlot.CHESTPLATE, chest);
            if (legs != null) eq.set(Equipment.EquipmentSlot.LEGGINGS, legs);
            if (boots != null) eq.set(Equipment.EquipmentSlot.BOOTS, boots);
        } else if (le.getEquipment() != null) {
            EntityEquipment eq = le.getEquipment();
            eq.setItemInMainHand(initHand); eq.setItemInOffHand(off);
            eq.setHelmet(helm); eq.setChestplate(chest); eq.setLeggings(legs); eq.setBoots(boots);
        }
    }

    private void swapWeapon(BotEntry b, LivingEntity le, boolean useRanged) {
        b.holdingRanged = useRanged;
        ItemStack desired = useRanged && b.rangedWeapon != null ? b.rangedWeapon : b.meleeWeapon;
        if (desired != null) setEquipmentSlot(b, EquipmentSlot.HAND, desired);
    }

    private void setEquipmentSlot(BotEntry b, EquipmentSlot slot, ItemStack item) {
        if (b.citizensNpc != null) {
            Equipment eq = b.citizensNpc.getOrAddTrait(Equipment.class);
            Equipment.EquipmentSlot cs = switch (slot) {
                case OFF_HAND -> Equipment.EquipmentSlot.OFF_HAND;
                case HEAD -> Equipment.EquipmentSlot.HELMET;
                case CHEST -> Equipment.EquipmentSlot.CHESTPLATE;
                case LEGS -> Equipment.EquipmentSlot.LEGGINGS;
                case FEET -> Equipment.EquipmentSlot.BOOTS;
                default -> Equipment.EquipmentSlot.HAND;
            };
            eq.set(cs, item);
        } else if (b.entity() != null && b.entity().getEquipment() != null) {
            b.entity().getEquipment().setItem(slot, item);
        }
    }

    private void eatGoldenApple(BotEntry b, LivingEntity le, long now) {
        b.gapplesLeft--;
        b.lastEatMs = now;
        le.getWorld().playSound(le.getLocation(), Sound.ENTITY_GENERIC_EAT, 1.0f, 1.0f);
        le.getWorld().spawnParticle(Particle.HEART, le.getEyeLocation(), 4, 0.25, 0.2, 0.25, 0.05);
        le.setHealth(Math.min(getMaxHp(le), le.getHealth() + 6.0));
        le.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 100, 1, true, false));
        le.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 400, 0, true, false));
    }

    private void throwEnderPearlAt(BotEntry b, LivingEntity le, LivingEntity target, long now) {
        b.pearlsLeft--;
        b.lastPearlMs = now;
        Location eye = le.getEyeLocation();
        Vector dir = target.getLocation().add(0, 1.2, 0).toVector().subtract(eye.toVector());
        EnderPearl pearl = le.launchProjectile(EnderPearl.class, dir.normalize().multiply(1.45).add(new Vector(0, 0.22, 0)));
        trackedPearls.put(pearl.getUniqueId(), le.getUniqueId());
        le.getWorld().playSound(eye, Sound.ENTITY_ENDER_PEARL_THROW, 1.0f, 1.0f);
    }

    private void fireArrowAt(LivingEntity le, LivingEntity target, WealthTier tier) {
        Location eye = le.getEyeLocation();
        Vector toTarget = target.getEyeLocation().toVector().subtract(eye.toVector());
        toTarget.setY(toTarget.getY() + toTarget.length() * 0.09);
        Arrow arrow = le.launchProjectile(Arrow.class, toTarget.normalize().multiply(2.1 + tier.ordinal() * 0.15));
        arrow.setDamage(2.5 + tier.ordinal() * 1.1);
        arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        le.getWorld().playSound(eye, Sound.ENTITY_ARROW_SHOOT, 0.9f, 1.0f);
    }

    private void fireArrowSpread(LivingEntity le, LivingEntity target, int count, double spread) {
        Location eye = le.getEyeLocation();
        Vector base = target.getEyeLocation().toVector().subtract(eye.toVector()).normalize();
        for (int i = 0; i < count; i++) {
            double yaw = (i - (count - 1) / 2.0) * spread;
            double cos = Math.cos(yaw), sin = Math.sin(yaw);
            Vector dir = new Vector(base.getX() * cos - base.getZ() * sin, base.getY() + 0.08, base.getX() * sin + base.getZ() * cos).normalize().multiply(2.2);
            Arrow arrow = le.launchProjectile(Arrow.class, dir);
            arrow.setDamage(4.5);
            arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        }
        le.getWorld().playSound(eye, Sound.ENTITY_ARROW_SHOOT, 1.1f, 0.85f);
    }

    // --------------------------------------------------------- Bosses

    public LivingEntity spawnBoss(Faction f, Location rawLoc, Player challenger) {
        removeBoss(f);
        Location loc = findSafeStandLocation(rawLoc);
        String title = "§6§l[BOSS] §c" + f.leaderName;
        NPC npc = null;
        LivingEntity le = null;

        if (hasCitizens) {
            npc = registry.createNPC(EntityType.PLAYER, title);
            npc.getOrAddTrait(SkinTrait.class).setSkinName(f.skin);
            npc.setProtected(false);
            npc.data().setPersistent("protected", false);
            configureNavigatorParams(npc);
            npc.spawn(loc);
            if (npc.getEntity() instanceof LivingEntity spawned) le = spawned;
        } else {
            Entity raw = loc.getWorld().spawnEntity(loc, EntityType.ZOMBIFIED_PIGLIN);
            if (raw instanceof LivingEntity spawned) {
                le = spawned;
                le.customName(Component.text(title));
                le.setCustomNameVisible(true);
            }
        }
        if (le == null) return null;

        BotEntry bossEntry = new BotEntry(f, BotRole.GUARD, GuardDuty.ROYAL_ADD, CombatStyle.AXE_BREAKER, npc, npc == null ? le : null, loc, false, false);
        equipRole(bossEntry, le, 0);
        setMaxHp(le, 140.0 * f.tier().healthScale);
        bossEntry.gapplesLeft = 2 + f.tier().ordinal();
        bossEntry.pearlsLeft = 3 + f.tier().ordinal();
        bossEntry.hasTotem = (f.tier().ordinal() >= WealthTier.RICH.ordinal());
        if (bossEntry.hasTotem) {
            ItemStack totem = new ItemStack(Material.TOTEM_OF_UNDYING);
            bossEntry.offhandGear = totem;
            setEquipmentSlot(bossEntry, EquipmentSlot.OFF_HAND, totem);
        }
        AttributeInstance scale = le.getAttribute(Attribute.SCALE);
        if (scale != null) scale.setBaseValue(1.38);

        BossState state = new BossState(f, bossEntry);
        bossByFaction.put(f.name.toLowerCase(Locale.ROOT), state);
        bossByEntity.put(le.getUniqueId(), state);
        aggroFaction(f, challenger);
        setCombatChaseTarget(bossEntry, challenger, 1.25f);
        return le;
    }

    public void removeBoss(Faction f) {
        BossState bs = bossByFaction.remove(f.name.toLowerCase(Locale.ROOT));
        if (bs == null) return;
        if (bs.entry.entity() != null) bossByEntity.remove(bs.entry.entity().getUniqueId());
        for (BotEntry add : bs.adds) destroyEntry(add);
        bs.adds.clear();
        destroyEntry(bs.entry);
    }

    public void removeBossDeferred(Faction f) {
        BossState bs = bossByFaction.remove(f.name.toLowerCase(Locale.ROOT));
        if (bs == null) return;
        if (bs.entry.entity() != null) bossByEntity.remove(bs.entry.entity().getUniqueId());
        for (BotEntry add : bs.adds) destroyEntry(add);
        bs.adds.clear();
        Bukkit.getScheduler().runTaskLater(plugin, () -> destroyEntry(bs.entry), 20L);
    }

    // --------------------------------------------------------- Navigation & Target Helpers

    private void navigateViaRoad(BotEntry b, Faction f, Location dest, float speed) {
        Location home = f.home();
        LivingEntity le = b.entity();
        if (home != null && le != null && le.getLocation().distanceSquared(dest) > 1600.0) {
            Location mid = new Location(home.getWorld(), home.getBlockX() + 0.5, home.getBlockY() + 1, home.getBlockZ() + BaseBuilder.keepHalf(f.tier()) + 3.5);
            if (le.getLocation().distanceSquared(mid) > 144.0) { navigate(b, mid, speed); return; }
        }
        navigate(b, dest, speed);
    }

    private void navigate(BotEntry b, Location dest, float speed) {
        if (dest == null) return;
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().getLocalParameters().range(140.0f);
            b.citizensNpc.getNavigator().getLocalParameters().speedModifier(speed);
            b.citizensNpc.getNavigator().getLocalParameters().avoidWater(true);
            b.citizensNpc.getNavigator().setTarget(dest);
        } else if (b.fallbackMob instanceof Mob mob) mob.getPathfinder().moveTo(dest, speed);
    }

    private void setCombatChaseTarget(BotEntry b, LivingEntity target, float speed) {
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().getLocalParameters().range(140.0f);
            b.citizensNpc.getNavigator().getLocalParameters().speedModifier(speed);
            b.citizensNpc.getNavigator().getLocalParameters().avoidWater(true);
            b.citizensNpc.getNavigator().setTarget(target, true);
        } else if (b.fallbackMob instanceof Mob mob) mob.setTarget(target);
    }

    private void cancelNavigation(BotEntry b) {
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) b.citizensNpc.getNavigator().cancelNavigation();
        else if (b.fallbackMob instanceof Mob mob) { mob.getPathfinder().stopPathfinding(); mob.setTarget(null); }
    }

    private void checkStuckRecovery(BotEntry b, LivingEntity le, long now) {
        Location cur = le.getLocation();
        if (b.lastTrackedPos == null || !b.lastTrackedPos.getWorld().equals(cur.getWorld()) || cur.distanceSquared(b.lastTrackedPos) > 0.35) {
            b.lastTrackedPos = cur.clone(); b.lastMovedMs = now; b.stuckStrikes = 0; return;
        }
        if (b.citizensNpc != null && !b.citizensNpc.getNavigator().isNavigating()) { b.lastMovedMs = now; return; }
        if ((now - b.lastMovedMs) >= 6_000L) {
            b.lastMovedMs = now;
            if (++b.stuckStrikes < 3) le.setVelocity(new Vector((rng.nextDouble() - 0.5) * 0.4, 0.42, (rng.nextDouble() - 0.5) * 0.4));
            else {
                b.stuckStrikes = 0;
                cancelNavigation(b);
                le.teleport(findSafeStandLocation(b.anchor));
            }
        }
    }

    private LivingEntity findBestCombatTarget(BotEntry b, LivingEntity le, double range) {
        Location from = le.getLocation();
        Faction f = b.faction;
        String key = f.name.toLowerCase(Locale.ROOT);
        UUID aggroId = aggroUntil.getOrDefault(key, 0L) > System.currentTimeMillis() ? aggroTarget.get(key) : null;
        double best = range * range;
        LivingEntity bestEnt = null;

        for (Entity e : from.getWorld().getNearbyEntities(from, range, 16, range)) {
            if (!(e instanceof LivingEntity candidate) || candidate.isDead() || candidate.equals(le)) continue;

            if (e instanceof Player p && !p.hasMetadata("NPC") && !isBot(p) && !isBoss(p)) {
                if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                Faction pf = fm.getPlayerFaction(p.getUniqueId());
                if (pf == f || fm.isAllied(f, pf)) continue;
                if (kmm != null && kmm.isStealthActive(p) && from.distanceSquared(p.getLocation()) > 36.0) continue;
                boolean wanted = getThreat(f, p.getUniqueId()) >= 50;
                if (fm.isAtWar(f, pf) || p.getUniqueId().equals(aggroId) || wanted) {
                    double d = e.getLocation().distanceSquared(from);
                    if (d < best) { best = d; bestEnt = candidate; }
                }
            } else if (!entityLookup.containsKey(e.getUniqueId()) && !bossByEntity.containsKey(e.getUniqueId()) && !e.hasMetadata("NPC")) {
                if (e instanceof Monster || e instanceof Phantom) {
                    if (e instanceof Creeper && b.style != CombatStyle.ARCHER && from.distanceSquared(e.getLocation()) <= 36.0) continue;
                    double d = e.getLocation().distanceSquared(from) + 12.0;
                    if (d < best) { best = d; bestEnt = candidate; }
                }
            } else {
                Faction bf = getBotFaction(e);
                if (bf != null && bf != f && !fm.isAllied(f, bf) && fm.isAtWar(f, bf)) {
                    double d = e.getLocation().distanceSquared(from);
                    if (d < best) { best = d; bestEnt = candidate; }
                }
            }
        }
        return bestEnt;
    }

    private Player findBossTarget(Faction f, Location from, double range) {
        UUID challengerId = aggroTarget.get(f.name.toLowerCase(Locale.ROOT));
        Player challenger = challengerId == null ? null : Bukkit.getPlayer(challengerId);
        if (challenger != null && challenger.isOnline() && !challenger.isDead()
                && challenger.getWorld().equals(from.getWorld())
                && challenger.getGameMode() != GameMode.CREATIVE && challenger.getGameMode() != GameMode.SPECTATOR
                && challenger.getLocation().distanceSquared(from) <= range * range) {
            return challenger;
        }
        double best = range * range;
        Player bestP = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasMetadata("NPC") || isBot(p) || isBoss(p)) continue;
            if (!p.getWorld().equals(from.getWorld()) || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
            Faction pf = fm.getPlayerFaction(p.getUniqueId());
            if (pf == f || fm.isAtWar(f, pf)) {
                double d = p.getLocation().distanceSquared(from);
                if (d < best) { best = d; bestP = p; }
            }
        }
        return bestP;
    }

    private Player findNearestAnyPlayer(Location from, double range) {
        double best = range * range; Player bestP = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasMetadata("NPC") || isBot(p)) continue;
            if (p.getWorld().equals(from.getWorld())) {
                double d = p.getLocation().distanceSquared(from);
                if (d < best) { best = d; bestP = p; }
            }
        }
        return bestP;
    }

    private Player findNearestFriendlyPlayer(Faction f, Location from, double range) {
        double best = range * range; Player bestP = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasMetadata("NPC") || isBot(p)) continue;
            if (p.getWorld().equals(from.getWorld()) && (fm.getPlayerFaction(p.getUniqueId()) == f || fm.isAllied(f, fm.getPlayerFaction(p.getUniqueId())))) {
                double d = p.getLocation().distanceSquared(from);
                if (d < best) { best = d; bestP = p; }
            }
        }
        return bestP;
    }

    private void faceEntity(BotEntry b, LivingEntity le, Entity target) {
        if (b.citizensNpc != null && target instanceof LivingEntity tle) b.citizensNpc.faceLocation(tle.getEyeLocation());
        else {
            double dx = target.getLocation().getX() - le.getLocation().getX();
            double dz = target.getLocation().getZ() - le.getLocation().getZ();
            le.setRotation((float) Math.toDegrees(Math.atan2(-dx, dz)), 0f);
        }
    }

    private void setMaxHp(LivingEntity le, double hp) {
        AttributeInstance max = le.getAttribute(Attribute.MAX_HEALTH);
        if (max != null) max.setBaseValue(hp);
        le.setHealth(hp);
    }

    private double getMaxHp(LivingEntity le) {
        AttributeInstance max = le.getAttribute(Attribute.MAX_HEALTH);
        return max != null ? max.getValue() : 20.0;
    }

    private ItemStack enchant(ItemStack item, Enchantment e, int lvl) { item.addUnsafeEnchantment(e, lvl); return item; }

    private void despawnFaction(String key) {
        List<BotEntry> bots = factionBots.remove(key);
        if (bots != null) for (BotEntry b : bots) destroyEntry(b);
    }

    private void destroyEntry(BotEntry b) {
        LivingEntity le = b.entity();
        if (le != null) entityLookup.remove(le.getUniqueId());
        if (b.citizensNpc != null) b.citizensNpc.destroy();
        if (b.fallbackMob != null && b.fallbackMob.isValid()) b.fallbackMob.remove();
    }

    private boolean isAnyPlayerNear(Location home, double dist) {
        double d2 = dist * dist;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasMetadata("NPC") || isBot(p)) continue;
            if (p.getWorld().equals(home.getWorld()) && p.getLocation().distanceSquared(home) <= d2) return true;
        }
        return false;
    }

    private boolean isNight(World w) { long t = w.getTime() % 24000L; return t >= 12500L && t <= 23500L; }
    private String warKey(String a, String b) { return a.compareToIgnoreCase(b) <= 0 ? (a + ":" + b) : (b + ":" + a); }
    private void broadcastNearby(Location c, double r, Component msg) {
        for (Player p : Bukkit.getOnlinePlayers()) if (p.getWorld().equals(c.getWorld()) && p.getLocation().distanceSquared(c) <= r * r) p.sendMessage(msg);
    }

    // --------------------------------------------------------- Events

    @EventHandler
    public void onShopInteract(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        BotEntry entry = entityLookup.get(e.getRightClicked().getUniqueId());
        if (entry == null || !entry.isShopNpc() || npcUI == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        switch (entry.role) {
            case WITCH -> npcUI.openWitchMenu(p, entry.faction);
            case TRADER -> npcUI.openTraderMenu(p, entry.faction);
            case REALTOR -> npcUI.openRealtorMenu(p, entry.faction);
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityTarget(EntityTargetLivingEntityEvent e) {
        if (e.getTarget() == null) return;
        BotEntry atkBot = entityLookup.get(e.getEntity().getUniqueId());
        if (atkBot == null) return;
        Faction vicFac = getAnyFaction(e.getTarget());
        if (vicFac != null && (atkBot.faction == vicFac || fm.isAllied(atkBot.faction, vicFac))) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAnyDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof LivingEntity le)) return;
        BotEntry b = entityLookup.get(le.getUniqueId());
        BossState bs = bossByEntity.get(le.getUniqueId());
        BotEntry targetEntry = b != null ? b : (bs != null ? bs.entry : null);
        if (targetEntry == null) return;
        if (targetEntry.isShopNpc()) { e.setCancelled(true); return; }

        DamageCause c = e.getCause();
        if (c == DamageCause.DROWNING || c == DamageCause.SUFFOCATION || c == DamageCause.WITHER
                || c == DamageCause.FALL || c == DamageCause.CONTACT || c == DamageCause.CRAMMING
                || c == DamageCause.HOT_FLOOR || c == DamageCause.FREEZE) {
            e.setCancelled(true);
            if (c == DamageCause.WITHER) le.removePotionEffect(PotionEffectType.WITHER);
            if (c == DamageCause.SUFFOCATION) {
                cancelNavigation(targetEntry);
                le.teleport(findSafeStandLocation(le.getLocation()));
            }
            if (c == DamageCause.DROWNING) rescueFromWater(targetEntry, le);
            return;
        }

        if (targetEntry.shieldingUntilMs > System.currentTimeMillis()) {
            e.setDamage(e.getDamage() * 0.45);
            le.getWorld().playSound(le.getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.9f, 1.0f);
        }
        if (targetEntry.hasTotem && e.getFinalDamage() >= le.getHealth()) {
            e.setCancelled(true);
            targetEntry.hasTotem = false;
            targetEntry.offhandGear = null;
            setEquipmentSlot(targetEntry, EquipmentSlot.OFF_HAND, null);
            double maxHp = getMaxHp(le);
            le.setHealth(Math.min(maxHp, Math.max(8.0, maxHp * 0.35)));
            le.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 160, 1, true, false));
            le.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 240, 1, true, false));
            le.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 240, 0, true, false));
            le.playEffect(EntityEffect.PROTECTED_FROM_DEATH);
            le.getWorld().playSound(le.getLocation(), Sound.ITEM_TOTEM_USE, 1.2f, 1.0f);
            le.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, le.getEyeLocation(), 40, 0.5, 0.6, 0.5, 0.25);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent e) {
        // 1. Stop ALL Bot-vs-Same-Faction & Bot-vs-Ally crossfire!
        Entity damagerEnt = e.getDamager();
        if (damagerEnt instanceof Projectile proj && proj.getShooter() instanceof Entity shooter) {
            damagerEnt = shooter;
        }
        BotEntry atkBot = entityLookup.get(damagerEnt.getUniqueId());
        BossState atkBoss = bossByEntity.get(damagerEnt.getUniqueId());
        if (atkBot != null || atkBoss != null) {
            Faction atkFac = atkBot != null ? atkBot.faction : atkBoss.faction;
            Faction vicFac = getAnyFaction(e.getEntity());
            boolean bossVsHuman = (atkBoss != null && e.getEntity() instanceof Player vp && !vp.hasMetadata("NPC") && !isBot(vp));
            if (!bossVsHuman && vicFac != null && (atkFac == vicFac || fm.isAllied(atkFac, vicFac))) {
                e.setCancelled(true);
                if (e.getDamager() instanceof Projectile p) p.remove();
                if (atkBot != null) cancelNavigation(atkBot);
                return;
            }
        }

        // 2. Axe Shield Break against blocking Players
        if (damagerEnt instanceof LivingEntity atk && e.getEntity() instanceof Player victimPlayer && !victimPlayer.hasMetadata("NPC")) {
            BotEntry ab = atkBot != null ? atkBot : (atkBoss != null ? atkBoss.entry : null);
            if (ab != null && ab.meleeWeapon != null && ab.meleeWeapon.getType().name().endsWith("_AXE") && victimPlayer.isBlocking()) {
                victimPlayer.clearActiveItem();
                victimPlayer.setCooldown(Material.SHIELD, 100);
                victimPlayer.getWorld().playSound(victimPlayer.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.0f, 0.55f);
            }
        }

        // 3. Monster attacks non-combatant Citizen/Worker -> flee to Keep & rally Guards!
        BotEntry victimBot = entityLookup.get(e.getEntity().getUniqueId());
        if (victimBot != null && !victimBot.isCombatant() && !victimBot.isShopNpc() && damagerEnt instanceof LivingEntity monster
                && !(monster instanceof Player) && !entityLookup.containsKey(monster.getUniqueId())) {
            if (victimBot.faction.home() != null) navigate(victimBot, victimBot.faction.home(), 1.32f);
            for (BotEntry guard : factionBots.getOrDefault(victimBot.faction.name.toLowerCase(Locale.ROOT), Collections.emptyList())) {
                if (guard.isCombatant() && guard.entity() != null && guard.entity().getLocation().distanceSquared(monster.getLocation()) <= 625.0) {
                    setCombatChaseTarget(guard, monster, 1.2f);
                }
            }
            return;
        }

        // 4. Human Player hits Bot/Boss -> Friendly-Fire Heal-Only vs Threat/Alarm
        if (!(damagerEnt instanceof Player attacker) || attacker.hasMetadata("NPC") || isBot(attacker)) return;

        BossState victimBoss = bossByEntity.get(e.getEntity().getUniqueId());
        Faction fac = victimBot != null ? victimBot.faction : (victimBoss != null ? victimBoss.faction : null);
        if (fac == null) return;
        if (victimBot != null && victimBot.isShopNpc()) { e.setCancelled(true); return; }

        Faction atkFac = fm.getPlayerFaction(attacker.getUniqueId());
        if (atkFac == fac || fm.isAllied(atkFac, fac)) {
            if (victimBoss == null && victimBot != null && e.getEntity() instanceof LivingEntity le) {
                cancelNavigation(victimBot);
                long now = System.currentTimeMillis();
                if (victimBot.gapplesLeft > 0 && (now - victimBot.lastEatMs) >= 3_000L) eatGoldenApple(victimBot, le, now);
                else {
                    le.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 80, 1, true, false));
                    le.getWorld().spawnParticle(Particle.HEART, le.getEyeLocation(), 4, 0.3, 0.3, 0.3, 0.02);
                }
            }
            return;
        }

        addThreat(fac, attacker, 15);
        if (victimBot != null && victimBot.role == BotRole.CIVILIAN) triggerAlarm(fac, e.getEntity().getLocation(), attacker);
    }

    @EventHandler
    public void onProjectileHit(ProjectileHitEvent e) {
        UUID shooterId = trackedPearls.remove(e.getEntity().getUniqueId());
        if (shooterId == null) return;
        BotEntry b = entityLookup.get(shooterId);
        if (b == null) { BossState bs = bossByEntity.get(shooterId); if (bs != null) b = bs.entry; }
        if (b == null || b.entity() == null) return;
        Location land = findSafeStandLocation(e.getEntity().getLocation());
        b.entity().teleport(land);
        land.getWorld().spawnParticle(Particle.PORTAL, land.clone().add(0, 1, 0), 25, 0.4, 0.6, 0.4, 0.2);
    }

    @EventHandler
    public void onChestOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || e.getInventory().getLocation() == null) return;
        if (kmm != null && kmm.isStealthActive(p)) return;
        Faction f = fm.getFactionAt(e.getInventory().getLocation());
        if (f == null || f.home() == null) return;
        int r = BaseBuilder.radius(f.tier()) + 4;
        if (e.getInventory().getLocation().distanceSquared(f.home()) <= (double) r * r) {
            Faction pf = fm.getPlayerFaction(p.getUniqueId());
            if (pf != f && !fm.isAllied(pf, f)) {
                addThreat(f, p, 30);
                triggerAlarm(f, e.getInventory().getLocation(), p);
            }
        }
    }

    /**
     * Suppresses Citizens NPC chat death spam AND stops DeadChest from spawning chests for NPCs.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onNpcPlayerDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (isBot(p) || isBoss(p) || p.hasMetadata("NPC")) {
            e.deathMessage(null);
            e.setKeepInventory(true);
            e.setKeepLevel(true);
            e.getDrops().clear();
            e.setDroppedExp(0);
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        UUID id = e.getEntity().getUniqueId();
        BotEntry b = entityLookup.remove(id);
        if (b != null) {
            e.getDrops().clear();
            e.setDroppedExp(0);
            Player killer = e.getEntity().getKiller();
            if (killer != null && !killer.hasMetadata("NPC") && !isBot(killer)) {
                Faction kf = fm.getPlayerFaction(killer.getUniqueId());
                if (kf != b.faction && !fm.isAllied(kf, b.faction)) {
                    addThreat(b.faction, killer, 40);
                    if (kmm != null) kmm.recordQuestProgress(killer, QuestType.SLAY_ENEMIES, 1);
                }
                if (kf != null && fm.isAtWar(kf, b.faction)) {
                    warCasualties.merge(warKey(kf.name, b.faction.name), 1, Integer::sum);
                }
            }
            if (b.isRaider && b.raidTargetFaction != null) {
                warCasualties.merge(warKey(b.faction.name, b.raidTargetFaction), 1, Integer::sum);
            }
            if (b.citizensNpc != null) Bukkit.getScheduler().runTaskLater(plugin, () -> b.citizensNpc.destroy(), 20L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        greetingCooldown.remove(id);
        missionCooldown.remove(id);
    }
}
