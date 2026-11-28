package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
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

    private static final Sound WAR_THEME = Sound.sound(
            Key.key("livingfactions", "war_theme"), Sound.Source.RECORD, 1.0f, 1.0f);
    private static final Sound BOSS_THEME = Sound.sound(
            Key.key("livingfactions", "boss_theme"), Sound.Source.RECORD, 1.0f, 1.0f);

    private static final long WAR_LOOP_MS = 158_000L;   // tiny aether rat (2:38)
    private static final long BOSS_LOOP_MS = 150_000L;  // tiny fire rat (2:30)
    private static final long PREVIEW_MS = 30_000L;

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private final BotManager bm;
    private final Map<String, BossBar> activeBossBars = new HashMap<>();
    private final Map<String, UUID> activeChallengers = new HashMap<>();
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
        if (mine.leaderId != null && !mine.leaderId.equals(p.getUniqueId())) return "Only the leader can declare war.";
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
        if (mine.leaderId != null && !mine.leaderId.equals(p.getUniqueId())) return "Only the leader can make peace.";
        Faction target = fm.get(targetName);
        if (target == null || !fm.isAtWar(mine, target)) return "You are not at war with that faction.";
        fm.makePeace(mine, target);
        Bukkit.broadcast(Component.text("🕊 PEACE: " + mine.name + " and " + target.name + " ended their war.", NamedTextColor.GREEN));
        return null;
    }

    public String startCoup(Player p) {
        Faction f = fm.getPlayerFaction(p.getUniqueId());
        if (f == null) return "Join a faction first with /lf join <faction>!";
        if (p.getUniqueId().equals(f.leaderId)) return "You are already the leader of " + f.name + "!";
        if (f.isPlayerLed()) return "Led by player " + f.leaderName + " (fight them directly!).";

        String key = f.name.toLowerCase(Locale.ROOT);
        if (activeBossBars.containsKey(key)) return "A coup duel is already active for " + f.name + "!";

        Location spawnLoc = p.getLocation().clone().add(p.getLocation().getDirection().setY(0).normalize().multiply(5));
        spawnLoc.setY(p.getWorld().getHighestBlockYAt(spawnLoc) + 1);
        LivingEntity boss = bm.spawnBoss(f, spawnLoc, p);
        if (boss == null) return "Could not spawn faction boss here. Try in an open area.";

        BossBar bar = Bukkit.createBossBar("§6§l[BOSS] §c" + f.leaderName + " §7— " + f.name, BarColor.RED, BarStyle.SEGMENTED_10);
        bar.addPlayer(p);
        activeBossBars.put(key, bar);
        activeChallengers.put(key, p.getUniqueId());
        Bukkit.broadcast(Component.text("🔥 COUP DUEL: " + p.getName() + " challenged " + f.leaderName + " (" + f.name + ")!", NamedTextColor.GOLD));
        return null;
    }

    public boolean isMuted(Player p) {
        return mutedPlayers.contains(p.getUniqueId());
    }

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
                        double maxHp = living.getMaxHealth() > 0 ? living.getMaxHealth() : 20.0;
                        bar.setProgress(Math.max(0.0, Math.min(1.0, living.getHealth() / maxHp)));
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
            if (previewEnd != null && now < previewEnd && !nearBoss && nearbyWarEnemies < 3) {
                continue; // let manual audio test finish cleanly
            }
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
            bm.removeBoss(bossFac);
            Player winner = killer != null ? killer : (challengerId != null ? Bukkit.getPlayer(challengerId) : null);
            if (winner != null) {
                fm.setLeader(bossFac, winner);
                Bukkit.broadcast(Component.text("👑 " + winner.getName() + " defeated " + bossFac.leaderName + " and took over " + bossFac.name + "!", NamedTextColor.GOLD));
            }
            return;
        }
        Faction botFac = bm.getBotFaction(dead);
        if (botFac != null && killer != null) {
            Faction killerFac = fm.getPlayerFaction(killer.getUniqueId());
            if (killerFac != null && fm.isAtWar(killerFac, botFac)) {
                double loot = fm.lootTreasury(killerFac, botFac, 0.08);
                if (loot > 0) killer.sendMessage(Component.text("💰 Looted $" + (int) loot + " from " + botFac.name + "!", NamedTextColor.GREEN));
            }
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        Player dead = e.getEntity();
        Player killer = dead.getKiller();
        if (killer == null) return;
        Faction deadFac = fm.getPlayerFaction(dead.getUniqueId());
        Faction killerFac = fm.getPlayerFaction(killer.getUniqueId());
        if (deadFac != null && killerFac != null && fm.isAtWar(deadFac, killerFac)) {
            double loot = fm.lootTreasury(killerFac, deadFac, 0.15);
            if (loot > 0) Bukkit.broadcast(Component.text("⚔ " + killer.getName() + " plundered $" + (int) loot + " from " + deadFac.name + "!", NamedTextColor.GOLD));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        previewUntil.remove(e.getPlayer().getUniqueId());
        stopMusic(e.getPlayer());
        for (BossBar bar : activeBossBars.values()) bar.removePlayer(e.getPlayer());
    }
}
