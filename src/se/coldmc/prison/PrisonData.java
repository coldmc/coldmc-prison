package se.coldmc.prison;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/** Detached YAML and world-free positions. The running game never shares a parser with a worker. */
final class PrisonData {
    final Map<String, Mine> mines = new LinkedHashMap<>();
    final Map<String, Raid> raids = new LinkedHashMap<>();
    final Map<String, Double> extraExp = new HashMap<>(), nexoExp = new HashMap<>();
    final YamlConfiguration settings;
    final String worldName;

    static YamlConfiguration read(File dir, String name) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(new File(dir, name));
        } catch (Exception ex) {
            throw new IllegalArgumentException(name + " - " + ex.getMessage(), ex);
        }
        return yaml;
    }

    PrisonData(File dir, Logger log) throws Exception {
        settings = read(dir, "config.yml");
        YamlConfiguration y = read(dir, "mines.yml");
        worldName = y.getString("world", "world_prison");
        ConfigurationSection s = y.getConfigurationSection("mines");
        if (s == null || s.getKeys(false).isEmpty()) throw new IllegalArgumentException("No mines in mines.yml");
        for (String id : s.getKeys(false)) mines.put(id, new Mine(id, s.getConfigurationSection(id)));
        ConfigurationSection rs = read(dir, "raids.yml").getConfigurationSection("raids");
        if (rs == null || rs.getKeys(false).isEmpty()) throw new IllegalArgumentException("No raids in raids.yml");
        for (String id : rs.getKeys(false)) raids.put(id, new Raid(id, rs.getConfigurationSection(id)));
        ConfigurationSection ee = y.getConfigurationSection("extra-exp");
        if (ee != null) for (String k : ee.getKeys(false)) extraExp.put(k.toUpperCase(Locale.ROOT), ee.getDouble(k));
        ConfigurationSection ne = settings.getConfigurationSection("nexo-exp");
        if (ne != null) for (String k : ne.getKeys(false)) nexoExp.put(k, ne.getDouble(k));
        File file = new File(dir, "overrides.yml");
        if (!file.exists()) return;
        YamlConfiguration o = read(dir, "overrides.yml");
        for (Mine m : mines.values()) {
            String id = m.id;
            if (o.contains(id + ".bosses")) {
                m.bosses.clear();
                m.bosses.addAll(o.getStringList(id + ".bosses"));
            }
            if (o.contains(id + ".cube.min")) {
                m.cubeMin = Dungeon.ints(o.getIntegerList(id + ".cube.min"));
                m.cubeMax = Dungeon.ints(o.getIntegerList(id + ".cube.max"));
            }
            m.loadSpawn(o, log);
        }
        for (Raid r : raids.values()) r.loadSpawn(o, log);
    }

    /** Serialize the entire read/modify/replace operation. Invalid files are never overwritten. */
    static void save(File dir, String key, Object value) throws Exception {
        Path file = dir.toPath().resolve("overrides.yml");
        YamlConfiguration yaml = Files.exists(file) ? read(dir, "overrides.yml") : new YamlConfiguration();
        yaml.set(key, value);
        Path tmp = Files.createTempFile(dir.toPath(), "overrides-", ".tmp");
        try {
            yaml.save(tmp.toFile());
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
