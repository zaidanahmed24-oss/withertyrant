package com.example.wardenrod.boss;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Difficulty;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Loads the three realm worlds, moves players in and out of them, keeps them tidy (no natural mobs,
 * no griefing, no falling into the void) and rebuilds them after every fight.
 */
final class RealmManager implements Listener {

    static final String ADMIN_PERMISSION = "withertyrant.admin";

    private final JavaPlugin plugin;
    private final Map<Realm, World> worlds = new EnumMap<>(Realm.class);
    /** Where each pulled-in player came from. */
    private final Map<UUID, Location> returns = new HashMap<>();
    private final ArrayDeque<int[]> repairQueue = new ArrayDeque<>();
    private Realm repairing;
    private boolean fightActive;

    RealmManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    // =====================================================================
    // Worlds
    // =====================================================================

    /** Creates or loads the three realm worlds (call from the main thread). */
    void loadWorlds() {
        for (Realm realm : Realm.values()) {
            World w = plugin.getServer().getWorld(realm.worldName);
            if (w == null) {
                plugin.getLogger().info("Preparing realm '" + realm.title + "' (" + realm.worldName + ")...");
                try {
                    w = new WorldCreator(realm.worldName)
                            .environment(realm.environment)
                            .generator(new Generator(realm))
                            .generateStructures(false)
                            .createWorld();
                } catch (RuntimeException e) {
                    plugin.getLogger().log(java.util.logging.Level.SEVERE, "Could not create realm world " + realm.worldName, e);
                    continue;
                }
            }
            if (w == null) {
                plugin.getLogger().warning("Could not create realm world " + realm.worldName);
                continue;
            }
            w.setDifficulty(Difficulty.HARD);
            w.setSpawnLocation(0, realm.playerY(), Realm.PLAYER_Z);
            w.setStorm(false);
            w.setThundering(false);
            if (realm == Realm.DEEP_DARK) w.setTime(18000);
            worlds.put(realm, w);
        }
    }

    World world(Realm realm) {
        return worlds.get(realm);
    }

    String describe() {
        StringBuilder sb = new StringBuilder();
        for (Realm r : Realm.values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(r.worldName).append(worlds.containsKey(r) ? " ✔" : " ✘ (not loaded)");
        }
        return sb.toString();
    }

    boolean ready() {
        return worlds.size() == Realm.values().length;
    }

    Realm realmOf(World w) {
        for (Map.Entry<Realm, World> e : worlds.entrySet()) if (e.getValue().equals(w)) return e.getKey();
        return null;
    }

    boolean isRealm(World w) {
        return realmOf(w) != null;
    }

    Location bossSpot(Realm realm) {
        World w = worlds.get(realm);
        return new Location(w, 0.5, realm.bossY, realm.bossZ + 0.5, 180f, 0f);
    }

    /** Arrival points fan out in an arc facing the boss. */
    Location playerSpot(Realm realm, int index) {
        World w = worlds.get(realm);
        int lane = index % 9 - 4;
        int row = index / 9 % 3;
        return new Location(w, 0.5 + lane * 1.8, realm.playerY(), Realm.PLAYER_Z + row * 2 + 0.5, 180f, 0f);
    }

    // =====================================================================
    // Moving players
    // =====================================================================

    void setFightActive(boolean active) {
        fightActive = active;
    }

    /** Drags a player into a realm, remembering where they came from (the first time only). */
    void pull(Player p, Realm realm, int index) {
        if (!isRealm(p.getWorld())) returns.put(p.getUniqueId(), p.getLocation().clone());
        p.setFallDistance(0);
        p.teleport(playerSpot(realm, index));
    }

    /** Sends a player back to where they were pulled from (or the main world's spawn). */
    void sendHome(Player p) {
        Location back = returns.remove(p.getUniqueId());
        if (back == null || back.getWorld() == null || isRealm(back.getWorld())) {
            back = plugin.getServer().getWorlds().get(0).getSpawnLocation();
        }
        p.setFallDistance(0);
        p.setFireTicks(0);
        p.teleport(back);
    }

    void sendEveryoneHome() {
        for (World w : worlds.values()) {
            for (Player p : List.copyOf(w.getPlayers())) sendHome(p);
        }
    }

    /** Items left lying in the realms (loot, or the belongings of players who died) are thrown out at the rift. */
    void returnItems(Location rift) {
        if (rift == null || rift.getWorld() == null) return;
        for (World w : worlds.values()) {
            for (Entity e : List.copyOf(w.getEntities())) {
                if (e instanceof Item item) {
                    rift.getWorld().dropItem(rift.clone().add(0, 1, 0), item.getItemStack());
                    item.remove();
                }
            }
        }
    }

    // =====================================================================
    // Repairs
    // =====================================================================

    /** Queues a full rebuild of a realm's arena (columns are fixed a few per tick). */
    void repair(Realm realm) {
        World w = worlds.get(realm);
        if (w == null) return;
        for (Entity e : w.getEntities()) {
            if (!(e instanceof Player)) e.remove();
        }
        int r = realm.repairRadius;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                if (x * x + z * z <= r * r) repairQueue.add(new int[]{realm.ordinal(), x, z});
            }
        }
    }

    void repairAll() {
        for (Realm realm : Realm.values()) repair(realm);
    }

    boolean repairing() {
        return !repairQueue.isEmpty();
    }

    /** Called every tick by the boss manager. */
    void tick() {
        int columns = 24;
        while (columns-- > 0 && !repairQueue.isEmpty()) {
            int[] job = repairQueue.poll();
            Realm realm = Realm.values()[job[0]];
            World w = worlds.get(realm);
            if (w == null) continue;
            for (int y = realm.repairMinY; y <= realm.repairMaxY; y++) {
                Block b = w.getBlockAt(job[1], y, job[2]);
                Material want = realm.blockAt(job[1], y, job[2]);
                if (b.getType() != want) b.setType(want, false);
            }
        }
    }

    // =====================================================================
    // Events
    // =====================================================================

    @EventHandler(ignoreCancelled = true)
    public void onNaturalSpawn(CreatureSpawnEvent event) {
        if (!isRealm(event.getLocation().getWorld())) return;
        switch (event.getSpawnReason()) {
            case CUSTOM, COMMAND, SPAWNER_EGG, DEFAULT -> { }
            default -> event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (isRealm(event.getBlock().getWorld()) && !event.getPlayer().hasPermission(ADMIN_PERMISSION)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (isRealm(event.getBlock().getWorld()) && !event.getPlayer().hasPermission(ADMIN_PERMISSION)) event.setCancelled(true);
    }

    /** Falling off a realm drops you back onto the arena – bruised. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo().getBlockY() == event.getFrom().getBlockY()) return;
        Realm realm = realmOf(event.getTo().getWorld());
        if (realm == null || event.getTo().getY() > realm.voidY()) return;
        Player p = event.getPlayer();
        p.setFallDistance(0);
        p.teleport(playerSpot(realm, (int) (Math.random() * 18)));
        p.damage(6);
        p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.5f);
        p.sendActionBar(Component.text("The realm spits you back out...", NamedTextColor.DARK_PURPLE));
    }

    /** Logging in inside a realm with no fight running sends you home. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        if (!fightActive && isRealm(p.getWorld())) {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (p.isOnline() && isRealm(p.getWorld())) sendHome(p);
            }, 5L);
        }
    }

    /** Dying in a realm respawns you at home, not inside the arena. */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player p = event.getPlayer();
        if (!isRealm(event.getRespawnLocation().getWorld()) && !isRealm(p.getWorld())) return;
        Location back = returns.get(p.getUniqueId());
        if (back != null && back.getWorld() != null && !isRealm(back.getWorld())) event.setRespawnLocation(back);
        else if (isRealm(event.getRespawnLocation().getWorld())) {
            event.setRespawnLocation(plugin.getServer().getWorlds().get(0).getSpawnLocation());
        }
    }

    // =====================================================================
    // World generator
    // =====================================================================

    static final class Generator extends ChunkGenerator {
        private final Realm realm;

        Generator(Realm realm) {
            this.realm = realm;
        }

        @Override
        public void generateNoise(@NotNull WorldInfo info, @NotNull Random random, int chunkX, int chunkZ,
                                  @NotNull ChunkData data) {
            int minY = Math.max(data.getMinHeight(), 16);
            int maxY = Math.min(data.getMaxHeight() - 1, 112);
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    int x = (chunkX << 4) + lx, z = (chunkZ << 4) + lz;
                    if (x * x + z * z > 72 * 72) continue;
                    for (int y = minY; y <= maxY; y++) {
                        Material m = realm.blockAt(x, y, z);
                        if (m != Material.AIR) data.setBlock(lx, y, lz, m);
                    }
                }
            }
        }

        @Override
        public boolean shouldGenerateNoise() {
            return false;
        }

        @Override
        public boolean shouldGenerateSurface() {
            return false;
        }

        @Override
        public boolean shouldGenerateCaves() {
            return false;
        }

        @Override
        public boolean shouldGenerateDecorations() {
            return false;
        }

        @Override
        public boolean shouldGenerateMobs() {
            return false;
        }

        @Override
        public boolean shouldGenerateStructures() {
            return false;
        }

        @Override
        public BiomeProvider getDefaultBiomeProvider(@NotNull WorldInfo info) {
            return new BiomeProvider() {
                @Override
                public @NotNull Biome getBiome(@NotNull WorldInfo worldInfo, int x, int y, int z) {
                    return realm.biome;
                }

                @Override
                public @NotNull List<Biome> getBiomes(@NotNull WorldInfo worldInfo) {
                    return List.of(realm.biome);
                }
            };
        }

        @Override
        public Location getFixedSpawnLocation(@NotNull World world, @NotNull Random random) {
            return new Location(world, 0.5, realm.playerY(), Realm.PLAYER_Z + 0.5);
        }
    }
}
