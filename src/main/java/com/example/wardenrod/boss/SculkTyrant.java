package com.example.wardenrod.boss;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.SmallFireball;
import org.bukkit.entity.Warden;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.entity.WitherSkull;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** One live fight against the boss (Dreadmaw by default). Ticked by {@link BossManager}. */
final class SculkTyrant {

    enum Action { SPAWNING, IDLE, ROAR, BEAM, SPIKES, SMASH, ERUPTION, SKULLS, PHASE_SHIFT, DYING, AFTERMATH }

    private interface Effect {
        boolean tick();   // false = finished
        void remove();
    }

    // ---- Tuning ----
    static final int BURST_TICK = 70;
    static final int RIFT_TICK = 165;
    static final int SPAWN_TICKS = 205;
    static final double ANNOUNCE_RADIUS = 500;
    static final double BAR_RADIUS = 128;
    static final double AGGRO_RADIUS = 64;
    static final int COORDS_EVERY_TICKS = 20 * 60;
    static final float SPIKE_SCALE = 1.4f;
    static final int MAX_MINIONS = 6;

    private final BossManager manager;
    private final RealmManager realms;
    private final Plugin plugin;
    Warden warden;
    final BossModel model;
    final String name;
    final double maxHp;
    double hp;
    private final double damageMultiplier;
    private final double pullRadius;
    private final int returnDelayTicks;
    int phase = 1;
    Action action = Action.SPAWNING;
    /** The arena the fight is in, or null while still in the overworld. */
    Realm realm;
    private int at;                 // ticks into the current action
    private long tick;
    private long fightStartTick = -1;
    boolean applyingDamage;         // true while our own abilities deal damage

    private final Map<Action, Long> readyAt = new EnumMap<>(Action.class);
    private long nextAbility;
    private Player target;
    private boolean hadTarget;
    final BossBar bar;
    private final Set<UUID> barViewers = new HashSet<>();
    final Map<UUID, Double> damageBy = new HashMap<>();
    private final List<Effect> effects = new ArrayList<>();
    private final List<LivingEntity> minions = new ArrayList<>();
    private final Infection infection = new Infection();
    private final BossModel.Pose goal = new BossModel.Pose();
    /** Where it burst out of the ground; the rift into the realms stays open here. */
    final Location riftPoint;
    private float yaw;
    private double walkPhase;
    private Location last;
    private int swingTicks, jawTicks, flashTicks, invalidTicks;
    private boolean swingRight;
    private World ticketWorld;
    private int ticketX, ticketZ;
    private boolean ticketHeld;
    private final Map<String, Long> hazardAt = new HashMap<>();
    private final ThreadLocalRandom rnd = ThreadLocalRandom.current();

    SculkTyrant(BossManager manager, Location at, double maxHp, double damageMultiplier) {
        this.manager = manager;
        this.realms = manager.realms();
        this.plugin = manager.plugin();
        this.name = manager.bossName();
        this.maxHp = maxHp;
        this.hp = maxHp;
        this.damageMultiplier = damageMultiplier;
        this.pullRadius = manager.pullRadius();
        this.returnDelayTicks = manager.returnDelaySeconds() * 20;
        this.yaw = at.getYaw();

        Block ground = solidGround(at.getWorld(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
        Location base = ground != null ? ground.getLocation().add(0.5, 1, 0.5) : at.clone();
        base.setYaw(yaw);
        base.setPitch(0);
        this.riftPoint = base.clone();

        warden = spawnWarden(base, 1000);

        model = new BossModel(plugin);
        model.pose.copyFrom(spawnPose(0));
        model.spawn(base, true);
        model.update(base, yaw);

        bar = BossBar.bossBar(barName(), 1f, BossBar.Color.BLUE, BossBar.Overlay.NOTCHED_20);
        realms.setFightActive(true);
        announceSpawn(base);
    }

    private Warden spawnWarden(Location at, double health) {
        return at.getWorld().spawn(at, Warden.class, w -> {
            w.setAI(false);
            w.setInvulnerable(action == Action.SPAWNING);
            w.setPersistent(false);
            w.setRemoveWhenFarAway(false);
            w.setSilent(true);
            w.setCustomNameVisible(false);
            w.customName(Component.text(name));
            w.setInvisible(true);
            w.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, PotionEffect.INFINITE_DURATION, 0, false, false, false));
            w.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0, false, false, false));
            attr(w, Attribute.SCALE, 2.6);
            attr(w, Attribute.MAX_HEALTH, 1000);
            attr(w, Attribute.KNOCKBACK_RESISTANCE, 1.0);
            attr(w, Attribute.FOLLOW_RANGE, 96);
            attr(w, Attribute.STEP_HEIGHT, 2.0);
            attr(w, Attribute.MOVEMENT_SPEED, phase == 1 ? 0.3 : phase == 2 ? 0.34 : 0.37);
            w.setHealth(Math.max(1, Math.min(1000, health)));
            w.getPersistentDataContainer().set(manager.bossKey, PersistentDataType.BYTE, (byte) 1);
        });
    }

    // =====================================================================
    // Main loop
    // =====================================================================

    /** @return false once the fight is over and everything has been removed. */
    boolean tick() {
        tick++;
        at++;
        if (action != Action.AFTERMATH && !warden.isDead() && !warden.isValid()) {
            // the chunk under it isn't loaded (e.g. just after moving realms) – load it and wait
            Location l = warden.getLocation();
            if (l.getWorld() != null) {
                l.getWorld().getChunkAt(l.getBlockX() >> 4, l.getBlockZ() >> 4);
                holdChunk(l);
            }
            if (++invalidTicks < 200) return true;
        } else {
            invalidTicks = 0;
        }
        if (!warden.isValid() && action != Action.AFTERMATH) {
            plugin.getLogger().warning("Boss body was lost (dead=" + warden.isDead() + ") – ending the fight.");
            manager.broadcast(Component.text("☠ " + name + " slipped back into the dark...", NamedTextColor.DARK_AQUA));
            remove();
            return false;
        }
        Location loc = action == Action.AFTERMATH ? null : warden.getLocation();
        if (loc != null) holdChunk(loc);

        if (action == Action.AFTERMATH) {
            return tickAftermath();
        }

        if (tick % 10 == 0 && action != Action.DYING) target = findTarget(loc);

        boolean wantAi = action == Action.IDLE && target != null;
        if (warden.hasAI() != wantAi) warden.setAI(wantAi);
        if (wantAi && tick % 20 == 0) {
            warden.setAnger(target, 150);
            warden.setTarget(target);
        }

        if (action == Action.IDLE && target != null && !hadTarget && ready(Action.ROAR)) start(Action.ROAR, 500);
        hadTarget = target != null;

        if (action == Action.IDLE && target != null && tick >= nextAbility) pickAbility(loc);

        boolean finished = runAction(loc);
        if (finished) return false;
        if (action == Action.AFTERMATH) return true;
        if (realm != null && warden.getLocation().getY() < realm.voidY()) {
            warden.teleport(realms.bossSpot(realm));          // it never falls out of its own realm
            warden.setFallDistance(0);
        }
        loc = warden.getLocation();

        if (realm != null && action != Action.DYING && action != Action.SPAWNING) tickHazards(loc);
        if (realm != null && tick % 5 == 0) tickRift();

        animate(loc);
        model.update(loc, yaw);
        if (flashTicks > 0 && --flashTicks == 0) model.flash(false);

        for (Iterator<Effect> it = effects.iterator(); it.hasNext(); ) {
            Effect e = it.next();
            if (!e.tick()) {
                e.remove();
                it.remove();
            }
        }
        minions.removeIf(m -> !m.isValid() || m.isDead());
        infection.tick(action == Action.SPAWNING ? 90 : 40);

        if (tick % 5 == 0) bar.progress((float) Math.max(0, Math.min(1, hp / maxHp)));
        if (tick % 20 == 0) refreshBarViewers(loc);
        if (fightStartTick >= 0 && (tick - fightStartTick) % COORDS_EVERY_TICKS == 0 && tick != fightStartTick) {
            announceWhere();
        }
        return true;
    }

    // =====================================================================
    // Actions
    // =====================================================================

    private boolean ready(Action a) {
        return tick >= readyAt.getOrDefault(a, 0L);
    }

    private double speedUp() {
        return phase == 1 ? 1 : phase == 2 ? 0.85 : 0.7;
    }

    private void start(Action a, int cooldown) {
        action = a;
        at = 0;
        readyAt.put(a, tick + (long) (cooldown * speedUp()));
    }

    private void finish() {
        action = Action.IDLE;
        at = 0;
        nextAbility = tick + (long) ((45 + rnd.nextInt(40)) * speedUp());
    }

    private void pickAbility(Location loc) {
        double dist = target.getLocation().distance(loc);
        List<Action> options = new ArrayList<>();
        if (ready(Action.BEAM) && dist > 5) options.add(Action.BEAM);
        if (ready(Action.SPIKES)) options.add(Action.SPIKES);
        if (ready(Action.SMASH) && dist < 12) { options.add(Action.SMASH); options.add(Action.SMASH); }
        if (phase >= 2 && ready(Action.ERUPTION)) options.add(Action.ERUPTION);
        if (phase >= 3 && ready(Action.SKULLS)) { options.add(Action.SKULLS); options.add(Action.SKULLS); }
        if (options.isEmpty()) return;
        Action a = options.get(rnd.nextInt(options.size()));
        switch (a) {
            case BEAM -> start(a, 180);
            case SPIKES -> start(a, 140);
            case SMASH -> start(a, 160);
            case ERUPTION -> start(a, 220);
            case SKULLS -> start(a, 120);
            default -> { }
        }
    }

    /** @return true if the fight is completely over. */
    private boolean runAction(Location loc) {
        World w = loc.getWorld();
        switch (action) {
            case SPAWNING -> tickSpawn(loc);
            case IDLE -> yaw = approachYaw(yaw, warden.getBodyYaw(), 0.3f);
            case ROAR -> {
                faceTarget(loc);
                if (at == 8) roarBlast(loc, 14);
                if (at >= 46) finish();
            }
            case BEAM -> tickBeam(loc);
            case SPIKES -> tickSpikes(loc);
            case SMASH -> tickSmash(loc);
            case ERUPTION -> tickEruption(loc);
            case SKULLS -> tickSkulls(loc);
            case PHASE_SHIFT -> tickPhaseShift(loc);
            case DYING -> tickDying(loc);
            default -> { }
        }
        return w == null;
    }

    /** A roar you feel: sound, a ring of force and loose debris – no blindness. */
    private void roarBlast(Location loc, double radius) {
        World w = loc.getWorld();
        Location mouth = model.worldPoint("head", 0, -2, 22);
        w.playSound(loc, Sound.ENTITY_WARDEN_ROAR, 8f, phase == 1 ? 0.7f : 0.55f);
        w.playSound(loc, Sound.ENTITY_RAVAGER_ROAR, 6f, 0.5f);
        if (phase == 2) w.playSound(loc, Sound.ENTITY_BLAZE_AMBIENT, 6f, 0.5f);
        if (phase == 3) w.playSound(loc, Sound.ENTITY_WITHER_AMBIENT, 6f, 0.5f);
        if (mouth != null) w.spawnParticle(Particle.SONIC_BOOM, mouth, 1);
        effects.add(new ShockwaveEffect(loc, groundData(loc)));
        for (LivingEntity e : victims(loc, radius)) push(e, loc, 1.1, 0.45);
    }

    // ---------------------------------------------------------------- spawn
    private void tickSpawn(Location loc) {
        World w = loc.getWorld();
        if (at % 10 == 1) {
            for (Player p : w.getPlayers()) {
                if (p.getLocation().distanceSquared(loc) <= ANNOUNCE_RADIUS * ANNOUNCE_RADIUS) model.showTo(p);
            }
        }
        if (at == 1) effects.add(new CraterEffect(riftPoint));

        // the build-up: a heartbeat that speeds up, rumbling and cracking
        int beat = at < 30 ? 20 : at < 50 ? 12 : 7;
        if (at < BURST_TICK && at % beat == 0) {
            w.playSound(loc, Sound.ENTITY_WARDEN_HEARTBEAT, 6f, 0.5f);
            w.playSound(loc, Sound.ENTITY_WARDEN_DIG, 5f, 0.5f + at / 140f);
        }
        if (at < BURST_TICK && at % 5 == 0) w.playSound(loc, Sound.BLOCK_DEEPSLATE_BREAK, 3f, 0.4f + rnd.nextFloat() * 0.2f);
        if (at == 46) w.playSound(loc, Sound.ENTITY_WARDEN_EMERGE, 8f, 0.6f);

        if (at == BURST_TICK) {
            w.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 8f, 0.5f);
            w.playSound(loc, Sound.ENTITY_DRAGON_FIREBALL_EXPLODE, 6f, 0.5f);
            w.playSound(loc, Sound.BLOCK_SCULK_SHRIEKER_SHRIEK, 8f, 0.5f);
            w.spawnParticle(Particle.EXPLOSION_EMITTER, loc.clone().add(0, 0.5, 0), 2, 1, 0.5, 1, 0);
            w.spawnParticle(Particle.SCULK_SOUL, loc.clone().add(0, 1, 0), 80, 2.5, 1.5, 2.5, 0.15);
            w.spawnParticle(Particle.BLOCK, loc.clone().add(0, 1, 0), 200, 3, 1.5, 3, 0.4, groundData(loc));
            for (LivingEntity e : victims(loc, 14)) {
                push(e, loc, 1.6, 0.7);
                if (e.getLocation().distanceSquared(loc) < 36) hurt(e, 8);
            }
        }
        if (at > BURST_TICK && at < 130 && at % 9 == 0) {
            w.playSound(loc, Sound.BLOCK_SCULK_BREAK, 3f, 0.5f);
            w.playSound(loc, Sound.ENTITY_WARDEN_STEP, 6f, 0.5f);
        }
        if (at == BURST_TICK + 34) infect(loc, 14, 1);
        if (at == 125) infect(loc, 26, 1);
        if (at == 142) roarBlast(loc, 16);

        // the rift tears open and drags everyone close by into the first realm
        if (at >= RIFT_TICK && at < SPAWN_TICKS) {
            double k = (at - RIFT_TICK) / (double) (SPAWN_TICKS - RIFT_TICK);
            double r = 2 + k * 18;
            int points = (int) (24 + r * 6);
            for (int i = 0; i < points; i += 2) {
                double a = Math.PI * 2 * i / points + at * 0.08;
                Location p = loc.clone().add(Math.cos(a) * r, 0.3 + rnd.nextDouble() * 2, Math.sin(a) * r);
                w.spawnParticle(Particle.REVERSE_PORTAL, p, 2, 0.1, 0.4, 0.1, 0.02);
            }
            w.spawnParticle(Particle.PORTAL, loc.clone().add(0, 4, 0), 60, 2.5, 3, 2.5, 1.2);
            if (at == RIFT_TICK) {
                w.playSound(loc, Sound.BLOCK_END_PORTAL_SPAWN, 8f, 0.5f);
                w.playSound(loc, Sound.BLOCK_PORTAL_TRIGGER, 6f, 0.5f);
                Title t = Title.title(Component.text("The ground opens beneath you", NamedTextColor.DARK_AQUA, TextDecoration.BOLD),
                        Component.text(name + " is dragging you into " + Realm.DEEP_DARK.title + "...", NamedTextColor.AQUA),
                        Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(2500), Duration.ofMillis(600)));
                for (Player p : pullable(loc)) p.showTitle(t);
            }
        }
        if (at >= SPAWN_TICKS) {
            model.reveal();
            warden.setInvulnerable(false);
            fightStartTick = tick;
            if (realms.ready()) {
                enterRealm(Realm.DEEP_DARK, pullable(loc));
            } else {
                plugin.getLogger().warning("Realm worlds are not loaded – fighting in the overworld instead. "
                        + "Check the startup log for 'Could not create realm world'.");
                manager.broadcast(Component.text("☠ The realms failed to open – " + name + " fights here instead.", NamedTextColor.RED));
            }
            refreshBarViewers(warden.getLocation());
            finish();
            nextAbility = tick + 50;
        }
    }

    /** Players the rift may grab around loc. */
    private List<Player> pullable(Location loc) {
        List<Player> out = new ArrayList<>();
        for (Player p : loc.getWorld().getPlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR || p.isDead()) continue;
            if (p.getLocation().distanceSquared(loc) <= pullRadius * pullRadius) out.add(p);
        }
        return out;
    }

    // ---------------------------------------------------------------- realms
    /** Moves the boss and the given players into a realm. */
    private void enterRealm(Realm next, List<Player> who) {
        for (Effect e : effects) e.remove();
        effects.clear();
        clearMinions();
        hazardAt.clear();
        realm = next;
        Location spot = realms.bossSpot(next);
        World arena = spot.getWorld();
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 2; cz++) arena.getChunkAt(cx, cz);   // load the arena before anything spawns
        }
        holdChunk(spot);
        yaw = spot.getYaw();
        // a fresh body in the new world (cross-world teleports of mobs are unreliable)
        Warden old = warden;
        warden = spawnWarden(spot, old.getHealth());
        old.remove();
        warden.setRotation(yaw, 0);
        model.relocate(spot);
        model.update(spot, yaw);
        last = null;

        Title t = Title.title(Component.text(next.title, phaseColor(phase), TextDecoration.BOLD),
                Component.text(realmSubtitle(next), NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(3000), Duration.ofMillis(800)));
        int i = 0;
        for (Player p : who) {
            realms.pull(p, next, i++);
            p.showTitle(t);
            p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.5f);
            p.playSound(p.getLocation(), Sound.AMBIENT_CAVE, 1f, 0.6f);
            p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 60, 4, false, false, false));
        }
        World w = spot.getWorld();
        w.playSound(spot, Sound.ENTITY_WARDEN_EMERGE, 8f, 0.5f);
        w.spawnParticle(Particle.REVERSE_PORTAL, spot.clone().add(0, 3, 0), 300, 3, 4, 3, 0.15);
        nextAbility = tick + 60;
    }

    private static String realmSubtitle(Realm r) {
        return switch (r) {
            case DEEP_DARK -> "The ancient city remembers. The ground will turn on you.";
            case MOLTEN -> "The lake boils. The floor will not hold.";
            case WITHER -> "Its throne of blackstone. Do not fall.";
        };
    }

    /** The rift at the spawn point stays open: walk into it to join the fight. */
    private void tickRift() {
        World w = riftPoint.getWorld();
        if (w == null || action == Action.DYING) return;
        if (!w.isChunkLoaded(riftPoint.getBlockX() >> 4, riftPoint.getBlockZ() >> 4)) return;
        double spin = tick * 0.15;
        for (int i = 0; i < 10; i++) {
            double a = spin + i * Math.PI / 5;
            double y = 1.6 + Math.sin(a * 0.5) * 1.4;
            w.spawnParticle(Particle.REVERSE_PORTAL, riftPoint.clone().add(Math.cos(a) * 1.1, y, Math.sin(a) * 1.1), 1, 0, 0, 0, 0);
        }
        w.spawnParticle(Particle.DUST, riftPoint.clone().add(0, 1.6, 0), 12, 0.25, 1.1, 0.25, 0,
                new Particle.DustOptions(phaseColor(), 1.6f));
        if (tick % 40 == 0) w.playSound(riftPoint, Sound.BLOCK_PORTAL_AMBIENT, 1.2f, 0.5f);
        for (Player p : w.getPlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR) continue;
            if (p.getLocation().distanceSquared(riftPoint.clone().add(0, 1, 0)) > 2.2 * 2.2) continue;
            realms.pull(p, realm, rnd.nextInt(18));
            p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.5f);
            p.showTitle(Title.title(Component.text(realm.title, phaseColor(phase), TextDecoration.BOLD),
                    Component.text("You stepped through the rift.", NamedTextColor.GRAY),
                    Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(2000), Duration.ofMillis(500))));
        }
    }

    // ---------------------------------------------------------------- hazards
    private boolean hazardReady(String key, int every) {
        long next = hazardAt.getOrDefault(key, tick + 60 + rnd.nextInt(60));
        hazardAt.putIfAbsent(key, next);
        if (tick < next) return false;
        hazardAt.put(key, tick + (long) (every * speedUp()) + rnd.nextInt(30));
        return true;
    }

    private List<Player> realmPlayers() {
        List<Player> out = new ArrayList<>();
        for (Player p : warden.getWorld().getPlayers()) {
            if (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE) {
                if (!p.isDead()) out.add(p);
            }
        }
        return out;
    }

    private Player randomPlayer() {
        List<Player> ps = realmPlayers();
        return ps.isEmpty() ? null : ps.get(rnd.nextInt(ps.size()));
    }

    private void tickHazards(Location loc) {
        if (realmPlayers().isEmpty()) return;
        switch (realm) {
            case DEEP_DARK -> {
                if (hazardReady("spikes", 130)) {
                    Player p = randomPlayer();
                    if (p != null) {
                        p.sendActionBar(Component.text("The floor shifts under you!", NamedTextColor.DARK_AQUA));
                        for (int i = 0; i < 6; i++) {
                            double a = Math.PI * 2 * i / 6;
                            addSpike(p.getLocation().add(Math.cos(a) * 2.2, 0, Math.sin(a) * 2.2), 10);
                        }
                        addSpike(p.getLocation(), 22);
                    }
                }
                if (hazardReady("cavein", 150)) {
                    Player p = randomPlayer();
                    if (p != null) effects.add(new CaveInEffect(p.getLocation()));
                }
                if (hazardReady("shriek", 210)) {
                    List<int[]> all = realm.shriekers();
                    for (Player p : realmPlayers()) {
                        int[] best = null;
                        double bd = Double.MAX_VALUE;
                        for (int[] s : all) {
                            double d = sq(s[0] - p.getX()) + sq(s[1] - p.getZ());
                            if (d < bd) { bd = d; best = s; }
                        }
                        if (best != null && bd < 20 * 20) {
                            effects.add(new ShriekEffect(new Location(warden.getWorld(), best[0] + 0.5, Realm.FLOOR + 1.5, best[1] + 0.5)));
                        }
                    }
                }
            }
            case MOLTEN -> {
                if (hazardReady("lavafloor", 110)) {
                    Player p = randomPlayer();
                    if (p != null) effects.add(new LavaFloorEffect(p.getLocation()));
                }
                if (hazardReady("geyser", 95)) {
                    for (int i = 0; i < 2; i++) {
                        Player p = randomPlayer();
                        if (p != null) addEruption(p.getLocation());
                    }
                }
                if (hazardReady("embers", 170)) emberRain();
                if (hazardReady("blazes", 170)) summonMinions(true);
            }
            case WITHER -> {
                if (hazardReady("turret", 70)) pillarTurret();
                if (hazardReady("soulfire", 120)) {
                    for (int i = 0; i < 2; i++) {
                        Player p = randomPlayer();
                        if (p != null) addEruption(p.getLocation());
                    }
                }
                if (hazardReady("crumble", 170)) {
                    Player p = randomPlayer();
                    if (p != null) effects.add(new CrumbleEffect(p.getLocation()));
                }
                if (hazardReady("skeletons", 170)) summonMinions(false);
            }
        }
    }

    private void emberRain() {
        World w = warden.getWorld();
        w.playSound(warden.getLocation(), Sound.ITEM_FIRECHARGE_USE, 5f, 0.5f);
        for (Player p : realmPlayers()) {
            p.sendActionBar(Component.text("Embers rain from the sky!", NamedTextColor.GOLD));
            for (int i = 0; i < 5; i++) {
                Location from = p.getLocation().add(rnd.nextDouble(-5, 5), 18 + rnd.nextDouble(4), rnd.nextDouble(-5, 5));
                Vector dir = p.getLocation().add(rnd.nextDouble(-2, 2), 0, rnd.nextDouble(-2, 2)).toVector().subtract(from.toVector()).normalize();
                w.spawn(from, SmallFireball.class, f -> {
                    f.setShooter(warden);
                    f.setDirection(dir);
                    f.setVelocity(dir.clone().multiply(0.9));
                    f.getPersistentDataContainer().set(manager.bossKey, PersistentDataType.BYTE, (byte) 1);
                });
            }
        }
    }

    private void pillarTurret() {
        List<int[]> pillars = realm.pillars();
        World w = warden.getWorld();
        for (int n = 0; n < 2; n++) {
            int idx = rnd.nextInt(pillars.size());
            int[] c = pillars.get(idx);
            Location muzzle = new Location(w, c[0] + 0.5, realm.pillarTop(idx) + 1.6, c[1] + 0.5);
            Player aim = nearestPlayer(muzzle, 48);
            if (aim == null) continue;
            Vector dir = aim.getEyeLocation().toVector().subtract(muzzle.toVector()).normalize();
            w.spawnParticle(Particle.SOUL_FIRE_FLAME, muzzle, 30, 0.6, 0.4, 0.6, 0.05);
            w.playSound(muzzle, Sound.ENTITY_WITHER_SHOOT, 3f, 0.6f);
            w.spawn(muzzle.clone().add(dir), WitherSkull.class, s -> {
                s.setShooter(warden);
                s.setDirection(dir);
                s.setVelocity(dir.clone().multiply(1.1));
                s.getPersistentDataContainer().set(manager.bossKey, PersistentDataType.BYTE, (byte) 1);
            });
        }
    }

    private void summonMinions(boolean blazes) {
        if (minions.size() >= MAX_MINIONS) return;
        World w = warden.getWorld();
        int count = Math.min(2, MAX_MINIONS - minions.size());
        for (int i = 0; i < count; i++) {
            double a = rnd.nextDouble(Math.PI * 2), r = rnd.nextDouble(blazes ? 7 : 12, blazes ? 17 : 19);
            Location at = new Location(w, Math.cos(a) * r, Realm.FLOOR + (blazes ? 4 : 1), Math.sin(a) * r);
            w.spawnParticle(blazes ? Particle.FLAME : Particle.SOUL, at, 60, 0.6, 1.2, 0.6, 0.06);
            w.playSound(at, blazes ? Sound.ENTITY_BLAZE_AMBIENT : Sound.ENTITY_WITHER_SKELETON_AMBIENT, 3f, 0.6f);
            LivingEntity m = blazes
                    ? w.spawn(at, Blaze.class, b -> tagMinion(b))
                    : w.spawn(at, WitherSkeleton.class, s -> tagMinion(s));
            minions.add(m);
        }
        Player p = randomPlayer();
        if (p != null) {
            p.sendActionBar(Component.text(name + " calls " + (blazes ? "blazes" : "wither skeletons") + " to its side!",
                    blazes ? NamedTextColor.GOLD : NamedTextColor.DARK_GRAY));
        }
    }

    private void tagMinion(LivingEntity e) {
        e.getPersistentDataContainer().set(manager.minionKey, PersistentDataType.BYTE, (byte) 1);
        e.setPersistent(false);
        e.setRemoveWhenFarAway(false);
        if (e instanceof Mob mob) {
            Player p = nearestPlayer(e.getLocation(), 64);
            if (p != null) mob.setTarget(p);
        }
    }

    private void clearMinions() {
        for (LivingEntity m : minions) if (m.isValid()) m.remove();
        minions.clear();
    }

    // ---------------------------------------------------------------- beam
    private void tickBeam(Location loc) {
        World w = loc.getWorld();
        faceTarget(loc);
        Location mouth = model.worldPoint("head", 0, -2, 22);
        if (at == 1) {
            w.playSound(loc, phase == 1 ? Sound.ENTITY_WARDEN_SONIC_CHARGE : phase == 2 ? Sound.ENTITY_BLAZE_AMBIENT
                    : Sound.ENTITY_WITHER_AMBIENT, 6f, phase == 1 ? 1f : 0.6f);
        }
        if (at < 30 && mouth != null) {
            for (int i = 0; i < 6; i++) {
                Vector off = randomUnit().multiply(3);
                Location p = mouth.clone().add(off);
                w.spawnParticle(phaseParticle(), p, 0, -off.getX(), -off.getY(), -off.getZ(), 0.12);
            }
        }
        if (at == 30 && mouth != null && target != null) {
            Vector dir = target.getEyeLocation().toVector().subtract(mouth.toVector());
            if (dir.lengthSquared() < 0.01) dir = forward(loc, 1).toVector().subtract(loc.toVector());
            fireBeam(mouth, dir.normalize());
        }
        if (at >= 55) finish();
    }

    private void fireBeam(Location from, Vector dir) {
        World w = from.getWorld();
        double max = 46;
        RayTraceResult hit = w.rayTraceBlocks(from, dir, max, FluidCollisionMode.NEVER, true);
        double len = hit != null ? hit.getHitPosition().distance(from.toVector()) : max;

        for (LivingEntity e : victims(from.clone().add(dir.clone().multiply(len / 2)), len / 2 + 3)) {
            Vector p = e.getLocation().add(0, e.getHeight() / 2, 0).toVector().subtract(from.toVector());
            double t = p.dot(dir);
            if (t < 0 || t > len) continue;
            if (p.subtract(dir.clone().multiply(t)).lengthSquared() > 1.7 * 1.7) continue;
            hurt(e, phase == 1 ? 18 : phase == 2 ? 20 : 16);
            if (phase == 2) e.setFireTicks(Math.max(e.getFireTicks(), 160));
            if (phase == 3) {
                e.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 160, 1));
                e.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 120, 3));
            }
        }

        Particle.DustOptions dust = new Particle.DustOptions(phaseColor(), 2f);
        for (double d = 1; d < len; d += 0.8) {
            Location p = from.clone().add(dir.clone().multiply(d));
            w.spawnParticle(Particle.DUST, p, 2, 0.15, 0.15, 0.15, 0, dust);
            if (phase == 1 && ((int) d) % 3 == 0) w.spawnParticle(Particle.SONIC_BOOM, p, 1);
            if (phase == 2) w.spawnParticle(Particle.FLAME, p, 2, 0.2, 0.2, 0.2, 0.02);
            if (phase == 3) w.spawnParticle(Particle.LARGE_SMOKE, p, 1, 0.15, 0.15, 0.15, 0.01);
        }
        w.playSound(from, Sound.ENTITY_WARDEN_SONIC_BOOM, 6f, phase == 1 ? 1f : phase == 2 ? 0.7f : 0.5f);
        if (phase == 2) w.playSound(from, Sound.ENTITY_BLAZE_SHOOT, 4f, 0.6f);
        if (phase == 3) w.playSound(from, Sound.ENTITY_WITHER_SHOOT, 4f, 0.5f);

        Location end = from.clone().add(dir.clone().multiply(len));
        if (hit != null) {
            w.spawnParticle(Particle.EXPLOSION, end, 2, 0.4, 0.4, 0.4, 0);
            infect(end, 3.5, phase);
        }
        effects.add(new BeamEffect(from, dir, len));
    }

    // ---------------------------------------------------------------- spikes
    private void tickSpikes(Location loc) {
        World w = loc.getWorld();
        faceTarget(loc);
        if (at == 1) w.playSound(loc, Sound.ENTITY_RAVAGER_ROAR, 4f, 0.6f);
        if (at == 16) {
            Location hand = model.worldPoint("hand_r", 0, -14, 2);
            if (hand == null) hand = forward(loc, 3);
            w.playSound(hand, Sound.ENTITY_GENERIC_EXPLODE, 3f, 0.6f);
            w.spawnParticle(Particle.EXPLOSION, hand, 2, 0.5, 0.2, 0.5, 0);
            Vector dir = target != null
                    ? target.getLocation().toVector().subtract(loc.toVector()).setY(0)
                    : forward(loc, 1).toVector().subtract(loc.toVector());
            if (dir.lengthSquared() < 0.01) dir = new Vector(0, 0, 1);
            dir.normalize();
            Vector side = new Vector(-dir.getZ(), 0, dir.getX());
            for (int i = 0; i < 15; i++) {
                Location p = loc.clone().add(dir.clone().multiply(3 + i * 1.9))
                        .add(side.clone().multiply(rnd.nextDouble(-0.6, 0.6)));
                addSpike(p, i * 2);
            }
            if (phase >= 2) {
                for (int i = 0; i < 10; i++) {
                    double a = Math.PI * 2 * i / 10;
                    addSpike(loc.clone().add(Math.cos(a) * 4.5, 0, Math.sin(a) * 4.5), 6);
                }
            }
            if (phase >= 3) {
                for (LivingEntity e : victims(loc, 25)) {
                    if (e instanceof Player) addSpike(e.getLocation(), 12);
                }
            }
        }
        if (at >= 50) finish();
    }

    private void addSpike(Location near, int delay) {
        Block ground = solidGround(near.getWorld(), near.getBlockX(), near.getBlockY(), near.getBlockZ());
        Location base = ground != null
                ? ground.getLocation().add(0.5, 1, 0.5)
                : new Location(near.getWorld(), near.getBlockX() + 0.5, near.getBlockY(), near.getBlockZ() + 0.5);
        effects.add(new SpikeEffect(base, delay, ground));
    }

    // ---------------------------------------------------------------- smash
    private void tickSmash(Location loc) {
        World w = loc.getWorld();
        faceTarget(loc);
        if (at == 1) w.playSound(loc, Sound.ENTITY_RAVAGER_ROAR, 5f, 0.5f);
        if (at == 28) {
            Location impact = forward(loc, 4);
            Block g = solidGround(w, impact.getBlockX(), impact.getBlockY(), impact.getBlockZ());
            if (g != null) impact = g.getLocation().add(0.5, 1, 0.5);
            BlockData debrisData = g != null ? g.getBlockData() : Material.DEEPSLATE.createBlockData();

            w.spawnParticle(Particle.EXPLOSION_EMITTER, impact, 1);
            w.playSound(impact, Sound.ENTITY_GENERIC_EXPLODE, 6f, 0.55f);
            w.playSound(impact, Sound.ENTITY_WARDEN_ATTACK_IMPACT, 6f, 0.6f);
            w.playSound(impact, Sound.BLOCK_ANVIL_LAND, 3f, 0.5f);

            double radius = 9;
            for (LivingEntity e : victims(impact, radius)) {
                double d = e.getLocation().distance(impact);
                if (d > radius) continue;
                hurt(e, 26 * (1 - d / radius * 0.6));
                push(e, impact, 1.5, 0.8);
                if (phase == 2) e.setFireTicks(Math.max(e.getFireTicks(), 100));
                if (phase == 3) e.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 100, 1));
            }
            effects.add(new ShockwaveEffect(impact, debrisData));
            for (int i = 0; i < 12; i++) {
                Vector v = new Vector(rnd.nextDouble(-0.5, 0.5), rnd.nextDouble(0.6, 1.1), rnd.nextDouble(-0.5, 0.5));
                effects.add(new DebrisEffect(impact.clone().add(0, 0.5, 0), debrisData, v));
            }
            infect(impact, 6, phase);
        }
        if (at >= 52) finish();
    }

    // ---------------------------------------------------------------- eruption (phase 2+)
    private void tickEruption(Location loc) {
        World w = loc.getWorld();
        faceTarget(loc);
        if (at == 1) {
            w.playSound(loc, Sound.ENTITY_WARDEN_ROAR, 5f, 0.5f);
            w.playSound(loc, Sound.ITEM_FIRECHARGE_USE, 4f, 0.5f);
        }
        if (at == 8) {
            int n = 0;
            for (LivingEntity e : victims(loc, 32)) {
                if (e instanceof Player && n++ < 10) addEruption(e.getLocation());
            }
            for (int i = 0; i < 4; i++) addEruption(loc.clone().add(rnd.nextDouble(-10, 10), 0, rnd.nextDouble(-10, 10)));
        }
        if (at >= 50) finish();
    }

    private void addEruption(Location near) {
        Block ground = solidGround(near.getWorld(), near.getBlockX(), near.getBlockY(), near.getBlockZ());
        Location base = ground != null ? ground.getLocation().add(0.5, 1, 0.5) : near.clone();
        effects.add(new EruptionEffect(base, ground));
    }

    // ---------------------------------------------------------------- skulls (phase 3)
    private void tickSkulls(Location loc) {
        faceTarget(loc);
        if (at == 10 || at == 18 || at == 26 || at == 34) {
            List<LivingEntity> players = new ArrayList<>();
            for (LivingEntity e : victims(loc, 44)) if (e instanceof Player) players.add(e);
            if (players.isEmpty() && target != null) players.add(target);
            if (players.isEmpty()) return;
            for (String skull : new String[]{"skull_r", "skull_l"}) {
                Location mouth = model.worldPoint(skull, 0, 4, 7);
                if (mouth == null) continue;
                LivingEntity aim = players.get(rnd.nextInt(players.size()));
                Vector dir = aim.getEyeLocation().toVector().subtract(mouth.toVector());
                if (dir.lengthSquared() < 0.01) continue;
                dir.normalize().add(randomUnit().multiply(0.06)).normalize();
                final Vector shot = dir;
                mouth.getWorld().spawn(mouth, WitherSkull.class, s -> {
                    s.setShooter(warden);
                    s.setCharged(rnd.nextDouble() < 0.3);
                    s.setDirection(shot);
                    s.setVelocity(shot.clone().multiply(1.3));
                    s.getPersistentDataContainer().set(manager.bossKey, PersistentDataType.BYTE, (byte) 1);
                });
                mouth.getWorld().playSound(mouth, Sound.ENTITY_WITHER_SHOOT, 3f, 0.8f);
            }
        }
        if (at >= 50) finish();
    }

    // ---------------------------------------------------------------- phase shift
    private void startPhaseShift(int newPhase) {
        phase = newPhase;
        start(Action.PHASE_SHIFT, 0);
        Location loc = warden.getLocation();
        Component title = newPhase == 2
                ? Component.text("PHASE II", NamedTextColor.RED, TextDecoration.BOLD)
                : Component.text("PHASE III", NamedTextColor.DARK_PURPLE, TextDecoration.BOLD);
        Component sub = newPhase == 2
                ? Component.text(name + "'s sculk ignites into magma!", NamedTextColor.GOLD)
                : Component.text(name + " rots into something worse...", NamedTextColor.GRAY);
        for (Player p : loc.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(loc) > 160 * 160) continue;
            p.showTitle(Title.title(title, sub, Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2500), Duration.ofMillis(600))));
        }
        loc.getWorld().playSound(loc, Sound.ENTITY_WARDEN_ANGRY, 6f, 0.5f);
    }

    private void tickPhaseShift(Location loc) {
        World w = loc.getWorld();
        if (at < 28 && at % 3 == 0) {
            w.spawnParticle(phase == 2 ? Particle.LAVA : Particle.SMOKE, loc.clone().add(0, 3, 0), 12, 1.5, 2, 1.5, 0.05);
        }
        if (at == 28) {
            model.setPhase(phase);
            bar.name(barName());
            bar.color(phase == 2 ? BossBar.Color.RED : BossBar.Color.PURPLE);
            AttributeInstance speed = warden.getAttribute(Attribute.MOVEMENT_SPEED);
            if (speed != null) speed.setBaseValue(phase == 2 ? 0.34 : 0.37);
            if (phase == 2) {
                w.spawnParticle(Particle.FLAME, loc.clone().add(0, 3, 0), 300, 3, 3, 3, 0.25);
                w.spawnParticle(Particle.LAVA, loc.clone().add(0, 3, 0), 60, 3, 2, 3, 0);
                w.playSound(loc, Sound.ITEM_FIRECHARGE_USE, 6f, 0.5f);
                w.playSound(loc, Sound.ENTITY_BLAZE_SHOOT, 6f, 0.5f);
            } else {
                w.spawnParticle(Particle.LARGE_SMOKE, loc.clone().add(0, 3, 0), 250, 3, 3, 3, 0.15);
                w.spawnParticle(Particle.SOUL, loc.clone().add(0, 3, 0), 80, 3, 3, 3, 0.05);
                w.playSound(loc, Sound.ENTITY_WITHER_SPAWN, 6f, 0.7f);
            }
            w.spawnParticle(Particle.EXPLOSION_EMITTER, loc.clone().add(0, 2, 0), 1);
            w.playSound(loc, Sound.ENTITY_WARDEN_ROAR, 8f, phase == 2 ? 0.6f : 0.45f);
            for (LivingEntity e : victims(loc, 10)) push(e, loc, 1.6, 0.6);
            infect(loc, 16, phase);
        }
        if (at > 30 && at < 48) {
            w.spawnParticle(Particle.REVERSE_PORTAL, loc.clone().add(0, 3, 0), 40, 4, 3, 4, 0.1);
        }
        if (at == 48) {
            Realm next = Realm.forPhase(phase);
            if (realm != null && realm != next && realms.ready()) {
                List<Player> who = new ArrayList<>();
                for (Player p : warden.getWorld().getPlayers()) if (p.getGameMode() != GameMode.SPECTATOR) who.add(p);
                enterRealm(next, who);
            }
        }
        if (at >= 85) finish();
    }

    // ---------------------------------------------------------------- death
    private void startDying(Player killer) {
        start(Action.DYING, 0);
        clearMinions();
        Location loc = warden.getLocation();
        World w = loc.getWorld();
        w.playSound(loc, Sound.ENTITY_WARDEN_DEATH, 8f, 0.5f);
        w.playSound(loc, Sound.ENTITY_WITHER_DEATH, 5f, 0.6f);
        UUID top = null;
        double best = -1;
        for (Map.Entry<UUID, Double> e : damageBy.entrySet()) {
            if (e.getValue() > best) { best = e.getValue(); top = e.getKey(); }
        }
        Player hero = top != null ? plugin.getServer().getPlayer(top) : killer;
        String heroName = hero != null ? hero.getName() : "the server";
        manager.broadcast(Component.text("☠ " + name + " has been slain! ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text("Most damage: " + heroName, NamedTextColor.YELLOW)));
    }

    private void tickDying(Location loc) {
        World w = loc.getWorld();
        if (at % 4 == 0) {
            w.spawnParticle(Particle.SCULK_SOUL, loc.clone().add(0, 3, 0), 20, 2, 2, 2, 0.05);
            w.spawnParticle(phaseParticle(), loc.clone().add(0, 2, 0), 20, 2, 2, 2, 0.05);
        }
        if (at == 40) w.playSound(loc, Sound.ENTITY_ENDER_DRAGON_DEATH, 6f, 0.8f);
        if (at == 95) {
            w.dropItemNaturally(loc, new ItemStack(Material.NETHER_STAR, 2));
            w.dropItemNaturally(loc, new ItemStack(Material.ECHO_SHARD, 16));
            w.dropItemNaturally(loc, new ItemStack(Material.NETHERITE_INGOT, 2));
            w.dropItemNaturally(loc, new ItemStack(Material.SCULK_CATALYST, 4));
            w.dropItemNaturally(loc, new ItemStack(Material.WITHER_SKELETON_SKULL, 1));
            for (int i = 0; i < 12; i++) {
                w.spawn(loc.clone().add(rnd.nextDouble(-2, 2), 1, rnd.nextDouble(-2, 2)), ExperienceOrb.class, o -> o.setExperience(250));
            }
            w.spawnParticle(Particle.EXPLOSION_EMITTER, loc.clone().add(0, 1, 0), 2);
        }
        if (at >= 100) {
            for (Effect e : effects) e.remove();
            effects.clear();
            model.remove();
            if (warden.isValid()) warden.remove();
            for (Player p : plugin.getServer().getOnlinePlayers()) p.hideBossBar(bar);
            barViewers.clear();
            action = Action.AFTERMATH;
            at = 0;
        }
    }

    /** Players get a short while to grab the loot, then the realm lets them go. */
    private boolean tickAftermath() {
        if (realm == null || !realms.ready()) {
            finishFight();
            return false;
        }
        int left = (returnDelayTicks - at) / 20;
        if (at % 20 == 0) {
            for (Player p : realms.world(realm).getPlayers()) {
                p.sendActionBar(Component.text("The realm collapses in " + Math.max(0, left) + "s – grab the loot!", NamedTextColor.GOLD));
            }
        }
        if (at >= returnDelayTicks) {
            finishFight();
            return false;
        }
        return true;
    }

    private void finishFight() {
        releaseTicket();
        realms.returnItems(riftPoint);
        realms.sendEveryoneHome();
        realms.repairAll();
        realms.setFightActive(false);
    }

    // =====================================================================
    // Damage taken / dealt
    // =====================================================================

    boolean invulnerable() {
        return action == Action.SPAWNING || action == Action.PHASE_SHIFT || action == Action.DYING || action == Action.AFTERMATH;
    }

    void damage(double amount, Player attacker) {
        if (invulnerable() || amount <= 0) return;
        hp -= amount;
        if (attacker != null) damageBy.merge(attacker.getUniqueId(), amount, Double::sum);
        warden.getWorld().playSound(warden.getLocation(), Sound.ENTITY_WARDEN_HURT, 3f, phase == 1 ? 0.8f : 0.6f);
        model.flash(true);
        flashTicks = 3;
        warden.setHealth(Math.max(1, Math.min(1000, 1000 * hp / maxHp)));
        if (attacker != null && action == Action.IDLE && attacker.getGameMode() != GameMode.CREATIVE) {
            target = attacker;
            warden.setAnger(attacker, 150);
        }
        if (hp <= 0) startDying(attacker);
        else if (phase == 1 && hp <= maxHp * 2 / 3) startPhaseShift(2);
        else if (phase == 2 && hp <= maxHp / 3) startPhaseShift(3);
    }

    double damageFactor() {
        return damageMultiplier * (phase == 1 ? 1 : phase == 2 ? 1.15 : 1.3);
    }

    void onMelee() {
        swingTicks = 10;
        swingRight = !swingRight;
    }

    void onVanillaSonicBoom() {
        jawTicks = 12;
    }

    private void hurt(LivingEntity e, double base) {
        if (e.equals(warden) || e.isDead() || !e.isValid()) return;
        applyingDamage = true;
        try {
            e.damage(base * damageFactor(), DamageSource.builder(DamageType.SONIC_BOOM)
                    .withCausingEntity(warden).withDirectEntity(warden).build());
        } finally {
            applyingDamage = false;
        }
    }

    private void push(LivingEntity e, Location from, double strength, double up) {
        if (e.equals(warden)) return;
        Vector v = e.getLocation().toVector().subtract(from.toVector()).setY(0);
        if (v.lengthSquared() < 0.01) v = randomUnit().setY(0);
        if (v.lengthSquared() < 0.01) v = new Vector(1, 0, 0);
        v.normalize().multiply(strength).setY(up);
        e.setVelocity(e.getVelocity().add(v));
    }

    /** Living things near loc that the boss may hit (never itself, its minions, or creative/spectator players). */
    private List<LivingEntity> victims(Location loc, double radius) {
        List<LivingEntity> out = new ArrayList<>();
        for (LivingEntity e : loc.getWorld().getNearbyLivingEntities(loc, radius)) {
            if (e.equals(warden)) continue;
            if (e.getPersistentDataContainer().has(manager.minionKey, PersistentDataType.BYTE)) continue;
            if (e instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) continue;
            out.add(e);
        }
        return out;
    }

    /** Permanent infection only ever touches the real world, never the realms. */
    private void infect(Location at, double radius, int ph) {
        if (realm == null) infection.spread(at, radius, ph);
    }

    // =====================================================================
    // Animation
    // =====================================================================

    private void animate(Location loc) {
        BossModel.Pose p = switch (action) {
            case SPAWNING -> spawnPose(at);
            case ROAR -> roar(BossModel.Pose.rest(), env(at, 0, 8, 34, 46));
            case BEAM -> beamPose();
            case SPIKES -> spikesPose();
            case SMASH -> smashPose();
            case ERUPTION -> roar(BossModel.Pose.rest(), env(at, 0, 8, 40, 50));
            case SKULLS -> skullsPose();
            case PHASE_SHIFT -> phaseShiftPose();
            case DYING -> dyingPose();
            default -> walkPose(loc);
        };
        if (swingTicks > 0) {
            swingTicks--;
            float k = (float) Math.sin((10 - swingTicks) / 10.0 * Math.PI);
            String side = swingRight ? "_r" : "_l";
            p.add("arm_u" + side, -100 * k, 0, 0).add("arm_f" + side, -30 * k, 0, 0).add("hand" + side, -30 * k, 0, 0);
            p.add("chest", 12 * k, swingRight ? -12 * k : 12 * k, 0);
        }
        if (jawTicks > 0) {
            jawTicks--;
            p.add("jaw", 40, 0, 0).add("neck", -15, 0, 0);
        }
        if (action != Action.DYING && action != Action.SPAWNING) idleLife(p);
        goal.copyFrom(p);
        model.pose.easeTo(goal, action == Action.SPAWNING ? 0.55f : 0.35f);
    }

    /** Breathing, a restless tail, twitching claws and a head that never stops searching. */
    private void idleLife(BossModel.Pose p) {
        float t = tick;
        float breathe = (float) Math.sin(t * 0.07);
        p.add("chest", breathe * 2.5f, 0, 0).add("abdomen", breathe, 0, 0).add("neck", -breathe * 2, 0, 0);
        p.add("jaw", (float) Math.max(0, Math.sin(t * 0.045)) * 6, 0, 0);
        p.add("head", 0, (float) Math.sin(t * 0.021) * 9, (float) Math.sin(t * 0.033) * 4);
        p.add("tail1", 0, (float) Math.sin(t * 0.05) * 7, 0);
        p.add("tail2", 0, (float) Math.sin(t * 0.05 - 0.8) * 10, 0);
        p.add("tail3", 0, (float) Math.sin(t * 0.05 - 1.6) * 13, 0);
        p.add("hand_r", (float) Math.sin(t * 0.09) * 5, 0, 0).add("hand_l", (float) Math.sin(t * 0.09 + 2) * 5, 0, 0);
        p.coreScale *= 1 + 0.12f * (float) Math.sin(t * 0.2);
    }

    private BossModel.Pose walkPose(Location loc) {
        BossModel.Pose p = BossModel.Pose.rest();
        double dist = 0;
        if (last != null && last.getWorld() == loc.getWorld()) {
            double dx = loc.getX() - last.getX(), dz = loc.getZ() - last.getZ();
            dist = Math.sqrt(dx * dx + dz * dz);
        }
        last = loc.clone();
        walkPhase += dist * 1.1;
        float amp = (float) Math.min(1.2, dist / 0.15);
        float s = (float) Math.sin(walkPhase), c = (float) Math.cos(walkPhase);
        p.add("thigh_r", s * 24 * amp, 0, 0).add("thigh_l", -s * 24 * amp, 0, 0);
        p.add("shin_r", Math.max(0, s) * 28 * amp, 0, 0).add("shin_l", Math.max(0, -s) * 28 * amp, 0, 0);
        p.add("foot_r", -s * 12 * amp, 0, 0).add("foot_l", s * 12 * amp, 0, 0);
        p.add("arm_u_r", -s * 18 * amp, 0, 0).add("arm_u_l", s * 18 * amp, 0, 0);
        p.add("arm_f_r", -Math.abs(s) * 10 * amp, 0, 0).add("arm_f_l", -Math.abs(s) * 10 * amp, 0, 0);
        p.add("pelvis", 0, s * 6 * amp, s * 3 * amp);
        p.add("chest", 0, -s * 8 * amp, -s * 2 * amp);
        p.add("tail1", 0, -s * 10 * amp, 0).add("tail2", 0, (float) -Math.sin(walkPhase - 0.7) * 12 * amp, 0);
        p.add("tail3", 0, (float) -Math.sin(walkPhase - 1.4) * 14 * amp, 0);
        p.add("neck", -c * 4 * amp, 0, 0);
        p.root.y = Math.abs(c) * 1.8f * amp;
        return p;
    }

    /**
     * Claws burst out of the crater, it drags its body up over the rim, stands, roars – and then
     * spreads its arms as the rift opens.
     */
    private BossModel.Pose spawnPose(int t) {
        BossModel.Pose p = BossModel.Pose.rest();
        float reach = seg(t, BURST_TICK - 2, 96), haul = seg(t, 96, 124), stand = seg(t, 124, 140);
        float roarK = env(t, 136, 142, 156, 164), rift = seg(t, 160, 175);

        p.root.set(0, -125 + 70 * reach + 40 * haul + 15 * stand, 0);
        p.rootPitch = lerp(lerp(-28, 15, haul), 0, stand);

        // arms: thrust up out of the ground, then pull down onto the rim, then hang
        float clawR = (float) Math.sin(t * 0.4) * 22 * (1 - stand);
        float clawL = (float) Math.sin(t * 0.4 + 1.7) * 22 * (1 - stand);
        float upperX = lerp(lerp(-150, -95, haul), -8, stand);
        float foreX = lerp(lerp(-15, -60, haul), -38, stand);
        p.set("arm_u_r", upperX + clawR, 0, lerp(-22, -12, stand));
        p.set("arm_u_l", upperX + clawL, 0, lerp(22, 12, stand));
        p.set("arm_f_r", foreX, 0, 4).set("arm_f_l", foreX, 0, -4);
        p.set("hand_r", lerp(-50, -18, stand) + clawR * 0.6f, 0, 0).set("hand_l", lerp(-50, -18, stand) + clawL * 0.6f, 0, 0);

        // head thrashes as it claws its way up
        float thrash = (1 - stand);
        p.set("neck", lerp(-60 + 15 * haul, -38, stand), (float) Math.sin(t * 0.2) * 18 * thrash, 0);
        p.set("head", lerp(-25, -6, stand), (float) Math.sin(t * 0.27 + 1) * 12 * thrash, (float) Math.sin(t * 0.31) * 10 * thrash);
        p.set("jaw", lerp(35, 14, stand), 0, 0);

        // legs folded under it until it stands
        p.set("thigh_r", lerp(-85, -40, stand), 0, -4).set("thigh_l", lerp(-85, -40, stand), 0, 4);
        p.set("shin_r", lerp(115, 62, stand), 0, 0).set("shin_l", lerp(115, 62, stand), 0, 0);
        p.set("tail1", lerp(10, -22, stand), (float) Math.sin(t * 0.15) * 20 * thrash, 0);
        p.coreScale = 1 + 0.35f * (float) Math.sin(t * 0.3);

        if (roarK > 0) roar(p, roarK);
        if (rift > 0) {
            p.blend("arm_u_r", -95, 0, -70, rift).blend("arm_u_l", -95, 0, 70, rift);
            p.blend("arm_f_r", -20, 0, 0, rift).blend("arm_f_l", -20, 0, 0, rift);
            p.blend("hand_r", -10, 0, 0, rift).blend("hand_l", -10, 0, 0, rift);
            p.blend("chest", 0, 0, 0, rift).blend("neck", -50, 0, 0, rift).blend("head", -20, 0, 0, rift);
            p.blend("jaw", 45, 0, 0, rift);
            p.coreScale = lerp(p.coreScale, 2.2f, rift);
        }
        return p;
    }

    /** Rears up, arms flung wide, tail lashing, jaw unhinged. */
    private BossModel.Pose roar(BossModel.Pose p, float k) {
        if (k <= 0) return p;
        p.blend("pelvis", 2, 0, 0, k).blend("abdomen", 2, 0, 0, k).blend("chest", -6, 0, 0, k);
        p.blend("neck", -42, 0, 0, k).blend("head", -32, 0, 0, k).blend("jaw", 58, 0, 0, k);
        p.blend("arm_u_r", -60, 0, -60, k).blend("arm_u_l", -60, 0, 60, k);
        p.blend("arm_f_r", -55, 0, 10, k).blend("arm_f_l", -55, 0, -10, k);
        p.blend("hand_r", -40, 0, 0, k).blend("hand_l", -40, 0, 0, k);
        p.blend("tail1", -45, 0, 0, k).blend("tail2", -10, 0, 0, k).blend("tail3", -10, 0, 0, k);
        p.coreScale = lerp(p.coreScale, 1.8f, k);
        return p;
    }

    private BossModel.Pose beamPose() {
        BossModel.Pose p = BossModel.Pose.rest();
        float charge = seg(at, 0, 28), fire = env(at, 28, 31, 42, 52);
        p.blend("chest", 8, 0, 0, charge).blend("neck", -62, 0, 0, charge).blend("head", -22, 0, 0, charge);
        p.blend("jaw", 22, 0, 0, charge);
        p.blend("arm_u_r", -30, 0, -35, charge).blend("arm_u_l", -30, 0, 35, charge);
        p.blend("hand_r", -45, 0, 0, charge).blend("hand_l", -45, 0, 0, charge);
        p.blend("chest", 34, 0, 0, fire).blend("neck", -30, 0, 0, fire).blend("head", 8, 0, 0, fire).blend("jaw", 55, 0, 0, fire);
        p.blend("tail1", -40, 0, 0, fire);
        p.coreScale = 1 + 0.9f * charge * (1 - fire) + 0.4f * fire;
        return p;
    }

    private BossModel.Pose spikesPose() {
        BossModel.Pose p = BossModel.Pose.rest();
        float up = seg(at, 0, 14), slam = env(at, 14, 17, 28, 42);
        p.blend("arm_u_r", -165, 0, -15, up).blend("arm_f_r", -25, 0, 0, up).blend("hand_r", -10, 0, 0, up);
        p.blend("chest", 4, -15, 0, up).blend("neck", -50, 0, 0, up).blend("jaw", 30, 0, 0, up);
        p.blend("arm_u_r", -35, 0, -8, slam).blend("arm_f_r", -70, 0, 0, slam).blend("hand_r", -45, 0, 0, slam);
        p.blend("chest", 42, 10, 0, slam).blend("neck", -22, 0, 0, slam);
        p.root.y = -4 * slam;
        return p;
    }

    private BossModel.Pose smashPose() {
        BossModel.Pose p = BossModel.Pose.rest();
        float up = seg(at, 0, 25), slam = env(at, 25, 29, 40, 52);
        p.blend("arm_u_r", -170, 0, -12, up).blend("arm_u_l", -170, 0, 12, up);
        p.blend("arm_f_r", -30, 0, 0, up).blend("arm_f_l", -30, 0, 0, up);
        p.blend("chest", -4, 0, 0, up).blend("abdomen", 4, 0, 0, up).blend("neck", -55, 0, 0, up).blend("jaw", 35, 0, 0, up);
        p.blend("tail1", -40, 0, 0, up);
        p.blend("arm_u_r", -40, 0, -10, slam).blend("arm_u_l", -40, 0, 10, slam);
        p.blend("arm_f_r", -55, 0, 0, slam).blend("arm_f_l", -55, 0, 0, slam);
        p.blend("hand_r", -50, 0, 0, slam).blend("hand_l", -50, 0, 0, slam);
        p.blend("chest", 48, 0, 0, slam).blend("abdomen", 24, 0, 0, slam).blend("neck", -12, 0, 0, slam).blend("head", 10, 0, 0, slam);
        p.blend("thigh_r", -60, 0, -6, slam).blend("thigh_l", -60, 0, 6, slam).blend("shin_r", 85, 0, 0, slam).blend("shin_l", 85, 0, 0, slam);
        p.root.y = -9 * slam;
        return p;
    }

    private BossModel.Pose skullsPose() {
        BossModel.Pose p = BossModel.Pose.rest();
        float k = env(at, 0, 8, 38, 50);
        float kick = (at % 8 < 3 && at >= 10 && at <= 36) ? 1 : 0;
        p.blend("chest", 6, 0, 0, k).blend("neck", -50, 0, 0, k).blend("jaw", 25, 0, 0, k);
        p.blend("arm_u_r", -25, 0, -40, k).blend("arm_u_l", -25, 0, 40, k);
        p.add("skull_r", -15 * k + 18 * kick, -12 * k, 0);
        p.add("skull_l", -15 * k + 18 * kick, 12 * k, 0);
        return p;
    }

    private BossModel.Pose phaseShiftPose() {
        BossModel.Pose p = BossModel.Pose.rest();
        float hunch = env(at, 0, 12, 24, 30), roarK = env(at, 28, 32, 70, 85);
        p.blend("chest", 60, 0, 0, hunch).blend("abdomen", 32, 0, 0, hunch).blend("neck", 15, 0, 0, hunch).blend("head", 10, 0, 0, hunch);
        p.blend("arm_u_r", -55, 0, 10, hunch).blend("arm_u_l", -55, 0, -10, hunch);
        p.blend("arm_f_r", -95, 0, 0, hunch).blend("arm_f_l", -95, 0, 0, hunch);
        p.blend("hand_r", -60, 0, 0, hunch).blend("hand_l", -60, 0, 0, hunch);
        p.blend("thigh_r", -70, 0, -8, hunch).blend("thigh_l", -70, 0, 8, hunch).blend("shin_r", 100, 0, 0, hunch).blend("shin_l", 100, 0, 0, hunch);
        p.blend("tail1", 20, 0, 0, hunch).blend("tail2", 30, 0, 0, hunch).blend("tail3", 30, 0, 0, hunch);
        p.root.y = -10 * hunch;
        p.coreScale = lerp(1, 0.5f, hunch);
        if (roarK > 0) {
            roar(p, roarK);
            p.coreScale = lerp(p.coreScale, 2.2f, roarK);
        }
        return p;
    }

    private BossModel.Pose dyingPose() {
        BossModel.Pose p = BossModel.Pose.rest();
        float agony = env(at, 0, 6, 18, 24), fall = seg(at, 20, 60), sink = seg(at, 60, 100);
        roar(p, agony);
        p.rootPitch = 78 * fall;
        p.rootRoll = 12 * fall;
        p.root.y = -22 * fall - 110 * sink;
        p.blend("arm_u_r", -100, 0, -25, fall).blend("arm_u_l", -100, 0, 25, fall);
        p.blend("thigh_r", -70, 0, 0, fall).blend("thigh_l", -70, 0, 0, fall);
        p.blend("neck", 10, 0, 0, fall).blend("head", 20, 25, 0, fall).blend("jaw", 30, 0, 0, fall);
        p.blend("tail1", 10, 0, 0, fall);
        p.coreScale = lerp(1.6f, 0, seg(at, 30, 90));
        return p;
    }

    // =====================================================================
    // Announcements, boss bar, targeting
    // =====================================================================

    private void announceSpawn(Location loc) {
        World w = loc.getWorld();
        Title title = Title.title(
                Component.text("☠ " + name.toUpperCase() + " ☠", NamedTextColor.DARK_AQUA, TextDecoration.BOLD),
                Component.text("Something is tearing its way out of the ground...", NamedTextColor.AQUA),
                Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(4500), Duration.ofMillis(1000)));
        for (Player p : w.getPlayers()) {
            double d2 = p.getLocation().distanceSquared(loc);
            if (d2 > ANNOUNCE_RADIUS * ANNOUNCE_RADIUS) continue;
            model.showTo(p);
            p.showTitle(title);
            Location ear = p.getLocation();
            p.playSound(ear, Sound.ENTITY_WITHER_SPAWN, 1f, 0.55f);
            p.playSound(ear, Sound.ENTITY_WARDEN_EMERGE, 1f, 0.6f);
            p.playSound(ear, Sound.BLOCK_SCULK_SHRIEKER_SHRIEK, 1f, 0.5f);
            p.playSound(ear, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.8f, 0.45f);
            p.playSound(ear, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.7f, 0.5f);
        }
        manager.broadcast(Component.text("☠ " + name + " is rising at ", NamedTextColor.DARK_AQUA)
                .append(coords(loc)).append(Component.text("! Anyone within " + (int) pullRadius
                        + " blocks will be dragged into its realm.", NamedTextColor.DARK_AQUA)));
    }

    private void announceWhere() {
        String phaseName = phase == 1 ? "I" : phase == 2 ? "II" : "III";
        int pct = (int) Math.ceil(Math.max(0, hp) / maxHp * 100);
        if (realm == null) {
            manager.broadcast(Component.text("☠ " + name + " ", phaseColor(phase)).append(coords(warden.getLocation()))
                    .append(Component.text(" – Phase " + phaseName + " – " + pct + "% HP", NamedTextColor.GRAY)));
            return;
        }
        manager.broadcast(Component.text("☠ " + name + " rages in " + realm.title + " (Phase " + phaseName + ", " + pct
                        + "% HP). Enter the rift at ", phaseColor(phase))
                .append(coords(riftPoint)).append(Component.text(" to join the fight.", phaseColor(phase))));
    }

    private static Component coords(Location l) {
        return Component.text("X " + l.getBlockX() + ", Y " + l.getBlockY() + ", Z " + l.getBlockZ()
                + " (" + l.getWorld().getName() + ")", NamedTextColor.YELLOW);
    }

    private Component barName() {
        String suffix = phase == 1 ? "Warden of the Hollow" : phase == 2 ? "Molten Fury" : "The Wither Tyrant";
        return Component.text("☠ " + name + " – " + suffix + " ☠", phaseColor(phase), TextDecoration.BOLD);
    }

    private static NamedTextColor phaseColor(int phase) {
        return phase == 1 ? NamedTextColor.DARK_AQUA : phase == 2 ? NamedTextColor.RED : NamedTextColor.DARK_PURPLE;
    }

    private void refreshBarViewers(Location loc) {
        if (action == Action.SPAWNING) return;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            boolean near = p.getWorld() == loc.getWorld() && p.getLocation().distanceSquared(loc) <= BAR_RADIUS * BAR_RADIUS;
            if (near && barViewers.add(p.getUniqueId())) p.showBossBar(bar);
            else if (!near && barViewers.remove(p.getUniqueId())) p.hideBossBar(bar);
        }
    }

    private Player findTarget(Location loc) {
        return nearestPlayer(loc, AGGRO_RADIUS);
    }

    private Player nearestPlayer(Location loc, double radius) {
        Player best = null;
        double bestD = radius * radius;
        for (Player p : loc.getWorld().getPlayers()) {
            if (p.isDead() || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
            double d = p.getLocation().distanceSquared(loc);
            if (d < bestD) { bestD = d; best = p; }
        }
        return best;
    }

    private void faceTarget(Location loc) {
        if (target == null || target.getWorld() != loc.getWorld()) return;
        double dx = target.getX() - loc.getX(), dz = target.getZ() - loc.getZ();
        float want = (float) Math.toDegrees(Math.atan2(-dx, dz));
        yaw = approachYaw(yaw, want, 0.25f);
        warden.setRotation(yaw, 0);
    }

    private void holdChunk(Location loc) {
        int cx = loc.getBlockX() >> 4, cz = loc.getBlockZ() >> 4;
        if (ticketHeld && ticketWorld == loc.getWorld() && cx == ticketX && cz == ticketZ) return;
        releaseTicket();
        loc.getWorld().addPluginChunkTicket(cx, cz, plugin);
        ticketWorld = loc.getWorld();
        ticketX = cx;
        ticketZ = cz;
        ticketHeld = true;
    }

    private void releaseTicket() {
        if (ticketHeld && ticketWorld != null) ticketWorld.removePluginChunkTicket(ticketX, ticketZ, plugin);
        ticketHeld = false;
    }

    /** Removes everything this fight created (overworld infection stays – it's permanent). */
    void remove() {
        for (Effect e : effects) e.remove();
        effects.clear();
        infection.clear();
        clearMinions();
        model.remove();
        if (warden.isValid()) warden.remove();
        for (Player p : plugin.getServer().getOnlinePlayers()) p.hideBossBar(bar);
        barViewers.clear();
        finishFight();
    }

    // =====================================================================
    // Visual effects
    // =====================================================================

    /**
     * The emergence: the real ground blocks become block displays that tremble, heave up into a dome
     * and burst apart. Inner pieces fly as tumbling debris (some land as real blocks), the outer ring
     * slumps back down and turns back into real blocks, leaving a crater.
     */
    private final class CraterEffect implements Effect {
        private static final double RADIUS = 6.5, INNER = 4.4;

        private final class Piece {
            final Block block;
            final BlockData data;
            final BlockDisplay display;
            final double dist, dirX, dirZ;
            final Vector3f tangent;
            Location pos;
            Vector vel;
            Vector3f spinAxis;
            float spin, angle;
            boolean flying, done;

            Piece(Block block, BlockData data, BlockDisplay display, double dx, double dz) {
                this.block = block;
                this.data = data;
                this.display = display;
                this.dist = Math.sqrt(dx * dx + dz * dz);
                double len = Math.max(dist, 0.001);
                this.dirX = dx / len;
                this.dirZ = dz / len;
                this.tangent = new Vector3f((float) -dirZ, 0, (float) dirX);
            }
        }

        private final Location center;
        private final List<Piece> pieces = new ArrayList<>();
        private int t;

        CraterEffect(Location center) {
            this.center = center.clone();
            World w = center.getWorld();
            int cx = center.getBlockX(), cz = center.getBlockZ(), cy = center.getBlockY() - 1;
            int r = (int) Math.ceil(RADIUS);
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d > RADIUS) continue;
                    Block top = solidGround(w, cx + dx, cy + 1, cz + dz);
                    if (top == null) continue;
                    Block plant = top.getRelative(0, 1, 0);
                    if (!plant.getType().isAir() && !plant.getType().isSolid()) plant.setType(Material.AIR, false);
                    int layers = d < INNER ? 2 : 1;
                    for (int layer = 0; layer < layers; layer++) {
                        Block b = top.getRelative(0, -layer, 0);
                        if (!movable(b)) break;
                        BlockData data = b.getBlockData();
                        Location at = b.getLocation();
                        BlockDisplay disp = w.spawn(at, BlockDisplay.class, bd -> {
                            bd.setBlock(data);
                            bd.setPersistent(false);
                            bd.setInterpolationDuration(2);
                            bd.setTeleportDuration(1);
                            bd.setViewRange(3f);
                        });
                        b.setType(Material.AIR, false);
                        pieces.add(new Piece(b, data, disp, b.getX() + 0.5 - center.getX(), b.getZ() + 0.5 - center.getZ()));
                    }
                }
            }
        }

        private boolean movable(Block b) {
            Material m = b.getType();
            if (m.isAir() || !m.isSolid() || m.getHardness() < 0) return false;
            return !(b.getState(false) instanceof TileState);
        }

        /** In place: lifted by h, tilted outward by tilt degrees about the block's centre, plus jitter. */
        private Matrix4f placed(Piece p, float h, float tilt, float jx, float jy, float jz) {
            return new Matrix4f()
                    .translate(0.5f + jx, 0.5f + h + jy, 0.5f + jz)
                    .rotate(new Quaternionf().rotationAxis((float) Math.toRadians(tilt), p.tangent))
                    .translate(-0.5f, -0.5f, -0.5f);
        }

        @Override
        public boolean tick() {
            t++;
            World w = center.getWorld();
            if (t < 45) {                                           // tremor
                if (t % 2 == 0) {
                    float amp = 0.015f + 0.07f * t / 45f;
                    for (Piece p : pieces) {
                        float a = amp * (float) (1.15 - p.dist / RADIUS);
                        p.display.setTransformationMatrix(placed(p, 0, 0,
                                (float) rnd.nextDouble(-a, a), (float) rnd.nextDouble(0, a), (float) rnd.nextDouble(-a, a)));
                        p.display.setInterpolationDelay(0);
                    }
                }
                if (t % 3 == 0 && !pieces.isEmpty()) {
                    Piece p = pieces.get(rnd.nextInt(pieces.size()));
                    w.spawnParticle(Particle.BLOCK, p.block.getLocation().add(0.5, 1, 0.5), 8, 0.4, 0.1, 0.4, 0, p.data);
                }
            } else if (t < BURST_TICK) {                            // the ground heaves into a dome
                float k = seg(t, 45, BURST_TICK);
                for (Piece p : pieces) {
                    double fall = 1 - Math.pow(Math.min(1, p.dist / RADIUS), 2);
                    float h = (float) (2.2 * k * fall);
                    float tilt = (float) (38 * k * Math.min(1, p.dist / RADIUS) * (p.dist < INNER ? 1 : 0.7));
                    float j = 0.05f * k;
                    p.display.setInterpolationDuration(1);
                    p.display.setTransformationMatrix(placed(p, h, tilt,
                            (float) rnd.nextDouble(-j, j), 0, (float) rnd.nextDouble(-j, j)));
                    p.display.setInterpolationDelay(0);
                }
                if (t % 2 == 0) {
                    w.spawnParticle(Particle.SCULK_SOUL, center.clone().add(0, 0.6, 0), 6, 2.5, 0.3, 2.5, 0.03);
                    w.spawnParticle(Particle.SCULK_CHARGE_POP, center.clone().add(0, 0.8, 0), 10, 3.5, 0.4, 3.5, 0.02);
                    w.spawnParticle(Particle.LARGE_SMOKE, center.clone().add(0, 0.5, 0), 4, 3, 0.2, 3, 0.01);
                }
            } else if (t == BURST_TICK) {                           // BURST
                for (Piece p : pieces) {
                    if (p.dist < INNER) {
                        p.flying = true;
                        p.pos = p.block.getLocation().add(0.5, 0.5 + 2.2 * (1 - Math.pow(p.dist / RADIUS, 2)), 0.5);
                        double out = (0.22 + rnd.nextDouble() * 0.38) * (1.3 - p.dist / RADIUS);
                        double up = (0.55 + rnd.nextDouble() * 0.55) * (1.1 - p.dist / (RADIUS * 1.5));
                        p.vel = new Vector(p.dirX * out + rnd.nextDouble(-0.08, 0.08), up, p.dirZ * out + rnd.nextDouble(-0.08, 0.08));
                        p.spinAxis = new Vector3f((float) rnd.nextDouble(-1, 1), (float) rnd.nextDouble(-1, 1), (float) rnd.nextDouble(-1, 1));
                        if (p.spinAxis.lengthSquared() < 1.0E-4f) p.spinAxis.set(1, 0, 0);
                        p.spinAxis.normalize();
                        p.spin = (float) (0.2 + rnd.nextDouble() * 0.35) * (rnd.nextBoolean() ? 1 : -1);
                        Location at = p.pos.clone();
                        at.setYaw(0);
                        at.setPitch(0);
                        p.display.setTeleportDuration(0);
                        p.display.teleport(at);
                        p.display.setInterpolationDuration(1);
                        p.display.setTransformationMatrix(spinning(p));
                        p.display.setInterpolationDelay(0);
                        p.display.setTeleportDuration(1);
                    }
                }
            } else {
                float settle = seg(t, BURST_TICK, BURST_TICK + 28);
                for (Piece p : pieces) {
                    if (p.done) continue;
                    if (p.flying) {
                        flyTick(p, w);
                    } else if (t <= BURST_TICK + 30) {          // outer ring slumps back down
                        float tilt = (float) (38 * 0.7 * Math.min(1, p.dist / RADIUS) * (1 - settle)) + 6 * (1 - settle);
                        float h = (float) (2.2 * (1 - Math.pow(p.dist / RADIUS, 2)) * (1 - settle));
                        p.display.setTransformationMatrix(placed(p, h, tilt, 0, 0, 0));
                        p.display.setInterpolationDelay(0);
                    } else {
                        restore(p);
                    }
                }
            }
            if (t > BURST_TICK + 32) {
                for (Piece p : pieces) if (!p.done) return true;
                return false;
            }
            return true;
        }

        private Matrix4f spinning(Piece p) {
            return new Matrix4f()
                    .rotate(new Quaternionf().rotationAxis(p.angle, p.spinAxis))
                    .scale(0.95f)
                    .translate(-0.5f, -0.5f, -0.5f);
        }

        private void flyTick(Piece p, World w) {
            p.pos.add(p.vel);
            p.vel.setY(p.vel.getY() - 0.06).multiply(0.985);
            p.angle += p.spin;
            Location at = p.pos.clone();
            at.setYaw(0);
            at.setPitch(0);
            p.display.teleport(at);
            p.display.setTransformationMatrix(spinning(p));
            p.display.setInterpolationDelay(0);
            Block in = p.pos.clone().add(0, -0.45, 0).getBlock();
            boolean landed = p.vel.getY() < 0 && in.getType().isSolid();
            if (landed || t > BURST_TICK + 90) {
                if (landed) {
                    Block spot = in.getRelative(0, 1, 0);
                    if (spot.getType().isAir() && rnd.nextDouble() < 0.35) spot.setBlockData(p.data, false);
                    w.spawnParticle(Particle.BLOCK, p.pos, 14, 0.3, 0.2, 0.3, 0.1, p.data);
                    if (rnd.nextDouble() < 0.3) w.playSound(p.pos, Sound.BLOCK_STONE_BREAK, 1.2f, 0.6f);
                }
                p.display.remove();
                p.done = true;
            }
        }

        private void restore(Piece p) {
            if (p.done) return;
            if (p.block.getType().isAir()) p.block.setBlockData(p.data, false);
            p.display.remove();
            p.done = true;
        }

        @Override
        public void remove() {
            for (Piece p : pieces) {
                if (p.done) continue;
                if (!p.flying) restore(p);
                else {
                    p.display.remove();
                    p.done = true;
                }
            }
        }
    }

    /** Dust trickles from the ceiling, then a cluster of rock comes crashing down. */
    private final class CaveInEffect implements Effect {
        private final Location spot;
        private int t;

        CaveInEffect(Location around) {
            this.spot = around.clone();
        }

        @Override
        public boolean tick() {
            t++;
            World w = spot.getWorld();
            int ceil = Realm.caveCeiling(spot.getBlockX(), spot.getBlockZ());
            BlockData rock = Material.COBBLED_DEEPSLATE.createBlockData();
            if (t < 30) {
                if (t % 2 == 0) {
                    for (int i = 0; i < 6; i++) {
                        Location p = spot.clone().add(rnd.nextDouble(-3, 3), 0, rnd.nextDouble(-3, 3));
                        p.setY(ceil - 0.5);
                        w.spawnParticle(Particle.FALLING_DUST, p, 2, 0.2, 0, 0.2, 0, rock);
                    }
                    w.spawnParticle(Particle.BLOCK, spot.clone().add(0, 0.1, 0), 4, 2.5, 0, 2.5, 0, rock);
                }
                if (t % 10 == 1) w.playSound(spot, Sound.BLOCK_DEEPSLATE_BREAK, 2.5f, 0.5f);
                return true;
            }
            if (t == 30) {
                w.playSound(spot, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.5f);
                for (int i = 0; i < 9; i++) {
                    Location from = spot.clone().add(rnd.nextDouble(-3, 3), 0, rnd.nextDouble(-3, 3));
                    from.setY(Realm.caveCeiling(from.getBlockX(), from.getBlockZ()) - 1.5);
                    BlockData data = (rnd.nextBoolean() ? Material.COBBLED_DEEPSLATE : Material.DEEPSLATE).createBlockData();
                    int maxDamage = (int) Math.round(14 * damageFactor());
                    w.spawn(from, FallingBlock.class, fb -> {
                        fb.setBlockData(data);
                        fb.setCancelDrop(true);
                        fb.setDropItem(false);
                        fb.setHurtEntities(true);
                        fb.setDamagePerBlock(1.5f);
                        fb.setMaxDamage(maxDamage);
                        fb.getPersistentDataContainer().set(manager.bossKey, PersistentDataType.BYTE, (byte) 1);
                    });
                }
            }
            return t < 32;
        }

        @Override
        public void remove() { }
    }

    /** A sculk shrieker charges and screams: a ring of sound that hurts and throws players. */
    private final class ShriekEffect implements Effect {
        private final Location at;
        private int t;

        ShriekEffect(Location at) {
            this.at = at;
        }

        @Override
        public boolean tick() {
            t++;
            World w = at.getWorld();
            if (t < 24) {
                if (t % 2 == 0) w.spawnParticle(Particle.SCULK_CHARGE_POP, at, 8, 0.5, 0.3, 0.5, 0.02);
                if (t == 2) w.playSound(at, Sound.BLOCK_SCULK_SENSOR_CLICKING, 3f, 0.6f);
                return true;
            }
            if (t == 24) {
                w.playSound(at, Sound.BLOCK_SCULK_SHRIEKER_SHRIEK, 4f, 0.7f);
                w.spawnParticle(Particle.SONIC_BOOM, at.clone().add(0, 0.5, 0), 1);
                for (LivingEntity e : victims(at, 5.5)) {
                    hurt(e, 7);
                    push(e, at, 1.3, 0.5);
                }
            }
            if (t >= 24 && t < 34) {
                double r = (t - 23) * 0.6;
                for (int i = 0; i < 24; i++) {
                    double a = Math.PI * 2 * i / 24;
                    w.spawnParticle(Particle.SCULK_SOUL, at.clone().add(Math.cos(a) * r, -0.5, Math.sin(a) * r), 1, 0, 0, 0, 0);
                }
            }
            return t < 34;
        }

        @Override
        public void remove() { }
    }

    /** The island floor glows, then melts into lava for a few seconds. */
    private final class LavaFloorEffect implements Effect {
        private final List<Block> blocks = new ArrayList<>();
        private final Location center;
        private int t;

        LavaFloorEffect(Location around) {
            center = around.clone();
            World w = around.getWorld();
            int r = 3;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx * dx + dz * dz > r * r + 1) continue;
                    int x = around.getBlockX() + dx, z = around.getBlockZ() + dz;
                    for (int y = Realm.FLOOR; y >= Realm.FLOOR - 2; y--) {
                        Block b = w.getBlockAt(x, y, z);
                        if (b.getType().isSolid() && b.getRelative(0, 1, 0).getType().isAir()) {
                            blocks.add(b);
                            break;
                        }
                    }
                }
            }
            for (Block b : blocks) b.setType(Material.MAGMA_BLOCK, false);
            w.playSound(center, Sound.BLOCK_LAVA_AMBIENT, 3f, 0.6f);
            for (Player p : w.getPlayers()) {
                if (p.getLocation().distanceSquared(center) < 25) {
                    p.sendActionBar(Component.text("The ground is melting – MOVE!", NamedTextColor.RED, TextDecoration.BOLD));
                }
            }
        }

        @Override
        public boolean tick() {
            t++;
            World w = center.getWorld();
            if (t < 40 && t % 3 == 0) {
                w.spawnParticle(Particle.LAVA, center.clone().add(0, 1, 0), 4, 2, 0.1, 2, 0);
                w.spawnParticle(Particle.SMOKE, center.clone().add(0, 1, 0), 8, 2, 0.2, 2, 0.01);
            }
            if (t == 40) {
                for (Block b : blocks) b.setType(Material.LAVA, false);
                w.playSound(center, Sound.ITEM_BUCKET_EMPTY_LAVA, 3f, 0.5f);
                w.spawnParticle(Particle.FLAME, center.clone().add(0, 1, 0), 60, 2, 0.3, 2, 0.05);
            }
            if (t == 160) {
                restoreBlocks();
                return false;
            }
            return true;
        }

        private void restoreBlocks() {
            liftPlayers(center, 5);
            for (Block b : blocks) b.setType(realm == null ? Material.BASALT : realm.blockAt(b.getX(), b.getY(), b.getZ()), false);
            blocks.clear();
        }

        @Override
        public void remove() {
            restoreBlocks();
        }
    }

    /** Near the edge of the throne platform, a patch of floor cracks and falls into the void. */
    private final class CrumbleEffect implements Effect {
        private final Location center;
        private final List<Block> removed = new ArrayList<>();
        private int t;

        CrumbleEffect(Location around) {
            center = around.clone();
        }

        @Override
        public boolean tick() {
            t++;
            World w = center.getWorld();
            if (t < 30) {
                if (t % 3 == 0) {
                    w.spawnParticle(Particle.BLOCK, center.clone().add(0, 0.1, 0), 12, 2, 0, 2, 0, Material.BLACKSTONE.createBlockData());
                    w.spawnParticle(Particle.SOUL, center.clone().add(0, 0.2, 0), 3, 2, 0, 2, 0.02);
                }
                if (t % 10 == 1) w.playSound(center, Sound.BLOCK_BASALT_BREAK, 2.5f, 0.5f);
                if (t == 1) {
                    for (Player p : w.getPlayers()) {
                        if (p.getLocation().distanceSquared(center) < 25) {
                            p.sendActionBar(Component.text("The floor is crumbling!", NamedTextColor.DARK_PURPLE, TextDecoration.BOLD));
                        }
                    }
                }
                return true;
            }
            if (t == 30) {
                int r = 2;
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx * dx + dz * dz > r * r + 1) continue;
                        int x = center.getBlockX() + dx, z = center.getBlockZ() + dz;
                        for (int y = Realm.FLOOR + 2; y >= Realm.FLOOR - 5; y--) {
                            Block b = w.getBlockAt(x, y, z);
                            if (b.getType().isAir()) continue;
                            BlockData data = b.getBlockData();
                            removed.add(b);
                            b.setType(Material.AIR, false);
                            if (y >= Realm.FLOOR - 1 && data.getMaterial().isSolid()) {
                                w.spawn(b.getLocation().add(0.5, 0, 0.5), FallingBlock.class, fb -> {
                                    fb.setBlockData(data);
                                    fb.setCancelDrop(true);
                                    fb.setDropItem(false);
                                    fb.setHurtEntities(false);
                                    fb.getPersistentDataContainer().set(manager.bossKey, PersistentDataType.BYTE, (byte) 1);
                                });
                            }
                        }
                    }
                }
                w.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.6f);
            }
            if (t == 190) {
                restoreBlocks();
                return false;
            }
            return true;
        }

        private void restoreBlocks() {
            liftPlayers(center, 4);
            for (Block b : removed) {
                Material m = realm == null ? Material.BLACKSTONE : realm.blockAt(b.getX(), b.getY(), b.getZ());
                b.setType(m, false);
            }
            removed.clear();
        }

        @Override
        public void remove() {
            restoreBlocks();
        }
    }

    private final class SpikeEffect implements Effect {
        private final Location base;
        private final Block ground;
        private final float spin = rnd.nextFloat() * 360, tilt = rnd.nextFloat() * 14 - 7;
        private ItemDisplay display;
        private int t;

        SpikeEffect(Location base, int delay, Block ground) {
            this.base = base;
            this.ground = ground;
            this.t = -delay - 6;
        }

        private Matrix4f matrix(float s) {
            return new Matrix4f()
                    .rotateY((float) Math.toRadians(spin))
                    .rotateX((float) Math.toRadians(tilt))
                    .scale(SPIKE_SCALE * s / 16f)
                    .translate(-BossModelData.C_SPIKE[0], -BossModelData.C_SPIKE[1], -BossModelData.C_SPIKE[2])
                    .scale(16f);
        }

        @Override
        public boolean tick() {
            t++;
            World w = base.getWorld();
            if (t < 0) {
                if (t % 2 == 0 && ground != null) w.spawnParticle(Particle.BLOCK, base, 6, 0.4, 0.05, 0.4, 0, ground.getBlockData());
                return true;
            }
            if (t == 0) {
                display = w.spawn(base, ItemDisplay.class, d -> {
                    d.setItemStack(BossModel.item("spike", phase));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setBrightness(new Display.Brightness(13, 15));
                    d.setViewRange(3f);
                    d.setPersistent(false);
                    d.setTransformationMatrix(matrix(0.05f));
                });
                w.playSound(base, Sound.BLOCK_POINTED_DRIPSTONE_LAND, 2f, 0.5f);
                w.playSound(base, Sound.ENTITY_EVOKER_FANGS_ATTACK, 2f, 0.6f);
                if (ground != null) w.spawnParticle(Particle.BLOCK, base, 25, 0.6, 0.3, 0.6, 0.1, ground.getBlockData());
                w.spawnParticle(phaseParticle(), base.clone().add(0, 1, 0), 8, 0.4, 1, 0.4, 0.03);
            }
            if (t == 1 && display != null) {
                display.setInterpolationDuration(3);
                display.setTransformationMatrix(matrix(1f));
                display.setInterpolationDelay(0);
            }
            if (t == 3) {
                for (LivingEntity e : victims(base, 2.5)) {
                    Location l = e.getLocation();
                    double dx = l.getX() - base.getX(), dz = l.getZ() - base.getZ();
                    if (dx * dx + dz * dz > 1.6 * 1.6 || l.getY() < base.getY() - 1 || l.getY() > base.getY() + 3.5) continue;
                    hurt(e, 12);
                    e.setVelocity(e.getVelocity().setY(0.95));
                    if (phase == 2) e.setFireTicks(Math.max(e.getFireTicks(), 80));
                    if (phase == 3) e.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 100, 1));
                }
            }
            if (t == 34 && display != null) {
                display.setInterpolationDuration(5);
                display.setTransformationMatrix(matrix(0.02f));
                display.setInterpolationDelay(0);
            }
            return t < 40;
        }

        @Override
        public void remove() {
            if (display != null) display.remove();
        }
    }

    private final class BeamEffect implements Effect {
        private final ItemDisplay display;
        private final Quaternionf rot;
        private final float half;
        private int t;

        BeamEffect(Location from, Vector dir, double len) {
            Location mid = from.clone().add(dir.clone().multiply(len / 2));
            mid.setYaw(0);
            mid.setPitch(0);
            rot = new Quaternionf().rotationTo(new Vector3f(0, 0, 1),
                    new Vector3f((float) dir.getX(), (float) dir.getY(), (float) dir.getZ()));
            half = (float) len / 2f;
            display = from.getWorld().spawn(mid, ItemDisplay.class, d -> {
                d.setItemStack(BossModel.item("beam", phase));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setViewRange(5f);
                d.setPersistent(false);
                d.setTransformationMatrix(new Matrix4f().rotate(rot).scale(2.2f, 2.2f, half));
            });
        }

        @Override
        public boolean tick() {
            t++;
            if (t == 3) {
                display.setInterpolationDuration(9);
                display.setTransformationMatrix(new Matrix4f().rotate(rot).scale(0.05f, 0.05f, half));
                display.setInterpolationDelay(0);
            }
            return t < 13;
        }

        @Override
        public void remove() {
            display.remove();
        }
    }

    private final class EruptionEffect implements Effect {
        private final Location base;
        private final Block ground;
        private int t;

        EruptionEffect(Location base, Block ground) {
            this.base = base;
            this.ground = ground;
        }

        @Override
        public boolean tick() {
            t++;
            World w = base.getWorld();
            Particle fire = phase >= 3 ? Particle.SOUL_FIRE_FLAME : Particle.FLAME;
            if (t < 20) {
                if (t % 2 == 0) {
                    for (int i = 0; i < 12; i++) {
                        double a = Math.PI * 2 * i / 12;
                        w.spawnParticle(fire, base.clone().add(Math.cos(a) * 1.8, 0.1, Math.sin(a) * 1.8), 1, 0, 0, 0, 0);
                    }
                    w.spawnParticle(Particle.SMOKE, base, 4, 0.5, 0.1, 0.5, 0.01);
                }
                if (t == 1) w.playSound(base, Sound.BLOCK_FIRE_AMBIENT, 2f, 0.6f);
                return true;
            }
            if (t == 20) {
                for (int y = 0; y < 8; y++) {
                    Location c = base.clone().add(0, y, 0);
                    w.spawnParticle(fire, c, 10, 0.5, 0.4, 0.5, 0.05);
                    w.spawnParticle(Particle.LAVA, c, 2, 0.4, 0.3, 0.4, 0);
                    w.spawnParticle(Particle.LARGE_SMOKE, c, 2, 0.4, 0.3, 0.4, 0.02);
                }
                w.playSound(base, Sound.ENTITY_BLAZE_SHOOT, 3f, 0.5f);
                w.playSound(base, Sound.ENTITY_GENERIC_EXPLODE, 2f, 1.3f);
                for (LivingEntity e : victims(base, 4)) {
                    Location l = e.getLocation();
                    double dx = l.getX() - base.getX(), dz = l.getZ() - base.getZ();
                    if (dx * dx + dz * dz > 2.3 * 2.3) continue;
                    hurt(e, 14);
                    e.setFireTicks(Math.max(e.getFireTicks(), 120));
                    e.setVelocity(e.getVelocity().setY(1.1));
                }
                if (realm == null && ground != null && Infection.isNatural(ground.getType())) {
                    ground.setType(phase >= 3 ? Material.SOUL_SOIL : Material.MAGMA_BLOCK, false);
                    Block above = ground.getRelative(0, 1, 0);
                    if (above.getType().isAir()) above.setType(phase >= 3 ? Material.SOUL_FIRE : Material.FIRE, false);
                }
            }
            return t < 24;
        }

        @Override
        public void remove() { }
    }

    private final class ShockwaveEffect implements Effect {
        private final Location center;
        private final BlockData data;
        private int t;

        ShockwaveEffect(Location center, BlockData data) {
            this.center = center;
            this.data = data;
        }

        @Override
        public boolean tick() {
            t++;
            World w = center.getWorld();
            double r = 1 + t;
            int points = (int) (r * 8);
            for (int i = 0; i < points; i++) {
                double a = Math.PI * 2 * i / points;
                Location p = center.clone().add(Math.cos(a) * r, 0.2, Math.sin(a) * r);
                w.spawnParticle(Particle.BLOCK, p, 2, 0.2, 0.1, 0.2, 0, data);
                if (i % 3 == 0) w.spawnParticle(phaseParticle(), p, 1, 0.1, 0.1, 0.1, 0.01);
            }
            return t < 10;
        }

        @Override
        public void remove() { }
    }

    private final class DebrisEffect implements Effect {
        private final BlockDisplay display;
        private final Location pos;
        private final Vector vel;
        private final Vector3f axis = new Vector3f(rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f, rnd.nextFloat() - 0.5f).normalize();
        private final BlockData data;
        private float angle;
        private int t;

        DebrisEffect(Location start, BlockData data, Vector vel) {
            this.pos = start.clone();
            this.pos.setYaw(0);
            this.pos.setPitch(0);
            this.vel = vel;
            this.data = data;
            display = start.getWorld().spawn(pos, BlockDisplay.class, d -> {
                d.setBlock(data);
                d.setTeleportDuration(1);
                d.setInterpolationDuration(1);
                d.setPersistent(false);
                d.setTransformationMatrix(matrix(0));
            });
        }

        private Matrix4f matrix(float a) {
            return new Matrix4f().rotate(new Quaternionf().rotationAxis(a, axis)).scale(0.7f).translate(-0.5f, -0.5f, -0.5f);
        }

        @Override
        public boolean tick() {
            t++;
            pos.add(vel);
            vel.setY(vel.getY() - 0.08).multiply(0.98);
            angle += 0.35f;
            display.teleport(pos);
            display.setTransformationMatrix(matrix(angle));
            display.setInterpolationDelay(0);
            boolean landed = vel.getY() < 0 && pos.getBlock().getType().isSolid();
            if (landed) pos.getWorld().spawnParticle(Particle.BLOCK, pos, 12, 0.3, 0.2, 0.3, 0.1, data);
            return t < 40 && !landed;
        }

        @Override
        public void remove() {
            display.remove();
        }
    }

    // =====================================================================
    // Small helpers
    // =====================================================================

    /** Top solid block of the column near y (searches a few blocks up and down). Works on any terrain. */
    static Block solidGround(World w, int x, int y, int z) {
        int top = Math.min(w.getMaxHeight() - 2, y + 6);
        int bottom = Math.max(w.getMinHeight(), y - 12);
        for (int by = top; by >= bottom; by--) {
            Block b = w.getBlockAt(x, by, z);
            Material above = b.getRelative(0, 1, 0).getType();
            if (b.getType().isSolid() && !above.isSolid() && above != Material.LAVA && above != Material.WATER) return b;
        }
        return null;
    }

    /** Before a hazard puts the floor back, anyone standing in the hole is lifted onto it. */
    private static void liftPlayers(Location center, double radius) {
        for (Player p : center.getWorld().getPlayers()) {
            Location l = p.getLocation();
            if (l.getY() > Realm.FLOOR + 1.5 || l.getY() < Realm.FLOOR - 8) continue;
            double dx = l.getX() - center.getX(), dz = l.getZ() - center.getZ();
            if (dx * dx + dz * dz > radius * radius) continue;
            Location up = l.clone();
            up.setY(Realm.FLOOR + 3.2);
            p.teleport(up);
        }
    }

    private BlockData groundData(Location loc) {
        Block g = solidGround(loc.getWorld(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        return g != null ? g.getBlockData() : Material.DEEPSLATE.createBlockData();
    }

    private Particle phaseParticle() {
        return phase == 1 ? Particle.SCULK_SOUL : phase == 2 ? Particle.FLAME : Particle.SMOKE;
    }

    private Color phaseColor() {
        return phase == 1 ? Color.fromRGB(60, 235, 255) : phase == 2 ? Color.fromRGB(255, 70, 10) : Color.fromRGB(90, 30, 130);
    }

    private Location forward(Location loc, double dist) {
        double r = Math.toRadians(yaw);
        return loc.clone().add(-Math.sin(r) * dist, 0, Math.cos(r) * dist);
    }

    private Vector randomUnit() {
        Vector v = new Vector(rnd.nextDouble(-1, 1), rnd.nextDouble(-1, 1), rnd.nextDouble(-1, 1));
        return v.lengthSquared() < 1.0E-4 ? new Vector(0, 1, 0) : v.normalize();
    }

    private static double sq(double v) {
        return v * v;
    }

    private static void attr(LivingEntity e, Attribute a, double v) {
        AttributeInstance i = e.getAttribute(a);
        if (i != null) i.setBaseValue(v);
    }

    private static float approachYaw(float from, float to, float k) {
        float diff = ((to - from) % 360 + 540) % 360 - 180;
        return from + diff * k;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float seg(float t, float a, float b) {
        float x = Math.max(0, Math.min(1, (t - a) / (b - a)));
        return x * x * (3 - 2 * x);
    }

    private static float env(float t, float a, float b, float c, float d) {
        return Math.min(seg(t, a, b), 1 - seg(t, c, d));
    }
}
