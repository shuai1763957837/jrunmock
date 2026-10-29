# JMock Mock-Agent 本地调用增强 — 用户原始输入

## 输入 1: 初始需求

> 查看一下当前的项目架构 你只需要关注 ptp-admin 和osp-ptp-admin 如果现在我启动两个项目 怎么可以本地ptp-admin调用到 osp-ptp-admin 目前如果没有任何限制的话 会调用到osp接口 进行远程调用 我希望开启一个简单的配置 直接本地之间就可以调用原理是通过jm的bean-call方法 找到两个pid之间的关系 即可你需要帮我找一下这个 关系 实现开关级别的简单控制就可以直接调用的方式

## 输入 2: 补充提示



## 输入 4: 核心需求重新定义（最关键）

>  我的想法是 只要被jm mock被代理的方法 并且属于osp方法 代理的类型还是osp这种类型 后续所有调用该osp服务的api都走本地 我举一个例子 ptp-amdin调用 com.vip.api.ptpadmin.service.PtpAdminService#createSingleTag 这个方法 这个类为com.vip.api.ptpadmin.service.PtpAdminService 被com.vip.osp.core.idl.annotation.processor 注解修饰了 取 domain 的值 osp-ptp-admin.vip.vip.com 查看本地开启开关的pid方法是否存在 domain为 osp-ptp-admin.vip.vip.com 这个域的pid 存在则直接调用这个pid内的这个方法即可 bean-call即可调用 ptp-admin内则被jm mock代理过的 增强 jm mock支持 ("execution(* com.example.service.*.*(..)) && target(com.example.service.UserServiceImpl)") 这种切点表达式

---

## 关键信息提取

### 示例的核心流程

```
1. ptp-admin 调用 PtpAdminService.createSingleTag()
2. PtpAdminService 被 @OspService 注解修饰，domain = "osp-ptp-admin.vip.vip.com"
3. OSP Client (PtpAdminServiceClient) 向远程发起 RPC 调用
4. 增强 JMock mock-agent 支持切点表达式拦截这些 Client 调用
5. 拦截后通过 bean-call 转发到本地 osp-ptp-admin JVM 中的对应 Bean
6.  一条jm mock开启/关闭某个 domain 的本地调用
```

### 关键设计约束

- 侵入性低、可移植
- 一条命令开关，不需要逐方法配置
- 利用 OSP 注解的 domain 值做路由判断
- 利用 JMock mock 的切点表达式做拦截
- 利用 JMock bean-call 做跨 JVM 调用
- 目标 JVM (osp-ptp-admin) 也需要 attach mock-agent 以暴露 /invoke 端点
