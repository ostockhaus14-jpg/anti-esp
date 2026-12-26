package de.antiesp;

import io.papermc.paper.math.Position;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Fakes existieren ausschliesslich clientseitig. Die echte Welt wird nie durch
 * die Fake-Block-Logik veraendert.
 */
final class FakeManager {
    private static final Set<String> FORBIDDEN = Set.of("BARRIER", "BEDROCK", "COMMAND_BLOCK",
            "CHAIN_COMMAND_BLOCK", "REPEATING_COMMAND_BLOCK", "STRUCTURE_BLOCK", "STRUCTURE_VOID",
            "JIGSAW", "LIGHT", "END_PORTAL_FRAME", "END_PORTAL", "NETHER_PORTAL", "END_GATEWAY",
            "REINFORCED_DEEPSLATE", "TRIAL_SPAWNER", "VAULT", "BUDDING_AMETHYST",
            "TEST_BLOCK", "TEST_INSTANCE_BLOCK", "PETRIFIED_OAK_SLAB");

    // Nur natuerlich wirkende Host-Bloecke werden ersetzt.
    private static final Set<Material> HOSTS = EnumSet.of(Material.STONE, Material.DEEPSLATE,
            Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.TUFF, Material.DIRT,
            Material.NETHERRACK, Material.BASALT, Material.BLACKSTONE, Material.END_STONE);

    private static final class ChunkData {
        final Map<Integer, BlockData> fakes = new HashMap<>();
        final Map<Integer, Integer> fakeIndices = new HashMap<>();
        final Map<Integer, Long> fingerprints = new HashMap<>();
        final Set<UUID> viewers = new HashSet<>();
        // BitSet-Indizes sind kompakt (0..Anzahl Fakes), nicht die grossen Weltkoordinaten.
        final Map<UUID, BitSet> revealed = new HashMap<>();
        final Set<UUID> bypassedViewers = new HashSet<>();
        int nextFakeIndex;
        boolean generated;

        int indexOf(int packedPosition) {
            return fakeIndices.computeIfAbsent(packedPosition, ignored -> nextFakeIndex++);
        }

        void removeFake(int packedPosition) {
            fingerprints.remove(packedPosition);
            Integer index = fakeIndices.remove(packedPosition);
            if (index == null) return;
            for (BitSet bits : revealed.values()) bits.clear(index);
        }
    }

    private record ChunkId(UUID world, long key) {}
    private record Request(UUID player, UUID world, int cx, int cz) {}
    private record Change(UUID world, int x, int y, int z) {}
    private record Settings(int cover, int clusters, int minY, int maxY,
                            int minClusterSize, int maxClusterSize,
                            WeightedPalette<Material> palette) {}
    private record PlayerPosition(UUID world, int x, int y, int z) {}
    private record BlockSnapshot(boolean occluding, long stateFingerprint) {}

    /** Fortschritt einer Welt-Aenderung bleibt erhalten, wenn das Tick-Budget endet. */
    private static final class ChangeTask {
        final Change change;
        final int radius;
        final int minChunkX;
        final int maxChunkX;
        final int minChunkZ;
        final int maxChunkZ;
        int chunkX;
        int chunkZ;
        int[] positions;
        int cursor;
        boolean rescanAfterGeneration;
        final List<Integer> hit = new ArrayList<>();

        ChangeTask(Change change, int radius) {
            this.change = change;
            this.radius = radius;
            this.minChunkX = (change.x - radius) >> 4;
            this.maxChunkX = (change.x + radius) >> 4;
            this.minChunkZ = (change.z - radius) >> 4;
            this.maxChunkZ = (change.z + radius) >> 4;
            this.chunkX = minChunkX;
            this.chunkZ = minChunkZ;
        }

        void nextChunk() {
            positions = null;
            cursor = 0;
            hit.clear();
            chunkZ++;
            if (chunkZ > maxChunkZ) {
                chunkZ = minChunkZ;
                chunkX++;
            }
        }

        boolean complete() {
            return chunkX > maxChunkX;
        }
    }
    private record ScheduledVerification(ChunkId id, long dueTick) {}

    private static final class Verification {
        final ChunkId id;
        final int[] positions;
        int cursor;
        int activePacked;
        int centerX;
        int centerY;
        int centerZ;
        int scanX;
        int scanY;
        int scanZ;
        boolean scanning;
        long fingerprint;

        Verification(ChunkId id, int[] positions) {
            this.id = id;
            this.positions = positions;
        }
    }

    /** Laeuft schrittweise, damit eine Chunk-Generierung keinen langen Tick blockiert. */
    private static final class GenerationTask {
        final ChunkId id;
        final int cx;
        final int cz;
        final Settings settings;
        final BitSet dead;
        final BitSet playerPlaced;
        final long chunkSeed;
        final Map<Long, BlockSnapshot> occlusionCache = new HashMap<>();

        int clusterIndex;
        SplittableRandom random;
        boolean clusterReady;
        int x;
        int z;
        int y;
        int top;
        int size;
        int attempt;

        boolean scanning;
        int candidateX;
        int candidateY;
        int candidateZ;
        Material candidateMaterial;
        int candidateFacing;
        int scanX;
        int scanY;
        int scanZ;
        int checkedBlocks;
        long scanFingerprint;

        GenerationTask(ChunkId id, int cx, int cz, Settings settings,
                       BitSet dead, BitSet playerPlaced, long chunkSeed) {
            this.id = id;
            this.cx = cx;
            this.cz = cz;
            this.settings = settings;
            this.dead = dead;
            this.playerPlaced = playerPlaced;
            this.chunkSeed = chunkSeed;
        }
    }

    private record TilePacket(Location location, BlockData blockData, TileState state) {}

    private final AntiEspPlugin plugin;
    // Legacy-Keys werden einmalig in kompakte Bitsets migriert.
    private final NamespacedKey legacyDeadKey;
    private final NamespacedKey legacyPlacedKey;
    private final NamespacedKey deadBitsKey;
    private final NamespacedKey placedBitsKey;

    private final Map<ChunkId, ChunkData> chunks = new HashMap<>();
    private final Map<UUID, Set<ChunkId>> viewedChunks = new HashMap<>();
    private final Map<UUID, Set<ChunkId>> bypassedChunks = new HashMap<>();
    private final Set<UUID> bypassScanComplete = new HashSet<>();
    private final Map<UUID, PlayerPosition> lastRevealPositions = new HashMap<>();
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final Set<Request> pendingRequests = new HashSet<>();
    private final Map<ChunkId, Integer> pendingByChunk = new HashMap<>();
    private final ArrayDeque<GenerationTask> generationQueue = new ArrayDeque<>();
    private final Map<ChunkId, GenerationTask> generationTasks = new HashMap<>();
    private final ArrayDeque<Verification> verifyQueue = new ArrayDeque<>();
    private final Set<ChunkId> pendingVerifications = new HashSet<>();
    private final PriorityQueue<ScheduledVerification> verifySchedule =
            new PriorityQueue<>(Comparator.comparingLong(ScheduledVerification::dueTick));
    private final ArrayDeque<ChangeTask> changeQueue = new ArrayDeque<>();
    private final Set<Change> pendingChanges = new HashSet<>();
    private final Map<World.Environment, Settings> settings = new EnumMap<>(World.Environment.class);

    private long secret;
    private long budgetNanos;
    private long ticks;
    private int revealDistance;
    private int buildDistance;
    private boolean revealOnInteraction;
    private int verifyPerTick;
    private int verifyIntervalTicks;
    private int revealIntervalTicks;
    private long generationSliceNanos;
    private long verificationSliceNanos;

    FakeManager(AntiEspPlugin plugin) {
        this.plugin = plugin;
        this.legacyDeadKey = new NamespacedKey(plugin, "dead");
        this.legacyPlacedKey = new NamespacedKey(plugin, "placed");
        this.deadBitsKey = new NamespacedKey(plugin, "dead_bits");
        this.placedBitsKey = new NamespacedKey(plugin, "placed_bits");
        loadSettings();
    }

    void loadSettings() {
        var c = plugin.getConfig();
        secret = c.getLong("secret");

        revealDistance = bounded("reveal-distance", c.getInt("reveal-distance", 6), 1, 32);
        buildDistance = bounded("build-distance", c.getInt("build-distance", 6), 1, 32);
        revealOnInteraction = c.getBoolean("reveal-on-interaction", true);

        double millis = c.getDouble("performance.max-millis-per-tick", 2.0);
        if (!Double.isFinite(millis)) millis = 2.0;
        millis = Math.max(0.1, Math.min(10.0, millis));
        budgetNanos = (long) (millis * 1_000_000L);

        int generationMicros = bounded("performance.generation-task-micros-per-tick",
                c.getInt("performance.generation-task-micros-per-tick", 400), 50, 1000);
        int verificationMicros = bounded("performance.verification-task-micros-per-tick",
                c.getInt("performance.verification-task-micros-per-tick", 300), 50, 1000);
        generationSliceNanos = generationMicros * 1_000L;
        verificationSliceNanos = verificationMicros * 1_000L;

        verifyPerTick = bounded("performance.verify-chunks-per-tick",
                c.getInt("performance.verify-chunks-per-tick", 1), 0, 8);
        verifyIntervalTicks = bounded("performance.verify-interval-ticks",
                c.getInt("performance.verify-interval-ticks", 200), 20, 1200);
        revealIntervalTicks = bounded("performance.player-reveal-interval-ticks",
                c.getInt("performance.player-reveal-interval-ticks", 5), 1, 100);

        List<Material> configuredBlocks = readConfiguredBlocks(c);
        settings.clear();
        for (World.Environment env : World.Environment.values()) {
            String path = "worlds." + env.name().toLowerCase(Locale.ROOT) + ".";
            if (!c.getBoolean(path + "enabled", false)) continue;

            int minimumCover = env == World.Environment.NETHER ? 4 : 3;
            int cover = bounded(path + "cover", c.getInt(path + "cover", minimumCover),
                    minimumCover, 8);
            int clusters = bounded(path + "clusters", c.getInt(path + "clusters", 24), 0, 48);
            int minY = bounded(path + "min-y", c.getInt(path + "min-y", -9999), -9999, 1024);
            int maxY = bounded(path + "max-y", c.getInt(path + "max-y", -9999), -9999, 1024);
            int minClusterSize = bounded(path + "cluster-size-min",
                    c.getInt(path + "cluster-size-min", 1), 1, 4);
            int maxClusterSize = bounded(path + "cluster-size-max",
                    c.getInt(path + "cluster-size-max", 4), minClusterSize, 4);
            WeightedPalette<Material> weightedPalette = buildPalette(c, path, configuredBlocks);
            settings.put(env, new Settings(cover, clusters, minY, maxY,
                    minClusterSize, maxClusterSize, weightedPalette));
        }
    }

    private List<Material> readConfiguredBlocks(
            org.bukkit.configuration.file.FileConfiguration config) {
        List<Material> materials = new ArrayList<>();
        Set<Material> seen = EnumSet.noneOf(Material.class);
        for (String name : config.getStringList("blocks")) {
            Material material = Material.matchMaterial(name);
            if (material == null || !material.isBlock() || !material.isItem()
                    || FORBIDDEN.contains(material.name())) {
                plugin.getLogger().warning("Block ignoriert: " + name);
                continue;
            }
            if (!seen.add(material)) {
                plugin.getLogger().warning("Doppelter Blockeintrag ignoriert: " + material.name());
                continue;
            }
            materials.add(material);
        }
        return materials;
    }

    private WeightedPalette<Material> buildPalette(
            org.bukkit.configuration.file.FileConfiguration config,
            String worldPath, List<Material> materials) {
        WeightedPalette<Material> result = new WeightedPalette<>();
        for (Material material : materials) {
            String worldWeightPath = worldPath + "block-weights." + material.name();
            String globalWeightPath = "block-weights." + material.name();
            int weight = config.contains(worldWeightPath)
                    ? config.getInt(worldWeightPath, 1)
                    : config.getInt(globalWeightPath, 1);
            weight = bounded(worldWeightPath, weight, 0, 100);
            result.add(material, weight);
        }
        if (result.isEmpty()) {
            plugin.getLogger().warning("Keine Fake-Bloecke fuer " + worldPath
                    + " konfiguriert; dort werden keine Fakes erzeugt.");
        }
        return result;
    }

    private int bounded(String path, int value, int min, int max) {
        int result = Math.max(min, Math.min(max, value));
        if (result != value) {
            plugin.getLogger().warning(path + " wurde auf " + result
                    + " begrenzt (erlaubt: " + min + " bis " + max + ").");
        }
        return result;
    }

    // ---------- Ablauf pro Tick ----------

    void tick() {
        ticks++;
        long deadline = System.nanoTime() + budgetNanos;

        processChanges(deadline);

        if (ticks % revealIntervalTicks == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (System.nanoTime() >= deadline) break;
                revealAround(player, deadline);
            }
        }

        while (!queue.isEmpty() && System.nanoTime() < deadline) {
            Request request = queue.poll();
            pendingRequests.remove(request);
            decrementPending(request);
            send(request);
        }

        processGenerations(deadline);
        scheduleDueVerifications();
        verifyNext(deadline);
    }

    void enqueue(Player player, World world, int cx, int cz) {
        if (!settings.containsKey(world.getEnvironment())) return;

        Request request = new Request(player.getUniqueId(), world.getUID(), cx, cz);
        if (pendingRequests.add(request)) {
            queue.add(request);
            ChunkId id = new ChunkId(world.getUID(), Chunk.getChunkKey(cx, cz));
            pendingByChunk.merge(id, 1, Integer::sum);
        }
    }

    private void send(Request request) {
        Player player = Bukkit.getPlayer(request.player);
        World world = Bukkit.getWorld(request.world);
        long chunkKey = Chunk.getChunkKey(request.cx, request.cz);

        if (player == null || world == null || !player.getWorld().equals(world)
                || !player.isChunkSent(chunkKey) || !world.isChunkLoaded(request.cx, request.cz)) return;

        Settings settingsForWorld = settings.get(world.getEnvironment());
        if (settingsForWorld == null) return;

        ChunkId id = new ChunkId(request.world, chunkKey);
        ChunkData data = chunks.computeIfAbsent(id, ignored -> new ChunkData());
        trackViewer(request.player, id, data);

        if (player.hasPermission("antiesp.bypass")) {
            markBypassed(request.player, id, data);
            return;
        }

        // A non-bypass chunk request also proves that the permission was
        // revoked, even if it is re-granted before the periodic player scan.
        bypassScanComplete.remove(request.player);
        unmarkBypassed(request.player, id, data);
        if (!data.generated) {
            scheduleGeneration(id, world, request.cx, request.cz, settingsForWorld, data);
            return;
        }

        sendFakeStates(player, world, request.cx, request.cz, data);
    }

    private void scheduleGeneration(ChunkId id, World world, int cx, int cz,
                                    Settings settingsForWorld, ChunkData data) {
        if (data.generated || generationTasks.containsKey(id)) return;
        GenerationTask task = createGenerationTask(id, world, cx, cz, settingsForWorld);
        generationTasks.put(id, task);
        generationQueue.add(task);
    }

    private GenerationTask createGenerationTask(ChunkId id, World world, int cx, int cz,
                                                Settings settingsForWorld) {
        Chunk chunk = world.getChunkAt(cx, cz);
        BitSet dead = readBits(chunk, deadBitsKey, legacyDeadKey);
        BitSet playerPlaced = readBits(chunk, placedBitsKey, legacyPlacedKey);

        long chunkSeed = secret ^ world.getUID().getMostSignificantBits()
                ^ (Chunk.getChunkKey(cx, cz) * 0x9E3779B97F4A7C15L);
        return new GenerationTask(id, cx, cz, settingsForWorld, dead, playerPlaced, chunkSeed);
    }

    /**
     * Chunk-Erzeugung wird ueber mehrere Ticks verteilt. Auch die groesste
     * Cover-Pruefung wird blockweise fortgesetzt und kann den Tick nicht mehr
     * durch einen einzigen grossen Schleifendurchlauf festhalten.
     */
    private void processGenerations(long deadline) {
        int tasksThisTick = generationQueue.size();
        long sliceNanos = Math.min(generationSliceNanos,
                Math.max(50_000L, budgetNanos / 4L));

        while (tasksThisTick-- > 0 && !generationQueue.isEmpty()
                && System.nanoTime() < deadline) {
            GenerationTask task = generationQueue.poll();
            ChunkData data = chunks.get(task.id);
            World world = Bukkit.getWorld(task.id.world);

            if (data == null || data.viewers.isEmpty() || world == null
                    || !world.isChunkLoaded(task.cx, task.cz)) {
                generationTasks.remove(task.id);
                if (data != null && data.viewers.isEmpty()) chunks.remove(task.id);
                continue;
            }

            long taskDeadline = Math.min(deadline, System.nanoTime() + sliceNanos);
            boolean complete = advanceGeneration(task, data, world, taskDeadline);
            if (!complete) {
                generationQueue.addLast(task);
                continue;
            }

            generationTasks.remove(task.id);
            data.generated = true;

            if (!data.fakes.isEmpty()) {
                // Validate once immediately after generation, then use the configured interval.
                scheduleVerification(task.id, ticks + 1);
                for (UUID viewerId : new ArrayList<>(data.viewers)) {
                    Player viewer = Bukkit.getPlayer(viewerId);
                    if (viewer != null && viewer.getWorld().equals(world)
                            && viewer.isChunkSent(Chunk.getChunkKey(task.cx, task.cz))) {
                        sendFakeStates(viewer, world, task.cx, task.cz, data);
                    }
                }
            }
        }
    }

    /**
     * Gibt true zurueck, sobald alle Cluster dieses Chunks fertig sind.
     * Der aktuelle Kandidat und seine 3D-Cover-Pruefung bleiben zwischen
     * Ticks erhalten.
     */
    private boolean advanceGeneration(GenerationTask task, ChunkData data,
                                      World world, long deadline) {
        if (task.settings.palette.isEmpty() || task.settings.clusters <= 0) return true;

        int radius = task.settings.cover;
        int minY = world.getMinHeight();

        while (System.nanoTime() < deadline) {
            if (task.scanning) {
                int bx = task.candidateX + task.scanX;
                int by = task.candidateY + task.scanY;
                int bz = task.candidateZ + task.scanZ;

                // Neighbor chunks can unload while a candidate is paused between ticks.
                if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
                    task.scanning = false;
                    continue;
                }

                long blockKey = coordinateKey(bx, by, bz);
                BlockSnapshot snapshot = task.occlusionCache.get(blockKey);
                if (snapshot == null) {
                    Block block = world.getBlockAt(bx, by, bz);
                    BlockData blockData = block.getBlockData();
                    snapshot = new BlockSnapshot(block.getType().isOccluding(),
                            BlockFingerprint.stateFingerprint(block.getType().ordinal(),
                                    blockData.getAsString()));
                    // Keep the cache bounded to avoid memory growth on large cover settings.
                    if (task.occlusionCache.size() < 8192) {
                        task.occlusionCache.put(blockKey, snapshot);
                    }
                }
                if (!snapshot.occluding()) {
                    task.scanning = false;
                    continue;
                }
                task.scanFingerprint = BlockFingerprint.append(task.scanFingerprint,
                        snapshot.stateFingerprint());

                task.checkedBlocks++;
                task.scanZ++;
                if (task.scanZ > radius) {
                    task.scanZ = -radius;
                    task.scanY++;
                    if (task.scanY > radius) {
                        task.scanY = -radius;
                        task.scanX++;
                    }
                }

                if (task.scanX > radius) {
                    if (!HOSTS.contains(world.getBlockAt(task.candidateX, task.candidateY,
                            task.candidateZ).getType())) {
                        task.scanning = false;
                        continue;
                    }
                    BlockData blockData = task.candidateMaterial.createBlockData();
                    if (blockData instanceof Directional directional) {
                        BlockFace face = new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH,
                                BlockFace.EAST, BlockFace.WEST}[task.candidateFacing];
                        if (directional.getFaces().contains(face)) directional.setFacing(face);
                    }

                    int packed = PositionBits.pack(task.candidateX & 15,
                            task.candidateY - minY, task.candidateZ & 15);
                    if (!data.fakes.containsKey(packed)) {
                        data.fakes.put(packed, blockData);
                        data.indexOf(packed);
                        data.fingerprints.put(packed, task.scanFingerprint);
                    }
                    task.scanning = false;
                }

                if ((task.checkedBlocks & 31) == 0 && System.nanoTime() >= deadline) return false;
                continue;
            }

            if (!task.clusterReady) {
                if (task.clusterIndex >= task.settings.clusters) return true;

                int cluster = task.clusterIndex++;
                task.random = new SplittableRandom(
                        task.chunkSeed + cluster * 0x632BE59BD9B4E019L);
                task.x = task.random.nextInt(16);
                task.z = task.random.nextInt(16);
                int surfaceY = world.getHighestBlockYAt((task.cx << 4) + task.x,
                        (task.cz << 4) + task.z);
                HeightRange range = HeightRange.resolve(world.getMinHeight(),
                        world.getMaxHeight(), surfaceY, radius,
                        task.settings.minY, task.settings.maxY);
                if (range == null) continue;

                task.y = task.random.nextInt(range.minInclusive(), range.maxExclusive());
                task.size = task.random.nextInt(task.settings.minClusterSize,
                        task.settings.maxClusterSize + 1);
                task.attempt = 0;
                task.clusterReady = true;
            }

            if (task.attempt >= task.size || task.x > 15) {
                task.clusterReady = false;
                continue;
            }

            // Random-Aufrufe bleiben in derselben Reihenfolge wie in Version 1.0.
            Material fakeMaterial = task.settings.palette.choose(task.random);
            int facing = task.random.nextInt(4);
            int localX = task.x++;
            task.attempt++;

            int worldX = (task.cx << 4) + localX;
            int worldZ = (task.cz << 4) + task.z;
            int packed = PositionBits.pack(localX, task.y - minY, task.z);

            if (task.dead.get(packed) || task.playerPlaced.get(packed)
                    || !HOSTS.contains(world.getBlockAt(worldX, task.y, worldZ).getType())
                    || task.y - radius < minY || task.y + radius >= world.getMaxHeight()
                    || !scanAreaLoaded(world, worldX, task.y, worldZ, radius)) {
                continue;
            }

            task.candidateX = worldX;
            task.candidateY = task.y;
            task.candidateZ = worldZ;
            task.candidateMaterial = fakeMaterial;
            task.candidateFacing = facing;
            task.scanX = -radius;
            task.scanY = -radius;
            task.scanZ = -radius;
            task.scanning = true;
            task.checkedBlocks = 0;
            task.scanFingerprint = BlockFingerprint.OFFSET_BASIS;
        }

        return false;
    }

    private boolean scanAreaLoaded(World world, int x, int y, int z, int radius) {
        if (y - radius < world.getMinHeight() || y + radius >= world.getMaxHeight()) return false;

        for (int cx = (x - radius) >> 4; cx <= (x + radius) >> 4; cx++) {
            for (int cz = (z - radius) >> 4; cz <= (z + radius) >> 4; cz++) {
                if (!world.isChunkLoaded(cx, cz)) return false;
            }
        }
        return true;
    }

    private void sendFakeStates(Player player, World world, int cx, int cz, ChunkData data) {
        // Permissions may change while a chunk is being generated. Never send
        // a delayed fake-block packet to a player who currently has bypass.
        UUID playerId = player.getUniqueId();
        ChunkId id = new ChunkId(world.getUID(), Chunk.getChunkKey(cx, cz));
        if (player.hasPermission("antiesp.bypass")) {
            markBypassed(playerId, id, data);
            return;
        }
        bypassScanComplete.remove(playerId);
        unmarkBypassed(playerId, id, data);

        BitSet revealed = data.revealed.computeIfAbsent(playerId, ignored -> new BitSet());
        Location eye = player.getEyeLocation();
        int playerX = eye.getBlockX();
        int playerY = eye.getBlockY();
        int playerZ = eye.getBlockZ();
        boolean spectator = player.getGameMode() == GameMode.SPECTATOR;

        Map<Position, BlockData> outgoing = new HashMap<>();
        List<TilePacket> tilePackets = new ArrayList<>();

        for (Map.Entry<Integer, BlockData> entry : data.fakes.entrySet()) {
            int packed = entry.getKey();
            int fakeIndex = data.indexOf(packed);
            if (revealed.get(fakeIndex)) continue;

            int x = (cx << 4) + PositionBits.localX(packed);
            int y = PositionBits.yOffset(packed) + world.getMinHeight();
            int z = (cz << 4) + PositionBits.localZ(packed);

            if (!spectator && near(playerX, playerY, playerZ, x, y, z, revealDistance)) {
                // Spieler war beim Chunk-Senden bereits nah genug: keinen Fake setzen.
                revealed.set(fakeIndex);
                continue;
            }

            BlockData fakeData = entry.getValue();
            Location location = new Location(world, x, y, z);
            if (fakeData.createBlockState() instanceof TileState tileState) {
                tilePackets.add(new TilePacket(location, fakeData, tileState));
            } else {
                outgoing.put(Position.block(x, y, z), fakeData);
            }
        }

        sendBlockChanges(player, outgoing, tilePackets);
    }

    private void sendBlockChanges(Player player, Map<Position, BlockData> blockChanges,
                                  List<TilePacket> tilePackets) {
        if (!blockChanges.isEmpty()) player.sendMultiBlockChange(blockChanges);

        // Paper verlangt fuer Tile-Entities zunaechst den Blockzustand und danach
        // das TileState-Paket. Dies ist rein clientseitig und aendert keine Welt.
        for (TilePacket tilePacket : tilePackets) {
            player.sendBlockChange(tilePacket.location(), tilePacket.blockData());
            player.sendBlockUpdate(tilePacket.location(), tilePacket.state());
        }
    }


    /**
     * Korrigiert einen Fake sofort fuer den Spieler, der ihn anklickt oder abbaut.
     * Dadurch bleibt nach einer Probeaktion kein veralteter Ghost-Block-Zustand stehen.
     */
    void revealOnInteraction(Player player, Block block) {
        if (!revealOnInteraction || player == null || block == null
                || player.hasPermission("antiesp.bypass")) return;

        World world = block.getWorld();
        if (!settings.containsKey(world.getEnvironment())
                || !player.getWorld().equals(world)) return;

        Chunk chunk = block.getChunk();
        long chunkKey = chunk.getChunkKey();
        if (!player.isChunkSent(chunkKey)) return;

        ChunkId id = new ChunkId(world.getUID(), chunkKey);
        ChunkData data = chunks.get(id);
        UUID playerId = player.getUniqueId();
        if (data == null || !data.viewers.contains(playerId)) return;

        int packed = pack(block);
        if (!data.fakes.containsKey(packed)) return;

        int fakeIndex = data.indexOf(packed);
        BitSet revealed = data.revealed.computeIfAbsent(playerId, ignored -> new BitSet());
        if (revealed.get(fakeIndex)) return;
        revealed.set(fakeIndex);

        BlockData realData = block.getBlockData();
        Location location = block.getLocation();
        Map<Position, BlockData> realBlocks = new HashMap<>(1);
        List<TilePacket> tilePackets = new ArrayList<>(1);
        if (block.getState(false) instanceof TileState tileState) {
            tilePackets.add(new TilePacket(location, realData, tileState));
        } else {
            realBlocks.put(Position.block(block.getX(), block.getY(), block.getZ()), realData);
        }
        sendBlockChanges(player, realBlocks, tilePackets);
    }

    // ---------- Spieler- und Welt-Entdeckung ----------

    void placed(Block block) {
        if (settings.containsKey(block.getWorld().getEnvironment()) && HOSTS.contains(block.getType())) {
            Chunk chunk = block.getChunk();
            BitSet placed = readBits(chunk, placedBitsKey, legacyPlacedKey);
            int packed = pack(block);
            if (!placed.get(packed)) {
                placed.set(packed);
                writeBits(chunk.getPersistentDataContainer(), placedBitsKey, placed);
            }
            GenerationTask task = generationTasks.get(new ChunkId(block.getWorld().getUID(),
                    chunk.getChunkKey()));
            if (task != null) task.playerPlaced.set(packed);
        }
        changed(block);
    }

    void unplaced(Block block) {
        if (!settings.containsKey(block.getWorld().getEnvironment())) return;

        Chunk chunk = block.getChunk();
        BitSet placed = readBits(chunk, placedBitsKey, legacyPlacedKey);
        int packed = pack(block);
        if (placed.get(packed)) {
            placed.clear(packed);
            writeBits(chunk.getPersistentDataContainer(), placedBitsKey, placed);
        }
        GenerationTask task = generationTasks.get(new ChunkId(block.getWorld().getUID(),
                chunk.getChunkKey()));
        if (task != null) task.playerPlaced.clear(packed);
    }

    void pistonMoved(List<Block> movedBlocks, BlockFace direction) {
        List<Block> moved = List.copyOf(movedBlocks);
        if (moved.isEmpty()) return;

        // Invalidiere moeglicherweise gerade gepruefte Kandidaten sofort.
        for (Block source : moved) {
            changed(source);
            changed(source.getRelative(direction));
        }

        // Das Event wird vor der finalen Welt-Aenderung ausgeloest. Daher erst
        // einen Tick spaeter die tatsaechlichen Quell- und Zielbloecke markieren.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            // Clear every source first. A destination can also be another source
            // in the same piston line, so interleaving clear/set would erase markers.
            for (Block source : moved) {
                World world = source.getWorld();
                if (world.isChunkLoaded(source.getX() >> 4, source.getZ() >> 4)) {
                    unplaced(source);
                    changed(source);
                }
            }
            // Only after all source markers are cleared, mark the final destinations.
            for (Block source : moved) {
                World world = source.getWorld();
                Block destination = source.getRelative(direction);
                if (world.isChunkLoaded(destination.getX() >> 4, destination.getZ() >> 4)) {
                    placed(destination);
                    changed(destination);
                }
            }
        });
    }

    void refreshPlacementAfterUpdate(Block block) {
        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return;
            Block current = world.getBlockAt(x, y, z);
            if (HOSTS.contains(current.getType())) {
                placed(current);
            } else {
                unplaced(current);
                changed(current);
            }
        });
    }

    void changed(Block block) {
        if (!settings.containsKey(block.getWorld().getEnvironment())) return;

        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        invalidateGenerationCandidates(world, x, y, z);

        Change change = new Change(world.getUID(), x, y, z);
        if (pendingChanges.add(change)) {
            Settings current = settings.get(world.getEnvironment());
            if (current != null) {
                changeQueue.add(new ChangeTask(change, Math.max(current.cover, buildDistance)));
            }
        }
    }

    private void invalidateGenerationCandidates(World world, int x, int y, int z) {
        int radius = 8; // maximum configured cover depth
        int minChunkX = (x - radius) >> 4;
        int maxChunkX = (x + radius) >> 4;
        int minChunkZ = (z - radius) >> 4;
        int maxChunkZ = (z + radius) >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                GenerationTask task = generationTasks.get(
                        new ChunkId(world.getUID(), Chunk.getChunkKey(cx, cz)));
                if (task == null) continue;
                task.occlusionCache.remove(coordinateKey(x, y, z));

                if (task.scanning && near(x, y, z, task.candidateX, task.candidateY,
                        task.candidateZ, task.settings.cover)) {
                    // A scan may span several ticks; reject it if any scanned area changed.
                    task.scanning = false;
                }
            }
        }
    }

    private void processChanges(long deadline) {
        int tasksThisTick = changeQueue.size();
        while (tasksThisTick-- > 0 && !changeQueue.isEmpty()
                && System.nanoTime() < deadline) {
            ChangeTask task = changeQueue.peek();
            World world = Bukkit.getWorld(task.change.world);

            if (world == null || advanceChange(task, world, deadline)) {
                changeQueue.poll();
                pendingChanges.remove(task.change);
            } else {
                // Do not repeatedly restart one large change scan in this tick.
                changeQueue.poll();
                changeQueue.addLast(task);
            }
        }
    }

    private boolean advanceChange(ChangeTask task, World world, long deadline) {
        while (!task.complete() && System.nanoTime() < deadline) {
            ChunkId id = new ChunkId(world.getUID(),
                    Chunk.getChunkKey(task.chunkX, task.chunkZ));

            // A chunk that is still being generated must be scanned after generation
            // finishes, otherwise later fake candidates could escape this change.
            GenerationTask generation = generationTasks.get(id);
            boolean pendingRequest = hasPendingRequest(id);
            if (task.positions == null && (generation != null || pendingRequest)) {
                return false;
            }
            if (task.positions != null && (generation != null || pendingRequest)) {
                // A request can start generation after this task took its snapshot.
                // Remember that fact even if generation finishes before this scan does.
                task.rescanAfterGeneration = true;
            }

            ChunkData data = chunks.get(id);
            if (task.positions != null && (data == null
                    || !world.isChunkLoaded(task.chunkX, task.chunkZ))) {
                task.nextChunk();
                continue;
            }

            if (task.positions == null) {
                if (!world.isChunkLoaded(task.chunkX, task.chunkZ)
                        || data == null || data.fakes.isEmpty()) {
                    task.nextChunk();
                    continue;
                }
                task.positions = data.fakes.keySet().stream().mapToInt(Integer::intValue).toArray();
                if (task.positions.length == 0) {
                    task.nextChunk();
                    continue;
                }
            }

            while (task.cursor < task.positions.length && System.nanoTime() < deadline) {
                int packed = task.positions[task.cursor++];
                if (!data.fakes.containsKey(packed)) continue;

                int x = (task.chunkX << 4) + PositionBits.localX(packed);
                int y = PositionBits.yOffset(packed) + world.getMinHeight();
                int z = (task.chunkZ << 4) + PositionBits.localZ(packed);
                if (near(task.change.x, task.change.y, task.change.z,
                        x, y, z, task.radius)) {
                    task.hit.add(packed);
                }
            }

            if (task.cursor < task.positions.length) {
                if (!task.hit.isEmpty()) kill(world, task.chunkX, task.chunkZ, data, task.hit);
                task.hit.clear();
                return false;
            }

            if (!task.hit.isEmpty()) kill(world, task.chunkX, task.chunkZ, data, task.hit);

            // If generation began while this chunk was being scanned, take a fresh
            // snapshot after it completes rather than missing its newly added fakes.
            if (task.rescanAfterGeneration || generationTasks.containsKey(id)
                    || hasPendingRequest(id)) {
                task.positions = null;
                task.cursor = 0;
                task.hit.clear();
                task.rescanAfterGeneration = false;
                return false;
            }

            task.nextChunk();
        }

        return task.complete();
    }

    private boolean hasPendingRequest(ChunkId id) {
        return pendingByChunk.getOrDefault(id, 0) > 0;
    }

    private void decrementPending(Request request) {
        ChunkId id = new ChunkId(request.world, Chunk.getChunkKey(request.cx, request.cz));
        Integer count = pendingByChunk.get(id);
        if (count == null) return;
        if (count <= 1) pendingByChunk.remove(id);
        else pendingByChunk.put(id, count - 1);
    }

    private void revealAround(Player player, long deadline) {
        UUID playerId = player.getUniqueId();
        if (player.hasPermission("antiesp.bypass")) {
            lastRevealPositions.remove(playerId);
            restoreForPlayer(player, deadline);
            return;
        }

        // A permission revocation invalidates the one-time bypass scan. Any old
        // bypassed chunks are restored by the reverse index below.
        bypassScanComplete.remove(playerId);

        if (!settings.containsKey(player.getWorld().getEnvironment())) {
            lastRevealPositions.remove(playerId);
            return;
        }

        // Refresh bypassed chunks before the spectator check. A staff player can
        // lose bypass while in spectator mode and must regain the configured view.
        refreshAfterBypass(player, deadline);

        if (player.getGameMode() == GameMode.SPECTATOR) {
            lastRevealPositions.remove(playerId);
            return;
        }

        World world = player.getWorld();
        Location eye = player.getEyeLocation();
        int x = eye.getBlockX();
        int y = eye.getBlockY();
        int z = eye.getBlockZ();

        PlayerPosition current = new PlayerPosition(world.getUID(), x, y, z);
        PlayerPosition previous = lastRevealPositions.get(playerId);
        if (current.equals(previous)) return;

        int minChunkX = (x - revealDistance) >> 4;
        int maxChunkX = (x + revealDistance) >> 4;
        int minChunkZ = (z - revealDistance) >> 4;
        int maxChunkZ = (z + revealDistance) >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (System.nanoTime() >= deadline) return;

                ChunkData data = chunks.get(new ChunkId(world.getUID(), Chunk.getChunkKey(cx, cz)));
                if (data == null || !data.viewers.contains(playerId)
                        || !world.isChunkLoaded(cx, cz)) continue;

                BitSet revealed = data.revealed.computeIfAbsent(playerId, ignored -> new BitSet());
                Map<Position, BlockData> realBlocks = new HashMap<>();
                List<TilePacket> tilePackets = new ArrayList<>();
                boolean chunkComplete = true;

                for (int packed : data.fakes.keySet()) {
                    if (System.nanoTime() >= deadline) {
                        chunkComplete = false;
                        break;
                    }
                    int fakeIndex = data.indexOf(packed);
                    if (revealed.get(fakeIndex)) continue;

                    int bx = (cx << 4) + PositionBits.localX(packed);
                    int by = PositionBits.yOffset(packed) + world.getMinHeight();
                    int bz = (cz << 4) + PositionBits.localZ(packed);
                    if (!near(x, y, z, bx, by, bz, revealDistance)) continue;

                    revealed.set(fakeIndex);
                    Block block = world.getBlockAt(bx, by, bz);
                    BlockData realData = block.getBlockData();
                    Location location = new Location(world, bx, by, bz);
                    if (block.getState(false) instanceof TileState tileState) {
                        tilePackets.add(new TilePacket(location, realData, tileState));
                    } else {
                        realBlocks.put(Position.block(bx, by, bz), realData);
                    }
                }

                sendBlockChanges(player, realBlocks, tilePackets);
                if (!chunkComplete) return;
            }
        }

        // Record only after the whole scan completes. An interrupted scan is retried
        // next tick, while already revealed positions are skipped through their BitSets.
        lastRevealPositions.put(playerId, current);
    }

    /** Entfernt einen global ungueltigen Fake und stellt den echten Block wieder her. */
    private void kill(World world, int cx, int cz, ChunkData data, List<Integer> positions) {
        BitSet dead = readBits(world.getChunkAt(cx, cz), deadBitsKey, legacyDeadKey);
        List<Integer> removed = new ArrayList<>();

        GenerationTask generationTask = generationTasks.get(
                new ChunkId(world.getUID(), Chunk.getChunkKey(cx, cz)));
        for (int packed : positions) {
            if (data.fakes.remove(packed) != null) {
                dead.set(packed);
                if (generationTask != null) generationTask.dead.set(packed);
                removed.add(packed);
                data.removeFake(packed);
            }
        }

        if (removed.isEmpty()) return;
        writeBits(world.getChunkAt(cx, cz).getPersistentDataContainer(), deadBitsKey, dead);
        restore(world, cx, cz, data.viewers, removed);
    }

    private void restore(World world, int cx, int cz, Set<UUID> viewers,
                         Collection<Integer> positions) {
        Map<Position, BlockData> realBlocks = new HashMap<>();
        List<TilePacket> tilePackets = new ArrayList<>();
        for (int packed : positions) {
            int x = (cx << 4) + PositionBits.localX(packed);
            int y = PositionBits.yOffset(packed) + world.getMinHeight();
            int z = (cz << 4) + PositionBits.localZ(packed);
            Block block = world.getBlockAt(x, y, z);
            BlockData realData = block.getBlockData();
            Location location = new Location(world, x, y, z);

            if (block.getState(false) instanceof TileState tileState) {
                tilePackets.add(new TilePacket(location, realData, tileState));
            } else {
                realBlocks.put(Position.block(x, y, z), realData);
            }
        }

        if (realBlocks.isEmpty() && tilePackets.isEmpty()) return;
        for (UUID id : viewers) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.getWorld().equals(world)) {
                sendBlockChanges(player, realBlocks, tilePackets);
            }
        }
    }

    private void restoreForPlayer(Player player, long deadline) {
        UUID playerId = player.getUniqueId();
        if (bypassScanComplete.contains(playerId)) return;
        World currentWorld = player.getWorld();

        // Nur tatsaechlich an diesen Client gesendete Chunks durchsuchen.
        // Das verhindert einen Scan ueber alle gecachten Welt-Chunks fuer Admins.
        for (long key : player.getSentChunkKeys()) {
            if (System.nanoTime() >= deadline) return;

            ChunkId id = new ChunkId(currentWorld.getUID(), key);
            ChunkData data = chunks.get(id);
            if (data == null || !data.viewers.contains(playerId)
                    || data.bypassedViewers.contains(playerId)) continue;

            int cx = (int) key;
            int cz = (int) (key >> 32);
            if (!currentWorld.isChunkLoaded(cx, cz)) continue;

            BitSet revealed = data.revealed.computeIfAbsent(playerId, ignored -> new BitSet());
            Map<Position, BlockData> realBlocks = new HashMap<>();
            List<TilePacket> tilePackets = new ArrayList<>();
            boolean chunkComplete = true;

            for (int packed : data.fakes.keySet()) {
                if (System.nanoTime() >= deadline) {
                    chunkComplete = false;
                    break;
                }

                int fakeIndex = data.indexOf(packed);
                if (revealed.get(fakeIndex)) continue;
                revealed.set(fakeIndex);

                int x = (cx << 4) + PositionBits.localX(packed);
                int y = PositionBits.yOffset(packed) + currentWorld.getMinHeight();
                int z = (cz << 4) + PositionBits.localZ(packed);
                Block block = currentWorld.getBlockAt(x, y, z);
                BlockData realData = block.getBlockData();
                Location location = new Location(currentWorld, x, y, z);

                if (block.getState(false) instanceof TileState tileState) {
                    tilePackets.add(new TilePacket(location, realData, tileState));
                } else {
                    realBlocks.put(Position.block(x, y, z), realData);
                }
            }

            sendBlockChanges(player, realBlocks, tilePackets);
            if (!chunkComplete) return;

            // Mark it only after every fake in this chunk was restored. On an
            // interrupted pass, the revealed BitSet lets the next tick resume.
            markBypassed(playerId, id, data);
        }

        // New chunks are registered in send() as they load, so a complete scan
        // only needs to run once until the permission is revoked again.
        bypassScanComplete.add(playerId);
    }

    private void refreshAfterBypass(Player player, long deadline) {
        UUID playerId = player.getUniqueId();
        Set<ChunkId> tracked = bypassedChunks.get(playerId);
        if (tracked == null || tracked.isEmpty()) return;

        World world = player.getWorld();
        Iterator<ChunkId> iterator = tracked.iterator();
        while (iterator.hasNext() && System.nanoTime() < deadline) {
            ChunkId id = iterator.next();
            if (!id.world.equals(world.getUID())) continue;

            ChunkData data = chunks.get(id);
            if (data == null || !data.viewers.contains(playerId)
                    || !player.isChunkSent(id.key)
                    || !world.isChunkLoaded((int) id.key, (int) (id.key >> 32))) {
                if (data != null) data.bypassedViewers.remove(playerId);
                iterator.remove();
                continue;
            }

            data.bypassedViewers.remove(playerId);
            data.revealed.remove(playerId);
            iterator.remove();

            int cx = (int) id.key;
            int cz = (int) (id.key >> 32);
            Settings current = settings.get(world.getEnvironment());
            if (current == null) continue;
            if (!data.generated) {
                scheduleGeneration(id, world, cx, cz, current, data);
            } else {
                sendFakeStates(player, world, cx, cz, data);
            }
        }

        if (tracked.isEmpty()) bypassedChunks.remove(playerId);
    }

    private void markBypassed(UUID playerId, ChunkId id, ChunkData data) {
        data.bypassedViewers.add(playerId);
        bypassedChunks.computeIfAbsent(playerId, ignored -> new HashSet<>()).add(id);
    }

    private void unmarkBypassed(UUID playerId, ChunkId id, ChunkData data) {
        data.bypassedViewers.remove(playerId);
        removeBypassedIndex(playerId, id);
    }

    private void removeBypassedIndex(UUID playerId, ChunkId id) {
        Set<ChunkId> tracked = bypassedChunks.get(playerId);
        if (tracked == null) return;
        tracked.remove(id);
        if (tracked.isEmpty()) bypassedChunks.remove(playerId);
    }

    private void removeBypassedChunk(UUID playerId, ChunkId id, ChunkData data) {
        unmarkBypassed(playerId, id, data);
    }

    // ---------- Verifikation in kleinen Zeitabschnitten ----------

    private void scheduleVerification(ChunkId id, long dueTick) {
        if (verifyPerTick > 0) verifySchedule.add(new ScheduledVerification(id, dueTick));
    }

    private void scheduleDueVerifications() {
        int started = 0;
        while (started < verifyPerTick && !verifySchedule.isEmpty()
                && verifySchedule.peek().dueTick <= ticks) {
            ScheduledVerification scheduled = verifySchedule.poll();
            ChunkData data = chunks.get(scheduled.id);
            if (data == null || data.fakes.isEmpty() || !pendingVerifications.add(scheduled.id)) continue;

            int[] positions = data.fakes.keySet().stream().mapToInt(Integer::intValue).toArray();
            verifyQueue.add(new Verification(scheduled.id, positions));
            started++;
        }
    }

    private void verifyNext(long deadline) {
        int tasksThisTick = verifyQueue.size();
        long sliceNanos = Math.min(verificationSliceNanos,
                Math.max(50_000L, budgetNanos / 5L));

        while (tasksThisTick-- > 0 && !verifyQueue.isEmpty()
                && System.nanoTime() < deadline) {
            Verification task = verifyQueue.poll();
            ChunkData data = chunks.get(task.id);
            World world = Bukkit.getWorld(task.id.world);

            if (data == null || world == null || data.fakes.isEmpty()) {
                pendingVerifications.remove(task.id);
                continue;
            }

            int cx = (int) task.id.key;
            int cz = (int) (task.id.key >> 32);
            if (!world.isChunkLoaded(cx, cz)) {
                pendingVerifications.remove(task.id);
                continue;
            }

            Settings current = settings.get(world.getEnvironment());
            if (current == null) {
                pendingVerifications.remove(task.id);
                continue;
            }

            long taskDeadline = Math.min(deadline, System.nanoTime() + sliceNanos);
            List<Integer> exposed = new ArrayList<>();
            int radius = current.cover;
            Map<Long, BlockSnapshot> blockCache = new HashMap<>();

            while (task.cursor < task.positions.length && System.nanoTime() < taskDeadline) {
                if (!task.scanning) {
                    int packed = task.positions[task.cursor];
                    if (!data.fakes.containsKey(packed)) {
                        task.cursor++;
                        continue;
                    }

                    int x = (cx << 4) + PositionBits.localX(packed);
                    int y = PositionBits.yOffset(packed) + world.getMinHeight();
                    int z = (cz << 4) + PositionBits.localZ(packed);

                    if (!HOSTS.contains(world.getBlockAt(x, y, z).getType())) {
                        exposed.add(packed);
                        task.cursor++;
                        continue;
                    }

                    if (!scanAreaLoaded(world, x, y, z, radius)) {
                        // A missing neighboring chunk is unknown, not an exposed fake.
                        task.cursor++;
                        continue;
                    }

                    task.activePacked = packed;
                    task.centerX = x;
                    task.centerY = y;
                    task.centerZ = z;
                    task.scanX = -radius;
                    task.scanY = -radius;
                    task.scanZ = -radius;
                    task.scanning = true;
                    task.fingerprint = BlockFingerprint.OFFSET_BASIS;
                }

                int bx = task.centerX + task.scanX;
                int by = task.centerY + task.scanY;
                int bz = task.centerZ + task.scanZ;

                if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
                    // Do not access blocks in chunks that unloaded during this scan.
                    task.scanning = false;
                    task.cursor++;
                    continue;
                }

                long blockKey = coordinateKey(bx, by, bz);
                BlockSnapshot snapshot = blockCache.get(blockKey);
                if (snapshot == null) {
                    Block block = world.getBlockAt(bx, by, bz);
                    boolean occluding = block.getType().isOccluding();
                    long stateFingerprint = 0L;
                    if (occluding) {
                        BlockData currentBlockData = block.getBlockData();
                        stateFingerprint = BlockFingerprint.stateFingerprint(
                                block.getType().ordinal(), currentBlockData.getAsString());
                    }
                    snapshot = new BlockSnapshot(occluding, stateFingerprint);
                    // Bound temporary memory for unusually dense chunks.
                    if (blockCache.size() < 8192) blockCache.put(blockKey, snapshot);
                }
                if (!snapshot.occluding()) {
                    exposed.add(task.activePacked);
                    task.scanning = false;
                    task.cursor++;
                    continue;
                }
                task.fingerprint = BlockFingerprint.append(
                        task.fingerprint, snapshot.stateFingerprint());

                task.scanZ++;
                if (task.scanZ > radius) {
                    task.scanZ = -radius;
                    task.scanY++;
                    if (task.scanY > radius) {
                        task.scanY = -radius;
                        task.scanX++;
                    }
                }

                if (task.scanX > radius) {
                    // The center host may also have been changed while this
                    // multi-tick verification was in progress.
                    Long expectedFingerprint = data.fingerprints.get(task.activePacked);
                    if (!HOSTS.contains(world.getBlockAt(task.centerX, task.centerY,
                            task.centerZ).getType())
                            || expectedFingerprint == null
                            || expectedFingerprint.longValue() != task.fingerprint) {
                        exposed.add(task.activePacked);
                    }
                    task.scanning = false;
                    task.cursor++;
                }
            }

            if (!exposed.isEmpty()) kill(world, cx, cz, data, exposed);

            if (task.cursor < task.positions.length) {
                verifyQueue.addLast(task);
            } else {
                pendingVerifications.remove(task.id);
                if (!data.fakes.isEmpty()) {
                    scheduleVerification(task.id, ticks + verifyIntervalTicks);
                }
            }
        }
    }


    // ---------- Verwaltung ----------

    void forget(UUID player, World world, long key) {
        ChunkId id = new ChunkId(world.getUID(), key);
        ChunkData data = chunks.get(id);
        if (data != null) {
            untrackViewer(player, id, data);
            if (data.viewers.isEmpty()) {
                chunks.remove(id);
                removeVerification(id);
                removeGeneration(id);
            }
        } else {
            removeViewerIndex(player, id);
            removeBypassedIndex(player, id);
        }

        queue.removeIf(request -> {
            boolean matches = request.player.equals(player) && request.world.equals(world.getUID())
                    && Chunk.getChunkKey(request.cx, request.cz) == key;
            if (matches) {
                pendingRequests.remove(request);
                decrementPending(request);
            }
            return matches;
        });
    }


    void forgetPlayer(UUID player) {
        lastRevealPositions.remove(player);
        bypassScanComplete.remove(player);

        Set<ChunkId> tracked = viewedChunks.get(player);
        if (tracked != null) {
            for (ChunkId id : new ArrayList<>(tracked)) {
                ChunkData data = chunks.get(id);
                if (data == null) {
                    removeViewerIndex(player, id);
                    continue;
                }

                untrackViewer(player, id, data);
                if (data.viewers.isEmpty()) {
                    chunks.remove(id);
                    removeVerification(id);
                    removeGeneration(id);
                }
            }
        }
        bypassedChunks.remove(player);

        queue.removeIf(request -> {
            boolean matches = request.player.equals(player);
            if (matches) {
                pendingRequests.remove(request);
                decrementPending(request);
            }
            return matches;
        });
    }


    void chunkLoaded(Chunk chunk) {
        invalidateGenerationCachesForChunk(chunk);
    }

    void unload(Chunk chunk) {
        invalidateGenerationCachesForChunk(chunk);
        UUID worldId = chunk.getWorld().getUID();
        long key = chunk.getChunkKey();
        ChunkId id = new ChunkId(worldId, key);

        ChunkData unloaded = chunks.remove(id);
        if (unloaded != null) {
            for (UUID viewer : new ArrayList<>(unloaded.viewers)) {
                untrackViewer(viewer, id, unloaded);
            }
        }
        removeVerification(id);
        removeGeneration(id);
        queue.removeIf(request -> {
            boolean matches = request.world.equals(worldId)
                    && Chunk.getChunkKey(request.cx, request.cz) == key;
            if (matches) {
                pendingRequests.remove(request);
                decrementPending(request);
            }
            return matches;
        });
    }

    private void invalidateGenerationCachesForChunk(Chunk chunk) {
        World world = chunk.getWorld();
        int minX = chunk.getX() << 4;
        int minZ = chunk.getZ() << 4;
        int maxX = minX + 15;
        int maxZ = minZ + 15;
        int minTaskX = (minX - 8) >> 4;
        int maxTaskX = (maxX + 8) >> 4;
        int minTaskZ = (minZ - 8) >> 4;
        int maxTaskZ = (maxZ + 8) >> 4;

        for (int cx = minTaskX; cx <= maxTaskX; cx++) {
            for (int cz = minTaskZ; cz <= maxTaskZ; cz++) {
                GenerationTask task = generationTasks.get(
                        new ChunkId(world.getUID(), Chunk.getChunkKey(cx, cz)));
                if (task == null) continue;
                task.occlusionCache.clear();

                if (task.scanning && task.candidateX + task.settings.cover >= minX
                        && task.candidateX - task.settings.cover <= maxX
                        && task.candidateZ + task.settings.cover >= minZ
                        && task.candidateZ - task.settings.cover <= maxZ) {
                    task.scanning = false;
                }
            }
        }
    }

    private void trackViewer(UUID player, ChunkId id, ChunkData data) {
        data.viewers.add(player);
        viewedChunks.computeIfAbsent(player, ignored -> new HashSet<>()).add(id);
    }

    private void untrackViewer(UUID player, ChunkId id, ChunkData data) {
        data.viewers.remove(player);
        data.revealed.remove(player);
        removeBypassedChunk(player, id, data);
        removeViewerIndex(player, id);
    }

    private void removeViewerIndex(UUID player, ChunkId id) {
        Set<ChunkId> tracked = viewedChunks.get(player);
        if (tracked == null) return;
        tracked.remove(id);
        if (tracked.isEmpty()) viewedChunks.remove(player);
    }

    private void removeVerification(ChunkId id) {
        verifyQueue.removeIf(task -> task.id.equals(id));
        verifySchedule.removeIf(task -> task.id.equals(id));
        pendingVerifications.remove(id);
    }

    private void removeGeneration(ChunkId id) {
        GenerationTask task = generationTasks.remove(id);
        if (task != null) generationQueue.remove(task);
    }

    void resendAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (long key : player.getSentChunkKeys()) {
                enqueue(player, player.getWorld(), (int) key, (int) (key >> 32));
            }
        }
    }

    void restoreAll() {
        chunks.forEach((id, data) -> {
            World world = Bukkit.getWorld(id.world);
            int cx = (int) id.key;
            int cz = (int) (id.key >> 32);
            if (world != null && world.isChunkLoaded(cx, cz)) {
                restore(world, cx, cz, data.viewers, data.fakes.keySet());
            }
        });

        chunks.clear();
        viewedChunks.clear();
        bypassedChunks.clear();
        bypassScanComplete.clear();
        lastRevealPositions.clear();
        queue.clear();
        pendingRequests.clear();
        pendingByChunk.clear();
        generationQueue.clear();
        generationTasks.clear();
        verifyQueue.clear();
        pendingVerifications.clear();
        verifySchedule.clear();
        changeQueue.clear();
        pendingChanges.clear();
    }

    String stats() {
        int fakes = chunks.values().stream().mapToInt(data -> data.fakes.size()).sum();
        int revealed = chunks.values().stream().mapToInt(data ->
                data.revealed.values().stream().mapToInt(BitSet::cardinality).sum()).sum();
        return "AntiESP: " + chunks.size() + " Chunks, " + fakes + " Fakes, "
                + revealed + " Spieler-Aufdeckungen, Chunk-Warteschlange " + queue.size()
                + ", Generierung " + generationQueue.size()
                + ", Änderungen " + changeQueue.size();
    }

    // ---------- Persistente Bitsets und Positionskodierung ----------

    private BitSet readBits(Chunk chunk, NamespacedKey compactKey, NamespacedKey legacyKey) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        byte[] compact = pdc.get(compactKey, PersistentDataType.BYTE_ARRAY);
        if (compact != null) return PositionBits.decode(compact);

        int[] legacy = pdc.get(legacyKey, PersistentDataType.INTEGER_ARRAY);
        if (legacy == null || legacy.length == 0) return new BitSet();

        BitSet migrated = PositionBits.fromLegacy(legacy);
        writeBits(pdc, compactKey, migrated);
        pdc.remove(legacyKey);
        return migrated;
    }

    private void writeBits(PersistentDataContainer pdc, NamespacedKey key, BitSet bits) {
        if (bits.isEmpty()) {
            pdc.remove(key);
        } else {
            pdc.set(key, PersistentDataType.BYTE_ARRAY, PositionBits.encode(bits));
        }
    }

    private static int pack(Block block) {
        return PositionBits.pack(block.getX() & 15,
                block.getY() - block.getWorld().getMinHeight(), block.getZ() & 15);
    }

    private static boolean near(int x, int y, int z, int bx, int by, int bz, int radius) {
        return Math.abs(bx - x) <= radius && Math.abs(by - y) <= radius
                && Math.abs(bz - z) <= radius;
    }

    private static long coordinateKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38)
                | ((long) (y & 0xFFF) << 26)
                | (z & 0x3FFFFFFL);
    }
}
