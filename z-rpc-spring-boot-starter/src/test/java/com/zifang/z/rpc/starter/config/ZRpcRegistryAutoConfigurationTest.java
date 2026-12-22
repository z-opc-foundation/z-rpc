package com.zifang.z.rpc.starter.config;

import com.zifang.z.rpc.common.URL;
import com.zifang.z.rpc.registry.InMemoryRegistryService;
import com.zifang.z.rpc.registry.RegistryService;
import com.zifang.z.rpc.registry.ZConfigRegistry;
import com.zifang.z.rpc.starter.properties.ZRpcProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link ZRpcRegistryAutoConfiguration} 的装配测试：真容器 + {@code z.rpc.registry.*} 分支全覆盖。
 * <p>
 * 默认分支会真构造 {@link ZConfigRegistry}（内部 {@code ZNamingServiceImpl}）——
 * z-config 客户端构造期不打网络，所以这条用例在无 z-config 服务端的机器上照样绿。
 */
class ZRpcRegistryAutoConfigurationTest {

    private static AnnotationConfigApplicationContext context(ZRpcProperties props) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.addBeanFactoryPostProcessor(bf -> bf.registerSingleton("zRpcProperties", props));
        ctx.register(ZRpcRegistryAutoConfiguration.class);
        ctx.refresh();
        return ctx;
    }

    @Test
    @DisplayName("默认配置（type=z-config、enabled=true）装配出 ZConfigRegistry bean")
    void defaultTypeAssemblesZConfigRegistry() {
        AnnotationConfigApplicationContext ctx = context(new ZRpcProperties());
        try {
            RegistryService bean = ctx.getBean(RegistryService.class);
            assertTrue(bean instanceof ZConfigRegistry, "实际: " + bean.getClass().getName());
            ZConfigRegistry reg = (ZConfigRegistry) bean;
            assertEquals("127.0.0.1:8084", reg.getServerAddr(), "address 应来自 z.rpc.registry.address 默认值");
            assertEquals("public", reg.getNamespace(), "namespace 应来自 z.rpc.registry.namespace 默认值");
        } finally {
            ctx.close();
        }
    }

    @Test
    @DisplayName("type=in-memory 装配进程内实现，register/lookup 走得通")
    void inMemoryTypeAssemblesInMemoryService() {
        ZRpcProperties props = new ZRpcProperties();
        props.getRegistry().setType("in-memory");
        AnnotationConfigApplicationContext ctx = context(props);
        try {
            RegistryService bean = ctx.getBean(RegistryService.class);
            assertTrue(bean instanceof InMemoryRegistryService, "实际: " + bean.getClass().getName());
            bean.register(new URL("z-rpc", "10.9.9.9", 20880, "com.zifang.demo.OrderService"));
            assertEquals(1, bean.lookup(new URL("consumer", "127.0.0.1", 0,
                    "com.zifang.demo.OrderService")).size(), "装配出来的 bean 必须真的可用");
        } finally {
            ctx.close();
        }
    }

    @Test
    @DisplayName("type=z-coord 装配 ZCoordRegistry（address 作 z-coord 端点、namespace 作命名空间，构造期不打网络）")
    void zCoordTypeAssemblesZCoordRegistry() {
        ZRpcProperties props = new ZRpcProperties();
        props.getRegistry().setType("z-coord");
        props.getRegistry().setAddress("127.0.0.1:2379,127.0.0.1:2380");
        props.getRegistry().setNamespace("staging");
        AnnotationConfigApplicationContext ctx = context(props);
        try {
            RegistryService bean = ctx.getBean(RegistryService.class);
            assertTrue(bean instanceof com.zifang.z.rpc.registry.ZCoordRegistry,
                    "实际: " + bean.getClass().getName());
            com.zifang.z.rpc.registry.ZCoordRegistry reg =
                    (com.zifang.z.rpc.registry.ZCoordRegistry) bean;
            assertEquals("127.0.0.1:2379,127.0.0.1:2380", reg.getEndpoints(),
                    "z.rpc.registry.address 应作 z-coord 端点列表");
            assertEquals("staging", reg.getNamespace(),
                    "z.rpc.registry.namespace 应作 z-coord 键前缀命名空间");
        } finally {
            ctx.close();
        }
    }

    @Test
    @DisplayName("z.rpc.registry.enabled=false 时不装配 RegistryService bean")
    void disabledFlagLeavesNoBean() {
        ZRpcProperties props = new ZRpcProperties();
        props.getRegistry().setEnabled(false);
        AnnotationConfigApplicationContext ctx = context(props);
        try {
            assertEquals(0, ctx.getBeansOfType(RegistryService.class).size(),
                    "enabled=false 却仍有 RegistryService bean");
        } finally {
            ctx.close();
        }
    }

    @Test
    @DisplayName("type 配成清单里不存在的名字 => 启动失败并点名（fail-fast，不静默降级）")
    void unknownTypeFailsFastWithKnownNames() {
        ZRpcProperties props = new ZRpcProperties();
        props.getRegistry().setType("no-such-kind");
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.addBeanFactoryPostProcessor(bf -> bf.registerSingleton("zRpcProperties", props));
        ctx.register(ZRpcRegistryAutoConfiguration.class);
        Throwable failure = null;
        try {
            ctx.refresh();
        } catch (Throwable t) {
            failure = t;
        } finally {
            ctx.close();
        }
        if (failure == null) {
            fail("未知 type 竟然启动成功 —— fail-fast 分支没生效");
        }
        Throwable cause = failure;
        boolean named = false;
        while (cause != null) {
            if (cause.getMessage() != null && cause.getMessage().contains("Unknown z.rpc.registry.type")) {
                named = true;
                break;
            }
            cause = cause.getCause();
        }
        assertTrue(named, "失败原因没有点名 Unknown z.rpc.registry.type: " + failure);
        assertNotNull(failure);
    }
}
