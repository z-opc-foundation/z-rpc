package com.zifang.z.rpc.registry;

import com.zifang.z.coord.client.CoordClient;
import com.zifang.z.coord.client.WatchEventListener;
import com.zifang.z.coord.client.WatchHandle;
import com.zifang.z.coord.common.model.Event;
import com.zifang.z.coord.common.model.KeyValue;
import com.zifang.z.coord.common.model.LeaseInfo;
import com.zifang.z.coord.common.model.RangeResult;
import com.zifang.z.coord.common.model.WatchRequest;
import com.zifang.z.coord.common.protocol.CoordException;
import com.zifang.z.coord.common.protocol.ErrorCode;
import com.zifang.z.rpc.common.URL;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 基于 z-coord（Raft + MVCC + Lease + Watch）的 {@link RegistryService} 实现。
 *
 * <p>对应关系：register → 授予 lease 并写入 {@code /z-rpc/{namespace}/services/{serviceKey}/{address}}，
 * 实例存活由 lease 自动续约维持，进程崩溃后 lease 过期自动下线；subscribe → 前缀 Watch，
 * 变更即推全量列表；lookup → 前缀查询（lease 已保证只读到存活实例）。
 *
 * <p>key 布局 {@code /z-rpc/{namespace}/services/{serviceKey}/{host:port}}，
 * 实例的 serviceInterface / group / version / protocol / weight 与 URL 参数编码进 value
 * （{@link Properties} 格式），所以重读出来的 URL 与注册时一致。
 *
 * <p>构造期<strong>不打网络</strong>（{@link CoordClient} 懒连接），首次 register / subscribe / lookup
 * 才真连 z-coord 服务端；无参构造默认 {@code 127.0.0.1:2379}（z-coord 客户端默认端口）、
 * namespace {@code public} —— 供 SPI 反射加载用，带配置的实例化走 starter 的
 * {@code ZRpcRegistryAutoConfiguration}（认 {@code z.rpc.registry.address}）。
 */
public class ZCoordRegistry implements RegistryService, AutoCloseable {

    private static final Logger log = LogManager.getLogger(ZCoordRegistry.class);

    public static final String DEFAULT_ENDPOINT = "127.0.0.1:2379";
    public static final String DEFAULT_NAMESPACE = "public";
    public static final long DEFAULT_LEASE_TTL_SECONDS = 30;

    private final CoordClient client;
    private final boolean ownsClient;
    private final String namespace;
    private final String endpoints;
    private final long leaseTtlSeconds;
    private final String rootPrefix;

    private final ScheduledExecutorService keepAlive;
    private final Map<String, Registered> registered = new ConcurrentHashMap<>();
    private final Map<String, ServiceWatcher> watchers = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean destroyed = new java.util.concurrent.atomic.AtomicBoolean(false);

    /** SPI 反射实例化入口：z-coord 客户端默认地址（2379）与命名空间。 */
    public ZCoordRegistry() {
        this(DEFAULT_ENDPOINT, DEFAULT_NAMESPACE);
    }

    public ZCoordRegistry(String endpoints) {
        this(endpoints, DEFAULT_NAMESPACE);
    }

    /**
     * @param endpoints z-coord 集群端点列表（逗号分隔的 host:port，可多个）
     * @param namespace 命名空间，映射到 key 前缀 {@code /z-rpc/{namespace}/services/}
     */
    public ZCoordRegistry(String endpoints, String namespace) {
        if (endpoints == null || endpoints.trim().isEmpty()) {
            throw new IllegalArgumentException("endpoints must not be empty");
        }
        this.endpoints = endpoints.trim();
        this.namespace = (namespace == null || namespace.trim().isEmpty())
                ? DEFAULT_NAMESPACE : namespace.trim();
        this.client = new CoordClient(splitEndpoints(this.endpoints));
        this.ownsClient = true;
        this.leaseTtlSeconds = DEFAULT_LEASE_TTL_SECONDS;
        this.rootPrefix = "/z-rpc/" + this.namespace + "/services/";
        this.keepAlive = newKeepAliveScheduler();
    }

    /** 测试注入口：给一个现成的 {@link CoordClient}（可指向嵌入式单机服务），由调用方负责 close。 */
    ZCoordRegistry(CoordClient client, String namespace, long leaseTtlSeconds) {
        if (client == null) {
            throw new IllegalArgumentException("client == null");
        }
        if (leaseTtlSeconds < 3) {
            throw new IllegalArgumentException("leaseTtlSeconds must be >= 3");
        }
        this.client = client;
        this.ownsClient = false;
        this.endpoints = "injected";
        this.namespace = (namespace == null || namespace.trim().isEmpty())
                ? DEFAULT_NAMESPACE : namespace.trim();
        this.leaseTtlSeconds = leaseTtlSeconds;
        this.rootPrefix = "/z-rpc/" + this.namespace + "/services/";
        this.keepAlive = newKeepAliveScheduler();
    }

    private static ScheduledExecutorService newKeepAliveScheduler() {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "z-rpc-registry-zcoord-ka");
            t.setDaemon(true);
            return t;
        });
    }

    private static String[] splitEndpoints(String raw) {
        String[] parts = raw.split(",");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            String t = p.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("endpoints must not be empty: '" + raw + "'");
        }
        return out.toArray(new String[0]);
    }

    public String getEndpoints() {
        return endpoints;
    }

    public String getNamespace() {
        return namespace;
    }

    // ------------------------------------------------------------------ RegistryService

    @Override
    public void register(URL url) {
        if (url == null) {
            throw new IllegalArgumentException("url == null");
        }
        String serviceKey = serviceKeyOf(url);
        String address = url.getAddress();
        String key = rootPrefix + serviceKey + "/" + address;
        try {
            // 同地址重复注册 = 更新实例元数据：先撤旧 lease 再重新登记，避免旧续约任务残留
            Registered old = registered.remove(key);
            if (old != null) {
                old.cancel();
                safeRevoke(old.leaseId);
            }
            LeaseInfo lease = client.leaseGrant(leaseTtlSeconds);
            long leaseId = lease.getLeaseId();
            try {
                client.put(key, encodeUrl(url), leaseId);
            } catch (RuntimeException e) {
                safeRevoke(leaseId);
                throw e;
            }
            long intervalMs = Math.max(1000L, leaseTtlSeconds * 1000L / 3L);
            ScheduledFuture<?> task = keepAlive.scheduleAtFixedRate(
                    () -> renew(key, leaseId, serviceKey), intervalMs, intervalMs, TimeUnit.MILLISECONDS);
            registered.put(key, new Registered(key, leaseId, task));
            log.info("Service registered to z-coord: {} at {} (leaseId={})", serviceKey, address, leaseId);
        } catch (Exception e) {
            log.error("Failed to register service to z-coord: {}", url, e);
            throw new RuntimeException("Failed to register service: " + url, e);
        }
    }

    private void renew(String key, long leaseId, String serviceKey) {
        Registered reg = registered.get(key);
        if (reg == null || reg.leaseId != leaseId) {
            return;
        }
        try {
            client.leaseKeepAlive(leaseId);
        } catch (CoordException e) {
            if (e.getErrorCode() == ErrorCode.LEASE_NOT_FOUND || e.getErrorCode() == ErrorCode.LEASE_EXPIRED) {
                log.warn("z-coord lease for {} at {} is gone; stopping keepalive", serviceKey, key);
                reg.cancel();
                registered.remove(key, reg);
            } else {
                log.warn("z-coord lease keepalive failed for {}: {}", key, e.getMessage());
            }
        } catch (Exception e) {
            log.warn("z-coord lease keepalive failed for {}: {}", key, e.toString());
        }
    }

    @Override
    public void unregister(URL url) {
        if (url == null) {
            return;
        }
        String key = rootPrefix + serviceKeyOf(url) + "/" + url.getAddress();
        Registered reg = registered.remove(key);
        try {
            client.delete(key);
            if (reg != null) {
                reg.cancel();
                safeRevoke(reg.leaseId);
            }
            log.info("Service unregistered from z-coord: {}", key);
        } catch (Exception e) {
            log.error("Failed to unregister service from z-coord: {}", url, e);
            throw new RuntimeException("Failed to unregister service: " + url, e);
        }
    }

    @Override
    public void subscribe(URL url, NotifyListener listener) {
        if (url == null || listener == null) {
            throw new IllegalArgumentException("url or listener == null");
        }
        String serviceKey = serviceKeyOf(url);
        ServiceWatcher watcher;
        boolean created = false;
        synchronized (watchers) {
            watcher = watchers.get(serviceKey);
            if (watcher == null) {
                watcher = new ServiceWatcher(serviceKey);
                watchers.put(serviceKey, watcher);
                created = true;
            }
            watcher.listeners.add(listener);
        }
        try {
            if (created) {
                watcher.start();
            } else {
                // 已有 watcher：给新订阅者立刻回放快照
                listener.notify(lookup(url));
            }
            log.info("Subscribed to service via z-coord: {}", serviceKey);
        } catch (Exception e) {
            synchronized (watchers) {
                watcher.listeners.remove(listener);
                if (watcher.listeners.isEmpty()) {
                    watchers.remove(serviceKey, watcher);
                }
            }
            throw e;
        }
    }

    @Override
    public void unsubscribe(URL url, NotifyListener listener) {
        if (url == null || listener == null) {
            return;
        }
        String serviceKey = serviceKeyOf(url);
        ServiceWatcher toStop = null;
        synchronized (watchers) {
            ServiceWatcher watcher = watchers.get(serviceKey);
            if (watcher != null) {
                watcher.listeners.remove(listener);
                if (watcher.listeners.isEmpty()) {
                    watchers.remove(serviceKey, watcher);
                    toStop = watcher;
                }
            }
        }
        if (toStop != null) {
            toStop.close();
        }
        log.info("Unsubscribed from service via z-coord: {}", serviceKey);
    }

    @Override
    public List<URL> lookup(URL url) {
        if (url == null) {
            throw new IllegalArgumentException("url == null");
        }
        String prefix = rootPrefix + serviceKeyOf(url) + "/";
        RangeResult r = client.prefix(prefix);
        List<URL> out = new ArrayList<>();
        for (KeyValue kv : r.getKvs()) {
            URL u = decodeUrl(kv.getValue());
            if (u != null) {
                out.add(u);
            }
        }
        return out;
    }

    @Override
    public void destroy() {
        if (!destroyed.compareAndSet(false, true)) {
            return;
        }
        for (Map.Entry<String, Registered> e : registered.entrySet()) {
            Registered reg = e.getValue();
            try {
                reg.cancel();
                client.delete(e.getKey());
                safeRevoke(reg.leaseId);
            } catch (Exception ex) {
                log.warn("Failed to deregister {} on destroy: {}", e.getKey(), ex.toString());
            }
        }
        registered.clear();
        for (ServiceWatcher watcher : watchers.values()) {
            try {
                watcher.close();
            } catch (Exception e) {
                log.debug("Failed to close watcher on destroy", e);
            }
        }
        watchers.clear();
        keepAlive.shutdownNow();
        if (ownsClient) {
            try {
                client.close();
            } catch (Exception e) {
                log.debug("Failed to close z-coord client on destroy", e);
            }
        }
        log.info("ZCoordRegistry destroyed (namespace={})", namespace);
    }

    @Override
    public void close() {
        destroy();
    }

    // ------------------------------------------------------------------ 编码 / 解码

    private static String serviceKeyOf(URL url) {
        String service = url.getServiceInterface();
        if (service == null || service.isEmpty()) {
            throw new IllegalArgumentException("URL has no serviceInterface: " + url);
        }
        return url.getServiceKey();
    }

    private static byte[] encodeUrl(URL url) {
        Properties p = new Properties();
        putIfNotNull(p, "protocol", url.getProtocol());
        putIfNotNull(p, "serviceInterface", url.getServiceInterface());
        putIfNotNull(p, "group", url.getGroup());
        putIfNotNull(p, "version", url.getVersion());
        putIfNotNull(p, "host", url.getHost());
        p.setProperty("port", String.valueOf(url.getPort()));
        p.setProperty("weight", String.valueOf(url.getWeight()));
        for (Map.Entry<String, String> e : url.getParameters().entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                p.setProperty("p." + e.getKey(), e.getValue());
            }
        }
        StringWriter sw = new StringWriter();
        try {
            p.store(sw, null);
        } catch (IOException e) {
            throw new IllegalStateException("encode URL failed: " + e.getMessage(), e);
        }
        return sw.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void putIfNotNull(Properties p, String key, String value) {
        if (value != null) {
            p.setProperty(key, value);
        }
    }

    private static URL decodeUrl(byte[] value) {
        if (value == null || value.length == 0) {
            return null;
        }
        Properties p = new Properties();
        try {
            p.load(new StringReader(new String(value, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            log.warn("Failed to decode z-coord registry value: {}", e.toString());
            return null;
        }
        URL url = new URL();
        url.setProtocol(p.getProperty("protocol", "z-rpc"));
        url.setServiceInterface(p.getProperty("serviceInterface"));
        url.setGroup(p.getProperty("group"));
        url.setVersion(p.getProperty("version"));
        url.setHost(p.getProperty("host"));
        url.setPort(parseInt(p.getProperty("port"), 0));
        url.setWeight(parseInt(p.getProperty("weight"), 100));
        for (String name : p.stringPropertyNames()) {
            if (name.startsWith("p.")) {
                url.addParameter(name.substring(2), p.getProperty(name));
            }
        }
        return url;
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void safeRevoke(long leaseId) {
        try {
            client.leaseRevoke(leaseId);
        } catch (Exception e) {
            log.debug("Failed to revoke z-coord lease {} during cleanup", leaseId, e);
        }
    }

    // ------------------------------------------------------------------ 内部类

    private static final class Registered {
        final String key;
        final long leaseId;
        final ScheduledFuture<?> task;

        Registered(String key, long leaseId, ScheduledFuture<?> task) {
            this.key = key;
            this.leaseId = leaseId;
            this.task = task;
        }

        void cancel() {
            task.cancel(false);
        }
    }

    /**
     * 单个服务的 Watch 管理器：所有订阅者共享一个前缀 Watch。
     * 先拉快照拿到 revision，再以 {@code startRevision=revision+1} 注册 Watch，
     * 由 z-coord 的历史回放补齐「快照与 Watch 建立之间」的变更，不漏事件。
     */
    private final class ServiceWatcher implements WatchEventListener {
        final String serviceKey;
        final String prefix;
        final List<NotifyListener> listeners = new CopyOnWriteArrayList<>();
        final Map<String, URL> instances = new LinkedHashMap<>();
        volatile WatchHandle handle;
        volatile boolean closed;

        ServiceWatcher(String serviceKey) {
            this.serviceKey = serviceKey;
            this.prefix = rootPrefix + serviceKey + "/";
        }

        void start() {
            RangeResult snap = client.prefix(prefix);
            List<URL> urls = new ArrayList<>();
            synchronized (this) {
                for (KeyValue kv : snap.getKvs()) {
                    URL u = decodeUrl(kv.getValue());
                    if (u != null) {
                        instances.put(addressOf(kv.getKey()), u);
                        urls.add(u);
                    }
                }
            }
            WatchRequest req = WatchRequest.ofPrefix(prefix);
            req.setStartRevision(snap.getRevision() + 1);
            handle = client.watch(req, this);
            // 先注册 Watch 再通知订阅者快照：回调可能在通知前到达，instances 已是最终视图
            for (NotifyListener l : listeners) {
                try {
                    l.notify(urls);
                } catch (Exception e) {
                    log.error("Failed to notify listener {} for {}", l, serviceKey, e);
                }
            }
        }

        @Override
        public void onEvents(long watchId, List<Event> events, long revision) {
            if (closed) {
                return;
            }
            List<URL> added = new ArrayList<>();
            List<URL> removed = new ArrayList<>();
            List<URL> current;
            synchronized (this) {
                for (Event e : events) {
                    KeyValue kv = e.getKv();
                    if (kv == null) {
                        continue;
                    }
                    String addr = addressOf(kv.getKey());
                    if (e.getType() == Event.Type.DELETE) {
                        URL old = instances.remove(addr);
                        if (old != null) {
                            removed.add(old);
                        }
                    } else {
                        URL u = decodeUrl(kv.getValue());
                        if (u != null) {
                            instances.put(addr, u);
                            added.add(u);
                        }
                    }
                }
                current = new ArrayList<>(instances.values());
            }
            for (NotifyListener l : listeners) {
                try {
                    l.notify(current);
                    for (URL u : added) {
                        l.onServiceAdded(u);
                    }
                    for (URL u : removed) {
                        l.onServiceRemoved(u);
                    }
                } catch (Exception e) {
                    log.error("Failed to notify listener {} for {}", l, serviceKey, e);
                }
            }
        }

        @Override
        public void onCanceled(long watchId, String reason, long compactRevision) {
            if (closed) {
                return;
            }
            log.warn("z-coord watch for {} canceled ({}), re-subscribing", serviceKey, reason);
            recreate();
        }

        private synchronized void recreate() {
            if (closed) {
                return;
            }
            try {
                handle = null;
                instances.clear();
                start();
            } catch (Exception e) {
                log.warn("Failed to re-subscribe watch for {}: {}", serviceKey, e.toString());
            }
        }

        void close() {
            closed = true;
            WatchHandle h = handle;
            if (h != null) {
                try {
                    h.close();
                } catch (Exception e) {
                    log.debug("Failed to close watch for {}", serviceKey, e);
                }
            }
        }
    }

    private static String addressOf(String key) {
        int i = key == null ? -1 : key.lastIndexOf('/');
        return i < 0 ? key : key.substring(i + 1);
    }
}
