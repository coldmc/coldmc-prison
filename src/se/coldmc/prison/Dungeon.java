package se.coldmc.prison;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.util.BoundingBox;

import java.util.List;
import java.util.logging.Logger;

/** A mine or raid has a generated arrival point and an optional in-game override. */
abstract class Dungeon {
    final String id, name, schematic, spawnKey;
    final int[] paste, boxMin, boxMax;
    final Location defaultSpawn;
    Location spawn;

    Dungeon(String id, ConfigurationSection s, String spawnKey) {
        this.id = id;
        this.spawnKey = spawnKey;
        name = s.getString("name", id);
        schematic = s.getString("schematic");
        paste = ints(s.getIntegerList("paste"));
        boxMin = ints(s.getIntegerList("box.min"));
        boxMax = ints(s.getIntegerList("box.max"));
        defaultSpawn = readSpawn(s.getList("spawn", List.of()));
        spawn = defaultSpawn;
    }

    static int[] ints(List<Integer> l) {
        int[] a = new int[3];
        for (int i = 0; i < 3 && i < l.size(); i++) a[i] = l.get(i);
        return a;
    }

    String title() {
        return name;
    }

    // The world may not have loaded yet. Resolve it only when teleporting.
    private static Location readSpawn(List<?> values) {
        if (values.size() < 3 || values.size() > 5 || !values.stream().allMatch(Number.class::isInstance))
            throw new IllegalArgumentException("Expected [x, y, z, yaw, pitch] with optional yaw and pitch.");
        double[] v = new double[5];
        for (int i = 0; i < values.size(); i++) v[i] = ((Number) values.get(i)).doubleValue();
        Location at = new Location(null, v[0], v[1], v[2], (float) v[3], (float) v[4]);
        at.checkFinite();
        return at;
    }

    void loadSpawn(ConfigurationSection overrides, Logger log) {
        spawn = defaultSpawn;
        if (!overrides.contains(spawnKey)) return;
        try {
            Location at = readSpawn(overrides.getList(spawnKey, List.of()));
            String problem = spawnProblem(at);
            if (problem != null) throw new IllegalArgumentException(problem);
            spawn = at;
        } catch (IllegalArgumentException e) {
            log.warning("Ignoring overrides.yml " + spawnKey + ": " + e.getMessage());
        }
    }

    Location spawnAt(World w) {
        Location at = spawn.clone();
        at.setWorld(w);
        return at;
    }

    boolean inside(int[] pos) {
        for (int i = 0; i < 3; i++) if (pos[i] <= boxMin[i] || pos[i] >= boxMax[i]) return false;
        return true;
    }

    boolean inBox(Location l) {
        return in(l, boxMin, boxMax);
    }

    static boolean in(Location l, int[] a, int[] b) {
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        return x >= a[0] && x <= b[0] && y >= a[1] && y <= b[1] && z >= a[2] && z <= b[2];
    }

    static BoundingBox playerSpace(Location at) {
        double x = at.getX(), y = at.getY(), z = at.getZ();
        return new BoundingBox(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3);
    }

    String spawnProblem(Location at) {
        // The six outer faces of the inclusive box are made of barriers.
        BoundingBox inside = new BoundingBox(boxMin[0] + 1, boxMin[1] + 1, boxMin[2] + 1,
                boxMax[0], boxMax[1], boxMax[2]);
        return inside.contains(playerSpace(at)) ? null : "Stand inside " + title() + ", clear of the barriers.";
    }
}
