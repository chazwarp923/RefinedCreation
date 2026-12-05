package tech.chazwarp923.refinedcreation.gametest.bench;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;

import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import tech.chazwarp923.refinedcreation.RefinedCreation;
import tech.chazwarp923.refinedcreation.bridge.LogisticsBridgeBlock;
import tech.chazwarp923.refinedcreation.workbench.StockSync;

/**
 * The performance benchmarks, run on a {@link LargeNetwork}. They only register when the
 * {@code refinedcreation.benchmarks} system property is set, which {@code ./gradlew runBenchmarks} does, and run
 * in their own batch so the normal tests don't slow them down.
 * <p>
 * Every benchmark also checks its result, but none has a time limit: timings vary too much between machines.
 */
@GameTestHolder(RefinedCreation.MODID)
public class Benchmarks {
    private static final int IDLE_TICKS = 100;
    private static final int DISPATCH_TICKS = 60;
    private static final int BUSY_TICKS = 400;
    /** How often a busy network's once-a-second work runs, in ticks: a workbench's stock sync and a gauge. */
    private static final int BUSY_INTERVAL = 20;

    @GameTestGenerator
    public static Collection<TestFunction> benchmarks() {
        if (!Boolean.getBoolean("refinedcreation.benchmarks")) {
            return List.of();
        }
        return List.of(new TestFunction("refinedcreation_benchmarks", "refinedcreation.benchmarks.large_network",
                RefinedCreation.MODID + ":empty_16x8x16", 200_000, 0, true, Benchmarks::largeNetwork));
    }

    private static void largeNetwork(GameTestHelper helper) {
        LargeNetwork net = new LargeNetwork(helper);
        Bench bench = new Bench();
        MinecraftServer server = helper.getLevel().getServer();
        int[] dispatchStart = new int[1];
        long[] idleStart = new long[1];
        Busy busy = new Busy();
        net.place();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertBlockProperty(LargeNetwork.BRIDGE, LogisticsBridgeBlock.ACTIVE,
                        true))
                .thenWaitUntil(() -> helper.assertTrue(net.storageSources() == LargeNetwork.STORAGE_BLOCKS,
                        "Network has " + net.storageSources() + " storage sources"))
                .thenExecute(() -> {
                    long start = System.nanoTime();
                    net.fill();
                    bench.note("Network fill time", (System.nanoTime() - start) / 1_000_000 + " ms");
                })
                .thenWaitUntil(() -> {
                    String waiting = net.readiness();
                    helper.assertTrue(waiting == null, waiting);
                })
                .thenExecute(() -> net.describe(bench))
                // A few ticks first: the readiness check and description share a tick with whatever step follows,
                // and build the network's first, cold summary (about 15 ms), which isn't idling.
                .thenIdle(5)
                .thenExecute(() -> idleStart[0] = System.currentTimeMillis())
                .thenIdle(IDLE_TICKS)
                // So a profile of the run can be split out for the idle ticks, as Bench.measure does for the rest.
                .thenExecute(() -> RefinedCreation.LOGGER.debug("BENCH window N0 {} {}", idleStart[0],
                        System.currentTimeMillis()))
                .thenExecute(() -> bench.record("N0", "Server tick, large network idle", lastTicks(server,
                        IDLE_TICKS), -1))
                .thenExecute(() -> net.rewinding(() -> BridgeBenchmarks.run(net, bench)))
                .thenExecute(() -> net.rewinding(() -> WorkbenchBenchmarks.run(net, bench)))
                .thenExecute(() -> net.rewinding(() -> DispatcherBenchmarks.run(net, bench)))
                .thenExecute(() -> {
                    DispatcherBenchmarks.startDispatch(net);
                    dispatchStart[0] = server.getTickCount();
                })
                .thenExecuteFor(DISPATCH_TICKS, () -> DispatcherBenchmarks.carryOff(net))
                // Only the ticks after the one that started the task, which the benchmark tick before it may slow.
                .thenExecute(() -> DispatcherBenchmarks.finishDispatch(net, bench, lastTicks(server,
                        server.getTickCount() - dispatchStart[0] - 1)))
                // N1: a busy network. Every tick a few item types change count; once a second an open workbench
                // screen syncs its stock and a factory gauge reads the network's summary. Last, so the code is
                // compiled as on a server that has been running a while, not still being interpreted.
                .thenExecute(() -> busy.start(net, server))
                .thenExecuteFor(BUSY_TICKS, () -> busy.tick(net))
                .thenExecute(() -> busy.finish(net, bench, lastTicks(server, server.getTickCount() - busy.startTick
                        - 1)))
                .thenExecute(bench::write)
                .thenSucceed();
    }

    /**
     * The busy network benchmark's state across its ticks.
     */
    private static final class Busy {
        private final StockSync sync = new StockSync();
        private final List<Long> secondly = new ArrayList<>();
        private int startTick;
        private int round;

        void start(LargeNetwork net, MinecraftServer server) {
            startTick = server.getTickCount();
            net.helper().assertTrue(sync.sync(net.workbench(), 0, true) != null, "A forced sync sent no list");
        }

        void tick(LargeNetwork net) {
            net.changeFew(round);
            round++;
            if (round % BUSY_INTERVAL == 0) {
                long start = System.nanoTime();
                sync.sync(net.workbench(), 0, false);
                LogisticsManager.getSummaryOfNetwork(net.workbench().getFrequency(), false);
                secondly.add(System.nanoTime() - start);
            }
        }

        void finish(LargeNetwork net, Bench bench, long[] ticks) {
            if (round % 2 == 1) {
                net.changeFew(round++);
            }
            bench.record("N1", "Server tick, large network busy (a few item types change every tick)", ticks, -1);
            bench.record("N1s", "Busy network, once a second: stock sync + gauge summary",
                    secondly.stream().mapToLong(Long::longValue).toArray(), -1);
            long total = 0;
            for (long tick : ticks) {
                total += tick;
            }
            bench.note("N1 mean tick", String.format("%.0f us", total / 1000.0 / ticks.length));
        }
    }

    /**
     * @return how long each of the last {@code count} finished server ticks took
     */
    private static long[] lastTicks(MinecraftServer server, int count) {
        long[] all = server.getTickTimesNanos();
        long[] ticks = new long[count];
        StringBuilder slow = new StringBuilder();
        for (int i = 0; i < count; i++) {
            ticks[i] = all[Math.floorMod(server.getTickCount() - 1 - i, all.length)];
            if (ticks[i] > 5_000_000) {
                slow.append(" -").append(i + 1).append(':').append(ticks[i] / 1_000_000).append("ms");
            }
        }
        if (!slow.isEmpty()) {
            RefinedCreation.LOGGER.info("BENCH slow ticks (ticks ago:time):{}", slow);
        }
        return ticks;
    }
}
