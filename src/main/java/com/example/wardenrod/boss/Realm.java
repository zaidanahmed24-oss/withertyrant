package com.example.wardenrod.boss;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The three arenas the boss drags its victims into – one per phase. Every block of an arena comes from
 * {@link #blockAt}, a pure function of (x, y, z), so the same code generates the world and repairs it.
 * Arenas are centred on (0, 0); the main floor's walking surface is y = 64.
 */
enum Realm {

    DEEP_DARK("wtb_deepdark", World.Environment.NORMAL, Biome.DEEP_DARK, "The Hollow Deep",
            48, 52, 100, 64, 0),
    MOLTEN("wtb_molten", World.Environment.NETHER, Biome.CRIMSON_FOREST, "The Molten Maw",
            48, 50, 80, 64, 0),
    WITHER("wtb_wither", World.Environment.NETHER, Biome.SOUL_SAND_VALLEY, "The Withered Throne",
            36, 30, 100, 66, 0);

    final String worldName;
    final World.Environment environment;
    final Biome biome;
    final String title;
    /** Repair bounds: horizontal radius and y range that hazards/fights can change. */
    final int repairRadius, repairMinY, repairMaxY;
    /** Where the boss stands (x = 0, z = bossZ) and its feet height. */
    final int bossY, bossZ;

    static final int FLOOR = 63;   // top solid block of the main floor
    static final int PLAYER_Z = 17;

    Realm(String worldName, World.Environment env, Biome biome, String title,
          int repairRadius, int repairMinY, int repairMaxY, int bossY, int bossZ) {
        this.worldName = worldName;
        this.environment = env;
        this.biome = biome;
        this.title = title;
        this.repairRadius = repairRadius;
        this.repairMinY = repairMinY;
        this.repairMaxY = repairMaxY;
        this.bossY = bossY;
        this.bossZ = bossZ;
    }

    static Realm forPhase(int phase) {
        return phase <= 1 ? DEEP_DARK : phase == 2 ? MOLTEN : WITHER;
    }

    int playerY() {
        return FLOOR + 1;
    }

    /** Lowest y a player may fall to before being pulled back onto the arena. */
    int voidY() {
        return this == WITHER ? 30 : 40;
    }

    // =====================================================================
    // Noise (deterministic, thread safe – the generator runs off the main thread)
    // =====================================================================

    static double hash(int x, int y, int z) {
        long h = x * 374761393L + y * 668265263L + z * 2147483647L + 0x9E3779B97F4A7C15L;
        h = (h ^ (h >>> 13)) * 1274126177L;
        h ^= h >>> 16;
        return (h & 0xFFFFFF) / (double) 0x1000000;
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    /** 2D value noise in [0, 1). */
    static double noise(double x, double z, int seed) {
        int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
        double fx = smooth(x - x0), fz = smooth(z - z0);
        double a = hash(x0, seed, z0), b = hash(x0 + 1, seed, z0);
        double c = hash(x0, seed, z0 + 1), d = hash(x0 + 1, seed, z0 + 1);
        double ab = a + (b - a) * fx, cd = c + (d - c) * fx;
        return ab + (cd - ab) * fz;
    }

    static double fbm(double x, double z, int seed) {
        return noise(x, z, seed) * 0.6 + noise(x * 2.1, z * 2.1, seed + 17) * 0.3 + noise(x * 4.3, z * 4.3, seed + 31) * 0.1;
    }

    static double noise3(double x, double y, double z, int seed) {
        return (noise(x, z + y * 0.73, seed) + noise(x + y * 0.61, z, seed + 7)) * 0.5;
    }

    // =====================================================================
    // Layout helpers shared with the hazards
    // =====================================================================

    private volatile List<int[]> pillarCache;

    /** Centres of the pillars. */
    List<int[]> pillars() {
        List<int[]> cached = pillarCache;
        if (cached != null) return cached;
        List<int[]> out = new ArrayList<>();
        switch (this) {
            case DEEP_DARK -> {
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45 + 22.5);
                    out.add(new int[]{(int) Math.round(Math.cos(a) * 23), (int) Math.round(Math.sin(a) * 23)});
                }
            }
            case MOLTEN -> {
                for (int i = 0; i < 10; i++) {
                    double a = Math.toRadians(i * 36 + 10 + hash(i, 3, 9) * 14);
                    double r = 38 + hash(i, 4, 2) * 12;
                    out.add(new int[]{(int) Math.round(Math.cos(a) * r), (int) Math.round(Math.sin(a) * r)});
                }
            }
            case WITHER -> {
                for (int i = 0; i < 6; i++) {
                    double a = Math.toRadians(i * 60);
                    out.add(new int[]{(int) Math.round(Math.cos(a) * 21), (int) Math.round(Math.sin(a) * 21)});
                }
            }
        }
        pillarCache = Collections.unmodifiableList(out);
        return pillarCache;
    }

    /** Height of the top block of a pillar. */
    int pillarTop(int index) {
        return switch (this) {
            case DEEP_DARK -> FLOOR + 15;
            case MOLTEN -> FLOOR + 3 + (int) (hash(index, 5, 5) * 12);
            case WITHER -> FLOOR + 17;
        };
    }

    private int pillarIndex(int x, int z) {
        List<int[]> ps = pillars();
        int reach = this == MOLTEN ? 2 : 1;
        for (int i = 0; i < ps.size(); i++) {
            int[] p = ps.get(i);
            int dx = x - p[0], dz = z - p[1];
            if (this == MOLTEN ? dx * dx + dz * dz <= reach * reach + 1 : Math.abs(dx) <= reach && Math.abs(dz) <= reach) return i;
        }
        return -1;
    }

    /** Sculk sensors/shriekers of the Hollow Deep (they pulse during the fight). */
    List<int[]> shriekers() {
        if (this != DEEP_DARK) return Collections.emptyList();
        List<int[]> out = new ArrayList<>();
        for (int x = -36; x <= 36; x++) {
            for (int z = -36; z <= 36; z++) {
                if (isShrieker(x, z)) out.add(new int[]{x, z});
            }
        }
        return out;
    }

    private boolean isShrieker(int x, int z) {
        double r = Math.sqrt(x * x + z * z);
        return r > 12 && r < 34 && hash(x, 77, z) < 0.007 && pillarIndex(x, z) < 0
                && !(z < -21 && Math.abs(x) < 12);
    }

    /** Ceiling height of the Hollow Deep's cavern above (x, z). */
    static int caveCeiling(int x, int z) {
        double r = Math.sqrt(x * x + z * z);
        double k = Math.max(0, 1 - (r / 40) * (r / 40));
        return (int) (FLOOR + 6 + 22 * Math.sqrt(k) + fbm(x * 0.09, z * 0.09, 5) * 5);
    }

    // =====================================================================
    // Terrain
    // =====================================================================

    Material blockAt(int x, int y, int z) {
        return switch (this) {
            case DEEP_DARK -> deepDark(x, y, z);
            case MOLTEN -> molten(x, y, z);
            case WITHER -> wither(x, y, z);
        };
    }

    // ---------------------------------------------------------------- the Hollow Deep (ancient city)
    private Material deepDark(int x, int y, int z) {
        double r = Math.sqrt(x * x + z * z);
        if (r > 46 || y < 50 || y > 104) return Material.AIR;
        // outer shell
        if (r >= 39) return caveRock(x, y, z);
        int ceil = caveCeiling(x, z);
        if (y >= ceil) {
            if (y > ceil + 4) return r >= 37 ? caveRock(x, y, z) : Material.AIR;
            return caveRock(x, y, z);
        }
        // stalactites
        double st = hash(x, 11, z);
        if (st < 0.018 && y >= ceil - 1 - (int) (hash(x, 12, z) * 7)) {
            return y == ceil - 1 ? Material.DEEPSLATE : Material.COBBLED_DEEPSLATE;
        }
        if (y < FLOOR) return Material.DEEPSLATE;

        int pillar = pillarIndex(x, z);
        if (pillar >= 0) {
            int top = pillarTop(pillar);
            int[] c = pillars().get(pillar);
            boolean centre = x == c[0] && z == c[1];
            if (y <= top) {
                if (y == FLOOR || y == top || (y - FLOOR) % 5 == 0) return Material.DEEPSLATE_TILES;
                return (x == c[0] || z == c[1]) ? Material.POLISHED_DEEPSLATE : Material.DEEPSLATE_BRICKS;
            }
            if (y == top + 1 && centre) return Material.SOUL_LANTERN;
            // pillars reach up into the ceiling as hanging roots of sculk
            if (y >= ceil - 6 && (x == c[0] || z == c[1])) return y >= ceil - 3 ? Material.SCULK : Material.DEEPSLATE_BRICKS;
            return Material.AIR;
        }

        // the ancient portal frame (behind the boss)
        if (z >= -28 && z <= -26 && Math.abs(x) <= 10 && y >= FLOOR && y <= FLOOR + 17) {
            int h = y - FLOOR, ax = Math.abs(x);
            boolean frame = ax >= 8 || h >= 15 || (ax >= 6 && h >= 13) || h == 0;
            if (frame) return (z == -27 || h == 0 || h == 17) ? Material.REINFORCED_DEEPSLATE : Material.DEEPSLATE_TILES;
            if (z == -28) return Material.SCULK;
            return Material.AIR;
        }

        if (y == FLOOR) {
            if (r <= 10) {
                if (r <= 3.2) return Material.CHISELED_DEEPSLATE;
                return ((int) Math.floor(r)) % 3 == 0 ? Material.POLISHED_DEEPSLATE : Material.DEEPSLATE_TILES;
            }
            double n = fbm(x * 0.11, z * 0.11, 1);
            if (n > 0.58) return hash(x, 3, z) < 0.012 ? Material.SCULK_CATALYST : Material.SCULK;
            if (Math.abs(x) <= 2 && z > 10 && z < 37) return Material.DEEPSLATE_BRICKS; // processional path
            double h = hash(x, 2, z);
            return h < 0.45 ? Material.DEEPSLATE_TILES : h < 0.75 ? Material.COBBLED_DEEPSLATE
                    : h < 0.9 ? Material.CRACKED_DEEPSLATE_TILES : Material.DEEPSLATE;
        }
        if (y == FLOOR + 1) {
            if (r <= 10 && r > 3.2 && ((int) Math.floor(r)) % 3 == 0 && hash(x, 4, z) < 0.12) return Material.SCULK_SENSOR;
            if (isShrieker(x, z)) return hash(x, 78, z) < 0.5 ? Material.SCULK_SHRIEKER : Material.SCULK_SENSOR;
            // soul campfires around the dais
            for (int i = 0; i < 12; i++) {
                double a = Math.toRadians(i * 30 + 15);
                if (x == (int) Math.round(Math.cos(a) * 12.5) && z == (int) Math.round(Math.sin(a) * 12.5)) {
                    return Material.SOUL_CAMPFIRE;
                }
            }
            if (Math.abs(r - 36) < 2 && hash(x, 9, z) < 0.25) return Material.COBBLED_DEEPSLATE; // rubble
        }
        if (y == FLOOR + 2 && Math.abs(r - 36) < 1.5 && hash(x, 9, z) < 0.08) return Material.COBBLED_DEEPSLATE_SLAB;
        return Material.AIR;
    }

    private static Material caveRock(int x, int y, int z) {
        double n = noise3(x * 0.12, y * 0.12, z * 0.12, 21);
        if (n > 0.64) return Material.SCULK;
        if (n < 0.22) return Material.TUFF;
        return hash(x, y, z) < 0.004 ? Material.SCULK_CATALYST : Material.DEEPSLATE;
    }

    // ---------------------------------------------------------------- the Molten Maw (lava lake)
    private static double islandRadius(int x, int z) {
        double a = Math.atan2(z, x);
        return 29 + (noise(Math.cos(a) * 3 + 10, Math.sin(a) * 3 + 10, 41) - 0.5) * 8;
    }

    private Material molten(int x, int y, int z) {
        double r = Math.sqrt(x * x + z * z);
        if (r > 70 || y < 48 || y > 112) return Material.AIR;

        // cliffs that wall the lake in
        if (r >= 57) {
            double a = Math.atan2(z, x);
            int top = 82 + (int) (fbm(Math.cos(a) * 6 + 30, Math.sin(a) * 6 + 30, 43) * 24) - (int) Math.max(0, (r - 64) * 2);
            if (y > top) return Material.AIR;
            double n = noise3(x * 0.15, y * 0.15, z * 0.15, 44);
            if (n > 0.66) return Material.MAGMA_BLOCK;
            if (hash(x, y, z) < 0.006) return Material.SHROOMLIGHT;
            return n < 0.35 ? Material.BLACKSTONE : Material.BASALT;
        }
        if (y <= 54) return hash(x, y, z) < 0.5 ? Material.BLACKSTONE : Material.BASALT;

        // basalt columns rising out of the lava
        int pillar = pillarIndex(x, z);
        if (pillar >= 0) {
            int top = pillarTop(pillar);
            if (y > top) return Material.AIR;
            return y == top ? Material.MAGMA_BLOCK : Material.BASALT;
        }

        // the island the fight happens on, plus a few stepping stones
        double ir = islandRadius(x, z);
        int surface = Integer.MIN_VALUE;
        if (r < ir - 3) surface = FLOOR;
        else if (r < ir) surface = FLOOR - 1;
        else if (r < ir + 2.5) surface = FLOOR - 2;
        for (int i = 0; i < 6; i++) {
            double a = Math.toRadians(i * 60 + 15);
            double dx = x - Math.cos(a) * 43, dz = z - Math.sin(a) * 43;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < 4.6) surface = Math.max(surface, d < 3 ? FLOOR - 1 : FLOOR - 2);
        }
        if (surface != Integer.MIN_VALUE) {
            if (y > surface) return Material.AIR;
            if (y == surface) return moltenGround(x, z);
            return hash(x, y, z) < 0.3 ? Material.BASALT : Material.BLACKSTONE;
        }
        return y <= 61 ? Material.LAVA : Material.AIR;
    }

    static Material moltenGround(int x, int z) {
        double crack = Math.abs(noise(x * 0.22, z * 0.22, 47) - 0.5);
        if (crack < 0.035) return Material.MAGMA_BLOCK;
        double n = fbm(x * 0.1, z * 0.1, 46);
        double h = hash(x, 6, z);
        if (h < 0.006) return Material.SHROOMLIGHT;
        if (n > 0.64) return Material.MAGMA_BLOCK;
        if (n < 0.3) return Material.SMOOTH_BASALT;
        return h < 0.55 ? Material.BLACKSTONE : Material.BASALT;
    }

    // ---------------------------------------------------------------- the Withered Throne (blackstone)
    private static double platformRadius(int x, int z) {
        double a = Math.atan2(z, x);
        return 33 + (noise(Math.cos(a) * 4 + 50, Math.sin(a) * 4 + 50, 61) - 0.5) * 4;
    }

    private Material wither(int x, int y, int z) {
        double r = Math.sqrt(x * x + z * z);
        if (r > 40 || y < 20 || y > 104) return Material.AIR;

        // colossal ribcage: a spine along X and ribs arching over the arena
        if (Math.abs(x) <= 28 && Math.abs(z) <= 1 && y >= 86 && y <= 88) {
            return (x % 4 == 0) ? Material.BONE_BLOCK : (y == 87 ? Material.BONE_BLOCK : Material.AIR);
        }
        for (int rib = -2; rib <= 2; rib++) {
            int rx = rib * 9;
            if (Math.abs(x - rx) <= 1 && y >= FLOOR) {
                double d = Math.sqrt((y - FLOOR) * (double) (y - FLOOR) + z * (double) z);
                if (Math.abs(d - 24) < 1.1 && Math.abs(x - rx) + (Math.abs(d - 24) < 0.5 ? 0 : 1) <= 1) {
                    return Material.BONE_BLOCK;
                }
            }
        }

        double pr = platformRadius(x, z);
        if (r > pr) return Material.AIR;
        int depth = 5 + (int) ((pr - r) * 0.7) + (int) (noise(x * 0.2, z * 0.2, 62) * 6);
        int bottom = FLOOR - Math.min(depth, 40);
        if (y < bottom) return Material.AIR;

        // pillars with soul fire and wither skulls
        int pillar = pillarIndex(x, z);
        if (pillar >= 0 && y > FLOOR) {
            int top = pillarTop(pillar);
            int[] c = pillars().get(pillar);
            boolean centre = x == c[0] && z == c[1];
            boolean corner = Math.abs(x - c[0]) == 1 && Math.abs(z - c[1]) == 1;
            if (y < top) {
                if ((y - FLOOR) % 6 == 0) return Material.CHISELED_POLISHED_BLACKSTONE;
                return corner ? Material.POLISHED_BLACKSTONE : (hash(x, y, z) < 0.2 ? Material.CRACKED_POLISHED_BLACKSTONE_BRICKS : Material.POLISHED_BLACKSTONE_BRICKS);
            }
            if (y == top) return centre ? Material.SOUL_SOIL : Material.POLISHED_BLACKSTONE;
            if (y == top + 1) return centre ? Material.SOUL_FIRE : corner ? Material.WITHER_SKELETON_SKULL : Material.AIR;
            return Material.AIR;
        }

        // broken battlements around the rim
        if (r >= pr - 2.5 && y > FLOOR) {
            double a = Math.atan2(z, x);
            double gap = noise(Math.cos(a) * 5 + 70, Math.sin(a) * 5 + 70, 63);
            int h = gap < 0.35 ? 0 : 2 + (int) (noise(Math.cos(a) * 9 + 80, Math.sin(a) * 9 + 80, 64) * 9);
            if (y - FLOOR <= h) {
                if (y - FLOOR == h && hash(x, y, z) < 0.5) return Material.POLISHED_BLACKSTONE_BRICK_SLAB;
                return hash(x, y, z) < 0.3 ? Material.CRACKED_POLISHED_BLACKSTONE_BRICKS : Material.POLISHED_BLACKSTONE_BRICKS;
            }
            return Material.AIR;
        }

        // the throne dais
        if (y == FLOOR + 1 && r <= 8.5) return r <= 4.5 ? Material.POLISHED_BLACKSTONE : Material.POLISHED_BLACKSTONE_BRICKS;
        if (y == FLOOR + 2 && r <= 4.5) return r <= 1.5 ? Material.CHISELED_POLISHED_BLACKSTONE : Material.POLISHED_BLACKSTONE;
        if (y == FLOOR + 3 && z <= -3 && z >= -4 && Math.abs(x) <= 2) return Material.POLISHED_BLACKSTONE_BRICK_WALL;
        // ring of soul fire around the dais
        boolean fireRing = Math.abs(r - 10) < 0.6 && ((int) Math.floor(Math.toDegrees(Math.atan2(z, x)) + 360) / 15) % 2 == 0;
        if (y == FLOOR + 1) return fireRing ? Material.SOUL_FIRE : Material.AIR;
        if (y > FLOOR) return Material.AIR;

        if (y == FLOOR) {
            if (fireRing || Math.abs(r - 10) < 0.6) return Material.SOUL_SOIL;
            if (Math.abs(r - 16) < 0.55) return Material.CHISELED_POLISHED_BLACKSTONE;
            if (Math.abs(x) <= 1 && z > 10) return Material.POLISHED_BLACKSTONE; // aisle
            double n = fbm(x * 0.13, z * 0.13, 65);
            double h = hash(x, 8, z);
            if (n > 0.68) return h < 0.5 ? Material.SOUL_SOIL : Material.SOUL_SAND;
            if (h < 0.01) return Material.GILDED_BLACKSTONE;
            return h < 0.6 ? Material.POLISHED_BLACKSTONE_BRICKS : h < 0.85 ? Material.CRACKED_POLISHED_BLACKSTONE_BRICKS : Material.BLACKSTONE;
        }
        // underside: blackstone, streaked with basalt and soul soil, hanging into the void
        double n = noise3(x * 0.2, y * 0.2, z * 0.2, 66);
        if (n > 0.66) return Material.BASALT;
        if (n < 0.24) return Material.SOUL_SOIL;
        return Material.BLACKSTONE;
    }
}
