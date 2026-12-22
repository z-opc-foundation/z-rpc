package com.zifang.z.rpc.registry;

import com.zifang.z.config.client.naming.ZNamingService;
import com.zifang.z.config.client.naming.listener.ZNamingListener;
import com.zifang.z.config.common.model.ZNamingInstance;
import com.zifang.z.rpc.common.URL;
import com.zifang.z.rpc.spi.ExtensionLoader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ZConfigRegistry} 的行为契约。
 *
 * <p>全部用假 {@code ZNamingService}（不打网络）：假的没有 {@code initListenerManager}
 * 方法，恰好钉住"反射初始化失败 → WARN 后订阅照常工作"那条降级路径。
 * 构造期不打网络这一条由 starter 侧的装配用例（默认 type=z-config 起
 * {@code ZNamingServiceImpl}）背书。
 */
class ZConfigRegistryTest {

    private static final String SVC = "com.zifang.demo.UserService";

    /** 不打网络的假 ZNamingService：记录调用、允许测试侧手动触发回调。 */
    static class FakeNaming implements ZNamingService {
        final List<String> registered = new CopyOnWriteArrayList<String>();
        final List<String> deregistered = new CopyOnWriteArrayList<String>();
        final Map<String, List<ZNamingListener>> listeners = new ConcurrentHashMap<String, List<ZNamingListener>>();
        final Map<String, List<ZNamingInstance>> instances = new ConcurrentHashMap<String, List<ZNamingInstance>>();

        @Override
        public void registerInstance(String serviceName, String ip, int port) {
            registered.add(serviceName + "|" + ip + "|" + port + "|simple");
        }

        @Override
        public void registerInstance(String serviceName, String ip, int port, String cluster) {
            registered.add(serviceName + "|" + ip + "|" + port + "|" + cluster);
        }

        @Override
        public void deregisterInstance(String serviceName, String ip, int port) {
            deregistered.add(serviceName + "|" + ip + "|" + port + "|simple");
        }

        @Override
        public void deregisterInstance(String serviceName, String ip, int port, String cluster) {
            deregistered.add(serviceName + "|" + ip + "|" + port + "|" + cluster);
        }

        @Override
        public List<ZNamingInstance> getAllInstances(String serviceName) {
            List<ZNamingInstance> held = instances.get(serviceName);
            return new ArrayList<ZNamingInstance>(held == null
                    ? Collections.<ZNamingInstance>emptyList() : held);
        }

        @Override
        public List<ZNamingInstance> selectInstances(String serviceName, boolean healthy) {
            List<ZNamingInstance> out = new ArrayList<ZNamingInstance>();
            for (ZNamingInstance i : getAllInstances(serviceName)) {
                if (!Boolean.FALSE.equals(i.getHealthy())) {
                    out.add(i);
                }
            }
            return out;
        }

        @Override
        public List<ZNamingInstance> selectInstances(String serviceName, String cluster, boolean healthy) {
            return selectInstances(serviceName, healthy);
        }

        @Override
        public ZNamingInstance selectOneHealthyInstance(String serviceName) {
            List<ZNamingInstance> all = selectInstances(serviceName, true);
            return all.isEmpty() ? null : all.get(0);
        }

        @Override
        public void addListener(String serviceName, ZNamingListener listener) {
            listeners.computeIfAbsent(serviceName, k -> new CopyOnWriteArrayList<ZNamingListener>())
                    .add(listener);
        }

        @Override
        public void removeListener(String serviceName, ZNamingListener listener) {
            List<ZNamingListener> held = listeners.get(serviceName);
            if (held != null) {
                held.remove(listener);
            }
        }

        void fireChange(String serviceName, List<ZNamingInstance> current) {
            for (ZNamingListener l : listeners.get(serviceName)) {
                l.onChange(serviceName, current);
            }
        }
    }

    /** 收集 NotifyListener 的每次推送与实例级回调。 */
    private static final class Recorder implements NotifyListener {
        final List<List<URL>> pushes = new ArrayList<List<URL>>();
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

    private static ZNamingInstance instance(String ip, int port, Double weight, Boolean healthy) {
        ZNamingInstance i = new ZNamingInstance();
        i.setServiceName(SVC);
        i.setInstanceId(SVC + "@@" + ip + ":" + port);
        i.setIp(ip);
        i.setPort(port);
        i.setWeight(weight);
        i.setHealthy(healthy);
        i.setClusterName("DEFAULT");
        Map<String, String> metadata = new LinkedHashMap<String, String>();
        metadata.put("version", "2.0.0");
        i.setMetadata(metadata);
        return i;
    }

    @Test
    @DisplayName("SPI 清单有 in-memory / z-config / z-coord 三项，z-config 真能经反射实例化")
    void spiManifestExposesBothImplementations() {
        ExtensionLoader<RegistryService> loader = ExtensionLoader.getExtensionLoader(RegistryService.class);
        assertEquals(new LinkedHashSet<String>(Arrays.asList("in-memory", "z-config", "z-coord")),
                new LinkedHashSet<String>(loader.getExtensionNames()),
                loader.getExtensionNames().toString());
        assertTrue(loader.getExtension("z-config") instanceof ZConfigRegistry,
                "z-config 经 SPI 实例化失败（无参构造或缺依赖）");
        assertTrue(loader.getExtension("in-memory") instanceof InMemoryRegistryService);
        assertTrue(loader.getExtension("z-coord") instanceof ZCoordRegistry);
    }

    @Test
    @DisplayName("register 按 getServiceKey + cluster 上报，destroy 时走 3 参注销逐个摘除")
    void registerTracksServiceKeyClusterAndDestroyDeregisters() {
        FakeNaming naming = new FakeNaming();
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");
        URL url = new URL("z-rpc", "10.0.0.1", 20880, SVC);
        url.setVersion("1.0.0");

        reg.register(url);
        assertEquals(1, naming.registered.size());
        assertEquals(SVC + ":1.0.0|10.0.0.1|20880|DEFAULT", naming.registered.get(0),
                "服务名必须是 getServiceKey()（group/interface:version），否则订阅侧找不到同一把键");

        reg.destroy();
        assertEquals(1, naming.deregistered.size());
        assertEquals(SVC + ":1.0.0|10.0.0.1|20880|simple", naming.deregistered.get(0),
                "destroy 走 3 参注销（记录里没存 cluster）");
    }

    @Test
    @DisplayName("unregister 按 4 参注销并摘掉本实例记录")
    void unregisterDeregistersWithCluster() {
        FakeNaming naming = new FakeNaming();
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");
        URL url = new URL("z-rpc", "10.0.0.2", 20881, SVC);
        url.setVersion("3.0.0");

        reg.register(url);
        reg.unregister(url);
        assertEquals(1, naming.deregistered.size());
        assertEquals(SVC + ":3.0.0|10.0.0.2|20881|DEFAULT", naming.deregistered.get(0));
        reg.destroy();
        assertEquals(1, naming.deregistered.size(), "unregister 之后 destroy 不应重复注销同一实例");
    }

    @Test
    @DisplayName("订阅立刻回放快照；两个 NotifyListener 共享一个 ZNamingListenerWrapper")
    void subscribeReplaysSnapshotThroughOneWrapper() {
        FakeNaming naming = new FakeNaming();
        naming.instances.put(SVC, new ArrayList<ZNamingInstance>(
                Collections.singletonList(instance("10.0.0.1", 20880, 2.0, true))));
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");
        Recorder r1 = new Recorder();
        Recorder r2 = new Recorder();
        URL consumer = new URL("consumer", "127.0.0.1", 0, SVC);

        reg.subscribe(consumer, r1);
        reg.subscribe(consumer, r2);

        assertEquals(1, naming.listeners.get(SVC).size(),
                "两个 NotifyListener 应共享一个 ZNamingListenerWrapper（addListener 只该发生一次）");
        assertEquals(1, r1.count.get(), "订阅必须立刻回放当前快照");
        assertEquals(1, r2.count.get());

        URL pushed = r1.pushes.get(0).get(0);
        assertEquals("z-rpc", pushed.getProtocol());
        assertEquals("10.0.0.1", pushed.getHost());
        assertEquals(20880, pushed.getPort());
        assertEquals(SVC, pushed.getServiceInterface());
        assertEquals(2, pushed.getWeight(), "实例权重 2.0 应转成 int 2");
        assertEquals("2.0.0", pushed.getParameter("version"), "metadata 应并入 URL 参数");
    }

    @Test
    @DisplayName("onChange 推给同一个 wrapper 下的所有 NotifyListener")
    void changeCallbackReachesEverySubscriber() {
        FakeNaming naming = new FakeNaming();
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");
        Recorder r1 = new Recorder();
        Recorder r2 = new Recorder();
        URL consumer = new URL("consumer", "127.0.0.1", 0, SVC);
        reg.subscribe(consumer, r1);
        reg.subscribe(consumer, r2);
        int before1 = r1.count.get();
        int before2 = r2.count.get();

        naming.fireChange(SVC, new ArrayList<ZNamingInstance>(
                Collections.singletonList(instance("10.0.0.2", 20881, 1.0, true))));

        assertEquals(before1 + 1, r1.count.get());
        assertEquals(before2 + 1, r2.count.get());
        assertEquals("10.0.0.2:20881", r1.pushes.get(r1.pushes.size() - 1).get(0).getAddress());
    }

    @Test
    @DisplayName("实例级增删回调落到 NotifyListener 的 onServiceAdded/onServiceRemoved")
    void instanceCallbacksReachNotifyListener() {
        FakeNaming naming = new FakeNaming();
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");
        Recorder r = new Recorder();
        reg.subscribe(new URL("consumer", "127.0.0.1", 0, SVC), r);

        ZNamingListener wrapper = naming.listeners.get(SVC).get(0);
        wrapper.onInstanceAdded(SVC, instance("10.0.0.3", 20882, 1.0, true));
        wrapper.onInstanceRemoved(SVC, instance("10.0.0.1", 20880, 1.0, true));

        assertEquals(1, r.added.size());
        assertEquals("10.0.0.3:20882", r.added.get(0).getAddress());
        assertEquals(1, r.removed.size());
        assertEquals("10.0.0.1:20880", r.removed.get(0).getAddress());
    }

    @Test
    @DisplayName("lookup 走 selectInstances(healthy=true)，不健康实例不进列表")
    void lookupKeepsOnlyHealthyInstances() {
        FakeNaming naming = new FakeNaming();
        naming.instances.put(SVC, new ArrayList<ZNamingInstance>(Arrays.asList(
                instance("10.0.0.1", 20880, 1.0, true),
                instance("10.0.0.9", 20889, 1.0, false))));
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");

        List<URL> urls = reg.lookup(new URL("consumer", "127.0.0.1", 0, SVC));
        assertEquals(1, urls.size(), "不健康实例必须被过滤：" + urls);
        assertEquals("10.0.0.1:20880", urls.get(0).getAddress());
    }

    @Test
    @DisplayName("实例缺 port / weight 时回退 0 / 100，不拆箱 NPE")
    void missingPortAndWeightFallBackToDefaults() {
        FakeNaming naming = new FakeNaming();
        ZNamingInstance incomplete = instance("10.0.0.7", 0, null, true);
        incomplete.setPort(null);
        naming.instances.put(SVC, new ArrayList<ZNamingInstance>(
                Collections.singletonList(incomplete)));
        ZConfigRegistry reg = new ZConfigRegistry(naming, "public");

        Recorder r = new Recorder();
        reg.subscribe(new URL("consumer", "127.0.0.1", 0, SVC), r);
        assertEquals(1, r.count.get());
        URL pushed = r.pushes.get(0).get(0);
        assertEquals(0, pushed.getPort(), "port 缺失应回退 0");
        assertEquals(100, pushed.getWeight(), "weight 缺失应回退 100");
    }

    @Test
    @DisplayName("注册失败包装成 RuntimeException 向上抛，不静默吞掉")
    void registerFailureWrapsIntoRuntimeException() {
        FakeNaming failing = new FakeNaming() {
            @Override
            public void registerInstance(String serviceName, String ip, int port, String cluster) {
                throw new IllegalStateException("boom");
            }
        };
        ZConfigRegistry reg = new ZConfigRegistry(failing, "public");
        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> reg.register(new URL("z-rpc", "10.0.0.1", 20880, SVC)));
        assertTrue(thrown.getCause() instanceof IllegalStateException,
                "原因链应保留底层异常: " + thrown);
    }
}
