# Testing

## 测试分层

- 单元测试：CLI、规则校验和端口推导（`test/*.ts`，`npm test`），以及 `mock-agent` 下的 JUnit（规则加载、运行时决策、命中计数、超时、转发名称匹配、控制口绑定）。
- 进程级测试：`AgentLifecycleIT` 拉起独立测试 JVM，通过 `-javaagent` 验证 `/disable`、`/reset` 后方法恢复原行为，以及 `/shutdown` 卸除织入后控制口退出。不挂业务进程。

## 运行

Java 8 与 21 都要执行。`mvn test` 只跑单元测试；`mvn verify` 在 package 之后跑进程级生命周期测试，CI 使用后者以确保进程级测试实际执行。

```bash
mvn -B -f mock-agent/pom.xml verify
```

本机指定 JDK 与 Maven settings：

```bash
# JDK 21
JAVA_HOME="/path/to/jdk-21" mvn -B -f mock-agent/pom.xml -s /path/to/settings.xml verify

# JDK 8
JAVA_HOME="/path/to/jdk1.8" mvn -B -f mock-agent/pom.xml -s /path/to/settings.xml verify
```

前端测试：

```bash
npm test
```

## 本阶段验收

- `/disable`、`/reset` 后对受影响类 retransform，方法恢复原行为。
- `/shutdown` 停止 HTTP 并重置织入，控制口不再可访问。
- `SCRIPT_MODE` 在 mockReply 会话结束（`clear()`）、`/reset` 与 `/shutdown` 时关闭，不只清 ThreadLocal。
- `/reload`、`/reset`、`/disable`、`/enable` 会清空 TypeMatchCache。
- 无 domain、有 className 的 localcall / peer 转发规则能被类加载名称匹配器织入；`kind=forward` 在提供 className 时不再强制 domain。
- 命中次数在作答成功后计入；脚本失败、反序列化失败、forward/cli 出错放行时回滚。
- 默认控制口为 `18663 + pid % 1000`，等于 Web 默认口 `18680` 时改用 `18681`；绑定失败则顺延，状态文件写入实际端口。
- 脚本超时线程池保持无界队列；`cancel(true)` 只保证调用按时返回，不保证后台脚本已停止。
- mockReply 会话规则对当前线程和下游新建线程生效；`clear()` 后当前线程、已继承的子线程都不再命中，且 `SCRIPT_MODE` 关闭。
- mockReply 按方法真实返回类型造值；抛异常走 `MockRuntime.createThrowable`，不再反射私有方法。
- `/enable`、`/disable`、`/delete` 写入脚本目录 `.jmock-rule-state.json`，`/reload` 后仍然生效；磁盘 `.mock.json` 不被 `/delete` 删除。`~/.jrunmock/mock-agent-<pid>.json` 仍只保存 attach 状态（仅当旧目录 `~/.jmock` 存在且 `~/.jrunmock` 不存在时沿用 `~/.jmock`）。
- `when` 支持 `&&` / `||` 与括号组合；`whenAll` / `whenAny` 为 JSON 扩展字段。MVEL 脚本变量表含 `instance` / `self`。
- `jrunmock localcall enable --channel` 必须由调用方提供 `--class-name` 与 `--method`，不再写死某个 Producer。
- agent jar 优先 `JM_MOCK_AGENT_JAR`，其次打包的 `mock-agent/target/jrunmock-agent.jar`，最后才是未跟踪的 `vendor/jrunmock-agent/jrunmock-agent.jar`。
