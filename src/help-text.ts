export const HELP_FLAGS = new Set(["-h", "--help"]);

export const HELP_TOPICS = [
  "overview",
  "list",
  "mock",
  "localcall",
  "web",
  "bridge",
] as const;

export type HelpTopic = (typeof HELP_TOPICS)[number];

const MOCK_HELP = [
  "jrunmock mock --help",
  "注入本地 mock 脚本并管理目标 JVM 内的 mock 规则",
  "",
  "用途:",
  "- 将 .mock.json 脚本目录加载到已运行 JVM。",
  "- 命中指定 className + method + parameterTypes 后返回 mock 数据或抛出配置异常。",
  "- 脚本变更后用 reload 重载，不需要重启目标 JVM。",
  "",
  "使用方式:",
  "- jrunmock mock attach --pid 12345 --script-dir /opt/jmock/scripts --port 18663  # 挂载 mock agent 到目标 JVM 并加载脚本目录中的 .mock.json 规则",
  "- jrunmock mock reload --pid 12345  # 脚本改动后从已挂载目录热重载规则，无需重启目标 JVM",
  "- jrunmock mock list --pid 12345  # 列出目标 JVM 内已加载的 mock 规则及其启停状态",
  "- jrunmock mock enable --pid 12345 --id pricing-timeout  # 按 id 启用单条 mock 规则",
  "- jrunmock mock disable --pid 12345 --id pricing-timeout  # 按 id 停用单条 mock 规则",
  "- jrunmock mock reset --pid 12345  # 一次性停用目标 JVM 内全部已加载的 mock 规则",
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
  "- void 方法也可以 mock：throws 会抛出配置的异常，returns 会跳过原方法体。不 mock JDK bootstrap 类（java.*、javax.* 等）",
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
  "- 修改脚本后忘记执行 jrunmock mock reload",
  "- 省略 --pid 并假设 jrunmock 会记住上一个 JVM",
  "- 重载方法的 parameterTypes 写得不精确",
  "",
  "AI 使用建议:",
  "- pid 未知时先执行 jrunmock list",
  "- attach 后用 jrunmock mock list 校验规则是否加载",
  "- 修改脚本后先 reload，再验证业务接口返回",
  "",
  "【注意事项】:",
  '- script 字段必须为对象格式 {"mvel": "..."}，不能写成纯字符串。纯字符串会导致 RuleLoader 判定 isObject()=false 而丢弃整条规则，mock 静默失效。',
  "- MVEL2 实例化 Java 内部类必须使用 $ 二进制名（如 new com.example.Outer$Inner()），不支持 Java 的 outer.new Inner() 语法。static 内部类无需外部类实例，直接 new Outer$Inner() 即可。",
  "- MVEL2 脚本最后一行必须返回决策映射 ['action':'return', 'value':result]，或 ['action':'throw', 'className':'...', 'message':'...']，或 ['action':'continue']。直接返回业务对象会导致 parseDecision 抛异常，异常被 decideScript 静默吞掉后 mock 不生效。",
  '- parameterTypes 中内部类同样使用 $ 分隔（如 "com.example.Outer$Inner"），与 Java Class.getName() 二进制名一致。',
].join("\n");

const OVERVIEW_HELP = [
  "jrunmock --help",
  "面向 agent 与脚本的 JVM mock 工具：本地 mock 规则、中文管理台。",
  "",
  "开始入口:",
  "- jrunmock list: 先列出候选 JVM，再选一个稳定的 pid。",
  "- 目标复用规则: jrunmock 不会隐式记住上一个 pid；选定目标后，后续命令继续显式传同一个 `--pid`。",
  "",
  "核心命令:",
  "- jrunmock mock: 注入本地 mock 脚本并管理目标 JVM 内的 mock 规则（attach/reload/list/enable/disable/reset）。",
  "- jrunmock localcall: 本地调用转发（按 domain/channel 把 caller 对 provider 的调用就地改道到本地 provider JVM）。",
  "- jrunmock web: 启动中文 mock 管理台（顺带启动 cli-bridge）。",
  "- jrunmock bridge: 单独启动 cli-bridge（供 mock 规则 cli 类规则与 IDEA 插件回调 CLI）。",
  "",
  "通用规则:",
  "- help 输出终端文本，使用 jrunmock --help 或 jrunmock <命令> --help 查看",
  "- attach/localcall 前确保 `java`、`jps` 在 PATH 中可用",
  "- mock agent 兼容目标 JDK 8-21",
  "- jrunmock --version（或 -v / -V / version）输出版本号",
].join("\n");

const LIST_HELP = [
  "jrunmock list --help",
  "列出本机 JVM 进程（jps -l）与环境状态",
  "",
  "使用方式:",
  "- jrunmock list",
  "",
  "输出:",
  "- data.environment: java/jps/javac 可执行文件路径与缺失项",
  "- data.processes: {pid, main_class, raw_line} 数组；后续命令显式传同一个 `--pid`。",
].join("\n");

const LOCALCALL_HELP = [
  "jrunmock localcall --help",
  "本地调用转发：把 caller 对另一进程的调用改道到本机 provider JVM",
  "",
  "用途:",
  "- 核心提供转到另一进程 `/invoke` 的 peer/invoke 转发。",
  "- `--domain` / `--channel` 等中间件发现能力由 CLI 插件提供；未安装插件时这些选项会明确报错。",
  "",
  "使用方式:",
  "- jrunmock localcall enable --domain example.service [--from-pid N] [--to-pid M] [--port P]",
  "- jrunmock localcall status [--from-pid N] [--domain X]",
  "- jrunmock localcall disable --domain example.service --from-pid N",
  "",
  "输入:",
  "- --domain / --channel: 需要已安装的 CLI 插件；核心本身不绑定特定中间件。",
  "- --from-pid / --to-pid: 显式指定 caller 与 provider 进程。",
  "- --port: provider mock-agent 控制端口。",
  "",
  "注意:",
  "- 没有插件时，带 domain 或专用 forward.mode 的规则会在加载时明确失败，不会静默忽略。",
  "- 状态目录默认 ~/.jrunmock；仅当旧目录 ~/.jmock 存在且 ~/.jrunmock 不存在时沿用 ~/.jmock（JRUNMOCK_STATE_DIR / JM_STATE_DIR 可覆盖）。",
].join("\n");

const WEB_HELP = [
  "jrunmock web --help",
  "启动本地中文 Mock 管理台（127.0.0.1）",
  "",
  "使用方式:",
  "- jrunmock web",
  "- jrunmock web --port 18680",
  "",
  "说明:",
  "- 启动成功后输出本地地址；页面用于扫描 JVM、挂载 mock-agent、编辑 .mock.json、启停规则、查看命中指标。",
  "- 启动时会顺带在 127.0.0.1:37042 启动 cli-bridge（已在运行则复用），供 agent 内 cli 类 mock 规则回调 CLI。",
  "- 所有 /api/* 仅监听 127.0.0.1，Host 只允许 127.0.0.1 与 localhost。",
].join("\n");

const BRIDGE_HELP = [
  "jrunmock bridge --help",
  "单独启动 cli-bridge HTTP 服务（默认 127.0.0.1:37042）",
  "",
  "使用方式:",
  "- jrunmock bridge",
  "- jrunmock bridge --port 37042",
  "",
  "说明:",
  "- POST /cli-exec 在本机执行命令并返回 stdout，供 mock-agent 内 cli 类 mock 规则与 IDEA 插件回调。",
  "- 前台常驻：Ctrl+C 或 SIGTERM 退出。jrunmock web 已顺带启动时无需单独执行。",
  "- 只绑定 127.0.0.1。Host 必须是 127.0.0.1 / localhost / [::1]（缺失也拒绝）。",
  "- Origin 缺失（Java 客户端不带）或为本机回环地址才放行，其他来源返回 403。",
  "- Content-Type 必须是 application/json，text/plain 等浏览器简单请求返回 415。",
  "- Windows 上只有目标命令是 .cmd / .bat 时才经 shell 执行，.exe 直接执行。",
].join("\n");

export const HELP_TEXTS: Record<HelpTopic, string> = {
  overview: OVERVIEW_HELP,
  list: LIST_HELP,
  mock: MOCK_HELP,
  localcall: LOCALCALL_HELP,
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
    "  jrunmock <命令> --help",
  ].join("\n");
}

export function buildTopicHelpText(target: string): string {
  const topic = resolveHelpTopic(target);
  return HELP_TEXTS[topic];
}
