package com.zifang.z.rpc.starter.config;

import com.zifang.z.rpc.registry.InMemoryRegistryService;
import com.zifang.z.rpc.registry.RegistryService;
import com.zifang.z.rpc.registry.ZConfigRegistry;
import com.zifang.z.rpc.registry.ZCoordRegistry;
import com.zifang.z.rpc.spi.ExtensionLoader;
import com.zifang.z.rpc.starter.properties.ZRpcProperties;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册中心自动装配：按 {@code z.rpc.registry.*} 在各实现之间切换。
 *
 * <p>{@code type=z-config}（默认值）⇒ {@link ZConfigRegistry}（构造期不打网络，
 * 首次 register / subscribe 才连 z-config 服务端）；{@code type=z-coord} ⇒
 * {@link ZCoordRegistry}（Raft + Lease + Watch，复用 {@code z.rpc.registry.address} 作为
 * z-coord 端点、{@code z.rpc.registry.namespace} 作为命名空间）；{@code type=in-memory} ⇒ 进程内
 * {@link InMemoryRegistryService}；其他值走 {@code RegistryService} 的 SPI 清单
 * （{@code META-INF/z-rpc/}），清单里没有就 fail-fast —— 配错是启动失败，不是静默降级。
 * {@code z.rpc.registry.enabled=false} ⇒ 不出 bean。
 */
@Configuration
public class ZRpcRegistryAutoConfiguration {

    private static final Logger log = LogManager.getLogger(ZRpcRegistryAutoConfiguration.class);

    @Autowired
    private ZRpcProperties properties;

    @Bean(destroyMethod = "destroy")
    public RegistryService registryService() {
        if (!properties.getRegistry().isEnabled()) {
            log.warn("[ZRpcRegistry] z.rpc.registry.enabled=false, no RegistryService bean");
            return null;
        }
        String type = properties.getRegistry().getType();
        if ("z-config".equalsIgnoreCase(type)) {
            ZConfigRegistry registry = new ZConfigRegistry(
                    properties.getRegistry().getAddress(), properties.getRegistry().getNamespace());
            log.info("[ZRpcRegistry] RegistryService = ZConfigRegistry(serverAddr={}, namespace={})",
                    registry.getServerAddr(), registry.getNamespace());
            return registry;
        }
        if ("in-memory".equalsIgnoreCase(type)) {
            log.info("[ZRpcRegistry] RegistryService = InMemoryRegistryService");
            return new InMemoryRegistryService();
        }
        if ("z-coord".equalsIgnoreCase(type)) {
            ZCoordRegistry registry = new ZCoordRegistry(
                    properties.getRegistry().getAddress(), properties.getRegistry().getNamespace());
            log.info("[ZRpcRegistry] RegistryService = ZCoordRegistry(endpoints={}, namespace={})",
                    registry.getEndpoints(), registry.getNamespace());
            return registry;
        }
        ExtensionLoader<RegistryService> loader = ExtensionLoader.getExtensionLoader(RegistryService.class);
        if (loader.hasExtension(type)) {
            log.info("[ZRpcRegistry] RegistryService = SPI extension '{}'", type);
            return loader.getExtension(type);
        }
        throw new IllegalStateException("Unknown z.rpc.registry.type: '" + type
                + "' (known: in-memory / z-config / z-coord, or any name in META-INF/z-rpc/"
                + RegistryService.class.getName() + ")");
    }
}
