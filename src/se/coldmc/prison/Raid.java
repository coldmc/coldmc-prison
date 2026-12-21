package se.coldmc.prison;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.util.BoundingBox;

import java.util.Locale;

/** An always-open raid. Only the world boss and personal rewards have cooldowns. */
final class Raid extends Dungeon {
    /** Conservative adult hitboxes at scale 4, including headroom and rounding tolerance. */
    record Space(double radius, double height) {
        static Space forType(String type) {
            return switch (type.toUpperCase(Locale.ROOT)) {
                case "ZOMBIE", "DROWNED", "VINDICATOR" -> new Space(1.25, 8);
                case "SPIDER" -> new Space(2.85, 3.75);
                case "ZOGLIN" -> new Space(2.85, 5.75);
                default -> new Space(2.85, 8);
            };
        }

        BoundingBox at(Location feet) {
            double x = feet.getX(), y = feet.getY(), z = feet.getZ();
            return new BoundingBox(x - radius, y, z - radius, x + radius, y + height, z + radius);
        }

        boolean loaded(World w, int x, int z) {
            int extent = (int) Math.floor(radius + .5);
            for (int cx = (x - extent) >> 4; cx <= (x + extent) >> 4; cx++)
                for (int cz = (z - extent) >> 4; cz <= (z + extent) >> 4; cz++)
                    if (!w.isChunkLoaded(cx, cz)) return false;
            return true;
        }
    }

    boolean clear(Location at, Space space) {
        BoundingBox box = space.at(at);
        if (box.getMinX() < boxMin[0] + 1 || box.getMaxX() > boxMax[0]
                || box.getMinY() < boxMin[1] + 1 || box.getMaxY() > boxMax[1]
                || box.getMinZ() < boxMin[2] + 1 || box.getMaxZ() > boxMax[2]) return false;
        World w = at.getWorld();
        return at.distanceSquared(spawnAt(w)) >= 64 && !w.hasCollisionsIn(box)
                && w.hasCollisionsIn(playerSpace(at).shift(0, -.01, 0));
    }

    Raid(String id, ConfigurationSection s) {
        super(id, s, "raids." + id + ".spawn");
    }
}
