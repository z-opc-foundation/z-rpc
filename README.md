# z-rpc

> Java 8 + Netty 的 RPC 框架 —— 微内核 + SPI 插件化，形状参照 Apache Dubbo / SOFA-RPC / gRPC / brpc

一人公司基座里承担服务间调用的那一层。本仓的诚实形状是：一条被真实 socket 往返验证过的通路
（`@ZRpcService` / `@ZRpcReference` + `z-rpc://host:port` **直连** + Java 原生序列化 + JDK 动态代理 +
`RpcServer` / `RpcClient`），加上一圈**接口已经就位、装配点尚未接上**的可插拔扩展
（协议 / 序列化 / 集群 / 负载均衡 / 过滤器 / 注册中心 / 代理工厂，全部走自研 `ExtensionLoader`）。
凡是写不出对应实现的旧主张，都收进下方「还没做」一节，标注实测编号，不再混在能力表里。

---

## 📋 基本信息

| 字段 | 值 |
|------|-----|
| **仓库** | `z-rpc`（GitHub `yuku123/z-rpc`） |
| **Maven 坐标** | 聚合 pom `io.github.yuku123:z-rpc`，14 个 jar 子模块同版本 |
| **当前版本** | `1.0.4`（根 pom `<version>`；812743d 由 1.0.3 抬到 1.0.4，属 1.0.19 批量发布） |
| **父项目** | `io.github.yuku123:z-boot-parent:1.2.4`（`<relativePath/>` 留空，parent 在 repo1；ab6941f 迁入 1.0.19、5dbae8d 抬到 1.0.21；本仓**原先没有 `<parent>`**，是根 pom 自包含） |
| **Maven Central** | 已发布：聚合 pom + 14 个 jar 模块的 `1.0.4` 逐个 `curl` repo1 全部 200；`z-rpc-examples` / `z-rpc-admin` 不在 reactor、也不在 Central（1.0.3 / 1.0.4 均 404） |
| **默认端口** | RPC 服务端 `20880`（`z.rpc.server.port`，Netty）；示例 HTTP `20881` / `20890`；admin HTTP `19090`；admin-frontend `5173` |
| **运行口径** | Java 8（`compile.version=8`）· Spring Boot 2.7.18 · Netty 4.1.138.Final · log4j2 2.17.2（本仓按坐标钉住） |
| **最近更新** | 2026-09-30 |

端口分布（读自各模块 `src/main/resources/application.yml` 与 `vite.config.ts`）：

| 应用 | HTTP `server.port` | RPC `z.rpc.server.port` | context-path |
|------|--------------------|--------------------------|--------------|
| `z-rpc-admin`（不在 reactor） | 19090 | — | `/` |
| `z-rpc-examples/user-service`（不在 reactor） | 20881 | 20880 | `/` |
| `z-rpc-examples/order-service`（不在 reactor） | 20890 | 未起服务端（`z.rpc.server.enabled: false`） | `/` |
| `z-rpc-admin-frontend`（Vite dev server） | 5173 | — | — |

> Tomcat 的 `server.port` 与 Netty 的 `z.rpc.server.port` **不能写成同一个值**：examples 的 user-service
> 两份 yml 都写 20880 时，Tomcat 先 bind、Netty 随后 `BindException`，该应用从来没成功启动过
> （见 [测试报告](_doc/005_testing/01-test-report.md) N44）。

---

## 🎯 能力清单（逐条对应到代码）

下表每一项都指得回 `src/main/java` 里的具体类；对不上实现的都挪到
[还没做](#-还没做这些是实测结论不是计划)。

| 能力 | 入口 | 说明 |
|------|------|------|
| 服务导出 / 引用 | `z-rpc-core` `ServiceConfig` / `ReferenceConfig` | 声明式 API；所有 setter 返回 `void`，`ReferenceConfig.get()` 返回接口代理 |
| Spring 装配 | `z-rpc-spring-boot-starter` `ZRpcServiceExporter` / `ZRpcReferenceInjector` + `@EnableZRpc` | `@ZRpcService` 元标注 `@Component`，但导出/注入器由 `@EnableZRpc` 装配，启动类必须显式打 |
| 直连消费 | `@ZRpcReference(url = "z-rpc://host:port")` | **唯一**被真实 socket 往返验证过的消费路径 |
| 线上协议帧 | `z-rpc-remoting` `RpcMessageEncoder` / `RpcMessageDecoder` | 10 字节头（`ZRPC` 4B + version 1B + msgType 1B + bodyLen 4B），body 走 **Java 原生序列化**（`AC ED` 开头） |
| 离线协议帧 | `z-rpc-protocol` `ZRpcMessageEncoder` / `ZRpcMessageDecoder` | 26 字节定长头（`ProtocolConstants.HEADER_LENGTH = 26`），带序列化 id / 压缩位 / 状态码 |
| 序列化 | `z-rpc-serialize` 五个 `Serialization` 实现 | `java` / `json` / `hessian2` / `kryo` / `protobuf` |
| 集群容错 | `z-rpc-cluster` 五个 `Cluster` 实现 | `failover` / `failfast` / `failsafe` / `failback` / `broadcast` |
| 负载均衡 | `z-rpc-cluster` 三个 `LoadBalance` | `random` / `roundrobin` / `leastactive`；另有 `z-rpc-cluster/discovery` 子包（`InstanceLoadBalancer` 一族 + `ServiceDiscovery`） |
| 过滤器 | `z-rpc-filter` 四个 `Filter` | `consumer-trace` / `monitor` / `provider-context` / `provider-monitor`（**当前无装配点**，见「还没做」） |
| 注册中心 | `z-rpc-registry` `RegistryService` SPI + starter `ZRpcRegistryAutoConfiguration` | 注册 `in-memory` / `z-config` / `z-coord` 三项；`z.rpc.registry.type` 决定 starter 装配哪个实现（`zknaming` 仍是 `.java.disabled`） |
| SPI 微内核 | `z-rpc-spi` `@SPI` / `@Adaptive` / `@Activate` / `ExtensionLoader` | **不走 JDK `ServiceLoader`**，资源目录固定 `META-INF/z-rpc/`（带连字符） |
| 泛化调用（接口层） | `z-rpc-mock` `GenericService` | 只有 `$invoke(String,String[],Object[])` 与 `default $invokeMap(..)` 两个方法签名，无生产实现、无代理工厂产出它 |
| 指标采集 | `z-rpc-metrics` `Histogram` / `MetricsCollector` / `MetricsReporter` | 类真实存在；但 `MetricsReporter` 无 transport、`src/main` 里也没有启动它的地方 |
| 上下文与异步 | `z-rpc-async` `RpcContext` / `DefaultFuture` | traceId + attachments；`DefaultFuture` 撑起 `Invoker` 侧的同步↔异步桥 |

**已发布构件的口径**：1.0.3（2417288，2026-09-28 上传）与 1.0.4（812743d，2026-09-29 上传）
是从 `src/main` 已修完的那棵树发布的，中央件**已经包含**过去几轮 37 处修复；本仓旧 README 那句
「已发布的字节里一个修复都没进」是 1.0.2 时代的陈述，已过期。当前源码与 1.0.4 唯一未发布的差
是根 pom：`<parent>` 已从 1.0.19 抬到 1.0.21（5dbae8d），且 flatten 声明常开（730bbda）——
这两处只影响下一支构件的 pom 形状，不影响 jar 里的类。

---

## 🏗️ 项目结构

`ls -d z-rpc-*/` 有 **17** 个目录；根 pom 的 `<modules>` 启用 **14 条**，另有两行历史遗留的注释
`<module>z-rpc-examples</module>` / `<module>z-rpc-admin</module>` 和一行重复的
`<module>z-rpc-registry</module>`（registry 本身在启用列表里，注释那行不生效）。
`z-rpc-admin-frontend` 是独立 npm 工程、**不是 Maven 模块**。

```
z-rpc/
├── pom.xml                          # 聚合 pom：parent=z-boot-parent:1.2.4、version=1.0.4、flatten 常开
├── z-rpc-common/                    # URL / Node / RpcException / RpcConstants / ProtocolConstants（Result 在 z-rpc-api）
├── z-rpc-spi/                       # @SPI / @Adaptive / @Activate / ExtensionLoader / ExtensionFactory（+ 两个 factory 实现）
├── z-rpc-api/                       # Invoker / Invocation / RpcInvocation / Result / Filter / Protocol / ProxyFactory 接口 + JdkProxyFactory + Exporter + Listener
├── z-rpc-serialize/                 # 5 个 Serialization 实现 + SerializationFactory（java/json/hessian2/kryo/protobuf）
├── z-rpc-protocol/                  # 26 字节定长头 ZRpcMessageEncoder / ZRpcMessageDecoder + ZRpcProtocol / ZRpcProtocolImpl + ZRpcMessage
├── z-rpc-remoting/                  # RpcServer / RpcClient + 10 字节帧 Encoder/Decoder + RpcServerHandler / RpcClientHandler / RpcRequest / RpcResponse / RpcClientHolder
├── z-rpc-registry/                  # RegistryService + InMemoryRegistryService + ZConfigRegistry（z-config 命名适配） + ZCoordRegistry（z-coord 适配） + RpcRegistry + InMemoryRpcRegistry + ServiceInstance + NotifyListener（+ 一个 .java.disabled）
├── z-rpc-cluster/                   # 5 Cluster + 3 LoadBalance + Directory / AbstractDirectory / StaticDirectory / Router + discovery 子包（InstanceLoadBalancer 一族 + ServiceDiscovery）
├── z-rpc-filter/                    # 4 个 Filter（暂无装配点）
├── z-rpc-mock/                      # GenericService 一个接口
├── z-rpc-metrics/                   # Histogram / MetricsCollector / MetricsReporter
├── z-rpc-async/                     # RpcContext / DefaultFuture
├── z-rpc-core/                      # ServiceConfig / ReferenceConfig / RegistryDirectory + 5 份 cluster 类型副本
├── z-rpc-spring-boot-starter/       # @ZRpcService / @ZRpcReference / @EnableZRpc / ZRpcProperties / 六个 AutoConfiguration / Exporter / Injector / FrameworkInitializer
├── z-rpc-examples/                  # ❌ 不在 reactor：聚合 pom（子模块 user-service / order-service，都是 Spring Boot 应用）
├── z-rpc-admin/                     # ❌ 不在 reactor：Spring Boot 控制台后端，19090（`z-config-client` 依赖注释着）
├── z-rpc-admin-frontend/            # ❌ 不在 Maven：React 19 + AntD 6 + Vite 5 前端，5173
└── _doc/                            # 见文末「文档目录」
```

### 模块与 reactor 状态

| 模块 | 在 reactor | 已上 Central | 里面真实存在的东西 |
|---|---|---|---|
| `z-rpc-common` | ✅ | ✅ 1.0.4 | `URL` / `Node` / `RpcException` / `RpcConstants` / `ProtocolConstants`（`Result` 不在这、在 `z-rpc-api`） |
| `z-rpc-spi` | ✅ | ✅ 1.0.4 | `@SPI` / `@Adaptive` / `@Activate` / `ExtensionLoader` / `ExtensionFactory` / `SpiExtensionFactory` / `AdaptiveExtensionFactory` |
| `z-rpc-api` | ✅ | ✅ 1.0.4 | `Invoker` / `Invocation` / `RpcInvocation` / `Result` / `Listener` / `Filter` / `Protocol` / `ProxyFactory` / `Exporter` 接口 + `JdkProxyFactory` |
| `z-rpc-serialize` | ✅ | ✅ 1.0.4 | 5 个 `Serialization` 注册项（java / json / hessian2 / kryo / protobuf）+ `SerializationFactory` |
| `z-rpc-protocol` | ✅ | ✅ 1.0.4 | 26 字节定长头的 `ZRpcMessageEncoder` / `ZRpcMessageDecoder` + `ZRpcProtocol` / `ZRpcProtocolImpl` / `ZRpcMessage` |
| `z-rpc-remoting` | ✅ | ✅ 1.0.4 | `RpcServer` / `RpcClient` + 10 字节帧的 `RpcMessageEncoder` / `RpcMessageDecoder` / `RpcServerHandler` / `RpcClientHandler` / `RpcRequest` / `RpcResponse` / `RpcClientHolder` |
| `z-rpc-registry` | ✅ | ✅ 1.0.4 | `RegistryService` + `InMemoryRegistryService` + `ZConfigRegistry`（z-config 命名服务适配） + `ZCoordRegistry`（z-coord 适配：租约保活、前缀 Watch 订阅），经 `z.rpc.registry.type` 由 starter 装配；`RpcRegistry` + `InMemoryRpcRegistry` + `ServiceInstance` + `NotifyListener`（`ZkNamingRpcRegistry` 源码仍是 `.java.disabled`） |
| `z-rpc-cluster` | ✅ | ✅ 1.0.4 | 5 个 `Cluster`、3 个 `LoadBalance`、`Directory` / `AbstractDirectory` / `StaticDirectory` / `Router`；另有 `discovery` 子包 |
| `z-rpc-filter` | ✅ | ✅ 1.0.4 | **4** 个 Filter：`ConsumerTraceFilter` / `MonitorFilter` / `ProviderContextFilter` / `ProviderMonitorFilter` |
| `z-rpc-mock` | ✅ | ✅ 1.0.4 | **1 个接口** `GenericService`，无实现、无代理工厂 |
| `z-rpc-metrics` | ✅ | ✅ 1.0.4 | `Histogram` / `MetricsCollector` / `MetricsReporter` |
| `z-rpc-async` | ✅ | ✅ 1.0.4 | `RpcContext`（traceId + attachments）/ `DefaultFuture` |
| `z-rpc-core` | ✅ | ✅ 1.0.4 | `ServiceConfig` / `ReferenceConfig` / `RegistryDirectory` + `com.zifang.z.rpc.cluster` 包的 5 份副本 |
| `z-rpc-spring-boot-starter` | ✅ | ✅ 1.0.4 | `@ZRpcService` / `@ZRpcReference` / `@EnableZRpc` / `ZRpcProperties` + 六个 AutoConfiguration + Exporter / Injector / FrameworkInitializer |
| `z-rpc-examples` | ❌ 注释掉 | ❌ 404 | 聚合 pom（子模块 `user-service` / `order-service`） |
| `z-rpc-admin` | ❌ 注释掉 | ❌ 404 | Spring Boot 后端，监听 **19090**（`server.port`） |
| `z-rpc-admin-frontend` | ❌ 不是 Maven 模块 | ❌ 无 Maven 坐标 | React 18 + AntD 5 + Vite 5，监听 **5173** |

> 三个"不在 reactor"的目录**都没有** `maven.deploy.skip`（本仓 `<modules>` 直接把它们排除掉，
> 反应堆不遍历、deploy 阶段自然不会走到它们；根 pom 的 `<dependencyManagement>` 注释里也明写
> "不给 `z-rpc-admin` 钉 `${project.version}`"）。

### 同名包 `com.zifang.z.rpc.cluster` 的重复份

`z-rpc-core/src/main/java/com/zifang/z/rpc/cluster/` 下有 `Cluster` / `Directory` / `AbstractDirectory` /
`Router` / `FailoverCluster` 五个类型，与 `z-rpc-cluster` 里的**同名同包**：core 那份是修复前的快照，
唯一有差异的正是 `Cluster.java` —— 它少了 `@SPI("failover")` 那两行（cluster 那份有）。
依赖 `z-rpc-core` 的进程里 core 自己的 classes 在 classpath 上排第一，加载到的就是**没注解的那份**，
于是 `ExtensionLoader.getExtensionLoader(Cluster.class)` 在 core 及其下游（含 starter）照样抛
`is not annotated with @SPI`（报告 N12，两条 `bug_` 用例钉着；删哪一边是模块边界决策，见报告 §8 第 7 条）。

---

## 🔧 技术栈

| 层级 | 技术 | 版本来源 |
|------|------|----------|
| 语言 / 运行时 | Java 8 | 根 pom `<compile.version>8</compile.version>` + `maven-compiler-plugin:3.8.0`（父链下发的是 `maven.compiler.source/target`，本仓这一格不删） |
| 框架 | Spring Boot 2.7.18 | 由 `z-boot-parent` 自带地板供；`z-rpc-spring-boot-starter` 与 `z-rpc-admin` 里字面写 `2.7.18` |
| 网络层 | Netty 4.1.138.Final | 由地板 import 的 `io.netty:netty-bom` 供；`z-rpc-remoting` 直引 `netty-all` |
| 序列化 | Hessian 4.0.66 · Kryo 5.5.0（+ `objenesis` 顶到 3.3）· protobuf-java 3.25.5 · Jackson 2.18.9 | `hessian` / `kryo` 本仓自钉（地板 0 条）；Jackson 由 `z-util-core` 传递来 2.18.9、地板 jackson-bom 是 2.18.6 更低 ⇒ 本仓按坐标写直接条目顶住；protobuf 走地板 |
| 日志 | slf4j 1.7.36 · log4j-api / log4j-core / log4j-to-slf4j **2.17.2**（本仓按坐标钉住） | 地板把 log4j 系列钉在 2.25.4，本仓基线 tree 是 2.17.2（`core` / `remoting` / `starter` 直引），抬 log4j 要连 Java 8 字节码兼容一起验 ⇒ 迁移零漂移 |
| SPI | 自研 `ExtensionLoader`，资源目录 `META-INF/z-rpc/`（带连字符） | `z-rpc-spi/ExtensionLoader.java` |
| 测试 | JUnit 5.8.2 + `junit-platform` 1.8.2 + `opentest4j` / `apiguardian`（跟着 jupiter 原值） | 地板 `junit-bom` 是 5.9.3，会动到用例发现与计数 ⇒ 逐坐标钉住基线；`maven-surefire-plugin:2.22.2` 显式钉版本（Maven 3.6.x 默认 2.12.4 不认识 JUnit 5） |
| 构建 | Maven（后端）· flatten-maven-plugin 1.5.0（`flattenMode=oss`，常开、不挂 `central` profile） | 本仓自声明补齐：`z-boot-parent` 的 flatten 声明带 `<inherited>false</inherited>`，父链传不下来 |
| 发布 profile | `-Pcentral`：补 `maven-source-plugin` / `maven-javadoc-plugin` / `maven-gpg-plugin` + `central-publishing-maven-plugin:0.7.0`，把 `maven-deploy-plugin` 关掉 | 日常 `mvn install` / `mvn test` **不需要**带这个 profile |
| 控制台前端 | React 19.3 · AntD 6.6 · React Router 7.18 · Vite 5.4 · TypeScript 5.9 · zustand 4.5 · echarts 5.6 · dayjs · axios · @yuku123/z-frontend-common 1.1.2（共享 UI 基座：EmptyState / ErrorState / LoadingState / SearchInput / TableToolbar / GradientStatCard / EChartsChart） | `z-rpc-admin-frontend/package.json` |

---

## 🚀 快速开始

### 编译

```bash
mvn -B clean install -DskipTests
```

第三方版本走父链：`z-boot-parent:1.2.4`（第三方地板与兄弟仓权威表均已并入 parent 自身）。
本仓 `<properties>` 只保留五格自钉：`compile.version` / `hessian.version` / `kryo.version` / `log4j.version` / `junit.version`；
其余（netty / spring-boot / z-util / protobuf / slf4j / jackson）由父链下发。
若构建报找不到 parent，先确认本地/镜像能解析到 `io.github.yuku123:z-boot-parent:1.2.4`。

### 5 分钟接入：Spring Boot 注解驱动（最常见）

`z-rpc-spring-boot-starter` 只带 `spring-context`，**不含 Web**；下面的 `@RestController` 示例
需要自己引入 `spring-boot-starter-web`。

```xml
<dependency>
    <groupId>io.github.yuku123</groupId>
    <artifactId>z-rpc-spring-boot-starter</artifactId>
    <version>1.0.4</version>
</dependency>
```

**服务端（提供方）** —— `@ZRpcService` 本身已元标注 `@Component`，但**光打它还不够**：
注入器/导出器由 `@EnableZRpc` 装配，所以启动类上要有 `@EnableZRpc`（报告 §7 第 4/16 行）。

```java
// 1. 定义接口（提供方与消费方共享）
public interface UserService {
    User findById(long id);
    List<User> findByIds(List<Long> ids);
}

// 2. 服务端实现（`@ZRpcService` 的 11 个属性里，只有 `interfaceClass` 与 `version` 有落点）
@ZRpcService(interfaceClass = UserService.class, version = "1.0.0")
public class UserServiceImpl implements UserService {
    @Override public User findById(long id) { return new User(); }
    @Override public List<User> findByIds(List<Long> ids) { return new ArrayList<User>(); }
}

// 3. 启动类
@SpringBootApplication
@EnableZRpc(scanBasePackages = "com.example.user")
public class UserProviderApp {
    public static void main(String[] args) {
        SpringApplication.run(UserProviderApp.class, args);
    }
}
```

`application.yml` —— 下面这份**只列 `ZRpcProperties` 真实存在的 key**（前缀 `z.rpc`，
六个嵌套 `application` / `registry` / `server` / `consumer` / `provider` / `protocol`，共 33 个叶子）：

```yaml
z:
  rpc:
    enabled: true
    application:
      name: user-service
      version: 1.0.0
      organization: example
    registry:
      enabled: true
      type: z-config          # 或 in-memory / z-coord；写清单里没有的名字会启动失败（fail-fast）
      address: 127.0.0.1:8084 # z-config Naming 服务端地址（z-coord 时是 z-coord 端点列表 host:port,host:port）
      namespace: public
    server:
      enabled: true
      host: 0.0.0.0
      port: 20880
      threads: 200
      ioThreads: 0
      payload: 8388608
    protocol:
      name: z-rpc            # Protocol SPI 目前只有这一项
      port: 20880
      serialization: java    # 线上真正用的是 Java 原生序列化，见"协议"一节
    provider:
      timeout: 3000
      threads: 200
      delay: 0
      weight: 100
      async: false
      token: false
      serialization: java
```

> 上一版 README 列过的 `z.rpc.port` / `z.rpc.serialize` / `z.rpc.cluster` / `z.rpc.loadbalance` /
> `z.rpc.retries` / `z.rpc.timeout` / `z.rpc.group` / `z.rpc.filter.enabled` / `z.rpc.metrics.*` /
> `z.rpc.client.*` / `z.rpc.server.threads.boss|worker|business` / `z.rpc.server.channel.*` /
> `z.rpc.registry.group|username|password` / `z.rpc.mock-default` / `z.rpc.rest-port`
> **都不是 `ZRpcProperties` 的字段**；Spring Boot 的 relaxed binding 对未知 key 静默忽略，
> 照旧文档写不会报错、只会无声丢掉。上面这份 yml 与下面「配置项到底哪些有落点」那张表都是
> 反射 `ZRpcProperties` 逐 getter 读出来的。

**客户端（消费方）**

```java
@RestController
public class UserController {

    @ZRpcReference(version = "1.0.0", url = "z-rpc://127.0.0.1:20880")
    private UserService userService;     // 远程代理，像本地 bean 一样用

    @GetMapping("/users/{id}")
    public User get(@PathVariable long id) {
        return userService.findById(id); // 走 RPC
    }
}
```

`url` 是**直连**；直连之外，注册中心那条路分两半（2026-12-20 接线轮；`z-coord` 项于 2026-12-22 轮补上）：

- **starter 装配侧**：`z.rpc.registry.*` 四个 key 都有落点了 —— `ZRpcRegistryAutoConfiguration`
  按 `z.rpc.registry.type` 装配 `RegistryService` bean：`z-config`（默认值）⇒ `ZConfigRegistry(address, namespace)`
  （构造期**不打网络**，首次 register / subscribe 才真连 z-config 服务端）；`in-memory` ⇒ 进程内
  `InMemoryRegistryService`；`z-coord` ⇒ `ZCoordRegistry(address, namespace)`（`address` 为 z-coord 端点列表，
  构造期同样不打网络；租约保活、前缀 Watch 订阅）；其他值走 `META-INF/z-rpc/com.zifang.z.rpc.registry.RegistryService` 清单，
  清单里没有就**启动失败**（fail-fast，不静默降级）。`defaultTypeAssemblesZConfigRegistry` /
  `inMemoryTypeAssemblesInMemoryService` / `zCoordTypeAssemblesZCoordRegistry` /
  `disabledFlagLeavesNoBean` / `unknownTypeFailsFastWithKnownNames` 四条装配用例钉着这几条分支。
- **core 声明式 API 侧（本轮未动）**：`ServiceConfig.registerToRegistry()` 里 `registryService` 仍只能
  `setRegistryService(..)` 手工注入，注册失败由 `getLastRegistrationFailure()` 记账；
  `ReferenceConfig` 注册中心模式的自初始化那行仍是注释状态 —— `@ZRpcReference` 不带 `url` 时
  依旧只有直连可用（报告 N13 / §2）。

端到端证据（两个真 JVM：Ubuntu 18.04 / JDK 1.8.0_362）：`order-service` 经
`@ZRpcReference(url = "zrpc://127.0.0.1:20880")` 取回**只存在于 `user-service` 进程内存里的**
`userName='Alice'`（报告 §9.5–§9.8）。

### API 直连（不依赖 Spring）

`RpcClient` 只发 `RpcRequest`、**不给接口代理**；要拿到能按接口调的 `Invoker`，走 `Protocol` SPI：

```java
// 服务端：一台真实监听的 RpcServer
RpcServer server = new RpcServer("0.0.0.0", 20880);
server.registerService(UserService.class, new UserServiceImpl());
server.start();                       // throws InterruptedException

// 客户端：经 Protocol SPI 得到 Invoker，自己拼 Invocation
ZRpcProtocolImpl protocol = new ZRpcProtocolImpl();
URL provider = new URL("z-rpc", "127.0.0.1", 20880, UserService.class.getName());
Invoker<UserService> invoker = protocol.refer(UserService.class, provider, null);
Result r = invoker.invoke(new RpcInvocation(UserService.class.getName(), "findById",
        new Class<?>[] { long.class }, new Object[] { 1001L }));
Object value = r.getValue();
invoker.destroy();
server.stop();
```

`registerService(Class, Object)` 注册的是**裸接口名**；要把版本并进路由键得用
`register(Class, Object, String version)`（键形如 `接口全名:version`，`RpcServer.serviceKey(..)`
就是这条规则的出处）。两条路都不合版本那条的坑见报告 N14。
`Invoker.invoke(..)` 声明 `throws Throwable` —— 业务异常不保证被包成 `RpcException`，
上层按 `RpcException` catch 会漏（报告 N16 最后一条）。

### 声明式 API（`ServiceConfig` / `ReferenceConfig`）

**所有 setter 都返回 `void`**（`ServiceConfig` 20 个 setter、`ReferenceConfig` 同理），
方法名也是 `setInterfaceClass` 而不是 `setInterface`，所以链式写法不可能成立：

```java
ServiceConfig<UserService> service = new ServiceConfig<UserService>();
service.setInterfaceClass(UserService.class);
service.setRef(new UserServiceImpl());
service.setPort(20880);
service.export();                      // ⚠ bind 失败也返回，见下方警告

ReferenceConfig<UserService> ref = new ReferenceConfig<UserService>();
ref.setInterfaceClass(UserService.class);
ref.setUrl("z-rpc://127.0.0.1:20880");
UserService proxy = ref.get();
Object one = proxy.findById(1001L);
ref.destroy();
service.unexport();
```

两条实测警告：

- `export()` 在端口被占、bind 失败时**照样返回并把 `exported` 置 true**（报告 N18 `bug_exportLiesWhenBindFails`）。
- `ReferenceConfig.destroy()` 会去 `destroy` 那个 **SPI 单例** registry，同 JVM 里其他引用者的注册/订阅一起失效（报告 N18 `bug_destroyTakesDownSharedRegistry`）。

### 跑示例（两个 Spring Boot 应用，跨进程 E2E）

`z-rpc-examples` 不在 reactor 里，且它的两个子模块都**不在 Maven Central**
（`io.github.yuku123:z-rpc-examples:1.0.4` 与 `z-rpc-examples/user-service` / `order-service` 的 pom 均 404）；
本仓根 pom 的 `<dependencyManagement>` 里也没有给 `z-rpc-examples` 钉 `${project.version}`。
在干净机器上 `mvn -B spring-boot:run` 需要先能解析到本仓构件。跑通后的形状（已实测）：

```bash
# 终端 1（提供方）
cd z-rpc-examples/user-service && mvn -B spring-boot:run     # HTTP 20881 · RPC 20880
# 终端 2（消费方）
cd z-rpc-examples/order-service && mvn -B spring-boot:run    # HTTP 20890，`z.rpc.server.enabled: false`

curl "http://localhost:20890/order/create?userId=1&amount=99.9"
curl "http://localhost:20890/order/user/1"
```

返回体里的 `userName` 只存在于 `user-service` 进程的内存中 —— 能取回即证明跨进程调用成立：

```json
{"id":1001,"userId":1,"userName":"Alice","amount":99.9,"status":"CREATED"}
```

### 控制台

```bash
cd z-rpc-admin && mvn -B spring-boot:run                     # http://localhost:19090
cd z-rpc-admin-frontend && npm install && npm run dev        # http://localhost:5173
```

上一版 README 写 admin 在 9090 —— `z-rpc-admin/src/main/resources/application.yml` 里是 **19090**。
`z-rpc-admin` 不在 reactor，且它 pom 里的 `z-config-client` 依赖是**注释状态**（该构件未上 Central），
单独跑 admin 时不需要它也能起（`spring-boot-maven-plugin:2.7.18` 已声明 mainClass
`com.zifang.z.rpc.admin.ZRpcAdminApplication`）。

---

## 🧩 SPI 扩展机制

`@SPI` 只能标在**接口**上，值是该接口的默认实现 key（`@SPI("failover")`）；`Scope` 枚举与
`@Spi(scope = ..)` 这种写法在仓库里不存在（旧 README 的 Case 6 就是这么写的，编译不过）。

扩展点资源目录是 **`META-INF/z-rpc/`**（带连字符）。上一版在"微内核 + SPI"一节写的
`META-INF/zrpc/` 在仓库里不存在，两处混用会让自定义扩展静默加载不到。
`ExtensionLoader` **不走 JDK `ServiceLoader`**（`src/main` 里 `ServiceLoader` 命中 0 行），
它自己读上面那个目录下的清单文件；每一行形如 `key=全类名`。

| 扩展点 | 定义位置 | 清单文件所在 | 已注册实现 | key |
|---|---|---|---|---|
| `com.zifang.z.rpc.api.Protocol` | `z-rpc-api` | `z-rpc-protocol/src/main/resources/META-INF/z-rpc/` | **1** | `z-rpc` |
| `com.zifang.z.rpc.api.ProxyFactory` | `z-rpc-api` | `z-rpc-api/src/main/resources/META-INF/z-rpc/` | **1** | `jdk` |
| `com.zifang.z.rpc.cluster.Cluster` | `z-rpc-cluster` / `z-rpc-core`（两份同名，见上） | `z-rpc-cluster/src/main/resources/META-INF/z-rpc/` | **5** | `failover` / `failfast` / `failsafe` / `failback` / `broadcast` |
| `com.zifang.z.rpc.loadbalance.LoadBalance` | `z-rpc-cluster` | `z-rpc-cluster/src/main/resources/META-INF/z-rpc/` | **3** | `random` / `roundrobin` / `leastactive` |
| `com.zifang.z.rpc.filter.Filter` | `z-rpc-api` | `z-rpc-filter/src/main/resources/META-INF/z-rpc/` | **4** | `consumer-trace` / `monitor` / `provider-context` / `provider-monitor` |
| `com.zifang.z.rpc.serialize.Serialization` | `z-rpc-serialize` | `z-rpc-serialize/src/main/resources/META-INF/z-rpc/` | **5** | `java` / `json` / `hessian2` / `kryo` / `protobuf` |
| `com.zifang.z.rpc.registry.RegistryService` | `z-rpc-registry` | `z-rpc-registry/src/main/resources/META-INF/z-rpc/` | **3** | `in-memory` / `z-config` / `z-coord` |

`RegistryService` 清单里 `zknaming` 一行仍是注释状态（`ZkNamingRpcRegistry` 源码还是 `.java.disabled`）；
`z-config` 一行已是**真注册** —— `ZConfigRegistry` 已恢复编译并适配 z-config 客户端 1.0.12
（依赖 `io.github.yuku123:z-config-client`，版本由父链 z-boot-parent DM 下发），无参构造按客户端默认值
（`127.0.0.1:8888` / `public`）实例化，供 SPI 反射加载；带配置的实例化走 starter 装配（见快速开始一节）。

**加一个自定义 `RegistryService`**：

```java
public class MyRegistryService implements RegistryService {
    @Override public void register(URL url) {}
    @Override public void unregister(URL url) {}
    @Override public void subscribe(URL url, NotifyListener listener) {}
    @Override public void unsubscribe(URL url, NotifyListener listener) {}
    @Override public List<URL> lookup(URL url) { return new ArrayList<URL>(); }
    @Override public void destroy() {}
}
```

`META-INF/z-rpc/com.zifang.z.rpc.registry.RegistryService`：

```
in-memory=com.zifang.z.rpc.registry.InMemoryRegistryService
z-config=com.zifang.z.rpc.registry.ZConfigRegistry
z-coord=com.zifang.z.rpc.registry.ZCoordRegistry
my-registry=com.example.MyRegistryService
```

`RegistryService` 接口上已有 `@SPI("in-memory")`，新增实现不需要改接口。加载侧一切正常
（`getExtension("my-registry")` 拿得到实例、按名字缓存成单例），消费它的两条路：
把 `z.rpc.registry.type` 写成 `my-registry`，starter 的 `ZRpcRegistryAutoConfiguration` 会从同一份清单
装配它；core 声明式 API 侧则要自己 `setRegistryService(..)` 手工注入 `ServiceConfig` / `ReferenceConfig`
（这正是报告 `registryModeWorksWhenHandWired` 跑通的方式）。

**加一个自定义 Filter**：

```java
@Activate(group = "consumer", order = 50)
public class MyFilter implements Filter {

    @Override
    public Result invoke(Invoker<?> invoker, Invocation invocation) throws Throwable {
        long start = System.currentTimeMillis();
        try {
            return invoker.invoke(invocation);
        } finally {
            System.out.println("RT=" + (System.currentTimeMillis() - start));
        }
    }
}
```

`META-INF/z-rpc/com.zifang.z.rpc.filter.Filter` 加一行 `my=com.example.filter.MyFilter`。

**但当前没有任何一处生产代码装配过滤器链**，所以这个 Filter 写出来不会被调用（报告 N19，10 条全绿钉着）：
`getActivateExtension` 在 `src/main` 的调用点是 **0**（唯一的定义在 `ExtensionLoader` 自己文件里）；
库里没有"链对象"，责任链只有一个返回 `List` 的加载器，没有任何东西按 order 把 `Invoker` 包起来；
真实服务端 `RpcServerHandler` 是拿 `RpcRequest` 直接反射调 POJO。另外 `getActivateExtension()` 还叠了一个
加载时序 bug：`cachedActivates` 只在 `loadExtensionClasses()` 里填，冷 loader 上它永远返回空，
必须先碰一次别的 API 才有内容（报告 H5）。`@Activate` 的三个属性（`group` / `value` / `order`）真实存在
且运行时读得到，只是没人用。

---

## 📡 协议与帧格式

**线上跑的帧是 10 字节**（`z-rpc-remoting/RpcMessageEncoder.java`）：
`ZRPC`(4B 魔数) + version(1B) + msgType(1B) + bodyLen(4B)，body 走 **Java 原生序列化**（`AC ED` 开头）；
`RpcMessageDecoder` 继承 `LengthFieldBasedFrameDecoder(maxFrame=10MB, lengthFieldOffset=6, lengthFieldLength=4)`，
`HEADER_SIZE = 10`。这是唯一被真实 socket 往返验证过的一套（报告编解码轮 / `RpcMessageCodecTest` 18 条）。

`z-rpc-protocol` 里另有**第二套离线编解码器**，定长头 **26 字节**
（`ProtocolConstants.HEADER_LENGTH = 26`；上一版写 24，那 2 字节的差会让半包停在 24/25 字节时
抛 `IndexOutOfBoundsException`，已修，报告 H1）：

```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                    Magic Number (0x5A525043 "ZRPC")          |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|Ver (1B)  |MsgType(1B)|SerId(1B)|Cmp(1B)|     Status (2B)     |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                    Request ID (8 bytes)                       |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                    Body Length (4 bytes)                      |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
| Header Length (2B) |   Reserved (2B)                          |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

别把两边读数混着读：`FrameCodecTest` 的 17 条钉的是 26 字节那套，
生产 `RpcClient` / `RpcServer` 走的是 10 字节那套。
**`dubbo` 与 `http` 两种协议没有实现**（`Protocol` SPI 只有 `z-rpc` 一个 key），
所以旧 README 的"多协议端口：单服务同时监听 zrpc + http"与"通过 Rest 调用（dubbo 兼容）"不成立。

---

## 🔍 配置项到底哪些有落点（33 个 key 逐个判）

`application.yml` 的 key **都真实存在**（`ZRpcProperties` 反射遍历得 33 个叶子），但"存在"和
"起作用"是两件事。这张表按**谁真的读了它**分三档，判据全在 `ConfigLandingContractTest` 里，不是数出来的：

- **真用**：值流进了装配决策或构造参数（`z.rpc.enabled` 与 `z.rpc.registry.enabled` / `server.enabled`
  走 `@ConditionalOnProperty` 与 `if` 分支决定 bean 在不在；`server.host` / `server.port` 是
  `new RpcServer(..)` 的实参；`z.rpc.registry.type` / `address` / `namespace` 是
  `ZRpcRegistryAutoConfiguration` 装配 `ZConfigRegistry` 的实参）。
- **只进横幅**：只在 `ZRpcFrameworkInitializer` 的 `log.info` 里被读了一次，打印完就没人管 ——
  改它只会改变启动日志的字样。
- **没人读**：全仓 `src/main` 里连 `get<Group>().get<Key>()` 这条链都搜不到，纯装饰。

| key | 类型 | 默认值 | 落点 |
|---|---|---|---|
| `z.rpc.application.name` | String | z-rpc-app | 只进横幅 |
| `z.rpc.application.organization` | String | zifang | 只进横幅 |
| `z.rpc.application.version` | String | 1.0.0 | 只进横幅 |
| `z.rpc.consumer.async` | boolean | false | 没人读 |
| `z.rpc.consumer.check` | boolean | false | 没人读 |
| `z.rpc.consumer.cluster` | String | failover | 只进横幅 |
| `z.rpc.consumer.connections` | int | 1 | 没人读 |
| `z.rpc.consumer.loadbalance` | String | random | 只进横幅 |
| `z.rpc.consumer.retries` | int | 2 | 没人读 |
| `z.rpc.consumer.serialization` | String | hessian2 | 没人读 |
| `z.rpc.consumer.timeout` | int | 3000 | 只进横幅 |
| `z.rpc.enabled` | boolean | true | 真用 |
| `z.rpc.protocol.compressThreshold` | int | 1024 | 没人读 |
| `z.rpc.protocol.name` | String | z-rpc | 只进横幅 |
| `z.rpc.protocol.port` | int | 20880 | 没人读 |
| `z.rpc.protocol.serialization` | String | hessian2 | 只进横幅 |
| `z.rpc.provider.async` | boolean | false | 没人读 |
| `z.rpc.provider.delay` | int | 0 | 没人读 |
| `z.rpc.provider.serialization` | String | hessian2 | 没人读 |
| `z.rpc.provider.threads` | int | 200 | 没人读 |
| `z.rpc.provider.timeout` | int | 5000 | 没人读 |
| `z.rpc.provider.token` | boolean | false | 没人读 |
| `z.rpc.provider.weight` | int | 100 | 没人读 |
| `z.rpc.registry.address` | String | 127.0.0.1:8084 | 真用 |
| `z.rpc.registry.enabled` | boolean | true | 真用 |
| `z.rpc.registry.namespace` | String | public | 真用 |
| `z.rpc.registry.type` | String | z-config | 真用 |
| `z.rpc.server.enabled` | boolean | true | 真用 |
| `z.rpc.server.host` | String | 0.0.0.0 | 真用 |
| `z.rpc.server.ioThreads` | int | 8 | 没人读 |
| `z.rpc.server.payload` | int | 8388608 | 没人读 |
| `z.rpc.server.port` | int | 20880 | 真用 |
| `z.rpc.server.threads` | int | 200 | 没人读 |

**8 真用 / 8 只进横幅 / 17 没人读。**
这仓的 yaml 面比它的行为面大得多：上一版 README 那些**根本不存在**的 key 至少还有报错的机会，
而这一张表里"没人读"的 17 个是**真实存在、静默无效**，更难发现。
默认值与类型不是抄的，是用例里 `newInstance()` 之后逐个 getter 读出来的，写错一个字这条就红。

---

## 🔍 注解属性到底哪些有落点

这张表是照 `ZRpcServiceExporter` 与 `ZRpcReferenceInjector` 的实测写的，不是照注解声明写的
（报告 H8 / H9 / N15）：

| 注解 | 属性总数 | 有落点 | 没有落点 |
|---|---|---|---|
| `@ZRpcService` | 11 | `interfaceClass` / `version` | `interfaceName` / `group` / `weight` / `delay` / `timeout` / `retries` / `loadbalance` / `cluster` / `async` |
| `@ZRpcReference` | 17 | `interfaceName` / `version` / `group` / `timeout` / `retries` / `loadbalance` / `cluster` / `registry` / `url` / `async` / `oneway` | `interfaceClass` / `check` / `lazy` / `connections` / `client` / `serialization` |

判据（不是文字，是跑得动的）：**有落点 = 这个属性在对应处理器源码里以 `annotation.<属性>()` 被读到
至少一次；没有落点 = 0 次**。两列的名字合起来必须**正好等于** `ZRpcService.class.getDeclaredMethods()`
的名字集合（**逐个名字比，不比个数**），"属性总数"那一列也必须等于反射出来的数量 —— 全在
`ConfigLandingContractTest` 里。

- `@ZRpcService` 的 `interfaceClass` 算有落点：不写则取实现类的唯一接口，多接口全导。剩下 9 个放不进去 ——
  `RpcServer` 的三个 `register*` 重载（`registerService(Class, Object)` / `registerService(String, Object)` /
  `register(Class, Object, String)`）里**没有任何 int/long 参数位**可放，这条也是反射量的。
- **`@ZRpcReference` 的 `interfaceClass` 是本轮从"有落点"列挪出来的**：注入器调的是
  `buildReferenceConfig(annotation, field.getType())`，整个文件里 `annotation.interfaceClass()` 命中 **0** 次 ——
  接口取的是**字段声明类型**，注解里那个 `Class` 从来没被读过。证据用例：字段声明成 `Alpha`
  而注解写 `interfaceClass = Beta.class`，`ReferenceConfig.getInterfaceClass()` 回来的是 `Alpha`
  （`bug_annotationInterfaceClassIsNeverRead`）。
- `check` / `lazy` / `connections` / `client` / `serialization` 这 5 个在 `ReferenceConfig` 里
  **field / setter / getter 全 0 命中**（上一版这里写的是"5 个里 4 个"，实测是 5 个都没有）；
  搬过去的 `timeout` / `cluster` / `loadbalance` / `retries` 下游没人读。

`@ZRpcReference` 的 `check` 默认 `true` 完全不起作用：对一个必连不上的 `zrpc://127.0.0.1:1`，
注入器照样返回 JDK 代理，故障被推迟到首次调用（报告 `bug_deadUrlStillYieldsProxy`）。

**而"当场就失败"的那一类更安静**：`injectField` 的 `catch` 里只有一行 `log.error`，所以字段声明类型
不是接口（`ReferenceConfig.checkConfig()` 抛 `Interface class must be an interface`）、或 `url` 的端口
写成一个词（`URL.valueOf` 抛 `NumberFormatException`）时，**容器照样启动成功、bean 照样交付，
只有那个字段是 `null`** —— 注入器上没有任何地方留下"刚才有一次没注入上"的可编程痕迹
（`bug_injectionFailureIsSwallowedIntoANullField`、`bug_swallowedFailureLeavesNoProgrammaticTrace`）。
另一个方向是同接口的两个字段：两支各拿一个 JDK 代理，而 `registerAsBean` 按接口全名去重 ⇒
**容器里只有第一个**，`@Autowired` 到的和写在第二个字段里的不是同一个对象
（`bug_secondFieldOfSameTypeKeepsAProxyTheContainerNeverSees`）。

---

## 🔌 admin / examples HTTP 端点

`z-rpc-admin` 与 `z-rpc-examples` 都**不在 reactor、也不在 Central**（1.0.4 pom 均 404），
列在这里是为了让"跑控制台 / 跑示例"这两步能落到具体 URL 上。

| 路径 | 归属 | Controller |
|------|------|------------|
| `GET /api/admin/dashboard/overview` | `z-rpc-admin` | `AdminController` |
| `GET /api/admin/services` | 同上 | 同上 |
| `GET /api/admin/services/{serviceKey}` | 同上 | 同上 |
| `GET /api/admin/providers` | 同上 | 同上 |
| `GET /api/admin/services/{serviceKey}/metrics` | 同上 | 同上 |
| `GET /api/admin/traces` | 同上 | 同上 |
| `POST /api/admin/metrics/push` | 同上 | 接收 `MetricsPushRequest`（**库里没有代码往这里发**，见"还没做"） |
| `POST /api/admin/providers/register` | 同上 | 同上 |
| `POST /order/create` | `z-rpc-examples/order-service` | `OrderController` |
| `GET /order/user/{userId}` | 同上 | 同上 |

---

## 🧪 测试

```bash
mvn -B clean test                          # 反应堆 14 个模块
cd z-rpc-admin && mvn -B clean test        # admin 不在 reactor，要单独跑
```

**最近一次实跑读数**（2026-12-20 注册中心接线轮之后；本机 macOS / JDK 25 一跑；
上一轮的两机对读数与逐模块分布见
[`_doc/005_testing/01-test-report.md`](_doc/005_testing/01-test-report.md)）：

- **592 条用例 = 反应堆 580 + admin 12**（admin 未复跑，12 是上一轮读数）
- 58 个测试源文件（576 个 `@Test` / `@ParameterizedTest` 标注）/ 48 个 surefire 报告类
- `fail / error / skip` 全 0

> 上一版这里的读数（571 = 559 + admin 12 / 55 个文件 / 555 个标注 / 46 个报告类）是 2026-09-27 轮的，
> 且其中 559 / 46 两个数本就已与 surefire 现算对不上（N52 说的"手抄数必漂"）。
> 2026-12-20 轮恢复了 `ZConfigRegistry`、接线 starter 装配（`*/src/main` 与测试代码都有改动），
> 还顺手修了 N61——filter 模块三条 MDC 用例自 log4j 2.26.1 抬版起、在仅 log4j-api 的测试类路径上
> 一直红着（抬版后没人复跑全量）；取证与修法记在 `_doc/005_testing/01-test-report.md` 本轮的 §27。
> z-coord 注册中心项（2026-12-22 轮）的改动与读数见同报告的 §28。

**两条硬约束**（写进报告贡献规约）：

- **不要 `mvn install`**（会造出与反应堆分叉的构件）。
- **不要用 `-pl` 单模块跑测试**（会从 `~/.m2` 解析到旧构件，产生假红）。

---

## ❌ 还没做（这些是实测结论，不是计划）

下表每一条都是"旧 README 主张 → 现场搜索反证"的形状，编号对应
[`_doc/005_testing/01-test-report.md`](_doc/005_testing/01-test-report.md)：

| 旧 README 的主张 | 实测 |
|---|---|
| `@ZRpcReference(mock = "true")`、`mockReturn`、`MockFilter`、`mock-default` | `@ZRpcReference` 的 17 个属性里 `mock` 出现 **0** 次；`MockFilter` 类不存在；`ZRpcProperties` 没有 `mock-default` key；`z-rpc-mock` 整模块只有 `GenericService` 一个接口 |
| 泛化调用 `client.createGenericProxy(name, version)` | 没有任何 `createGenericProxy`；`GenericService` 有 `$invoke` / `default $invokeMap` 两个方法，但**没有生产实现、没有代理工厂产出它**；`$invokeMap` 的参数类型是取实参运行时类，子类会被报成子类、`null` 只能报成 `java.lang.Object`（报告 N22） |
| 注册中心 z-config / z-coord / ZK Naming / "未启动时降级为 InMemoryRegistry" | z-config 与 z-coord 半边都已接上（2026-12-20 轮见报告 §27；2026-12-22 轮见报告 §28）：`ZConfigRegistry` 与 `ZCoordRegistry` 均在 `RegistryService` SPI 清单，starter 按 `z.rpc.registry.type` 装配；`ZkNamingRpcRegistry` 仍是 `.java.disabled`；core 侧 `ServiceConfig` / `ReferenceConfig` 的自初始化仍注释着，手工 `setRegistryService` 才有值（N13 未收口）；"未启动时降级"依然不存在 —— type 配错是启动失败，不是静默降级 |
| Prometheus 集成（`z_rpc_*` 指标）、对接 SkyWalking / Jaeger | 全仓 `src/main` 里 `z_rpc` / `prometheus` 命中 **0** 行；链路追踪只有本地 `traceId` 塞 MDC，没有 exporter |
| 指标上报 `Filter → MetricsCollector → MetricsReporter → HTTP POST → z-rpc-admin` | `MetricsReporter` 的"上报"只打日志 —— 直接扫它的 class 字节常量池，`java/net`、`Socket`、`Http`、`admin` **一个都不出现**（N20 `bug_reportingHasNoTransport`）；且 `src/main` 里没有任何地方启动它。admin 侧确实有 `POST /api/admin/metrics/push`，但没人发 |
| 指标表里的 `ConnectionManager` / `HeartbeatReconnector` | 两个类都不存在。真实存在的只有 `Histogram` / `MetricsCollector` / `MetricsReporter`（`z-rpc-metrics`）与 `MonitorFilter` / `ProviderMonitorFilter`（`z-rpc-filter`） |
| 健康检查：心跳 + 离线剔除 | 目录层订阅到空通知时**旧 provider 全部留着**，服务下线在客户端永不生效（N17 `bug_emptyNotificationIsIgnored`）；一次失败把该 invoker 永久打掉且不重建（N17 `bug_oneFailureBricksTheInvoker`） |
| 连接池复用 / `ReferenceCountExchangeClient` / 时间轮 `HashedWheelTimer` | 三个名字在 `src/main` 都不存在。`z.rpc.consumer.connections` 属性有，注入器直接丢弃（H8 余下五项） |
| 灰度发布按 version / group 路由、`z.rpc.weight.<group>` 权重表 | `weight` 是个 map 形 key，`ZRpcProperties` 里只有 `provider.weight`（int）；`group` 在注册中心配置里不存在；声明式导出走的是不带版本的那条注册路径，**版本在两侧各丢一次**，而 `RegistryDirectory` 以 `host:port` 为键，同地址两个版本会塌成一条（N14） |
| 集群容错**六种** / 负载均衡**五种** | `Cluster` SPI 清单只有 5 条（**没有 `available`**）；`LoadBalance` SPI 清单只有 3 条（**没有 `SmoothWeightedRR` / `ConsistentHash`**，`forking` / `consistenthash` 在任何 SPI 清单里都搜不到）。`FailoverCluster` 语义有五处和名字不符，用之前先读报告 N16 |
| 单服务同时监听 `zrpc + http` / Rest 调用（dubbo 兼容） | `Protocol` SPI 只有 `z-rpc` 一个 key，**没有 `dubbo` 也没有 `http`** |
| 性能：单连接 24,000 QPS / P99 1.2ms / 异步 145,000 QPS | 仓内**没有任何基准产物**支撑这些数字（没有 JMH、没有压测脚本、没有结果文件），已从 README 删除；要性能数据请先在 `_doc/` 里放一份可复现的压测记录 |

---

## 🛠️ 贡献

改 `src/main` 请同步 `_doc/005_testing/01-test-report.md` 的台账：报告里每个哈希、行号、计数都要能用同一条命令复算。
新增 SPI 扩展名要同时补 `META-INF/z-rpc/<完整接口类名>` 清单与 `ConfigLandingContractTest` 的两张落点表，
否则 README 与代码会漂移。抬版本或改 `<parent>` 记得看根 pom 里那段
`<!-- 删掉的键 ... -->` 与 `<!-- ⚠ 这一条必须在本仓自己声明 ... -->` 注释——
`flatten-maven-plugin` 声明、`compile.version`、`log4j.version`、`junit.version`、`hessian.version`、`kryo.version`
这五格是**故意留**在本仓的，删掉就当场悬空。

---

## 📄 License

许可证见仓库根 [`LICENSE`](LICENSE)；`LICENSE` 首行即 `MIT License`，根 pom `<licenses>` 声明 MIT。
（上一版底部写的 "Apache License 2.0" 与徽章里的 Apache 是错的。）

_Maintained by the z-opc-foundation organization._

---

## 文档目录

本项目文档统一收口在 `_doc/` 下：

- [`_doc/001_arch/`](_doc/001_arch/) — 架构文档：
  - [`00-overview.md`](_doc/001_arch/00-overview.md) — 项目总览
  - [`01-module-structure.md`](_doc/001_arch/01-module-structure.md) — 模块结构
  - [`08-design.md`](_doc/001_arch/08-design.md) — 技术实现细节
  - [`02-admin-frontend.md`](_doc/001_arch/02-admin-frontend.md) — 控制台前端说明

- [`_doc/005_testing/01-test-report.md`](_doc/005_testing/01-test-report.md) — 缺陷台账（C/H/M/R/N 编号、37 处 `src/main` 改动、
  跨平台复跑读数）；这份文件位于 `_doc/` 根而不是 `002_deploy/` 之下，`002_` 前缀是历史遗留，
  本 README 各处 `报告 Nxx / Hx / §x.y` 指向的都是它。

- `_doc/002_deploy/` — 目前为空目录：本仓没有需要收口在这里的部署 SQL / k8s 清单。

- [`_doc/003_script/`](_doc/003_script/) — 运维脚本：
  - [`deploy_maven_center.sh`](_doc/003_script/deploy_maven_center.sh) — 上传 Maven Central（走 `-Pcentral` profile）
  - [`install-settings.sh`](_doc/003_script/install-settings.sh) — 装 `~/.m2/settings.xml`
  - [`push.sh`](_doc/003_script/push.sh)

- `_doc/004_skill/` — 目前为空目录，暂无 AI skill 定义。

**没有 `deploy/` / `k8s/` / `Dockerfile` / `docker-compose.yml` / `Makefile`**
（本仓根目录实测：`find . -maxdepth 4 -iname 'Dockerfile*' -o -iname 'docker-compose*'` 空、
`ls -d deploy/ k8s/` 均不存在）。上一版 README 的 "🐳 Docker" 一节里那段 Dockerfile 是示意、
仓内没有落盘文件，本版删除该节；要容器化请先按 §贡献 那一节的规约补一份真实文件与说明。

---

<!-- z-opc-foundation-sibling-registry:v1 -->
<!-- z-opc-foundation-sibling-registry:v1 -->
## 🔗 兄弟仓全景（z-opc-foundation 组织）

本仓隶属于 [z-opc-foundation](https://github.com/orgs/z-opc-foundation/repositories) 组织——一人公司基座的全部自研件（现存 93 仓，含私有仓；口径 2026-12-30 实读 lead 兄弟仓清单）。
> 产品成线后迁出本组织的仓（z-biz-erp / z-biz-rpa 迁入 [z-biz](https://github.com/orgs/z-biz) 组织）不在本清单内；已退役仓（z-agent-proxy / z-kb / z-ontology）迁至 [z-trash](https://github.com/z-trash) 组织 archived 只读。总清单权威持有处在 [z-opc-foundation-lead](https://github.com/z-opc-foundation/z-opc-foundation-lead) `008_组织规范/005_兄弟仓清单.md`。

| 仓 | 一句话说明 |
|---|---|
| [z-agent](https://github.com/z-opc-foundation/z-agent) | 云端 Agent 平台的库与 starter——ReAct/Plan 实现 + 注册中心 + REST 网关 + 只读控制面 |
| [z-agent-kernel](https://github.com/z-opc-foundation/z-agent-kernel) | Agent 框架基座——消息/工具/记忆/provider/会话 SPI + 轻量默认实现（纯 POJO 无 Spring） |
| [z-arthas](https://github.com/z-opc-foundation/z-arthas) | 纯 z-util 生态的 Java 在线诊断工具（对标 Arthas；原名 arthas，2026-12-24 正名）——attach 运行中 JVM，watch/trace/stack/monitor/tt/jad/dump/redefine/mc/ext；1.5.0 纯反射接入 z-jvm guest VM |
| [z-asset](https://github.com/z-opc-foundation/z-asset) | 企业资产台账——实物设备全生命周期 + 域名/证书/许可到期提醒 |
| [z-beat](https://github.com/z-opc-foundation/z-beat) | 轻量服务端日志采集代理（Z-BEAT）——按 z-observer 帧协议采集上报，配 z-observer / z-olap 消费 |
| [z-biz](https://github.com/z-opc-foundation/z-biz) | 商务外壳域——客户/合同/票据/对账四聚合 |
| [z-boot](https://github.com/z-opc-foundation/z-boot) | Spring Boot Starter 聚合仓 + 版本权威（火车制）——唯一消费入口 z-boot-parent |
| [z-bot](https://github.com/z-opc-foundation/z-bot) | 本地 agent 应用——终端 CLI + HTTP/SSE web 控制台 + 多通道 gateway（飞书/钉钉/webhook） |
| [z-cache](https://github.com/z-opc-foundation/z-cache) | RESP2 协议兼容的分布式内存缓存——Java 8 + Netty，Redis 客户端零修改直连 |
| [z-camuda](https://github.com/z-opc-foundation/z-camuda) | 【已退役·归档】基于 Camunda 的工作流封装层（原 z-wf 改名，与现行 z-wf 无共同历史） |
| [z-chaos](https://github.com/z-opc-foundation/z-chaos) | 纯 z-util 生态的 Java 混沌工程/故障注入工具（对标 ChaosBlade 的 JVM 方法级注入面）——attach 运行中 JVM，不改代码不重启，对指定类/方法注入延迟/异常/返回空值/比例抽样故障，destroy/reset 秒级回滚字节码 |
| [z-cognition](https://github.com/z-opc-foundation/z-cognition) | 业务认知域/认知舱——术语/概念/证据链 + memory/kb/ontology 渐进式模块 |
| [z-community](https://github.com/z-opc-foundation/z-community) | 社区线——技术社区/学习专栏/市场资源（自 z-team-org-community 独立成仓） |
| [z-config](https://github.com/z-opc-foundation/z-config) | 分布式配置中心 + 服务注册中心（类 Nacos）——Netty 长连接推送 + React 控制台 |
| [z-coord](https://github.com/z-opc-foundation/z-coord) | 分布式协调基础层（Raft 共识 + MVCC KV + Lease + Watch + Txn + 选主/锁/服务注册 recipe）——对标 etcd/ZooKeeper 内核，z-opcs/z-rpc 已依赖 |
| [z-crm](https://github.com/z-opc-foundation/z-crm) | 客户关系管理（CRM）——客户/联系人/商机/跟进/线索/合同/回款/任务/工单 9 表 + 总览统计，一个依赖拿到全套 `/api/crm/**` 与 `/z-crm/*` 前端面 |
| [z-ctc](https://github.com/z-opc-foundation/z-ctc) | 4A 中心——认证/授权/账户/审计，多租户 JWT + SSO 跨子域 |
| [z-db](https://github.com/z-opc-foundation/z-db) | 自研 Java 17 嵌入式关系型数据库——SQL/索引/事务/WAL+快照持久化 + JDBC 驱动 |
| [z-depot](https://github.com/z-opc-foundation/z-depot) | 自研制品仓库——Maven/npm/OCI 镜像与通用制品托管，替代外部 Nexus（2026-12-30 建仓并推送骨架） |
| [z-dms](https://github.com/z-opc-foundation/z-dms) | 数据源管控底座——统一登记、统一建池、统一探活、变更统一推送 |
| [z-docdb](https://github.com/z-opc-foundation/z-docdb) | 轻量嵌入式文档数据库（JSON 文档 + 过滤器 + 更新算子 + 二级索引 + 聚合）——存储引擎复用 z-util-kv，零第三方运行时依赖 |
| [z-env](https://github.com/z-opc-foundation/z-env) | 本地中间件与基础设施环境——31 个 docker-compose 场景 + make 一键运维 |
| [z-erp](https://github.com/z-opc-foundation/z-erp) | 进销存（ERP）全栈独立仓——物料/供应商/仓库/库存/采购/销售/退货/调拨/盘点 17 表 + 总览，出入库校验库存走事务回滚（⚠ 2026-11-18 旧 z-erp 迁入 z-biz 更名 z-biz-erp；本仓为 2026-12-19 同名重建新仓，与旧仓无共同历史） |
| [z-etl](https://github.com/z-opc-foundation/z-etl) | ETL 引擎——DataX 式线性作业 + Flink 式 DAG 流管道（键控状态/水位/窗口） |
| [z-ext](https://github.com/z-opc-foundation/z-ext) | Java 扩展点框架——@ExtPoint/@ExtImpl 运行期选实现，五档侵入方式 |
| [z-fms](https://github.com/z-opc-foundation/z-fms) | 新制造财务管理系统（FMS）——总账/凭证/科目/账簿/结账/应收应付/往来/资金/费用/成本/固定资产/工资/预算/发票税务/报表/分析/驾驶舱 16 域 + z-meta 元数据仓，`/api/fms/**` 与 `/z-fms/*` |
| [z-frontend-chart](https://github.com/z-opc-foundation/z-frontend-chart) | 平台共享图表包 @yuku123/z-frontend-chart——自研零依赖 Canvas 2D 引擎（16 类图型）+ ECharts 适配层 + ChartOption 契约（2026-12-19 自 z-frontend-render 隔离；0.3.0 图型大扩展） |
| [z-frontend-common](https://github.com/z-opc-foundation/z-frontend-common) | 全仓共享前端基座——AppLayout/LoginPage 等前端规范的唯一承载 |
| [z-frontend-markdown](https://github.com/z-opc-foundation/z-frontend-markdown) | Markdown 通用共享组件包（npm）——MarkdownLiveEditor/NoteMarkdown/MermaidBlock 单一真源 |
| [z-frontend-render](https://github.com/z-opc-foundation/z-frontend-render) | 平台共享前端渲染引擎——后端 schema 是唯一事实源，报表与低代码共用 |
| [z-graph](https://github.com/z-opc-foundation/z-graph) | 独立图数据库——MVCC 版本链存储 + OpenCypher 子集 + Bolt 风格协议 + React 控制台 |
| [z-gw](https://github.com/z-opc-foundation/z-gw) | 自研高性能 API 网关——Netty 手写运行时，Route/Predicate/Filter 模型可嵌 Spring Boot |
| [z-indexer](https://github.com/z-opc-foundation/z-indexer) | 【已抛弃·不克隆】代码索引服务——仓库注册表 + 定时重建索引 + 符号/调用链查询（CEO 2026-12-16 口径已抛弃，能力归 z-cognition 承接） |
| [z-introduce](https://github.com/z-opc-foundation/z-introduce) | 组织仓库展示站——全仓实测元数据汇总成可搜索静态站点 |
| [z-jvm](https://github.com/z-opc-foundation/z-jvm) | 用 Java 写的迷你 JVM——自研类加载 + 字节码解释器 + 宿主互操作；1.1.0 带 guest 诊断桥（可被 z-arthas attach 观测与热替换） |
| [z-kv](https://github.com/z-opc-foundation/z-kv) | 自研 Java 17 嵌入式有序 KV 引擎——LSM-Tree/WAL/SSTable/Bloom 过滤/快照/写批/分级压缩，零第三方运行时依赖（2026-12-30 建仓并推送；此前本地无 .git） |
| [z-laya](https://github.com/z-opc-foundation/z-laya) | 本地决策模型服务与语料/训练管理台——Jev 兼容的结构化判定（choice/score/noul 带概率），自养语料与模型（2026-12-30 建仓并推送；此前本地无 .git） |
| [z-lc](https://github.com/z-opc-foundation/z-lc) | 低代码平台——DB 驱动通用 CRUD 引擎 + 报表/模型设计框架 |
| [z-llm-agent](https://github.com/z-opc-foundation/z-llm-agent) | CLI Agent 服务化——把本机 CLI agent（CC/Hermes/Qoder 等）暴露成 OpenAI 兼容对话 API |
| [z-llm-gateway](https://github.com/z-opc-foundation/z-llm-gateway) | LLM 网关——OpenAI/Anthropic 双协议面 + 多 vendor 凭据池、限流与 token 记账 |
| [z-llm-msghub](https://github.com/z-opc-foundation/z-llm-msghub) | msgHub 中心消息路由——WebSocket 中心枢纽 + Agent 侧客户端 SDK |
| [z-mcp](https://github.com/z-opc-foundation/z-mcp) | MCP 服务端 + 上游聚合网关——Java 8 手写协议层，Spring Boot 自动装配 |
| [z-meta](https://github.com/z-opc-foundation/z-meta) | 元数据管理平台——租户/应用/接口清单登记 + @BizModel 业务模型采集 |
| [z-mill](https://github.com/z-opc-foundation/z-mill) | 资料磨坊——全格式文档转 Markdown/JSON/纯文本/HTML（对标 MinerU） |
| [z-mist](https://github.com/z-opc-foundation/z-mist) | KMS 分布式密钥/秘密管理平台——集中加密存储 + Netty 协议 + starter 嵌入 |
| [z-mq](https://github.com/z-opc-foundation/z-mq) | 自研分布式消息队列——NameServer+Broker+Store，形状对标 RocketMQ、自有 Netty 协议 |
| [z-msg](https://github.com/z-opc-foundation/z-msg) | 多通道消息 + WebSocket 实时下发基础设施——短信/邮件/站内信/Webhook/IM 平台 |
| [z-observer](https://github.com/z-opc-foundation/z-observer) | 可观测性域——指标/日志/链路 + 告警引擎 |
| [z-olap](https://github.com/z-opc-foundation/z-olap) | 自研 Java 17 嵌入式列式分析与日志数仓——时间分区/WAL/列式压缩段 + SQL 分析查询 + 保留与压缩 |
| [z-opc](https://github.com/z-opc-foundation/z-opc) | 一人公司统一后端+统一前端——单 JVM all-in-one 承载协作/Agent/RPA/交易/资产等业务域与自研中间件 |
| [z-opc-foundation-lead](https://github.com/z-opc-foundation/z-opc-foundation-lead) | 组织治理大脑——事实表、强制规范、跨仓工具集、新机器恢复钥匙（本清单权威持有处） |
| [z-opcs](https://github.com/z-opc-foundation/z-opcs) | 任务撮合/服务市场——用户付费发布诉求，持有者接单完成，金额自动瓜分 |
| [z-ops](https://github.com/z-opc-foundation/z-ops) | 个人公司运维平台——部署单元/镜像构建/WebShell/K8s 巡检 + Ops Agent 执行器 |
| [z-oss](https://github.com/z-opc-foundation/z-oss) | 对象存储服务——自持 local 后端 + aliyun/s3 对接层，starter 注入 OssTemplate |
| [z-product](https://github.com/z-opc-foundation/z-product) | 产品设计信息汇总仓（开发域 PM 工件） |
| [z-qa](https://github.com/z-opc-foundation/z-qa) | 步骤式 API 链路测试平台——用例/计划/执行/报告/质量看板（对标 TestRail·MeterSphere） |
| [z-rpc](https://github.com/z-opc-foundation/z-rpc) | Java 8 + Netty RPC 框架——微内核 + SPI 插件化，形状参照 Dubbo/gRPC **（本仓）** |
| [z-rtc](https://github.com/z-opc-foundation/z-rtc) | 生产级实时音视频基础层（WebRTC 信令 + SDP/ICE 协商 + SFU 房间转发 + 媒体轨道模型）——对标 LiveKit/Janus 传输面，JDK 17 + Netty，与 z-voice-demo（ASR/TTS 对话）分工不重叠 |
| [z-schedule](https://github.com/z-opc-foundation/z-schedule) | 分布式任务调度中枢（对标 XXL-Job）——选主 + 时间环排期，starter 嵌入宿主 |
| [z-script](https://github.com/z-opc-foundation/z-script) | 多 DSL 脚本平台 + Mock 平台——沙箱执行/版本灰度/可注册 MCP Tool，starter 内嵌 |
| [z-search](https://github.com/z-opc-foundation/z-search) | 自研 Java 17 全文检索与分析引擎——ES 风格 REST API + 控制台 |
| [z-security](https://github.com/z-opc-foundation/z-security) | 安全线缝合层（原名 z-biz-security，2026-12-15 正名）——场景化策略注册 + 四段流水线缝合与拦截判定 |
| [z-security-audit](https://github.com/z-opc-foundation/z-security-audit) | 审计与合规留痕（数据安全线留痕段）——事件模型 + 哈希链 + 事件出口 SPI + 留存期策略（原 z-audit，2026-12-21 核实 org 内已更名） |
| [z-security-baseline](https://github.com/z-opc-foundation/z-security-baseline) | 终端基线合规引擎（终端安全线预防面）——规则库 + 只读探针 + 判定 + 评分 + 报告 + CLI |
| [z-security-cloud](https://github.com/z-opc-foundation/z-security-cloud) | 云安全态势与权限治理工作台（安全线云原生面）——CSPM 配置检查 + CIEM 权限治理 + 暴露路径 |
| [z-security-compliance](https://github.com/z-opc-foundation/z-security-compliance) | 安全合规与治理工作台（安全线编排系统）——等保2.0/ISO27001 控制项 → 跨仓证据 → 四态评估 + 差距分析 |
| [z-security-detect](https://github.com/z-opc-foundation/z-security-detect) | 端点检测引擎（终端安全线判别面）——规则库 + 条件求值 + 窗口阈值 + 告警抑制 |
| [z-security-forensics](https://github.com/z-opc-foundation/z-security-forensics) | 终端取证引擎（终端安全线复盘面）——证据链 + 时间线 + 可核验取证包 |
| [z-security-llm](https://github.com/z-opc-foundation/z-security-llm) | LLM 应用安全守卫与评测工作台（安全线 AI 攻击面）——四点位护栏 + 工具分级策略 + 红队评测 |
| [z-security-mask](https://github.com/z-opc-foundation/z-security-mask) | 脱敏与遮蔽引擎（数据安全线脱敏段）——按敏感命中位置遮蔽，策略即数据（原 z-mask，2026-12-21 核实已更名） |
| [z-security-network](https://github.com/z-opc-foundation/z-security-network) | 网络安全策略审计台（安全线网络面）——规则表审计 + 遮蔽/冗余 + 推断暴露面 + 分段合规 |
| [z-security-redteam](https://github.com/z-opc-foundation/z-security-redteam) | 紫队与检测覆盖度工作台（安全线红队侧）——威胁画像 + 假设 + 覆盖度 + 检测工程待办 |
| [z-security-response](https://github.com/z-opc-foundation/z-security-response) | 响应处置引擎（终端安全线动手面）——剧本 + 审批闸 + 执行器 + 回滚 |
| [z-security-secret](https://github.com/z-opc-foundation/z-security-secret) | 凭据泄露检测台（安全线 secret 扫描面）——规则 + 掩码指纹 + 白名单 + 准入闸（不存原文不验活） |
| [z-security-sense](https://github.com/z-opc-foundation/z-security-sense) | 敏感识别与分类分级引擎（数据安全线底座）——规则目录 + 可插拔识别器 + 分类分级（原 z-sense，2026-12-21 核实已更名） |
| [z-security-supplychain](https://github.com/z-opc-foundation/z-security-supplychain) | 软件供应链安全与准入工作台（安全线供应链面）——SBOM + 依赖漏洞 + 许可证 + 制品验签 + 准入闸 |
| [z-security-telemetry](https://github.com/z-opc-foundation/z-security-telemetry) | 终端采集与遥测引擎（终端安全线事实来源）——事件模型 + 5 类探测器 + 编排 + 去重 + NDJSON 导出 |
| [z-security-threatintel](https://github.com/z-opc-foundation/z-security-threatintel) | 威胁情报与狩猎工作台（终端安全线情报面）——IOC 库 + 导入校验 + 指标比对 + 狩猎 |
| [z-security-threatmodel](https://github.com/z-opc-foundation/z-security-threatmodel) | 威胁建模与风险评估工作台（安全线设计期）——DFD + STRIDE + 攻击树 + DREAD + 覆盖矩阵 |
| [z-security-vuln](https://github.com/z-opc-foundation/z-security-vuln) | 脆弱性管理工作台（安全线处置闭环）——漏洞/资产目录 + 状态机 + SLA + 例外到期 + 逾期复测 |
| [z-security-watermark](https://github.com/z-opc-foundation/z-security-watermark) | 水印引擎（数据安全线水印段）——显式文字/图片隐写/盲水印，三种技术成对「打+验」（原 z-watermark，2026-12-21 核实已更名） |
| [z-skill](https://github.com/z-opc-foundation/z-skill) | Skill 平台聚合器——归一化各家 Skill 形状，再按各家 API 形状发回 |
| [z-surl](https://github.com/z-opc-foundation/z-surl) | 短网址服务——短码生成/解析/命中统计，starter 一行集成 |
| [z-task](https://github.com/z-opc-foundation/z-task) | 任务协作平台——项目空间/看板/任务卡片（看板范式，对标 Trello·Teambition） |
| [z-team](https://github.com/z-opc-foundation/z-team) | 数字员工协同域——全栈独立仓，自 z-opc 毕业 |
| [z-trade](https://github.com/z-opc-foundation/z-trade) | 交易域独立仓——自 z-opc reactor 迁出 |
| [z-training](https://github.com/z-opc-foundation/z-training) | 培训线——课程/路径/考试/素材/视频/积分（自 z-team-org-learning 独立成仓并更名 training） |
| [z-tsdb](https://github.com/z-opc-foundation/z-tsdb) | 自研 Java 17 嵌入式时序数据库——标签索引/时间分区/WAL/列式压缩段 + 降采样聚合 |
| [z-util](https://github.com/z-opc-foundation/z-util) | 底层 Java 工具库——89 个模块 POM，Java 8/17 口径，按需引用按需升级 |
| [z-vector](https://github.com/z-opc-foundation/z-vector) | 自研 Java 向量数据库——嵌入式+可独立部署，ANN+Payload 过滤，兼容 Qdrant REST |
| [z-voice-demo](https://github.com/z-opc-foundation/z-voice-demo) | 语音链路 demo——流式识别→kernel LLM→流式 TTS→可打断 的契约验证实现 |
| [z-webide](https://github.com/z-opc-foundation/z-webide) | 企业级 WebIDE 后端——Git 仓/共享目录秒变 code-server 实例，全生命周期管理 |
| [z-wf](https://github.com/z-opc-foundation/z-wf) | 自研流程引擎——不依赖 Camunda/Flowable，定义层与运行时全自研 |
