# jrunmock 插件

核心 agent 只提供 mock 规则、生命周期、Spring `/invoke` 以及通用的 peer forward（`forward.mode=invoke` 或 `peer`）。公司内网中间件（OSP domain、Saturn Job）通过插件 SPI 扩展。

## Java agent 如何加载插件

插件实现 `io.jrunmock.spi.JrunmockPlugin`，并在 jar 内声明：

```
META-INF/services/io.jrunmock.spi.JrunmockPlugin
```

Agent 启动时（`premain` / `agentmain`）会合并扫描以下位置，全部找到的 jar 都会加入插件 classloader：

1. Agent 参数 `plugins`：管道符 `|` 分隔的 jar 路径（agent 参数本身以逗号分段，所以这里不用逗号）
2. Agent 参数 `pluginDir`：目录下的 `*.jar`
3. 环境变量 `JRUNMOCK_PLUGIN_DIR`，其次 `JM_PLUGIN_DIR`
4. agent jar 同级的 `plugins/` 目录
5. agent jar 同级的 `jrunmock-plugin-*.jar`
6. agent 自身 classloader 上的 `ServiceLoader`（适用于把插件 shade 进同一份发行 jar 的情况）

示例：

```bash
java -javaagent:jrunmock-agent.jar=scriptDir=./scripts,plugins=/opt/jrunmock/jrunmock-plugin-vip.jar -jar app.jar
```

没有安装相应插件时，带 `domain` 的规则或 `forward.mode` 为 `osp` / `saturn` / `saturn-direct` 的规则会在 `/reload` 时明确报错，而不会静默忽略。

## CLI 如何加载插件

`jrunmock`（对内别名 `jm`）会在启动时加载 JS/TS CLI 插件：

1. 环境变量 `JRUNMOCK_PLUGIN_DIR` / `JM_PLUGIN_DIR` 下的 `*.js`
2. 安装目录中的 `dist/plugins/*.js`（内部发行版会打出 `vip.js`）
3. 开发树里的 `jrunmock-plugin-vip/cli/index.ts`（若存在）

插件可以接手 `localcall --domain` / `--channel`，并在 attach 时自动把插件 jar 传给 agent。
