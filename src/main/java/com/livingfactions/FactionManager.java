package com.livingfactions;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class FactionManager {

    public enum WealthTier {
        POOR("Poor", NamedTextColor.GRAY, 0, 1.0, 20.0),
        SETTLER("Settler", NamedTextColor.GREEN, 1500, 1.4, 30.0),
        RICH("Rich", NamedTextColor.AQUA, 5000, 1.9, 44.0),
        EMPIRE("Empire", NamedTextColor.GOLD, 15000, 2.6, 60.0);

        public final String display;
        public final NamedTextColor color;
        public final double minTreasury;
        public final double healthScale;
        public final double baseArmor;

        WealthTier(String display, NamedTextColor color, double minTreasury, double healthScale, double baseArmor) {
            this.display = display;
            this.color = color;
            this.minTreasury = minTreasury;
            this.healthScale = healthScale;
            this.baseArmor = baseArmor;
        }

        public static WealthTier from(double treasury) {
            if (treasury >= EMPIRE.minTreasury) return EMPIRE;
            if (treasury >= RICH.minTreasury) return RICH;
            if (treasury >= SETTLER.minTreasury) return SETTLER;
            return POOR;
        }
    }

    public static class Faction {
        public final String name;
        public boolean bot;
        public double treasury;
        public UUID leaderId;
        public String leaderName;
        public String skin;
        public final Set<UUID> members = new HashSet<>();
        public final Set<String> wars = new HashSet<>();
        public final Set<String> claims = new HashSet<>();
        public final Map<Integer, UUID> houseOwners = new HashMap<>();
        public final Map<Integer, String> houseOwnerNames = new HashMap<>();
        public String world;
        public double hx, hy, hz;

        public Faction(String name, boolean bot, double treasury, String leaderName, String skin) {
            this.name = name;
            this.bot = bot;
            this.treasury = treasury;
            this.leaderName = leaderName;
            this.skin = skin;
        }

        public WealthTier tier() { return WealthTier.from(treasury); }
        public boolean isPlayerLed() { return leaderId != null; }

        public Location home() {
            if (world == null) return null;
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, hx, hy, hz);
        }

        public void setHome(Location loc) {
            world = loc.getWorld().getName();
            hx = loc.getX();
            hy = loc.getY();
            hz = loc.getZ();
        }

        public Integer getOwnedPlot(UUID playerId) {
            for (Map.Entry<Integer, UUID> e : houseOwners.entrySet()) {
                if (e.getValue().equals(playerId)) return e.getKey();
            }
            return null;
        }
    }

    private final JavaPlugin plugin;
    private final Map<String, Faction> factions = new LinkedHashMap<>();
    private final Map<UUID, Long> kitCooldowns = new HashMap<>();
    private final File file;
    private BukkitTask economyTask;

    public FactionManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "factions.yml");
    }

    public void start() {
        load();
        if (factions.isEmpty()) {
            seedStarterFactions();
            save();
        } else {
            for (Faction f : factions.values()) BaseBuilder.buildOrUpgradeBase(f);
        }
        economyTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickEconomy, 1200L, 1200L);
    }

    public void stop() {
        if (economyTask != null) economyTask.cancel();
        save();
    }

    private void tickEconomy() {
        for (Faction f : factions.values()) {
            WealthTier before = f.tier();
            double income = switch (before) {
                case POOR -> 45;
                case SETTLER -> 95;
                case RICH -> 220;
                case EMPIRE -> 450;
            };
            f.treasury += income;
            if (f.tier() != before) {
                BaseBuilder.buildOrUpgradeBase(f);
                Bukkit.broadcast(net.kyori.adventure.text.Component.text(
                        f.name + " rose to " + f.tier().display + " tier!", f.tier().color));
            }
            if (f.home() != null) BaseBuilder.refillKeepChests(f);
        }
        save();
    }

    private void seedStarterFactions() {
        World w = Bukkit.getWorlds().get(0);
        Location spawn = w.getSpawnLocation();
        String[][] seeds = {
                {"IronLegion", "420", "CaptainVane", "Notch"},
                {"AshenWardens", "1850", "WardenCael", "Technoblade"},
                {"VerdantPact", "2400", "ElderSylva", "Dream"},
                {"CrimsonHollow", "6200", "LordMalakor", "Sapnap"},
                {"GildedSyndicate", "9100", "BaronAurelius", "Grian"},
                {"StormVanguard", "16800", "HighMarshalKael", "Ph1LzA"},
                {"ObsidianOrder", "22500", "ArchonNyx", "Wemmbu"},
                {"FrostborneClan", "520", "JarlUlfric", "MumboJumbo"}
        };
        for (int i = 0; i < seeds.length; i++) {
            double angle = (Math.PI * 2 / seeds.length) * i;
            double dist = 360 + i * 140; // wide spacing for 129x129 Empire kingdoms
            int x = spawn.getBlockX() + (int) (Math.cos(angle) * dist);
            int z = spawn.getBlockZ() + (int) (Math.sin(angle) * dist);
            int y = w.getHighestBlockYAt(x, z) + 1;

            Faction f = new Faction(seeds[i][0], true, Double.parseDouble(seeds[i][1]), seeds[i][2], seeds[i][3]);
            Location home = new Location(w, x + 0.5, y, z + 0.5);
            f.setHome(home);
            claimArea(f, home, 2);
            factions.put(f.name.toLowerCase(Locale.ROOT), f);
            BaseBuilder.buildOrUpgradeBase(f);
        }
    }

    public void claimArea(Faction f, Location center, int radiusChunks) {
        Chunk c = center.getChunk();
        for (int dx = -radiusChunks; dx <= radiusChunks; dx++) {
            for (int dz = -radiusChunks; dz <= radiusChunks; dz++) {
                f.claims.add(chunkKey(center.getWorld().getName(), c.getX() + dx, c.getZ() + dz));
            }
        }
    }

    public static String chunkKey(String world, int cx, int cz) { return world + ":" + cx + ":" + cz; }

    public Faction get(String name) { return name == null ? null : factions.get(name.toLowerCase(Locale.ROOT)); }
    public Collection<Faction> all() { return factions.values(); }

    public Faction getPlayerFaction(UUID playerId) {
        for (Faction f : factions.values()) if (f.members.contains(playerId)) return f;
        return null;
    }

    public Faction getFactionAt(Location loc) {
        if (loc == null || loc.getWorld() == null) return null;
        String key = chunkKey(loc.getWorld().getName(), loc.getChunk().getX(), loc.getChunk().getZ());
        for (Faction f : factions.values()) if (f.claims.contains(key)) return f;
        return null;
    }

    public String create(Player p, String name) {
        if (getPlayerFaction(p.getUniqueId()) != null) return "Leave your current faction first.";
        if (!name.matches("[A-Za-z0-9_]{3,16}")) return "Name must be 3-16 letters/numbers/underscores.";
        if (get(name) != null) return "A faction with that name already exists.";

        Faction f = new Faction(name, false, 500, p.getName(), p.getName());
        f.leaderId = p.getUniqueId();
        f.members.add(p.getUniqueId());
        f.setHome(p.getLocation());
        claimArea(f, p.getLocation(), 1);
        factions.put(name.toLowerCase(Locale.ROOT), f);
        BaseBuilder.buildOrUpgradeBase(f);
        save();
        return null;
    }

    public String join(Player p, String name) {
        if (getPlayerFaction(p.getUniqueId()) != null) return "You are already in a faction. Use /lf leave first.";
        Faction f = get(name);
        if (f == null) return "Faction '" + name + "' not found.";
        f.members.add(p.getUniqueId());
        save();
        return null;
    }

    public String leave(Player p) {
        Faction f = getPlayerFaction(p.getUniqueId());
        if (f == null) return "You are not in a faction.";
        f.members.remove(p.getUniqueId());
        if (p.getUniqueId().equals(f.leaderId)) {
            if (f.members.isEmpty()) {
                f.leaderId = null;
                f.bot = true;
                f.leaderName = "AI_" + f.name;
            } else {
                UUID next = f.members.iterator().next();
                f.leaderId = next;
                f.leaderName = Optional.ofNullable(Bukkit.getOfflinePlayer(next).getName()).orElse("Leader");
            }
        }
        save();
        return null;
    }

    public void setLeader(Faction f, Player newLeader) {
        f.members.add(newLeader.getUniqueId());
        f.leaderId = newLeader.getUniqueId();
        f.leaderName = newLeader.getName();
        f.skin = newLeader.getName();
        f.bot = false;
        save();
    }

    public void setHouseOwner(Faction f, int plotIndex, Player owner) {
        f.houseOwners.put(plotIndex, owner.getUniqueId());
        f.houseOwnerNames.put(plotIndex, owner.getName());
        save();
    }

    public long getKitCooldownRemainingSec(UUID playerId) {
        long until = kitCooldowns.getOrDefault(playerId, 0L);
        long rem = until - System.currentTimeMillis();
        return rem > 0 ? (rem / 1000L) + 1L : 0L;
    }

    public void markKitClaimed(UUID playerId) {
        kitCooldowns.put(playerId, System.currentTimeMillis() + 10 * 60 * 1000L);
    }

    public String claim(Faction f, Location loc) {
        Faction owner = getFactionAt(loc);
        if (owner == f) return "Already claimed by your faction.";
        if (owner != null && !isAtWar(f, owner)) return "Claimed by " + owner.name + " (declare war first!).";
        if (owner != null) owner.claims.remove(chunkKey(loc.getWorld().getName(), loc.getChunk().getX(), loc.getChunk().getZ()));
        f.claims.add(chunkKey(loc.getWorld().getName(), loc.getChunk().getX(), loc.getChunk().getZ()));
        save();
        return null;
    }

    public String declareWar(Faction a, Faction b) {
        if (a == b) return "Cannot declare war on yourself.";
        if (isAtWar(a, b)) return "Already at war with " + b.name + ".";
        a.wars.add(b.name);
        b.wars.add(a.name);
        save();
        return null;
    }

    public void makePeace(Faction a, Faction b) {
        a.wars.remove(b.name);
        b.wars.remove(a.name);
        save();
    }

    public boolean isAtWar(Faction a, Faction b) {
        return a != null && b != null && a.wars.contains(b.name);
    }

    public double lootTreasury(Faction winner, Faction loser, double pct) {
        double amount = Math.min(loser.treasury, Math.max(50, loser.treasury * pct));
        loser.treasury = Math.max(0, loser.treasury - amount);
        winner.treasury += amount;
        save();
        return amount;
    }

    public void save() {
        if (!plugin.getDataFolder().exists()) plugin.getDataFolder().mkdirs();
        YamlConfiguration cfg = new YamlConfiguration();
        for (Faction f : factions.values()) {
            String p = "factions." + f.name + ".";
            cfg.set(p + "bot", f.bot);
            cfg.set(p + "treasury", f.treasury);
            cfg.set(p + "leaderId", f.leaderId == null ? null : f.leaderId.toString());
            cfg.set(p + "leaderName", f.leaderName);
            cfg.set(p + "skin", f.skin);
            cfg.set(p + "world", f.world);
            cfg.set(p + "hx", f.hx); cfg.set(p + "hy", f.hy); cfg.set(p + "hz", f.hz);
            List<String> mems = new ArrayList<>();
            for (UUID u : f.members) mems.add(u.toString());
            cfg.set(p + "members", mems);
            cfg.set(p + "wars", new ArrayList<>(f.wars));
            cfg.set(p + "claims", new ArrayList<>(f.claims));
            for (Map.Entry<Integer, UUID> h : f.houseOwners.entrySet()) {
                cfg.set(p + "houses." + h.getKey() + ".uuid", h.getValue().toString());
                cfg.set(p + "houses." + h.getKey() + ".name", f.houseOwnerNames.getOrDefault(h.getKey(), "Player"));
            }
        }
        try { cfg.save(file); } catch (IOException e) { plugin.getLogger().warning("Failed to save factions.yml: " + e.getMessage()); }
    }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sec = cfg.getConfigurationSection("factions");
        if (sec == null) return;
        for (String name : sec.getKeys(false)) {
            String p = "factions." + name + ".";
            Faction f = new Faction(name, cfg.getBoolean(p + "bot", true), cfg.getDouble(p + "treasury", 500),
                    cfg.getString(p + "leaderName", "Boss"), cfg.getString(p + "skin", "Steve"));
            String lid = cfg.getString(p + "leaderId");
            if (lid != null) f.leaderId = UUID.fromString(lid);
            f.world = cfg.getString(p + "world");
            f.hx = cfg.getDouble(p + "hx"); f.hy = cfg.getDouble(p + "hy"); f.hz = cfg.getDouble(p + "hz");
            for (String m : cfg.getStringList(p + "members")) f.members.add(UUID.fromString(m));
            f.wars.addAll(cfg.getStringList(p + "wars"));
            f.claims.addAll(cfg.getStringList(p + "claims"));
            ConfigurationSection houses = cfg.getConfigurationSection(p + "houses");
            if (houses != null) {
                for (String slotKey : houses.getKeys(false)) {
                    try {
                        int slot = Integer.parseInt(slotKey);
                        String uid = houses.getString(slotKey + ".uuid");
                        if (uid != null) {
                            f.houseOwners.put(slot, UUID.fromString(uid));
                            f.houseOwnerNames.put(slot, houses.getString(slotKey + ".name", "Player"));
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
            factions.put(name.toLowerCase(Locale.ROOT), f);
        }
    }
}
