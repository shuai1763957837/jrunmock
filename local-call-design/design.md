# JMock Mock-Agent 本地调用增强 — 技术方案 (design)

> **jmock 迁移说明（2026-09）**：原方案中的 Arthas vmtool 注入已被 agent 内被动捕获取代
> （SpringContextCaptureAdvice 织入 getBean/processRequest，首个命中写入 SpringContextBridge 后门闩幂等）。
> 下文 vmtool 相关章节仅作历史设计记录。

## 1. 背景与目标

本地同时启动 `ptp-admin`(caller) 与 `osp-ptp-admin`(provider) 两个 JVM。caller 通过 OSP 客户端
`PtpAdminServiceHelper$PtpAdminServiceClient` 调用 `PtpAdminService`,默认走远程 RPC 到线上/测试环境的
osp-ptp-admin。目标:一条 jm mock 开关,按 OSP `domain` 把 caller 对该域全部 OSP 方法的调用就地改道到
**本地** provider JVM,无需逐方法配置、低侵入、可移植。

锚点示例:`ptp-admin` 调 `com.vip.api.ptpadmin.service.PtpAdminService#createSingleTag`,接口被
`@processor(domain="osp-ptp-admin.vip.vip.com")` 修饰;开关开启后该调用直接落到本地 provider 的
`PtpAdminServiceImpl`。

## 2. 决策摘要 (已与用户确认)

| 决策点 | 选择 | 含义 |
| --- | --- | --- |
| 运行期数据面 | **方案B agent 直连** | caller agent 拦截后直接 HTTP 调 provider agent `/invoke`,运行期 1 跳,无 CLI/Arthas 在数据面 |
| 切点引擎 | **最小子集 + domain 驱动** | 仅解析 `execution(* T.m(..)) && target(T)`(支持 `*`/`..`);按 domain 开关时 agent 自动匹配"继承 `OspServiceClient` 且实现带 `@processor(domain=X)` 接口"的 client 类 |
| domain→PID | **自动发现** | 由 domain 推导 appName,匹配本机 `jps -lv`,定位 provider PID;歧义时打印候选 |

Arthas 仅可能在 **enable 一次性 setup**(context 注入兜底)使用,运行期绝不经过 Arthas。

## 3. 总体架构

```
                         jm localcall enable --domain osp-ptp-admin.vip.vip.com  (一次性 setup)
                                          │
        ┌─────────────────────────────────┼──────────────────────────────────────┐
        │ 1. jps 发现两端 PID              │ 2. attach mock-agent 到两端           │
        │ 3. 探测 provider Spring context   │ 4. 向 caller scriptDir 写 forward 规则 + /reload │
        └─────────────────────────────────┴──────────────────────────────────────┘

   ptp-admin JVM (caller)                              osp-ptp-admin JVM (provider)
 ┌───────────────────────────┐                       ┌────────────────────────────┐
 │ PtpAdminServiceClient      │                       │ mock-agent (HTTP :Pp)       │
 │   .createSingleTag(req) ───┼─[ByteBuddy Advice]    │  POST /invoke               │
 │        ▲ returned          │      │ 拦截            │   ├─ SpringContextBridge.get│
 │        │                   │      ▼                │   ├─ ctx.getBean(iface)     │
 │ mock-agent (HTTP :Pc)      │  MockRuntime.decide    │   ├─ method(args 反序列化)   │
 │  forward rule(domain=X) ───┼──HTTP POST /invoke────►│   └─ 序列化结果/异常        │
 │  ◄─── result json ─────────┼───────────────────────┤                            │
 └───────────────────────────┘     运行期仅 1 跳       └────────────────────────────┘
```

## 4. 端到端时序 (runtime, 已 enable)

```
caller.PtpAdminServiceClient.createSingleTag(req)
  │
  ▼ [Advice.OnMethodEnter] MockInterceptor.enter
MockRuntime.decide(className=...$PtpAdminServiceClient, method=createSingleTag, paramTypes=[TagCreateRequest])
  │
  ├─ registry.candidates: 命中 forward 规则 (类型已在 transform 期按 domain 匹配, 方法 pattern=*)
  │
  ├─ ForwardClient.invoke(host,port, iface=PtpAdminService, method, paramTypes, argsJson)
  │     │  HTTP POST http://127.0.0.1:Pp/invoke
  │     ▼
  │  provider /invoke: ctx.getBean(PtpAdminService.class).createSingleTag(反序列化 req) → resp
  │     │
  │     ├─ 正常: { ok:true, result:<json resp> }
  │     └─ 业务异常: { ok:false, exceptionClass:"...OspException", message, result?:<json> }
  │
  ├─ 反序列化 result → TagCreateResponse  (用 app classLoader)
  └─ 返回 MockDecision(returnValue=resp) 或 throwable=重建的 OspException
  │
  ▼ [Advice.OnMethodExit] returned = resp  (原方法体被 skip, 远程 RPC 未发生)
```

异常路径:
```
/invoke 不可达 / 超时 ──► decide 抛 IllegalStateException? 否
                          ──► 记 metrics("forward-error"), 返回 null
                              ──► 原方法体执行 (回退到真实远程 RPC, fail-open, 默认)
fail-open 可由规则 forward.onError = "fallback"(默认) | "throw" 控制
```

## 5. 组件改动清单

### 5.1 mock-agent (Java, `mock-agent/src/main/java/com/vip/jm/mock/`)

| 文件 | 改动 | 说明 |
| --- | --- | --- |
| `MockRule.java` | 改 | 新增可选字段 `pointcut`(原始串)、`domain`、`forward`(ForwardSpec);`className/method/parameterTypes` 对 forward 规则可空 |
| `ForwardSpec.java` | 新增 | `host, port, beanByInterface?(自动), beanName?, timeoutMs, onError` |
| `Pointcut.java` | 新增 | 解析最小子集 `execution(...) && target(...)`;`matchesType(TypeDescription)` + `matchesMethod(method, paramTypes[])` |
| `DomainMatcher.java` | 新增 | 给定 domain,判断 `TypeDescription` 是否"继承 `com.vip.osp.client.OspServiceClient` 且实现带 `@processor(domain=X)` 接口";解析出 OSP 接口 FQN |
| `TypeMatchCache.java` | 新增 | `className → {ruleId → {ospInterface, domain}}`;首次 decide 时懒加载(反射 `@processor.domain` + `DomainMatcher.resolve`),后续从缓存读,避免热路径反射 |
| `RuleLoader.java` | 改 | 解析新字段;校验 forward 规则(pointcut 或 domain 二选一,forward 必填) |
| `JmMockAgent.java` | 改 | `shouldTransform(String)` → `shouldTransform(TypeDescription)`;RawMatcher 与 `retransformActiveRules`(用 `TypeDescription.ForLoadedType`)统一走 Pointcut/Domain 匹配并填充 `TypeMatchCache` |
| `RuleRegistry.java` | 改 | `candidates(...)`:对 forward/pointcut 规则用 `TypeMatchCache` 判类型 + Pointcut 判方法;exact 规则保持原逻辑 |
| `MockRuntime.java` | 改 | `decide` 增加 forward 分支 → `ForwardClient.invoke`,结果转 returnType / 重建异常;失败按 `onError` 回退 |
| `ForwardClient.java` | 新增 | 极简 HTTP 客户端(`HttpURLConnection`),POST `/invoke`,超时控制;跨 JVM 序列化桥 |
| `JsonBridge.java` | 新增 | 按 app classpath 可用性选 fastjson(1.2.83 两端均有)→ jackson(agent 内置);序列化/反序列化 app 对象,用目标 classLoader |
| `SpringContextBridge.java` | 新增 | 静态持有 `ApplicationContext`(Object,反射调用);`set/get`;供 enable 期 Arthas vmtool 注入与 `/invoke` 读取 |
| `SpringContextLocator.java` | 新增 | provider 端探测 context:① `ContextLoader.getCurrentWebApplicationContext()`(Spring Boot 内嵌容器未必注册)② **Arthas vmtool 堆扫描注入**(必须路径,VIP OSP boot 无静态 ctx holder);locate 失败时 `/invoke` 返回 503 |
| `MockHttpServer.java` | 改 | 新增 `POST /invoke`:解析 bean/iface+method+paramTypes+args → 反射调用 → 序列化结果/异常 |
| `MockMetrics.java` | 改(轻) | 新增 action 维度 `forward` / `forward-error` 计数 |

### 5.2 jm CLI (TypeScript, `src/`)

| 文件 | 改动 | 说明 |
| --- | --- | --- |
| `mock-agent-client.ts` | 改 | 新增 `invokeBean(endpoint, payload)` 调 `/invoke`(用于联调/自检);保留既有方法 |
| `localcall.ts` | 新增 | `enable/disable/status` 编排:发现 PID → attach 两端 → 注入/探测 provider context → 生成 forward 规则文件 → caller `/reload` |
| `localcall-discovery.ts` | 新增 | domain→appName→PID:`jps -lv` 解析 + `-Dapp.name`/main-class 匹配;复用 `java-utils.ts` |
| `cli.ts` | 改 | 注册 `jm localcall ...` 子命令,接 `handleLocalCall` |
| `help-text.ts` / `help-assets.ts` | 改 | 增加 localcall 帮助 |
| `mock-script-store.ts`(或新 `forward-rule-writer.ts`) | 改/新增 | 把 forward 规则序列化为 `*.mock.json` 写入 caller scriptDir |

## 6. 核心数据模型

forward 规则(`*.mock.json`,复用 RuleLoader + `/reload`):
```json
{
  "id": "localcall-osp-ptp-admin",
  "kind": "forward",
  "domain": "osp-ptp-admin.vip.vip.com",
  "pointcut": null,
  "forward": {
    "host": "127.0.0.1",
    "port": 18745,
    "timeoutMs": 10000,
    "onError": "fallback"
  },
  "enabled": true,
  "priority": 100
}
```
- `domain` 与 `pointcut` 二选一:`domain` 时 agent 自动推导类型匹配与 OSP 接口;`pointcut` 时用最小子集解析,
  bean 由 `target()` 类实现的 OSP 接口推导。
- forward 规则无需 `className/method/parameterTypes`(由 domain/pointcut 决定)。

`/invoke` 请求/响应:
```
POST /invoke
{ "interface": "com.vip.api.ptpadmin.service.PtpAdminService",
  "method": "createSingleTag",
  "parameterTypes": ["com.vip.api.ptpadmin.service.entity.TagCreateRequest"],
  "args": [ { ...json... } ] }

200 { "ok": true, "result": { ...json... }, "resultType": "...TagCreateResponse" }
200 { "ok": false, "exceptionClass": "com.vip.osp.core.exception.OspException",
      "message": "...", "result": { ...json... } }   // 业务异常,带可序列化字段
503 { "ok": false, "code": "no_context" }              // context 未捕获
```

## 7. 切点引擎 (最小子集)

支持文法(够覆盖需求,低风险):
```
pointcut := execution( <ret> <typePattern> '.' <methodPattern> '(' <argsPattern> ')' )
            [ '&&' target( <typePattern> ) ]
<ret>          := '*' | FQN
<typePattern>  := 段内 '*' 通配 + 包路径,允许尾随 '..'(任意子包);内部类用 '$'
<methodPattern>:= '*' | 标识符(可含 '*')
<argsPattern>  := '..'(任意) | 逗号分隔 FQN/'*'
```
映射:
- `execution.typePattern` + `target.typePattern` → `Pointcut.matchesType(TypeDescription)`(ByteBuddy `nameMatches`/`isSubTypeOf` 等价的字符串/类型判定)。
- `methodPattern` + `argsPattern` → `matchesMethod(method, paramTypes[])`(运行期字符串判定)。
不支持(本期):`args()`/注解切点/`||`/`within()`/多 primitive 组合 —— 超出需求。

## 8. domain 驱动自动匹配

```
TypeDescription td  (transform 期, 全类型信息)
  │
  ├─ td 是 com.vip.osp.client.OspServiceClient 的子类型?            ── 否 → 不匹配
  ├─ 遍历 td 实现的接口(含父接口), 找带 @processor 的接口 I
  ├─ I.@processor.domain == 规则.domain?                            ── 否 → 不匹配
  └─ 匹配 → TypeMatchCache.put(ruleId, td.name, {ospInterface=I, domain})
```
读取 `@processor.domain`:`com.vip.osp.core.idl.annotation.processor` 的 `domain()` 成员(已确认
`@Retention(RUNTIME)`,运行期反射可读)。type 期仅按超类型名粗筛(`isOspClient`),精确 domain 匹配在首次 decide 时
懒加载反射 `DomainMatcher.resolve`,结果缓存至 `TypeMatchCache`。method 维度对 domain 规则默认全匹配(等价 `execution(* I.*(..))`)。

## 9. provider `/invoke` 与 Spring context 捕获 (★ 最大风险)

`/invoke` 反射调用:`ctx.getBean(Class.forName(iface, appCL))` → 按 name+paramTypes 选 `Method` →
`JsonBridge` 用 `bean.getClass().getClassLoader()` 反序列化 args → `invoke` → 序列化返回值;
`InvocationTargetException` 拆包为业务异常字段返回。

context 捕获策略(G0 确认:VIP OSP boot `AbstractOspSpringInitializer` 无静态 ctx holder,
context 仅在 `createSpringContext()` 方法局部;`ContextLoader` 对 Spring Boot 内嵌容器未必注册):
```
① ContextLoader.getCurrentWebApplicationContext() (传统 WAR 部署可用, Spring Boot 内嵌容器大概率 null)
   ─ 命中 → SpringContextBridge.set → 跳过 ②
② enable 期 Arthas vmtool 堆扫描注入 (必须路径, 对 Spring Boot 应用是保证项)
   vmtool --action getInstances --className org.springframework.context.ApplicationContext \
          --express '@com.vip.jmock.mock.SpringContextBridge@set(instances[0])'
   ─ 命中 → context 持久存活于 SpringContextBridge 静态字段
③ locate 失败(极少:Arthas 未 attach / JVM 刚启动 context 未创建)
   ─ /invoke 返回 503 {ok:false, code:"no_context"}
```
enable CLI 必须保证 Arthas 可用(attach + vmtool),这是本方案的硬性前提;运行期不依赖 Arthas。

## 10. 跨 JVM 序列化

- 两端共享 `osp-ptpadmin-api-service-api` jar(实体类一致),JSON round-trip 可行。
- `JsonBridge` 反射优先级:fastjson(1.2.83,两端均在 classpath)→ jackson(agent 内置)。
  fastjson 对 Thrift 风格实体兼容性最佳;序列化在 caller 用 app 对象的 classLoader,反序列化在 provider
  用 bean classLoader + 显式 paramType。
- 复杂泛型返回(`Map<Integer,X>`/`List<X>`):`resultType` 携带方法返回的 `Method.getGenericReturnType()`,
  provider 端按泛型反序列化;caller 端按本地 `returnType` 二次校正。

## 11. CLI: `jm localcall`

```
jm localcall enable  --domain osp-ptp-admin.vip.vip.com [--from-pid N] [--to-pid M] [--port P]
jm localcall disable --domain osp-ptp-admin.vip.vip.com
jm localcall status  [--domain ...]
```
enable 编排:
```
1. 解析 domain → appName(去 ".vip.vip.com"/"osp-" 约定)
2. 自动发现: jps -lv 匹配 → from-pid(caller, 引用了 client 类)/to-pid(provider, appName 命中); 显式参数优先
3. attach mock-agent 到两端 (复用 mock-agent-attach.ts), 解析两端 HTTP port (status 文件)
4. provider context: 先探测, 失败则 Arthas vmtool 注入 (复用 arthas-session/command-builders)
5. 生成 forward 规则 → 写 caller scriptDir/<id>.mock.json → caller POST /reload
6. 自检: 可选对 provider /invoke 发一次 healthCheck 验证链路
```
disable:删除规则文件 + caller `/reload`(或 `/disable` by id)。status:聚合两端 `/rules`+`/health`。

## 12. 风险与回退

| 风险 | 级别 | 缓解 |
| --- | --- | --- |
| provider context 捕获 | 高 | G0 确认无静态 holder;①ContextLoader 探测→②Arthas vmtool 注入(必须路径);enable CLI 保证 Arthas 可用 |
| Thrift 实体 JSON 失真 | 中 | fastjson 优先 + 泛型类型携带;联调用 createSingleTag 真实往返校验 |
| ByteBuddy 仅 transform 具体类 | 已解决 | caller client 为具体 Spring bean(`applicationContext.xml:75`),非 JDK 代理,可直接 instrument |
| 转发失败影响业务 | 中 | 默认 `onError=fallback`(回退真实 RPC),可选 `throw` |
| 内部类二进制名 `$` | 低 | Pointcut/匹配统一用二进制名(`...Helper$PtpAdminServiceClient`) |

## 13. 验证

1. 单测(Java surefire):`PointcutTest`、`DomainMatcherTest`、`/invoke` 解析(`MockHttpServerTest` 扩展)、`ForwardClient` 回退。
2. 单测(vitest):`localcall-discovery`、规则文件生成、`invokeBean` 客户端。
3. 构建:`npm run build`(= `mvn -f mock-agent/pom.xml package` + tsup)、`npm test`。
4. 双 JVM 冒烟(`project-startup-env` 启两端):
   `jm localcall enable --domain osp-ptp-admin.vip.vip.com` → caller 触发 `createSingleTag`
   → 校验:provider 日志出现 `PtpAdminServiceImpl.createSingleTag`、caller 无远程 RPC、返回值一致;
   `jm localcall status` 显示路由;`disable` 后恢复远程。

## 14. 任务拆分与委派 (详见 task.md)

- **本人(高风险耦合核心,兜底)**:agent 切点引擎、domain 匹配、forward/decide、`/invoke`、context 捕获、序列化桥。
- **subtask-router(独立、模式化)**:CLI `localcall` 命令骨架与 discovery(遵循既有 command/handler 模式)、
  help 文案、TS 单测、Java 纯函数单测(Pointcut 解析用例)。
- 编译协议:agent 改动后 `npm run build:mock-agent`;整体 `npm run build`;karpathy-guidelines 贯穿写入,
  refactor 用于既有文件改造(`MockRuntime/JmMockAgent/RuleRegistry/RuleLoader/MockHttpServer`)。
