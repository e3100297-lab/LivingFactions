package com.livingfactions;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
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
import java.util.regex.Pattern;

/** Owns all faction data: creation, membership, wealth, wars, claims and factions.yml persistence. */
public class FactionManager {

    public enum WealthTier {
        POOR("Poor", NamedTextColor.GRAY, 0, 15),
        SETTLER("Settler", NamedTextColor.GREEN, 1000, 40),
        RICH("Rich", NamedTextColor.GOLD, 5000, 100),
        EMPIRE("Empire", NamedTextColor.LIGHT_PURPLE, 20000, 250);

        public final String display;
        public final NamedTextColor color;
        public final double threshold;
        public final double income;

        WealthTier(String display, NamedTextColor color, double threshold, double income) {
            this.display = display;
            this.color = color;
            this.threshold = threshold;
            this.income = income;
        }

        public static WealthTier of(double wealth) {
            WealthTier result = POOR;
            for (WealthTier t : values()) if (wealth >= t.threshold) result = t;
            return result;
        }
    }

    public static class Faction {
        public final String name;
        public final boolean bot;
        public double treasury;
        public UUID leaderId;          // null while an AI boss leads the faction
        public String leaderName;      // display name of the current leader (player or AI boss)
        public String skin;            // skin name used for bot members
        public final Set<UUID> members = new LinkedHashSet<>();
        public final Set<String> wars = new LinkedHashSet<>();   // lowercase names of enemy factions
        public final Set<String> claims = new LinkedHashSet<>(); // "world:chunkX:chunkZ"
        public String world;
        public double hx, hy, hz;

        public Faction(String name, boolean bot) {
            this.name = name;
            this.bot = bot;
        }

        public WealthTier tier() {
            return WealthTier.of(treasury);
        }

        public boolean isPlayerLed() {
            return leaderId != null;
        }

        public Location home() {
            World w = world == null ? null : Bukkit.getWorld(world);
            return w == null ? null : new Location(w, hx, hy, hz);
        }

        public void setHome(Location l) {
            world = l.getWorld().getName();
            hx = l.getX();
            hy = l.getY();
            hz = l.getZ();
        }
    }

    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final String[][] STARTERS = {
            {"IronLegion", "Commander_Voss", "1200"},
            {"AshenWardens", "Warden_Kael", "400"},
            {"VerdantPact", "Elder_Sylva", "6500"},
            {"CrimsonHollow", "Bloodhand_Rook", "2500"},
            {"GildedSyndicate", "Magnate_Aurelius", "22000"}
    };

    private final JavaPlugin plugin;
    private final File file;
    private final Map<String, Faction> factions = new LinkedHashMap<>();
    private final Map<UUID, String> playerIndex = new HashMap<>();
    private BukkitTask incomeTask;

    public FactionManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "factions.yml");
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() {
        load();
        if (factions.isEmpty()) seedStarterFactions();
        incomeTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickIncome, 1200L, 1200L);
    }

    public void stop() {
        if (incomeTask != null) incomeTask.cancel();
        save();
    }

    private void tickIncome() {
        for (Faction f : factions.values()) {
            double gain = f.tier().income + f.members.size() * 5.0;
            if (f.bot) gain += new Random().nextInt(20);
            f.treasury += gain;
        }
        save();
    }

    // ---------------------------------------------------------------- queries

    public Collection<Faction> all() {
        return Collections.unmodifiableCollection(factions.values());
    }

    public Faction get(String name) {
        return name == null ? null : factions.get(name.toLowerCase(Locale.ROOT));
    }

    public Faction getPlayerFaction(UUID id) {
        String key = playerIndex.get(id);
        return key == null ? null : factions.get(key);
    }

    public boolean isAtWar(Faction a, Faction b) {
        return a != null && b != null && a.wars.contains(b.name.toLowerCase(Locale.ROOT));
    }

    // ---------------------------------------------------------------- membership

    /** @return null on success, otherwise an error message. */
    public String create(Player p, String name) {
        if (!NAME_PATTERN.matcher(name).matches()) return "Names must be 3-16 letters, numbers or underscores.";
        if (get(name) != null) return "A faction with that name already exists.";
        if (getPlayerFaction(p.getUniqueId()) != null) return "Leave your current faction first.";
        Faction f = new Faction(name, false);
        f.treasury = 500;
        f.leaderId = p.getUniqueId();
        f.leaderName = p.getName();
        f.skin = p.getName();
        f.members.add(p.getUniqueId());
        f.setHome(p.getLocation());
        factions.put(name.toLowerCase(Locale.ROOT), f);
        playerIndex.put(p.getUniqueId(), name.toLowerCase(Locale.ROOT));
        save();
        return null;
    }

    public String join(Player p, String name) {
        Faction f = get(name);
        if (f == null) return "No faction named '" + name + "'.";
        if (getPlayerFaction(p.getUniqueId()) != null) return "Leave your current faction first.";
        f.members.add(p.getUniqueId());
        playerIndex.put(p.getUniqueId(), f.name.toLowerCase(Locale.ROOT));
        save();
        return null;
    }

    public String leave(Player p) {
        Faction f = getPlayerFaction(p.getUniqueId());
        if (f == null) return "You are not in a faction.";
        removeMember(f, p.getUniqueId());
        save();
        return null;
    }

    private void removeMember(Faction f, UUID id) {
        f.members.remove(id);
        playerIndex.remove(id);
        if (!id.equals(f.leaderId)) return;
        Iterator<UUID> it = f.members.iterator();
        if (it.hasNext()) {
            UUID next = it.next();
            f.leaderId = next;
            String n = Bukkit.getOfflinePlayer(next).getName();
            f.leaderName = n == null ? "Unknown" : n;
        } else if (f.bot) {
            f.leaderId = null; // AI faction reverts to its boss
            f.leaderName = defaultBossName(f.name);
        } else {
            disband(f);
        }
    }

    public void disband(Faction f) {
        String key = f.name.toLowerCase(Locale.ROOT);
        factions.remove(key);
        for (UUID id : new ArrayList<>(f.members)) playerIndex.remove(id);
        for (Faction other : factions.values()) other.wars.remove(key);
        save();
    }

    /** Makes the player leader of the faction (used after a successful coup). */
    public void setLeader(Faction f, Player p) {
        Faction current = getPlayerFaction(p.getUniqueId());
        if (current != null && current != f) removeMember(current, p.getUniqueId());
        f.members.add(p.getUniqueId());
        playerIndex.put(p.getUniqueId(), f.name.toLowerCase(Locale.ROOT));
        f.leaderId = p.getUniqueId();
        f.leaderName = p.getName();
        save();
    }

    private String defaultBossName(String factionName) {
        for (String[] s : STARTERS) if (s[0].equalsIgnoreCase(factionName)) return s[1];
        return "Boss_" + factionName;
    }

    // ---------------------------------------------------------------- wealth, war, claims

    public void addWealth(Faction f, double amount) {
        f.treasury = Math.max(0, f.treasury + amount);
    }

    /** Moves a fraction (0-1) of the loser's treasury to the winner. @return the amount transferred. */
    public double lootTreasury(Faction winner, Faction loser, double fraction) {
        double amount = Math.floor(loser.treasury * Math.max(0, Math.min(1, fraction)));
        loser.treasury -= amount;
        winner.treasury += amount;
        save();
        return amount;
    }

    public String declareWar(Faction a, Faction b) {
        if (a == b) return "You cannot declare war on yourself.";
        if (isAtWar(a, b)) return "Already at war with " + b.name + ".";
        a.wars.add(b.name.toLowerCase(Locale.ROOT));
        b.wars.add(a.name.toLowerCase(Locale.ROOT));
        save();
        return null;
    }

    public void makePeace(Faction a, Faction b) {
        a.wars.remove(b.name.toLowerCase(Locale.ROOT));
        b.wars.remove(a.name.toLowerCase(Locale.ROOT));
        save();
    }

    public static String claimKey(Location l) {
        return l.getWorld().getName() + ":" + l.getChunk().getX() + ":" + l.getChunk().getZ();
    }

    public Faction getClaimOwner(Location l) {
        String key = claimKey(l);
        for (Faction f : factions.values()) if (f.claims.contains(key)) return f;
        return null;
    }

    public String claim(Faction f, Location l) {
        if (getClaimOwner(l) != null) return "That chunk is already claimed.";
        f.claims.add(claimKey(l));
        save();
        return null;
    }

    // ---------------------------------------------------------------- starter AI factions

    private void seedStarterFactions() {
        World w = Bukkit.getWorlds().get(0);
        Location spawn = w.getSpawnLocation();
        Random rnd = new Random();
        for (int i = 0; i < STARTERS.length; i++) {
            double angle = (2 * Math.PI / STARTERS.length) * i + rnd.nextDouble() * 0.5;
            double dist = 600 + rnd.nextInt(1200);
            int x = (int) (spawn.getX() + Math.cos(angle) * dist);
            int z = (int) (spawn.getZ() + Math.sin(angle) * dist);
            int y = w.getHighestBlockYAt(x, z) + 1;

            Faction f = new Faction(STARTERS[i][0], true);
            f.leaderName = STARTERS[i][1];
            f.skin = STARTERS[i][1];
            f.treasury = Double.parseDouble(STARTERS[i][2]);
            f.world = w.getName();
            f.hx = x + 0.5;
            f.hy = y;
            f.hz = z + 0.5;
            factions.put(f.name.toLowerCase(Locale.ROOT), f);
        }
        save();
        plugin.getLogger().info("Seeded " + STARTERS.length + " starter AI factions.");
    }

    // ---------------------------------------------------------------- persistence

    public void save() {
        YamlConfiguration yml = new YamlConfiguration();
        for (Faction f : factions.values()) {
            String p = "factions." + f.name + ".";
            yml.set(p + "bot", f.bot);
            yml.set(p + "treasury", f.treasury);
            yml.set(p + "leader-id", f.leaderId == null ? null : f.leaderId.toString());
            yml.set(p + "leader-name", f.leaderName);
            yml.set(p + "skin", f.skin);
            List<String> ids = new ArrayList<>();
            for (UUID id : f.members) ids.add(id.toString());
            yml.set(p + "members", ids);
            yml.set(p + "wars", new ArrayList<>(f.wars));
            yml.set(p + "claims", new ArrayList<>(f.claims));
            yml.set(p + "home.world", f.world);
            yml.set(p + "home.x", f.hx);
            yml.set(p + "home.y", f.hy);
            yml.set(p + "home.z", f.hz);
        }
        try {
            if (!plugin.getDataFolder().exists()) plugin.getDataFolder().mkdirs();
            yml.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save factions.yml: " + e.getMessage());
        }
    }

    private void load() {
        factions.clear();
        playerIndex.clear();
        if (!file.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = yml.getConfigurationSection("factions");
        if (root == null) return;
        for (String name : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(name);
            if (s == null) continue;
            Faction f = new Faction(name, s.getBoolean("bot"));
            f.treasury = s.getDouble("treasury");
            String leader = s.getString("leader-id");
            if (leader != null) {
                try {
                    f.leaderId = UUID.fromString(leader);
                } catch (IllegalArgumentException ignored) {
                    f.leaderId = null;
                }
            }
            f.leaderName = s.getString("leader-name", defaultBossName(name));
            f.skin = s.getString("skin", f.leaderName);
            for (String id : s.getStringList("members")) {
                try {
                    UUID u = UUID.fromString(id);
                    f.members.add(u);
                    playerIndex.put(u, name.toLowerCase(Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                    // skip corrupt UUID entries
                }
            }
            f.wars.addAll(s.getStringList("wars"));
            f.claims.addAll(s.getStringList("claims"));
            f.world = s.getString("home.world");
            f.hx = s.getDouble("home.x");
            f.hy = s.getDouble("home.y");
            f.hz = s.getDouble("home.z");
            factions.put(name.toLowerCase(Locale.ROOT), f);
        }
        plugin.getLogger().info("Loaded " + factions.size() + " factions.");
    }
}
