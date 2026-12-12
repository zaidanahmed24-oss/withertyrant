package com.example.wardenrod.boss;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The boss's body: one ItemDisplay per bone (models come from the resource pack), posed every tick
 * through the skeleton generated into {@link BossModelData}.
 */
final class BossModel {

    static final String NS = "wtb";
    /** 1 model pixel = MODEL_SCALE / 16 blocks. The model stands ~100 px tall → ~7.8 blocks. */
    static final float MODEL_SCALE = 1.25f;
    /** Lifts the skeleton so the feet touch the ground in the rest pose (model px). */
    private static final float FOOT_LIFT = 5.3f;

    /** A full body pose: Euler rotations (degrees) per bone plus whole-body offsets. */
    static final class Pose {
        final Map<String, Vector3f> rot = new HashMap<>();
        final Vector3f root = new Vector3f();   // whole-body offset in model pixels
        float rootPitch;                        // whole-body forward tilt (degrees), pivot at the feet
        float rootRoll;                         // sideways lean (degrees)
        float coreScale = 1f;

        Vector3f r(String part) {
            return rot.computeIfAbsent(part, k -> new Vector3f());
        }

        float x(String part) {
            return r(part).x;
        }

        Pose set(String part, float x, float y, float z) {
            r(part).set(x, y, z);
            return this;
        }

        Pose add(String part, float x, float y, float z) {
            r(part).add(x, y, z);
            return this;
        }

        /** Moves one bone a fraction k of the way to (x, y, z). */
        Pose blend(String part, float x, float y, float z, float k) {
            r(part).lerp(new Vector3f(x, y, z), k);
            return this;
        }

        void copyFrom(Pose o) {
            rot.clear();
            o.rot.forEach((k, v) -> rot.put(k, new Vector3f(v)));
            root.set(o.root);
            rootPitch = o.rootPitch;
            rootRoll = o.rootRoll;
            coreScale = o.coreScale;
        }

        /** Move this pose a fraction k (0..1) of the way toward target. */
        void easeTo(Pose target, float k) {
            for (Map.Entry<String, Vector3f> e : target.rot.entrySet()) r(e.getKey()).lerp(e.getValue(), k);
            for (Map.Entry<String, Vector3f> e : rot.entrySet()) {
                if (!target.rot.containsKey(e.getKey())) e.getValue().lerp(new Vector3f(), k);
            }
            root.lerp(target.root, k);
            rootPitch += (target.rootPitch - rootPitch) * k;
            rootRoll += (target.rootRoll - rootRoll) * k;
            coreScale += (target.coreScale - coreScale) * k;
        }

        /** The hunched predator stance designed in the model generator. */
        static Pose rest() {
            Pose p = new Pose();
            for (Object[] row : BossModelData.REST) {
                p.set((String) row[0], (Float) row[1], (Float) row[2], (Float) row[3]);
            }
            return p;
        }
    }

    private final Plugin plugin;
    private final Map<String, ItemDisplay> displays = new LinkedHashMap<>();
    private final Map<String, Matrix4f> matrices = new HashMap<>();
    final Pose pose = Pose.rest();
    private int phase = 1;
    private Location base;
    private boolean hidden;

    BossModel(Plugin plugin) {
        this.plugin = plugin;
    }

    int phase() {
        return phase;
    }

    /** Spawns every bone at base. If hidden, nobody sees them until {@link #showTo} / {@link #reveal}. */
    void spawn(Location base, boolean hidden) {
        this.base = flat(base);
        this.hidden = hidden;
        for (BossModelData.Part def : BossModelData.PARTS) {
            if (!def.phase3Only() || phase >= 3) displays.put(def.id(), create(def));
        }
    }

    /** Moves the whole body to another place (e.g. into a realm) by respawning the displays there. */
    void relocate(Location to) {
        remove();
        spawn(to, false);
    }

    private ItemDisplay create(BossModelData.Part def) {
        return base.getWorld().spawn(base, ItemDisplay.class, d -> {
            d.setItemStack(item(def.model(), phase));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setBrightness(def.glow() ? new Display.Brightness(15, 15) : new Display.Brightness(10, 15));
            d.setViewRange(5f);
            d.setInterpolationDuration(2);
            d.setTeleportDuration(2);
            d.setPersistent(false);
            if (def.id().equals("pelvis")) {
                d.setShadowRadius(3.2f);
                d.setShadowStrength(1f);
            }
            if (hidden) d.setVisibleByDefault(false);
        });
    }

    static ItemStack item(String model, int phase) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.setItemModel(new NamespacedKey(NS, model + "_p" + phase));
        stack.setItemMeta(meta);
        return stack;
    }

    /** Red outline for a few ticks when the boss takes damage. */
    void flash(boolean on) {
        for (ItemDisplay d : displays.values()) {
            d.setGlowing(on);
            if (on) d.setGlowColorOverride(Color.fromRGB(255, 30, 30));
        }
    }

    void showTo(Player player) {
        for (ItemDisplay d : displays.values()) player.showEntity(plugin, d);
    }

    void reveal() {
        hidden = false;
        for (ItemDisplay d : displays.values()) d.setVisibleByDefault(true);
    }

    /** Re-skins every bone for the new phase; phase 3 also grows the two shoulder skulls. */
    void setPhase(int newPhase) {
        phase = newPhase;
        for (BossModelData.Part def : BossModelData.PARTS) {
            ItemDisplay d = displays.get(def.id());
            if (d != null) d.setItemStack(item(def.model(), phase));
            else if (phase >= 3 && def.phase3Only() && base != null) displays.put(def.id(), create(def));
        }
    }

    /** Applies the current pose at the given position/facing. Call once per tick. */
    void update(Location newBase, float yawDeg) {
        Location b = flat(newBase);
        boolean moved = base == null || base.getWorld() != b.getWorld() || base.distanceSquared(b) > 1.0E-6;
        base = b;

        Matrix4f root = new Matrix4f()
                .rotateY((float) Math.toRadians(-yawDeg))
                .scale(MODEL_SCALE / 16f)
                .translate(pose.root.x, pose.root.y + FOOT_LIFT, pose.root.z)
                .rotateX((float) Math.toRadians(pose.rootPitch))
                .rotateZ((float) Math.toRadians(pose.rootRoll));
        matrices.put("root", root);

        for (BossModelData.Part def : BossModelData.PARTS) {
            Matrix4f parent = matrices.get(def.parent());
            Vector3f r = pose.r(def.id());
            float[] j = def.joint();
            Matrix4f m = new Matrix4f(parent)
                    .translate(j[0], j[1], j[2])
                    .rotateX((float) Math.toRadians(r.x))
                    .rotateY((float) Math.toRadians(r.y))
                    .rotateZ((float) Math.toRadians(r.z));
            if (def.id().equals("core")) m.scale(pose.coreScale);
            matrices.put(def.id(), m);

            ItemDisplay d = displays.get(def.id());
            if (d == null || !d.isValid()) continue;
            // display-local v (blocks, model centred) -> local px = 16v - C -> world via m
            float[] c = def.c();
            Matrix4f dm = new Matrix4f(m).translate(-c[0], -c[1], -c[2]).scale(16f);
            d.setTransformationMatrix(dm);
            d.setInterpolationDelay(0);
            if (moved) d.teleport(base);
        }
    }

    /** World position of a point given in a bone's local pixel space (after the last update). */
    Location worldPoint(String part, float x, float y, float z) {
        Matrix4f m = matrices.get(part);
        if (m == null || base == null) return base == null ? null : base.clone();
        Vector3f v = m.transformPosition(new Vector3f(x, y, z));
        return base.clone().add(v.x, v.y, v.z);
    }

    void remove() {
        for (ItemDisplay d : displays.values()) d.remove();
        displays.clear();
    }

    private static Location flat(Location l) {
        Location c = l.clone();
        c.setYaw(0);
        c.setPitch(0);
        return c;
    }
}
