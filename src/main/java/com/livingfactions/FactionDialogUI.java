package com.livingfactions;

import com.livingfactions.FactionManager.Faction;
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
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public class FactionDialogUI {

    private final LivingFactionsPlugin plugin;
    private final FactionManager fm;
    private final BotManager bm;
    private final WarAndAudioManager wam;
    private final KingdomNpcUI npcUI;

    public FactionDialogUI(LivingFactionsPlugin plugin, FactionManager fm, BotManager bm, WarAndAudioManager wam, KingdomNpcUI npcUI) {
        this.plugin = plugin;
        this.fm = fm;
        this.bm = bm;
        this.wam = wam;
        this.npcUI = npcUI;
    }

    public static boolean isBedrock(Player p) {
        return p.getUniqueId().getMostSignificantBits() == 0L;
    }

    private ClickCallback.Options once() {
        return ClickCallback.Options.builder()
                .uses(1)
                .lifetime(Duration.ofMinutes(5))
                .build();
    }

    private DialogAction run(Player p, Consumer<Player> action) {
        UUID id = p.getUniqueId();
        return DialogAction.customClick((view, audience) -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                action.accept(player);
            }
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

    // ---------------------------------------------------------------- Main Hub

    public void openMainMenu(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        boolean musicOn = !wam.isMuted(p);

        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.item(iconFor(mine), null, true, true, 16, 16));

        if (mine == null) {
            body.add(DialogBody.plainMessage(
                    Component.text("Status: ", NamedTextColor.GRAY)
                            .append(Component.text("Wanderer (No Faction)\n", NamedTextColor.YELLOW, TextDecoration.BOLD))
                            .append(Component.text("Browse existing AI/player factions to join, or found your own empire!\n", NamedTextColor.GRAY))
                            .append(Component.text("Battle Music: ", NamedTextColor.GRAY))
                            .append(Component.text(musicOn ? "ON" : "MUTED", musicOn ? NamedTextColor.GREEN : NamedTextColor.RED))
            ));
        } else {
            String warsText = mine.wars.isEmpty() ? "Peaceful" : String.join(", ", mine.wars);
            body.add(DialogBody.plainMessage(
                    Component.text(mine.name + " [" + mine.tier().display + "]\n", mine.tier().color, TextDecoration.BOLD)
                            .append(Component.text("Leader: ", NamedTextColor.GRAY))
                            .append(Component.text(mine.leaderName + (mine.isPlayerLed() ? " (Player)\n" : " (AI Boss)\n"), NamedTextColor.WHITE))
                            .append(Component.text("Treasury: ", NamedTextColor.GRAY))
                            .append(Component.text("$" + (int) mine.treasury, NamedTextColor.GREEN))
                            .append(Component.text("  |  Bots: ", NamedTextColor.GRAY))
                            .append(Component.text(bm.countBots(mine) + "\n", NamedTextColor.AQUA))
                            .append(Component.text("Wars: ", NamedTextColor.GRAY))
                            .append(Component.text(warsText + "\n", mine.wars.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED))
                            .append(Component.text("Battle Music: ", NamedTextColor.GRAY))
                            .append(Component.text(musicOn ? "ON" : "MUTED", musicOn ? NamedTextColor.GREEN : NamedTextColor.RED))
            ));
        }

        List<ActionButton> actions = new ArrayList<>();
        actions.add(ActionButton.create(
                Component.text("Browse Factions (" + fm.all().size() + ")", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Inspect all factions, join, declare war, or make peace."),
                160,
                run(p, this::openFactionList)
        ));

        if (mine == null) {
            actions.add(ActionButton.create(
                    Component.text("Create Faction", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Found your own faction right where you stand."),
                    160,
                    run(p, this::openCreateFactionDialog)
            ));
        } else {
            actions.add(ActionButton.create(
                    Component.text("Manage " + mine.name, NamedTextColor.YELLOW, TextDecoration.BOLD),
                    Component.text("Claim chunks, set home, build base, start coup, or leave."),
                    160,
                    run(p, player -> openFactionDetail(player, mine))
            ));
            if (!mine.isPlayerLed()) {
                actions.add(ActionButton.create(
                        Component.text("Start Leadership Coup", NamedTextColor.RED, TextDecoration.BOLD),
                        Component.text("Duel " + mine.leaderName + " 1v1 to take over " + mine.name + "!"),
                        160,
                        run(p, player -> player.performCommand("lf coup"))
                ));
            }
            actions.add(ActionButton.create(
                    Component.text("Claim This Chunk", NamedTextColor.AQUA),
                    Component.text("Claim your current chunk for " + mine.name + "."),
                    160,
                    run(p, player -> {
                        player.performCommand("lf claim");
                        openMainMenu(player);
                    })
            ));
            Integer ownedPlot = mine.getOwnedPlot(p.getUniqueId());
            if (ownedPlot != null) {
                actions.add(ActionButton.create(
                        Component.text("Teleport to My House (Plot #" + (ownedPlot + 1) + ")", NamedTextColor.GREEN),
                        null,
                        160,
                        run(p, player -> {
                            Location loc = BaseBuilder.getPlotCenter(mine, ownedPlot);
                            if (loc != null) player.teleport(loc.clone().add(0, 0.5, 4));
                        })
                ));
            }
        }

        actions.add(ActionButton.create(
                Component.text("Claim PvP & Food Kit", NamedTextColor.AQUA, TextDecoration.BOLD),
                Component.text("Gives armor, weapons, and food scaled to your faction's wealth tier!"),
                160,
                run(p, npcUI::giveStarterKit)
        ));

        actions.add(ActionButton.create(
                Component.text("Music & Audio Test", NamedTextColor.LIGHT_PURPLE),
                Component.text("Toggle combat music or preview War & Boss themes."),
                160,
                run(p, this::openAudioDialog)
        ));

        actions.add(ActionButton.create(
                Component.text("Classic Chest Menu", NamedTextColor.GRAY),
                Component.text("Switch to the 36-slot Bedrock-style chest GUI."),
                160,
                run(p, plugin::openChestGui)
        ));

        ActionButton close = ActionButton.create(
                Component.text("Close", NamedTextColor.WHITE),
                null,
                140,
                null
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Living Factions — Journal", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body)
                        .build())
                .type(DialogType.multiAction(actions, close, 2)));

        p.showDialog(dialog);
    }

    // ---------------------------------------------------------------- Faction Directory

    public void openFactionList(Player p) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        List<ActionButton> buttons = new ArrayList<>();

        for (Faction f : fm.all()) {
            String badge;
            NamedTextColor badgeColor;
            if (f == mine) {
                badge = "[YOURS] ";
                badgeColor = NamedTextColor.GREEN;
            } else if (mine != null && fm.isAtWar(mine, f)) {
                badge = "[WAR] ";
                badgeColor = NamedTextColor.RED;
            } else {
                badge = "";
                badgeColor = f.tier().color;
            }

            Component label = Component.text(badge, badgeColor, TextDecoration.BOLD)
                    .append(Component.text(f.name + " [" + f.tier().display + "]", f.tier().color));

            Component tooltip = Component.text("Leader: " + f.leaderName + (f.isPlayerLed() ? " (Player)" : " (AI Boss)") + "\n", NamedTextColor.GRAY)
                    .append(Component.text("Treasury: $" + (int) f.treasury + " | Bots: " + bm.countBots(f) + "\n", NamedTextColor.GREEN))
                    .append(Component.text("Wars: " + (f.wars.isEmpty() ? "Peaceful" : String.join(", ", f.wars)), NamedTextColor.RED));

            String facName = f.name;
            buttons.add(ActionButton.create(label, tooltip, 170, run(p, player -> {
                Faction target = fm.get(facName);
                if (target != null) openFactionDetail(player, target);
                else openFactionList(player);
            })));
        }

        ActionButton back = ActionButton.create(
                Component.text("← Back", NamedTextColor.YELLOW),
                null,
                140,
                run(p, this::openMainMenu)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("All Factions", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(
                                Component.text("Select any faction to view its dossier and diplomatic actions.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(buttons, back, 2)));

        p.showDialog(dialog);
    }

    // ---------------------------------------------------------------- Faction Dossier

    public void openFactionDetail(Player p, Faction target) {
        Faction mine = fm.getPlayerFaction(p.getUniqueId());
        boolean isMine = mine == target;
        boolean atWar = mine != null && fm.isAtWar(mine, target);

        String coords = target.home() == null
                ? "Not set"
                : (int) target.hx + ", " + (int) target.hy + ", " + (int) target.hz + " (" + target.world + ")";

        List<DialogBody> body = List.of(
                DialogBody.item(iconFor(target), null, true, true, 16, 16),
                DialogBody.plainMessage(
                        Component.text(target.name + " [" + target.tier().display + "]\n", target.tier().color, TextDecoration.BOLD)
                                .append(Component.text("Leader: ", NamedTextColor.GRAY))
                                .append(Component.text(target.leaderName + (target.isPlayerLed() ? " (Player)\n" : " (AI Boss)\n"), NamedTextColor.WHITE))
                                .append(Component.text("Treasury: ", NamedTextColor.GRAY))
                                .append(Component.text("$" + (int) target.treasury, NamedTextColor.GREEN))
                                .append(Component.text("  |  Active Bots: ", NamedTextColor.GRAY))
                                .append(Component.text(bm.countBots(target) + "\n", NamedTextColor.AQUA))
                                .append(Component.text("Claims: ", NamedTextColor.GRAY))
                                .append(Component.text(target.claims.size() + " chunks\n", NamedTextColor.YELLOW))
                                .append(Component.text("Keep Coords: ", NamedTextColor.GRAY))
                                .append(Component.text(coords + "\n", NamedTextColor.WHITE))
                                .append(Component.text("Wars: ", NamedTextColor.GRAY))
                                .append(Component.text(target.wars.isEmpty() ? "Peaceful" : String.join(", ", target.wars),
                                        target.wars.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED))
                )
        );

        String targetName = target.name;
        List<ActionButton> actions = new ArrayList<>();

        if (mine == null) {
            actions.add(ActionButton.create(
                    Component.text("Join " + targetName, NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Become a member of " + targetName + "."),
                    160,
                    run(p, player -> {
                        player.performCommand("lf join " + targetName);
                        Faction refreshed = fm.get(targetName);
                        if (refreshed != null) openFactionDetail(player, refreshed);
                    })
            ));
        } else if (isMine) {
            if (!target.isPlayerLed()) {
                actions.add(ActionButton.create(
                        Component.text("Start Coup Duel", NamedTextColor.GOLD, TextDecoration.BOLD),
                        Component.text("Summon " + target.leaderName + " for a 1v1 takeover duel!"),
                        160,
                        run(p, player -> player.performCommand("lf coup"))
                ));
            }
            actions.add(ActionButton.create(
                    Component.text("Claim Current Chunk", NamedTextColor.AQUA),
                    null,
                    160,
                    run(p, player -> {
                        player.performCommand("lf claim");
                        Faction refreshed = fm.get(targetName);
                        if (refreshed != null) openFactionDetail(player, refreshed);
                    })
            ));
            if (target.leaderId == null || target.leaderId.equals(p.getUniqueId())) {
                actions.add(ActionButton.create(
                        Component.text("Set Home & Build Base", NamedTextColor.GREEN),
                        Component.text("Moves faction home here and constructs your tier keep."),
                        160,
                        run(p, player -> player.performCommand("lf sethome"))
                ));
            }
            actions.add(ActionButton.create(
                    Component.text("Rebuild / Upgrade Base", NamedTextColor.YELLOW),
                    null,
                    160,
                    run(p, player -> player.performCommand("lf buildbase " + targetName))
            ));
            actions.add(ActionButton.create(
                    Component.text("Leave Faction", NamedTextColor.RED),
                    null,
                    160,
                    run(p, player -> openConfirm(
                            player,
                            "Leave " + targetName + "?",
                            "Are you sure you want to leave " + targetName + "?",
                            confirmed -> {
                                confirmed.performCommand("lf leave");
                                openMainMenu(confirmed);
                            },
                            cancelled -> {
                                Faction refreshed = fm.get(targetName);
                                if (refreshed != null) openFactionDetail(cancelled, refreshed);
                            }
                    ))
            ));
        } else if (atWar) {
            actions.add(ActionButton.create(
                    Component.text("Make Peace", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("End your war with " + targetName + "."),
                    160,
                    run(p, player -> openConfirm(
                            player,
                            "Make Peace with " + targetName + "?",
                            "This will end hostilities between " + mine.name + " and " + targetName + ".",
                            confirmed -> {
                                confirmed.performCommand("lf peace " + targetName);
                                Faction refreshed = fm.get(targetName);
                                if (refreshed != null) openFactionDetail(confirmed, refreshed);
                            },
                            cancelled -> {
                                Faction refreshed = fm.get(targetName);
                                if (refreshed != null) openFactionDetail(cancelled, refreshed);
                            }
                    ))
            ));
        } else {
            actions.add(ActionButton.create(
                    Component.text("Declare War!", NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text("Bots and players will fight on sight and loot treasuries!"),
                    160,
                    run(p, player -> openConfirm(
                            player,
                            "Declare War on " + targetName + "?",
                            targetName + " guards and scouts will attack your faction on sight!",
                            confirmed -> {
                                confirmed.performCommand("lf war " + targetName);
                                Faction refreshed = fm.get(targetName);
                                if (refreshed != null) openFactionDetail(confirmed, refreshed);
                            },
                            cancelled -> {
                                Faction refreshed = fm.get(targetName);
                                if (refreshed != null) openFactionDetail(cancelled, refreshed);
                            }
                    ))
            ));
        }

        if (p.isOp() && target.home() != null) {
            actions.add(ActionButton.create(
                    Component.text("Admin TP Outside Keep", NamedTextColor.LIGHT_PURPLE),
                    null,
                    160,
                    run(p, player -> player.performCommand("lf tp " + targetName))
            ));
        }

        ActionButton back = ActionButton.create(
                Component.text("← Back to Factions", NamedTextColor.YELLOW),
                null,
                150,
                run(p, this::openFactionList)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Dossier: " + target.name, target.tier().color, TextDecoration.BOLD))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body)
                        .build())
                .type(DialogType.multiAction(actions, back, 2)));

        p.showDialog(dialog);
    }

    // ---------------------------------------------------------------- Create Faction (Text Input)

    public void openCreateFactionDialog(Player p) {
        UUID id = p.getUniqueId();

        ActionButton createBtn = ActionButton.create(
                Component.text("Found Faction", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text("Creates the faction and builds your starter outpost here."),
                150,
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

        ActionButton cancelBtn = ActionButton.create(
                Component.text("Cancel", NamedTextColor.GRAY),
                null,
                140,
                run(p, this::openMainMenu)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Found a New Faction", NamedTextColor.GREEN, TextDecoration.BOLD))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(
                                Component.text("Your starter camp will be built at your current location with $500 treasury.", NamedTextColor.GRAY))))
                        .inputs(List.of(
                                DialogInput.text("faction_name",
                                                Component.text("Faction Name (3-16 chars: letters, numbers, _)"))
                                        .width(220)
                                        .maxLength(16)
                                        .labelVisible(true)
                                        .build()
                        ))
                        .build())
                .type(DialogType.confirmation(createBtn, cancelBtn)));

        p.showDialog(dialog);
    }

    // ---------------------------------------------------------------- Music & Audio Test

    public void openAudioDialog(Player p) {
        boolean musicOn = !wam.isMuted(p);

        List<ActionButton> actions = List.of(
                ActionButton.create(
                        Component.text(musicOn ? "Combat Music: ON (Click to Mute)" : "Combat Music: MUTED (Click to Enable)",
                                musicOn ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD),
                        null,
                        200,
                        run(p, player -> {
                            boolean enabled = wam.toggleMusic(player);
                            player.sendMessage(enabled
                                    ? Component.text("Dynamic battle & boss music enabled.", NamedTextColor.GREEN)
                                    : Component.text("Dynamic battle & boss music muted.", NamedTextColor.YELLOW));
                            openAudioDialog(player);
                        })
                ),
                ActionButton.create(
                        Component.text("▶ Test War Theme (tiny aether rat)", NamedTextColor.AQUA),
                        Component.text("Plays livingfactions:war_theme for 30s to test your pack."),
                        200,
                        run(p, player -> {
                            wam.previewTrack(player, "war");
                            player.sendMessage(Component.text("Playing war_theme (tiny aether rat)...", NamedTextColor.AQUA));
                            openAudioDialog(player);
                        })
                ),
                ActionButton.create(
                        Component.text("▶ Test Boss Theme (tiny fire rat)", NamedTextColor.GOLD),
                        Component.text("Plays livingfactions:boss_theme for 30s to test your pack."),
                        200,
                        run(p, player -> {
                            wam.previewTrack(player, "boss");
                            player.sendMessage(Component.text("Playing boss_theme (tiny fire rat)...", NamedTextColor.GOLD));
                            openAudioDialog(player);
                        })
                ),
                ActionButton.create(
                        Component.text("■ Stop Audio Preview", NamedTextColor.GRAY),
                        null,
                        200,
                        run(p, player -> {
                            wam.stopPreview(player);
                            openAudioDialog(player);
                        })
                )
        );

        ActionButton back = ActionButton.create(
                Component.text("← Back", NamedTextColor.YELLOW),
                null,
                140,
                run(p, this::openMainMenu)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Music & Resource Pack Test", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(
                                Component.text("Make sure your Jukebox/Note Blocks volume slider is turned up in Options -> Music & Sounds.", NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.multiAction(actions, back, 1)));

        p.showDialog(dialog);
    }

    // ---------------------------------------------------------------- Confirmation Helper

    private void openConfirm(Player p, String title, String message, Consumer<Player> onConfirm, Consumer<Player> onCancel) {
        ActionButton yes = ActionButton.create(
                Component.text("Confirm", NamedTextColor.GREEN, TextDecoration.BOLD),
                null,
                140,
                run(p, onConfirm)
        );
        ActionButton no = ActionButton.create(
                Component.text("Cancel", NamedTextColor.RED),
                null,
                140,
                run(p, onCancel)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(title, NamedTextColor.GOLD, TextDecoration.BOLD))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(message, NamedTextColor.GRAY))))
                        .build())
                .type(DialogType.confirmation(yes, no)));

        p.showDialog(dialog);
    }
}
