# jrunmock 插件

核心 agent 只提供 mock 规则、生命周期、可选的 Spring `/invoke`，以及通用的 peer forward（`forward.mode=invoke` 或 `peer`）。特定中间件或自定义转发通过插件 SPI 扩展。

## Java agent 如何加载插件

插件实现 `io.jrunmock.spi.JrunmockPlugin`，并在 jar 内声明：

```
META-INF/services/io.jrunmock.spi.JrunmockPlugin
```

Agent 启动时（`premain` / `agentmain`）会合并扫描以下位置，全部找到的 jar 都会加入插件 classloader：

1. Agent 参数 `plugins`：管道符 `|` 分隔的 jar 路径（agent 参数本身以逗号分段，所以这里不用逗号）
2. Agent 参数 `pluginDir`：目录下的 `*.jar`
3. 环境变量 `JRUNMOCK_PLUGIN_DIR`（其次才会读 `JM_PLUGIN_DIR`）
4. agent jar 同级的 `plugins/` 目录
5. agent jar 同级的 `jrunmock-plugin-*.jar`
6. agent 自身 classloader 上的 `ServiceLoader`（适用于把插件 shade 进同一份发行 jar 的情况）

示例：

```bash
java -javaagent:jrunmock-agent.jar=scriptDir=./scripts,plugins=/opt/jrunmock/jrunmock-plugin-example.jar -jar app.jar
```

没有安装相应插件时，带 `domain` 的规则，或插件才认识的 `forward.mode`，会在 `/reload` 时明确报错，而不会静默忽略。

## CLI 如何加载插件

`jrunmock` 会在启动时加载 JS/TS CLI 插件：

1. 环境变量 `JRUNMOCK_PLUGIN_DIR`（其次 `JM_PLUGIN_DIR`）下的 `*.js`
2. 安装目录中的 `dist/plugins/*.js`
3. 开发树里与仓库根目录同级、实现了 CLI 插件入口的模块（若存在）

插件可以扩展 `localcall` 等命令，并在 attach 时把插件 jar 传给 agent。

CLI 会从当前文件位置向上查找插件 jar，因此无论入口是 `dist/cli.js` 还是打包后的 `dist/plugins/*.js`，都会检查：

1. 环境变量 `JRUNMOCK_PLUGIN_JAR`（其次 `JM_PLUGIN_JAR`）
2. 仓库或安装根下的 `jrunmock-plugin-*/target/*.jar`
3. 根目录或 `plugins/` 下的插件 jar
4. `mock-agent/target` 中与 agent jar 同级的 `jrunmock-plugin-*.jar`

手动用 Arthas 灌入 Spring 上下文时，使用 `scripts/inject-spring.as`（`@io.jrunmock.SpringContextBridge@set`）。

## SPI 扩展点

插件可以实现：

- 转发模式（`ForwardHandler`）：注册 `forward.mode` 的处理逻辑
- 类型匹配（`TypeMatcherExtension`）：例如按 domain 或接口名匹配
- 控制面 HTTP 路由（`HttpEndpointExtension`）
- CLI 命令扩展

核心内置的转发模式只有 `invoke` 与 `peer`。
