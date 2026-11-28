package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.MemoryNPCDataStore;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.npc.NPCRegistry;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.SkinTrait;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PigZombie;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Spawns and controls faction bots (Citizens PLAYER NPCs, with a vanilla zombified piglin fallback).
 * Bots only exist while a real player is near their faction's home.
 */
public class BotManager implements Listener {

    // Indexed by WealthTier ordinal: Poor, Settler, Rich, Empire.
    private static final Material[][] ARMOR = {
            {Material.LEATHER_HELMET, Material.LEATHER_CHESTPLATE, Material.LEATHER_LEGGINGS, Material.LEATHER_BOOTS},
            {Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS},
            {Material.DIAMOND_HELMET, Material.DIAMOND_CHESTPLATE, Material.DIAMOND_LEGGINGS, Material.DIAMOND_BOOTS},
            {Material.NETHERITE_HELMET, Material.NETHERITE_CHESTPLATE, Material.NETHERITE_LEGGINGS, Material.NETHERITE_BOOTS}
    };
    private static final Material[] WEAPON = {
            Material.STONE_SWORD, Material.IRON_SWORD, Material.DIAMOND_SWORD, Material.NETHERITE_SWORD};
    private static final Material[] OFFHAND = {
            Material.AIR, Material.SHIELD, Material.TOTEM_OF_UNDYING, Material.TOTEM_OF_UNDYING};
    private static final int[] PROT = {0, 1, 2, 4};
    private static final int[] SHARP = {0, 1, 3, 5};
    private static final double[] HEALTH = {20, 26, 34, 44};
    private static final double[] DAMAGE = {5.0, 7.5, 10.5, 14.0};
    private static final int[] COUNT = {4, 7, 12, 16};
    private static final String[] COLOR = {"\u00a77", "\u00a7a", "\u00a76", "\u00a7d"};
    private static final String[] NAMES = {"Aldric", "Bryn", "Cassian", "Dara", "Edric", "Fenna", "Garrick",
            "Hale", "Isolde", "Jorund", "Kestrel", "Lyra", "Marek", "Nyx", "Orin", "Soren"};
    private static final String[] SKINS = {"Notch", "jeb_", "Dinnerbone", "Technoblade", "Dream",
            "Illumina1337", "Fruitberries"};

    /** Set to false to give guards only to AI factions, not to player-created ones. */
    private static final boolean GUARD_PLAYER_FACTIONS = true;
    private static final double ACTIVE_RANGE = 140.0;
    private static final double SIGHT = 28.0;
    private static final double ATTACK_RANGE_SQ = 3.3 * 3.3;
    private static final long RESPAWN_MS = 45_000L;
    private static final long BOSS_TIMEOUT_MS = 600_000L;
    private static final Random RNG = new Random();

    private static final class BotData {
        final String faction;
        final String name;
        final String skin;
        final boolean boss;
        final boolean defender;
        int npcId = -1;
        UUID mobId;
        UUID entityId;
        UUID challenger;
        UUID targetId;
        WealthTier tier;
        boolean spawned;
        long startedAt;
        long respawnAt;
        long nextWanderAt;
        long nextSwingAt;

        BotData(String faction, String name, String skin, boolean boss, boolean defender) {
            this.faction = faction;
            this.name = name;
            this.skin = skin == null ? "Notch" : skin;
            this.boss = boss;
            this.defender = defender;
        }
    }

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private final List<BotData> bots = new ArrayList<>();
    private final Map<String, BotData> bosses = new HashMap<>();
    private final Map<UUID, BotData> index = new HashMap<>();
    private final Map<String, Map<UUID, Long>> factionGrudges = new HashMap<>();
    private CitizensHook hook;
    private BukkitTask task;
    private int ticks;

    public BotManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (Bukkit.getPluginManager().isPluginEnabled("Citizens")) {
            try {
                hook = new CitizensHook();
            } catch (Throwable t) {
                hook = null;
                plugin.getLogger().warning("Citizens API failed to load, using vanilla fallback: " + t.getMessage());
            }
        }
        plugin.getLogger().info(hook != null
                ? "Citizens detected: bots are player NPCs."
                : "Citizens not found: bots use the vanilla mob fallback.");
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 15L);
    }

    public void stop() {
        if (task != null) task.cancel();
        for (BotData b : bots) destroy(b);
        for (BotData b : bosses.values()) destroy(b);
        bots.clear();
        bosses.clear();
        index.clear();
        factionGrudges.clear();
        if (hook != null) hook.shutdown();
    }

    // ---------------------------------------------------------------- public API

    public void aggroFaction(Faction f, Player target, long durationMs) {
        if (f == null || target == null) return;
        factionGrudges.computeIfAbsent(f.name.toLowerCase(Locale.ROOT), k -> new HashMap<>())
                .put(target.getUniqueId(), System.currentTimeMillis() + durationMs);
    }

    /** Spawns the faction's boss leader for a coup duel. @return the boss entity, or null on failure. */
    public LivingEntity spawnBoss(Faction f, Location loc, Player challenger) {
        removeBoss(f);
        BotData b = new BotData(f.name.toLowerCase(Locale.ROOT), f.leaderName, f.skin, true, true);
        b.challenger = challenger.getUniqueId();
        b.startedAt = System.currentTimeMillis();
        LivingEntity e = spawnEntity(b, loc);
        if (e == null) {
            destroy(b);
            return null;
        }
        b.spawned = true;
        bosses.put(b.faction, b);
        engageEnemy(b, e, challenger);
        return e;
    }

    public void removeBoss(Faction f) {
        BotData b = bosses.remove(f.name.toLowerCase(Locale.ROOT));
        if (b != null) destroy(b);
    }

    public boolean isBoss(Entity e) {
        return getBossFaction(e) != null;
    }

    public boolean isBot(Entity e) {
        return getBotFaction(e) != null;
    }

    public Faction getBossFaction(Entity e) {
        BotData d = index.get(e.getUniqueId());
        return d != null && d.boss ? fm.get(d.faction) : null;
    }

    public Faction getBotFaction(Entity e) {
        BotData d = index.get(e.getUniqueId());
        return d != null && !d.boss ? fm.get(d.faction) : null;
    }

    public int countBots(Faction f) {
        String key = f.name.toLowerCase(Locale.ROOT);
        int n = 0;
        for (BotData b : bots) if (b.spawned && b.faction.equals(key)) n++;
        return n;
    }

    // ---------------------------------------------------------------- grudges & events

    private boolean hasGrudge(Faction f, UUID playerId) {
        Map<UUID, Long> map = factionGrudges.get(f.name.toLowerCase(Locale.ROOT));
        if (map == null) return false;
        Long until = map.get(playerId);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) {
            map.remove(playerId);
            return false;
        }
        return true;
    }

    private void pruneGrudges(long now) {
        for (Iterator<Map<UUID, Long>> it = factionGrudges.values().iterator(); it.hasNext(); ) {
            Map<UUID, Long> m = it.next();
            m.values().removeIf(until -> now > until);
            if (m.isEmpty()) it.remove();
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBotHit(EntityDamageByEntityEvent e) {
        BotData d = index.get(e.getEntity().getUniqueId());
        if (d == null || d.boss) return; // the coup duel is strictly 1v1
        Faction f = fm.get(d.faction);
        if (f == null) return;

        Player attacker = null;
        if (e.getDamager() instanceof Player direct) {
            attacker = direct;
        } else if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player shooter) {
            attacker = shooter;
        }
        if (attacker == null || attacker.hasMetadata("NPC")) return;
        if (fm.getPlayerFaction(attacker.getUniqueId()) == f) return; // no grudge for friendly fire
        aggroFaction(f, attacker, 90_000L);
    }

    @EventHandler(ignoreCancelled = true)
    public void onChestLoot(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Block block = e.getClickedBlock();
        if (block == null) return;
        Material type = block.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST && type != Material.BARREL) return;

        Player p = e.getPlayer();
        if (p.hasMetadata("NPC")) return;
        Location loc = block.getLocation();
        Faction own = fm.getPlayerFaction(p.getUniqueId());

        for (Faction f : fm.all()) {
            Location home = f.home();
            if (home == null || f == own || !home.getWorld().equals(loc.getWorld())) continue;
            if (home.distanceSquared(loc) > 400) continue;
            if (hasGrudge(f, p.getUniqueId())) continue; // already alarmed, no message spam
            aggroFaction(f, p, 120_000L);
            p.sendMessage(Component.text("ALARM! " + f.name + " defenders spotted you looting their keep!",
                    NamedTextColor.RED));
        }
    }

    // ---------------------------------------------------------------- main loop

    private void tick() {
        long now = System.currentTimeMillis();
        if (ticks++ % 20 == 0) {
            ensureRoster();
            pruneGrudges(now);
        }

        for (Iterator<BotData> it = bots.iterator(); it.hasNext(); ) {
            BotData b = it.next();
            Faction f = fm.get(b.faction);
            if (f == null || (!f.bot && !GUARD_PLAYER_FACTIONS)) {
                destroy(b);
                it.remove();
                continue;
            }
            Location home = f.home();
            if (home == null || !isAnyPlayerNear(home, ACTIVE_RANGE)) {
                if (b.spawned) {
                    destroy(b);
                    b.spawned = false;
                }
                continue;
            }

            LivingEntity e = entity(b);
            if (b.spawned && (e == null || e.isDead())) {
                destroy(b);
                b.spawned = false;
                b.respawnAt = now + RESPAWN_MS;
                e = null;
            } else if (b.spawned && b.tier != f.tier()) {
                destroy(b); // respawn immediately with gear for the new wealth tier
                b.spawned = false;
                b.respawnAt = now;
                e = null;
            }

            if (!b.spawned) {
                if (now < b.respawnAt) continue;
                Location spot = randomPointNear(home, b.defender ? 8 : 35);
                if (spot == null) continue; // chunk not loaded, try again next tick
                e = spawnEntity(b, spot);
                if (e == null) {
                    b.respawnAt = now + 15_000L;
                    continue;
                }
                b.spawned = true;
            }
            if (e == null) continue;

            LivingEntity enemy = findEnemy(f, e);
            if (enemy != null) {
                engageEnemy(b, e, enemy);
            } else if (now >= b.nextWanderAt) {
                b.nextWanderAt = now + 4000L + RNG.nextInt(5000);
                Location dest = randomPointNear(home, b.defender ? 14 : 95);
                if (dest != null) wander(b, e, dest);
            }
        }

        for (Iterator<BotData> it = bosses.values().iterator(); it.hasNext(); ) {
            BotData b = it.next();
            LivingEntity e = entity(b);
            Player c = b.challenger == null ? null : Bukkit.getPlayer(b.challenger);
            boolean over = e == null || e.isDead()
                    || c == null || !c.isOnline() || c.isDead()
                    || !c.getWorld().equals(e.getWorld())
                    || now - b.startedAt > BOSS_TIMEOUT_MS;
            if (over) {
                destroy(b);
                it.remove();
                continue;
            }
            engageEnemy(b, e, c);
        }
    }

    private void ensureRoster() {
        for (Faction f : fm.all()) {
            if (f.home() == null || (!f.bot && !GUARD_PLAYER_FACTIONS)) continue;
            String key = f.name.toLowerCase(Locale.ROOT);
            int target = COUNT[f.tier().ordinal()];

            int kept = 0;
            for (Iterator<BotData> it = bots.iterator(); it.hasNext(); ) {
                BotData b = it.next();
                if (!b.faction.equals(key)) continue;
                if (kept < target) {
                    kept++;
                } else { // tier dropped: trim surplus bots
                    destroy(b);
                    it.remove();
                }
            }
            for (int i = kept; i < target; i++) {
                bots.add(new BotData(key,
                        NAMES[RNG.nextInt(NAMES.length)] + "_" + (10 + RNG.nextInt(89)),
                        SKINS[RNG.nextInt(SKINS.length)], false, i % 2 == 0));
            }
        }
    }

    // ---------------------------------------------------------------- targeting & movement

    private boolean isAnyPlayerNear(Location center, double range) {
        World w = center.getWorld();
        if (w == null) return false;
        double r2 = range * range;
        for (Player p : w.getPlayers()) {
            if (p.hasMetadata("NPC")) continue; // Citizens NPCs are not real players
            if (p.getLocation().distanceSquared(center) <= r2) return true;
        }
        return false;
    }

    /** Random surface point near center, or null when that chunk is not loaded (avoids sync chunk loads). */
    private Location randomPointNear(Location center, int radius) {
        World w = center.getWorld();
        if (w == null) return null;
        int x = center.getBlockX() + RNG.nextInt(radius * 2 + 1) - radius;
        int z = center.getBlockZ() + RNG.nextInt(radius * 2 + 1) - radius;
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return null;
        int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
        return new Location(w, x + 0.5, y, z + 0.5);
    }

    private LivingEntity findEnemy(Faction myFac, LivingEntity self) {
        LivingEntity best = null;
        double bestSq = SIGHT * SIGHT;
        for (Entity nearby : self.getNearbyEntities(SIGHT, 16, SIGHT)) {
            if (!(nearby instanceof LivingEntity target) || target.isDead() || !target.isValid()) continue;

            boolean hostile = false;
            Faction otherBot = getBotFaction(target);
            if (otherBot != null) {
                hostile = otherBot != myFac && fm.isAtWar(myFac, otherBot);
            } else if (target instanceof Player p && !p.hasMetadata("NPC")) {
                if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                Faction pf = fm.getPlayerFaction(p.getUniqueId());
                if (pf == myFac) continue;
                hostile = (pf != null && fm.isAtWar(myFac, pf)) || hasGrudge(myFac, p.getUniqueId());
            }
            if (!hostile) continue;

            double d = target.getLocation().distanceSquared(self.getLocation());
            if (d < bestSq) {
                bestSq = d;
                best = target;
            }
        }
        return best;
    }

    private void engageEnemy(BotData b, LivingEntity self, LivingEntity target) {
        if (!self.getWorld().equals(target.getWorld())) return;

        boolean npcBot = b.npcId != -1 && hook != null;
        if (npcBot) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null && npc.isSpawned()) {
                boolean sameTarget = target.getUniqueId().equals(b.targetId);
                if (!sameTarget || !npc.getNavigator().isNavigating()) {
                    npc.getNavigator().getLocalParameters().speedModifier(1.25f);
                    npc.getNavigator().setTarget(target, false); // follow only; damage is dealt below
                    b.targetId = target.getUniqueId();
                }
            }
        } else if (self instanceof Mob mob) {
            b.targetId = target.getUniqueId();
            mob.setTarget(target);
            if (mob instanceof PigZombie pz) pz.setAngry(true);
            return; // fallback mobs attack natively using their ATTACK_DAMAGE attribute
        }

        long now = System.currentTimeMillis();
        if (now < b.nextSwingAt) return;
        if (self.getLocation().distanceSquared(target.getLocation()) > ATTACK_RANGE_SQ) return;

        b.nextSwingAt = now + 850L;
        self.swingMainHand();
        target.damage(damageOf(b), self);

        Vector push = target.getLocation().toVector().subtract(self.getLocation().toVector());
        push.setY(0);
        if (push.lengthSquared() > 1.0E-4) {
            push.normalize().multiply(0.35).setY(0.2);
            target.setVelocity(target.getVelocity().add(push));
        }
    }

    private void wander(BotData b, LivingEntity self, Location dest) {
        b.targetId = null;
        if (b.npcId != -1 && hook != null) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null && npc.isSpawned()) {
                npc.getNavigator().getLocalParameters().speedModifier(0.95f);
                npc.getNavigator().setTarget(dest);
            }
        } else if (self instanceof Mob mob) {
            mob.getPathfinder().moveTo(dest, 1.0);
        }
    }

    private double damageOf(BotData b) {
        int i = b.tier != null ? b.tier.ordinal() : 0;
        return DAMAGE[i] * (b.boss ? 1.5 : 1.0);
    }

    // ---------------------------------------------------------------- spawning

    private LivingEntity spawnEntity(BotData b, Location loc) {
        Faction f = fm.get(b.faction);
        WealthTier t = f != null ? f.tier() : WealthTier.POOR;
        b.tier = t;
        int i = t.ordinal();

        String role = b.boss ? "\u00a76\u00a7l[BOSS] " : (b.defender ? "\u00a79[Guard] " : "\u00a7a[Scout] ");
        String label = role + COLOR[i] + "[" + (f != null ? f.name : b.faction) + "] \u00a7f" + b.name;
        LivingEntity living = null;

        if (hook != null) {
            try {
                NPC npc = hook.reg.createNPC(EntityType.PLAYER, label);
                npc.setProtected(false);
                npc.getOrAddTrait(SkinTrait.class).setSkinName(b.skin, true);
                npc.getNavigator().getDefaultParameters().range(110f);
                npc.spawn(loc);
                if (npc.isSpawned() && npc.getEntity() instanceof LivingEntity le) {
                    b.npcId = npc.getId();
                    living = le;
                    Equipment eq = npc.getOrAddTrait(Equipment.class);
                    eq.set(Equipment.EquipmentSlot.HAND, gear(WEAPON[i], SHARP[i], true));
                    eq.set(Equipment.EquipmentSlot.HELMET, gear(ARMOR[i][0], PROT[i], false));
                    eq.set(Equipment.EquipmentSlot.CHESTPLATE, gear(ARMOR[i][1], PROT[i], false));
                    eq.set(Equipment.EquipmentSlot.LEGGINGS, gear(ARMOR[i][2], PROT[i], false));
                    eq.set(Equipment.EquipmentSlot.BOOTS, gear(ARMOR[i][3], PROT[i], false));
                    if (OFFHAND[i] != Material.AIR) {
                        eq.set(Equipment.EquipmentSlot.OFF_HAND, new ItemStack(OFFHAND[i]));
                    }
                } else {
                    npc.destroy(); // spawn failed: do not leak the NPC
                }
            } catch (Exception ex) {
                plugin.getLogger().warning("Citizens bot spawn failed, using fallback: " + ex.getMessage());
            }
        }

        if (living == null) {
            PigZombie pz = loc.getWorld().spawn(loc, PigZombie.class, z -> {
                z.setAdult();
                z.setPersistent(false);          // never saved, so no orphans after a restart
                z.setRemoveWhenFarAway(false);
                z.setCanPickupItems(false);
                z.customName(LegacyComponentSerializer.legacySection().deserialize(label));
                z.setCustomNameVisible(true);
            });
            EntityEquipment eq = pz.getEquipment();
            if (eq != null) {
                eq.setItemInMainHand(gear(WEAPON[i], SHARP[i], true));
                eq.setHelmet(gear(ARMOR[i][0], PROT[i], false));
                eq.setChestplate(gear(ARMOR[i][1], PROT[i], false));
                eq.setLeggings(gear(ARMOR[i][2], PROT[i], false));
                eq.setBoots(gear(ARMOR[i][3], PROT[i], false));
                if (OFFHAND[i] != Material.AIR) eq.setItemInOffHand(new ItemStack(OFFHAND[i]));
            }
            AttributeInstance atk = pz.getAttribute(Attribute.ATTACK_DAMAGE);
            if (atk != null) atk.setBaseValue(damageOf(b));
            b.mobId = pz.getUniqueId();
            living = pz;
        }

        double hp = HEALTH[i] * (b.boss ? 4.0 : 1.0);
        AttributeInstance maxHp = living.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null) {
            maxHp.setBaseValue(hp);
            living.setHealth(Math.min(hp, maxHp.getValue()));
        }
        if (b.boss) {
            AttributeInstance scale = living.getAttribute(Attribute.SCALE);
            if (scale != null) scale.setBaseValue(1.35);
        }

        b.entityId = living.getUniqueId();
        index.put(b.entityId, b);
        return living;
    }

    private ItemStack gear(Material m, int level, boolean weapon) {
        ItemStack is = new ItemStack(m);
        if (level > 0) is.addUnsafeEnchantment(weapon ? Enchantment.SHARPNESS : Enchantment.PROTECTION, level);
        return is;
    }

    // ---------------------------------------------------------------- entity helpers

    private LivingEntity entity(BotData b) {
        if (b.npcId != -1 && hook != null) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null && npc.isSpawned() && npc.getEntity() instanceof LivingEntity npcEntity) {
                return npcEntity;
            }
            return null;
        }
        if (b.mobId != null && Bukkit.getEntity(b.mobId) instanceof LivingEntity mobEntity) return mobEntity;
        return null;
    }

    private void destroy(BotData b) {
        if (b.entityId != null) {
            index.remove(b.entityId);
            b.entityId = null;
        }
        if (b.npcId != -1 && hook != null) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null) npc.destroy();
        }
        b.npcId = -1;
        if (b.mobId != null) {
            Entity e = Bukkit.getEntity(b.mobId);
            if (e != null) e.remove();
            b.mobId = null;
        }
        b.targetId = null;
    }

    // ---------------------------------------------------------------- Citizens isolation

    /** All registry access lives here so the class still loads when Citizens is absent. */
    private static final class CitizensHook {
        final NPCRegistry reg = CitizensAPI.createAnonymousNPCRegistry(new MemoryNPCDataStore());

        void shutdown() {
            reg.deregisterAll();
        }
    }
}
