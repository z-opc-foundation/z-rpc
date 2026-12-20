package com.zifang.z.rpc.registry;

import com.zifang.z.config.client.naming.ZNamingService;
import com.zifang.z.config.client.naming.ZNamingServiceImpl;
import com.zifang.z.config.client.naming.listener.ZNamingListener;
import com.zifang.z.config.common.model.ZNamingInstance;
import com.zifang.z.rpc.common.URL;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 基于 z-config Naming（{@code ZNamingService}）的 {@link RegistryService} 实现。
 *
 * <p>对应关系：register / unregister → {@code registerInstance}/{@code deregisterInstance}；
 * subscribe → {@code addListener}（z-config 侧 5s 轮询推送）；lookup → {@code selectInstances(healthy=true)}。
 * 注册与订阅都按 {@link URL#getServiceKey()}（{@code group/interface:version}）做服务名，
 * 两侧同键才能互相看见。
 *
 * <p>构造期<strong>不打网络</strong>（z-config 客户端只在 initClient 里建 HTTP 代理），
 * 首次 register / subscribe 才会真去连服务端；实例的 port / weight 缺失时回退 0 / 100，
 * 不让 Integer/Double 拆箱 NPE 打穿注册路径。无参构造按 z-config 客户端默认值
 * （{@code 127.0.0.1:8888} / {@code public}）实例化 —— 供 SPI 反射加载用，
 * 带配置的实例化走 starter 的 {@code ZRpcRegistryAutoConfiguration}。
 */
public class ZConfigRegistry implements RegistryService {

    private static final Logger log = LogManager.getLogger(ZConfigRegistry.class);

    private final ZNamingService namingService;
    private final String namespace;
    private final String serverAddr;

    // 缓存：服务名 -> 监听器列表
    private final Map<String, List<NotifyListener>> listenerMap = new ConcurrentHashMap<>();

    // 缓存：服务名 -> ZNamingListener
    private final Map<String, ZNamingListenerWrapper> namingListenerMap = new ConcurrentHashMap<>();

    // 当前注册的服务实例
    private final List<RegisteredService> registeredServices = new CopyOnWriteArrayList<>();

    /** SPI 反射实例化入口：z-config 客户端自己的默认地址与命名空间。 */
    public ZConfigRegistry() {
        this("127.0.0.1:8888", "public");
    }

    public ZConfigRegistry(String serverAddr) {
        this(serverAddr, "public");
    }

    public ZConfigRegistry(String serverAddr, String namespace) {
        this.serverAddr = serverAddr;
        this.namespace = namespace;
        Properties properties = new Properties();
        properties.setProperty("serverAddr", serverAddr);
        properties.setProperty("namespace", namespace);
        this.namingService = new ZNamingServiceImpl(properties);

        log.info("ZConfigRegistry initialized, serverAddr={}, namespace={}", serverAddr, namespace);
    }

    /** 测试注入口：给一个假的 {@link ZNamingService}，不打网络。 */
    ZConfigRegistry(ZNamingService namingService, String namespace) {
        this.namingService = namingService;
        this.namespace = namespace;
        this.serverAddr = "injected";
    }

    public String getServerAddr() {
        return serverAddr;
    }

    public String getNamespace() {
        return namespace;
    }

    @Override
    public void register(URL url) {
        try {
            String serviceName = url.getServiceKey();
            String ip = url.getHost();
            int port = url.getPort();
            String clusterName = url.getParameter("cluster", "DEFAULT");

            namingService.registerInstance(serviceName, ip, port, clusterName);
            registeredServices.add(new RegisteredService(serviceName, ip, port));

            log.info("Service registered: {} at {}:{}, cluster={}", serviceName, ip, port, clusterName);
        } catch (Exception e) {
            log.error("Failed to register service: {}", url, e);
            throw new RuntimeException("Failed to register service", e);
        }
    }

    @Override
    public void unregister(URL url) {
        try {
            String serviceName = url.getServiceKey();
            String ip = url.getHost();
            int port = url.getPort();
            String clusterName = url.getParameter("cluster", "DEFAULT");

            namingService.deregisterInstance(serviceName, ip, port, clusterName);
            registeredServices.removeIf(s -> s.matches(serviceName, ip, port));

            log.info("Service unregistered: {} at {}:{}", serviceName, ip, port);
        } catch (Exception e) {
            log.error("Failed to unregister service: {}", url, e);
            throw new RuntimeException("Failed to unregister service", e);
        }
    }

    @Override
    public void subscribe(URL url, NotifyListener listener) {
        String serviceName = url.getServiceKey();

        // 添加监听器
        listenerMap.computeIfAbsent(serviceName, k -> new CopyOnWriteArrayList<>()).add(listener);

        // 初始化监听管理器（只执行一次）
        initListenerManagerIfNeeded();

        // 创建并注册 ZNamingListener
        ZNamingListenerWrapper namingListener = namingListenerMap.computeIfAbsent(serviceName, k -> {
            ZNamingListenerWrapper wrapper = new ZNamingListenerWrapper(serviceName);
            namingService.addListener(serviceName, wrapper);
            return wrapper;
        });

        // 添加新的 NotifyListener 到 wrapper
        namingListener.addNotifyListener(listener);

        // 立即通知当前已知的实例
        List<ZNamingInstance> instances = namingService.getAllInstances(serviceName);
        if (!instances.isEmpty()) {
            List<URL> urls = convertToUrls(instances);
            listener.notify(urls);
        }

        log.info("Subscribed to service: {}", serviceName);
    }

    @Override
    public void unsubscribe(URL url, NotifyListener listener) {
        String serviceName = url.getServiceKey();

        List<NotifyListener> listeners = listenerMap.get(serviceName);
        if (listeners != null) {
            listeners.remove(listener);
        }

        ZNamingListenerWrapper namingListener = namingListenerMap.get(serviceName);
        if (namingListener != null) {
            namingListener.removeNotifyListener(listener);
        }

        log.info("Unsubscribed from service: {}", serviceName);
    }

    @Override
    public List<URL> lookup(URL url) {
        String serviceName = url.getServiceKey();
        List<ZNamingInstance> instances = namingService.selectInstances(serviceName, true);
        return convertToUrls(instances);
    }

    @Override
    public void destroy() {
        // 注销所有已注册的服务
        for (RegisteredService service : registeredServices) {
            try {
                namingService.deregisterInstance(service.serviceName, service.ip, service.port);
            } catch (Exception e) {
                log.error("Failed to deregister service on destroy: {}", service, e);
            }
        }
        registeredServices.clear();

        // 清理监听器
        listenerMap.clear();
        namingListenerMap.clear();

        log.info("ZConfigRegistry destroyed");
    }

    // ==================== 私有方法 ====================

    private void initListenerManagerIfNeeded() {
        try {
            // initListenerManager 只在 ZNamingServiceImpl 上，不在 ZNamingService 接口里；
            // 反射调用让本类只依赖接口（假的/别的实现没有这个方法时 WARN 后继续走 addListener）。
            java.lang.reflect.Method method = namingService.getClass().getMethod(
                    "initListenerManager", String.class, int.class, String.class);
            method.invoke(namingService, getLocalIp(), 0, "z-rpc-consumer");

            log.info("Listener manager initialized");
        } catch (Exception e) {
            log.warn("Failed to init listener manager: {}", e.getMessage());
        }
    }

    private String getLocalIp() {
        try {
            return java.net.InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    private List<URL> convertToUrls(List<ZNamingInstance> instances) {
        List<URL> urls = new ArrayList<>();
        for (ZNamingInstance instance : instances) {
            urls.add(convertToUrl(instance));
        }
        return urls;
    }

    // ==================== 内部类 ====================

    private static class RegisteredService {
        final String serviceName;
        final String ip;
        final int port;

        RegisteredService(String serviceName, String ip, int port) {
            this.serviceName = serviceName;
            this.ip = ip;
            this.port = port;
        }

        boolean matches(String serviceName, String ip, int port) {
            return this.serviceName.equals(serviceName)
                    && this.ip.equals(ip)
                    && this.port == port;
        }

        @Override
        public String toString() {
            return "RegisteredService{" +
                    "serviceName='" + serviceName + '\'' +
                    ", ip='" + ip + '\'' +
                    ", port=" + port +
                    '}';
        }
    }

    /**
     * ZNamingListener 包装器：把 z-config 的实例级回调翻译成 z-rpc 的 NotifyListener 契约。
     */
    private class ZNamingListenerWrapper implements ZNamingListener {
        private final String serviceName;
        private final List<NotifyListener> notifyListeners = new CopyOnWriteArrayList<>();

        ZNamingListenerWrapper(String serviceName) {
            this.serviceName = serviceName;
        }

        void addNotifyListener(NotifyListener listener) {
            notifyListeners.add(listener);
        }

        void removeNotifyListener(NotifyListener listener) {
            notifyListeners.remove(listener);
        }

        @Override
        public void onChange(String serviceName, List<ZNamingInstance> instances) {
            List<URL> urls = convertToUrls(instances);
            for (NotifyListener listener : notifyListeners) {
                try {
                    listener.notify(urls);
                } catch (Exception e) {
                    log.error("Failed to notify listener: {}", listener, e);
                }
            }
        }

        @Override
        public void onInstanceAdded(String serviceName, ZNamingInstance instance) {
            for (NotifyListener listener : notifyListeners) {
                try {
                    listener.onServiceAdded(convertToUrl(instance));
                } catch (Exception e) {
                    log.error("Failed to notify listener on add: {}", listener, e);
                }
            }
        }

        @Override
        public void onInstanceRemoved(String serviceName, ZNamingInstance instance) {
            for (NotifyListener listener : notifyListeners) {
                try {
                    listener.onServiceRemoved(convertToUrl(instance));
                } catch (Exception e) {
                    log.error("Failed to notify listener on remove: {}", listener, e);
                }
            }
        }
    }

    private URL convertToUrl(ZNamingInstance instance) {
        URL url = new URL();
        url.setProtocol("z-rpc");
        url.setHost(instance.getIp());
        url.setPort(instance.getPort() == null ? 0 : instance.getPort());
        url.setServiceInterface(instance.getServiceName());
        url.setGroup(instance.getGroup());
        url.setWeight(instance.getWeight() == null ? 100 : instance.getWeight().intValue());
        // 添加元数据到参数
        if (instance.getMetadata() != null) {
            url.getParameters().putAll(instance.getMetadata());
        }
        return url;
    }
}
