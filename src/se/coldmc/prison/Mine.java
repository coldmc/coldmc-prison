package se.coldmc.prison;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One prison: where its schematic goes, its mining cube, its barrier box and its dungeon. */
final class Mine extends Dungeon {
    final String symbol, theme, newMaterial, elite;
    final int index;
    int[] cubeMin, cubeMax;          // the owner's cube (overrides.yml), null until he marks one
    final int[] autoMin, autoMax;    // the automatic cube of 2026-11-24, kept only so it can be undone
    final List<String[]> mix = new ArrayList<>();      // [block, weight]
    final List<String[]> tiles = new ArrayList<>();    // [schematic, dx, dz]
    final List<String> mobs, bosses;

    // runtime
    long lastReset, lastBoss, emptySince = -1;
    int broken, resets;
    final Set<UUID> alive = new HashSet<>();
    UUID boss;

    Mine(String id, ConfigurationSection s) {
        super(id, s, id + ".spawn");
        symbol = s.getString("symbol", id);
        theme = s.getString("theme", "overworld");
        index = s.getInt("index");
        newMaterial = s.getString("new-material", "STONE");
        elite = s.getString("elite", "");
        String ac = s.contains("auto-cube") ? "auto-cube" : s.contains("cube") ? "cube" : null;
        autoMin = ac == null ? null : ints(s.getIntegerList(ac + ".min"));
        autoMax = ac == null ? null : ints(s.getIntegerList(ac + ".max"));
        for (Object o : s.getList("mix", List.of())) {
            if (o instanceof List<?> l && l.size() == 2) mix.add(new String[]{String.valueOf(l.get(0)), String.valueOf(l.get(1))});
        }
        for (Object o : s.getList("tiles", List.of())) {
            if (o instanceof List<?> l && l.size() == 3)
                tiles.add(new String[]{String.valueOf(l.get(0)), String.valueOf(l.get(1)), String.valueOf(l.get(2))});
        }
        mobs = s.getStringList("mobs");
        bosses = s.getStringList("bosses");
    }

    @Override
    String title() {
        return symbol.equals(name) ? "Prison " + symbol : "Prison " + symbol + " " + name;
    }

    boolean hasCube() {
        return cubeMin != null && cubeMax != null;
    }

    boolean inCube(Location l) {
        return hasCube() && in(l, cubeMin, cubeMax);
    }

    boolean inBox(Location l) {
        return in(l, boxMin, boxMax);
    }

    private static boolean in(Location l, int[] a, int[] b) {
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        return x >= a[0] && x <= b[0] && y >= a[1] && y <= b[1] && z >= a[2] && z <= b[2];
    }

    long cubeVolume() {
        if (!hasCube()) return 0;
        return (long) (cubeMax[0] - cubeMin[0] + 1) * (cubeMax[1] - cubeMin[1] + 1) * (cubeMax[2] - cubeMin[2] + 1);
    }

    // Include the floor. A miner could remove the block supporting the spawn.
    static boolean touchesCube(Location at, int[] min, int[] max) {
        BoundingBox cube = new BoundingBox(min[0], min[1], min[2], max[0] + 1, max[1] + 1, max[2] + 1);
        return cube.overlaps(playerSpace(at).expandDirectional(0, -0.01, 0));
    }

    @Override
    String spawnProblem(Location at) {
        if (hasCube() && touchesCube(at, cubeMin, cubeMax))
            return "The spawn must be outside the mining cube and off its surface.";
        return super.spawnProblem(at);
    }

    List<Player> players(World w) {
        List<Player> out = new ArrayList<>();
        for (Player p : w.getPlayers()) if (inBox(p.getLocation())) out.add(p);
        return out;
    }
}
