package de.antiesp;

import io.papermc.paper.math.Position;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/** Fakes existieren NUR im Client. In der Welt wird nie ein Block veraendert. */
final class FakeManager {
    private static final class ChunkData {
        final Map<Integer, BlockData> fakes = new HashMap<>();
        final Set<UUID> viewers = new HashSet<>();
    }
    private record ChunkId(UUID world, long key) {}
    private record Request(UUID player, UUID world, int cx, int cz) {}
    private record Change(UUID world, int x, int y, int z) {}
    private record Settings(int cover, int clusters) {}

    private static final Set<String> FORBIDDEN = Set.of("BARRIER", "BEDROCK", "COMMAND_BLOCK",
            "CHAIN_COMMAND_BLOCK", "REPEATING_COMMAND_BLOCK", "STRUCTURE_BLOCK", "STRUCTURE_VOID",
            "JIGSAW", "LIGHT", "END_PORTAL_FRAME", "END_PORTAL", "NETHER_PORTAL", "END_GATEWAY",
            "REINFORCED_DEEPSLATE", "TRIAL_SPAWNER", "VAULT", "BUDDING_AMETHYST",
            "TEST_BLOCK", "TEST_INSTANCE_BLOCK", "PETRIFIED_OAK_SLAB");

    // Kandidaten sind natuerlich wirkende Host-Bloecke; markierte Player-Placements werden ausgelassen.
    private static final Set<Material> HOSTS = EnumSet.of(Material.STONE, Material.DEEPSLATE,
            Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.TUFF, Material.DIRT,
            Material.NETHERRACK, Material.BASALT, Material.BLACKSTONE, Material.END_STONE);

    private final AntiEspPlugin plugin;
    private final NamespacedKey deadKey;
    private final NamespacedKey placedKey;
    private final Map<ChunkId, ChunkData> chunks = new HashMap<>();
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final Set<Request> pendingRequests = new HashSet<>();
    private final ArrayDeque<ChunkId> verifyQueue = new ArrayDeque<>();
    private final Set<ChunkId> pendingVerifications = new HashSet<>();
    private final ArrayDeque<Change> changeQueue = new ArrayDeque<>();
    private final Set<Change> pendingChanges = new HashSet<>();
    private final Map<World.Environment, Settings> settings = new EnumMap<>(World.Environment.class);
    private final List<Material> palette = new ArrayList<>();
    private long secret, budgetNanos, ticks;
    private int revealDistance, buildDistance, verifyPerTick;

    FakeManager(AntiEspPlugin plugin) {
        this.plugin = plugin;
        this.deadKey = new NamespacedKey(plugin, "dead");
        this.placedKey = new NamespacedKey(plugin, "placed");
        loadSettings();
    }

    void loadSettings() {
        var c = plugin.getConfig();
        secret = c.getLong("secret");
        revealDistance = bounded("reveal-distance", c.getInt("reveal-distance", 6), 1, 32);
        buildDistance = bounded("build-distance", c.getInt("build-distance", 6), 1, 32);
        double millis = c.getDouble("performance.max-millis-per-tick", 2.0);
        if (!Double.isFinite(millis)) millis = 2.0;
        millis = Math.max(0.1, Math.min(10.0, millis));
        budgetNanos = (long) (millis * 1_000_000);
        verifyPerTick = bounded("performance.verify-chunks-per-tick",
                c.getInt("performance.verify-chunks-per-tick", 1), 0, 64);
        settings.clear();
        for (var env : World.Environment.values()) {
            String p = "worlds." + env.name().toLowerCase(Locale.ROOT) + ".";
            if (!c.getBoolean(p + "enabled", false)) continue;
            // cover nie unter 3 (Nether 4), egal was in der Config steht.
            int min = env == World.Environment.NETHER ? 4 : 3;
            int cover = Math.max(min, Math.min(8, c.getInt(p + "cover", min)));
            int clusters = Math.max(0, Math.min(128, c.getInt(p + "clusters", 24)));
            settings.put(env, new Settings(cover, clusters));
        }
        palette.clear();
        for (String name : c.getStringList("blocks")) {
            Material m = Material.matchMaterial(name);
            if (m != null && m.isBlock() && m.isItem() && !FORBIDDEN.contains(m.name())) palette.add(m);
            else plugin.getLogger().warning("Block ignoriert: " + name);
        }
    }

    private int bounded(String path, int value, int min, int max) {
        int result = Math.max(min, Math.min(max, value));
        if (result != value) plugin.getLogger().warning(
                path + " wurde auf " + result + " begrenzt (erlaubt: " + min + " bis " + max + ").");
        return result;
    }

    // ---------- Ablauf pro Tick ----------

    void tick() {
        ticks++;
        long end = System.nanoTime() + budgetNanos;

        processChanges(end);
        if (ticks % 5 == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (System.nanoTime() >= end) break;
                revealAround(player);
            }
        }

        while (!queue.isEmpty() && System.nanoTime() < end) {
            Request request = queue.poll();
            pendingRequests.remove(request);
            send(request);
        }

        for (int i = 0; i < verifyPerTick && System.nanoTime() < end; i++) verifyNext();
    }

    void enqueue(Player p, World w, int cx, int cz) {
        if (!settings.containsKey(w.getEnvironment()) || p.hasPermission("antiesp.bypass")) return;
        Request request = new Request(p.getUniqueId(), w.getUID(), cx, cz);
        if (pendingRequests.add(request)) queue.add(request);
    }

    private void send(Request r) {
        Player p = Bukkit.getPlayer(r.player);
        World w = Bukkit.getWorld(r.world);
        long key = Chunk.getChunkKey(r.cx, r.cz);
        if (p == null || p.hasPermission("antiesp.bypass") || w == null
                || !p.getWorld().equals(w) || !p.isChunkSent(key)
                || !w.isChunkLoaded(r.cx, r.cz)) return;
        Settings s = settings.get(w.getEnvironment());
        if (s == null) return;

        ChunkId id = new ChunkId(r.world, key);
        ChunkData data = chunks.get(id);
        if (data == null) {
            data = generate(w, r.cx, r.cz, s);
            chunks.put(id, data);
            if (pendingVerifications.add(id)) verifyQueue.add(id);
        }
        data.viewers.add(r.player);

        Map<Position, BlockData> out = new HashMap<>();
        List<Integer> exposed = new ArrayList<>();
        for (var e : data.fakes.entrySet()) {
            Block b = block(w, r.cx, r.cz, e.getKey());
            int state = buried(w, b.getX(), b.getY(), b.getZ(), s.cover);
            if (state == 0) exposed.add(e.getKey());
            else if (state == 1 && !near(p, b, revealDistance)) {
                out.put(Position.block(b.getX(), b.getY(), b.getZ()), e.getValue());
            }
        }
        if (!out.isEmpty()) p.sendMultiBlockChange(out);
        if (!exposed.isEmpty()) kill(w, r.cx, r.cz, data, exposed);
    }

    // ---------- Erzeugung ----------

    private ChunkData generate(World w, int cx, int cz, Settings s) {
        ChunkData data = new ChunkData();
        if (palette.isEmpty()) return data;
        Set<Integer> dead = new HashSet<>();
        Set<Integer> playerPlaced = new HashSet<>();
        var chunkData = w.getChunkAt(cx, cz).getPersistentDataContainer();
        for (int i : chunkData.getOrDefault(deadKey, PersistentDataType.INTEGER_ARRAY, new int[0]))
            dead.add(i);
        for (int i : chunkData.getOrDefault(placedKey, PersistentDataType.INTEGER_ARRAY, new int[0]))
            playerPlaced.add(i);

        long chunkSeed = secret ^ w.getUID().getMostSignificantBits()
                ^ (Chunk.getChunkKey(cx, cz) * 0x9E3779B97F4A7C15L);
        int minY = w.getMinHeight();

        for (int c = 0; c < s.clusters; c++) {
            var rnd = new SplittableRandom(chunkSeed + c * 0x632BE59BD9B4E019L);
            int x = rnd.nextInt(16), z = rnd.nextInt(16);
            int top = w.getHighestBlockYAt((cx << 4) + x, (cz << 4) + z) - s.cover;
            int bottom = minY + s.cover;
            if (top <= bottom) continue;
            int y = rnd.nextInt(bottom, top);
            // kleine Gruppen sehen mehr nach Basis/Lager aus
            int size = 1 + rnd.nextInt(4);
            for (int i = 0; i < size; i++) {
                Material m = palette.get(rnd.nextInt(palette.size()));
                int facing = rnd.nextInt(4);
                if (x > 15 || y >= top) break;
                int bx = (cx << 4) + x, bz = (cz << 4) + z;
                int packed = ((y - minY) << 8) | (z << 4) | x;
                if (!dead.contains(packed) && !playerPlaced.contains(packed)
                        && HOSTS.contains(w.getBlockAt(bx, y, bz).getType())
                        && buried(w, bx, y, bz, s.cover) == 1) {
                    BlockData bd = m.createBlockData();
                    if (bd instanceof Directional d) {
                        BlockFace f = new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH,
                                BlockFace.EAST, BlockFace.WEST}[facing];
                        if (d.getFaces().contains(f)) d.setFacing(f);
                    }
                    data.fakes.put(packed, bd);
                }
                x++;
            }
        }
        return data;
    }

    /** 1 = komplett eingeschlossen, 0 = etwas ist offen, -1 = Nachbarchunk nicht geladen. */
    private int buried(World w, int x, int y, int z, int r) {
        if (y - r < w.getMinHeight() || y + r >= w.getMaxHeight()) return 0;
        for (int cx = (x - r) >> 4; cx <= (x + r) >> 4; cx++)
            for (int cz = (z - r) >> 4; cz <= (z + r) >> 4; cz++)
                if (!w.isChunkLoaded(cx, cz)) return -1; // nie synchron nachladen
        for (int dx = -r; dx <= r; dx++)
            for (int dy = -r; dy <= r; dy++)
                for (int dz = -r; dz <= r; dz++)
                    if (!w.getBlockAt(x + dx, y + dy, z + dz).getType().isOccluding()) return 0;
        return 1;
    }

    // ---------- Aufdecken ----------

    void placed(Block b) {
        if (settings.containsKey(b.getWorld().getEnvironment()) && HOSTS.contains(b.getType())) {
            int packed = pack(b);
            var pdc = b.getChunk().getPersistentDataContainer();
            int[] old = pdc.getOrDefault(placedKey, PersistentDataType.INTEGER_ARRAY, new int[0]);
            for (int value : old) {
                if (value == packed) {
                    changed(b);
                    return;
                }
            }
            int[] all = Arrays.copyOf(old, old.length + 1);
            all[old.length] = packed;
            pdc.set(placedKey, PersistentDataType.INTEGER_ARRAY, all);
        }
        changed(b);
    }

    void unplaced(Block b) {
        if (!settings.containsKey(b.getWorld().getEnvironment())) return;
        int packed = pack(b);
        var pdc = b.getChunk().getPersistentDataContainer();
        int[] old = pdc.get(placedKey, PersistentDataType.INTEGER_ARRAY);
        if (old == null) return;
        int remaining = 0;
        for (int value : old) if (value != packed) remaining++;
        if (remaining == old.length) return;
        if (remaining == 0) {
            pdc.remove(placedKey);
        } else {
            int[] filtered = new int[remaining];
            int index = 0;
            for (int value : old) if (value != packed) filtered[index++] = value;
            pdc.set(placedKey, PersistentDataType.INTEGER_ARRAY, filtered);
        }
    }

    void changed(Block b) {
        if (!settings.containsKey(b.getWorld().getEnvironment())) return;
        Change change = new Change(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        if (pendingChanges.add(change)) changeQueue.add(change);
    }

    private void processChanges(long deadline) {
        while (!changeQueue.isEmpty() && System.nanoTime() < deadline) {
            Change change = changeQueue.poll();
            pendingChanges.remove(change);
            World w = Bukkit.getWorld(change.world);
            if (w == null) continue;
            Settings s = settings.get(w.getEnvironment());
            if (s != null) reveal(w, change.x, change.y, change.z,
                    Math.max(s.cover, buildDistance));
        }
    }

    private void revealAround(Player p) {
        if (p.hasPermission("antiesp.bypass")) {
            restoreForPlayer(p);
            return;
        }
        if (p.getGameMode() == GameMode.SPECTATOR || !settings.containsKey(p.getWorld().getEnvironment())) return;
        Location l = p.getEyeLocation();
        reveal(p.getWorld(), l.getBlockX(), l.getBlockY(), l.getBlockZ(), revealDistance);
    }

    private void reveal(World w, int x, int y, int z, int r) {
        for (int cx = (x - r) >> 4; cx <= (x + r) >> 4; cx++) {
            for (int cz = (z - r) >> 4; cz <= (z + r) >> 4; cz++) {
                ChunkData data = chunks.get(new ChunkId(w.getUID(), Chunk.getChunkKey(cx, cz)));
                if (data == null || !w.isChunkLoaded(cx, cz)) continue;
                List<Integer> hit = new ArrayList<>();
                for (int packed : data.fakes.keySet()) {
                    Block b = block(w, cx, cz, packed);
                    if (Math.abs(b.getX() - x) <= r && Math.abs(b.getY() - y) <= r
                            && Math.abs(b.getZ() - z) <= r) hit.add(packed);
                }
                if (!hit.isEmpty()) kill(w, cx, cz, data, hit);
            }
        }
    }

    /** Entfernt Fakes dauerhaft und zeigt allen Betrachtern wieder den echten Block. */
    private void kill(World w, int cx, int cz, ChunkData data, List<Integer> positions) {
        positions.forEach(data.fakes::remove);
        var pdc = w.getChunkAt(cx, cz).getPersistentDataContainer();
        int[] old = pdc.getOrDefault(deadKey, PersistentDataType.INTEGER_ARRAY, new int[0]);
        int[] all = Arrays.copyOf(old, old.length + positions.size());
        for (int i = 0; i < positions.size(); i++) all[old.length + i] = positions.get(i);
        pdc.set(deadKey, PersistentDataType.INTEGER_ARRAY, all);
        restore(w, cx, cz, data.viewers, positions);
    }

    private void restore(World w, int cx, int cz, Set<UUID> viewers, Collection<Integer> positions) {
        Map<Position, BlockData> real = new HashMap<>();
        for (int packed : positions) {
            Block b = block(w, cx, cz, packed);
            real.put(Position.block(b.getX(), b.getY(), b.getZ()), b.getBlockData());
        }
        if (real.isEmpty()) return;
        for (UUID id : viewers) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.getWorld().equals(w)) p.sendMultiBlockChange(real);
        }
    }

    private void verifyNext() {
        ChunkId id = verifyQueue.poll();
        if (id == null) return;
        pendingVerifications.remove(id);
        ChunkData data = chunks.get(id);
        World w = Bukkit.getWorld(id.world);
        if (data == null || w == null) return;
        if (pendingVerifications.add(id)) verifyQueue.add(id);
        Settings s = settings.get(w.getEnvironment());
        int cx = (int) id.key, cz = (int) (id.key >> 32);
        if (s == null || !w.isChunkLoaded(cx, cz)) return;
        List<Integer> open = new ArrayList<>();
        for (int packed : data.fakes.keySet()) {
            Block b = block(w, cx, cz, packed);
            if (buried(w, b.getX(), b.getY(), b.getZ(), s.cover) == 0) open.add(packed);
        }
        if (!open.isEmpty()) kill(w, cx, cz, data, open);
    }

    // ---------- Verwaltung ----------

    void forget(UUID player, World w, long key) {
        ChunkId id = new ChunkId(w.getUID(), key);
        ChunkData data = chunks.get(id);
        if (data != null && data.viewers.remove(player) && data.viewers.isEmpty()) chunks.remove(id);
        queue.removeIf(request -> {
            boolean match = request.player.equals(player) && request.world.equals(w.getUID())
                    && Chunk.getChunkKey(request.cx, request.cz) == key;
            if (match) pendingRequests.remove(request);
            return match;
        });
    }

    void forgetPlayer(UUID player) {
        chunks.values().removeIf(data -> data.viewers.remove(player) && data.viewers.isEmpty());
        queue.removeIf(request -> {
            boolean match = request.player.equals(player);
            if (match) pendingRequests.remove(request);
            return match;
        });
    }

    void unload(Chunk c) {
        UUID worldId = c.getWorld().getUID();
        long key = c.getChunkKey();
        chunks.remove(new ChunkId(worldId, key));
        queue.removeIf(request -> {
            boolean match = request.world.equals(worldId)
                    && Chunk.getChunkKey(request.cx, request.cz) == key;
            if (match) pendingRequests.remove(request);
            return match;
        });
        ChunkId id = new ChunkId(worldId, key);
        verifyQueue.removeIf(id::equals);
        pendingVerifications.remove(id);
    }

    private void restoreForPlayer(Player player) {
        UUID playerId = player.getUniqueId();
        Iterator<Map.Entry<ChunkId, ChunkData>> iterator = chunks.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ChunkData data = entry.getValue();
            if (!data.viewers.remove(playerId)) continue;
            ChunkId id = entry.getKey();
            World w = Bukkit.getWorld(id.world);
            int cx = (int) id.key;
            int cz = (int) (id.key >> 32);
            if (w != null && player.getWorld().equals(w) && w.isChunkLoaded(cx, cz))
                restore(w, cx, cz, Set.of(playerId), data.fakes.keySet());
            if (data.viewers.isEmpty()) iterator.remove();
        }
    }

    void resendAll() {
        for (Player p : Bukkit.getOnlinePlayers())
            for (long key : p.getSentChunkKeys())
                enqueue(p, p.getWorld(), (int) key, (int) (key >> 32));
    }

    void restoreAll() {
        chunks.forEach((id, data) -> {
            World w = Bukkit.getWorld(id.world);
            int cx = (int) id.key, cz = (int) (id.key >> 32);
            if (w != null && w.isChunkLoaded(cx, cz)) restore(w, cx, cz, data.viewers, data.fakes.keySet());
        });
        chunks.clear();
        queue.clear();
        pendingRequests.clear();
        verifyQueue.clear();
        pendingVerifications.clear();
        changeQueue.clear();
        pendingChanges.clear();
    }

    String stats() {
        int fakes = chunks.values().stream().mapToInt(d -> d.fakes.size()).sum();
        return "AntiESP: " + chunks.size() + " Chunks, " + fakes + " Fakes, Warteschlange "
                + queue.size() + ", Änderungen " + changeQueue.size();
    }

    private static int pack(Block block) {
        int localX = block.getX() & 15;
        int localZ = block.getZ() & 15;
        return ((block.getY() - block.getWorld().getMinHeight()) << 8)
                | (localZ << 4) | localX;
    }

    private static Block block(World w, int cx, int cz, int packed) {
        return w.getBlockAt((cx << 4) + (packed & 15), (packed >> 8) + w.getMinHeight(),
                (cz << 4) + ((packed >> 4) & 15));
    }

    private static boolean near(Player p, Block b, int r) {
        if (p.getGameMode() == GameMode.SPECTATOR) return false;
        Location l = p.getEyeLocation();
        return Math.abs(b.getX() - l.getBlockX()) <= r && Math.abs(b.getY() - l.getBlockY()) <= r
                && Math.abs(b.getZ() - l.getBlockZ()) <= r;
    }
}
