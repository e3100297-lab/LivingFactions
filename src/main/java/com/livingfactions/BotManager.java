package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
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
import org.bukkit.*;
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
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Vector;

import java.util.*;

public class BotManager implements Listener {

    // =========================================================================
    // ENUMS & AI STATE MODELS
    // =========================================================================

    public enum BotRole { GUARD, SCOUT, GATHERER, MINER, CIVILIAN, TRADER, WITCH, REALTOR, RAIDER }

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

        // Equipment & PvP kit state
        ItemStack meleeWeapon;
        ItemStack rangedWeapon;
        ItemStack offhandGear;
        boolean holdingRanged = false;
        int gapplesLeft = 0;
        int pearlsLeft = 0;
        boolean hasTotem = false;

        // Combat cooldowns
        long lastShotMs = 0L;
        long lastEatMs = 0L;
        long lastPearlMs = 0L;
        long lastJumpCritMs = 0L;
        long lastShieldMs = 0L;
        long shieldingUntilMs = 0L;
        long lastStrafeFlipMs = 0L;
        int strafeSign = 1;

        // Collector & Smelting state
        int collectorPhase = 0; // 0 = go to site, 1 = go to furnace (if miner), 2 = return to keep chest
        long nextWorkMs = 0L;
        long phaseStartedMs = System.currentTimeMillis();
        final List<ItemStack> carried = new ArrayList<>();

        // Stuck detection & ambient life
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

        boolean isShopNpc() {
            return role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR;
        }

        boolean isCombatant() {
            return role == BotRole.GUARD || role == BotRole.SCOUT || role == BotRole.RAIDER;
        }
    }

    private static class BossState {
        final Faction faction;
        final BotEntry entry;
        final List<BotEntry> adds = new ArrayList<>();
        int phase = 1;
        long lastLeapMs = 0L;
        long leapLandCheckAtMs = 0L;
        boolean leapPendingSlam = false;
        long lastBarrageMs = 0L;
        boolean phase2Triggered = false;
        boolean phase3Triggered = false;

        BossState(Faction faction, BotEntry entry) {
            this.faction = faction;
            this.entry = entry;
        }
    }

    private static class RaidState {
        final String attacker;
        final String defender;
        final long startedAt;
        final List<BotEntry> raiders = new ArrayList<>();
        boolean plundered = false;
        boolean finished = false;

        RaidState(String attacker, String defender, long startedAt) {
            this.attacker = attacker;
            this.defender = defender;
            this.startedAt = startedAt;
        }
    }

    private static final String[] CIVILIAN_SKINS = {
            "Grian", "MumboJumbo", "GoodTimesWithScar", "GeminiTay", "fWhip", "Steve", "Alex"
    };
    private static final String[] GREETINGS = {
            "May our banners fly forever!",
            "The Keep vaults are filling nicely today.",
            "Stay sharp—scouts spotted movement near the border.",
            "Visit the Market Bazaar if you need gapples or pearls!",
            "The Arcane Witch can reroll enchantments on your blade!"
    };

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private KingdomNpcUI npcUI;
    private final boolean hasCitizens;
    private NPCRegistry registry;

    // Entity & Kingdom tracking
    private final Map<String, List<BotEntry>> factionBots = new HashMap<>();
    private final Map<UUID, BotEntry> entityLookup = new HashMap<>();
    private final Map<String, BossState> bossByFaction = new HashMap<>();
    private final Map<UUID, BossState> bossByEntity = new HashMap<>();
    private final Map<UUID, UUID> trackedPearls = new HashMap<>();

    // Alarms, Threat Memory, Orders, Diplomacy & Raids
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

    private final Random rng = new Random();
    private BukkitTask combatTask;
    private BukkitTask townTask;
    private BukkitTask diplomacyTask;
    private long lastAiDiplomacyMs = System.currentTimeMillis();

    public BotManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
        this.hasCitizens = Bukkit.getPluginManager().isPluginEnabled("Citizens");
        if (hasCitizens) {
            registry = CitizensAPI.createAnonymousNPCRegistry(new MemoryNPCDataStore());
            plugin.getLogger().info("Citizens 2 hooked! Unstable-SMP PvP AI, Collectors, Bosses & Raids active.");
        } else {
            plugin.getLogger().warning("Citizens not found - running full AI on vanilla entity fallback.");
        }
    }

    public void setNpcUI(KingdomNpcUI npcUI) {
        this.npcUI = npcUI;
    }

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

    // =========================================================================
    // PUBLIC API (Used by Plugin, WarAndAudioManager & Dialog UI)
    // =========================================================================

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

    public void setSquadOrder(Faction f, SquadOrder order, Player commander) {
        if (f == null) return;
        String key = f.name.toLowerCase(Locale.ROOT);
        squadOrders.put(key, order);
        if (commander != null) squadCommanders.put(key, commander.getUniqueId());
        for (BotEntry b : factionBots.getOrDefault(key, Collections.emptyList())) {
            if (b.isCombatant() && !b.isRaider) {
                cancelNavigation(b);
            }
        }
    }

    public SquadOrder getSquadOrder(Faction f) {
        if (f == null) return SquadOrder.PATROL;
        return squadOrders.getOrDefault(f.name.toLowerCase(Locale.ROOT), SquadOrder.PATROL);
    }

    public int getThreat(Faction f, UUID playerId) {
        Map<UUID, Integer> m = threatScores.get(f.name.toLowerCase(Locale.ROOT));
        return m == null ? 0 : m.getOrDefault(playerId, 0);
    }

    public void addThreat(Faction f, Player p, int amount) {
        if (f == null || p == null || fm.getPlayerFaction(p.getUniqueId()) == f) return;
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
        boolean freshAlarm = alarmUntil.getOrDefault(key, 0L) < now;
        alarmUntil.put(key, now + 35_000L);
        alarmSpot.put(key, spot.clone());
        if (intruder != null) aggroFaction(f, intruder);
        if (freshAlarm) {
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

    // =========================================================================
    // FAST COMBAT & BOSS TICK (10 ticks / 0.5s)
    // =========================================================================

    private void tickCombatAndBosses() {
        long now = System.currentTimeMillis();

        // 1. Kingdom Combatants (Guards, Scouts, Raiders)
        for (List<BotEntry> list : factionBots.values()) {
            for (BotEntry b : list) {
                LivingEntity le = b.entity();
                if (le == null || !b.isCombatant()) continue;

                // Release shield after short block window
                if (b.shieldingUntilMs > 0 && now >= b.shieldingUntilMs) {
                    b.shieldingUntilMs = 0L;
                    le.clearActiveItem();
                }

                double scanRange = b.isRaider ? 36.0 : (b.role == BotRole.SCOUT ? 30.0 : 24.0);
                LivingEntity enemy = findBestCombatTarget(b, le, scanRange);
                if (enemy != null) {
                    runPvpCombatAi(b, le, enemy, now);
                } else if (b.holdingRanged) {
                    swapWeapon(b, le, false);
                }
            }
        }

        // 2. Boss Leader Multi-Phase AI
        for (BossState bs : new ArrayList<>(bossByFaction.values())) {
            tickBossAi(bs, now);
        }

        // 3. Active Physical AI-vs-AI Raids
        tickActiveRaids(now);
    }

    private void runPvpCombatAi(BotEntry b, LivingEntity le, LivingEntity target, long now) {
        double distSq = le.getLocation().distanceSquared(target.getLocation());
        double dist = Math.sqrt(distSq);

        faceEntity(b, le, target);

        // 1. Low-HP Golden Apple Heal (SETTLER+ combat bots)
        double maxHp = getMaxHp(le);
        if (b.gapplesLeft > 0 && le.getHealth() < maxHp * 0.42 && (now - b.lastEatMs) >= 14_000L) {
            eatGoldenApple(b, le, now);
            return;
        }

        // 2. Ender Pearl Gap Closer (RICH/EMPIRE Scouts, Raiders & Bosses)
        if (b.pearlsLeft > 0 && dist >= 16.0 && dist <= 38.0 && (now - b.lastPearlMs) >= 18_000L
                && le.hasLineOfSight(target)) {
            throwEnderPearlAt(b, le, target, now);
        }

        // 3. Shield Defense when approached or ranged target aims at us
        if (b.style == CombatStyle.SHIELD_TANK && dist <= 12.0 && b.offhandGear != null
                && b.offhandGear.getType() == Material.SHIELD && (now - b.lastShieldMs) >= 4_500L) {
            b.lastShieldMs = now;
            b.shieldingUntilMs = now + 1_300L;
            le.startUsingItem(EquipmentSlot.OFF_HAND);
        }

        // 4. Ranged Bow Mode vs Melee Mode
        boolean canShoot = b.rangedWeapon != null && dist >= 9.0 && dist <= 28.0 && le.hasLineOfSight(target);
        if (canShoot) {
            if (!b.holdingRanged) swapWeapon(b, le, true);
            long shootDelay = (b.style == CombatStyle.ARCHER) ? 1_300L : 2_100L;
            if ((now - b.lastShotMs) >= shootDelay) {
                fireArrowAt(le, target, b.faction.tier());
                b.lastShotMs = now;
            }
            // Tower Archers stay perched; mobile units keep closing or strafing
            if (!isTowerDuty(b.duty)) {
                setCombatChaseTarget(b, target, 1.12f);
            }
            return;
        }

        // Switch back to Melee weapon when closing in
        if (b.holdingRanged) swapWeapon(b, le, false);

        // Keep Tower Archers from jumping off high towers unless target climbs up
        if (isTowerDuty(b.duty) && dist > 6.5) return;

        float speed = switch (b.faction.tier()) {
            case POOR -> 1.05f;
            case SETTLER -> 1.12f;
            case RICH -> 1.20f;
            case EMPIRE -> 1.28f;
        };
        setCombatChaseTarget(b, target, speed);

        // 5. Circle-Strafe & Sprint-Crit Kinematics in Close Quarters
        if (dist <= 4.6) {
            if ((now - b.lastStrafeFlipMs) >= 2_200L) {
                b.lastStrafeFlipMs = now;
                b.strafeSign = -b.strafeSign;
            }
            if ((now - b.lastJumpCritMs) >= 2_400L && le.isOnGround()) {
                b.lastJumpCritMs = now;
                Vector dir = target.getLocation().toVector().subtract(le.getLocation().toVector()).setY(0);
                if (dir.lengthSquared() > 0.01) {
                    dir.normalize();
                    Vector side = new Vector(-dir.getZ(), 0, dir.getX()).multiply(0.24 * b.strafeSign);
                    Vector push = dir.multiply(0.18).add(side).setY(0.36);
                    le.setVelocity(le.getVelocity().add(push));
                    le.getWorld().spawnParticle(Particle.CRIT, target.getEyeLocation(), 6, 0.25, 0.25, 0.25, 0.1);
                }
            }
        }
    }

    private void tickBossAi(BossState bs, long now) {
        LivingEntity le = bs.entry.entity();
        if (le == null) return;

        // Clean up dead boss adds
        bs.adds.removeIf(add -> add.entity() == null);

        double hpRatio = le.getHealth() / Math.max(1.0, getMaxHp(le));

        // Phase 2 Transition (< 65% HP): Enrage Horn + 2 Royal Guard Adds
        if (!bs.phase2Triggered && hpRatio <= 0.65) {
            bs.phase2Triggered = true;
            bs.phase = 2;
            le.getWorld().playSound(le.getLocation(), Sound.ITEM_GOAT_HORN_SOUND_0, 1.6f, 0.85f);
            le.getWorld().spawnParticle(Particle.FLAME, le.getLocation().add(0, 1, 0), 35, 1.0, 1.0, 1.0, 0.08);
            broadcastNearby(le.getLocation(), 40,
                    Component.text("🔥 " + bs.faction.leaderName + " roared in rage and summoned Royal Guards!", NamedTextColor.GOLD, TextDecoration.BOLD));
            spawnRoyalAdds(bs, le.getLocation(), 2);
        }

        // Phase 3 Transition (< 30% HP): Overdrive Glow + Gapple Surge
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

        // Phase 3 visual aura
        if (bs.phase == 3) {
            le.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, le.getLocation().add(0, 1, 0), 6, 0.4, 0.5, 0.4, 0.02);
        }

        // Seismic Leap Slam impact check
        if (bs.leapPendingSlam && now >= bs.leapLandCheckAtMs && (le.isOnGround() || now >= bs.leapLandCheckAtMs + 800L)) {
            bs.leapPendingSlam = false;
            performSeismicSlamImpact(bs, le);
        }

        Player target = findNearestHostilePlayer(bs.faction, le.getLocation(), 42);
        if (target == null) return;

        double dist = le.getLocation().distance(target.getLocation());

        // Phase 2+ Seismic Leap Slam
        if (bs.phase >= 2 && !bs.leapPendingSlam && dist >= 6.0 && dist <= 18.0 && (now - bs.lastLeapMs) >= 11_000L) {
            bs.lastLeapMs = now;
            bs.leapPendingSlam = true;
            bs.leapLandCheckAtMs = now + 550L;
            Vector dash = target.getLocation().toVector().subtract(le.getLocation().toVector()).setY(0).normalize().multiply(0.95).setY(0.62);
            le.setVelocity(dash);
            le.getWorld().playSound(le.getLocation(), Sound.ENTITY_ENDER_PEARL_THROW, 1.0f, 0.6f);
            return;
        }

        // Phase 3 Multi-Arrow Spread Barrage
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
            if (e instanceof Player p && p.getGameMode() != GameMode.CREATIVE && p.getGameMode() != GameMode.SPECTATOR) {
                if (fm.getPlayerFaction(p.getUniqueId()) == bs.faction && !p.getUniqueId().equals(aggroTarget.get(bs.faction.name.toLowerCase(Locale.ROOT)))) {
                    continue;
                }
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
            Location loc = origin.clone().add((i == 0 ? -3 : 3), 0, 2);
            loc.setY(loc.getWorld().getHighestBlockYAt(loc) + 1);
            BotEntry add = spawnRoleNpc(bs.faction, BotRole.GUARD, GuardDuty.ROYAL_ADD,
                    i == 0 ? CombatStyle.AXE_BREAKER : CombatStyle.SWORDSMAN, loc, i, true, false);
            if (add != null) {
                bs.adds.add(add);
                list.add(add);
            }
        }
    }

    // =========================================================================
    // KINGDOM & TOWN LIFE TICK (25 ticks / 1.25s)
    // =========================================================================

    private void tickKingdomsAndTowns() {
        long now = System.currentTimeMillis();
        for (Faction f : fm.all()) {
            Location home = f.home();
            if (home == null || home.getWorld() == null) continue;
            String key = f.name.toLowerCase(Locale.ROOT);

            boolean playerNear = isAnyPlayerNear(home, 165);
            List<BotEntry> bots = factionBots.computeIfAbsent(key, k -> new ArrayList<>());

            if (!playerNear) {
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
                if (b.isRaider) continue;
                tickKingdomNpc(b, f, home, now, night, alarmActive, order, followIndex);
                if (order == SquadOrder.FOLLOW && b.isCombatant()) followIndex++;
            }
        }
    }

    private void ensurePopulation(Faction f, List<BotEntry> bots, Location home) {
        WealthTier tier = f.tier();
        // {guards, scouts, gatherers, miners, civilians}
        int[] counts = switch (tier) {
            case POOR -> new int[]{6, 3, 2, 2, 4};       // 17 + shops
            case SETTLER -> new int[]{10, 5, 3, 3, 6};   // 27 + shops
            case RICH -> new int[]{14, 7, 4, 4, 9};      // 38 + shops
            case EMPIRE -> new int[]{18, 10, 5, 5, 13};  // 51 + shops
        };

        ensureRole(f, bots, BotRole.GUARD, counts[0], home);
        ensureRole(f, bots, BotRole.SCOUT, counts[1], home);
        ensureRole(f, bots, BotRole.GATHERER, counts[2], home);
        ensureRole(f, bots, BotRole.MINER, counts[3], home);
        ensureRole(f, bots, BotRole.CIVILIAN, counts[4], home);

        // Shops (Traders, Witch, Realtor)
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
        long cur = bots.stream().filter(b -> b.role == role && !b.isBossAdd && !b.isRaider).count();
        for (int i = (int) cur; i < needed; i++) {
            GuardDuty duty = assignGuardDuty(role, i);
            CombatStyle style = assignCombatStyle(role, duty, i);
            Location loc = pickInitialSpawn(f, role, duty, home);
            BotEntry spawned = spawnRoleNpc(f, role, duty, style, loc, i, false, false);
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
        return duty == GuardDuty.TOWER_NW || duty == GuardDuty.TOWER_NE
                || duty == GuardDuty.TOWER_SW || duty == GuardDuty.TOWER_SE;
    }

    private Location pickInitialSpawn(Faction f, BotRole role, GuardDuty duty, Location home) {
        int r = BaseBuilder.radius(f.tier());
        int wallH = switch (f.tier()) { case POOR -> 4; case SETTLER -> 6; case RICH -> 8; case EMPIRE -> 11; };
        int towerTopY = home.getBlockY() + wallH + (f.tier() == WealthTier.POOR ? 3 : 6);

        if (role == BotRole.GUARD) {
            return switch (duty) {
                case GATE_N -> home.clone().add(0, 1, -(r - 2));
                case GATE_S -> home.clone().add(0, 1, +(r - 2));
                case GATE_W -> home.clone().add(-(r - 2), 1, 0);
                case GATE_E -> home.clone().add(+(r - 2), 1, 0);
                case TOWER_NW -> new Location(home.getWorld(), home.getX() - r + 1.5, towerTopY, home.getZ() - r + 1.5);
                case TOWER_NE -> new Location(home.getWorld(), home.getX() + r - 1.5, towerTopY, home.getZ() - r + 1.5);
                case TOWER_SW -> new Location(home.getWorld(), home.getX() - r + 1.5, towerTopY, home.getZ() + r - 1.5);
                case TOWER_SE -> new Location(home.getWorld(), home.getX() + r - 1.5, towerTopY, home.getZ() + r - 1.5);
                default -> home.clone().add(rng.nextInt(14) - 7, 1, rng.nextInt(14) - 7);
            };
        }
        if (role == BotRole.SCOUT) {
            double a = rng.nextDouble() * Math.PI * 2;
            double d = r + 8 + rng.nextInt(26);
            Location s = home.clone().add(Math.cos(a) * d, 0, Math.sin(a) * d);
            s.setY(s.getWorld().getHighestBlockYAt(s) + 1);
            return s;
        }
        if (role == BotRole.GATHERER) {
            return Optional.ofNullable(BaseBuilder.getLumberYardLocation(f)).orElse(home).clone().add(rng.nextInt(4) - 2, 0, rng.nextInt(4) - 2);
        }
        if (role == BotRole.MINER) {
            return Optional.ofNullable(BaseBuilder.getMineLocation(f)).orElse(home).clone().add(rng.nextInt(4) - 2, 0, rng.nextInt(4) - 2);
        }
        List<Location> hangouts = BaseBuilder.getCivilianHangouts(f);
        Location c = hangouts.isEmpty() ? home.clone() : hangouts.get(rng.nextInt(hangouts.size())).clone();
        c.setY(home.getY() + 1);
        return c;
    }

    private void tickKingdomNpc(BotEntry b, Faction f, Location home, long now,
                                boolean night, boolean alarmActive, SquadOrder order, int followIndex) {
        LivingEntity le = b.entity();
        if (le == null) return;

        // 1. Shopkeepers stay politely at counters and turn toward visitors
        if (b.isShopNpc()) {
            if (le.getLocation().distanceSquared(b.anchor) > 4.5) {
                navigate(b, b.anchor, 1.0f);
            } else {
                Player nearest = findNearestAnyPlayer(le.getLocation(), 8.0);
                if (nearest != null) faceEntity(b, le, nearest);
                else if (b.citizensNpc != null) {
                    b.citizensNpc.faceLocation(b.anchor.clone().add(b.anchor.getDirection().multiply(4)));
                } else {
                    le.setRotation(b.anchor.getYaw(), 0f);
                }
            }
            return;
        }

        // 2. Skip idle/work movement if currently actively engaged in combat
        if (b.isCombatant() && findBestCombatTarget(b, le, 18.0) != null) return;

        // 3. Alarm Evacuation for Civilians & Workers / Alarm Rally for Patrol Guards
        if (alarmActive) {
            if (!b.isCombatant()) {
                Location keepSafe = home.clone().add(rng.nextInt(5) - 2, 1, rng.nextInt(5) - 2);
                if (le.getLocation().distanceSquared(keepSafe) > 16.0) {
                    navigateViaRoad(b, f, keepSafe, 1.32f);
                }
                return;
            }
            Location rally = alarmSpot.get(f.name.toLowerCase(Locale.ROOT));
            if (rally != null && b.duty == GuardDuty.PATROL && le.getLocation().distanceSquared(rally) > 36.0) {
                navigateViaRoad(b, f, rally, 1.25f);
                return;
            }
        }

        // 4. Player Squad Orders (FOLLOW / GUARD_KEEP / HUNT / HOLD)
        if (b.isCombatant() && !b.isBossAdd) {
            if (order == SquadOrder.HOLD) {
                cancelNavigation(b);
                return;
            }
            if (order == SquadOrder.FOLLOW) {
                UUID cmdId = squadCommanders.get(f.name.toLowerCase(Locale.ROOT));
                Player cmd = cmdId == null ? null : Bukkit.getPlayer(cmdId);
                if (cmd != null && cmd.isOnline() && cmd.getWorld().equals(le.getWorld()) && followIndex < 6) {
                    double angle = Math.toRadians(135 + followIndex * 22);
                    Vector behind = cmd.getLocation().getDirection().setY(0).normalize();
                    double cos = Math.cos(angle), sin = Math.sin(angle);
                    Vector offset = new Vector(behind.getX() * cos - behind.getZ() * sin, 0,
                            behind.getX() * sin + behind.getZ() * cos).multiply(3.2 + (followIndex / 2));
                    Location form = cmd.getLocation().clone().add(offset);
                    form.setY(form.getWorld().getHighestBlockYAt(form) + 1);
                    if (le.getLocation().distanceSquared(form) > 9.0) {
                        navigate(b, form, 1.22f);
                    }
                    return;
                }
            } else if (order == SquadOrder.GUARD_KEEP && b.duty != GuardDuty.PATROL) {
                Location keepRing = home.clone().add(rng.nextInt(14) - 7, 1, rng.nextInt(14) - 7);
                if (le.getLocation().distanceSquared(home) > 225.0) navigateViaRoad(b, f, keepRing, 1.15f);
                return;
            } else if (order == SquadOrder.HUNT) {
                LivingEntity huntTarget = findBestCombatTarget(b, le, 85.0);
                if (huntTarget != null) {
                    setCombatChaseTarget(b, huntTarget, 1.25f);
                    return;
                }
            }
        }

        // 5. Miners & Gatherers Work + Blast Furnace Smelting + Road-First Keep Deposits
        if (b.role == BotRole.MINER || b.role == BotRole.GATHERER) {
            tickCollectorWork(b, f, home, now);
            checkStuckRecovery(b, le, now);
            return;
        }

        // 6. Civilians: Daytime Bazaar Life & Greetings / Nighttime Retreat Indoors
        if (b.role == BotRole.CIVILIAN) {
            if (night) {
                Location shelter = BaseBuilder.getPlotCenter(f, Math.abs(le.getEntityId()) % 4);
                if (shelter == null) shelter = home;
                if (le.getLocation().distanceSquared(shelter) > 25.0) {
                    navigateViaRoad(b, f, shelter, 1.0f);
                }
            } else {
                Player friendly = findNearestFriendlyPlayer(f, le.getLocation(), 5.5);
                if (friendly != null && (now - b.lastChatterMs) >= 35_000L
                        && (now - greetingCooldown.getOrDefault(friendly.getUniqueId(), 0L)) >= 25_000L) {
                    b.lastChatterMs = now;
                    greetingCooldown.put(friendly.getUniqueId(), now);
                    faceEntity(b, le, friendly);
                    String line = GREETINGS[rng.nextInt(GREETINGS.length)];
                    friendly.sendActionBar(Component.text("[" + f.name + " Citizen] ", f.tier().color)
                            .append(Component.text(line, NamedTextColor.WHITE)));
                } else if (rng.nextInt(3) == 0) {
                    List<Location> hangouts = BaseBuilder.getCivilianHangouts(f);
                    if (!hangouts.isEmpty()) {
                        Location dest = hangouts.get(rng.nextInt(hangouts.size())).clone().add(rng.nextInt(7) - 3, 0, rng.nextInt(7) - 3);
                        navigateViaRoad(b, f, dest, 0.92f);
                    }
                }
            }
            checkStuckRecovery(b, le, now);
            return;
        }

        // 7. Guards & Scouts: Gate Sentries, Watchtower Archers & Night Shifts
        if (b.role == BotRole.GUARD) {
            if (isTowerDuty(b.duty) || b.duty == GuardDuty.GATE_N || b.duty == GuardDuty.GATE_S
                    || b.duty == GuardDuty.GATE_W || b.duty == GuardDuty.GATE_E) {
                if (le.getLocation().distanceSquared(b.anchor) > 12.0) {
                    navigate(b, b.anchor, 1.05f);
                }
                return;
            }
            if (rng.nextInt(3) == 0) {
                int span = BaseBuilder.radius(f.tier()) - 6;
                Location dest = night
                        ? home.clone().add((rng.nextBoolean() ? 1 : -1) * (span - 2), 1, rng.nextInt(span * 2) - span)
                        : home.clone().add(rng.nextInt(span * 2) - span, 1, rng.nextInt(span * 2) - span);
                navigateViaRoad(b, f, dest, 1.0f);
            }
        } else if (b.role == BotRole.SCOUT && rng.nextInt(3) == 0) {
            int r = BaseBuilder.radius(f.tier());
            double a = rng.nextDouble() * Math.PI * 2;
            double d = r + 8 + rng.nextInt(40);
            Location dest = home.clone().add(Math.cos(a) * d, 0, Math.sin(a) * d);
            dest.setY(dest.getWorld().getHighestBlockYAt(dest) + 1);
            navigate(b, dest, 1.08f);
        }

        checkStuckRecovery(b, le, now);
    }

    // =========================================================================
    // SMART COLLECTORS + BLAST FURNACE SMELTING
    // =========================================================================

    private void tickCollectorWork(BotEntry b, Faction f, Location home, long now) {
        LivingEntity le = b.entity();
        if (le == null) return;
        float speed = fm.isAtWar(f, null) || !f.wars.isEmpty() ? 1.18f : 1.05f;

        if (b.collectorPhase == 0) {
            Location site = (b.role == BotRole.MINER)
                    ? BaseBuilder.getMineLocation(f)
                    : BaseBuilder.getLumberYardLocation(f);
            if (site == null) return;

            if (le.getLocation().distanceSquared(site) > 20.0 && (now - b.phaseStartedMs) < 25_000L) {
                navigateViaRoad(b, f, site, speed);
                return;
            }
            if (now < b.nextWorkMs) return;

            le.swingMainHand();
            site.getWorld().playSound(site,
                    b.role == BotRole.MINER ? Sound.BLOCK_STONE_BREAK : Sound.BLOCK_WOOD_BREAK,
                    0.45f, 1.0f);
            site.getWorld().spawnParticle(Particle.CRIT, site.clone().add(0, 1, 0), 8, 0.4, 0.4, 0.4, 0.05);
            generateCollectedHaul(b, f.tier());

            // Visually hold collected resource in main hand
            setEquipmentSlot(b, EquipmentSlot.HAND, b.carried.get(0).clone());

            // Miners in SETTLER+ stop by the Mine Blast Furnace to smelt ores!
            if (b.role == BotRole.MINER && f.tier().ordinal() >= WealthTier.SETTLER.ordinal()) {
                b.collectorPhase = 1;
            } else {
                b.collectorPhase = 2;
            }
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

            // Smelt raw ores into ingots!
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

            boolean closeEnough = le.getLocation().distanceSquared(chestLoc) <= 25.0;
            boolean timedOut = (now - b.phaseStartedMs) > 26_000L;

            if (!closeEnough && !timedOut) {
                navigateViaRoad(b, f, chestLoc, speed);
                return;
            }

            depositIntoKeepChest(chests, b.carried);
            f.treasury += (b.role == BotRole.MINER ? 10 + f.tier().ordinal() * 7 : 7 + f.tier().ordinal() * 5);
            b.carried.clear();
            // Swap tool back into hand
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
            if (tier.ordinal() >= 2 && rng.nextInt(3) == 0) b.carried.add(new ItemStack(Material.LAPIS_LAZULI, 3 + rng.nextInt(4)));
            if (tier.ordinal() >= 2 && rng.nextInt(4) == 0) b.carried.add(new ItemStack(Material.DIAMOND, 1 + rng.nextInt(2)));
            if (tier == WealthTier.EMPIRE && rng.nextInt(4) == 0) b.carried.add(new ItemStack(Material.EMERALD, 1 + rng.nextInt(2)));
        } else {
            b.carried.add(new ItemStack(rng.nextBoolean() ? Material.OAK_LOG : Material.SPRUCE_LOG, 4 + rng.nextInt(4 * mult)));
            b.carried.add(new ItemStack(rng.nextBoolean() ? Material.WHEAT : Material.BREAD, 2 + rng.nextInt(3)));
            if (rng.nextInt(3) == 0) b.carried.add(new ItemStack(Material.APPLE, 1 + rng.nextInt(2)));
            if (tier.ordinal() >= 1 && rng.nextInt(3) == 0) b.carried.add(new ItemStack(Material.COOKED_BEEF, 2 + rng.nextInt(2)));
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
            Block block = cLoc.getBlock();
            if (block.getState() instanceof Container container) {
                Map<Integer, ItemStack> leftover = container.getInventory().addItem(rem.toArray(new ItemStack[0]));
                if (leftover.isEmpty()) return;
                rem = new ArrayList<>(leftover.values());
            }
        }
    }

    // =========================================================================
    // AUTONOMOUS AI-VS-AI DIPLOMACY, RAIDING SQUADS & PEACE TREATIES
    // =========================================================================

    private void tickDiplomacyAndThreatDecay() {
        long now = System.currentTimeMillis();

        // 1. Passive Threat Decay
        for (Map<UUID, Integer> m : threatScores.values()) {
            Iterator<Map.Entry<UUID, Integer>> it = m.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Integer> e = it.next();
                int next = e.getValue() - 6;
                if (next <= 0) it.remove();
                else e.setValue(next);
            }
        }

        // 2. Clean up finished raids
        activeRaids.values().removeIf(r -> r.finished);

        // 3. Autonomous AI Wars & Treaties (every ~2.5 minutes)
        if (now - lastAiDiplomacyMs < 150_000L) return;
        lastAiDiplomacyMs = now;

        List<Faction> all = new ArrayList<>(fm.all());
        if (all.size() < 2) return;

        // Check Peace Treaties for long wars
        for (Faction a : all) {
            for (String enemyName : new ArrayList<>(a.wars)) {
                Faction b = fm.get(enemyName);
                if (b == null) continue;
                String warKey = warKey(a.name, b.name);
                long started = warStartedAt.getOrDefault(warKey, now);
                int casualties = warCasualties.getOrDefault(warKey, 0);
                if ((a.bot && b.bot) && ((now - started) > 540_000L || casualties >= 18)) {
                    fm.makePeace(a, b);
                    warStartedAt.remove(warKey);
                    warCasualties.remove(warKey);
                    Bukkit.broadcast(Component.text("🕊 AI TREATY: ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text(a.name + " and " + b.name + " signed a peace treaty after " + casualties + " casualties.", NamedTextColor.GRAY)));
                }
            }
        }

        // Count active AI wars
        int activeWars = 0;
        for (Faction f : all) activeWars += f.wars.size();
        activeWars /= 2;

        // Occasionally declare a new AI-vs-AI war (cap 2 concurrent wars)
        if (activeWars < 2 && rng.nextInt(3) == 0) {
            Collections.shuffle(all, rng);
            Faction attacker = null, defender = null;
            for (Faction f : all) {
                if (f.bot && f.wars.isEmpty() && f.home() != null) {
                    attacker = f;
                    break;
                }
            }
            if (attacker != null) {
                for (Faction f : all) {
                    if (f != attacker && f.bot && f.wars.isEmpty() && f.home() != null) {
                        defender = f;
                        break;
                    }
                }
            }
            if (attacker != null && defender != null && fm.declareWar(attacker, defender) == null) {
                warStartedAt.put(warKey(attacker.name, defender.name), now);
                Bukkit.broadcast(Component.text("⚔ AI WAR DECLARED: ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text(attacker.name + " declared war on " + defender.name + "!", NamedTextColor.GOLD)));
                launchRaidOrSkirmish(attacker, defender, now);
            }
        }

        // Launch raids or resolve skirmishes for ongoing AI wars
        Set<String> processed = new HashSet<>();
        for (Faction a : all) {
            for (String enemyName : new ArrayList<>(a.wars)) {
                String wk = warKey(a.name, enemyName);
                if (!processed.add(wk)) continue;
                Faction b = fm.get(enemyName);
                if (b == null || a.home() == null || b.home() == null) continue;
                if (a.bot && b.bot && !activeRaids.containsKey(wk) && rng.nextBoolean()) {
                    launchRaidOrSkirmish(a, b, now);
                }
            }
        }
    }

    private void launchRaidOrSkirmish(Faction attacker, Faction defender, long now) {
        if (attacker.home() == null || defender.home() == null) return;
        String wk = warKey(attacker.name, defender.name);
        boolean defenderLoaded = isAnyPlayerNear(defender.home(), 170);

        if (defenderLoaded) {
            // Spawn a real physical Raiding Party right outside the defender's outer wall!
            int defR = BaseBuilder.radius(defender.tier());
            double angle = rng.nextDouble() * Math.PI * 2;
            Location staging = defender.home().clone().add(Math.cos(angle) * (defR + 14), 0, Math.sin(angle) * (defR + 14));
            staging.setY(staging.getWorld().getHighestBlockYAt(staging) + 1);

            RaidState raid = new RaidState(attacker.name, defender.name, now);
            List<BotEntry> list = factionBots.computeIfAbsent(attacker.name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
            int size = 3 + attacker.tier().ordinal();
            for (int i = 0; i < size; i++) {
                Location spawnLoc = staging.clone().add(rng.nextInt(5) - 2, 0, rng.nextInt(5) - 2);
                spawnLoc.setY(spawnLoc.getWorld().getHighestBlockYAt(spawnLoc) + 1);
                CombatStyle st = (i == 0) ? CombatStyle.AXE_BREAKER : (i == 1 ? CombatStyle.ARCHER : CombatStyle.SWORDSMAN);
                BotEntry raider = spawnRoleNpc(attacker, BotRole.RAIDER, GuardDuty.PATROL, st, spawnLoc, i, false, true);
                if (raider != null) {
                    raider.raidTargetFaction = defender.name;
                    LivingEntity rle = raider.entity();
                    if (i == 0 && rle != null) rle.setGlowing(true);
                    raid.raiders.add(raider);
                    list.add(raider);
                }
            }
            activeRaids.put(wk, raid);
            triggerAlarm(defender, staging, null);
            Bukkit.broadcast(Component.text("🏴 RAID PARTY: ", NamedTextColor.DARK_RED, TextDecoration.BOLD)
                    .append(Component.text(attacker.name + " raiders are storming " + defender.name + "!", NamedTextColor.GOLD)));
        } else if (attacker.bot && defender.bot) {
            // Distant off-screen border skirmish simulation
            warCasualties.merge(wk, 3 + rng.nextInt(4), Integer::sum);
            if (rng.nextBoolean()) {
                double stolen = fm.lootTreasury(attacker, defender, 0.04);
                if (stolen > 0) {
                    Bukkit.broadcast(Component.text("⚔ Border Skirmish: ", NamedTextColor.GRAY)
                            .append(Component.text(attacker.name + " raided $" + (int) stolen + " from " + defender.name + ".", NamedTextColor.YELLOW)));
                }
            }
        }
    }

    private void tickActiveRaids(long now) {
        for (RaidState raid : new ArrayList<>(activeRaids.values())) {
            raid.raiders.removeIf(r -> r.entity() == null);
            Faction def = fm.get(raid.defender);
            Faction atk = fm.get(raid.attacker);

            if (def == null || atk == null || def.home() == null || raid.raiders.isEmpty() || (now - raid.startedAt) > 180_000L) {
                for (BotEntry r : raid.raiders) destroyEntry(r);
                raid.finished = true;
                continue;
            }

            // Storm toward defender Keep
            for (BotEntry r : raid.raiders) {
                LivingEntity le = r.entity();
                if (le == null) continue;
                if (findBestCombatTarget(r, le, 24.0) == null) {
                    navigate(r, def.home(), 1.22f);
                }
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
        for (RaidState raid : activeRaids.values()) {
            for (BotEntry r : raid.raiders) destroyEntry(r);
        }
        activeRaids.clear();
    }

    // =========================================================================
    // SPAWNING, GEAR, TEAM COLORS & PROJECTILES
    // =========================================================================

    private BotEntry spawnRoleNpc(Faction f, BotRole role, GuardDuty duty, CombatStyle style,
                                  Location loc, int index, boolean isBossAdd, boolean isRaider) {
        if (loc == null || loc.getWorld() == null) return null;
        String display = switch (role) {
            case GUARD -> isBossAdd ? "§c[" + f.name + "] §6Royal Guard"
                    : (isTowerDuty(duty) ? "§7[" + f.name + "] §bTower Archer" : "§7[" + f.name + "] §fGuard");
            case SCOUT -> "§7[" + f.name + "] §eScout";
            case RAIDER -> index == 0 ? "§4§l[" + f.name + "] §cRaid Captain" : "§c[" + f.name + "] §7Raider";
            case GATHERER -> "§7[" + f.name + "] §2Gatherer";
            case MINER -> "§7[" + f.name + "] §bOre Collector";
            case CIVILIAN -> "§7[" + f.name + "] §aCitizen";
            case TRADER -> "§6§l[Trader] §e" + f.name + " Merchant";
            case WITCH -> "§5§l[Arcane Witch] §dEnchantress";
            case REALTOR -> "§a§l[Realtor] §fHouse Broker";
        };
        String skin = switch (role) {
            case GUARD, SCOUT, RAIDER -> f.skin;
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
            }
            configureNavigatorRange(npc);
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
        assignScoreboardTeam(f, spawned);
        entityLookup.put(spawned.getUniqueId(), entry);
        return entry;
    }

    private void configureNavigatorRange(NPC npc) {
        if (npc == null) return;
        NavigatorParameters def = npc.getNavigator().getDefaultParameters();
        def.range(140.0f);
        def.distanceMargin(1.8);
        NavigatorParameters loc = npc.getNavigator().getLocalParameters();
        loc.range(140.0f);
        loc.distanceMargin(1.8);
    }

    private void equipRole(BotEntry b, LivingEntity le, int index) {
        WealthTier tier = b.faction.tier();
        double hp = switch (b.role) {
            case GUARD, RAIDER -> 24.0 * tier.healthScale;
            case SCOUT -> 20.0 * tier.healthScale;
            case MINER, GATHERER -> 24.0;
            default -> 20.0;
        };
        setMaxHp(le, hp);

        ItemStack main = null, bow = null, off = null, helm = null, chest = null, legs = null, boots = null;

        if (b.isCombatant()) {
            boolean useAxe = b.style == CombatStyle.AXE_BREAKER;
            boolean useShield = b.style == CombatStyle.SHIELD_TANK;
            b.gapplesLeft = tier.ordinal(); // 0, 1, 2, 3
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
                    if (b.hasTotem) off = new ItemStack(Material.TOTEM_OF_UNDYING);
                    else if (useShield) off = new ItemStack(Material.SHIELD);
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
        } else if (b.role == BotRole.TRADER) {
            main = new ItemStack(Material.EMERALD);
        } else if (b.role == BotRole.REALTOR) {
            main = new ItemStack(Material.OAK_SIGN);
        }

        b.meleeWeapon = main;
        b.rangedWeapon = bow;
        b.offhandGear = off;

        ItemStack initialHand = (b.style == CombatStyle.ARCHER && bow != null) ? bow : main;
        b.holdingRanged = (initialHand == bow && bow != null);

        if (b.citizensNpc != null) {
            Equipment eq = b.citizensNpc.getOrAddTrait(Equipment.class);
            if (initialHand != null) eq.set(Equipment.EquipmentSlot.HAND, initialHand);
            if (off != null) eq.set(Equipment.EquipmentSlot.OFF_HAND, off);
            if (helm != null) eq.set(Equipment.EquipmentSlot.HELMET, helm);
            if (chest != null) eq.set(Equipment.EquipmentSlot.CHESTPLATE, chest);
            if (legs != null) eq.set(Equipment.EquipmentSlot.LEGGINGS, legs);
            if (boots != null) eq.set(Equipment.EquipmentSlot.BOOTS, boots);
        } else {
            EntityEquipment eq = le.getEquipment();
            if (eq != null) {
                eq.setItemInMainHand(initialHand);
                eq.setItemInOffHand(off);
                eq.setHelmet(helm);
                eq.setChestplate(chest);
                eq.setLeggings(legs);
                eq.setBoots(boots);
            }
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
            Equipment.EquipmentSlot cSlot = switch (slot) {
                case HAND -> Equipment.EquipmentSlot.HAND;
                case OFF_HAND -> Equipment.EquipmentSlot.OFF_HAND;
                case HEAD -> Equipment.EquipmentSlot.HELMET;
                case CHEST -> Equipment.EquipmentSlot.CHESTPLATE;
                case LEGS -> Equipment.EquipmentSlot.LEGGINGS;
                case FEET -> Equipment.EquipmentSlot.BOOTS;
                default -> Equipment.EquipmentSlot.HAND;
            };
            eq.set(cSlot, item);
        } else if (b.entity() != null && b.entity().getEquipment() != null) {
            b.entity().getEquipment().setItem(slot, item);
        }
    }

    private void eatGoldenApple(BotEntry b, LivingEntity le, long now) {
        b.gapplesLeft--;
        b.lastEatMs = now;
        le.getWorld().playSound(le.getLocation(), Sound.ENTITY_GENERIC_EAT, 1.0f, 1.0f);
        le.getWorld().spawnParticle(Particle.CRIT, le.getEyeLocation(), 8, 0.25, 0.2, 0.25, 0.05);
        double maxHp = getMaxHp(le);
        le.setHealth(Math.min(maxHp, le.getHealth() + 6.0));
        le.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 100, 1, true, false));
        le.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 400, 0, true, false));
    }

    private void throwEnderPearlAt(BotEntry b, LivingEntity le, LivingEntity target, long now) {
        b.pearlsLeft--;
        b.lastPearlMs = now;
        Location eye = le.getEyeLocation();
        Vector dir = target.getLocation().add(0, 1.2, 0).toVector().subtract(eye.toVector());
        double dist = dir.length();
        Vector vel = dir.normalize().multiply(1.45).add(new Vector(0, Math.min(0.45, dist * 0.015), 0));
        EnderPearl pearl = le.launchProjectile(EnderPearl.class, vel);
        trackedPearls.put(pearl.getUniqueId(), le.getUniqueId());
        le.getWorld().playSound(eye, Sound.ENTITY_ENDER_PEARL_THROW, 1.0f, 1.0f);
    }

    private void fireArrowAt(LivingEntity le, LivingEntity target, WealthTier tier) {
        Location eye = le.getEyeLocation();
        Vector toTarget = target.getEyeLocation().toVector().subtract(eye.toVector());
        double dist = toTarget.length();
        toTarget.setY(toTarget.getY() + dist * 0.09);
        Vector vel = toTarget.normalize().multiply(2.1 + tier.ordinal() * 0.15);
        Arrow arrow = le.launchProjectile(Arrow.class, vel);
        arrow.setDamage(2.5 + tier.ordinal() * 1.1);
        arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        le.getWorld().playSound(eye, Sound.ENTITY_ARROW_SHOOT, 0.9f, 1.0f);
    }

    private void fireArrowSpread(LivingEntity le, LivingEntity target, int count, double spread) {
        Location eye = le.getEyeLocation();
        Vector base = target.getEyeLocation().toVector().subtract(eye.toVector()).normalize();
        for (int i = 0; i < count; i++) {
            double yawOffset = (i - (count - 1) / 2.0) * spread;
            double cos = Math.cos(yawOffset), sin = Math.sin(yawOffset);
            Vector dir = new Vector(base.getX() * cos - base.getZ() * sin, base.getY() + 0.08,
                    base.getX() * sin + base.getZ() * cos).normalize().multiply(2.2);
            Arrow arrow = le.launchProjectile(Arrow.class, dir);
            arrow.setDamage(4.5);
            arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        }
        le.getWorld().playSound(eye, Sound.ENTITY_ARROW_SHOOT, 1.1f, 0.85f);
    }

    // =========================================================================
    // BOSSES
    // =========================================================================

    public LivingEntity spawnBoss(Faction f, Location loc, Player challenger) {
        removeBoss(f);
        String title = "§6§l[BOSS] §c" + f.leaderName;
        NPC npc = null;
        LivingEntity le = null;

        if (hasCitizens) {
            npc = registry.createNPC(EntityType.PLAYER, title);
            npc.getOrAddTrait(SkinTrait.class).setSkinName(f.skin);
            configureNavigatorRange(npc);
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

        BotEntry bossEntry = new BotEntry(f, BotRole.GUARD, GuardDuty.ROYAL_ADD, CombatStyle.AXE_BREAKER,
                npc, npc == null ? le : null, loc, false, false);
        equipRole(bossEntry, le, 0);

        double hp = 140.0 * f.tier().healthScale;
        setMaxHp(le, hp);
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

        assignScoreboardTeam(f, le);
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
        LivingEntity le = bs.entry.entity();
        if (le != null) bossByEntity.remove(le.getUniqueId());
        for (BotEntry add : bs.adds) destroyEntry(add);
        bs.adds.clear();
        destroyEntry(bs.entry);
    }

    // =========================================================================
    // NAVIGATION, STUCK RECOVERY, TARGETING & TEAM HELPERS
    // =========================================================================

    private void navigateViaRoad(BotEntry b, Faction f, Location dest, float speed) {
        Location home = f.home();
        LivingEntity le = b.entity();
        if (home != null && le != null && le.getLocation().distanceSquared(dest) > 1600.0) {
            Location mid = new Location(home.getWorld(), home.getBlockX() + 0.5, home.getBlockY() + 1,
                    home.getBlockZ() + BaseBuilder.keepHalf(f.tier()) + 3.5);
            if (le.getLocation().distanceSquared(mid) > 144.0) {
                navigate(b, mid, speed);
                return;
            }
        }
        navigate(b, dest, speed);
    }

    private void navigate(BotEntry b, Location dest, float speed) {
        if (dest == null) return;
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().getLocalParameters().range(140.0f);
            b.citizensNpc.getNavigator().getLocalParameters().speedModifier(speed);
            b.citizensNpc.getNavigator().setTarget(dest);
        } else if (b.fallbackMob instanceof Mob mob) {
            mob.getPathfinder().moveTo(dest, speed);
        }
    }

    private void setCombatChaseTarget(BotEntry b, LivingEntity target, float speed) {
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().getLocalParameters().range(140.0f);
            b.citizensNpc.getNavigator().getLocalParameters().speedModifier(speed);
            b.citizensNpc.getNavigator().setTarget(target, true);
        } else if (b.fallbackMob instanceof Mob mob) {
            mob.setTarget(target);
        }
    }

    private void cancelNavigation(BotEntry b) {
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().cancelNavigation();
        } else if (b.fallbackMob instanceof Mob mob) {
            mob.getPathfinder().stopPathfinding();
            mob.setTarget(null);
        }
    }

    private void checkStuckRecovery(BotEntry b, LivingEntity le, long now) {
        Location cur = le.getLocation();
        if (b.lastTrackedPos == null || !b.lastTrackedPos.getWorld().equals(cur.getWorld())) {
            b.lastTrackedPos = cur.clone();
            b.lastMovedMs = now;
            b.stuckStrikes = 0;
            return;
        }
        if (cur.distanceSquared(b.lastTrackedPos) > 0.35) {
            b.lastTrackedPos = cur.clone();
            b.lastMovedMs = now;
            b.stuckStrikes = 0;
            return;
        }
        if (b.citizensNpc != null && !b.citizensNpc.getNavigator().isNavigating()) {
            b.lastMovedMs = now;
            return;
        }
        if ((now - b.lastMovedMs) >= 6_000L) {
            b.lastMovedMs = now;
            b.stuckStrikes++;
            if (b.stuckStrikes < 3) {
                le.setVelocity(new Vector((rng.nextDouble() - 0.5) * 0.4, 0.42, (rng.nextDouble() - 0.5) * 0.4));
            } else {
                b.stuckStrikes = 0;
                Location safe = b.anchor.clone();
                safe.setY(safe.getWorld().getHighestBlockYAt(safe) + 1);
                le.teleport(safe);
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
            if (e instanceof Player p) {
                if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                Faction pf = fm.getPlayerFaction(p.getUniqueId());
                if (pf == f && !p.getUniqueId().equals(aggroId)) continue;
                boolean wanted = getThreat(f, p.getUniqueId()) >= 50;
                if (fm.isAtWar(f, pf) || p.getUniqueId().equals(aggroId) || wanted) {
                    double d = e.getLocation().distanceSquared(from);
                    if (d < best) { best = d; bestEnt = candidate; }
                }
            } else {
                Faction bf = getBotFaction(e);
                if (bf != null && fm.isAtWar(f, bf)) {
                    double d = e.getLocation().distanceSquared(from);
                    if (d < best) { best = d; bestEnt = candidate; }
                }
            }
        }
        return bestEnt;
    }

    private Player findNearestHostilePlayer(Faction f, Location from, double range) {
        double best = range * range;
        Player bestP = null;
        String key = f.name.toLowerCase(Locale.ROOT);
        UUID aggroId = aggroTarget.get(key);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.getWorld().equals(from.getWorld())) continue;
            if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
            Faction pf = fm.getPlayerFaction(p.getUniqueId());
            if (pf == f || fm.isAtWar(f, pf) || p.getUniqueId().equals(aggroId)) {
                double d = p.getLocation().distanceSquared(from);
                if (d < best) { best = d; bestP = p; }
            }
        }
        return bestP;
    }

    private Player findNearestAnyPlayer(Location from, double range) {
        double best = range * range;
        Player bestP = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.getWorld().equals(from.getWorld())) continue;
            double d = p.getLocation().distanceSquared(from);
            if (d < best) { best = d; bestP = p; }
        }
        return bestP;
    }

    private Player findNearestFriendlyPlayer(Faction f, Location from, double range) {
        double best = range * range;
        Player bestP = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.getWorld().equals(from.getWorld())) continue;
            if (fm.getPlayerFaction(p.getUniqueId()) != f) continue;
            double d = p.getLocation().distanceSquared(from);
            if (d < best) { best = d; bestP = p; }
        }
        return bestP;
    }

    private void faceEntity(BotEntry b, LivingEntity le, Entity target) {
        if (b.citizensNpc != null && target instanceof LivingEntity tle) {
            b.citizensNpc.faceLocation(tle.getEyeLocation());
        } else {
            double dx = target.getLocation().getX() - le.getLocation().getX();
            double dz = target.getLocation().getZ() - le.getLocation().getZ();
            le.setRotation((float) Math.toDegrees(Math.atan2(-dx, dz)), 0f);
        }
    }

    private void assignScoreboardTeam(Faction f, LivingEntity le) {
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        String teamName = "lf_" + f.name.substring(0, Math.min(12, f.name.length()));
        Team team = sb.getTeam(teamName);
        if (team == null) {
            team = sb.registerNewTeam(teamName);
            team.setAllowFriendlyFire(false);
            team.prefix(Component.text("[" + f.name + "] ", f.tier().color));
        }
        team.color(f.tier().color);
        team.addEntity(le);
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

    private ItemStack enchant(ItemStack item, Enchantment e, int lvl) {
        item.addUnsafeEnchantment(e, lvl);
        return item;
    }

    private void despawnFaction(String key) {
        List<BotEntry> bots = factionBots.remove(key);
        if (bots == null) return;
        for (BotEntry b : bots) destroyEntry(b);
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
            if (p.getWorld().equals(home.getWorld()) && p.getLocation().distanceSquared(home) <= d2) return true;
        }
        return false;
    }

    private boolean isNight(World w) {
        long t = w.getTime() % 24000L;
        return t >= 12500L && t <= 23500L;
    }

    private String warKey(String a, String b) {
        return a.compareToIgnoreCase(b) <= 0 ? (a + ":" + b) : (b + ":" + a);
    }

    private void broadcastNearby(Location center, double radius, Component msg) {
        double r2 = radius * radius;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getWorld().equals(center.getWorld()) && p.getLocation().distanceSquared(center) <= r2) {
                p.sendMessage(msg);
            }
        }
    }

    // =========================================================================
    // EVENT HANDLERS (Shops, Totem Pops, Shield Break, Pearls, Alarms, Threat)
    // =========================================================================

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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAnyDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof LivingEntity le)) return;
        BotEntry b = entityLookup.get(le.getUniqueId());
        BossState bs = bossByEntity.get(le.getUniqueId());
        BotEntry targetEntry = b != null ? b : (bs != null ? bs.entry : null);
        if (targetEntry == null) return;

        if (targetEntry.isShopNpc()) {
            e.setCancelled(true);
            return;
        }

        // Shield damage reduction while bot is holding shield up
        if (targetEntry.shieldingUntilMs > System.currentTimeMillis()) {
            e.setDamage(e.getDamage() * 0.45);
            le.getWorld().playSound(le.getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.9f, 1.0f);
        }

        // Totem of Undying Pop!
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

    @EventHandler
    public void onDamageByEntity(EntityDamageByEntityEvent e) {
        // 1. Axe Vanguard disables blocking Player shields!
        if (e.getDamager() instanceof LivingEntity atk && e.getEntity() instanceof Player victimPlayer) {
            BotEntry atkBot = entityLookup.get(atk.getUniqueId());
            if (atkBot == null) {
                BossState bs = bossByEntity.get(atk.getUniqueId());
                if (bs != null) atkBot = bs.entry;
            }
            if (atkBot != null && atkBot.meleeWeapon != null && atkBot.meleeWeapon.getType().name().endsWith("_AXE")
                    && victimPlayer.isBlocking()) {
                victimPlayer.clearActiveItem();
                victimPlayer.setCooldown(Material.SHIELD, 100);
                victimPlayer.getWorld().playSound(victimPlayer.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.0f, 0.55f);
            }
        }

        // 2. Player hitting a faction bot/boss triggers threat & kingdom alarm
        Player attacker = null;
        if (e.getDamager() instanceof Player p) attacker = p;
        else if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) attacker = p;

        if (attacker != null) {
            BotEntry victimBot = entityLookup.get(e.getEntity().getUniqueId());
            BossState victimBoss = bossByEntity.get(e.getEntity().getUniqueId());
            Faction fac = victimBot != null ? victimBot.faction : (victimBoss != null ? victimBoss.faction : null);
            if (fac != null) {
                if (victimBot != null && victimBot.isShopNpc()) {
                    e.setCancelled(true);
                    return;
                }
                addThreat(fac, attacker, 15);
                if (victimBot != null && victimBot.role == BotRole.CIVILIAN) {
                    triggerAlarm(fac, e.getEntity().getLocation(), attacker);
                }
            }
        }
    }

    @EventHandler
    public void onProjectileHit(ProjectileHitEvent e) {
        UUID shooterId = trackedPearls.remove(e.getEntity().getUniqueId());
        if (shooterId == null) return;
        BotEntry b = entityLookup.get(shooterId);
        if (b == null) {
            BossState bs = bossByEntity.get(shooterId);
            if (bs != null) b = bs.entry;
        }
        if (b == null) return;
        LivingEntity le = b.entity();
        if (le == null) return;

        Location land = e.getEntity().getLocation().clone();
        land.setY(Math.max(land.getY(), land.getWorld().getHighestBlockYAt(land) + 0.5));
        le.teleport(land);
        land.getWorld().spawnParticle(Particle.PORTAL, land.clone().add(0, 1, 0), 25, 0.4, 0.6, 0.4, 0.2);
        land.getWorld().playSound(land, Sound.ENTITY_ENDER_PEARL_THROW, 0.9f, 1.2f);
    }

    @EventHandler
    public void onChestOrBarrelOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || e.getInventory().getLocation() == null) return;
        Location loc = e.getInventory().getLocation();
        Faction f = fm.getFactionAt(loc);
        if (f == null || f.home() == null) return;

        int r = BaseBuilder.radius(f.tier()) + 4;
        if (loc.distanceSquared(f.home()) <= (double) r * r) {
            Faction pFac = fm.getPlayerFaction(p.getUniqueId());
            if (pFac != f) {
                addThreat(f, p, 30);
                triggerAlarm(f, loc, p);
            }
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        UUID id = e.getEntity().getUniqueId();
        BotEntry b = entityLookup.remove(id);
        if (b != null) {
            Player killer = e.getEntity().getKiller();
            if (killer != null) addThreat(b.faction, killer, 40);

            if (b.isRaider && b.raidTargetFaction != null) {
                warCasualties.merge(warKey(b.faction.name, b.raidTargetFaction), 1, Integer::sum);
            } else if (killer != null) {
                Faction kf = fm.getPlayerFaction(killer.getUniqueId());
                if (kf != null && fm.isAtWar(kf, b.faction)) {
                    warCasualties.merge(warKey(kf.name, b.faction.name), 1, Integer::sum);
                }
            }

            if (b.citizensNpc != null) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> b.citizensNpc.destroy(), 20L);
            }
        }
    }
}
