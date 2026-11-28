package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.WealthTier;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.MemoryNPCDataStore;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.npc.NPCRegistry;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.LookClose;
import net.citizensnpcs.trait.SkinTrait;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public class BotManager implements Listener {

    public enum BotRole { GUARD, SCOUT, GATHERER, MINER, CIVILIAN, TRADER, WITCH, REALTOR }

    private static class BotEntry {
        final Faction faction;
        final BotRole role;
        final NPC citizensNpc;
        final LivingEntity fallbackMob;
        final Location anchor;
        boolean gatheringOutbound = true;
        long nextWorkMs = 0L;
        long lastDepositAttemptMs = System.currentTimeMillis();
        final List<ItemStack> carried = new ArrayList<>();

        BotEntry(Faction faction, BotRole role, NPC citizensNpc, LivingEntity fallbackMob, Location anchor) {
            this.faction = faction;
            this.role = role;
            this.citizensNpc = citizensNpc;
            this.fallbackMob = fallbackMob;
            this.anchor = anchor;
        }

        LivingEntity entity() {
            if (citizensNpc != null && citizensNpc.isSpawned() && citizensNpc.getEntity() instanceof LivingEntity le) return le;
            if (fallbackMob != null && fallbackMob.isValid() && !fallbackMob.isDead()) return fallbackMob;
            return null;
        }

        boolean isShopNpc() {
            return role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR;
        }
    }

    private static final String[] CIVILIAN_SKINS = {"Grian", "MumboJumbo", "GoodTimesWithScar", "GeminiTay", "fWhip", "Steve", "Alex"};

    private final JavaPlugin plugin;
    private final FactionManager fm;
    private KingdomNpcUI npcUI;
    private final boolean hasCitizens;
    private NPCRegistry registry;

    private final Map<String, List<BotEntry>> factionBots = new HashMap<>();
    private final Map<UUID, BotEntry> entityLookup = new HashMap<>();
    private final Map<String, BotEntry> bossByFaction = new HashMap<>();
    private final Map<UUID, Faction> bossEntities = new HashMap<>();
    private final Map<String, Long> aggroUntil = new HashMap<>();
    private final Map<String, UUID> aggroTarget = new HashMap<>();
    private final Random rng = new Random();
    private BukkitTask aiTask;

    public BotManager(JavaPlugin plugin, FactionManager fm) {
        this.plugin = plugin;
        this.fm = fm;
        this.hasCitizens = Bukkit.getPluginManager().isPluginEnabled("Citizens");
        if (hasCitizens) {
            registry = CitizensAPI.createAnonymousNPCRegistry(new MemoryNPCDataStore());
            plugin.getLogger().info("Citizens 2 hooked! Spawning full kingdoms with Collectors, Civilians, Traders & Witches.");
        } else {
            plugin.getLogger().warning("Citizens not found - using vanilla mob fallback.");
        }
    }

    public void setNpcUI(KingdomNpcUI npcUI) {
        this.npcUI = npcUI;
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        aiTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAll, 40L, 25L);
    }

    public void stop() {
        if (aiTask != null) aiTask.cancel();
        for (String key : new ArrayList<>(factionBots.keySet())) despawnFaction(key);
        for (String key : new ArrayList<>(bossByFaction.keySet())) {
            Faction f = fm.get(key);
            if (f != null) removeBoss(f);
        }
        entityLookup.clear();
        bossEntities.clear();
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

    public boolean isBoss(Entity e) { return bossEntities.containsKey(e.getUniqueId()); }
    public Faction getBossFaction(Entity e) { return bossEntities.get(e.getUniqueId()); }

    // --------------------------------------------------------- Population Scaling

    private int[] countsFor(WealthTier tier) {
        // {guards, scouts, gatherers, miners, civilians}
        return switch (tier) {
            case POOR -> new int[]{5, 3, 2, 2, 3};       // 15 + 3 shops = 18 NPCs
            case SETTLER -> new int[]{8, 5, 3, 3, 5};    // 24 + 3 shops = 27 NPCs
            case RICH -> new int[]{12, 7, 4, 4, 8};      // 35 + 4 shops = 39 NPCs
            case EMPIRE -> new int[]{16, 10, 5, 5, 12};  // 48 + 4 shops = 52 NPCs
        };
    }

    // --------------------------------------------------------- Main AI & Collector Loop

    private void tickAll() {
        long now = System.currentTimeMillis();
        for (Faction f : fm.all()) {
            Location home = f.home();
            if (home == null) continue;
            boolean playerNear = isAnyPlayerNear(home, 155);
            String key = f.name.toLowerCase(Locale.ROOT);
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

            int[] target = countsFor(f.tier());
            ensureRoleCount(f, bots, BotRole.GUARD, target[0], home);
            ensureRoleCount(f, bots, BotRole.SCOUT, target[1], home);
            ensureRoleCount(f, bots, BotRole.GATHERER, target[2], home);
            ensureRoleCount(f, bots, BotRole.MINER, target[3], home);
            ensureRoleCount(f, bots, BotRole.CIVILIAN, target[4], home);
            ensureShops(f, bots);

            for (BotEntry b : bots) tickBotBehavior(b, f, home, now);
        }

        // Boss AI
        for (BotEntry boss : new ArrayList<>(bossByFaction.values())) {
            LivingEntity le = boss.entity();
            if (le == null) continue;
            Player target = findNearestHostilePlayer(boss.faction, le.getLocation(), 35);
            if (target != null) setTarget(boss, target);
        }
    }

    private void ensureRoleCount(Faction f, List<BotEntry> bots, BotRole role, int needed, Location home) {
        long cur = bots.stream().filter(b -> b.role == role).count();
        for (long i = cur; i < needed; i++) {
            Location loc = pickSpawnFor(f, role, home);
            BotEntry spawned = spawnRoleNpc(f, role, loc, (int) i);
            if (spawned != null) bots.add(spawned);
        }
    }

    private void ensureShops(Faction f, List<BotEntry> bots) {
        List<Location> traders = BaseBuilder.getTraderLocations(f);
        long curTraders = bots.stream().filter(b -> b.role == BotRole.TRADER).count();
        for (int i = (int) curTraders; i < traders.size(); i++) {
            BotEntry t = spawnRoleNpc(f, BotRole.TRADER, traders.get(i), i);
            if (t != null) bots.add(t);
        }
        if (bots.stream().noneMatch(b -> b.role == BotRole.WITCH)) {
            Location wl = BaseBuilder.getWitchLocation(f);
            BotEntry w = spawnRoleNpc(f, BotRole.WITCH, wl, 0);
            if (w != null) bots.add(w);
        }
        if (bots.stream().noneMatch(b -> b.role == BotRole.REALTOR)) {
            Location rl = BaseBuilder.getHouseBrokerLocation(f);
            BotEntry r = spawnRoleNpc(f, BotRole.REALTOR, rl, 0);
            if (r != null) bots.add(r);
        }
    }

    private Location pickSpawnFor(Faction f, BotRole role, Location home) {
        int r = BaseBuilder.radius(f.tier());
        Location base = switch (role) {
            case GUARD -> home.clone().add(rng.nextInt(14) - 7, 1, rng.nextInt(14) - 7);
            case SCOUT -> {
                double a = rng.nextDouble() * Math.PI * 2;
                double d = r + 6 + rng.nextInt(28);
                yield home.clone().add(Math.cos(a) * d, 1, Math.sin(a) * d);
            }
            case GATHERER -> Optional.ofNullable(BaseBuilder.getLumberYardLocation(f)).orElse(home).clone().add(rng.nextInt(5) - 2, 0, rng.nextInt(5) - 2);
            case MINER -> Optional.ofNullable(BaseBuilder.getMineLocation(f)).orElse(home).clone().add(rng.nextInt(5) - 2, 0, rng.nextInt(5) - 2);
            case CIVILIAN -> {
                List<Location> hangouts = BaseBuilder.getCivilianHangouts(f);
                yield hangouts.isEmpty() ? home.clone() : hangouts.get(rng.nextInt(hangouts.size())).clone().add(rng.nextInt(5) - 2, 0, rng.nextInt(5) - 2);
            }
            default -> home.clone();
        };
        if (role == BotRole.SCOUT) {
            base.setY(base.getWorld().getHighestBlockYAt(base) + 1);
        } else {
            base.setY(home.getY() + 1);
        }
        return base;
    }

    private BotEntry spawnRoleNpc(Faction f, BotRole role, Location loc, int index) {
        if (loc == null || loc.getWorld() == null) return null;
        String display = switch (role) {
            case GUARD -> "§7[" + f.name + "] §fGuard";
            case SCOUT -> "§7[" + f.name + "] §eScout";
            case GATHERER -> "§7[" + f.name + "] §2Gatherer";
            case MINER -> "§7[" + f.name + "] §bOre Collector";
            case CIVILIAN -> "§7[" + f.name + "] §aCitizen";
            case TRADER -> "§6§l[Trader] §e" + f.name + " Merchant";
            case WITCH -> "§5§l[Arcane Witch] §dEnchantress";
            case REALTOR -> "§a§l[Realtor] §fHouse Broker";
        };
        String skin = switch (role) {
            case GUARD, SCOUT -> f.skin;
            case MINER -> "fWhip";
            case GATHERER -> "GoodTimesWithScar";
            case TRADER -> "Grian";
            case REALTOR -> "MumboJumbo";
            case CIVILIAN -> CIVILIAN_SKINS[Math.abs(index) % CIVILIAN_SKINS.length];
            case WITCH -> "Wemmbu";
        };

        NPC npc = null;
        LivingEntity mob = null;
        LivingEntity spawnedEntity = null;

        if (hasCitizens) {
            EntityType type = (role == BotRole.WITCH) ? EntityType.WITCH : EntityType.PLAYER;
            npc = registry.createNPC(type, display);
            if (type == EntityType.PLAYER) {
                npc.getOrAddTrait(SkinTrait.class).setSkinName(skin);
            }
            if (role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR) {
                npc.setProtected(true);
                LookClose lc = npc.getOrAddTrait(LookClose.class);
                lc.lookClose(true);
                lc.setRange(8);
            }
            npc.spawn(loc);
            if (npc.getEntity() instanceof LivingEntity le) {
                spawnedEntity = le;
                configureStatsAndGear(le, npc, f, role);
            }
        } else {
            EntityType fb = switch (role) {
                case WITCH -> EntityType.WITCH;
                case TRADER, REALTOR, CIVILIAN -> EntityType.VILLAGER;
                default -> EntityType.ZOMBIFIED_PIGLIN;
            };
            Entity raw = loc.getWorld().spawnEntity(loc, fb);
            if (raw instanceof LivingEntity le) {
                mob = le;
                spawnedEntity = le;
                le.customName(Component.text(display));
                le.setCustomNameVisible(true);
                le.setRemoveWhenFarAway(false);
                if (role == BotRole.TRADER || role == BotRole.WITCH || role == BotRole.REALTOR) {
                    le.setInvulnerable(true);
                    le.setAI(false);
                    le.setRotation(loc.getYaw(), 0f);
                }
                configureStatsAndGear(le, null, f, role);
            }
        }
        if (spawnedEntity == null) return null;
        BotEntry entry = new BotEntry(f, role, npc, mob, loc.clone());
        entityLookup.put(spawnedEntity.getUniqueId(), entry);
        return entry;
    }

    private void configureStatsAndGear(LivingEntity le, NPC npc, Faction f, BotRole role) {
        WealthTier tier = f.tier();
        double hp = switch (role) {
            case GUARD -> 24.0 * tier.healthScale;
            case SCOUT -> 20.0 * tier.healthScale;
            case MINER, GATHERER -> 22.0;
            default -> 20.0;
        };
        le.setMaxHealth(hp);
        le.setHealth(hp);

        ItemStack main = null, off = null, helm = null, chest = null, legs = null, boots = null;
        switch (role) {
            case GUARD, SCOUT -> {
                boolean scout = role == BotRole.SCOUT;
                switch (tier) {
                    case POOR -> {
                        main = new ItemStack(Material.IRON_SWORD);
                        chest = new ItemStack(Material.LEATHER_CHESTPLATE);
                        boots = new ItemStack(Material.IRON_BOOTS);
                    }
                    case SETTLER -> {
                        main = enchant(new ItemStack(Material.IRON_SWORD), Enchantment.SHARPNESS, 1);
                        if (!scout) off = new ItemStack(Material.SHIELD);
                        helm = new ItemStack(Material.IRON_HELMET);
                        chest = new ItemStack(Material.IRON_CHESTPLATE);
                        legs = new ItemStack(Material.IRON_LEGGINGS);
                        boots = new ItemStack(Material.IRON_BOOTS);
                    }
                    case RICH -> {
                        main = enchant(new ItemStack(Material.DIAMOND_SWORD), Enchantment.SHARPNESS, 2);
                        if (!scout) off = new ItemStack(Material.SHIELD);
                        helm = new ItemStack(Material.DIAMOND_HELMET);
                        chest = enchant(new ItemStack(Material.DIAMOND_CHESTPLATE), Enchantment.PROTECTION, 1);
                        legs = new ItemStack(Material.DIAMOND_LEGGINGS);
                        boots = new ItemStack(Material.DIAMOND_BOOTS);
                    }
                    case EMPIRE -> {
                        main = enchant(new ItemStack(Material.NETHERITE_SWORD), Enchantment.SHARPNESS, 3);
                        if (!scout) off = new ItemStack(Material.SHIELD);
                        helm = enchant(new ItemStack(Material.NETHERITE_HELMET), Enchantment.PROTECTION, 2);
                        chest = enchant(new ItemStack(Material.NETHERITE_CHESTPLATE), Enchantment.PROTECTION, 2);
                        legs = new ItemStack(Material.NETHERITE_LEGGINGS);
                        boots = new ItemStack(Material.NETHERITE_BOOTS);
                    }
                }
            }
            case MINER -> {
                main = new ItemStack(tier.ordinal() >= 2 ? Material.DIAMOND_PICKAXE : Material.IRON_PICKAXE);
                helm = new ItemStack(Material.GOLDEN_HELMET);
                chest = new ItemStack(Material.LEATHER_CHESTPLATE);
            }
            case GATHERER -> {
                main = new ItemStack(tier.ordinal() >= 2 ? Material.DIAMOND_AXE : Material.IRON_AXE);
                chest = new ItemStack(Material.LEATHER_CHESTPLATE);
                boots = new ItemStack(Material.LEATHER_BOOTS);
            }
            case TRADER -> main = new ItemStack(Material.EMERALD);
            case REALTOR -> main = new ItemStack(Material.OAK_SIGN);
            default -> {}
        }

        if (npc != null) {
            Equipment eq = npc.getOrAddTrait(Equipment.class);
            if (main != null) eq.set(Equipment.EquipmentSlot.HAND, main);
            if (off != null) eq.set(Equipment.EquipmentSlot.OFF_HAND, off);
            if (helm != null) eq.set(Equipment.EquipmentSlot.HELMET, helm);
            if (chest != null) eq.set(Equipment.EquipmentSlot.CHESTPLATE, chest);
            if (legs != null) eq.set(Equipment.EquipmentSlot.LEGGINGS, legs);
            if (boots != null) eq.set(Equipment.EquipmentSlot.BOOTS, boots);
        } else {
            EntityEquipment eq = le.getEquipment();
            if (eq != null) {
                eq.setItemInMainHand(main);
                eq.setItemInOffHand(off);
                eq.setHelmet(helm);
                eq.setChestplate(chest);
                eq.setLeggings(legs);
                eq.setBoots(boots);
            }
        }
    }

    private ItemStack enchant(ItemStack item, Enchantment e, int lvl) {
        item.addUnsafeEnchantment(e, lvl);
        return item;
    }

    private void tickBotBehavior(BotEntry b, Faction f, Location home, long now) {
        LivingEntity le = b.entity();
        if (le == null) return;

        // Shopkeepers stay at their counters and face nearby players (or outward toward the plaza)
        if (b.isShopNpc()) {
            if (le.getLocation().distanceSquared(b.anchor) > 4.0) {
                navigate(b, b.anchor, 1.0f);
            } else {
                Player nearest = null;
                double best = 64.0;
                for (Player pl : Bukkit.getOnlinePlayers()) {
                    if (!pl.getWorld().equals(le.getWorld())) continue;
                    double d = pl.getLocation().distanceSquared(le.getLocation());
                    if (d < best) { best = d; nearest = pl; }
                }
                if (nearest != null) {
                    if (b.citizensNpc != null) {
                        b.citizensNpc.faceLocation(nearest.getEyeLocation());
                    } else {
                        double dx = nearest.getLocation().getX() - le.getLocation().getX();
                        double dz = nearest.getLocation().getZ() - le.getLocation().getZ();
                        le.setRotation((float) Math.toDegrees(Math.atan2(-dx, dz)), 0f);
                    }
                } else if (b.citizensNpc != null) {
                    b.citizensNpc.faceLocation(b.anchor.clone().add(b.anchor.getDirection().multiply(4)));
                } else {
                    le.setRotation(b.anchor.getYaw(), 0f);
                }
            }
            return;
        }

        // Combat check for Guards, Scouts, Miners, Gatherers
        if (b.role != BotRole.CIVILIAN) {
            LivingEntity enemy = findNearestEnemy(f, le.getLocation(), b.role == BotRole.SCOUT ? 24 : 18);
            if (enemy != null) {
                setTarget(b, enemy);
                return;
            }
        }

        // Collector & Ore Gatherer active work loop
        if (b.role == BotRole.MINER || b.role == BotRole.GATHERER) {
            tickCollectorLoop(b, f, now);
            return;
        }

        // Civilian strolls plazas, stalls, and cottages
        if (b.role == BotRole.CIVILIAN) {
            if (rng.nextInt(3) == 0) {
                List<Location> hangouts = BaseBuilder.getCivilianHangouts(f);
                if (!hangouts.isEmpty()) {
                    Location dest = hangouts.get(rng.nextInt(hangouts.size())).clone().add(rng.nextInt(7) - 3, 0, rng.nextInt(7) - 3);
                    navigate(b, dest, 0.9f);
                }
            }
            return;
        }

        // Guard & Scout patrol
        if (rng.nextInt(3) == 0) {
            Location dest;
            if (b.role == BotRole.SCOUT) {
                int r = BaseBuilder.radius(f.tier());
                double a = rng.nextDouble() * Math.PI * 2;
                double d = r + 8 + rng.nextInt(35);
                dest = home.clone().add(Math.cos(a) * d, 0, Math.sin(a) * d);
                dest.setY(dest.getWorld().getHighestBlockYAt(dest) + 1);
            } else {
                int span = BaseBuilder.radius(f.tier()) - 6;
                dest = home.clone().add(rng.nextInt(span * 2) - span, 0, rng.nextInt(span * 2) - span);
                dest.setY(home.getY() + 1);
            }
            navigate(b, dest, 1.0f);
        }
    }

    private void tickCollectorLoop(BotEntry b, Faction f, long now) {
        LivingEntity le = b.entity();
        if (le == null) return;

        if (b.gatheringOutbound) {
            Location site = (b.role == BotRole.MINER)
                    ? BaseBuilder.getMineLocation(f)
                    : BaseBuilder.getLumberYardLocation(f);
            if (site == null) return;

            if (le.getLocation().distanceSquared(site) > 20.0) {
                navigate(b, site, 1.05f);
                return;
            }
            if (now < b.nextWorkMs) return;

            le.swingMainHand();
            site.getWorld().playSound(site,
                    b.role == BotRole.MINER ? Sound.BLOCK_STONE_BREAK : Sound.BLOCK_WOOD_BREAK,
                    0.45f, 1.0f);
            generateCollectedHaul(b, f.tier());
            b.gatheringOutbound = false;
            b.nextWorkMs = now + 4000L;
            b.lastDepositAttemptMs = now;
        } else {
            List<Location> chests = BaseBuilder.getCollectorChestLocations(f);
            if (chests.isEmpty()) return;
            Location chestLoc = chests.get(Math.abs(le.getEntityId()) % chests.size());

            boolean closeEnough = le.getLocation().distanceSquared(chestLoc) <= 25.0;
            boolean timedOut = (now - b.lastDepositAttemptMs) > 22_000L;

            if (!closeEnough && !timedOut) {
                navigate(b, chestLoc, 1.05f);
                return;
            }

            depositIntoKeepChest(chests, b.carried);
            f.treasury += (b.role == BotRole.MINER ? 8 + f.tier().ordinal() * 6 : 5 + f.tier().ordinal() * 4);
            b.carried.clear();
            b.gatheringOutbound = true;
            b.nextWorkMs = now + 3500L;
        }
    }

    private void generateCollectedHaul(BotEntry b, WealthTier tier) {
        b.carried.clear();
        int mult = 1 + tier.ordinal();
        if (b.role == BotRole.MINER) {
            b.carried.add(new ItemStack(Material.COAL, 2 + rng.nextInt(3 * mult)));
            b.carried.add(new ItemStack(Material.RAW_IRON, 1 + rng.nextInt(2 * mult)));
            if (tier.ordinal() >= 1 && rng.nextBoolean()) b.carried.add(new ItemStack(Material.RAW_GOLD, 1 + rng.nextInt(mult)));
            if (tier.ordinal() >= 2 && rng.nextInt(3) == 0) b.carried.add(new ItemStack(Material.LAPIS_LAZULI, 2 + rng.nextInt(4)));
            if (tier.ordinal() >= 2 && rng.nextInt(4) == 0) b.carried.add(new ItemStack(Material.DIAMOND, 1));
            if (tier == WealthTier.EMPIRE && rng.nextInt(5) == 0) b.carried.add(new ItemStack(Material.EMERALD, 1 + rng.nextInt(2)));
        } else {
            b.carried.add(new ItemStack(rng.nextBoolean() ? Material.OAK_LOG : Material.SPRUCE_LOG, 3 + rng.nextInt(4 * mult)));
            b.carried.add(new ItemStack(rng.nextBoolean() ? Material.WHEAT : Material.BREAD, 2 + rng.nextInt(3)));
            if (rng.nextInt(3) == 0) b.carried.add(new ItemStack(Material.APPLE, 1 + rng.nextInt(2)));
            if (tier.ordinal() >= 1 && rng.nextInt(4) == 0) b.carried.add(new ItemStack(Material.COOKED_BEEF, 2));
        }
    }

    private void depositIntoKeepChest(List<Location> chests, List<ItemStack> items) {
        if (items.isEmpty()) return;
        for (Location cLoc : chests) {
            Block block = cLoc.getBlock();
            if (block.getState() instanceof Container container) {
                Map<Integer, ItemStack> leftover = container.getInventory().addItem(items.toArray(new ItemStack[0]));
                if (leftover.isEmpty()) return;
                items = new ArrayList<>(leftover.values());
            }
        }
    }

    private void navigate(BotEntry b, Location dest, float speed) {
        if (dest == null) return;
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().getDefaultParameters().speedModifier(speed);
            b.citizensNpc.getNavigator().setTarget(dest);
        } else if (b.fallbackMob instanceof Mob mob) {
            mob.getPathfinder().moveTo(dest, speed);
        }
    }

    private void setTarget(BotEntry b, LivingEntity target) {
        if (b.citizensNpc != null && b.citizensNpc.isSpawned()) {
            b.citizensNpc.getNavigator().setTarget(target, true);
        } else if (b.fallbackMob instanceof Mob mob) {
            mob.setTarget(target);
        }
    }

    private LivingEntity findNearestEnemy(Faction f, Location from, double range) {
        double best = range * range;
        LivingEntity bestEnt = null;
        String key = f.name.toLowerCase(Locale.ROOT);
        UUID aggroId = aggroUntil.getOrDefault(key, 0L) > System.currentTimeMillis() ? aggroTarget.get(key) : null;

        for (Entity e : from.getWorld().getNearbyEntities(from, range, 14, range)) {
            if (!(e instanceof LivingEntity le) || le.isDead()) continue;
            if (e instanceof Player p) {
                if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
                Faction pf = fm.getPlayerFaction(p.getUniqueId());
                if (fm.isAtWar(f, pf) || p.getUniqueId().equals(aggroId)) {
                    double d = e.getLocation().distanceSquared(from);
                    if (d < best) { best = d; bestEnt = le; }
                }
            } else {
                Faction bf = getBotFaction(e);
                if (bf != null && fm.isAtWar(f, bf)) {
                    double d = e.getLocation().distanceSquared(from);
                    if (d < best) { best = d; bestEnt = le; }
                }
            }
        }
        return bestEnt;
    }

    private Player findNearestHostilePlayer(Faction f, Location from, double range) {
        double best = range * range;
        Player bestP = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.getWorld().equals(from.getWorld())) continue;
            if (p.getGameMode() == GameMode.CREATIVE) continue;
            Faction pf = fm.getPlayerFaction(p.getUniqueId());
            if (pf == f || fm.isAtWar(f, pf) || p.getUniqueId().equals(aggroTarget.get(f.name.toLowerCase(Locale.ROOT)))) {
                double d = p.getLocation().distanceSquared(from);
                if (d < best) { best = d; bestP = p; }
            }
        }
        return bestP;
    }

    // --------------------------------------------------------- Bosses & Events

    public LivingEntity spawnBoss(Faction f, Location loc, Player challenger) {
        removeBoss(f);
        String title = "§6§l[BOSS] §c" + f.leaderName;
        NPC npc = null;
        LivingEntity le = null;

        if (hasCitizens) {
            npc = registry.createNPC(EntityType.PLAYER, title);
            npc.getOrAddTrait(SkinTrait.class).setSkinName(f.skin);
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

        double hp = 120.0 * f.tier().healthScale;
        le.setMaxHealth(hp);
        le.setHealth(hp);
        if (le.getAttribute(org.bukkit.attribute.Attribute.SCALE) != null) {
            le.getAttribute(org.bukkit.attribute.Attribute.SCALE).setBaseValue(1.35);
        }
        configureStatsAndGear(le, npc, f, BotRole.GUARD);

        BotEntry bossEntry = new BotEntry(f, BotRole.GUARD, npc, npc == null ? le : null, loc);
        bossByFaction.put(f.name.toLowerCase(Locale.ROOT), bossEntry);
        bossEntities.put(le.getUniqueId(), f);
        aggroFaction(f, challenger);
        setTarget(bossEntry, challenger);
        return le;
    }

    public void removeBoss(Faction f) {
        BotEntry b = bossByFaction.remove(f.name.toLowerCase(Locale.ROOT));
        if (b == null) return;
        LivingEntity le = b.entity();
        if (le != null) bossEntities.remove(le.getUniqueId());
        if (b.citizensNpc != null) b.citizensNpc.destroy();
        if (b.fallbackMob != null && b.fallbackMob.isValid()) b.fallbackMob.remove();
    }

    public void aggroFaction(Faction f, Player p) {
        String key = f.name.toLowerCase(Locale.ROOT);
        aggroUntil.put(key, System.currentTimeMillis() + 60_000L);
        aggroTarget.put(key, p.getUniqueId());
    }

    private void despawnFaction(String key) {
        List<BotEntry> bots = factionBots.remove(key);
        if (bots == null) return;
        for (BotEntry b : bots) {
            LivingEntity le = b.entity();
            if (le != null) entityLookup.remove(le.getUniqueId());
            if (b.citizensNpc != null) b.citizensNpc.destroy();
            if (b.fallbackMob != null && b.fallbackMob.isValid()) b.fallbackMob.remove();
        }
    }

    private boolean isAnyPlayerNear(Location home, double dist) {
        double d2 = dist * dist;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getWorld().equals(home.getWorld()) && p.getLocation().distanceSquared(home) <= d2) return true;
        }
        return false;
    }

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

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent e) {
        BotEntry b = entityLookup.get(e.getEntity().getUniqueId());
        if (b != null && b.isShopNpc()) {
            e.setCancelled(true);
            return;
        }
        if (e.getDamager() instanceof Player p) {
            Faction fac = b != null ? b.faction : bossEntities.get(e.getEntity().getUniqueId());
            if (fac != null) aggroFaction(fac, p);
        }
    }

    @EventHandler
    public void onChestOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || e.getInventory().getLocation() == null) return;
        Faction f = fm.getFactionAt(e.getInventory().getLocation());
        if (f == null || f.home() == null) return;
        if (e.getInventory().getLocation().distanceSquared(f.home()) <= 2500) {
            Faction pFac = fm.getPlayerFaction(p.getUniqueId());
            if (pFac != f) aggroFaction(f, p);
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        BotEntry b = entityLookup.remove(e.getEntity().getUniqueId());
        if (b != null && b.citizensNpc != null) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> b.citizensNpc.destroy(), 20L);
        }
    }
}
