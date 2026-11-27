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
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;

public class BotManager implements Listener {

    private static final Material[][] ARMOR = {
            {Material.LEATHER_HELMET, Material.LEATHER_CHESTPLATE, Material.LEATHER_LEGGINGS, Material.LEATHER_BOOTS},
            {Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS},
            {Material.DIAMOND_HELMET, Material.DIAMOND_CHESTPLATE, Material.DIAMOND_LEGGINGS, Material.DIAMOND_BOOTS},
            {Material.NETHERITE_HELMET, Material.NETHERITE_CHESTPLATE, Material.NETHERITE_LEGGINGS, Material.NETHERITE_BOOTS}
    };
    private static final Material[] WEAPON = {Material.STONE_SWORD, Material.IRON_SWORD, Material.DIAMOND_SWORD, Material.NETHERITE_SWORD};
    private static final Material[] OFFHAND = {Material.AIR, Material.SHIELD, Material.TOTEM_OF_UNDYING, Material.TOTEM_OF_UNDYING};
    private static final int[] PROT = {0, 1, 2, 4};
    private static final int[] SHARP = {0, 1, 3, 5};
    private static final double[] HEALTH = {20, 26, 34, 44};
    private static final double[] DAMAGE = {5.0, 7.5, 10.5, 14.0};
    private static final int[] COUNT = {4, 7, 12, 16};
    private static final String[] COLOR = {"§7", "§a", "§6", "§d"};
    private static final String[] NAMES = {"Aldric", "Bryn", "Cassian", "Dara", "Edric", "Fenna", "Garrick", "Hale", "Isolde", "Jorund", "Kestrel", "Lyra", "Marek", "Nyx", "Orin", "Soren"};
    private static final String[] SKINS = {"Notch", "jeb_", "Dinnerbone", "Technoblade", "Dream", "Illumina1337", "Fruitberries"};
    private static final Random RNG = new Random();
    private static final class BotData {
        final String faction, name, skin;
        final boolean boss, defender;
        int npcId = -1;
        UUID mobId, challenger;
        WealthTier tier;
        boolean spawned;
        long respawnAt, nextWanderAt, nextSwingAt;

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
    private final Map<String, Map<UUID, Long>> factionGrudges = new HashMap<>();
    private CitizensHook hook;
    private BukkitTask task;
    private int ticks;

    public BotManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (Bukkit.getPluginManager().isPluginEnabled("Citizens")) {
            try { hook = new CitizensHook(); } catch (Throwable ignored) { hook = null; }
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 15L);
    }

    public void stop() {
        if (task != null) task.cancel();
        for (BotData b : bots) destroy(b);
        for (BotData b : bosses.values()) destroy(b);
        bots.clear();
        bosses.clear();
        if (hook != null) hook.shutdown();
    }

    public void aggroFaction(Faction f, Player target, long durationMs) {
        if (f == null || target == null) return;
        factionGrudges.computeIfAbsent(f.name.toLowerCase(Locale.ROOT), k -> new HashMap<>())
                .put(target.getUniqueId(), System.currentTimeMillis() + durationMs);
    }

    private boolean hasGrudge(Faction f, UUID playerId) {
        Map<UUID, Long> map = factionGrudges.get(f.name.toLowerCase(Locale.ROOT));
        if (map == null) return false;
        Long until = map.get(playerId);
        if (until == null || System.currentTimeMillis() > until) { map.remove(playerId); return false; }
        return true;
    }

    @EventHandler
    public void onBotHit(EntityDamageByEntityEvent e) {
        Faction f = getBotFaction(e.getEntity());
        if (f == null) f = getBossFaction(e.getEntity());
        if (f == null) return;
        Player attacker = null;
        if (e.getDamager() instanceof Player p) attacker = p;
        else if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) attacker = p;
        if (attacker != null) aggroFaction(f, attacker, 90_000L);
    }

    @EventHandler
    public void onChestLoot(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null || e.getClickedBlock().getType() != Material.CHEST) return;
        Player p = e.getPlayer();
        Location loc = e.getClickedBlock().getLocation();
        for (Faction f : fm.all()) {
            if (f.home() != null && f.home().getWorld().equals(loc.getWorld()) && f.home().distanceSquared(loc) <= 400) {
                if (fm.getPlayerFaction(p.getUniqueId()) != f) {
                    aggroFaction(f, p, 120_000L);
                    p.sendMessage(Component.text("🚨 ALARM! " + f.name + " defenders spotted you looting their keep!", NamedTextColor.RED));
                }
            }
        }
    }
        public LivingEntity spawnBoss(Faction f, Location loc, Player challenger) {
        removeBoss(f);
        BotData b = new BotData(f.name.toLowerCase(Locale.ROOT), f.leaderName, f.skin, true, true);
        b.challenger = challenger.getUniqueId();
        LivingEntity e = spawnEntity(b, loc);
        if (e == null) { destroy(b); return null; }
        b.spawned = true;
        bosses.put(b.faction, b);
        engageEnemy(b, e, challenger);
        return e;
    }

    public void removeBoss(Faction f) {
        BotData b = bosses.remove(f.name.toLowerCase(Locale.ROOT));
        if (b != null) destroy(b);
    }

    public boolean isBoss(Entity e) { return getBossFaction(e) != null; }
    public boolean isBot(Entity e) { return getBotFaction(e) != null; }

    public Faction getBossFaction(Entity e) {
        for (BotData b : bosses.values()) {
            LivingEntity x = entity(b);
            if (x != null && x.getUniqueId().equals(e.getUniqueId())) return fm.get(b.faction);
        }
        return null;
    }

    public Faction getBotFaction(Entity e) {
        for (BotData b : bots) {
            LivingEntity x = entity(b);
            if (x != null && x.getUniqueId().equals(e.getUniqueId())) return fm.get(b.faction);
        }
        return null;
    }

    public int countBots(Faction f) {
        String key = f.name.toLowerCase(Locale.ROOT);
        int n = 0;
        for (BotData b : bots) if (b.spawned && b.faction.equals(key)) n++;
        return n;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        if (ticks++ % 20 == 0) ensureRoster();

        for (BotData b : new ArrayList<>(bots)) {
            Faction f = fm.get(b.faction);
            if (f == null || f.home() == null) continue;
            LivingEntity e = entity(b);
            if (!isAnyPlayerNear(f.home(), 140.0)) {
                if (b.spawned) { destroy(b); b.spawned = false; }
                continue;
            }
            if (b.spawned && (e == null || e.isDead())) {
                destroy(b);
                b.spawned = false;
                b.respawnAt = now + 45_000L;
            }
            if (!b.spawned && now >= b.respawnAt) {
                e = spawnEntity(b, randomPointNear(f.home(), b.defender ? 8 : 35));
                if (e != null) b.spawned = true;
            }
            if (!b.spawned || e == null) continue;

            LivingEntity enemy = findEnemy(f, e);
            if (enemy != null) engageEnemy(b, e, enemy);
            else if (now >= b.nextWanderAt) {
                b.nextWanderAt = now + 4000L + RNG.nextInt(5000);
                moveTo(b, e, randomPointNear(f.home(), b.defender ? 14 : 95), false);
            }
        }

        for (BotData b : new ArrayList<>(bosses.values())) {
            LivingEntity e = entity(b);
            Player c = b.challenger == null ? null : Bukkit.getPlayer(b.challenger);
            if (e != null && !e.isDead() && c != null && c.isOnline()) engageEnemy(b, e, c);
        }
    }
        private boolean isAnyPlayerNear(Location center, double range) {
        if (center == null || center.getWorld() == null) return false;
        double r2 = range * range;
        for (Player p : center.getWorld().getPlayers()) if (p.getLocation().distanceSquared(center) <= r2) return true;
        return false;
    }

    private Location randomPointNear(Location center, int radius) {
        World w = center.getWorld();
        int x = center.getBlockX() + RNG.nextInt(radius * 2 + 1) - radius;
        int z = center.getBlockZ() + RNG.nextInt(radius * 2 + 1) - radius;
        return new Location(w, x + 0.5, w.getHighestBlockYAt(x, z) + 1, z + 0.5);
    }

    private LivingEntity findEnemy(Faction myFac, LivingEntity self) {
        LivingEntity best = null;
        double bestDist = 28.0;
        for (Entity nearby : self.getNearbyEntities(28, 16, 28)) {
            if (!(nearby instanceof LivingEntity target) || target.isDead()) continue;
            if (target instanceof Player p) {
                if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                Faction pf = fm.getPlayerFaction(p.getUniqueId());
                if ((pf != null && fm.isAtWar(myFac, pf)) || hasGrudge(myFac, p.getUniqueId())) {
                    double d = p.getLocation().distance(self.getLocation());
                    if (d < bestDist) { bestDist = d; best = p; }
                }
            } else {
                Faction otherFac = getBotFaction(target);
                if (otherFac != null && otherFac != myFac && fm.isAtWar(myFac, otherFac)) {
                    double d = target.getLocation().distance(self.getLocation());
                    if (d < bestDist) { bestDist = d; best = target; }
                }
            }
        }
        return best;
    }

    private void engageEnemy(BotData b, LivingEntity self, LivingEntity target) {
        moveTo(b, self, target.getLocation(), true);
        if (hook != null && b.npcId != -1) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null && npc.isSpawned()) npc.getNavigator().setTarget(target, true);
        } else if (self instanceof Mob mob) mob.setTarget(target);

        long now = System.currentTimeMillis();
        if (self.getLocation().distance(target.getLocation()) <= 3.3 && now >= b.nextSwingAt) {
            b.nextSwingAt = now + 850L;
            self.swingMainHand();
            double dmg = DAMAGE[b.tier != null ? b.tier.ordinal() : 0] * (b.boss ? 1.5 : 1.0);
            target.damage(dmg, self);
            Vector kb = target.getLocation().toVector().subtract(self.getLocation().toVector()).normalize().multiply(0.35).setY(0.2);
            target.setVelocity(target.getVelocity().add(kb));
        }
    }

    private void moveTo(BotData b, LivingEntity self, Location dest, boolean sprint) {
        if (hook != null && b.npcId != -1) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null && npc.isSpawned()) {
                npc.getNavigator().getLocalParameters().speedModifier(sprint ? 1.25f : 0.95f);
                npc.getNavigator().setTarget(dest);
                return;
            }
        }
        if (self instanceof Mob mob) mob.getPathfinder().moveTo(dest, sprint ? 1.25 : 1.0);
    }

    private void ensureRoster() {
        for (Faction f : fm.all()) {
            String key = f.name.toLowerCase(Locale.ROOT);
            int targetCount = COUNT[f.tier().ordinal()];
            long existing = bots.stream().filter(b -> b.faction.equals(key)).count();
            for (long i = existing; i < targetCount; i++) {
                bots.add(new BotData(key, NAMES[RNG.nextInt(NAMES.length)] + "_" + (10 + RNG.nextInt(89)),
                        SKINS[RNG.nextInt(SKINS.length)], false, (i % 2 == 0)));
            }
        }
    }

    private LivingEntity spawnEntity(BotData b, Location loc) {
        Faction f = fm.get(b.faction);
        WealthTier t = f != null ? f.tier() : WealthTier.POOR;
        b.tier = t;
        String role = b.boss ? "§6§l[BOSS] " : (b.defender ? "§9[Guard] " : "§a[Scout] ");
        String label = role + COLOR[t.ordinal()] + "[" + (f != null ? f.name : b.faction) + "] §f" + b.name;
        LivingEntity living = null;

        if (hook != null) {
            NPC npc = hook.reg.createNPC(EntityType.PLAYER, label);
            npc.getOrAddTrait(SkinTrait.class).setSkinName(b.skin, true);
            npc.setProtected(false);
            npc.spawn(loc);
            if (npc.isSpawned() && npc.getEntity() instanceof LivingEntity le) {
                b.npcId = npc.getId();
                living = le;
                Equipment eq = npc.getOrAddTrait(Equipment.class);
                int idx = t.ordinal();
                eq.set(Equipment.EquipmentSlot.HAND, gear(WEAPON[idx], SHARP[idx], true));
                eq.set(Equipment.EquipmentSlot.HELMET, gear(ARMOR[idx][0], PROT[idx], false));
                eq.set(Equipment.EquipmentSlot.CHESTPLATE, gear(ARMOR[idx][1], PROT[idx], false));
                eq.set(Equipment.EquipmentSlot.LEGGINGS, gear(ARMOR[idx][2], PROT[idx], false));
                eq.set(Equipment.EquipmentSlot.BOOTS, gear(ARMOR[idx][3], PROT[idx], false));
                if (OFFHAND[idx] != Material.AIR) eq.set(Equipment.EquipmentSlot.OFF_HAND, new ItemStack(OFFHAND[idx]));
            }
        }

        if (living == null) {
            PigZombie pz = loc.getWorld().spawn(loc, PigZombie.class);
            pz.setAdult();
            pz.customName(LegacyComponentSerializer.legacySection().deserialize(label));
            pz.setCustomNameVisible(true);
            EntityEquipment eq = pz.getEquipment();
            int idx = t.ordinal();
            if (eq != null) {
                eq.setItemInMainHand(gear(WEAPON[idx], SHARP[idx], true));
                eq.setHelmet(gear(ARMOR[idx][0], PROT[idx], false));
                eq.setChestplate(gear(ARMOR[idx][1], PROT[idx], false));
                eq.setLeggings(gear(ARMOR[idx][2], PROT[idx], false));
                eq.setBoots(gear(ARMOR[idx][3], PROT[idx], false));
            }
            b.mobId = pz.getUniqueId();
            living = pz;
        }

        double hp = HEALTH[t.ordinal()] * (b.boss ? 4.0 : 1.0);
        AttributeInstance maxHp = living.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null) maxHp.setBaseValue(hp);
        living.setHealth(hp);
        if (b.boss && living.getAttribute(Attribute.SCALE) != null) living.getAttribute(Attribute.SCALE).setBaseValue(1.35);
        return living;
    }

    private ItemStack gear(Material m, int lvl, boolean weapon) {
        ItemStack is = new ItemStack(m);
        if (lvl > 0) is.addUnsafeEnchantment(weapon ? Enchantment.SHARPNESS : Enchantment.PROTECTION, lvl);
        return is;
    }

    private LivingEntity entity(BotData b) {
        if (hook != null && b.npcId != -1) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null && npc.isSpawned() && npc.getEntity() instanceof LivingEntity le) return le;
        }
        if (b.mobId != null && Bukkit.getEntity(b.mobId) instanceof LivingEntity le) return le;
        return null;
    }

    private void destroy(BotData b) {
        if (hook != null && b.npcId != -1) {
            NPC npc = hook.reg.getById(b.npcId);
            if (npc != null) npc.destroy();
            b.npcId = -1;
        }
        if (b.mobId != null) {
            Entity e = Bukkit.getEntity(b.mobId);
            if (e != null) e.remove();
            b.mobId = null;
        }
    }

    private static final class CitizensHook {
        final NPCRegistry reg = CitizensAPI.createAnonymousNPCRegistry(new MemoryNPCDataStore());
        void shutdown() { reg.deregisterAll(); }
    }
}
