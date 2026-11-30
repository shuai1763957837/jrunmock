# Domain Forward 遗留问题修复报告

> 分支: `feat/unify-oma-mock-protocol`
> 日期: 2026-06-15
> 涉及模块: `jruntime-ctl/mock-agent`

---

## 1 背景

JRC Mock Agent 通过 ByteBuddy bytecode 织入 + `MockRuntime.decide()` 实现 mock/forward 拦截。当前 forward 规则**仅支持 domain 路由**（pointcut 已删除）。

`domain-forward-status.md` 记录了 6 个遗留问题，本次修复其中 4 个（3.1–3.4），3.5（连接池）和 3.6（CAS 认证）不修。

### 架构概览

```
┌──────────────────────────────────────────────────────────────────────┐
│ Agent 启动                                                          │
│                                                                      │
│  installTransformer() ── 注册 ByteBuddy Advice                       │
│  retransformActiveRules() ── 对已加载类做 retransform                  │
│  shouldTransformForwardByClass() ── DomainMatcher 解析 @processor     │
│       └─ TYPE_MATCH_CACHE.put(className, ruleId, ospInterface, domain)│
│                                                                      │
│  HTTP Server ── /health /rules /reload /invoke /enable /disable       │
└──────────────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────────────┐
│ 方法调用拦截 (ByteBuddy Advice)                                     │
│                                                                      │
│  MockInterceptor.enter()                                             │
│    └─ MockRuntime.decide(className, method, paramTypes, args, ...)   │
│        └─ registry.candidates(normalizedClassName, method, ...)      │
│            └─ matchesForward(rule, className, method)                │
│                └─ TYPE_MATCH_CACHE.find(className, ruleId)           │
│                    ├─ entry != null → 命中 → decideForward()          │
│                    └─ entry == null → 未命中 → 返回 null              │
│                                                                      │
│  MockInterceptor.exit()                                              │
│    └─ decision != null → 替换返回值或抛出异常                         │
└──────────────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────────────┐
│ /invoke 端点 (provider 侧)                                          │
│                                                                      │
│  InvokeAction.handle()                                               │
│    ├─ MockRuntime.decide() 预检 ← Fix 3.1 新增                      │
│    │   └─ 命中 → 直接返回 mock/forward 决策                          │
│    └─ 未命中 → targetMethod.invoke(bean, args)                       │
│        └─ JDK 8: JNI invoke0() 绕过 ByteBuddy advice ❌              │
│        └─ JDK 21+: 正常分派, 经过 advice ✅                          │
└──────────────────────────────────────────────────────────────────────┘
```

### 测试环境

| 进程 | JDK | 框架 | 端口 | 说明 |
|------|-----|------|------|------|
| ptp-admin | JDK 8 | Tomcat (WAR) | 8081 | CAS 认证，consumer 角色 |
| osp-ptp-admin | JDK 21 | Spring Boot | 8080/8091 | 无 CAS，provider 角色 |

---

## 2 已修复问题

### 2.1 Fix 3.1: `/invoke` 端点 MockRuntime.decide() 预检

**严重度**: 高（阻塞 forward 验证闭环）

**问题**: `/invoke` 通过 `targetMethod.invoke(bean, deserializedArgs)` 反射调用。JDK 8 的 `Method.invoke()` 底层走 JNI `invoke0()`，直接调用目标方法，**不经过被 ByteBuddy 修改后的 bytecode**。导致 provider 侧的 mock/forward 规则对 `/invoke` 端点完全不可见。

```
/invoke 请求
  → SpringContextBridge.get() → ctx.getBean(ifaceClass)
  → targetMethod.invoke(bean, args)
      → JDK 8:  NativeMethodAccessor.invoke0()  ← JNI, 绕过 advice ❌
      → JDK 21+: MethodHandle                  ← 正常分派, 经过 advice ✅
```

**修复**: 在 `targetMethod.invoke()` 前插入 `MockRuntime.decide()` 预检。若命中 mock/forward 规则，直接使用决策结果，不走反射调用。

**文件**: `MockHttpServer.java` — `InvokeAction.handle()`

**改动**:

```java
// 预检：JDK 8 的 Method.invoke() 走 JNI invoke0() 绕过 ByteBuddy advice，
// 此处显式调用 decide() 让 provider 侧的 mock/forward 规则也能命中
MockRuntime rt = JrunmockAgent.runtime();
Object result;
if (rt != null) {
    String beanClassName = bean.getClass().getName();
    String[] paramTypeNames = new String[paramTypeArray.length];
    for (int i = 0; i < paramTypeArray.length; i++) {
        paramTypeNames[i] = paramTypeArray[i].getName();
    }
    MockDecision decision = rt.decide(beanClassName, method, paramTypeNames,
            deserializedArgs, targetMethod.getReturnType(), appCL);
    if (decision != null) {
        if (decision.getThrowable() != null) {
            throw new java.lang.reflect.InvocationTargetException(decision.getThrowable());
        }
        result = decision.getReturnValue();
    } else {
        result = targetMethod.invoke(bean, deserializedArgs);
    }
} else {
    result = targetMethod.invoke(bean, deserializedArgs);
}
```

**设计决策**:
- 异常包装为 `InvocationTargetException` 复用现有 catch 分支的序列化逻辑
- `bean.getClass().getName()` 可能是 CGLIB 代理名，`decide()` 内部已做 normalize
- `rt != null` 防护 agent 未完全安装的时间窗口

**已知局限**: `beanClassName` 是实现类/CGLIB代理名，若 mock 规则以接口名为 `className`，预检不会命中。这是 mock 规则配置问题，非 agent 逻辑缺陷——在 ByteBuddy advice 热路径中也同样需要规则 `className` 匹配 normalize 后的实现类名。

---

### 2.2 Fix 3.2: TypeMatchCache 双写（CGLIB 代理名 + 原始名）

**严重度**: 高（导致 forward 热路径缓存 miss）

**问题**:

```
1. shouldTransformForwardByClass() 被 ByteBuddy 调用时:
   className = "PtpClientService$$EnhancerBySpringCGLIB$$fee7174f"
   TYPE_MATCH_CACHE.put("...$$EnhancerBySpringCGLIB$$fee7174f", ruleId, ...)

2. MockRuntime.decide() 被调用时:
   className = "...$$EnhancerBySpringCGLIB$$fee7174f"  (来自 Advice)
   normalized = "PtpClientService"  (去掉 CGLIB 后缀)

3. candidates(normalized, method, ...) 查缓存:
   cache.find("PtpClientService", ruleId) → null  ← key 不匹配!
```

CGLIB 代理类（Spring AOP 的几乎所有 bean）的热路径永远查不到缓存。

**修复**: 双写 — `put` 时同时存原始名 + CGLIB 原始类名。

**文件**: `JrunmockAgent.java` — `shouldTransformForwardByClass()`

**改动**:

```java
TYPE_MATCH_CACHE.put(className, rule.getId(), resolved.getOspInterface(), resolved.getDomain());
// 双写：decide() normalize 后用原始名查找，此处必须同时写入
if (isCglibProxy(className)) {
    TYPE_MATCH_CACHE.put(cglibOriginalName(className), rule.getId(), resolved.getOspInterface(), resolved.getDomain());
}
```

---

### 2.3 Fix 3.3: matchesForward 增加方法名过滤

**严重度**: 中（影响性能，不影响正确性）

**问题**: `RuleRegistry.matchesForward()` 缓存命中后直接返回 `true`，不看方法名。目标类的**所有方法**（`toString`、`hashCode`、Spring 内部方法）都走 forward 决策链，导致不必要的网络 IO。

**修复**: 在 `matchesForward` 中前置短路 `isInfrastructureMethod`。

**文件**: `RuleRegistry.java`

**改动**:

```java
private boolean matchesForward(MockRule rule, String className, String method) {
    if (isInfrastructureMethod(method)) {
        return false;
    }
    TypeMatchCache cache = this.typeMatchCache;
    TypeMatchCache.Entry entry = cache != null ? cache.find(className, rule.getId()) : null;
    return entry != null;
}

private static boolean isInfrastructureMethod(String method) {
    return "toString".equals(method) || "hashCode".equals(method)
        || "equals".equals(method) || "getClass".equals(method)
        || "notify".equals(method) || "notifyAll".equals(method)
        || "wait".equals(method);
}
```

`candidates()` 签名同步更新，传入 `method` 参数。

---

### 2.4 Fix 3.4: shouldTransformForward 包名前缀过滤 + CGLIB 精确匹配

**严重度**: 高（`contains("$")` 导致 StackOverflow）

**问题**: `shouldTransformForward()` 使用 `className.contains("Client") || className.contains("Helper") || className.contains("$")`，其中 `contains("$")` 过于宽泛：
- 所有 Java 内部类（`ParserConfig$1`、`TypeUtils$8`、`GroupLongPollingService$1`）都通过预筛
- ByteBuddy 对这些类注入 advice 后，`decide()` 内部调用 fastjson/Jackson 的内部类方法 → 递归进入 advice → **StackOverflowError**

```
MockInterceptor.enter()
  → MockRuntime.decide()
    → JsonBridge.toJson() → fastjson 内部类方法
      → MockInterceptor.enter()    ← 递归！
        → MockRuntime.decide()
          → ... → StackOverflow
```

**修复**: 
1. `contains("$")` 改为 `isCglibProxy(className)` — 只匹配真正的 CGLIB 代理（`$$EnhancerBySpringCGLIB$$`），不匹配普通内部类
2. ignore 列表增加 `com.alibaba.fastjson.` — 安全网，防止 fastjson 被拦截

**文件**: `JrunmockAgent.java` — `shouldTransformForward()` + `installTransformer()`

**改动**:

```java
private static boolean shouldTransformForward(String className, MockRule rule) {
    if (rule.getDomain() != null) {
        // CGLIB 代理必须通过名称预筛选，精确过滤由 shouldTransformForwardByClass 反射完成
        // 注意：不能使用 contains("$")，否则 fastjson/luna 等库的内部类都会被 transform，
        // 导致 decide() 内部调用这些类时递归进入 advice → StackOverflow
        if (isCglibProxy(className)) {
            return true;
        }
        // 仅匹配 com.vip.* 包下以 Client/Helper 结尾的类，排除 java.net.HttpClient 等误匹配
        if (className.startsWith("com.vip.") && (className.endsWith("Client") || className.endsWith("Helper"))) {
            return true;
        }
        return false;
    }
    return false;
}
```

ignore 列表：

```java
.ignore(nameStartsWith("net.bytebuddy.")
        .or(nameStartsWith("io.jrunmock."))
        .or(nameStartsWith("com.fasterxml.jackson."))
        .or(nameStartsWith("com.alibaba.fastjson."))   // ← 新增安全网
        .or(nameStartsWith("java."))
        .or(nameStartsWith("javax."))
        .or(nameStartsWith("jdk."))
        .or(nameStartsWith("sun.")))
```

- `isCglibProxy()` 精确匹配 `$$EnhancerBySpringCGLIB$$`，不会误匹配普通内部类
- `com.alibaba.fastjson.` ignore 防止 fastjson 内部类在任何情况下被 transform
- 普通 OSP client 内部类（如 `PtpClientService$Callback`）不通过名称预筛，但 `shouldTransform(Class<?>)` 路径通过 `shouldTransformForwardByClass` 反射精确判断

---

## 3 未修复问题

| # | 问题 | 严重度 | 原因 |
|---|------|--------|------|
| 3.5 | Forward 每次 new HTTP 连接 | 低 | 优化项，非正确性问题；引入连接池需 JDK 11+ HttpClient 或第三方库，影响 JDK 8 兼容性 |
| 3.6 | CAS 认证阻塞验证 | 低 | 环境问题，非代码问题 |

---

## 4 变更文件清单

| 文件 | 变更类型 | Fix |
|------|----------|-----|
| `MockHttpServer.java` | 修改 | 3.1: InvokeAction 插入 MockRuntime.decide() 预检 |
| `JrunmockAgent.java` | 修改 | 3.2: shouldTransformForwardByClass TypeMatchCache 双写 |
| `JrunmockAgent.java` | 修改 | 3.4: shouldTransformForward 包名前缀 + isCglibProxy 精确匹配 + ignore 增加 fastjson |
| `RuleRegistry.java` | 修改 | 3.3: matchesForward 增加 method 参数和 isInfrastructureMethod 过滤 |
| `ForwardE2ETest.java` | 新增 | 7 个端到端测试覆盖全部 4 个 Fix |

---

## 5 测试验证

### 5.1 单元测试

```
mvn test → 38/38 通过

新增 7 个 E2E 测试 (ForwardE2ETest.java):
┌────┬──────────────────────────────────────────────┬─────────────────────┐
│ #  │ 测试方法                                     │ 验证点               │
├────┼──────────────────────────────────────────────┼─────────────────────┤
│ 1  │ forwardInvokeReturnsResult                   │ 完整 forward 链路   │
│ 2  │ forwardInvokePropagatesBusinessException     │ 业务异常传播        │
│ 3  │ forwardInvokeFallbackOnError                 │ 不可达时 fallback   │
│ 4  │ invokeEndpointRespectsProviderMockRules      │ Fix 3.1: /invoke 预检│
│ 5  │ cglibProxyCacheDualWrite                     │ Fix 3.2: 缓存双写  │
│ 6  │ infrastructureMethodsNotForwarded            │ Fix 3.3: 方法过滤  │
│ 7  │ shouldTransformForwardFiltersByPackage       │ Fix 3.4: 包名过滤  │
└────┴──────────────────────────────────────────────┴─────────────────────┘
```

### 5.2 真实 JVM 验证

| # | 验证项 | 结果 | 证据 |
|---|--------|------|------|
| 1 | Provider agent attach (JDK 21) | ✅ | PID 45084, port 18707 |
| 2 | SpringContextBridge 注入 | ✅ | `vmtool --express` 成功 |
| 3 | Provider /invoke 调用真实 bean | ✅ | `healthCheck` → `{"status":{"code":"UP"}}` |
| 4 | **Fix 3.1: /invoke 预检命中 mock 规则** | ✅ | mock 拦截 healthCheck → 返回 `MOCKED` 而非 `UP` |
| 5 | Consumer agent attach (JDK 8) | ❌ | `AttachNotSupportedException: 拒绝访问` |

**Consumer attach 失败原因**: Windows 权限隔离，当前终端无法 attach 到 IntelliJ IDEA 启动的 JVM 进程。需在管理员终端或 IDEA 内置终端执行。

---

## 6 变更历史

### 2026-06-15 — 修复 3.1~3.4 + 新增 E2E 测试

| 文件 | Fix | 变更 |
|------|-----|------|
| `MockHttpServer.java` | 3.1 | InvokeAction 插入 MockRuntime.decide() 预检 |
| `JrunmockAgent.java` | 3.2 | shouldTransformForwardByClass TypeMatchCache 双写 |
| `RuleRegistry.java` | 3.3 | matchesForward 增加 method 过滤 + isInfrastructureMethod |
| `JrunmockAgent.java` | 3.4 | shouldTransformForward 包名前缀 + 后缀匹配 |
| `ForwardE2ETest.java` | — | 新增 7 个端到端测试 |

### 2026-06-15 — 删除 pointcut，仅保留 domain forward

| 文件 | 变更 |
|------|------|
| `Pointcut.java` | **删除** |
| `PointcutTest.java` | **删除** |
| `JrunmockAgent.java` | 删除 pointcut 分支、`pointcutClassNameMatch()` 方法 |
| `MockRule.java` | 删除 `pointcut`/`parsedPointcut` 字段及 getter |
| `RuleLoader.java` | forward 规则校验改为 `requires domain` |
| `RuleRegistry.java` | `matchesForward` 删除 pointcut 分支及 fallback；`candidates` 简化 |
| `TypeMatchCache.java` | `Entry`/`put` 删除 pointcut 参数 |
| `MockRuntimeTest.java` | forward 测试从 pointcut 构造改为 domain 构造 |
| `localcall.ts` | `generateForwardRule` 删除 `pointcut: null` |
| `mock-script-store.ts` | forward 校验改为 `requires domain` |
| 4 个 `.mock.json` | 删除 pointcut 字段/规则 |
