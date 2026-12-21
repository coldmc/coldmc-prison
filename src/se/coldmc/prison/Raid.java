package se.coldmc.prison;

import org.bukkit.configuration.ConfigurationSection;

/** An always-open raid. Only the world boss and personal rewards have cooldowns. */
final class Raid extends Dungeon {
    Raid(String id, ConfigurationSection s) {
        super(id, s, "raids." + id + ".spawn");
    }
}
