package com.livingfactions;

import com.livingfactions.FactionManager.ConquestResult;
import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.FactionRole;
import com.livingfactions.FactionManager.QuestType;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public class WarAndAudioManager implements Listener {

    private static final Sound WAR_THEME = Sound.sound(Key.key("livingfactions", "war_theme"), Sound.Source.RECORD, 1.0f, 1.0f);
    private static final Sound BOSS_THEME = Sound.sound(Key.key("livingfactions", "boss_theme"), Sound.Source.RECORD, 1.0f, 1.0f);

    private static final long WAR_LOOP_MS = 158_000L;
    private static final long BOSS_LOOP_MS = 150_000L;
    private static final long PREVIEW_MS = 30_000L;
    private static final int CONQUEST_KILL_THRESHOLD = 15;

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private final BotManager bm;
    private KingdomMechanicsManager kmm;

    private final Map<String, BossBar> activeBossBars = new HashMap<>();
    private final Map<String, UUID> activeChallengers = new HashMap<>();
    private final Map<String, Integer> warKills = new HashMap<>();
    private final Set<UUID> mutedPlayers = new HashSet<>();
    private final Map<UUID, String> playingTrack = new HashMap<>();
    private final Map<UUID, Long> trackStartedAt = new HashMap<>();
    private final Map<UUID, Long> previewUntil = new HashMap<>();
    private BukkitTask audioTask;

    public WarAndAudioManager(JavaPlugin plugin, FactionManager fm, BotManager bm) {
        this.plugin = plugin;
        this.fm = fm;
        this.bm = bm;
    }

    public void setMechanicsManager(KingdomMechanicsManager kmm) { this.kmm = kmm; }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        audioTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickCombatAndAudio, 40L, 40L);
    }

    public void stop() {
        if (audioTask != null) audioTask.cancel();
        for (Player p : Bukkit.getOnlinePlayers()) stopMusic(p);
        for (BossBar bar : activeBossBars.values()) bar.removeAll();
        activeBossBars.clear();
        activeChallengers.clear();
        previewUntil.clear();
    }

    public String declareWar(Player p, String targetName) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) return "You must be in a faction first.";
        if (!mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) return "Only Officers, Generals, or the Leader can declare war!";
        Faction target = fm.get(targetName);
        if (target == null) return "Faction '" + targetName + "' not found.";
        String err = fm.declareWar(mine, target);
        if (err != null) return err;
        Bukkit.broadcast(Component.text("⚔ WAR DECLARED: ", NamedTextColor.RED, TextDecoration.BOLD)
                .append(Component.text(mine.name + " vs " + target.name + "!", NamedTextColor.GOLD)));
        return null;
    }

    public String makePeace(Player p, String targetName) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) return "You must be in a faction first.";
        if (!mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) return "Only Officers, Generals, or the Leader can make peace!";
        Faction target = fm.get(targetName);
        if (target == null || !fm.isAtWar(mine, target)) return "You are not at war with that faction.";
        fm.makePeace(mine, target);
        warKills.remove(scoreKey(mine.name, target.name));
        warKills.remove(scoreKey(target.name, mine.name));
        Bukkit.broadcast(Component.text("🕊 PEACE: " + mine.name + " and " + target.name + " ended their war.", NamedTextColor.GREEN));
        return null;
    }

    public String startCoup(Player p) {
        Faction f = fm.getPlayerFaction(p.getUniqueId());
        if (f == null) return "Join a faction first with /lf join <faction>!";
        if (p.getUniqueId().equals(f.leaderId)) return "You are already the leader of " + f.name + "!";
        if (f.isPlayerLed()) return "Led by player " + f.leaderName + " (fight them directly!).";
        return summonBossFight(f, p, "🔥 COUP DUEL: " + p.getName() + " challenged " + f.leaderName + " (" + f.name + ")!");
    }

    public String startConquestBoss(Player p, String targetName) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null || !mine.hasRole(p.getUniqueId(), FactionRole.GENERAL)) {
            return "Only Generals or the Leader can challenge an enemy Boss for Conquest!";
        }
        Faction target = fm.get(targetName);
        if (target == null || !fm.isAtWar(mine, target)) return "You must be at war with " + targetName + "!";
        if (target.home() == null || !target.home().getWorld().equals(p.getWorld())
                || target.home().distanceSquared(p.getLocation()) > 3600) {
            return "Get within 60 blocks of " + target.name + "'s Keep to summon their Boss!";
        }
        return summonBossFight(target, p, "👑 CONQUEST DUEL: " + mine.name + "'s " + p.getName()
                + " summoned " + target.leaderName + " (" + target.name + ")!");
    }

    private String summonBossFight(Faction targetFac, Player challenger, String announcement) {
        String key = targetFac.name.toLowerCase(Locale.ROOT);
        if (activeBossBars.containsKey(key)) return "A boss duel is already active for " + targetFac.name + "!";

        // Keep Boss on challenger's floor level (never teleporting up onto a Keep roof!)
        Location spawnLoc = challenger.getLocation().clone().add(challenger.getLocation().getDirection().setY(0).normalize().multiply(4));
        spawnLoc.setY(challenger.getLocation().getY());

        LivingEntity boss = bm.spawnBoss(targetFac, spawnLoc, challenger);
        if (boss == null) return "Could not spawn faction boss here. Try in an open area.";

        BossBar bar = Bukkit.createBossBar("§6§l[BOSS] §c" + targetFac.leaderName + " §7— " + targetFac.name, BarColor.RED, BarStyle.SEGMENTED_10);
        bar.addPlayer(challenger);
        activeBossBars.put(key, bar);
        activeChallengers.put(key, challenger.getUniqueId());
        Bukkit.broadcast(Component.text(announcement, NamedTextColor.GOLD, TextDecoration.BOLD));
        return null;
    }

    public boolean isMuted(Player p) { return mutedPlayers.contains(p.getUniqueId()); }

    public boolean toggleMusic(Player p) {
        if (mutedPlayers.remove(p.getUniqueId())) return true;
        mutedPlayers.add(p.getUniqueId());
        previewUntil.remove(p.getUniqueId());
        stopMusic(p);
        return false;
    }

    public void previewTrack(Player p, String track) {
        mutedPlayers.remove(p.getUniqueId());
        previewUntil.put(p.getUniqueId(), System.currentTimeMillis() + PREVIEW_MS);
        stopMusic(p);
        p.stopSound(SoundCategory.MUSIC);
        p.playSound(track.equals("boss") ? BOSS_THEME : WAR_THEME);
        playingTrack.put(p.getUniqueId(), track);
        trackStartedAt.put(p.getUniqueId(), System.currentTimeMillis());
    }

    public void stopPreview(Player p) {
        previewUntil.remove(p.getUniqueId());
        stopMusic(p);
    }

    private void tickCombatAndAudio() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, UUID>> it = activeChallengers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, UUID> entry = it.next();
            Faction f = fm.get(entry.getKey());
            Player challenger = Bukkit.getPlayer(entry.getValue());
            if (f == null || challenger == null || !challenger.isOnline() || challenger.isDead()) {
                if (f != null) bm.removeBoss(f);
                BossBar bar = activeBossBars.remove(entry.getKey());
                if (bar != null) bar.removeAll();
                it.remove();
            }
        }

        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean nearBoss = false;
            int nearbyWarEnemies = 0;
            Faction pFac = fm.getPlayerFaction(p.getUniqueId());

            for (Entity ent : p.getNearbyEntities(32, 24, 32)) {
                if (!(ent instanceof LivingEntity living) || living.isDead()) continue;
                Faction bossFac = bm.getBossFaction(living);
                if (bossFac != null) {
                    nearBoss = true;
                    BossBar bar = activeBossBars.get(bossFac.name.toLowerCase(Locale.ROOT));
                    if (bar != null) {
                        if (!bar.getPlayers().contains(p)) bar.addPlayer(p);
                        AttributeInstance maxAttr = living.getAttribute(Attribute.MAX_HEALTH);
                        double maxHp = maxAttr != null ? maxAttr.getValue() : 20.0;
                        bar.setProgress(Math.max(0.0, Math.min(1.0, living.getHealth() / Math.max(1.0, maxHp))));
                    }
                }
                Faction botFac = bm.getBotFaction(living);
                if (botFac != null && pFac != null && fm.isAtWar(pFac, botFac)) nearbyWarEnemies++;
            }

            if (mutedPlayers.contains(p.getUniqueId())) {
                previewUntil.remove(p.getUniqueId());
                stopMusic(p);
                continue;
            }

            Long previewEnd = previewUntil.get(p.getUniqueId());
            if (previewEnd != null && now < previewEnd && !nearBoss && nearbyWarEnemies < 3) continue;
            previewUntil.remove(p.getUniqueId());

            if (nearBoss) playTrack(p, "boss", now);
            else if (nearbyWarEnemies >= 3) playTrack(p, "war", now);
            else stopMusic(p);
        }
    }

    private void playTrack(Player p, String track, long now) {
        UUID id = p.getUniqueId();
        String current = playingTrack.get(id);
        long loopMs = track.equals("boss") ? BOSS_LOOP_MS : WAR_LOOP_MS;
        long started = trackStartedAt.getOrDefault(id, 0L);
        if (track.equals(current) && (now - started) < loopMs) return;

        stopMusic(p);
        p.stopSound(SoundCategory.MUSIC);
        p.playSound(track.equals("boss") ? BOSS_THEME : WAR_THEME);
        playingTrack.put(id, track);
        trackStartedAt.put(id, now);
    }

    private void stopMusic(Player p) {
        UUID id = p.getUniqueId();
        trackStartedAt.remove(id);
        String current = playingTrack.remove(id);
        if (current != null) p.stopSound(current.equals("boss") ? BOSS_THEME : WAR_THEME);
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        Player killer = dead.getKiller();

        Faction bossFac = bm.getBossFaction(dead);
        if (bossFac != null) {
            String key = bossFac.name.toLowerCase(Locale.ROOT);
            BossBar bar = activeBossBars.remove(key);
            if (bar != null) bar.removeAll();
            UUID challengerId = activeChallengers.remove(key);
            bm.removeBossDeferred(bossFac);

            Player winner = killer != null ? killer : (challengerId != null ? Bukkit.getPlayer(challengerId) : null);
            if (winner != null) {
                Faction winnerFac = fm.getPlayerFaction(winner.getUniqueId());
                if (winnerFac != null && winnerFac != bossFac && fm.isAtWar(winnerFac, bossFac)) {
                    triggerConquestVictory(winner, winnerFac, bossFac);
                } else {
                    fm.setLeader(bossFac, winner);
                    Bukkit.broadcast(Component.text("👑 " + winner.getName() + " defeated " + bossFac.leaderName
                            + " and took over " + bossFac.name + "!", NamedTextColor.GOLD));
                    if (kmm != null) kmm.recordQuestProgress(winner, QuestType.CONQUEST_VICTORY, 1);
                }
            }
            return;
        }

        Faction botFac = bm.getBotFaction(dead);
        if (botFac != null && killer != null) {
            Faction killerFac = fm.getPlayerFaction(killer.getUniqueId());
            if (killerFac != null && fm.isAtWar(killerFac, botFac)) {
                double loot = fm.lootTreasury(killerFac, botFac, 0.08);
                if (loot > 0) killer.sendMessage(Component.text("💰 Looted $" + (int) loot + " from " + botFac.name + "!", NamedTextColor.GREEN));
                recordWarKillAndCheckConquest(killer, killerFac, botFac, 1);
            }
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        Player dead = e.getEntity();
        if (bm.isBot(dead) || bm.isBoss(dead) || dead.hasMetadata("NPC")) return;
        Player killer = dead.getKiller();
        if (killer == null) return;
        Faction deadFac = fm.getPlayerFaction(dead.getUniqueId());
        Faction killerFac = fm.getPlayerFaction(killer.getUniqueId());
        if (killerFac != deadFac && !fm.isAllied(killerFac, deadFac) && kmm != null) {
            kmm.recordQuestProgress(killer, QuestType.SLAY_ENEMIES, 1);
        }
        if (deadFac != null && killerFac != null && fm.isAtWar(deadFac, killerFac)) {
            double loot = fm.lootTreasury(killerFac, deadFac, 0.15);
            if (loot > 0) Bukkit.broadcast(Component.text("⚔ " + killer.getName() + " plundered $" + (int) loot + " from " + deadFac.name + "!", NamedTextColor.GOLD));
            recordWarKillAndCheckConquest(killer, killerFac, deadFac, 3);
        }
    }

    private void recordWarKillAndCheckConquest(Player killer, Faction winnerFac, Faction loserFac, int weight) {
        String key = scoreKey(winnerFac.name, loserFac.name);
        int kills = warKills.merge(key, weight, Integer::sum);
        if (kills >= CONQUEST_KILL_THRESHOLD) {
            warKills.remove(key);
            warKills.remove(scoreKey(loserFac.name, winnerFac.name));
            triggerConquestVictory(killer, winnerFac, loserFac);
        }
    }

    private void triggerConquestVictory(Player hero, Faction winner, Faction loser) {
        ConquestResult res = fm.conquerFaction(winner, loser);
        Bukkit.broadcast(Component.text("👑 CONQUEST VICTORY: ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(winner.name + " conquered " + loser.name + "! Annexed "
                        + res.annexedChunks() + " chunks, +" + res.gainedCitizens()
                        + " Citizens, and $" + (int) res.lootedTreasury() + " treasury!", NamedTextColor.GREEN)));
        if (kmm != null && hero != null) kmm.recordQuestProgress(hero, QuestType.CONQUEST_VICTORY, 1);
    }

    private String scoreKey(String atk, String def) {
        return atk.toLowerCase(Locale.ROOT) + ">" + def.toLowerCase(Locale.ROOT);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        previewUntil.remove(e.getPlayer().getUniqueId());
        stopMusic(e.getPlayer());
        for (BossBar bar : activeBossBars.values()) bar.removePlayer(e.getPlayer());
    }
}
