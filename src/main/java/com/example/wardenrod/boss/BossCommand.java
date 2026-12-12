package com.example.wardenrod.boss;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * /witherboss – the boss's admin and player commands.
 * <pre>
 *   help                              list commands
 *   summon [player | x y z [world]]   summon the boss (admin)
 *   settings                          health / damage GUI (admin)
 *   despawn                           banish the boss, send everyone home (admin)
 *   status                            where is it, which phase, how much HP
 *   join                              step into the active realm (admin)
 *   leave                             leave a realm and go back where you came from
 *   rebuild                           rebuild all three realm arenas (admin)
 *   reload                            reload config.yml (admin)
 * </pre>
 */
public final class BossCommand implements TabExecutor {

    static final String ADMIN = RealmManager.ADMIN_PERMISSION;
    private static final List<String> ADMIN_SUBS = List.of("summon", "settings", "despawn", "join", "rebuild", "reload");
    private static final List<String> PLAYER_SUBS = List.of("help", "status", "leave");

    private final BossManager manager;

    public BossCommand(BossManager manager) {
        this.manager = manager;
    }

    static Component prefix() {
        return Component.text("☠ ", NamedTextColor.DARK_RED)
                .append(Component.text("Wither Tyrant", NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text(" » ", NamedTextColor.DARK_GRAY));
    }

    private static void msg(CommandSender s, String text, NamedTextColor color) {
        s.sendMessage(prefix().append(Component.text(text, color)));
    }

    /** Shared by the command and the settings GUI. */
    static void summon(BossManager manager, CommandSender sender, Location at) {
        if (manager.realms().isRealm(at.getWorld())) {
            msg(sender, "You can't summon it inside one of its own realms.", NamedTextColor.RED);
            return;
        }
        if (manager.isActive()) {
            msg(sender, manager.bossName() + " is already awake. Use /witherboss despawn first.", NamedTextColor.RED);
            return;
        }
        if (!manager.realms().ready()) {
            msg(sender, "The realms are still loading – the fight will stay in this world.", NamedTextColor.YELLOW);
        }
        manager.spawn(at);
        msg(sender, manager.bossName() + " is tearing its way out of the ground at "
                + at.getBlockX() + ", " + at.getBlockY() + ", " + at.getBlockZ() + ".", NamedTextColor.DARK_AQUA);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd,
                             @NotNull String label, @NotNull String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase();
        if (ADMIN_SUBS.contains(sub) && !sender.hasPermission(ADMIN)) {
            msg(sender, "You don't have permission to do that.", NamedTextColor.RED);
            return true;
        }
        switch (sub) {
            case "help", "?" -> help(sender, label);
            case "summon", "spawn" -> {
                Location at = summonLocation(sender, label, args);
                if (at != null) summon(manager, sender, at);
            }
            case "settings", "gui", "config" -> {
                if (!(sender instanceof Player p)) {
                    msg(sender, "The settings GUI is for players. Edit boss.health / boss.damage-multiplier in config.yml and run /"
                            + label + " reload.", NamedTextColor.RED);
                    return true;
                }
                p.openInventory(new BossSettingsGui(manager).getInventory());
            }
            case "despawn", "kill", "banish" -> {
                if (!manager.kill()) msg(sender, "No boss is alive.", NamedTextColor.GRAY);
                else msg(sender, "Banished. Everyone in the realms is being sent home.", NamedTextColor.GREEN);
            }
            case "status", "info" -> msg(sender, manager.status(), NamedTextColor.AQUA);
            case "join" -> {
                if (!(sender instanceof Player p)) {
                    msg(sender, "Only players can join.", NamedTextColor.RED);
                    return true;
                }
                SculkTyrant boss = manager.boss();
                if (boss == null || boss.realm == null) {
                    msg(sender, "The boss isn't in a realm right now.", NamedTextColor.GRAY);
                    return true;
                }
                manager.realms().pull(p, boss.realm, 0);
                msg(sender, "Entering " + boss.realm.title + "...", NamedTextColor.DARK_PURPLE);
            }
            case "leave" -> {
                if (!(sender instanceof Player p)) {
                    msg(sender, "Only players can leave a realm.", NamedTextColor.RED);
                    return true;
                }
                if (!manager.realms().isRealm(p.getWorld())) {
                    msg(sender, "You're not inside a realm.", NamedTextColor.GRAY);
                    return true;
                }
                manager.realms().sendHome(p);
                msg(sender, "You escaped the realm.", NamedTextColor.GREEN);
            }
            case "rebuild", "repair" -> {
                if (manager.isActive()) {
                    msg(sender, "Wait until the fight is over – rebuilding mid-fight would undo the hazards.", NamedTextColor.RED);
                    return true;
                }
                manager.realms().repairAll();
                msg(sender, "Rebuilding all three realms in the background.", NamedTextColor.GREEN);
            }
            case "reload" -> {
                manager.reload();
                msg(sender, "config.yml reloaded. Health: " + (long) manager.health() + ", damage ×"
                        + manager.damageMultiplier() + ", name: " + manager.bossName() + ".", NamedTextColor.GREEN);
            }
            default -> {
                msg(sender, "Unknown subcommand '" + sub + "'.", NamedTextColor.RED);
                help(sender, label);
            }
        }
        return true;
    }

    private void help(CommandSender s, String label) {
        s.sendMessage(Component.text("──────── ", NamedTextColor.DARK_GRAY)
                .append(Component.text("☠ Wither Tyrant Boss ☠", NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text(" ────────", NamedTextColor.DARK_GRAY)));
        boolean admin = s.hasPermission(ADMIN);
        if (admin) {
            line(s, label, "summon [player | x y z [world]]", "Summon " + manager.bossName());
            line(s, label, "settings", "Health & damage GUI");
            line(s, label, "despawn", "Banish the boss, send everyone home");
            line(s, label, "join", "Step into the active realm");
            line(s, label, "rebuild", "Rebuild the three realm arenas");
            line(s, label, "reload", "Reload config.yml");
        }
        line(s, label, "status", "Phase, HP and location");
        line(s, label, "leave", "Escape a realm");
    }

    private static void line(CommandSender s, String label, String usage, String what) {
        s.sendMessage(Component.text(" /" + label + " " + usage, NamedTextColor.GOLD)
                .append(Component.text(" – " + what, NamedTextColor.GRAY)));
    }

    private Location summonLocation(CommandSender sender, String label, String[] args) {
        if (args.length >= 4) {
            try {
                double x = Double.parseDouble(args[1]), y = Double.parseDouble(args[2]), z = Double.parseDouble(args[3]);
                World world = args.length >= 5 ? Bukkit.getWorld(args[4])
                        : sender instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
                if (world == null) {
                    msg(sender, "Unknown world '" + args[4] + "'.", NamedTextColor.RED);
                    return null;
                }
                return new Location(world, x, y, z);
            } catch (NumberFormatException e) {
                msg(sender, "Coordinates must be numbers.", NamedTextColor.RED);
                return null;
            }
        }
        if (args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                msg(sender, "Player '" + args[1] + "' is not online.", NamedTextColor.RED);
                return null;
            }
            return target.getLocation();
        }
        if (sender instanceof Player p) return p.getLocation();
        msg(sender, "From the console: /" + label + " summon <player>  or  /" + label + " summon <x> <y> <z> [world]", NamedTextColor.RED);
        return null;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd,
                                      @NotNull String label, @NotNull String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(PLAYER_SUBS);
            if (sender.hasPermission(ADMIN)) subs.addAll(ADMIN_SUBS);
            for (String s : subs) if (s.startsWith(args[0].toLowerCase())) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("summon") && sender.hasPermission(ADMIN)) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase().startsWith(args[1].toLowerCase())) out.add(p.getName());
            }
            if (sender instanceof Player p) out.add(String.valueOf(p.getLocation().getBlockX()));
        } else if (args.length == 5 && args[0].equalsIgnoreCase("summon")) {
            for (World w : Bukkit.getWorlds()) {
                if (!manager.realms().isRealm(w) && w.getName().startsWith(args[4])) out.add(w.getName());
            }
        }
        return out;
    }
}
