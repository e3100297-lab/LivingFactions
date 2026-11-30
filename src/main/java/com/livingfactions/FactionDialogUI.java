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

    /** Top-level tabs. They sit in the first row of the button grid, so every tabbed screen uses TAB_COLUMNS columns. */
    private enum Tab {
        JOURNAL("Journal"), KINGDOMS("Kingdoms"), QUESTS("Quests"), ARMY("Army");

        final String label;

        Tab(String label) {
            this.label = label;
        }
    }

    private static final int TAB_COLUMNS = Tab.values().length;
    private static final int GRID_W = 118; // width of every button on a tabbed screen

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
    // JOURNAL STYLE HELPERS
    // =========================================================================

    private static String money(double v) {
        return String.format(Locale.US, "%,d", (long) v);
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }

    /** Dialog title:  ✦ TEXT ✦ */
    private Component title(String text, NamedTextColor color) {
        return Component.text("✦ ", NamedTextColor.GRAY)
                .append(Component.text(text, color, TextDecoration.BOLD))
                .append(Component.text(" ✦", NamedTextColor.GRAY));
    }

    /** Section header:  ──  TEXT  ── */
    private Component header(String text) {
        return Component.text("──  ", NamedTextColor.DARK_GRAY)
                .append(Component.text(text, NamedTextColor.GRAY, TextDecoration.BOLD))
                .append(Component.text("  ──", NamedTextColor.DARK_GRAY));
    }

    private DialogBody headerBody(String text) {
        return DialogBody.plainMessage(header(text));
    }

    /** "Key: value" line that ends with a newline. */
    private Component kv(String key, String value, NamedTextColor valueColor) {
        return Component.text(key + ": ", NamedTextColor.GRAY)
                .append(Component.text(value, valueColor))
                .append(Component.newline());
    }

    private Component bar(int cur, int max, int cells, NamedTextColor fill) {
        int filled = max <= 0 ? 0 : (int) Math.round(cells * Math.min(1.0, (double) cur / max));
        return Component.text("█".repeat(filled), fill)
                .append(Component.text("░".repeat(Math.max(0, cells - filled)), NamedTextColor.DARK_GRAY));
    }

    /** Detail pane: big item icon on the left, rich text on the right. */
    private DialogBody card(ItemStack icon, Component text) {
        return DialogBody.item(icon, DialogBody.plainMessage(text), false, false, 32, 32);
    }

    /** Colored accent chips, like the "ALSO IN THIS MISSION" row: ▎Name  ▎Name */
    private Component chips(Collection<String> names, NamedTextColor accent) {
        if (names.isEmpty()) return Component.text("None", NamedTextColor.DARK_GRAY);
        Component c = Component.empty();
        for (String n : names) {
            c = c.append(Component.text("▎", accent)).append(Component.text(n + "   ", NamedTextColor.WHITE));
        }
        return c;
    }

    private String gradeLetter(Faction f) {
        return switch (f.tier()) {
            case EMPIRE -> "S";
            case RICH -> "A";
            case SETTLER -> "B";
            case POOR -> "C";
        };
    }

    private NamedTextColor gradeColor(Faction f) {
        return switch (f.tier()) {
            case EMPIRE -> NamedTextColor.GOLD;
            case RICH -> NamedTextColor.GREEN;
            case SETTLER -> NamedTextColor.AQUA;
            case POOR -> NamedTextColor.GRAY;
        };
    }

    private NamedTextColor relationColor(Faction mine, Faction f) {
        if (f == mine) return NamedTextColor.GREEN;
        if (mine != null && fm.isAllied(mine, f)) return NamedTextColor.AQUA;
        if (mine != null && fm.isAtWar(mine, f)) return NamedTextColor.RED;
        if (mine != null && mine.pendingAllies.contains(f.name)) return NamedTextColor.LIGHT_PURPLE;
        return NamedTextColor.DARK_GRAY;
    }

    private Component relationTag(Faction mine, Faction f) {
        if (f == mine) return Component.text("[YOURS]", NamedTextColor.GREEN, TextDecoration.BOLD);
        if (mine != null && fm.isAllied(mine, f)) return Component.text("[ALLY]", NamedTextColor.AQUA, TextDecoration.BOLD);
        if (mine != null && fm.isAtWar(mine, f)) return Component.text("[AT WAR]", NamedTextColor.RED, TextDecoration.BOLD);
        if (mine != null && mine.pendingAllies.contains(f.name)) return Component.text("[ALLY REQUEST]", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD);
        return Component.text("[NEUTRAL]", NamedTextColor.GRAY);
    }

    /** Detail pane text: title + rating, badge row, then the key facts. */
    private Component factionSummary(Faction mine, Faction f) {
        return Component.empty()
                .append(Component.text(f.name + "  ", f.tier().color, TextDecoration.BOLD))
                .append(Component.text(gradeLetter(f) + "\n", gradeColor(f), TextDecoration.BOLD))
                .append(Component.text(f.tier().display + " Kingdom  ", NamedTextColor.GRAY))
                .append(relationTag(mine, f))
                .append(Component.newline())
                .append(kv("Leader", f.leaderName + (f.isPlayerLed() ? " (Player)" : " (AI Boss)"), NamedTextColor.WHITE))
                .append(kv("Treasury", "$" + money(f.treasury), NamedTextColor.GREEN))
                .append(kv("Conquests", String.valueOf(f.conquestWins), NamedTextColor.GOLD))
                .append(kv("Bots", bm.countBots(f) + " (+" + f.bonusCitizens + " bonus)", NamedTextColor.AQUA));
    }

    private Component questSummary(QuestProgress qp) {
        return Component.empty()
                .append(Component.text("Level " + qp.level + " · " + qp.type.title + "\n", NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text(qp.type.description + "\n", NamedTextColor.WHITE))
                .append(bar(qp.progress, qp.target, 12, NamedTextColor.GREEN))
                .append(Component.text("  " + qp.progress + "/" + qp.target, NamedTextColor.GREEN, TextDecoration.BOLD));
    }

    private Component rankPath(int level) {
        String[] steps = {"Recruit", "Member", "Officer", "General", "Champion"};
        int goal = Math.min(level, 4);
        Component c = Component.empty();
        for (int i = 0; i < steps.length; i++) {
            NamedTextColor col = i < goal ? NamedTextColor.GREEN : (i == goal ? NamedTextColor.GOLD : NamedTextColor.DARK_GRAY);
            if (i > 0) c = c.append(Component.text(" ▸ ", NamedTextColor.DARK_GRAY));
            Component part = Component.text(steps[i], col);
            if (i == goal) part = part.decorate(TextDecoration.BOLD);
            c = c.append(part);
        }
        return c;
    }

    /** Bottom status line, like the "Party: ..." strip. */
    private DialogBody statusBody(Player p, Faction mine) {
        boolean musicOn = !wam.isMuted(p);
        String who = mine == null ? "Wanderer" : mine.getRole(p.getUniqueId()).display + " of " + mine.name;
        return DialogBody.plainMessage(Component.text("Playing as " + p.getName() + "  ·  " + who
                + "  ·  Music " + (musicOn ? "ON" : "MUTED"), NamedTextColor.DARK_GRAY));
    }

    // =========================================================================
    // TAB BAR
    // =========================================================================

    private List<ActionButton> tabBar(Player p, Tab active) {
        List<ActionButton> tabs = new ArrayList<>();
        for (Tab t : Tab.values()) {
            Component label = t == active
                    ? Component.text(t.label, NamedTextColor.WHITE, TextDecoration.BOLD, TextDecoration.UNDERLINED)
                    : Component.text(t.label, NamedTextColor.GRAY);
            tabs.add(ActionButton.create(label, null, GRID_W, run(p, player -> openTab(player, t))));
        }
        return tabs;
    }

    private void openTab(Player p, Tab tab) {
        switch (tab) {
            case JOURNAL -> openMainMenu(p);
            case KINGDOMS -> openFactionList(p);
            case QUESTS -> openQuestDialog(p);
            case ARMY -> openArmyAndMissionsDialog(p);
        }
    }

    private void showTabbed(Player p, Tab active, Component dialogTitle, List<DialogBody> body, List<ActionButton> content) {
        List<ActionButton> all = new ArrayList<>(tabBar(p, active));
        all.addAll(content);
        ActionButton close = ActionButton.create(Component.text("Close", NamedTextColor.WHITE), null, 140, null);
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(dialogTitle)
                        .canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body).build())
                .type(DialogType.multiAction(all, close, TAB_COLUMNS)));
        p.showDialog(dialog);
    }

    private ActionButton gridButton(Component label, Component tooltip, DialogAction action) {
        return ActionButton.create(label, tooltip, GRID_W, action);
    }

    // =========================================================================
    // TAB: JOURNAL
    // =========================================================================

    public void openMainMenu(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        QuestProgress qp = fm.getOrAssignQuest(p.getUniqueId());

        List<DialogBody> body = new ArrayList<>();
        body.add(headerBody("PART I — YOUR STANDING"));

        if (mine == null) {
            body.add(card(iconFor(null), Component.empty()
                    .append(Component.text("Wanderer\n", NamedTextColor.YELLOW, TextDecoration.BOLD))
                    .append(Component.text("You serve no banner yet. Join a kingdom or found your own.", NamedTextColor.GRAY))));
        } else {
            FactionRole role = mine.getRole(p.getUniqueId());
            body.add(card(iconFor(mine), Component.empty()
                    .append(Component.text(mine.name + "  ", mine.tier().color, TextDecoration.BOLD))
                    .append(Component.text(gradeLetter(mine) + "\n", gradeColor(mine), TextDecoration.BOLD))
                    .append(Component.text(mine.tier().display + " Kingdom · ", NamedTextColor.GRAY))
                    .append(Component.text(role.display + "\n", role.color, TextDecoration.BOLD))
                    .append(kv("Treasury", "$" + money(mine.treasury), NamedTextColor.GREEN))
                    .append(kv("Bots", bm.countBots(mine) + " (+" + mine.bonusCitizens + " conquest)", NamedTextColor.AQUA))));
            body.add(headerBody("ALLIES"));
            body.add(DialogBody.plainMessage(chips(mine.allies, NamedTextColor.AQUA)));
            body.add(headerBody("AT WAR WITH"));
            body.add(DialogBody.plainMessage(chips(mine.wars, NamedTextColor.RED)));
        }

        body.add(headerBody("PART II — ACTIVE QUEST"));
        body.add(card(new ItemStack(Material.WRITABLE_BOOK), questSummary(qp)));
        body.add(statusBody(p, mine));

        List<ActionButton> actions = new ArrayList<>();
        actions.add(gridButton(
                Component.text("▶ Continue Quest", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text("Open your quest log (Lv." + qp.level + ")."),
                run(p, this::openQuestDialog)));

        if (mine == null) {
            actions.add(gridButton(Component.text("Create Faction", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Found your own kingdom."), run(p, this::openCreateFactionDialog)));
        } else {
            actions.add(gridButton(Component.text("Manage", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Open " + mine.name + "'s dossier."), run(p, player -> openFactionDetail(player, mine))));
            actions.add(gridButton(Component.text("Roster", NamedTextColor.AQUA),
                    Component.text("Members and ranks."), run(p, this::openRosterDialog)));
            actions.add(gridButton(Component.text("Trade Board", NamedTextColor.GOLD),
                    Component.text("Incoming offers and trades with other kingdoms."), run(p, this::openTradeBoard)));
            Integer ownedPlot = mine.getOwnedPlot(p.getUniqueId());
            if (ownedPlot != null) {
                actions.add(gridButton(Component.text("My House #" + (ownedPlot + 1), NamedTextColor.GREEN),
                        Component.text("Teleport to your plot."),
                        run(p, player -> {
                            Location loc = BaseBuilder.getPlotCenter(mine, ownedPlot);
                            if (loc != null) player.teleport(loc.clone().add(0, 0.5, 4));
                        })));
            }
        }

        actions.add(gridButton(Component.text("Starter Kit", NamedTextColor.AQUA, TextDecoration.BOLD),
                Component.text("Claim the PvP & food kit."), run(p, npcUI::giveStarterKit)));
        actions.add(gridButton(Component.text("Music Test", NamedTextColor.LIGHT_PURPLE),
                Component.text("Preview and toggle battle music."), run(p, this::openAudioDialog)));
        actions.add(gridButton(Component.text("Chest Menu", NamedTextColor.GRAY),
                Component.text("The classic chest GUI."), run(p, plugin::openChestGui)));

        showTabbed(p, Tab.JOURNAL, title("Dynasty Journal", NamedTextColor.GOLD), body, actions);
    }

    // =========================================================================
    // TAB: KINGDOMS (LIST + DETAIL PANE) & DOSSIER
    // =========================================================================

    public void openFactionList(Player p) {
        openFactionBrowser(p, null);
    }

    /** The selected kingdom's detail pane on top, every kingdom as a selectable row below. */
    public void openFactionBrowser(Player p, String selectedName) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        Faction picked = selectedName == null ? null : fm.get(selectedName);
        if (picked == null) picked = mine;
        if (picked == null) {
            for (Faction f : fm.all()) { picked = f; break; }
        }
        final Faction selected = picked;

        List<DialogBody> body = new ArrayList<>();
        body.add(headerBody("KINGDOM REGISTRY"));
        if (selected != null) {
            body.add(card(iconFor(selected), factionSummary(mine, selected)));
            body.add(headerBody("ALSO ALLIED WITH"));
            body.add(DialogBody.plainMessage(chips(selected.allies, NamedTextColor.AQUA)));
            body.add(headerBody("FIGHTING"));
            body.add(DialogBody.plainMessage(chips(selected.wars, NamedTextColor.RED)));
        }
        body.add(headerBody("ALL KINGDOMS (" + fm.all().size() + ")"));

        List<ActionButton> buttons = new ArrayList<>();
        if (selected != null) {
            String selName = selected.name;
            buttons.add(gridButton(Component.text("▶ Open Dossier", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Diplomacy, war, trade and missions with " + selName + "."),
                    run(p, player -> {
                        Faction target = fm.get(selName);
                        if (target != null) openFactionDetail(player, target);
                        else openFactionList(player);
                    })));
        }

        for (Faction f : fm.all()) {
            boolean isSel = f == selected;
            Component label = Component.text("■ ", relationColor(mine, f))
                    .append(isSel
                            ? Component.text(shorten(f.name, 11), NamedTextColor.WHITE, TextDecoration.BOLD)
                            : Component.text(shorten(f.name, 11), f.tier().color))
                    .append(Component.text(" " + gradeLetter(f), gradeColor(f), TextDecoration.BOLD));

            Component tooltip = Component.text(f.name + "\n", f.tier().color, TextDecoration.BOLD)
                    .append(Component.text("Leader: " + f.leaderName + (f.isPlayerLed() ? " (Player)" : " (AI Boss)") + "\n", NamedTextColor.GRAY))
                    .append(Component.text("Treasury: $" + money(f.treasury) + "\n", NamedTextColor.GREEN))
                    .append(relationTag(mine, f))
                    .append(Component.text("\nClick to select", NamedTextColor.YELLOW));

            String facName = f.name;
            buttons.add(gridButton(label, tooltip, run(p, player -> openFactionBrowser(player, facName))));
        }

        List<DialogBody> fullBody = new ArrayList<>(body);
        fullBody.add(statusBody(p, mine));
        showTabbed(p, Tab.KINGDOMS, title("All Kingdoms", NamedTextColor.GOLD), fullBody, buttons);
    }

    public void openFactionDetail(Player p, Faction target) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        boolean isMine = mine == target;
        boolean atWar = mine != null && fm.isAtWar(mine, target);
        boolean allied = mine != null && fm.isAllied(mine, target);

        String coords = target.home() == null ? "Not set"
                : (int) target.hx + ", " + (int) target.hy + ", " + (int) target.hz + " (" + target.world + ")";

        List<DialogBody> body = List.of(
                headerBody("DOSSIER"),
                card(iconFor(target), factionSummary(mine, target)),
                headerBody("ALLIES"),
                DialogBody.plainMessage(chips(target.allies, NamedTextColor.AQUA)),
                headerBody("AT WAR WITH"),
                DialogBody.plainMessage(chips(target.wars, NamedTextColor.RED)),
                headerBody("TERRITORY"),
                DialogBody.plainMessage(Component.empty()
                        .append(kv("Claimed Chunks", String.valueOf(target.claims.size()), NamedTextColor.AQUA))
                        .append(Component.text("Keep: ", NamedTextColor.GRAY))
                        .append(Component.text(coords, NamedTextColor.WHITE))),
                headerBody("DIPLOMACY & ACTIONS")
        );

        String targetName = target.name;
        List<ActionButton> actions = new ArrayList<>();

        if (mine == null) {
            actions.add(ActionButton.create(Component.text("Join " + targetName, NamedTextColor.GREEN, TextDecoration.BOLD),
                    null, 165, run(p, player -> {
                        player.performCommand("lf join " + targetName);
                        Faction ref = fm.get(targetName);
                        if (ref != null) openFactionDetail(player, ref);
                    })));
        } else if (isMine) {
            if (!target.isPlayerLed()) {
                actions.add(ActionButton.create(Component.text("Start Coup Duel", NamedTextColor.GOLD, TextDecoration.BOLD),
                        null, 165, run(p, player -> player.performCommand("lf coup"))));
            }
            if (mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
                actions.add(ActionButton.create(Component.text("Claim Current Chunk", NamedTextColor.AQUA),
                        null, 165, run(p, player -> {
                            player.performCommand("lf claim");
                            openFactionDetail(player, target);
                        })));
            }
            if (mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
                actions.add(ActionButton.create(Component.text("Set Home & Build Base", NamedTextColor.GREEN),
                        null, 165, run(p, player -> player.performCommand("lf sethome"))));
            }
            if (mine.hasRole(p.getUniqueId(), FactionRole.GENERAL)) {
                actions.add(ActionButton.create(Component.text("Rebuild / Upgrade Base", NamedTextColor.YELLOW),
                        null, 165, run(p, player -> player.performCommand("lf buildbase " + targetName))));
            }
            actions.add(ActionButton.create(Component.text("Leave Faction", NamedTextColor.RED),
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
                    actions.add(ActionButton.create(Component.text("⚔ Launch Assault Squad", NamedTextColor.RED, TextDecoration.BOLD),
                            Component.text("Summon faction soldiers beside you to attack " + targetName + "!"),
                            170, run(p, player -> player.performCommand("lf mission attack " + targetName))));
                    actions.add(ActionButton.create(Component.text("👑 Challenge Conquest Boss", NamedTextColor.GOLD, TextDecoration.BOLD),
                            Component.text("Defeat their Boss at their Keep to annex land, citizens & treasury!"),
                            170, run(p, player -> player.performCommand("lf conquest " + targetName))));
                }
                if (isOfficer) {
                    actions.add(ActionButton.create(Component.text("Make Peace", NamedTextColor.GREEN, TextDecoration.BOLD),
                            null, 170, run(p, player -> openConfirm(player, "Make Peace with " + targetName + "?",
                                    "End hostilities with " + targetName + "?",
                                    c -> { c.performCommand("lf peace " + targetName); openFactionDetail(c, target); },
                                    c -> openFactionDetail(c, target)))));
                }
            } else {
                if (isGeneral && !allied) {
                    actions.add(ActionButton.create(Component.text("🥷 Stealth Invisibility Heist", NamedTextColor.DARK_AQUA, TextDecoration.BOLD),
                            Component.text("Turn invisible with 3 Shadow Scouts to rob " + targetName + "'s Keep chests!"),
                            170, run(p, player -> player.performCommand("lf mission stealth " + targetName))));
                }
                if (isOfficer) {
                    actions.add(ActionButton.create(Component.text("🤝 Propose Resource Trade", NamedTextColor.GOLD),
                            allied ? Component.text("Allies trade at fair prices - no markup!") : Component.text("Trade resources or treasury with " + targetName),
                            170, run(p, player -> openProposeTradeDialog(player, target))));
                }
                if (isLeader) {
                    if (allied) {
                        actions.add(ActionButton.create(Component.text("Break Alliance", NamedTextColor.RED),
                                null, 170, run(p, player -> openConfirm(player, "Break Alliance with " + targetName + "?",
                                        "End your mutual alliance?",
                                        c -> { c.performCommand("lf unally " + targetName); openFactionDetail(c, target); },
                                        c -> openFactionDetail(c, target)))));
                    } else {
                        String allyLabel = mine.pendingAllies.contains(targetName) ? "Accept Alliance Request!" : "Request Alliance";
                        actions.add(ActionButton.create(Component.text(allyLabel, NamedTextColor.AQUA, TextDecoration.BOLD),
                                null, 170, run(p, player -> {
                                    player.performCommand("lf ally " + targetName);
                                    openFactionDetail(player, target);
                                })));
                    }
                }
                if (isOfficer && !allied) {
                    actions.add(ActionButton.create(Component.text("Declare War!", NamedTextColor.RED, TextDecoration.BOLD),
                            null, 170, run(p, player -> openConfirm(player, "Declare War on " + targetName + "?",
                                    "Allows siege block-breaking and open war against " + targetName + "!",
                                    c -> { c.performCommand("lf war " + targetName); openFactionDetail(c, target); },
                                    c -> openFactionDetail(c, target)))));
                }
            }
        }

        if (p.isOp() && target.home() != null) {
            actions.add(ActionButton.create(Component.text("Admin TP to Keep", NamedTextColor.LIGHT_PURPLE),
                    null, 165, run(p, player -> player.performCommand("lf tp " + targetName))));
        }

        ActionButton back = ActionButton.create(Component.text("← Back to Kingdoms", NamedTextColor.YELLOW), null, 150,
                run(p, player -> openFactionBrowser(player, targetName)));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title("Dossier: " + target.name, target.tier().color))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body).build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    // =========================================================================
    // TAB: QUESTS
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

        List<DialogBody> body = List.of(
                headerBody("QUEST LOG"),
                card(new ItemStack(Material.WRITABLE_BOOK), questSummary(qp)),
                headerBody("REWARD"),
                DialogBody.plainMessage(Component.empty()
                        .append(Component.text((3 + qp.level * 2) + " Emeralds", NamedTextColor.GREEN))
                        .append(Component.text("  +  ", NamedTextColor.DARK_GRAY))
                        .append(Component.text("$" + (150 * qp.level) + " Treasury", NamedTextColor.GOLD))
                        .append(mine != null
                                ? Component.text("\n" + rankMilestone, NamedTextColor.AQUA)
                                : Component.empty())),
                headerBody("RANK PATH"),
                DialogBody.plainMessage(rankPath(qp.level)),
                statusBody(p, mine)
        );

        List<ActionButton> actions = new ArrayList<>();
        if (qp.type == QuestType.DELIVER_SUPPLIES) {
            actions.add(gridButton(
                    Component.text("▶ Turn In Supplies", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Turns in Iron, Logs or Coal from your inventory toward your quest."),
                    run(p, player -> {
                        String err = kmm.turnInSupplies(player);
                        if (err != null) player.sendMessage(Component.text(err, NamedTextColor.RED));
                        openQuestDialog(player);
                    })));
        }

        showTabbed(p, Tab.QUESTS, title("Quests & Rank Progression", NamedTextColor.GOLD), body, actions);
    }

    // =========================================================================
    // TAB: ARMY ORDERS & GENERAL+ MISSIONS
    // =========================================================================

    public void openArmyAndMissionsDialog(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) {
            p.sendMessage(Component.text("Join a faction to command an army.", NamedTextColor.RED));
            openMainMenu(p);
            return;
        }
        SquadOrder cur = bm.getSquadOrder(mine);
        boolean isGeneral = mine.hasRole(p.getUniqueId(), FactionRole.GENERAL);

        List<ActionButton> actions = new ArrayList<>();
        for (SquadOrder ord : SquadOrder.values()) {
            boolean active = ord == cur;
            actions.add(gridButton(
                    Component.text((active ? "★ " : "") + ord.name().replace('_', ' '), active ? NamedTextColor.GREEN : NamedTextColor.YELLOW),
                    Component.text("Order your squads to " + ord.name().replace('_', ' ').toLowerCase(Locale.ROOT) + "."),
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
                actions.add(gridButton(
                        Component.text("⚔ " + shorten(warName, 12), NamedTextColor.RED, TextDecoration.BOLD),
                        Component.text("Deploy an assault squad against " + warName + "!"),
                        run(p, player -> player.performCommand("lf mission attack " + warName))));
            }
            for (Faction f : fm.all()) {
                if (f != mine && !fm.isAllied(mine, f)) {
                    String fn = f.name;
                    actions.add(gridButton(
                            Component.text("Heist " + shorten(fn, 9), NamedTextColor.DARK_AQUA),
                            Component.text("2m Invisibility + 3 Shadow Scouts to steal from " + fn + "!"),
                            run(p, player -> player.performCommand("lf mission stealth " + fn))));
                }
            }
        }

        List<DialogBody> body = List.of(
                headerBody("SQUAD COMMAND"),
                DialogBody.plainMessage(Component.empty()
                        .append(kv("Current Order", cur.name().replace('_', ' '), NamedTextColor.GOLD))
                        .append(Component.text(isGeneral
                                ? "As General+, you can deploy Assault Squads & Stealth Invisibility Heists!"
                                : "Reach General rank (Quest Lv.3) to lead Assault & Stealth Missions!", NamedTextColor.GRAY))),
                headerBody("AT WAR WITH"),
                DialogBody.plainMessage(chips(mine.wars, NamedTextColor.RED)),
                statusBody(p, mine)
        );

        showTabbed(p, Tab.ARMY, title("Army Orders & Missions", NamedTextColor.RED), body, actions);
    }

    // =========================================================================
    // ROLES & ROSTER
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
            actions.add(ActionButton.create(
                    Component.text("■ ", role.color).append(Component.text(mName + " [" + role.display + "]", NamedTextColor.WHITE)),
                    canManage ? Component.text("Click to Promote / Demote") : null,
                    165,
                    canManage ? run(p, player -> openMemberRankDialog(player, mine, uid, mName)) : null
            ));
        }

        ActionButton back = ActionButton.create(Component.text("← Back", NamedTextColor.YELLOW), null, 140, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title(mine.name + " Roster", NamedTextColor.AQUA))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(
                                headerBody("MEMBERS (" + mine.members.size() + ")"),
                                DialogBody.plainMessage(Component.text("Members rank up automatically via Quests or Officer/Leader promotion.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    private void openMemberRankDialog(Player p, Faction mine, UUID targetId, String targetName) {
        FactionRole cur = mine.getRole(targetId);
        List<ActionButton> actions = new ArrayList<>();
        if (mine.hasRole(p.getUniqueId(), FactionRole.LEADER) || cur == FactionRole.RECRUIT) {
            actions.add(ActionButton.create(Component.text("▲ Promote " + targetName, NamedTextColor.GREEN, TextDecoration.BOLD),
                    null, 170, run(p, player -> {
                        String err = fm.promoteMember(mine, targetId);
                        player.sendMessage(err != null ? Component.text(err, NamedTextColor.RED)
                                : Component.text("Promoted " + targetName + " to " + mine.getRole(targetId).display + "!", NamedTextColor.GREEN));
                        openRosterDialog(player);
                    })));
        }
        if (mine.hasRole(p.getUniqueId(), FactionRole.LEADER)) {
            actions.add(ActionButton.create(Component.text("▼ Demote " + targetName, NamedTextColor.RED),
                    null, 170, run(p, player -> {
                        String err = fm.demoteMember(mine, targetId);
                        player.sendMessage(err != null ? Component.text(err, NamedTextColor.RED)
                                : Component.text("Demoted " + targetName + " to " + mine.getRole(targetId).display + ".", NamedTextColor.YELLOW));
                        openRosterDialog(player);
                    })));
        }
        ActionButton back = ActionButton.create(Component.text("← Back", NamedTextColor.YELLOW), null, 140, run(p, this::openRosterDialog));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title("Rank: " + targetName + " (" + cur.display + ")", cur.color))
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
                    Component.text("✔ Accept [" + off.id + "] from " + off.fromFaction, NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Receive " + off.offerAmount + "x " + off.offerGood.display
                            + " for " + off.requestAmount + "x " + off.requestGood.display),
                    210,
                    run(p, player -> {
                        String err = kmm.acceptTrade(player, off.id);
                        if (err != null) player.sendMessage(Component.text(err, NamedTextColor.RED));
                        openTradeBoard(player);
                    })
            ));
        }

        if (mine.hasRole(p.getUniqueId(), FactionRole.OFFICER)) {
            for (Faction f : fm.all()) {
                if (f != mine && !fm.isAtWar(mine, f)) {
                    String fn = f.name;
                    boolean ally = fm.isAllied(mine, f);
                    actions.add(ActionButton.create(
                            Component.text((ally ? "🤝 [ALLY] " : "") + "Trade with " + fn, ally ? NamedTextColor.AQUA : NamedTextColor.GOLD),
                            null, 165,
                            run(p, player -> {
                                Faction target = fm.get(fn);
                                if (target != null) openProposeTradeDialog(player, target);
                            })
                    ));
                }
            }
        }

        ActionButton back = ActionButton.create(Component.text("← Back", NamedTextColor.YELLOW), null, 140, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title("Inter-Faction Trade Board", NamedTextColor.GOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(
                                headerBody("MARKET"),
                                DialogBody.plainMessage(Component.empty()
                                        .append(kv("Incoming Offers", String.valueOf(incoming.size()), NamedTextColor.GOLD))
                                        .append(Component.text("Allies trade at fair prices - everyone else pays a market markup.", NamedTextColor.GRAY)))))
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));
        p.showDialog(dialog);
    }

    // The AI buys goods at 90% of value and sells at 110% (treasury is always face value); allies trade at 100%.
    // These helpers keep the quick-trade buttons in sync with KingdomMechanicsManager.proposeTrade.
    private double buyMult(boolean allied, TradeGood g) {
        return (allied || g == TradeGood.TREASURY) ? 1.0 : 0.90;
    }

    private double sellMult(boolean allied, TradeGood g) {
        return (allied || g == TradeGood.TREASURY) ? 1.0 : 1.10;
    }

    /** How much of 'get' the AI hands over for 'giveAmt' of 'give'. */
    private int payoutFor(TradeGood give, int giveAmt, TradeGood get, boolean allied) {
        double value = giveAmt * give.unitValue * buyMult(allied, give);
        return Math.max(1, (int) Math.floor(value / (get.unitValue * sellMult(allied, get)) - 1e-6));
    }

    /** How much of 'give' the AI wants for 'getAmt' of 'get'. */
    private int costFor(TradeGood give, TradeGood get, int getAmt, boolean allied) {
        double needed = getAmt * get.unitValue * sellMult(allied, get) / (give.unitValue * buyMult(allied, give));
        return Math.max(1, (int) Math.ceil(needed + 1e-6));
    }

    public void openProposeTradeDialog(Player p, Faction target) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        if (mine == null) return;
        boolean allied = fm.isAllied(mine, target);

        List<ActionButton> actions = List.of(
                tradeBtn(p, target, TradeGood.LOGS, 16, TradeGood.TREASURY, payoutFor(TradeGood.LOGS, 16, TradeGood.TREASURY, allied), "Give 16 Logs → Treasury"),
                tradeBtn(p, target, TradeGood.IRON, 8, TradeGood.TREASURY, payoutFor(TradeGood.IRON, 8, TradeGood.TREASURY, allied), "Give 8 Iron → Treasury"),
                tradeBtn(p, target, TradeGood.DIAMONDS, 2, TradeGood.TREASURY, payoutFor(TradeGood.DIAMONDS, 2, TradeGood.TREASURY, allied), "Give 2 Diamonds → Treasury"),
                tradeBtn(p, target, TradeGood.COAL, 16, TradeGood.EMERALDS, payoutFor(TradeGood.COAL, 16, TradeGood.EMERALDS, allied), "Give 16 Coal → Emeralds"),
                tradeBtn(p, target, TradeGood.TREASURY, costFor(TradeGood.TREASURY, TradeGood.IRON, 8, allied), TradeGood.IRON, 8, "Pay Treasury → Buy 8 Iron"),
                tradeBtn(p, target, TradeGood.TREASURY, costFor(TradeGood.TREASURY, TradeGood.DIAMONDS, 2, allied), TradeGood.DIAMONDS, 2, "Pay Treasury → Buy 2 Diamonds"),
                tradeBtn(p, target, TradeGood.TREASURY, costFor(TradeGood.TREASURY, TradeGood.FOOD, 16, allied), TradeGood.FOOD, 16, "Pay Treasury → Buy 16 Steak"),
                tradeBtn(p, target, TradeGood.TREASURY, costFor(TradeGood.TREASURY, TradeGood.EMERALDS, 4, allied), TradeGood.EMERALDS, 4, "Pay Treasury → Buy 4 Emeralds")
        );

        ActionButton back = ActionButton.create(Component.text("← Back", NamedTextColor.YELLOW), null, 140, run(p, this::openTradeBoard));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title("Trade with " + target.name, NamedTextColor.GOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(
                                headerBody("QUICK TRADES"),
                                DialogBody.plainMessage(Component.empty()
                                        .append(allied ? Component.text("🤝 Ally pricing: no markup!\n", NamedTextColor.AQUA) : Component.empty())
                                        .append(kv("Your Treasury", "$" + money(mine.treasury), NamedTextColor.GREEN))
                                        .append(kv("Their Treasury", "$" + money(target.treasury), NamedTextColor.GOLD)))))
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
                })
        );
    }

    // =========================================================================
    // CREATE FACTION, AUDIO TEST & CONFIRMATION
    // =========================================================================

    public void openCreateFactionDialog(Player p) {
        UUID id = p.getUniqueId();
        ActionButton createBtn = ActionButton.create(
                Component.text("Found Faction", NamedTextColor.GREEN, TextDecoration.BOLD),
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
                }, once())
        );
        ActionButton cancelBtn = ActionButton.create(Component.text("Cancel", NamedTextColor.GRAY), null, 140, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title("Found a New Faction", NamedTextColor.GREEN))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(
                                headerBody("A NEW BANNER"),
                                card(new ItemStack(Material.WHITE_BANNER),
                                        Component.text("Your starter camp will be built at your current location with $500 treasury.", NamedTextColor.GRAY))))
                        .inputs(List.of(DialogInput.text("faction_name", Component.text("Faction Name (3-16 chars: letters, numbers, _)"))
                                .width(220).maxLength(16).labelVisible(true).build()))
                        .build())
                .type(DialogType.confirmation(createBtn, cancelBtn)));
        p.showDialog(dialog);
    }

    public void openAudioDialog(Player p) {
        boolean musicOn = !wam.isMuted(p);
        List<ActionButton> actions = List.of(
                ActionButton.create(Component.text(musicOn ? "Combat Music: ON (Click to Mute)" : "Combat Music: MUTED (Click to Enable)",
                                musicOn ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD),
                        null, 200, run(p, player -> { wam.toggleMusic(player); openAudioDialog(player); })),
                ActionButton.create(Component.text("▶ Test War Theme (tiny aether rat)", NamedTextColor.AQUA),
                        null, 200, run(p, player -> { wam.previewTrack(player, "war"); openAudioDialog(player); })),
                ActionButton.create(Component.text("▶ Test Boss Theme (tiny fire rat)", NamedTextColor.GOLD),
                        null, 200, run(p, player -> { wam.previewTrack(player, "boss"); openAudioDialog(player); })),
                ActionButton.create(Component.text("■ Stop Audio Preview", NamedTextColor.GRAY),
                        null, 200, run(p, player -> { wam.stopPreview(player); openAudioDialog(player); }))
        );
        ActionButton back = ActionButton.create(Component.text("← Back", NamedTextColor.YELLOW), null, 140, run(p, this::openMainMenu));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title("Music & Resource Pack Test", NamedTextColor.LIGHT_PURPLE))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(
                                headerBody("AUDIO"),
                                card(new ItemStack(Material.NOTE_BLOCK),
                                        Component.text("Make sure your Jukebox/Note Blocks slider is turned up.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 1)));
        p.showDialog(dialog);
    }

    private void openConfirm(Player p, String title, String message, Consumer<Player> onConfirm, Consumer<Player> onCancel) {
        ActionButton yes = ActionButton.create(Component.text("Confirm", NamedTextColor.GREEN, TextDecoration.BOLD), null, 140, run(p, onConfirm));
        ActionButton no = ActionButton.create(Component.text("Cancel", NamedTextColor.RED), null, 140, run(p, onCancel));
        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title(title, NamedTextColor.GOLD))
                        .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(message, NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.confirmation(yes, no)));
        p.showDialog(dialog);
    }
}
