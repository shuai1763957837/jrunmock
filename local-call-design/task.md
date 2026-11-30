# JMock 本地调用增强 — 任务拆分 (task)

> 方案B(agent 直连)+ 最小切点子集 + domain 自动发现。owner: `self`=本人(高风险耦合核心), `router`=subtask-router。
> 编译:agent 改动 `npm run build:mock-agent`;整体 `npm run build` + `npm test`。

## G0 实现期前置确认 (self)

- [ ] 反编译/检索 `com.vip.osp.client.OspServiceClient` 确认其为可被继承的具体父类、含 OSP 接口引用
- [ ] 检索 VIP OSP boot(`com.vip.tiger.boot.osp.*` / `com.vip.osp.*`)是否存在静态 `ApplicationContext` holder(决定能否完全去 Arthas)
- [ ] 确认 `com.vip.osp.core.idl.annotation.processor` 注解 `@Retention(RUNTIME)` 且 `domain()` 成员可经 ByteBuddy `AnnotationDescription` 读取
- [ ] 确认 caller 端 app classpath 内 fastjson 版本(序列化桥优先级)

## G1 Agent 数据模型与切点引擎 (self) — 无外部依赖, 可先行

- [ ] `Pointcut.java`:最小子集解析 + `matchesType(TypeDescription)` + `matchesMethod(method,paramTypes[])`
- [ ] `DomainMatcher.java`:OspServiceClient 子类型 + `@processor.domain` 命中 + 解析 OSP 接口 FQN
- [ ] `ForwardSpec.java` / 扩展 `MockRule.java`(新增 `pointcut/domain/forward`,forward 规则放宽必填)
- [ ] `TypeMatchCache.java`:`ruleId→className→{ospInterface,domain}`
- [ ] `RuleLoader.java`:解析 + 校验新字段(karpathy + refactor)
- [ ] 单测:`PointcutTest`(通配/内部类/`..`)、`DomainMatcherTest` — 纯函数用例可 **router** 起草, self 审

## G2 Agent transform/decide 接线 (self) — 依赖 G1

- [ ] `JrunmockAgent.java`:`shouldTransform(TypeDescription)`,RawMatcher + `retransformActiveRules`(`TypeDescription.ForLoadedType`)统一匹配并写 `TypeMatchCache`(refactor)
- [ ] `RuleRegistry.candidates`:forward/pointcut 规则走 cache+Pointcut,exact 规则不变(refactor)
- [ ] `MockRuntime.decide`:forward 分支 → `ForwardClient`;结果转 returnType / 重建异常;`onError` 回退(refactor)
- [ ] `MockMetrics`:`forward`/`forward-error` 计数

## G3 跨 JVM 调用 (self) — 依赖 G1

- [ ] `JsonBridge.java`:fastjson2→fastjson→jackson 反射桥,指定 classLoader + 泛型类型
- [ ] `ForwardClient.java`:`HttpURLConnection` POST `/invoke`,超时,错误归一
- [ ] `SpringContextBridge.java`:静态持有 + set/get(反射 ApplicationContext)
- [ ] `SpringContextLocator.java`:静态 holder 探测(G0 结论驱动)+ instrument 兜底
- [ ] `MockHttpServer` 新增 `POST /invoke`:bean/iface 解析 → 反射调用 → 序列化(扩展 `MockHttpServerTest`)

## G4 CLI localcall (router 起草骨架 → self 接线编排/context 注入)

- [ ] `localcall-discovery.ts`:domain→appName→PID(`jps -lv` 解析,复用 `java-utils.ts`)— **router**
- [ ] `localcall.ts`:`enable/disable/status` 编排骨架 — **router** 起草, self 补 context 注入与 `/reload`
- [ ] `mock-agent-client.ts`:`invokeBean(endpoint,payload)` — **router**
- [ ] forward 规则文件生成(写 caller scriptDir)— **self**(与 agent JSON schema 强耦合)
- [ ] `cli.ts` 注册子命令 + `help-text.ts`/`help-assets.ts` 文案 — **router**
- [ ] 单测(vitest):discovery 解析、规则生成、invokeBean — **router**

## G5 集成与验证 (self)

- [ ] `npm run build`(agent mvn package + tsup)、`npm test` 全绿
- [ ] 双 JVM 冒烟:`project-startup-env` 启两端 → `jm localcall enable --domain osp-ptp-admin.vip.vip.com`
      → 触发 `createSingleTag` → 校验落本地 `PtpAdminServiceImpl`、无远程 RPC、返回一致
- [ ] `jm localcall status` / `disable` 往返验证
- [ ] 冒烟证据落 `smoke-evidence/`

## 执行顺序

```
G0 ──► G1 ──┬─► G2 ──┐
            └─► G3 ──┼─► G4 ──► G5
                     │   (router 并行起草 CLI 骨架, 不阻塞 G2/G3)
```
G1/G3 与 CLI 骨架(G4 router 部分)可并行;G2 依赖 G1;G5 依赖全部。
