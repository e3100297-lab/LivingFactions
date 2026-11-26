package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.MemoryNPCDataStore;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.npc.NPCRegistry;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.SkinTrait;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PigZombie;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Spawns and controls faction bots. Uses Citizens PLAYER NPCs when Citizens is present,
 * otherwise falls back to vanilla zombified piglins.
 */
public class BotManager {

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
    private static final int[] PROT = {0, 0, 2, 4};
    private static final int[] SHARP = {0, 0, 2, 5};
    private static final double[] HEALTH = {20, 24, 30, 40};
    private static final int[] COUNT = {2, 3, 5, 7};
    private static final String[] COLOR = {"\u00a77", "\u00a7a", "\u00a76", "\u00a7d"};

    private static final String[] NAMES = {"Aldric", "Bryn", "Cassian", "Dara", "Edric", "Fenna",
            "Garrick", "Hale", "Isolde", "Jorund", "Kestrel", "Lyra"};
    private static final String[] SKINS = {"Notch", "jeb_", "Dinnerbone", "Grumm", "Searge", "Technoblade"};

    private static final long RESPAWN_MS = 300_000L;
    private static final double SIGHT = 24.0;
    private static final Random RNG = new Random();

    private static final class BotData {
        final String faction;   // lowercase faction key
        final String name;
        final String skin;
        final boolean boss;
        int npcId = -1;
        UUID mobId;
        UUID challenger;
        UUID targetId;
        WealthTier tier;
        boolean spawned;
        boolean spawning;
        long respawnAt;

        BotData(String faction, String name, String skin, boolean boss) {
            this.faction = faction;
            this.name = name;
            this.skin = skin == null ? "Notch" : skin;
            this.boss = boss;
        }
    }

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private final List<BotData> bots = new ArrayList<>();
    private final Map<String, BotData> bosses = new HashMap<>();
    private CitizensHook hook;
    private BukkitTask task;
    private int ticks;

    public BotManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() {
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
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 100L, 40L);
    }

    public void stop() {
        if (task != null) task.cancel();
        for (BotData b : bots) destroy(b);
        for (BotData b : bosses.values()) destroy(b);
        bots.clear();
        bosses.clear();
        if (hook != null) hook.shutdown();
    }

    // ---------------------------------------------------------------- public API

    /** Spawns the faction's boss leader for a coup duel. @return the boss entity, or null on failure. */
    public LivingEntity spawnBoss(Faction f, Location loc, Player challenger) {
        removeBoss(f);
        BotData b = new BotData(f.name.toLowerCase(Locale.ROOT), f.leaderName, f.skin, true);
        b.challenger = challenger.getUniqueId();
        LivingEntity e = spawnEntity(b, loc);
        if (e == null) {
            destroy(b);
            return null;
        }
        b.spawned = true;
        bosses.put(b.faction, b);
        attack(b, e, challenger);
        return e;
    }

    public void removeBoss(Faction f) {
        BotData b = bosses.remove(f.name.toLowerCase(Locale.ROOT));
        if (b != null) destroy(b);
    }

    public boolean isBoss(Entity e) {
        return getBossFaction(e) != null;
    }

    public Faction getBossFaction(Entity e) {
        UUID id = e.getUniqueId();
        for (BotData b : bosses.values()) {
            LivingEntity x = entity(b);
            if (x != null && x.getUniqueId().equals(id)) return fm.get(b.faction);
        }
        return null;
    }

    public boolean isBot(Entity e) {
        return getBotFaction(e) != null;
    }

    public Faction getBotFaction(Entity e) {
        BotData d = dataOf(e);
        return d == null ? null : fm.get(d.faction);
    }

    /** Number of currently alive regular bots of a faction. */
    public int countBots(Faction f) {
        String key = f.name.toLowerCase(Locale.ROOT);
        int n = 0;
        for (BotData b : bots) if (b.spawned && b.faction.equals(key)) n++;
        return n;
    }

    // ---------------------------------------------------------------- main loop

    private void tick() {
        long now = System.currentTimeMillis();
        if (ticks++ % 15 == 0) ensureBots();

        Iterator<BotData> it = bots.iterator();
        while (it.hasNext()) {
            BotData b = it.next();
            Faction f = fm.get(b.faction);
            if (f == null || f.home() == null) {
                destroy(b);
                it.remove();
                continue;
            }
            LivingEntity e = entity(b);
            if (b.spawned && e == null) {
                b.spawned = false;
                b.respawnAt = now + RESPAWN_MS;
            }
            if (!b.spawned) {
                if (!b.spawning && now >= b.respawnAt) spawnAsync(b, f);
                continue;
            }
            WealthTier t = f.tier();
            if (t != b.tier) {
                b.tier = t;
                rename(b, label(b, t));
                equip(b, e, t, false);
            }
            LivingEntity enemy = findEnemy(f, e);
            if (enemy != null) attack(b, e, enemy);
            else patrol(b, e, f);
        }

        Iterator<BotData> bi = bosses.values().iterator();
        while (bi.hasNext()) {
            BotData b = bi.next();
            LivingEntity e = entity(b);
            Player c = b.challenger == null ? null : Bukkit.getPlayer(b.challenger);
            if (e == null || c == null || c.isDead() || !c.getWorld().equals(e.getWorld())) {
                destroy(b);
                bi.remove();
                continue;
            }
            attack(b, e, c);
        }
    }

    private void ensureBots() {
        for (Faction f : fm.all()) {
            if (!f.bot || f.home() == null) continue;
            String key = f.name.toLowerCase(Locale.ROOT);
            int have = 0;
            for (BotData b : bots) if (b.faction.equals(key)) have++;
            int want = COUNT[f.tier().ordinal()];
            for (int i = have; i < want; i++) {
                String name = NAMES[Math.floorMod(key.hashCode() + i * 5, NAMES.length)];
                String skin = SKINS[Math.floorMod(key.hashCode() + i, SKINS.length)];
                bots.add(new BotData(key, name, skin, false));
            }
        }
    }

    // ---------------------------------------------------------------- spawning

    private void spawnAsync(BotData b, Faction f) {
        Location home = f.home();
        if (home == null) return;
        final World w = home.getWorld();
        final int x = home.getBlockX() + RNG.nextInt(13) - 6;
        final int z = home.getBlockZ() + RNG.nextInt(13) - 6;
        b.spawning = true;
        w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> {
            try {
                Location l = new Location(w, x + 0.5, w.getHighestBlockYAt(x, z) + 1, z + 0.5);
                LivingEntity e = spawnEntity(b, l);
                if (e != null) b.spawned = true;
                else b.respawnAt = System.currentTimeMillis() + 30_000L;
            } finally {
                b.spawning = false;
            }
        });
    }

    private LivingEntity spawnEntity(BotData b, Location l) {
        try {
            Faction f = fm.get(b.faction);
            WealthTier t = f == null ? WealthTier.POOR : f.tier();
            final String label = label(b, t);
            LivingEntity e;
            if (hook != null) {
                if (b.npcId < 0) b.npcId = hook.create(label, b.skin);
                else hook.rename(b.npcId, label);
                if (!hook.spawn(b.npcId, l)) return null;
                e = hook.entity(b.npcId);
            } else {
                e = l.getWorld().spawn(l, PigZombie.class, z -> {
                    z.setAdult();
                    z.setPersistent(false);
                    z.setRemoveWhenFarAway(false);
                    z.setCanPickupItems(false);
                    z.customName(LegacyComponentSerializer.legacySection().deserialize(label));
                    z.setCustomNameVisible(true);
                });
                b.mobId = e.getUniqueId();
            }
            if (e == null) return null;
            b.tier = t;
            equip(b, e, t, true);
            return e;
        } catch (Exception ex) {
            plugin.getLogger().warning("Failed to spawn bot " + b.name + ": " + ex.getMessage());
            return null;
        }
    }

    private String label(BotData b, WealthTier t) {
        return b.boss ? "\u00a7c\u00a7l" + b.name : COLOR[t.ordinal()] + b.name;
    }

    private void rename(BotData b, String label) {
        if (b.npcId >= 0 && hook != null) {
            hook.rename(b.npcId, label);
        } else if (b.mobId != null) {
            Entity en = Bukkit.getEntity(b.mobId);
            if (en != null) en.customName(LegacyComponentSerializer.legacySection().deserialize(label));
        }
    }

    // ---------------------------------------------------------------- gear

    private ItemStack[] gear(int i) {
        ItemStack[] g = new ItemStack[6];
        for (int s = 0; s < 4; s++) {
            g[s] = new ItemStack(ARMOR[i][s]);
            if (PROT[i] > 0) g[s].addUnsafeEnchantment(Enchantment.PROTECTION, PROT[i]);
        }
        g[4] = new ItemStack(WEAPON[i]);
        if (SHARP[i] > 0) g[4].addUnsafeEnchantment(Enchantment.SHARPNESS, SHARP[i]);
        g[5] = new ItemStack(OFFHAND[i]);
        return g;
    }

    private void equip(BotData b, LivingEntity e, WealthTier t, boolean heal) {
        int i = b.boss ? 3 : t.ordinal();
        ItemStack[] g = gear(i);
        if (b.npcId >= 0 && hook != null) {
            hook.equip(b.npcId, g);
        } else {
            EntityEquipment eq = e.getEquipment();
            if (eq != null) {
                eq.setHelmet(g[0]);
                eq.setChestplate(g[1]);
                eq.setLeggings(g[2]);
                eq.setBoots(g[3]);
                eq.setItemInMainHand(g[4]);
                eq.setItemInOffHand(g[5]);
            }
        }
        double hp = b.boss ? 100.0 : HEALTH[i];
        AttributeInstance ai = e.getAttribute(Attribute.MAX_HEALTH);
        if (ai != null) {
            ai.setBaseValue(hp);
            if (heal) e.setHealth(hp);
        }
    }

    // ---------------------------------------------------------------- behaviour

    private LivingEntity findEnemy(Faction f, LivingEntity e) {
        if (f.wars.isEmpty()) return null;
        for (Entity n : e.getNearbyEntities(SIGHT, SIGHT / 2, SIGHT)) {
            if (!(n instanceof LivingEntity le) || n.equals(e) || le.isDead()) continue;
            if (le instanceof Player p
                    && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) continue;
            Faction other = factionOf(le);
            if (other != null && other != f && fm.isAtWar(f, other)) return le;
        }
        return null;
    }

    private Faction factionOf(Entity en) {
        BotData d = dataOf(en);
        if (d != null) return fm.get(d.faction);
        if (en instanceof Player p && (hook == null || !hook.isNpc(p))) {
            return fm.getPlayerFaction(p.getUniqueId());
        }
        return null;
    }

    private BotData dataOf(Entity en) {
        UUID id = en.getUniqueId();
        for (BotData b : bots) {
            LivingEntity x = entity(b);
            if (x != null && x.getUniqueId().equals(id)) return b;
        }
        for (BotData b : bosses.values()) {
            LivingEntity x = entity(b);
            if (x != null && x.getUniqueId().equals(id)) return b;
        }
        return null;
    }

    private void attack(BotData b, LivingEntity e, LivingEntity target) {
        if (b.npcId >= 0 && hook != null) {
            if (target.getUniqueId().equals(b.targetId) && hook.navigating(b.npcId)) return;
            b.targetId = target.getUniqueId();
            hook.attack(b.npcId, target);
        } else if (e instanceof Mob m) {
            b.targetId = target.getUniqueId();
            m.setTarget(target);
        }
    }

    private void patrol(BotData b, LivingEntity e, Faction f) {
        b.targetId = null;
        if (moving(b, e) || RNG.nextInt(3) != 0) return;
        Location home = f.home();
        if (home == null || !home.getWorld().equals(e.getWorld())) return;
        double angle = RNG.nextDouble() * Math.PI * 2;
        double dist = 6 + RNG.nextDouble() * 14;
        double x = home.getX() + Math.cos(angle) * dist;
        double z = home.getZ() + Math.sin(angle) * dist;
        Location l = new Location(home.getWorld(), x, home.getWorld().getHighestBlockYAt((int) x, (int) z) + 1, z);
        if (b.npcId >= 0 && hook != null) hook.walk(b.npcId, l);
        else if (e instanceof Mob m) m.getPathfinder().moveTo(l);
    }

    private boolean moving(BotData b, LivingEntity e) {
        if (b.npcId >= 0 && hook != null) return hook.navigating(b.npcId);
        return e instanceof Mob m && m.getPathfinder().getCurrentPath() != null;
    }

    // ---------------------------------------------------------------- helpers

    private LivingEntity entity(BotData b) {
        LivingEntity e;
        if (b.npcId >= 0 && hook != null) e = hook.entity(b.npcId);
        else if (b.mobId != null && Bukkit.getEntity(b.mobId) instanceof LivingEntity le) e = le;
        else e = null;
        return e != null && e.isValid() && !e.isDead() ? e : null;
    }

    private void destroy(BotData b) {
        if (b.npcId >= 0 && hook != null) {
            hook.destroy(b.npcId);
        } else if (b.mobId != null) {
            Entity en = Bukkit.getEntity(b.mobId);
            if (en != null) en.remove();
        }
        b.spawned = false;
    }

    // ---------------------------------------------------------------- Citizens isolation

    /** All Citizens API usage lives here so the plugin still loads when Citizens is absent. */
    private static final class CitizensHook {
        private final NPCRegistry registry = CitizensAPI.createAnonymousNPCRegistry(new MemoryNPCDataStore());

        private NPC npc(int id) {
            return registry.getById(id);
        }

        int create(String name, String skin) {
            NPC n = registry.createNPC(EntityType.PLAYER, name);
            n.setProtected(false);
            n.getOrAddTrait(SkinTrait.class).setSkinName(skin);
            return n.getId();
        }

        boolean spawn(int id, Location l) {
            NPC n = npc(id);
            return n != null && (n.isSpawned() || n.spawn(l));
        }

        LivingEntity entity(int id) {
            NPC n = npc(id);
            if (n == null || !n.isSpawned()) return null;
            return n.getEntity() instanceof LivingEntity le ? le : null;
        }

        void rename(int id, String name) {
            NPC n = npc(id);
            if (n != null) n.setName(name);
        }

        void equip(int id, ItemStack[] g) {
            NPC n = npc(id);
            if (n == null) return;
            Equipment eq = n.getOrAddTrait(Equipment.class);
            eq.set(Equipment.EquipmentSlot.HELMET, g[0]);
            eq.set(Equipment.EquipmentSlot.CHESTPLATE, g[1]);
            eq.set(Equipment.EquipmentSlot.LEGGINGS, g[2]);
            eq.set(Equipment.EquipmentSlot.BOOTS, g[3]);
            eq.set(Equipment.EquipmentSlot.HAND, g[4]);
            eq.set(Equipment.EquipmentSlot.OFF_HAND, g[5]);
        }

        void walk(int id, Location l) {
            NPC n = npc(id);
            if (n != null && n.isSpawned()) n.getNavigator().setTarget(l);
        }

        boolean navigating(int id) {
            NPC n = npc(id);
            return n != null && n.isSpawned() && n.getNavigator().isNavigating();
        }

        void attack(int id, LivingEntity target) {
            NPC n = npc(id);
            if (n != null && n.isSpawned()) n.getNavigator().setTarget(target, true);
        }

        void destroy(int id) {
            NPC n = npc(id);
            if (n != null) n.destroy();
        }

        boolean isNpc(Entity e) {
            return registry.isNPC(e);
        }

        void shutdown() {
            registry.deregisterAll();
        }
    }
        }
