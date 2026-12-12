package com.example.wardenrod.boss;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.EnumSet;
import java.util.logging.Level;
import java.util.Set;

/** Owns the (single) active boss fight, its settings, the realms, and all boss-related events. */
public final class BossManager implements Listener {

    private static final Set<EntityDamageEvent.DamageCause> IMMUNE = EnumSet.of(
            EntityDamageEvent.DamageCause.FALL, EntityDamageEvent.DamageCause.SUFFOCATION,
            EntityDamageEvent.DamageCause.DROWNING, EntityDamageEvent.DamageCause.FIRE,
            EntityDamageEvent.DamageCause.FIRE_TICK, EntityDamageEvent.DamageCause.LAVA,
            EntityDamageEvent.DamageCause.HOT_FLOOR, EntityDamageEvent.DamageCause.CONTACT,
            EntityDamageEvent.DamageCause.WITHER, EntityDamageEvent.DamageCause.POISON,
            EntityDamageEvent.DamageCause.FREEZE, EntityDamageEvent.DamageCause.CRAMMING,
            EntityDamageEvent.DamageCause.FLY_INTO_WALL, EntityDamageEvent.DamageCause.FALLING_BLOCK,
            EntityDamageEvent.DamageCause.VOID);

    static final double MIN_HEALTH = 100, MAX_HEALTH = 100_000;
    static final double MIN_DAMAGE = 0.1, MAX_DAMAGE = 10;

    private final JavaPlugin plugin;
    final NamespacedKey bossKey;
    final NamespacedKey minionKey;
    private final RealmManager realms;
    private SculkTyrant boss;
    private BukkitTask task;

    public BossManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.bossKey = new NamespacedKey(plugin, "boss");
        this.minionKey = new NamespacedKey(plugin, "boss_minion");
        this.realms = new RealmManager(plugin);
        FileConfiguration c = plugin.getConfig();
        c.addDefault("boss.name", "Dreadmaw");
        c.addDefault("boss.health", 1500.0);
        c.addDefault("boss.damage-multiplier", 1.0);
        c.addDefault("realms.pull-radius", 100);
        c.addDefault("realms.return-delay-seconds", 20);
        c.options().copyDefaults(true);
        plugin.saveConfig();
    }

    JavaPlugin plugin() {
        return plugin;
    }

    RealmManager realms() {
        return realms;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(realms, plugin);
        // worlds are created one tick after enable, once the server has finished loading
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            realms.loadWorlds();
            realms.sendEveryoneHome();
            realms.repairAll();
        });
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    private void tick() {
        if (boss != null) {
            try {
                if (!boss.tick()) boss = null;
            } catch (RuntimeException e) {
                bossErrors++;
                if (bossErrors <= 3) plugin.getLogger().log(Level.SEVERE, "Boss tick failed (please report this):", e);
                if (bossErrors >= 100) {
                    plugin.getLogger().severe("Boss keeps failing – despawning it.");
                    try { boss.remove(); } catch (RuntimeException ignored) { }
                    boss = null;
                    bossErrors = 0;
                }
            }
        }
        realms.tick();
    }

    private int bossErrors;

    public void shutdown() {
        if (task != null) task.cancel();
        if (boss != null) {
            boss.remove();
            boss = null;
        }
        realms.sendEveryoneHome();
    }

    void reload() {
        plugin.reloadConfig();
    }

    // ---------------------------------------------------------------- settings
    String bossName() {
        return plugin.getConfig().getString("boss.name", "Dreadmaw");
    }

    double pullRadius() {
        return Math.max(1, plugin.getConfig().getDouble("realms.pull-radius", 100));
    }

    int returnDelaySeconds() {
        return Math.max(3, plugin.getConfig().getInt("realms.return-delay-seconds", 20));
    }

    double health() {
        return plugin.getConfig().getDouble("boss.health", 1500);
    }

    double damageMultiplier() {
        return plugin.getConfig().getDouble("boss.damage-multiplier", 1.0);
    }

    void setHealth(double v) {
        plugin.getConfig().set("boss.health", Math.max(MIN_HEALTH, Math.min(MAX_HEALTH, Math.round(v))));
        plugin.saveConfig();
    }

    void setDamageMultiplier(double v) {
        double rounded = Math.round(v * 100) / 100.0;
        plugin.getConfig().set("boss.damage-multiplier", Math.max(MIN_DAMAGE, Math.min(MAX_DAMAGE, rounded)));
        plugin.saveConfig();
    }

    // ---------------------------------------------------------------- control
    boolean isActive() {
        return boss != null;
    }

    SculkTyrant boss() {
        return boss;
    }

    /** @return false if a boss is already alive. */
    boolean spawn(Location at) {
        if (boss != null) return false;
        if (!realms.ready()) realms.loadWorlds();
        bossErrors = 0;
        boss = new SculkTyrant(this, at, health(), damageMultiplier());
        return true;
    }

    boolean kill() {
        if (boss == null) return false;
        boss.remove();
        boss = null;
        broadcast(Component.text("☠ " + bossName() + " was banished by an admin.", NamedTextColor.GRAY));
        return true;
    }

    String status() {
        if (boss == null) return "No boss is alive. Realms: " + realms.describe();
        Location l = boss.realm != null ? boss.riftPoint : boss.warden.getLocation();
        String where = boss.realm != null ? "in " + boss.realm.title + ", rift at " : "at ";
        return boss.name + " – phase " + boss.phase + ", " + (int) Math.max(0, boss.hp) + "/" + (int) boss.maxHp
                + " HP " + where + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ() + " (" + l.getWorld().getName() + ")";
    }

    void broadcast(Component message) {
        plugin.getServer().broadcast(message);
    }

    private boolean isBossOwned(Entity e) {
        if (boss == null) return false;
        if (e.equals(boss.warden) || isMinion(e) || e.getPersistentDataContainer().has(bossKey, PersistentDataType.BYTE)) return true;
        return e instanceof Projectile p && (boss.warden.equals(p.getShooter())
                || (p.getShooter() instanceof Entity shooter && isMinion(shooter)));
    }

    boolean isMinion(Entity e) {
        return e.getPersistentDataContainer().has(minionKey, PersistentDataType.BYTE);
    }

    /** Minions never fight the boss, and the boss never turns on its minions. */
    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetEvent event) {
        if (boss == null || event.getTarget() == null) return;
        Entity from = event.getEntity(), to = event.getTarget();
        boolean minionVsBoss = isMinion(from) && (to.equals(boss.warden) || isMinion(to));
        boolean bossVsMinion = from.equals(boss.warden) && isMinion(to);
        if (minionVsBoss || bossVsMinion) event.setCancelled(true);
    }

    /** Boss and minion hits on each other are ignored. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFriendlyFire(EntityDamageByEntityEvent event) {
        if (boss == null || !isMinion(event.getEntity())) return;
        if (isBossOwned(event.getDamager())) event.setCancelled(true);
    }

    // ---------------------------------------------------------------- events
    /** All damage to the Tyrant goes into its own HP pool (so HP can go far beyond Minecraft's limits). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBossDamaged(EntityDamageEvent event) {
        if (boss == null || !event.getEntity().equals(boss.warden)) return;
        double amount = event.getFinalDamage();
        event.setCancelled(true);
        if (boss.invulnerable() || IMMUNE.contains(event.getCause())) return;
        Player attacker = null;
        if (event instanceof EntityDamageByEntityEvent byEntity) {
            Entity d = byEntity.getDamager();
            if (isBossOwned(d)) return;
            if (d instanceof Player p) attacker = p;
            else if (d instanceof Projectile pr && pr.getShooter() instanceof Player p) attacker = p;
            else if (d instanceof TNTPrimed tnt && tnt.getSource() instanceof Player p) attacker = p;
        }
        boss.damage(amount, attacker);
    }

    /** Scale the Tyrant's melee hits, vanilla sonic boom and wither skulls by the damage multiplier. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBossHits(EntityDamageByEntityEvent event) {
        if (boss == null || boss.applyingDamage) return;
        Entity d = event.getDamager();
        boolean melee = d.equals(boss.warden);
        if (!melee && !isBossOwned(d)) return;
        if (event.getEntity().equals(boss.warden) || !(event.getEntity() instanceof LivingEntity)) return;
        event.setDamage(event.getDamage() * boss.damageFactor());
        if (melee) {
            if (event.getCause() == EntityDamageEvent.DamageCause.SONIC_BOOM) boss.onVanillaSonicBoom();
            else boss.onMelee();
        }
    }

    /** Wither skulls from the boss don't blow up the terrain. */
    @EventHandler(ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(bossKey, PersistentDataType.BYTE)) {
            event.blockList().clear();
        }
    }

    @EventHandler
    public void onWardenDeath(EntityDeathEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(bossKey, PersistentDataType.BYTE)) {
            event.getDrops().clear();
            event.setDroppedExp(0);
        }
    }

    @EventHandler
    public void onGuiClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof BossSettingsGui gui)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        gui.click(player, event.getRawSlot(), event.isShiftClick());
    }

    @EventHandler
    public void onGuiDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof BossSettingsGui) event.setCancelled(true);
    }
}
