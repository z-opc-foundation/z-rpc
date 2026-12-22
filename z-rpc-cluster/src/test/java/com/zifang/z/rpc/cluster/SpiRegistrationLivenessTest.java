package com.zifang.z.rpc.cluster;

import com.zifang.z.rpc.loadbalance.LoadBalance;
import com.zifang.z.rpc.spi.SPI;
import com.zifang.z.rpc.spi.ExtensionLoader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPI 登记表与 @SPI 注解是否对得上。
 * <p>
 * 结论（实测）：{@code META-INF/z-rpc/} 下给 Cluster / LoadBalance 各登记了一份实现清单，
 * 但这两个接口都没有打 {@code @SPI}，ExtensionLoader 在第一步就把它们拒了 —— 登记表是死文件。
 */
class SpiRegistrationLivenessTest {

    @SPI("probe")
    interface ProbeSPI {
        String mark();
    }

    public static class ProbeImpl implements ProbeSPI {
        @Override public String mark() { return "probe"; }
    }

    @Test
    @DisplayName("正向对照：打了 @SPI 的接口 + 同名资源文件，ExtensionLoader 能加载")
    void annotatedInterfaceWithResourceFileLoads() {
        assertNotNull(ProbeSPI.class.getAnnotation(SPI.class));
        ExtensionLoader<ProbeSPI> loader = ExtensionLoader.getExtensionLoader(ProbeSPI.class);
        assertEquals(Arrays.asList("probe"), loader.getExtensionNames());
        assertEquals("probe", loader.getExtension("probe").mark());
    }

    @Test
    @DisplayName("Cluster 已补 @SPI：5 个实现全部可经 ExtensionLoader 取到，默认 failover")
    void clusterIsSpiLoadable() {
        assertNotNull(Cluster.class.getAnnotation(SPI.class), "Cluster 应当带 @SPI");
        assertEquals("failover", Cluster.class.getAnnotation(SPI.class).value());
        assertNotNull(ClassLoader.getSystemResource("META-INF/z-rpc/" + Cluster.class.getName()));

        ExtensionLoader<Cluster> loader = ExtensionLoader.getExtensionLoader(Cluster.class);
        assertTrue(loader.getExtensionNames().containsAll(
                Arrays.asList("failover", "failfast", "failsafe", "failback", "broadcast")),
                loader.getExtensionNames().toString());
        assertEquals("failover", loader.getDefaultExtension().getName());
        assertTrue(loader.getExtension("broadcast") instanceof BroadcastCluster);
    }

    @Test
    @DisplayName("LoadBalance 已补 @SPI：3 个实现可加载，默认 random；RegistryService 清单 in-memory / z-config / z-coord 三项均可加载")
    void loadBalanceAndRegistryAreSpiLoadable() {
        assertNotNull(LoadBalance.class.getAnnotation(SPI.class), "LoadBalance 应当带 @SPI");
        assertEquals("random", LoadBalance.class.getAnnotation(SPI.class).value());

        ExtensionLoader<LoadBalance> loader = ExtensionLoader.getExtensionLoader(LoadBalance.class);
        assertTrue(loader.getExtensionNames().containsAll(
                Arrays.asList("random", "roundrobin", "leastactive")), loader.getExtensionNames().toString());
        assertEquals("random", loader.getDefaultExtension().getName());

        // 登记表指向的类必须全部真实编译在 classpath 上（ExtensionLoader 一次性加载全部行，
        // 任何一行指向不存在的类都会让整个接口的扩展名一起抛 IllegalStateException）：
        // z-config 已恢复编译并登记为真项；zknaming 源码仍是 .java.disabled、保持注释。
        assertNotNull(com.zifang.z.rpc.registry.RegistryService.class.getAnnotation(SPI.class));
        ExtensionLoader<com.zifang.z.rpc.registry.RegistryService> reg =
                ExtensionLoader.getExtensionLoader(com.zifang.z.rpc.registry.RegistryService.class);
        assertEquals(new java.util.LinkedHashSet<String>(Arrays.asList("in-memory", "z-config", "z-coord")),
                new java.util.LinkedHashSet<String>(reg.getExtensionNames()),
                reg.getExtensionNames().toString());
        // 原登记表点名的 InMemoryRpcRegistry 实现的其实是另一套 RpcRegistry 接口，
        // 与 RegistryService 没有继承关系 —— 所以真正可加载的是新补的 URL 契约实现。
        assertTrue(reg.getDefaultExtension()
                instanceof com.zifang.z.rpc.registry.InMemoryRegistryService);
        assertTrue(reg.getExtension("z-config")
                        instanceof com.zifang.z.rpc.registry.ZConfigRegistry,
                "z-config 恢复编译后必须真能经 SPI 反射实例化（无参构造）");
        assertTrue(reg.getExtension("z-coord")
                        instanceof com.zifang.z.rpc.registry.ZCoordRegistry,
                "z-coord 必须真能经 SPI 反射实例化（无参构造，不打网络）");
        assertFalse(com.zifang.z.rpc.registry.RegistryService.class
                        .isAssignableFrom(com.zifang.z.rpc.registry.InMemoryRpcRegistry.class),
                "prey：InMemoryRpcRegistry 不属于 RegistryService 类型体系，旧登记表必然加载失败");
    }

    @Test
    @DisplayName("登记表里点名的 5 个 Cluster / 3 个 LoadBalance 类都真实存在且实现接口")
    void registeredClassesAllExistAndImplementTheirInterface() throws Exception {
        List<String> clusters = Arrays.asList("FailoverCluster", "FailfastCluster", "FailsafeCluster",
                "FailbackCluster", "BroadcastCluster");
        for (String simple : clusters) {
            Class<?> c = Class.forName("com.zifang.z.rpc.cluster." + simple);
            assertTrue(Cluster.class.isAssignableFrom(c), simple);
        }
        assertEquals(5, clusters.size());
        List<String> lbs = Arrays.asList("RandomLoadBalance", "RoundRobinLoadBalance", "LeastActiveLoadBalance");
        for (String simple : lbs) {
            Class<?> c = Class.forName("com.zifang.z.rpc.loadbalance." + simple);
            assertTrue(LoadBalance.class.isAssignableFrom(c), simple);
        }
        assertEquals(3, lbs.size());
        // 也就是说：只差一个注解，登记表立刻可用
    }

    @Test
    @DisplayName("Cluster 的 5 个实现各自报告自己的名字，且 NAME 常量与登记 key 一致")
    void clusterNamesMatchRegistryKeys() {
        assertEquals("failover", new FailoverCluster().getName());
        assertEquals("failfast", new FailfastCluster().getName());
        assertEquals("failsafe", new FailsafeCluster().getName());
        assertEquals("failback", new FailbackCluster().getName());
        assertEquals("broadcast", new BroadcastCluster().getName());
        assertEquals(FailoverCluster.NAME, new FailoverCluster().getName());
        assertEquals(BroadcastCluster.NAME, new BroadcastCluster().getName());
    }

    @Test
    @DisplayName("LoadBalance 的 3 个实现名字与登记 key 一致")
    void loadBalanceNamesMatchRegistryKeys() {
        assertEquals("random", new com.zifang.z.rpc.loadbalance.RandomLoadBalance().getName());
        assertEquals("roundrobin", new com.zifang.z.rpc.loadbalance.RoundRobinLoadBalance().getName());
        assertEquals("leastactive", new com.zifang.z.rpc.loadbalance.LeastActiveLoadBalance().getName());
        assertEquals(com.zifang.z.rpc.loadbalance.RandomLoadBalance.NAME,
                new com.zifang.z.rpc.loadbalance.RandomLoadBalance().getName());
    }
}
