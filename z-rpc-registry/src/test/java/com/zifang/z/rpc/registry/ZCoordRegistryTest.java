package com.zifang.z.rpc.registry;

import com.zifang.z.coord.client.CoordClient;
import com.zifang.z.coord.core.net.NettyCoordServer;
import com.zifang.z.coord.core.raft.MemoryRaftStorage;
import com.zifang.z.coord.core.raft.Peer;
import com.zifang.z.coord.core.raft.RaftApplier;
import com.zifang.z.coord.core.raft.RaftConfig;
import com.zifang.z.coord.core.raft.RaftNode;
import com.zifang.z.coord.core.raft.Role;
import com.zifang.z.coord.core.service.CoordService;
import com.zifang.z.coord.core.store.ApplyResult;
import com.zifang.z.coord.core.store.Command;
import com.zifang.z.coord.core.store.CoordStateMachine;
import com.zifang.z.coord.core.store.SnapshotData;
import com.zifang.z.rpc.common.URL;
import com.zifang.z.rpc.spi.ExtensionLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ZCoordRegistry} 的行为契约：真 Netty 端口的嵌入式单机 z-coord 服务端（不走 mock）。
 */
class ZCoordRegistryTest {

    private static final String SVC = "com.zifang.demo.UserService";

    private final List<AutoCloseable> cleanups = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (int i = cleanups.size() - 1; i >= 0; i--) {
            try {
                cleanups.get(i).close();
            } catch (Exception ignored) {
            }
        }
        cleanups.clear();
    }

    /** 嵌入式单机 z-coord（Raft 单节点 + MVCC + Lease + Watch + Netty 客户端口）。 */
    private final class EmbeddedCoord implements AutoCloseable {
        final int port;
        final RaftNode raft;
        final CoordService service;
        final NettyCoordServer server;

        EmbeddedCoord() throws Exception {
            this.port = freePort();
            CoordStateMachine sm = new CoordStateMachine();
            RaftConfig cfg = RaftConfig.fastTest();
            List<Peer> peers = List.of(new Peer(1, "t", "127.0.0.1:" + port, "127.0.0.1:" + port));
            RaftApplier applier = new RaftApplier() {
                @Override
                public ApplyResult apply(long index, long term, Command command) {
                    return sm.apply(command, term);
                }

                @Override
                public SnapshotData takeSnapshot() {
                    return sm.snapshot();
                }

                @Override
                public void installSnapshot(SnapshotData data, long lastIncludedIndex, long lastIncludedTerm) {
                    sm.restore(data);
                }
            };
            this.raft = new RaftNode(1, cfg, peers, new MemoryRaftStorage(), (peerId, msg) -> {
            }, applier);
            this.service = new CoordService(raft, sm);
            this.service.start();
            this.server = new NettyCoordServer(service, "127.0.0.1:" + port);
            this.server.start(port);
            awaitTrue(5000, () -> raft.getRole() == Role.LEADER, "embedded z-coord becomes leader");
        }

        String endpoint() {
            return "127.0.0.1:" + port;
        }

        @Override
        public void close() {
            try {
                server.shutdown();
            } catch (Exception ignored) {
            }
            try {
                service.stop();
            } catch (Exception ignored) {
            }
        }
    }

    private static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitTrue(long timeoutMs, BooleanSupplier cond, String what) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted");
            }
        }
        throw new AssertionError("timeout waiting for " + what);
    }

    private EmbeddedCoord startCoord() throws Exception {
        EmbeddedCoord coord = new EmbeddedCoord();
        cleanups.add(coord);
        return coord;
    }

    private ZCoordRegistry newRegistry(EmbeddedCoord coord) {
        CoordClient client = new CoordClient(coord.endpoint());
        ZCoordRegistry reg = new ZCoordRegistry(client, "public", 10);
        cleanups.add(reg);
        return reg;
    }

    private static URL provider(String host, int port, String... params) {
        URL url = new URL("z-rpc", host, port, SVC);
        url.setVersion("1.0.0");
        url.setWeight(7);
        url.addParameter("cluster", "DEFAULT");
        for (int i = 0; i + 1 < params.length; i += 2) {
            url.addParameter(params[i], params[i + 1]);
        }
        return url;
    }

    private static URL consumer() {
        URL url = new URL("consumer", "127.0.0.1", 0, SVC);
        url.setVersion("1.0.0");
        return url;
    }

    /** 收集 NotifyListener 的每次推送与实例级回调。 */
    private static final class Recorder implements NotifyListener {
        final List<List<URL>> pushes = new CopyOnWriteArrayList<List<URL>>();
        final AtomicInteger count = new AtomicInteger();
        final List<URL> added = new CopyOnWriteArrayList<URL>();
        final List<URL> removed = new CopyOnWriteArrayList<URL>();

        @Override
        public void notify(List<URL> urls) {
            pushes.add(new ArrayList<URL>(urls));
            count.incrementAndGet();
        }

        @Override
        public void onServiceAdded(URL url) {
            added.add(url);
        }

        @Override
        public void onServiceRemoved(URL url) {
            removed.add(url);
        }
    }

    @Test
    @DisplayName("SPI 清单含 z-coord；无参构造不打网络即可实例化")
    void spiManifestExposesZCoord() {
        ExtensionLoader<RegistryService> loader = ExtensionLoader.getExtensionLoader(RegistryService.class);
        assertTrue(loader.getExtensionNames().contains("z-coord"), loader.getExtensionNames().toString());
        RegistryService ext = loader.getExtension("z-coord");
        assertTrue(ext instanceof ZCoordRegistry, "实际: " + (ext == null ? null : ext.getClass()));
        ZCoordRegistry reg = (ZCoordRegistry) ext;
        assertEquals(ZCoordRegistry.DEFAULT_ENDPOINT, reg.getEndpoints());
        assertEquals(ZCoordRegistry.DEFAULT_NAMESPACE, reg.getNamespace());
    }

    @Test
    @DisplayName("register → lookup 读回同样的 URL；同地址重复注册不膨胀；元数据/权重往返保留")
    void registerLookupRoundTrip() throws Exception {
        EmbeddedCoord coord = startCoord();
        ZCoordRegistry reg = newRegistry(coord);

        reg.register(provider("10.0.0.1", 20880, "zone", "a"));
        reg.register(provider("10.0.0.2", 20881));
        List<URL> urls = reg.lookup(consumer());
        assertEquals(2, urls.size(), "lookup 应返回 2 个实例: " + urls);

        URL a = null;
        for (URL u : urls) {
            if ("10.0.0.1".equals(u.getHost())) {
                a = u;
            }
        }
        assertNotNull(a, "10.0.0.1 应能读回");
        assertEquals(20880, a.getPort());
        assertEquals("z-rpc", a.getProtocol());
        assertEquals(SVC, a.getServiceInterface());
        assertEquals("1.0.0", a.getVersion());
        assertEquals(7, a.getWeight());
        assertEquals("a", a.getParameter("zone"), "URL 附加参数应随实例往返");
        assertEquals("DEFAULT", a.getParameter("cluster"));

        // 同地址重复注册（元数据变了就刷新，不产生第二条）
        URL updated = provider("10.0.0.1", 20880, "zone", "b");
        updated.setWeight(9);
        reg.register(updated);
        List<URL> after = reg.lookup(consumer());
        assertEquals(2, after.size(), "同地址重复注册不应膨胀: " + after);
        URL refreshed = null;
        for (URL u : after) {
            if ("10.0.0.1".equals(u.getHost())) {
                refreshed = u;
            }
        }
        assertNotNull(refreshed);
        assertEquals("b", refreshed.getParameter("zone"), "重复注册应刷新元数据");
        assertEquals(9, refreshed.getWeight());
    }

    @Test
    @DisplayName("订阅先回放快照，后续注册/注销经 Watch 实时推送；两个订阅者共享一个 watcher")
    void subscribeReplaysSnapshotThenReceivesWatchEvents() throws Exception {
        EmbeddedCoord coord = startCoord();
        ZCoordRegistry publisher = newRegistry(coord);
        ZCoordRegistry subscriber = newRegistry(coord);

        // 提前写入一个实例，订阅时应立即回放到快照
        publisher.register(provider("10.0.0.1", 20880));

        Recorder r1 = new Recorder();
        Recorder r2 = new Recorder();
        subscriber.subscribe(consumer(), r1);
        subscriber.subscribe(consumer(), r2);

        awaitTrue(3000, () -> r1.count.get() >= 1 && r2.count.get() >= 1, "snapshot replay");
        assertEquals(1, r1.pushes.get(0).size(), "快照应有 1 个实例");

        // 发布者再注册一个实例 → 两个订阅者都收到推送
        publisher.register(provider("10.0.0.2", 20881));
        awaitTrue(5000, () -> {
            List<URL> last = r1.pushes.get(r1.pushes.size() - 1);
            return last.size() == 2 && r1.count.get() >= 2;
        }, "watch push for new instance");
        awaitTrue(5000, () -> {
            List<URL> last = r2.pushes.get(r2.pushes.size() - 1);
            return last.size() == 2 && r2.count.get() >= 2;
        }, "second subscriber gets watch push");
        awaitTrue(3000, () -> r1.added.size() == 1, "onServiceAdded fired");

        // 注销一个实例 → 推送缩回 1 个
        publisher.unregister(provider("10.0.0.2", 20881));
        awaitTrue(5000, () -> {
            List<URL> last = r1.pushes.get(r1.pushes.size() - 1);
            return last.size() == 1;
        }, "watch push for removed instance");
        awaitTrue(3000, () -> r1.removed.size() == 1, "onServiceRemoved fired");

        // 取消订阅后再发布，不应再收到推送
        subscriber.unsubscribe(consumer(), r1);
        int before = r1.count.get();
        publisher.register(provider("10.0.0.3", 20882));
        Thread.sleep(400);
        assertEquals(before, r1.count.get(), "unsubscribe 后不应再收到推送");
    }

    @Test
    @DisplayName("持有者租约过期后实例自动下线（无需显式 unregister）")
    void instanceDisappearsWhenHolderLeaseExpires() throws Exception {
        EmbeddedCoord coord = startCoord();
        CoordClient holderClient = new CoordClient(coord.endpoint());
        cleanups.add(holderClient);
        ZCoordRegistry holder = new ZCoordRegistry(holderClient, "public", 3);
        cleanups.add(holder);

        holder.register(provider("10.0.0.9", 20889));
        ZCoordRegistry observer = newRegistry(coord);
        assertEquals(1, observer.lookup(consumer()).size(), "刚注册应可见");

        // 模拟持有者崩溃：关客户端，不再续租；lease 到期后 key 由 leader 扫描删除
        holderClient.close();
        awaitTrue(8000, () -> observer.lookup(consumer()).isEmpty(),
                "instance disappears after holder lease expiry");
    }

    @Test
    @DisplayName("destroy 撤销所有注册并清空订阅")
    void destroyUnregistersEverything() throws Exception {
        EmbeddedCoord coord = startCoord();
        ZCoordRegistry publisher = new ZCoordRegistry(new CoordClient(coord.endpoint()), "public", 10);
        cleanups.add(publisher);
        publisher.register(provider("10.0.0.1", 20880));

        ZCoordRegistry observer = newRegistry(coord);
        assertEquals(1, observer.lookup(consumer()).size());

        publisher.destroy();
        awaitTrue(5000, () -> observer.lookup(consumer()).isEmpty(), "destroy removes registrations");
    }

    @Test
    @DisplayName("namespace 隔离：不同 namespace 的实例互不可见")
    void namespacesAreIsolated() throws Exception {
        EmbeddedCoord coord = startCoord();
        CoordClient c1 = new CoordClient(coord.endpoint());
        CoordClient c2 = new CoordClient(coord.endpoint());
        ZCoordRegistry nsA = new ZCoordRegistry(c1, "ns-a", 10);
        ZCoordRegistry nsB = new ZCoordRegistry(c2, "ns-b", 10);
        cleanups.add(nsA);
        cleanups.add(nsB);

        nsA.register(provider("10.0.0.1", 20880));
        assertEquals(1, nsA.lookup(consumer()).size());
        assertTrue(nsB.lookup(consumer()).isEmpty(), "不同 namespace 的实例不应互相可见");
        assertEquals("ns-a", nsA.getNamespace());
        assertEquals("ns-b", nsB.getNamespace());
    }
}
