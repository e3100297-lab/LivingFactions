package com.livingfactions;

import com.livingfactions.BotManager.SquadOrder;
import com.livingfactions.FactionManager.Faction;
import com.livingfactions.FactionManager.FactionRole;
import com.livingfactions.FactionManager.QuestProgress;
import com.livingfactions.FactionManager.QuestType;
import com.livingfactions.KingdomMechanicsManager.TradeGood;
import com.livingfactions.KingdomMechanicsManager.TradeOffer;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

public class FactionDialogUI {

    private static final String DIVIDER = "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━\n";

    private final LivingFactionsPlugin plugin;
    private final FactionManager fm;
    private final BotManager bm;
    private final WarAndAudioManager wam;
    private final KingdomNpcUI npcUI;
    private final KingdomMechanicsManager kmm;

    public FactionDialogUI(LivingFactionsPlugin plugin, FactionManager fm, BotManager bm,
                           WarAndAudioManager wam, KingdomNpcUI npcUI, KingdomMechanicsManager kmm) {
        this.plugin = plugin;
        this.fm = fm;
        this.bm = bm;
        this.wam = wam;
        this.npcUI = npcUI;
        this.kmm = kmm;
    }

    public static boolean isBedrock(Player p) {
        return p.getUniqueId().getMostSignificantBits() == 0L;
    }

    private ClickCallback.Options once() {
        return ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build();
    }

    private DialogAction run(Player p, Consumer<Player> action) {
        UUID id = p.getUniqueId();
        return DialogAction.customClick((view, audience) -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) action.accept(player);
        }, once());
    }

    private ItemStack iconFor(Faction f) {
        if (f == null) return new ItemStack(Material.COMPASS);
        Material mat = switch (f.tier()) {
            case POOR -> Material.LEATHER_CHESTPLATE;
            case SETTLER -> Material.IRON_CHESTPLATE;
            case RICH -> Material.DIAMOND_CHESTPLATE;
            case EMPIRE -> Material.NETHERITE_CHESTPLATE;
        };
        return new ItemStack(mat);
    }

    // =========================================================================
    // MAIN DYNASTY JOURNAL (UnstableStory-Inspired Card Layout)
    // =========================================================================

    public void openMainMenu(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        boolean musicOn = !wam.isMuted(p);
        QuestProgress qp = fm.getOrAssignQuest(p.getUniqueId());

        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.item(iconFor(mine), null, true, true, 16, 16));

        if (mine == null) {
            body.add(DialogBody.plainMessage(
                    Component.text("CHAPTER I — WANDERER  ", NamedTextColor.GOLD, TextDecoration.BOLD)
                            .append(Component.text("[NO FACTION]\n", NamedTextColor.YELLOW, TextDecoration.BOLD))
                            .append(Component.text(DIVIDER, NamedTextColor.DARK_GRAY))
                            .append(Component.text("You roam unclaimed wilds. Join a kingdom to rise through the ranks or found your own empire.\n\n", NamedTextColor.GRAY))
                            .append(Component.text("ACTIVE TRIAL (LV." + qp.level + "): ", NamedTextColor.AQUA, TextDecoration.BOLD))
                            .append(Component.text(qp.type.title + " [" + qp.progress + "/" + qp.target + "]\n", NamedTextColor.WHITE))
                            .append(Component.text("SOUNDTRACK: ", NamedTextColor.GRAY))
                            .append(Component.text(musicOn ? "ACTIVE" : "MUTED", musicOn ? NamedTextColor.GREEN : NamedTextColor.RED))
            ));
        } else {
            FactionRole role = mine.getRole(p.getUniqueId());
            String roleName = role != null ? role.display : "Member";
            NamedTextColor roleColor = role != null ? role.color : NamedTextColor.GREEN;
            String warsText = mine.wars.isEmpty() ? "PEACE" : String.join(", ", mine.wars);
            String allyText = mine.allies.isEmpty() ? "NONE" : String.join(", ", mine.allies);

            body.add(DialogBody.plainMessage(
                    Component.text("KINGDOM DOSSIER — ", NamedTextColor.GRAY)
                            .append(Component.text(mine.name.toUpperCase(Locale.ROOT) + " ", mine.tier().color, TextDecoration.BOLD))
                            .append(Component.text("[" + mine.tier().display.toUpperCase(Locale.ROOT) + "]\n", NamedTextColor.GOLD, TextDecoration.BOLD))
                            .append(Component.text(DIVIDER, NamedTextColor.DARK_GRAY))
                            .append(Component.text("PLAYING AS: ", NamedTextColor.GRAY))
                            .append(Component.text(p.getName(), NamedTextColor.WHITE, TextDecoration.BOLD))
                            .append(Component.text("  [" + roleName.toUpperCase(Locale.ROOT) + "]\n", roleColor, TextDecoration.BOLD))
                            .append(Component.text("TREASURY: ", NamedTextColor.GRAY))
                            .append(Component.text("$" + (int) mine.treasury, NamedTextColor.GREEN))
                            .append(Component.text("   |   GARRISON: ", NamedTextColor.GRAY))
                            .append(Component.text(bm.countBots(mine) + " (+" + mine.bonusCitizens + " Conq)\n", NamedTextColor.AQUA))
                            .append(Component.text("ALLIES: ", NamedTextColor.GRAY))
                            .append(Component.text(allyText, NamedTextColor.AQUA))
                            .append(Component.text("   |   WARS: ", NamedTextColor.GRAY))
                            .append(Component.text(warsText + "\n", mine.wars.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED))
                            .append(Component.text(DIVIDER, NamedTextColor.DARK_GRAY))
                            .append(Component.text("ACTIVE QUEST LV." + qp.level + ": ", NamedTextColor.GOLD, TextDecoration.BOLD))
                            .append(Component.text(qp.type.title + " (" + qp.progress + "/" + qp.target + ")   |   ", NamedTextColor.WHITE))
                            .append(Component.text("MUSIC: " + (musicOn ? "ON" : "OFF"), musicOn ? NamedTextColor.GREEN : NamedTextColor.RED))
            ));
        }

        List<ActionButton> actions = new ArrayList<>();
        actions.add(ActionButton.create(
                Component.text("▶ CODEX: ALL KINGDOMS (" + fm.all().size() + ")", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Browse kingdoms, alliances, wars, trades & stealth targets."),
                165, run(p, this::openFactionList)));

        actions.add(ActionButton.create(
                Component.text("▶ ACTIVE QUEST (LV." + qp.level + ")", NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Track quest progress, turn in supplies, or reroll."),
                165, run(p, this::openQuestDialog)));

        if (mine == null) {
            actions.add(ActionButton.create(
                    Component.text("▶ FOUND NEW FACTION", NamedTextColor.GREEN, TextDecoration.BOLD),
                    null, 165, run(p, this::openCreateFactionDialog)));
        } else {
            actions.add(ActionButton.create(
                    Component.text("▶ MANAGE " + mine.name.toUpperCase(Locale.ROOT), NamedTextColor.GREEN, TextDecoration.BOLD),
                    null, 165, run(p, player -> openFactionDetail(player, mine))));
            actions.add(ActionButton.create(
                    Component.text("▶ MISSIONS & SQUADS", NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text("Command guards or launch Assault & Stealth Invisibility Missions."),
                    165, run(p, this::openArmyAndMissionsDialog)));
            actions.add(ActionButton.create(
                    Component.text("▶ ROSTER & RANKS", NamedTextColor.AQUA),
                    null, 165, run(p, this::openRosterDialog)));
            actions.add(ActionButton.create(
                    Component.text("▶ TRADE BOARD", NamedTextColor.GOLD),
                    Component.text("Accept live offers or trade resources with other factions."),
                    165, run(p, this::openTradeBoard)));
            Integer ownedPlot = mine.getOwnedPlot(p.getUniqueId());
            if (ownedPlot != null) {
                actions.add(ActionButton.create(
                        Component.text("▶ TP TO HOUSE (#" + (ownedPlot + 1) + ")", NamedTextColor.GREEN),
                        null, 165, run(p, player -> {
                            Location loc = BaseBuilder.getPlotCenter(mine, ownedPlot);
                            if (loc != null) player.teleport(loc.clone().add(0, 0.5, 4));
                        })));
            }
        }

        actions.add(ActionButton.create(
                Component.text("▶ CLAIM KITS (/lf kit)", NamedTextColor.AQUA, TextDecoration.BOLD),
                null, 165, run(p, npcUI::giveStarterKit)));
        actions.add(ActionButton.create(
                Component.text("▶ SOUNDTRACK & TEST", NamedTextColor.LIGHT_PURPLE),
                null, 165, run(p, this::openAudioDialog)));
        actions.add(ActionButton.create(
                Component.text("CLASSIC CHEST GUI", NamedTextColor.GRAY),
                null, 165, run(p, plugin::openChestGui)));

        ActionButton close = ActionButton.create(Component.text("CLOSE", NamedTextColor.WHITE), null, 140, null);
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("LIVING FACTIONS  —  STORY & CODEX", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE).body(body).build())
                .type(DialogType.multiAction(actions, close, 2)));
        p.showDialog(dialog);
    }

    // =========================================================================
    // CODEX / FACTION DIRECTORY & DOSSIER
    // =========================================================================

    public void openFactionList(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        List<ActionButton> buttons = new ArrayList<>();

        for (Faction f : fm.all()) {
            String badge = "[NEUTRAL] ";
            NamedTextColor badgeColor = NamedTextColor.GRAY;
            if (f == mine) { badge = "[YOURS] "; badgeColor = NamedTextColor.GREEN; }
            else if (mine != null && fm.isAllied(mine, f)) { badge = "[ALLY] "; badgeColor = NamedTextColor.AQUA; }
            else if (mine != null && fm.isAtWar(mine, f)) { badge = "[AT WAR] "; badgeColor = NamedTextColor.RED; }
            else if (mine != null && mine.pendingAllies.contains(f.name)) { badge = "[ALLY REQ] "; badgeColor = NamedTextColor.LIGHT_PURPLE; }

            Component label = Component.text(badge, badgeColor, TextDecoration.BOLD)
                    .append(Component.text(f.name + " [" + f.tier().display + "]", f.tier().color));

            Component tooltip = Component.text("Leader: " + f.leaderName + (f.isPlayerLed() ? " (Player)" : " (AI Boss)") + "\n", NamedTextColor.GRAY)
                    .append(Component.text("Treasury: $" + (int) f.treasury + " | Conquests: " + f.conquestWins + "\n", NamedTextColor.GREEN))
                    .append(Component.text("Allies: " + (f.allies.isEmpty() ? "None" : String.join(", ", f.allies)) + "\n", NamedTextColor.AQUA))
                    .append(Component.text("Wars: " + (f.wars.isEmpty() ? "Peaceful" : String.join(", ", f.wars)), NamedTextColor.RED));

            String facName = f.name;
            buttons.add(ActionButton.create(label, tooltip, 175, run(p, player -> {
                Faction target = fm.get(facName);
                if (target != null) openFactionDetail(player, target);
                else openFactionList(player);
            })));
        }

        ActionButton back = ActionButton.create(Component.text("← BACK TO JOURNAL", NamedTextColor.YELLOW), null, 150, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("CODEX — ALL KINGDOMS", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text("Select any kingdom to inspect its dossier, diplomacy, trades, or missions.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(buttons, back, 2)));
        p.showDialog(dialog);
    }

    public void openFactionDetail(Player p, Faction target) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        boolean isMine = mine == target;
        boolean atWar = mine != null && fm.isAtWar(mine, target);
        boolean allied = mine != null && fm.isAllied(mine, target);

        String coords = target.home() == null ? "Not set"
                : (int) target.hx + ", " + (int) target.hy + ", " + (int) target.hz + " (" + target.world + ")";
        String statusTag = isMine ? "[HOME KINGDOM]" : (atWar ? "[AT WAR]" : (allied ? "[ALLIED]" : "[NEUTRAL]"));
        NamedTextColor tagColor = isMine ? NamedTextColor.GREEN : (atWar ? NamedTextColor.RED : (allied ? NamedTextColor.AQUA : NamedTextColor.GRAY));

        List<DialogBody> body = List.of(
                DialogBody.item(iconFor(target), null, true, true, 16, 16),
                DialogBody.plainMessage(
                        Component.text(target.name.toUpperCase(Locale.ROOT) + "  ", target.tier().color, TextDecoration.BOLD)
                                .append(Component.text(statusTag + " [" + target.tier().display + "]\n", tagColor, TextDecoration.BOLD))
                                .append(Component.text(DIVIDER, NamedTextColor.DARK_GRAY))
                                .append(Component.text("LEADER: ", NamedTextColor.GRAY))
                                .append(Component.text(target.leaderName + (target.isPlayerLed() ? " (Player)\n" : " (AI Boss)\n"), NamedTextColor.WHITE))
                                .append(Component.text("TREASURY: ", NamedTextColor.GRAY))
                                .append(Component.text("$" + (int) target.treasury, NamedTextColor.GREEN))
                                .append(Component.text("   |   CONQUESTS: ", NamedTextColor.GRAY))
                                .append(Component.text(target.conquestWins + "\n", NamedTextColor.GOLD))
                                .append(Component.text("GARRISON: ", NamedTextColor.GRAY))
                                .append(Component.text(bm.countBots(target) + " (+" + target.bonusCitizens + " Bonus)   |   CLAIMS: " + target.claims.size() + "\n", NamedTextColor.AQUA))
                                .append(Component.text("KEEP COORDS: ", NamedTextColor.GRAY)).append(Component.text(coords + "\n", NamedTextColor.WHITE))
                                .append(Component.text("ALLIES: ", NamedTextColor.GRAY))
                                .append(Component.text((target.allies.isEmpty() ? "None" : String.join(", ", target.allies)) + "\n", NamedTextColor.AQUA))
                                .append(Component.text("WARS: ", NamedTextColor.GRAY))
                                .append(Component.text(target.wars.isEmpty() ? "Peaceful" : String.join(", ", target.wars),
                                        target.wars.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED))
                )
        );

        String targetName = target.name;
        List<ActionButton> actions = new ArrayList<>();

        if (mine == null) {
            actions.add(ActionButton.create(Component.text("▶ JOIN " + targetName.toUpperCase(Locale.ROOT), NamedTextColor.GREEN, TextDecoration.BOLD),
                    null, 165, run(p, player -> {
                        player.performCommand("lf join " + targetName);
                        Faction ref = fm.get(targetName);
                        if (ref != null) openFactionDetail(player, ref);
                    })));
        } else if (isMine) {
            if (!target.isPlayerLed()) {
                actions.add(ActionButton.create(Component.text("▶ START COUP DUEL", NamedTextColor.GOLD, TextDecoration.BOLD),
                        null, 165, run(p, player -> player.performCommand("lf coup"))));
            }
            if (mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
                actions.add(ActionButton.create(Component.text("▶ CLAIM THIS CHUNK", NamedTextColor.AQUA),
                        null, 165, run(p, player -> {
                            player.performCommand("lf claim");
                            openFactionDetail(player, target);
                        })));
            }
            if (mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
                actions.add(ActionButton.create(Component.text("▶ SET HOME & BUILD", NamedTextColor.GREEN),
                        null, 165, run(p, player -> player.performCommand("lf sethome"))));
            }
            if (mine.hasRole(p.getUniqueId(), FactionRole.GENERAL)) {
                actions.add(ActionButton.create(Component.text("▶ REBUILD KINGDOM", NamedTextColor.YELLOW),
                        null, 165, run(p, player -> player.performCommand("lf buildbase " + targetName))));
            }
            actions.add(ActionButton.create(Component.text("LEAVE FACTION", NamedTextColor.RED),
                    null, 165, run(p, player -> openConfirm(player, "Leave " + targetName + "?",
                            "Leave " + targetName + " and reset your faction rank?",
                            c -> { c.performCommand("lf leave"); openMainMenu(c); },
                            c -> openFactionDetail(c, target)))));
        } else {
            boolean isOfficer = mine.hasRole(p.getUniqueId(), FactionRole.OFFICER);
            boolean isGeneral = mine.hasRole(p.getUniqueId(), FactionRole.GENERAL);
            boolean isLeader = mine.hasRole(p.getUniqueId(), FactionRole.LEADER);

            if (atWar) {
                if (isGeneral) {
                    actions.add(ActionButton.create(Component.text("▶ LAUNCH ASSAULT SQUAD", NamedTextColor.RED, TextDecoration.BOLD),
                            Component.text("Summon faction soldiers beside you to attack " + targetName + "!"),
                            170, run(p, player -> player.performCommand("lf mission attack " + targetName))));
                    actions.add(ActionButton.create(Component.text("▶ CHALLENGE CONQUEST BOSS", NamedTextColor.GOLD, TextDecoration.BOLD),
                            Component.text("Defeat their Boss near their Keep to annex land, citizens & treasury!"),
                            170, run(p, player -> player.performCommand("lf conquest " + targetName))));
                }
                if (isOfficer) {
                    actions.add(ActionButton.create(Component.text("▶ MAKE PEACE", NamedTextColor.GREEN, TextDecoration.BOLD),
                            null, 170, run(p, player -> openConfirm(player, "Make Peace with " + targetName + "?",
                                    "End hostilities with " + targetName + "?",
                                    c -> { c.performCommand("lf peace " + targetName); openFactionDetail(c, target); },
                                    c -> openFactionDetail(c, target)))));
                }
            } else {
                if (isGeneral && !allied) {
                    actions.add(ActionButton.create(Component.text("▶ STEALTH HEIST MISSION", NamedTextColor.DARK_AQUA, TextDecoration.BOLD),
                            Component.text("2m Invisibility + 3 Shadow Scouts to rob " + targetName + "'s Keep chests!"),
                            170, run(p, player -> player.performCommand("lf mission stealth " + targetName))));
                }
                if (isOfficer) {
                    actions.add(ActionButton.create(Component.text("▶ PROPOSE TRADE", NamedTextColor.GOLD),
                            allied ? Component.text("Allied 25% discount active!") : Component.text("Trade resources or treasury with " + targetName),
                            170, run(p, player -> openProposeTradeDialog(player, target))));
                }
                if (isLeader) {
                    if (allied) {
                        actions.add(ActionButton.create(Component.text("BREAK ALLIANCE", NamedTextColor.RED),
                                null, 170, run(p, player -> openConfirm(player, "Break Alliance with " + targetName + "?",
                                        "End your mutual alliance?",
                                        c -> { c.performCommand("lf unally " + targetName); openFactionDetail(c, target); },
                                        c -> openFactionDetail(c, target)))));
                    } else {
                        String allyLabel = mine.pendingAllies.contains(targetName) ? "▶ ACCEPT ALLIANCE!" : "▶ REQUEST ALLIANCE";
                        actions.add(ActionButton.create(Component.text(allyLabel, NamedTextColor.AQUA, TextDecoration.BOLD),
                                null, 170, run(p, player -> {
                                    player.performCommand("lf ally " + targetName);
                                    openFactionDetail(player, target);
                                })));
                    }
                }
                if (isOfficer && !allied) {
                    actions.add(ActionButton.create(Component.text("▶ DECLARE WAR!", NamedTextColor.RED, TextDecoration.BOLD),
                            null, 170, run(p, player -> openConfirm(player, "Declare War on " + targetName + "?",
                                    "Allows siege block-breaking and open war against " + targetName + "!",
                                    c -> { c.performCommand("lf war " + targetName); openFactionDetail(c, target); },
                                    c -> openFactionDetail(c, target)))));
                }
            }
        }

        if (p.isOp() && target.home() != null) {
            actions.add(ActionButton.create(Component.text("ADMIN TP TO COURTYARD", NamedTextColor.LIGHT_PURPLE),
                    null, 165, run(p, player -> player.performCommand("lf tp " + targetName))));
        }

        ActionButton back = ActionButton.create(Component.text("← BACK TO CODEX", NamedTextColor.YELLOW), null, 150, run(p, this::openFactionList));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("DOSSIER — " + target.name.toUpperCase(Locale.ROOT), target.tier().color, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE).body(body).build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    // =========================================================================
    // QUESTS & RANK-UP SCREEN (Includes 2-Emerald Reroll!)
    // =========================================================================

    public void openQuestDialog(Player p) {
        QuestProgress qp = fm.getOrAssignQuest(p.getUniqueId());
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        String rankMilestone = switch (qp.level) {
            case 1 -> "Recruit → Member";
            case 2 -> "Member → Officer (unlocks War & Trading)";
            case 3 -> "Officer → General (unlocks Army & Stealth Missions)";
            default -> "+1 Bonus Citizen & Big Emerald Pouch";
        };

        List<DialogBody> body = List.of(DialogBody.plainMessage(
                Component.text("MISSION " + qp.level + "  —  " + qp.type.title.toUpperCase(Locale.ROOT) + "\n", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text("[ACTIVE]", NamedTextColor.AQUA, TextDecoration.BOLD))
                        .append(Component.text("  Progress: " + qp.progress + " / " + qp.target + "\n", NamedTextColor.GREEN, TextDecoration.BOLD))
                        .append(Component.text(DIVIDER, NamedTextColor.DARK_GRAY))
                        .append(Component.text(qp.type.description + "\n\n", NamedTextColor.WHITE))
                        .append(Component.text("COMPLETION REWARD:\n", NamedTextColor.GRAY))
                        .append(Component.text("• " + (3 + qp.level * 2) + " Emeralds + $" + (150 * qp.level) + " Treasury\n", NamedTextColor.YELLOW))
                        .append(Component.text(mine != null ? "• Promotion: " + rankMilestone : "• Join a faction to unlock Rank Promotions!", NamedTextColor.AQUA))
        ));

        List<ActionButton> actions = new ArrayList<>();
        if (qp.type == QuestType.DELIVER_SUPPLIES) {
            actions.add(ActionButton.create(
                    Component.text("▶ TURN IN IRON / LOGS / COAL", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Turns in supplies from your inventory toward your quest."),
                    200,
                    run(p, player -> {
                        String err = kmm.turnInSupplies(player);
                        if (err != null) player.sendMessage(Component.text(err, NamedTextColor.RED));
                        openQuestDialog(player);
                    })));
        }

        actions.add(ActionButton.create(
                Component.text("↻ REROLL QUEST (2 Emeralds)", NamedTextColor.LIGHT_PURPLE),
                Component.text("Swap this quest for a different objective at Level " + qp.level + "."),
                200,
                run(p, player -> {
                    String err = kmm.rerollQuest(player);
                    if (err != null) player.sendMessage(Component.text(err, NamedTextColor.RED));
                    openQuestDialog(player);
                })));

        ActionButton back = ActionButton.create(Component.text("← BACK TO JOURNAL", NamedTextColor.YELLOW), null, 150, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("STORY TRIALS & RANK-UP", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE).body(body).build())
                .type(DialogType.multiAction(actions, back, 1)));
        p.showDialog(dialog);
    }

    // =========================================================================
    // ARMY ORDERS & GENERAL+ MISSIONS
    // =========================================================================

    public void openArmyAndMissionsDialog(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) { openMainMenu(p); return; }
        SquadOrder cur = bm.getSquadOrder(mine);
        boolean isGeneral = mine.hasRole(p.getUniqueId(), FactionRole.GENERAL);

        List<ActionButton> actions = new ArrayList<>();
        for (SquadOrder ord : SquadOrder.values()) {
            boolean active = ord == cur;
            actions.add(ActionButton.create(
                    Component.text((active ? "★ " : "") + "ORDER: " + ord.name(), active ? NamedTextColor.GREEN : NamedTextColor.YELLOW),
                    null, 155,
                    run(p, player -> {
                        if (!mine.hasRole(player.getUniqueId(), FactionRole.OFFICER)) {
                            player.sendMessage(Component.text("Only Officers+ can issue squad orders!", NamedTextColor.RED));
                            return;
                        }
                        bm.setSquadOrder(mine, ord, player);
                        player.sendMessage(Component.text("Squad order set to " + ord.name() + "!", NamedTextColor.GREEN));
                        openArmyAndMissionsDialog(player);
                    })));
        }

        if (isGeneral) {
            for (String warName : mine.wars) {
                actions.add(ActionButton.create(
                        Component.text("▶ ASSAULT: " + warName.toUpperCase(Locale.ROOT), NamedTextColor.RED, TextDecoration.BOLD),
                        Component.text("Deploy an assault squad behind you!"),
                        160, run(p, player -> player.performCommand("lf mission attack " + warName))));
            }
            for (Faction f : fm.all()) {
                if (f != mine && !fm.isAllied(mine, f)) {
                    String fn = f.name;
                    actions.add(ActionButton.create(
                            Component.text("▶ STEALTH HEIST: " + fn, NamedTextColor.DARK_AQUA),
                            Component.text("2m Invisibility + 3 Shadow Scouts to steal from " + fn + "!"),
                            160, run(p, player -> player.performCommand("lf mission stealth " + fn))));
                }
            }
        }

        ActionButton back = ActionButton.create(Component.text("← BACK TO JOURNAL", NamedTextColor.YELLOW), null, 150, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("ARMY ORDERS & MISSIONS", NamedTextColor.RED, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(
                                "CURRENT SQUAD ORDER: " + cur.name() + "\n"
                                        + DIVIDER
                                        + (isGeneral ? "As General+, deploy Assault Squads against war enemies or Stealth Heists against rivals!"
                                        : "Reach General rank (Quest Lv.3) to lead Assault & Stealth Missions!"), NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    // =========================================================================
    // ROSTER & RANKS
    // =========================================================================

    public void openRosterDialog(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) { openMainMenu(p); return; }
        boolean canManage = mine.hasRole(p.getUniqueId(), FactionRole.OFFICER);

        List<ActionButton> actions = new ArrayList<>();
        for (UUID uid : mine.members) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(uid);
            String mName = op.getName() != null ? op.getName() : uid.toString().substring(0, 8);
            FactionRole role = mine.getRole(uid);
            if (role == null) role = FactionRole.RECRUIT;
            actions.add(ActionButton.create(
                    Component.text(mName + " [" + role.display.toUpperCase(Locale.ROOT) + "]", role.color),
                    canManage ? Component.text("Click to Promote / Demote") : null,
                    165, canManage ? run(p, player -> openMemberRankDialog(player, mine, uid, mName)) : null));
        }

        ActionButton back = ActionButton.create(Component.text("← BACK TO JOURNAL", NamedTextColor.YELLOW), null, 150, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(mine.name.toUpperCase(Locale.ROOT) + " — ROSTER", NamedTextColor.AQUA, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text("Members rank up automatically via Quests or Officer/Leader promotion.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    private void openMemberRankDialog(Player p, Faction mine, UUID targetId, String targetName) {
        FactionRole cur = mine.getRole(targetId);
        if (cur == null) cur = FactionRole.RECRUIT;
        List<ActionButton> actions = new ArrayList<>();
        if (mine.hasRole(p.getUniqueId(), FactionRole.LEADER) || cur == FactionRole.RECRUIT) {
            actions.add(ActionButton.create(Component.text("▲ PROMOTE " + targetName, NamedTextColor.GREEN, TextDecoration.BOLD),
                    null, 170, run(p, player -> {
                        String err = fm.promoteMember(mine, targetId);
                        player.sendMessage(err != null ? Component.text(err, NamedTextColor.RED)
                                : Component.text("Promoted " + targetName + " to " + mine.getRole(targetId).display + "!", NamedTextColor.GREEN));
                        openRosterDialog(player);
                    })));
        }
        if (mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
            actions.add(ActionButton.create(Component.text("▼ DEMOTE " + targetName, NamedTextColor.RED),
                    null, 170, run(p, player -> {
                        String err = fm.demoteMember(mine, targetId);
                        player.sendMessage(err != null ? Component.text(err, NamedTextColor.RED)
                                : Component.text("Demoted " + targetName + " to " + mine.getRole(targetId).display + ".", NamedTextColor.YELLOW));
                        openRosterDialog(player);
                    })));
        }
        ActionButton back = ActionButton.create(Component.text("← BACK", NamedTextColor.YELLOW), null, 140, run(p, this::openRosterDialog));
        final String curDisp = cur.display;
        final NamedTextColor curCol = cur.color;
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("RANK: " + targetName + " (" + curDisp + ")", curCol, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE).build())
                .type(DialogType.multiAction(actions, back, 1)));
        p.showDialog(dialog);
    }

    // =========================================================================
    // INTER-FACTION TRADE BOARD
    // =========================================================================

    public void openTradeBoard(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) { openMainMenu(p); return; }

        List<TradeOffer> incoming = kmm.getPendingTradesFor(mine);
        List<ActionButton> actions = new ArrayList<>();

        for (TradeOffer off : incoming) {
            actions.add(ActionButton.create(
                    Component.text("✔ ACCEPT [" + off.id + "] from " + off.fromFaction, NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Receive " + off.offerAmount + "x " + off.offerGood.display
                            + " for " + off.requestAmount + "x " + off.requestGood.display),
                    210, run(p, player -> {
                        String err = kmm.acceptTrade(player, off.id);
                        if (err != null) player.sendMessage(Component.text(err, NamedTextColor.RED));
                        openTradeBoard(player);
                    })));
        }

        if (mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
            for (Faction f : fm.all()) {
                if (f != mine && !fm.isAtWar(mine, f)) {
                    String fn = f.name;
                    boolean ally = fm.isAllied(mine, f);
                    actions.add(ActionButton.create(
                            Component.text((ally ? "🤝 [ALLY] " : "▶ ") + "Trade: " + fn, ally ? NamedTextColor.AQUA : NamedTextColor.GOLD),
                            null, 165, run(p, player -> {
                                Faction target = fm.get(fn);
                                if (target != null) openProposeTradeDialog(player, target);
                            })));
                }
            }
        }

        ActionButton back = ActionButton.create(Component.text("← BACK TO JOURNAL", NamedTextColor.YELLOW), null, 150, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("INTER-FACTION TRADE BOARD", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(
                                "Incoming Offers: " + incoming.size() + "   |   Allies receive a 25% trade bonus!", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    public void openProposeTradeDialog(Player p, Faction target) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) return;
        boolean allied = fm.isAllied(mine, target);

        List<ActionButton> actions = List.of(
                tradeBtn(p, target, TradeGood.LOGS, 16, TradeGood.TREASURY, allied ? 120 : 95, "Give 16 Logs → +Treasury"),
                tradeBtn(p, target, TradeGood.IRON, 8, TradeGood.TREASURY, allied ? 180 : 140, "Give 8 Iron → +Treasury"),
                tradeBtn(p, target, TradeGood.DIAMONDS, 2, TradeGood.TREASURY, allied ? 275 : 220, "Give 2 Diamonds → +Treasury"),
                tradeBtn(p, target, TradeGood.COAL, 16, TradeGood.EMERALDS, allied ? 3 : 2, "Give 16 Coal → Emeralds"),
                tradeBtn(p, target, TradeGood.TREASURY, allied ? 120 : 150, TradeGood.IRON, 8, "Pay Treasury → Buy 8 Iron"),
                tradeBtn(p, target, TradeGood.TREASURY, allied ? 175 : 220, TradeGood.DIAMONDS, 2, "Pay Treasury → Buy 2 Diamonds"),
                tradeBtn(p, target, TradeGood.TREASURY, allied ? 100 : 130, TradeGood.FOOD, 16, "Pay Treasury → Buy 16 Steak"),
                tradeBtn(p, target, TradeGood.TREASURY, allied ? 140 : 180, TradeGood.EMERALDS, 4, "Pay Treasury → Buy 4 Emeralds")
        );

        ActionButton back = ActionButton.create(Component.text("← BACK", NamedTextColor.YELLOW), null, 140, run(p, this::openTradeBoard));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("TRADE WITH " + target.name.toUpperCase(Locale.ROOT), NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(
                                (allied ? "🤝 Ally Bonus Active (25% better rates!)\n" : "")
                                        + "Your Treasury: $" + (int) mine.treasury + "   |   Their Treasury: $" + (int) target.treasury, NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    private ActionButton tradeBtn(Player p, Faction target, TradeGood offer, int offerAmt, TradeGood req, int reqAmt, String label) {
        return ActionButton.create(
                Component.text(label + " (" + offerAmt + " ⇄ " + reqAmt + ")", NamedTextColor.GREEN),
                null, 195,
                run(p, player -> {
                    String err = kmm.proposeTrade(player, target, offer, offerAmt, req, reqAmt);
                    if (err != null) player.sendMessage(Component.text(err, NamedTextColor.RED));
                    openProposeTradeDialog(player, target);
                }));
    }

    // =========================================================================
    // CREATE FACTION, AUDIO TEST & CONFIRMATION
    // =========================================================================

    public void openCreateFactionDialog(Player p) {
        UUID id = p.getUniqueId();
        ActionButton createBtn = ActionButton.create(
                Component.text("▶ FOUND FACTION", NamedTextColor.GREEN, TextDecoration.BOLD),
                null, 150,
                DialogAction.customClick((view, audience) -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player == null || !player.isOnline()) return;
                    String raw = view.getText("faction_name");
                    String name = raw == null ? "" : raw.trim();
                    String err = fm.create(player, name);
                    if (err != null) {
                        player.sendMessage(Component.text(err, NamedTextColor.RED));
                        openCreateFactionDialog(player);
                    } else {
                        player.sendMessage(Component.text("Created faction " + name + "!", NamedTextColor.GREEN));
                        openMainMenu(player);
                    }
                }, once()));
        ActionButton cancelBtn = ActionButton.create(Component.text("CANCEL", NamedTextColor.GRAY), null, 140, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("FOUND A NEW KINGDOM", NamedTextColor.GREEN, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text("Your starter outpost will be built at your current location with $500 treasury.", NamedTextColor.GRAY))))
                        .inputs(List.of(DialogInput.text("faction_name", Component.text("Faction Name (3-16 chars: letters, numbers, _)"))
                                .width(220).maxLength(16).labelVisible(true).build()))
                        .build())
                .type(DialogType.confirmation(createBtn, cancelBtn)));
        p.showDialog(dialog);
    }

    public void openAudioDialog(Player p) {
        boolean musicOn = !wam.isMuted(p);
        List<ActionButton> actions = List.of(
                ActionButton.create(Component.text(musicOn ? "COMBAT MUSIC: ON (Click to Mute)" : "COMBAT MUSIC: MUTED (Click to Enable)",
                                musicOn ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD),
                        null, 200, run(p, player -> { wam.toggleMusic(player); openAudioDialog(player); })),
                ActionButton.create(Component.text("▶ Test War Theme (tiny aether rat)", NamedTextColor.AQUA),
                        null, 200, run(p, player -> { wam.previewTrack(player, "war"); openAudioDialog(player); })),
                ActionButton.create(Component.text("▶ Test Boss Theme (tiny fire rat)", NamedTextColor.GOLD),
                        null, 200, run(p, player -> { wam.previewTrack(player, "boss"); openAudioDialog(player); })),
                ActionButton.create(Component.text("■ Stop Audio Preview", NamedTextColor.GRAY),
                        null, 200, run(p, player -> { wam.stopPreview(player); openAudioDialog(player); }))
        );
        ActionButton back = ActionButton.create(Component.text("← BACK TO JOURNAL", NamedTextColor.YELLOW), null, 150, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("SOUNDTRACK & AUDIO TEST", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text("Requires the LivingFactions resource pack + Jukebox/Note Blocks slider up.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 1)));
        p.showDialog(dialog);
    }

    private void openConfirm(Player p, String title, String message, Consumer<Player> onConfirm, Consumer<Player> onCancel) {
        ActionButton yes = ActionButton.create(Component.text("CONFIRM", NamedTextColor.GREEN, TextDecoration.BOLD), null, 140, run(p, onConfirm));
        ActionButton no = ActionButton.create(Component.text("CANCEL", NamedTextColor.RED), null, 140, run(p, onCancel));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(title, NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(message, NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.confirmation(yes, no)));
        p.showDialog(dialog);
    }
}
