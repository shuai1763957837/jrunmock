# Testing

## 测试分层

- 单元测试：覆盖命令构建、输出解析、daemon 协议、会话管理和 CLI 路由
- 资产测试：校验 `src/generated/*.json` 的结构一致性和开源清洁度
- 集成测试：基于 `demo/java-demo/` 启动真实 JVM，验证查询、观察和热更新命令

## 运行

```bash
npm test
```

如果只想跑真实集成测试：

```bash
npx vitest run test/live-e2e.test.ts
```
