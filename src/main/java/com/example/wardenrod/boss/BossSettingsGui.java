package com.example.wardenrod.boss;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * /witherboss settings – make the boss tankier / less tanky and stronger / weaker, with custom icons
 * from the resource pack. Left click = small step, shift + left click = big step. Saved to config.yml.
 */
public final class BossSettingsGui implements InventoryHolder {

    private static final int LESS_TANKY = 19, HEALTH = 20, TANKIER = 21;
    private static final int WEAKER = 23, DAMAGE = 24, STRONGER = 25;
    private static final int RESET = 38, SUMMON = 40, DESPAWN = 42;
    private static final int INFO = 4;

    static final double HP_STEP = 250, HP_BIG_STEP = 2500;
    static final double DMG_STEP = 0.1, DMG_BIG_STEP = 0.5;

    private final BossManager manager;
    private final Inventory inventory;

    BossSettingsGui(BossManager manager) {
        this.manager = manager;
        this.inventory = Bukkit.createInventory(this, 54,
                Component.text("☠ " + manager.bossName() + " – Settings", NamedTextColor.DARK_RED, TextDecoration.BOLD));
        render();
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    private void render() {
        inventory.clear();
        ItemStack frame = icon(null, Material.BLACK_STAINED_GLASS_PANE, Component.text(" "), List.of());
        ItemStack trim = icon(null, Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int i = 0; i < 54; i++) {
            boolean border = i < 9 || i >= 45 || i % 9 == 0 || i % 9 == 8;
            inventory.setItem(i, border ? frame : trim);
        }

        double hp = manager.health();
        double dmg = manager.damageMultiplier();
        String hpText = String.format("%,d HP", (long) hp);
        String dmgText = String.format("×%.2f damage", dmg);

        inventory.setItem(INFO, icon("gui_summon", Material.WITHER_SKELETON_SKULL,
                title("☠ " + manager.bossName(), NamedTextColor.DARK_RED),
                List.of(line("Three phases, three realms.", NamedTextColor.GRAY),
                        line("Health: " + hpText, NamedTextColor.RED),
                        line("Damage: " + dmgText, NamedTextColor.GOLD),
                        Component.empty(),
                        line(manager.isActive() ? "Status: ALIVE" : "Status: dormant",
                                manager.isActive() ? NamedTextColor.RED : NamedTextColor.DARK_GRAY))));

        inventory.setItem(LESS_TANKY, icon("gui_less_tanky", Material.RED_DYE,
                title("Less Tanky", NamedTextColor.RED),
                List.of(line("Left click: −" + (int) HP_STEP + " HP", NamedTextColor.GRAY),
                        line("Shift-click: −" + (int) HP_BIG_STEP + " HP", NamedTextColor.GRAY))));
        inventory.setItem(HEALTH, icon("gui_health", Material.RED_DYE,
                title("Health", NamedTextColor.RED),
                List.of(line(hpText, NamedTextColor.WHITE),
                        line("Range " + (int) BossManager.MIN_HEALTH + " – " + String.format("%,d", (long) BossManager.MAX_HEALTH),
                                NamedTextColor.DARK_GRAY))));
        inventory.setItem(TANKIER, icon("gui_tankier", Material.LIME_DYE,
                title("Tankier", NamedTextColor.GREEN),
                List.of(line("Left click: +" + (int) HP_STEP + " HP", NamedTextColor.GRAY),
                        line("Shift-click: +" + (int) HP_BIG_STEP + " HP", NamedTextColor.GRAY))));

        inventory.setItem(WEAKER, icon("gui_weaker", Material.IRON_SWORD,
                title("Weaker", NamedTextColor.RED),
                List.of(line("Left click: −" + DMG_STEP + "×", NamedTextColor.GRAY),
                        line("Shift-click: −" + DMG_BIG_STEP + "×", NamedTextColor.GRAY))));
        inventory.setItem(DAMAGE, icon("gui_damage", Material.NETHERITE_SWORD,
                title("Damage", NamedTextColor.GOLD),
                List.of(line(dmgText, NamedTextColor.WHITE),
                        line("Scales every attack, hazard and minion", NamedTextColor.DARK_GRAY))));
        inventory.setItem(STRONGER, icon("gui_stronger", Material.DIAMOND_SWORD,
                title("Stronger", NamedTextColor.GREEN),
                List.of(line("Left click: +" + DMG_STEP + "×", NamedTextColor.GRAY),
                        line("Shift-click: +" + DMG_BIG_STEP + "×", NamedTextColor.GRAY))));

        inventory.setItem(RESET, icon("gui_reset", Material.CLOCK,
                title("Reset to defaults", NamedTextColor.YELLOW),
                List.of(line("1,500 HP, ×1.00 damage", NamedTextColor.GRAY))));
        inventory.setItem(SUMMON, icon("gui_summon", Material.WITHER_SKELETON_SKULL,
                title("Summon here", NamedTextColor.DARK_RED),
                List.of(line("It bursts out of the ground where you stand,", NamedTextColor.GRAY),
                        line("then drags everyone within " + (int) manager.pullRadius() + " blocks", NamedTextColor.GRAY),
                        line("into its realm.", NamedTextColor.GRAY))));
        inventory.setItem(DESPAWN, icon("gui_despawn", Material.BARRIER,
                title("Despawn", NamedTextColor.GRAY),
                List.of(line("Banish the active boss and", NamedTextColor.GRAY),
                        line("send everyone home.", NamedTextColor.GRAY))));
    }

    void click(Player player, int slot, boolean shift) {
        double hp = manager.health();
        double dmg = manager.damageMultiplier();
        double hpStep = shift ? HP_BIG_STEP : HP_STEP;
        double dmgStep = shift ? DMG_BIG_STEP : DMG_STEP;
        switch (slot) {
            case LESS_TANKY -> manager.setHealth(hp - hpStep);
            case TANKIER -> manager.setHealth(hp + hpStep);
            case WEAKER -> manager.setDamageMultiplier(dmg - dmgStep);
            case STRONGER -> manager.setDamageMultiplier(dmg + dmgStep);
            case RESET -> {
                manager.setHealth(1500);
                manager.setDamageMultiplier(1.0);
            }
            case SUMMON -> {
                player.closeInventory();
                BossCommand.summon(manager, player, player.getLocation());
                return;
            }
            case DESPAWN -> {
                if (manager.kill()) player.closeInventory();
                else player.sendMessage(BossCommand.prefix().append(Component.text("No boss is alive.", NamedTextColor.GRAY)));
                return;
            }
            default -> {
                return;
            }
        }
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
        render();
    }

    private static Component title(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true);
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    /** An item that shows a custom icon from the resource pack (falls back to the vanilla material). */
    private static ItemStack icon(String model, Material fallback, Component name, List<Component> lore) {
        ItemStack stack = new ItemStack(fallback);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(name);
        meta.lore(new ArrayList<>(lore));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        if (model != null) meta.setItemModel(new NamespacedKey(BossModel.NS, model));
        stack.setItemMeta(meta);
        return stack;
    }
}
