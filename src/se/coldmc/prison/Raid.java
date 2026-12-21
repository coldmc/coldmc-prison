package se.coldmc.prison;

import org.bukkit.configuration.ConfigurationSection;

/** One Raid Dungeon (the owner, 2026-11-25): a dungeon build pasted in world_prison, where players mainly
 *  loot treasure. Only pasted and boxed in by Prison; no cube, no refills, no mobs of its own. */
final class Raid extends Dungeon {
    Raid(String id, ConfigurationSection s) {
        super(id, s, "raids." + id + ".spawn");
    }
}
