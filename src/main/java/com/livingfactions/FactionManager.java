package com.livingfactions;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BiomeSearchResult;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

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

    public enum FactionRole {
        RECRUIT("Recruit", NamedTextColor.GRAY, 0),
        MEMBER("Member", NamedTextColor.GREEN, 1),
        OFFICER("Officer", NamedTextColor.AQUA, 2),
        GENERAL("General", NamedTextColor.GOLD, 3),
        LEADER("Leader", NamedTextColor.RED, 4);

        public final String display;
        public final NamedTextColor color;
        public final int power;

        FactionRole(String display, NamedTextColor color, int power) {
            this.display = display;
            this.color = color;
            this.power = power;
        }

        public boolean atLeast(FactionRole min) { return this.power >= min.power; }

        public FactionRole nextPromotion() {
            return switch (this) {
                case RECRUIT -> MEMBER;
                case MEMBER -> OFFICER;
                case OFFICER -> GENERAL;
                default -> this;
            };
        }

        public FactionRole previousDemotion() {
            return switch (this) {
                case GENERAL -> OFFICER;
                case OFFICER -> MEMBER;
                case MEMBER -> RECRUIT;
                default -> this;
            };
        }
    }

    public enum QuestType {
        SLAY_ENEMIES("Combat Trial", "Defeat enemy faction fighters or rival players"),
        DELIVER_SUPPLIES("Quartermaster Run", "Deliver Iron Ingots, Coal, or Logs (/lf quest turnin)"),
        STEALTH_PLUNDER("Shadow Infiltrator", "Loot enemy Keep chests/barrels or plunder treasury"),
        CONQUEST_VICTORY("Warlord's Banner", "Slay enemy Bosses, win raids, or conquer kingdoms");

        public final String title;
        public final String description;

        QuestType(String title, String description) {
            this.title = title;
            this.description = description;
        }
    }

    public static class QuestProgress {
        public int level;
        public QuestType type;
        public int progress;
        public int target;

        public QuestProgress(int level, QuestType type, int progress, int target) {
            this.level = level;
            this.type = type;
            this.progress = progress;
            this.target = target;
        }

        public boolean isComplete() { return progress >= target; }

        public static int targetForLevel(int level, QuestType type) {
            int base = switch (level) {
                case 1 -> 3;
                case 2 -> 6;
                case 3 -> 10;
                default -> 10 + (level - 3) * 5;
            };
            return (type == QuestType.DELIVER_SUPPLIES) ? base * 4 : (type == QuestType.CONQUEST_VICTORY ? Math.max(1, level) : base);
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
        public final Map<UUID, FactionRole> memberRoles = new HashMap<>();
        public final Set<String> wars = new HashSet<>();
        public final Set<String> allies = new HashSet<>();
        public final Set<String> pendingAllies = new HashSet<>();
        public final Set<String> claims = new HashSet<>();
        public final Map<Integer, UUID> houseOwners = new HashMap<>();
        public final Map<Integer, String> houseOwnerNames = new HashMap<>();
        public int bonusCitizens = 0;
        public int conquestWins = 0;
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

        public FactionRole getRole(UUID id) {
            if (id == null) return null;
            if (id.equals(leaderId)) return FactionRole.LEADER;
            if (!members.contains(id)) return null;
            return memberRoles.getOrDefault(id, FactionRole.RECRUIT);
        }

        public void setRole(UUID id, FactionRole role) {
            if (id == null) return;
            members.add(id);
            memberRoles.put(id, role);
        }

        public boolean hasRole(UUID id, FactionRole min) {
            FactionRole r = getRole(id);
            return r != null && r.atLeast(min);
        }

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
    private final Map<UUID, QuestProgress> playerQuests = new HashMap<>();
    private final File file;
    private BukkitTask economyTask;
    private Consumer<Faction> onBaseChanged;
    private final Random rng = new Random();

    public FactionManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "factions.yml");
    }

    public void setOnBaseChanged(Consumer<Faction> onBaseChanged) {
        this.onBaseChanged = onBaseChanged;
    }

    public void start() {
        load();
        if (factions.isEmpty()) {
            seedStarterFactions();
            save();
        } else {
            for (Faction f : factions.values()) {
                if (f.home() == null) continue;
                if (!BaseBuilder.isBaseBuilt(f)) BaseBuilder.buildOrUpgradeBase(f);
                else BaseBuilder.refillKeepChests(f);
            }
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
            f.treasury += income + (f.bonusCitizens * 6.0);
            if (f.tier() != before) {
                BaseBuilder.buildOrUpgradeBase(f);
                if (onBaseChanged != null) onBaseChanged.accept(f);
                Bukkit.broadcast(Component.text(f.name + " rose to " + f.tier().display + " tier!", f.tier().color));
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
        List<Location> placedHomes = new ArrayList<>();
        for (int i = 0; i < seeds.length; i++) {
            Location home = findCleanPlainLocation(w, spawn, i, placedHomes);
            placedHomes.add(home);

            Faction f = new Faction(seeds[i][0], true, Double.parseDouble(seeds[i][1]), seeds[i][2], seeds[i][3]);
            f.setHome(home);
            claimArea(f, home, 2);
            factions.put(f.name.toLowerCase(Locale.ROOT), f);
            BaseBuilder.buildOrUpgradeBase(f);
            plugin.getLogger().info("Placed " + f.name + " on clean plains at "
                    + home.getBlockX() + ", " + home.getBlockY() + ", " + home.getBlockZ());
        }
    }

    private Location findCleanPlainLocation(World w, Location spawn, int index, List<Location> existing) {
        double angle = (Math.PI * 2 / 8.0) * index;
        double dist = 420 + (index % 3) * 240;
        Location anchor = spawn.clone().add(Math.cos(angle) * dist, 0, Math.sin(angle) * dist);

        Biome[] primaryPlains = {Biome.PLAINS, Biome.SUNFLOWER_PLAINS, Biome.MEADOW};
        Biome[] fallbackFlat = {Biome.SAVANNA, Biome.SNOWY_PLAINS, Biome.DESERT};

        Location best = searchFlatCandidate(w, anchor, primaryPlains, existing, 10);
        if (best == null) best = searchFlatCandidate(w, anchor, fallbackFlat, existing, 14);
        if (best != null) return best;

        int fx = anchor.getBlockX(), fz = anchor.getBlockZ();
        int fy = w.getHighestBlockYAt(fx, fz, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
        return new Location(w, fx + 0.5, Math.max(64, fy), fz + 0.5);
    }

    private Location searchFlatCandidate(World w, Location anchor, Biome[] biomes, List<Location> existing, int maxSlope) {
        int[][] probeOffsets = {{0, 0}, {420, 0}, {0, 420}, {-420, 0}, {0, -420}};
        int bestSlope = Integer.MAX_VALUE;
        Location bestLoc = null;

        for (int[] off : probeOffsets) {
            Location probe = anchor.clone().add(off[0], 0, off[1]);
            BiomeSearchResult res = w.locateNearestBiome(probe, 1800, 64, 64, biomes);
            if (res == null) continue;

            Location center = res.getLocation();
            for (int dx = -96; dx <= 96; dx += 48) {
                for (int dz = -96; dz <= 96; dz += 48) {
                    int cx = center.getBlockX() + dx;
                    int cz = center.getBlockZ() + dz;
                    if (tooCloseToExisting(cx, cz, existing, 290)) continue;

                    int[] stats = evaluateFlatDrySpot(w, cx, cz, biomes, maxSlope);
                    if (stats != null && stats[0] < bestSlope) {
                        bestSlope = stats[0];
                        bestLoc = new Location(w, cx + 0.5, stats[1], cz + 0.5);
                        if (bestSlope <= 4) return bestLoc;
                    }
                }
            }
        }
        return bestLoc;
    }

    private boolean tooCloseToExisting(int cx, int cz, List<Location> existing, double minDist) {
        double d2 = minDist * minDist;
        for (Location loc : existing) {
            double dx = loc.getX() - cx, dz = loc.getZ() - cz;
            if ((dx * dx + dz * dz) < d2) return true;
        }
        return false;
    }

    private int[] evaluateFlatDrySpot(World w, int cx, int cz, Biome[] allowedBiomes, int maxSlope) {
        int[][] samples = {{0, 0}, {-32, -32}, {32, -32}, {-32, 32}, {32, 32}, {-48, 0}, {48, 0}, {0, -48}, {0, 48}};
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE, sumY = 0;

        for (int[] s : samples) {
            int sx = cx + s[0], sz = cz + s[1];
            Block top = w.getHighestBlockAt(sx, sz, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Material m = top.getType();
            if (top.isLiquid() || m == Material.WATER || m == Material.LAVA
                    || m == Material.ICE || m == Material.PACKED_ICE || m == Material.BLUE_ICE) {
                return null;
            }
            Biome b = w.getBiome(sx, top.getY(), sz);
            if (!isAllowedBiome(b, allowedBiomes)) return null;
            int y = top.getY();
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            sumY += y;
        }
        int slope = maxY - minY;
        if (slope > maxSlope || minY < 60) return null;
        return new int[]{slope, (sumY / samples.length) + 1};
    }

    private boolean isAllowedBiome(Biome actual, Biome[] allowed) {
        for (Biome b : allowed) if (actual == b) return true;
        return false;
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
        f.setRole(p.getUniqueId(), FactionRole.LEADER);
        f.setHome(snapToGround(p.getLocation()));
        claimArea(f, f.home(), 1);
        factions.put(name.toLowerCase(Locale.ROOT), f);
        BaseBuilder.buildOrUpgradeBase(f);
        save();
        return null;
    }

    public static Location snapToGround(Location loc) {
        Location copy = loc.clone();
        while (copy.getBlockY() > copy.getWorld().getMinHeight() + 2
                && copy.clone().add(0, -1, 0).getBlock().isPassable()
                && !copy.clone().add(0, -1, 0).getBlock().isLiquid()) {
            copy.add(0, -1, 0);
        }
        return copy;
    }

    public String join(Player p, String name) {
        if (getPlayerFaction(p.getUniqueId()) != null) return "You are already in a faction. Use /lf leave first.";
        Faction f = get(name);
        if (f == null) return "Faction '" + name + "' not found.";
        f.setRole(p.getUniqueId(), FactionRole.RECRUIT);
        save();
        return null;
    }

    public String leave(Player p) {
        Faction f = getPlayerFaction(p.getUniqueId());
        if (f == null) return "You are not in a faction.";
        f.members.remove(p.getUniqueId());
        f.memberRoles.remove(p.getUniqueId());
        if (p.getUniqueId().equals(f.leaderId)) {
            if (f.members.isEmpty()) {
                f.leaderId = null;
                f.bot = true;
                f.leaderName = "AI_" + f.name;
            } else {
                UUID next = pickHighestMember(f);
                f.leaderId = next;
                f.setRole(next, FactionRole.LEADER);
                f.leaderName = Optional.ofNullable(Bukkit.getOfflinePlayer(next).getName()).orElse("Leader");
            }
        }
        save();
        return null;
    }

    private UUID pickHighestMember(Faction f) {
        UUID best = null;
        int bestPower = -1;
        for (UUID id : f.members) {
            int p = f.getRole(id).power;
            if (p > bestPower) { bestPower = p; best = id; }
        }
        return best != null ? best : f.members.iterator().next();
    }

    public void setLeader(Faction f, Player newLeader) {
        if (f.leaderId != null && !f.leaderId.equals(newLeader.getUniqueId()) && f.members.contains(f.leaderId)) {
            f.memberRoles.put(f.leaderId, FactionRole.GENERAL);
        }
        f.leaderId = newLeader.getUniqueId();
        f.setRole(newLeader.getUniqueId(), FactionRole.LEADER);
        f.leaderName = newLeader.getName();
        f.skin = newLeader.getName();
        f.bot = false;
        save();
    }

    public String promoteMember(Faction f, UUID targetId) {
        if (!f.members.contains(targetId)) return "Player is not in " + f.name + ".";
        FactionRole cur = f.getRole(targetId);
        if (cur == FactionRole.LEADER || cur == FactionRole.GENERAL) return "Already at " + cur.display + " (max promotable rank).";
        f.setRole(targetId, cur.nextPromotion());
        save();
        return null;
    }

    public String demoteMember(Faction f, UUID targetId) {
        if (!f.members.contains(targetId)) return "Player is not in " + f.name + ".";
        FactionRole cur = f.getRole(targetId);
        if (cur == FactionRole.LEADER) return "Cannot demote the Leader.";
        if (cur == FactionRole.RECRUIT) return "Already a Recruit.";
        f.setRole(targetId, cur.previousDemotion());
        save();
        return null;
    }

    public boolean isAllied(Faction a, Faction b) {
        return a != null && b != null && (a == b || a.allies.contains(b.name));
    }

    public String requestAlliance(Faction from, Faction target) {
        if (from == target) return "Cannot ally yourself.";
        if (isAllied(from, target)) return "Already allied with " + target.name + ".";
        if (isAtWar(from, target)) return "Make peace with " + target.name + " first!";

        if (from.pendingAllies.remove(target.name)) {
            formAlliance(from, target);
            return "ACCEPTED";
        }
        if (target.bot && !target.isPlayerLed()) {
            if (target.allies.size() >= 2) return target.name + " already has 2 alliances.";
            formAlliance(from, target);
            return "ACCEPTED";
        }
        target.pendingAllies.add(from.name);
        save();
        return null;
    }

    public void formAlliance(Faction a, Faction b) {
        a.allies.add(b.name);
        b.allies.add(a.name);
        a.pendingAllies.remove(b.name);
        b.pendingAllies.remove(a.name);
        save();
    }

    public String breakAlliance(Faction a, Faction b) {
        if (!a.allies.contains(b.name)) return "Not allied with " + b.name + ".";
        a.allies.remove(b.name);
        b.allies.remove(a.name);
        save();
        return null;
    }

    public String claim(Faction f, Location loc) {
        Faction owner = getFactionAt(loc);
        if (owner == f) return "Already claimed by your faction.";
        if (owner != null && isAllied(f, owner)) return "Cannot claim your ally's land!";
        if (owner != null && !isAtWar(f, owner)) return "Claimed by " + owner.name + " (declare war first!).";
        if (owner != null && owner.home() != null && owner.home().getChunk().equals(loc.getChunk())) {
            return "Cannot /lf claim " + owner.name + "'s central Keep chunk! Defeat them in Conquest instead.";
        }
        if (owner != null) owner.claims.remove(chunkKey(loc.getWorld().getName(), loc.getChunk().getX(), loc.getChunk().getZ()));
        f.claims.add(chunkKey(loc.getWorld().getName(), loc.getChunk().getX(), loc.getChunk().getZ()));
        save();
        return null;
    }

    public String declareWar(Faction a, Faction b) {
        if (a == b) return "Cannot declare war on yourself.";
        if (isAllied(a, b)) return "You are allied with " + b.name + "! Break the alliance first.";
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

    public record ConquestResult(double lootedTreasury, int annexedChunks, int gainedCitizens) {}

    public ConquestResult conquerFaction(Faction winner, Faction loser) {
        if (winner == null || loser == null || winner == loser) return new ConquestResult(0, 0, 0);

        WealthTier before = winner.tier();
        double loot = lootTreasury(winner, loser, 0.35);
        int gainedCitizens = 3;
        winner.bonusCitizens = Math.min(20, winner.bonusCitizens + gainedCitizens);
        loser.bonusCitizens = Math.max(0, loser.bonusCitizens - 2);
        winner.conquestWins++;

        String keepChunkKey = null;
        if (loser.home() != null) {
            Chunk c = loser.home().getChunk();
            keepChunkKey = chunkKey(loser.home().getWorld().getName(), c.getX(), c.getZ());
        }
        List<String> candidates = new ArrayList<>();
        for (String ck : loser.claims) if (!ck.equals(keepChunkKey)) candidates.add(ck);
        Collections.shuffle(candidates, rng);
        int toTake = Math.max(1, candidates.size() / 2);
        int taken = 0;
        for (int i = 0; i < toTake && i < candidates.size(); i++) {
            String ck = candidates.get(i);
            if (loser.claims.remove(ck)) {
                winner.claims.add(ck);
                taken++;
            }
        }

        makePeace(winner, loser);
        if (winner.tier() != before) {
            BaseBuilder.buildOrUpgradeBase(winner);
            if (onBaseChanged != null) onBaseChanged.accept(winner);
        }
        save();
        return new ConquestResult(loot, taken, gainedCitizens);
    }

    public QuestProgress getOrAssignQuest(UUID playerId) {
        return playerQuests.computeIfAbsent(playerId, id -> createNextQuest(1, null));
    }

    public QuestProgress createNextQuest(int level, QuestType avoid) {
        QuestType[] types = QuestType.values();
        QuestType picked = switch (level) {
            case 1 -> QuestType.SLAY_ENEMIES;
            case 2 -> rng.nextBoolean() ? QuestType.SLAY_ENEMIES : QuestType.DELIVER_SUPPLIES;
            case 3 -> rng.nextBoolean() ? QuestType.STEALTH_PLUNDER : QuestType.SLAY_ENEMIES;
            default -> types[rng.nextInt(types.length)];
        };
        if (avoid != null && picked == avoid) {
            picked = types[(avoid.ordinal() + 1 + rng.nextInt(types.length - 1)) % types.length];
        }
        return new QuestProgress(level, picked, 0, QuestProgress.targetForLevel(level, picked));
    }

    public void setQuest(UUID playerId, QuestProgress qp) {
        playerQuests.put(playerId, qp);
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
            cfg.set(p + "bonusCitizens", f.bonusCitizens);
            cfg.set(p + "conquestWins", f.conquestWins);
            cfg.set(p + "world", f.world);
            cfg.set(p + "hx", f.hx); cfg.set(p + "hy", f.hy); cfg.set(p + "hz", f.hz);

            List<String> mems = new ArrayList<>();
            for (UUID u : f.members) mems.add(u.toString());
            cfg.set(p + "members", mems);
            for (Map.Entry<UUID, FactionRole> re : f.memberRoles.entrySet()) cfg.set(p + "roles." + re.getKey(), re.getValue().name());
            cfg.set(p + "wars", new ArrayList<>(f.wars));
            cfg.set(p + "allies", new ArrayList<>(f.allies));
            cfg.set(p + "pendingAllies", new ArrayList<>(f.pendingAllies));
            cfg.set(p + "claims", new ArrayList<>(f.claims));
            for (Map.Entry<Integer, UUID> h : f.houseOwners.entrySet()) {
                cfg.set(p + "houses." + h.getKey() + ".uuid", h.getValue().toString());
                cfg.set(p + "houses." + h.getKey() + ".name", f.houseOwnerNames.getOrDefault(h.getKey(), "Player"));
            }
        }
        for (Map.Entry<UUID, QuestProgress> qe : playerQuests.entrySet()) {
            String qp = "quests." + qe.getKey() + ".";
            cfg.set(qp + "level", qe.getValue().level);
            cfg.set(qp + "type", qe.getValue().type.name());
            cfg.set(qp + "progress", qe.getValue().progress);
            cfg.set(qp + "target", qe.getValue().target);
        }
        try { cfg.save(file); } catch (IOException e) { plugin.getLogger().warning("Failed to save factions.yml: " + e.getMessage()); }
    }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sec = cfg.getConfigurationSection("factions");
        if (sec != null) {
            for (String name : sec.getKeys(false)) {
                String p = "factions." + name + ".";
                Faction f = new Faction(name, cfg.getBoolean(p + "bot", true), cfg.getDouble(p + "treasury", 500),
                        cfg.getString(p + "leaderName", "Boss"), cfg.getString(p + "skin", "Steve"));
                String lid = cfg.getString(p + "leaderId");
                if (lid != null) f.leaderId = UUID.fromString(lid);
                f.bonusCitizens = cfg.getInt(p + "bonusCitizens", 0);
                f.conquestWins = cfg.getInt(p + "conquestWins", 0);
                f.world = cfg.getString(p + "world");
                f.hx = cfg.getDouble(p + "hx"); f.hy = cfg.getDouble(p + "hy"); f.hz = cfg.getDouble(p + "hz");

                for (String m : cfg.getStringList(p + "members")) {
                    UUID uid = UUID.fromString(m);
                    f.members.add(uid);
                    f.memberRoles.put(uid, FactionRole.MEMBER);
                }
                ConfigurationSection roles = cfg.getConfigurationSection(p + "roles");
                if (roles != null) {
                    for (String uidStr : roles.getKeys(false)) {
                        try { f.memberRoles.put(UUID.fromString(uidStr), FactionRole.valueOf(roles.getString(uidStr, "RECRUIT"))); }
                        catch (IllegalArgumentException ignored) {}
                    }
                }
                if (f.leaderId != null) f.setRole(f.leaderId, FactionRole.LEADER);

                f.wars.addAll(cfg.getStringList(p + "wars"));
                f.allies.addAll(cfg.getStringList(p + "allies"));
                f.pendingAllies.addAll(cfg.getStringList(p + "pendingAllies"));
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
        ConfigurationSection qSec = cfg.getConfigurationSection("quests");
        if (qSec != null) {
            for (String uidStr : qSec.getKeys(false)) {
                try {
                    UUID uid = UUID.fromString(uidStr);
                    int lvl = qSec.getInt(uidStr + ".level", 1);
                    QuestType qt = QuestType.valueOf(qSec.getString(uidStr + ".type", "SLAY_ENEMIES"));
                    int prog = qSec.getInt(uidStr + ".progress", 0);
                    int targ = qSec.getInt(uidStr + ".target", QuestProgress.targetForLevel(lvl, qt));
                    playerQuests.put(uid, new QuestProgress(lvl, qt, prog, targ));
                } catch (Exception ignored) {}
            }
        }
    }
}
