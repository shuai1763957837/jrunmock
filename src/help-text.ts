export const HELP_FLAGS = new Set(["-h", "--help"]);

export const HELP_TOPICS = [
  "overview",
  "list",
  "mock",
  "localcall",
  "remote-mock",
  "remote-watch",
  "web",
  "bridge",
] as const;

export type HelpTopic = (typeof HELP_TOPICS)[number];

const MOCK_HELP = [
  "jm mock --help",
  "注入本地 mock 脚本并管理目标 JVM 内的 mock 规则",
  "",
  "用途:",
  "- 将 .mock.json 脚本目录加载到已运行 JVM。",
  "- 命中指定 className + method + parameterTypes 后返回 mock 数据或抛出配置异常。",
  "- 脚本变更后用 reload 重载，不需要重启目标 JVM。",
  "",
  "使用方式:",
  "- jm mock attach --pid 12345 --script-dir /opt/jmock/scripts --port 18663  # 挂载 mock agent 到目标 JVM 并加载脚本目录中的 .mock.json 规则",
  "- jm mock reload --pid 12345  # 脚本改动后从已挂载目录热重载规则，无需重启目标 JVM",
  "- jm mock list --pid 12345  # 列出目标 JVM 内已加载的 mock 规则及其启停状态",
  "- jm mock enable --pid 12345 --id pricing-timeout  # 按 id 启用单条 mock 规则",
  "- jm mock disable --pid 12345 --id pricing-timeout  # 按 id 停用单条 mock 规则",
  "- jm mock reset --pid 12345  # 一次性停用目标 JVM 内全部已加载的 mock 规则",
  "",
  "输入:",
  "- attach: --pid（必填）, --script-dir（必填）, --port（可选）, --debug（可选）",
  "- reload/list/reset: --pid（必填）",
  "- enable/disable: --pid（必填）, --id（必填）",
  "",
  "脚本:",
  "- 文件后缀: .mock.json",
  "- 关键字段: id, className, method, parameterTypes, returns / throws / script",
  "- 可选字段: when, enabled, priority, maxHits",
  "- parameterTypes 语法上可省略；有参或重载方法必须按实际签名填写",
  "- v1 精确匹配 className + method + parameterTypes",
  "- maxHits 为正整数；达到命中上限后放行原方法；未配置时本地 mock 不限次",
  "- 当前只增强非 void 方法，不 mock JDK bootstrap 类",
  "",
  "示例 .mock.json:",
  "```json",
  "[",
  "  {",
  '    "id": "pricing-return",',
  '    "className": "com.example.PricingService",',
  '    "method": "resolvePrice",',
  '    "parameterTypes": ["java.lang.String"],',
  '    "when": "args[0] == \'vip\'",',
  '    "returns": {',
  '      "skuId": 123456,',
  '      "price": 19900,',
  '      "currency": "CNY"',
  "    },",
  '    "enabled": true,',
  '    "priority": 10',
  "  },",
  "  {",
  '    "id": "pricing-timeout",',
  '    "className": "com.example.PricingService",',
  '    "method": "resolvePrice",',
  '    "parameterTypes": ["java.lang.String"],',
  '    "throws": {',
  '      "className": "java.lang.RuntimeException",',
  '      "message": "mock timeout"',
  "    }",
  "  }",
  "]",
  "```",
  "",
  "输出:",
  "- 结果协议: success / message / data",
  "- data: agent_endpoint、规则列表、reload 结果或启停结果",
  "",
  "常见误用:",
  "- 修改脚本后忘记执行 jm mock reload",
  "- 省略 --pid 并假设 jm 会记住上一个 JVM",
  "- 重载方法的 parameterTypes 写得不精确",
  "",
  "AI 使用建议:",
  "- pid 未知时先执行 jm list",
  "- attach 后用 jm mock list 校验规则是否加载",
  "- 修改脚本后先 reload，再验证业务接口返回",
  "",
  "【注意事项】:",
  '- script 字段必须为对象格式 {"mvel": "..."}，不能写成纯字符串。纯字符串会导致 RuleLoader 判定 isObject()=false 而丢弃整条规则，mock 静默失效。',
  "- MVEL2 实例化 Java 内部类必须使用 $ 二进制名（如 new com.example.Outer$Inner()），不支持 Java 的 outer.new Inner() 语法。static 内部类无需外部类实例，直接 new Outer$Inner() 即可。",
  "- MVEL2 脚本最后一行必须返回决策映射 ['action':'return', 'value':result]，或 ['action':'throw', 'className':'...', 'message':'...']，或 ['action':'continue']。直接返回业务对象会导致 parseDecision 抛异常，异常被 decideScript 静默吞掉后 mock 不生效。",
  '- parameterTypes 中内部类同样使用 $ 分隔（如 "com.example.Outer$Inner"），与 Java Class.getName() 二进制名一致。',
].join("\n");

const REMOTE_MOCK_HELP = [
  "jm remote-mock --help",
  "通过已有 JDWP debug 端口短期 mock 远程方法返回",
  "- 最终通过 forceEarlyReturn 让命中方法应用本地 .mock.json 规则。",
  "",
  "用途:",
  "- 连接远程 JVM 已开放的 JDWP 端口，不 attach mock-agent。",
  "- 远程 JVM 已开放的 JDWP debug 端口是前提。",
  "- 工具自动注册短生命周期隐藏方法进入事件；命中精确 className + method + parameterTypes 后执行 returns、throws 或 script.mvel 决策。",
  "- 适合低频短期调试，不适合作为高并发或长期稳定 mock 平台。",
  "",
  "使用方式:",
  "- jm remote-mock --host 10.190.132.20 --port 10188 --rules ./remote.mock.json",
  "",
  "输入:",
  "- --host（必填）: 远程 JDWP host",
  "- --port（必填）: 远程 JDWP port",
  "- --rules（必填）: 统一 .mock.json 规则文件",
  "- --max-hits（可选）: 规则未写 maxHits 时的默认命中上限，默认 1",
  "- --ttl-seconds（可选）: 会话生命周期，默认 300",
  "- --timeout-ms（可选）: helper 与 MVEL 决策超时，默认 3000",
  "",
  "规则示例:",
  "```json",
  "[",
  "  {",
  '    "id": "mock-query-name",',
  '    "className": "com.example.UserService",',
  '    "method": "queryName",',
  '    "parameterTypes": ["java.lang.Long"],',
  '    "returns": "mock-user"',
  "  },",
  "  {",
  '    "id": "mock-order-detail",',
  '    "className": "com.example.OrderService",',
  '    "method": "detail",',
  '    "parameterTypes": ["java.lang.String"],',
  '    "script": {',
  '      "mvel": "[\'action\':\'return\', \'value\':[\'id\': args[0], \'name\':\'demo\']]"',
  "    }",
  "  },",
  "  {",
  '    "id": "mock-pay-timeout",',
  '    "className": "com.example.PayService",',
  '    "method": "charge",',
  '    "parameterTypes": ["java.lang.Long"],',
  '    "throws": {',
  '      "className": "java.lang.IllegalStateException",',
  '      "message": "downstream timeout"',
  "    }",
  "  }",
  "]",
  "```",
  "",
  "规则协议:",
  "- remote-mock 与 jm mock 使用同一套 .mock.json 脚本协议。",
  "- returns 直接写 mock 返回值；标量直接镜像，复杂 POJO/List/Map 由目标 JVM 已加载 JSON 库反序列化。",
  "- throws.className 指定目标异常类，message 可选。",
  "- script.mvel 返回 MVEL 决策 Map: ['action':'return', 'value': ...]、['action':'throw', 'className':'...', 'message':'...'] 或 ['action':'continue']。",
  "- returns / throws / script 每条规则三选一。",
  "",
  "输出:",
  "- 结果协议: success / message / data",
  "- data: host、port、rule_count、applied、failures、timeouts",
  "",
  "常见误用:",
  "- 对同一个 JDWP 端口同时连接 IDEA 和 jm remote-mock",
  "- 省略 parameterTypes 导致重载方法无法精确区分",
  "- 把 remote-mock 用在高频入口或长期流量上",
  "",
  "相关命令对比:",
  "- mock: attach mock-agent 到目标 JVM，适合更稳定的规则 mock",
  "- remote-mock: 不 attach agent，通过 JDWP 隐藏事件做短期低频调试 mock",
  "",
  "AI 使用建议:",
  "- 多个接口放到一个 .mock.json 文件，由单个 remote-mock 会话管理",
  "- maxHits 保持小值，ttl-seconds 设置明确上限",
  "- 动态对象返回优先用 script.mvel；模拟下游故障用 throws.className",
].join("\n");

const REMOTE_WATCH_HELP = [
  "jm remote-watch --help",
  "通过已有 JDWP debug 端口观测远程方法的入参和返回值",
  "- 不修改方法行为，仅捕获调用数据并回传。",
  "",
  "用途:",
  "- 连接远程 JVM 已开放的 JDWP 端口，不 attach agent。",
  "- 注册方法进入和退出事件，在入口捕获参数，在出口捕获返回值或异常。",
  "- 默认捕获一次即自动关闭，适合快速诊断。",
  "- 适合低频短期观测，不适合高频或长期监控。",
  "",
  "使用方式:",
  "- jm remote-watch com.example.UserService.queryName --host 10.190.132.20 --port 10188",
  "- jm remote-watch com.example.UserService.queryName --host 10.190.132.20 --port 10188 --max-hits 3",
  "- jm remote-watch com.example.UserService.queryName --host 10.190.132.20 --port 10188 --expand-depth 5",
  "",
  "输入:",
  "- className.methodName（必填，位置参数）: 全限定类名和方法名，用最后一个点分隔",
  "- --host（必填）: 远程 JDWP host",
  "- --port（必填）: 远程 JDWP port",
  "- --max-hits（可选）: 捕获次数，默认 1",
  "- --ttl-seconds（可选）: 会话生命周期，默认 300",
  "- --timeout-ms（可选）: helper 超时，默认 3000",
  "- --when（可选）: 条件表达式，如 args[0]=='test'",
  "- --parameter-types（可选）: 逗号分隔的参数类型，用于重载方法区分",
  "- --expand-depth（可选）: 对象字段递归展开深度，默认 3；0 表示不展开（输出 @ClassName#id）",
  "",
  "对象展开:",
  "- 通过 JDI ObjectReference.getValues(fields) 递归遍历对象字段，与 IDEA 调试器原理一致",
  "- primitive/String 直接输出值，ObjectReference 展开为 {type, value: {field1: val1, ...}}",
  "- Collection/Map 输出摘要 {size=N, type=ArrayList}，不展开内部数组",
  "- 循环引用检测：输出 @ClassName#id (circular)",
  "- 深度用尽时退化为 @ClassName#id 引用标记",
  "",
  "输出:",
  "- 结果协议: success / message / data",
  "- data.observations: 观测快照数组，每条包含 method、location（AtExit/AtExceptionExit）、timestamp、cost_ms、params、result、is_exception",
  "",
  "常见误用:",
  "- 对同一个 JDWP 端口同时连接 IDEA 和 jm remote-watch",
  "- 在高频方法上使用大 maxHits 值",
  "",
  "相关命令对比:",
  "- remote-mock: 通过 JDWP 拦截并修改远程方法返回",
  "- remote-watch: 通过 JDWP 仅观测远程方法，不修改行为",
  "",
  "AI 使用建议:",
  "- 先用 --max-hits 1 快速验证目标方法是否被调用",
  "- 需要多次观测时递增 --max-hits",
  "- 看 is_exception=true 时关注 exception 字段定位异常根因",
  "- 需要查看 POJO 字段详情时使用 --expand-depth，默认 3 层通常足够",
].join("\n");

const OVERVIEW_HELP = [
  "jm --help",
  "面向 agent 与脚本的 JVM mock 工具：本地 mock 规则、远程 JDWP mock/观测、中文管理台。",
  "",
  "开始入口:",
  "- jm list: 先列出候选 JVM，再选一个稳定的 pid。",
  "- 目标复用规则: jm 不会隐式记住上一个 pid；选定目标后，后续命令继续显式传同一个 `--pid`。",
  "",
  "核心命令:",
  "- jm mock: 注入本地 mock 脚本并管理目标 JVM 内的 mock 规则（attach/reload/list/enable/disable/reset）。",
  "- jm remote-mock: 通过已有 JDWP debug 端口短期 mock 远程方法返回。",
  "- jm remote-watch: 通过已有 JDWP debug 端口观测远程方法的入参和返回值。",
  "- jm localcall: 本地调用转发（按 domain/channel 把 caller 对 provider 的调用就地改道到本地 provider JVM）。",
  "- jm web: 启动中文 mock 管理台（顺带启动 cli-bridge）。",
  "- jm bridge: 单独启动 cli-bridge（供 mock 规则 cli 类规则与 IDEA 插件回调 CLI）。",
  "",
  "通用规则:",
  "- help 输出终端文本，使用 jm --help 或 jm <命令> --help 查看",
  "- attach/localcall 前确保 `java`、`jps` 在 PATH 中可用",
  "- mock agent 兼容目标 JDK 8-21",
].join("\n");

const LIST_HELP = [
  "jm list --help",
  "列出本机 JVM 进程（jps -l）与环境状态",
  "",
  "使用方式:",
  "- jm list",
  "",
  "输出:",
  "- data.environment: java/jps/javac 可执行文件路径与缺失项",
  "- data.processes: {pid, main_class, raw_line} 数组；后续命令显式传同一个 `--pid`。",
].join("\n");

const LOCALCALL_HELP = [
  "jm localcall --help",
  "本地调用转发：把 caller 对 provider 的 OSP/Saturn 调用就地改道到本地 provider JVM",
  "",
  "用途:",
  "- 双端 attach mock-agent 后，provider 侧被动捕获 Spring ApplicationContext；",
  "  caller 侧写入 forward 规则，命中 OSP domain 的调用直接 HTTP 转发到 provider agent。",
  "",
  "使用方式:",
  "- jm localcall enable --domain osp-ptp-admin.vip.vip.com [--from-pid N] [--to-pid M] [--port P]",
  "- jm localcall enable --channel channel.example --from-pid N --to-pid M --class-name com.example.Producer --method publish",
  "- jm localcall disable --domain osp-ptp-admin.vip.vip.com --from-pid N",
  "- jm localcall status [--from-pid N] [--domain X]",
  "",
  "输入:",
  "- --domain: OSP domain（enable 按它自动发现两端 pid，也可用 --from-pid/--to-pid 显式指定）",
  "- --channel: VMS channel（channel 模式；经 curl-flow 发现 jobClass/jobName 后生成 saturn-direct 规则）",
  "- --class-name / --method / --parameter-types: channel 模式的 caller 拦截点，不绑定固定 Producer",
  "- --project: 可选，规则写入 ~/.jmock/projects/<project>/；省略时仍用临时目录 ~/.jmock/mock-scripts/pid-<pid>/",
  "- --port: provider mock-agent 控制端口（默认 18663 + pid % 1000，等于 18680 时改用 18681；占用则顺延）",
  "",
  "注意:",
  "- provider 的 Spring 上下文由 agent 内被动捕获：需要目标发生一次 bean 解析或 servlet 请求；",
  "  纯后台（Saturn worker）JVM 请用 -javaagent:<path>/jrunmock-agent.jar 启动。",
  "- 正式脚本库是 ~/.jmock/projects/<project>/；pid 目录只是 localcall 临时工作区，不是归档位置。",
].join("\n");

const WEB_HELP = [
  "jm web --help",
  "启动本地中文 Mock 管理台（127.0.0.1）",
  "",
  "使用方式:",
  "- jm web",
  "- jm web --port 18680",
  "",
  "说明:",
  "- 启动成功后输出本地地址；页面用于扫描 JVM、挂载 mock-agent、编辑 .mock.json、启停规则、查看命中指标和 remote-mock 会话快照。",
  "- 启动时会顺带在 127.0.0.1:37042 启动 cli-bridge（已在运行则复用），供 agent 内 cli 类 mock 规则回调 CLI。",
  "- 所有 /api/* 仅监听 127.0.0.1，Host 只允许 127.0.0.1 与 localhost。",
].join("\n");

const BRIDGE_HELP = [
  "jm bridge --help",
  "单独启动 cli-bridge HTTP 服务（默认 127.0.0.1:37042）",
  "",
  "使用方式:",
  "- jm bridge",
  "- jm bridge --port 37042",
  "",
  "说明:",
  "- POST /cli-exec 在本机执行命令并返回 stdout，供 mock-agent 内 cli 类 mock 规则、legacy saturn cliDiscovery 规则与 IDEA 插件回调。",
  "- 前台常驻：Ctrl+C 或 SIGTERM 退出。jm web 已顺带启动时无需单独执行。",
].join("\n");

export const HELP_TEXTS: Record<HelpTopic, string> = {
  overview: OVERVIEW_HELP,
  list: LIST_HELP,
  mock: MOCK_HELP,
  localcall: LOCALCALL_HELP,
  "remote-mock": REMOTE_MOCK_HELP,
  "remote-watch": REMOTE_WATCH_HELP,
  web: WEB_HELP,
  bridge: BRIDGE_HELP,
};

function stripHelpOnlyTokens(argv: string[]): string[] {
  const result: string[] = [];
  for (const token of argv) {
    if (HELP_FLAGS.has(token)) {
      continue;
    }
    result.push(token);
  }
  return result;
}

const TOPIC_ALIASES: Record<string, HelpTopic> = {
  "mock attach": "mock",
  "mock reload": "mock",
  "mock list": "mock",
  "mock enable": "mock",
  "mock disable": "mock",
  "mock reset": "mock",
};

export function normalizeHelpTarget(argv: string[]): string | null {
  if (argv.length === 0) {
    return "";
  }

  const [first] = argv;
  if (HELP_FLAGS.has(first)) {
    const topicArgs = stripHelpOnlyTokens(argv.slice(1));
    return topicArgs.join(" ").trim();
  }

  const helpFlagIndex = argv.findIndex((token) => HELP_FLAGS.has(token));
  if (helpFlagIndex >= 0) {
    return argv.slice(0, helpFlagIndex).join(" ").trim();
  }

  return null;
}

function resolveHelpTopic(target: string): HelpTopic {
  const trimmed = target.trim();
  if (!trimmed || trimmed === "overview") {
    return "overview";
  }

  const lowered = trimmed.toLowerCase();
  if ((HELP_TOPICS as readonly string[]).includes(lowered)) {
    return lowered as HelpTopic;
  }

  const alias = TOPIC_ALIASES[lowered];
  if (alias) {
    return alias;
  }

  throw new Error(`未知帮助主题: ${target}. 可用主题: ${HELP_TOPICS.join(", ")}`);
}

export function buildHelpText(): string {
  return [
    HELP_TEXTS.overview,
    "",
    "查看子命令详细帮助:",
    "  jm <命令> --help",
  ].join("\n");
}

export function buildTopicHelpText(target: string): string {
  const topic = resolveHelpTopic(target);
  return HELP_TEXTS[topic];
}
