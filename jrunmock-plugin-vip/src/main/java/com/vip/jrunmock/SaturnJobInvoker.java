package com.vip.jrunmock;

import io.jrunmock.ControlResponses;
import io.jrunmock.JsonBridge;
import io.jrunmock.JrunmockAgent;
import io.jrunmock.MockReplyRuleRegistry;
import io.jrunmock.SpringContextBridge;
import io.jrunmock.SpringContextLocator;

import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SaturnJobInvoker {
    private SaturnJobInvoker() {}

    public static Object handle(Map<String, Object> body) throws Exception {
            if (!SpringContextLocator.locate()) {
                return new ControlResponses.ResponseEnvelope(503, ControlResponses.errorBody("no_context",
                        "Spring ApplicationContext not captured yet; the agent captures it on the first bean resolution or servlet request (jm localcall enable waits on /health spring_context)"));
            }
            String jobClass = (String) body.get("jobClass");
            String payloadBase64 = (String) body.get("payload");
            String jobName = (String) body.get("jobName");
            Object shardItemObj = body.get("shardItem");
            Integer shardItem = shardItemObj instanceof Number ? ((Number) shardItemObj).intValue() : 0;
            String shardParam = (String) body.get("shardParam");

            // 本地 mock envelope（[{"action":"script","script":...}]）或纯 JSON 返回值：目标 JVM 内除本 Job 外的
            // 其它调用（查数仓、判 LLM、再发下游 VMS）全部由这份 envelope 代答，原业务逻辑不执行。
            String mockReplyBase64 = (String) body.get("mockReply");
            if (mockReplyBase64 != null && !mockReplyBase64.isEmpty()) {
                return invokeSaturnJobWithMockReply(body, mockReplyBase64, jobClass, jobName, shardItem, shardParam);
            }

            if (jobClass == null || jobClass.trim().isEmpty()) {
                return ControlResponses.error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "jobClass is required");
            }

            try {
                Object ctx = SpringContextBridge.get();
                Class<?> ctxClass = ctx.getClass();
                java.lang.reflect.Method getBeanMethod = ctxClass.getMethod("getBean", Class.class);
                ClassLoader appCL = ctxClass.getClassLoader();

                Class<?> jobClassResolved = Class.forName(jobClass, false, appCL);
                Object jobBean = getBeanMethod.invoke(ctx, jobClassResolved);

                // Decode payload
                byte[] payloadBytes = null;
                if (payloadBase64 != null && !payloadBase64.isEmpty()) {
                    payloadBytes = java.util.Base64.getDecoder().decode(payloadBase64);
                }

                // Construct MsgHolder
                Object msgHolder = constructMsgHolder(payloadBytes, appCL);

                // Build SaturnJobExecutionContext (jobParameter etc. from request / jobConfig)
                Object shardingContext = constructShardingContext(body, jobName, jobClass, shardItem, shardParam, appCL);

                // Find and invoke handleMsgJob method
                java.lang.reflect.Method handleMethod = findHandleMsgJobMethod(jobBean.getClass(), appCL);
                Object result = handleMethod.invoke(jobBean,
                        jobName != null ? jobName : jobClass,
                        shardItem,
                        shardParam,
                        msgHolder,
                        shardingContext);

                // Serialize result
                return ControlResponses.ok("result", JsonBridge.toJson(result, appCL),
                        "resultType", result != null ? result.getClass().getName() : "void");
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getTargetException();
                Map<String, Object> errBody = ControlResponses.errorBody("exception", cause.getMessage());
                errBody.put("exceptionClass", cause.getClass().getName());
                try {
                    errBody.put("result", JsonBridge.toJson(cause, cause.getClass().getClassLoader()));
                } catch (Exception ignored) {
                }
                return new ControlResponses.ResponseEnvelope(HttpURLConnection.HTTP_OK, errBody);
            } catch (ClassNotFoundException e) {
                return ControlResponses.error(HttpURLConnection.HTTP_BAD_REQUEST, "class_not_found", e.getMessage());
            } catch (NoSuchMethodException e) {
                return ControlResponses.error(HttpURLConnection.HTTP_BAD_REQUEST, "method_not_found",
                        "handleMsgJob not found on " + jobClass + ": " + e.getMessage());
            }
        }

        @SuppressWarnings("unchecked")
        private static Object invokeSaturnJobWithMockReply(Map<String, Object> body, String mockReplyBase64, String jobClass,
                                                    String jobName, Integer shardItem, String shardParam) throws Exception {
            Object ctx = null;
            try {
                ctx = SpringContextBridge.get();
            } catch (Throwable noContext) {
                JrunmockAgent.debug("invoke-saturn-job mockReply: no ApplicationContext, running envelope only: "
                        + noContext.getMessage());
            }
            ClassLoader appCL = ctx != null ? ctx.getClass().getClassLoader() : null;
            // 记下调用线程原本的上下文 ClassLoader：MVEL 表达式引用应用类需要它，
            // 且 before/after 执行的 Kotlin/Java 脚本（emit 回调等）依赖线程上下文而不是参数类型。
            ClassLoader previousTccl = Thread.currentThread().getContextClassLoader();
            try {
                byte[] decoded = java.util.Base64.getDecoder().decode(mockReplyBase64);
                String replyText = new String(decoded, StandardCharsets.UTF_8);
                if (replyText.trim().startsWith("[")) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> rules = (List<Map<String, Object>>) JsonBridge.parseJson(replyText, List.class, appCL);
                    MockReplyRuleRegistry.install(rules);
                } else {
                    MockReplyRuleRegistry.installScriptMode(replyText);
                }

                String payloadBase64 = (String) body.get("payload");
                byte[] payloadBytes = payloadBase64 == null || payloadBase64.isEmpty()
                        ? null : java.util.Base64.getDecoder().decode(payloadBase64);
                Object msgHolder = constructMsgHolder(payloadBytes, appCL);
                Object shardingContext = constructShardingContext(body, jobName, jobClass, shardItem, shardParam, appCL);

                ClassLoader jobCL = appCL != null ? appCL : Thread.currentThread().getContextClassLoader();
                if (jobCL != null) {
                    Thread.currentThread().setContextClassLoader(jobCL);
                }
                Object jobBean = null;
                if (jobClass != null && !jobClass.trim().isEmpty()) {
                    try {
                        jobBean = ctx.getClass().getMethod("getBean", Class.class)
                                .invoke(ctx, Class.forName(jobClass, false, appCL));
                    } catch (Exception notABean) {
                        JrunmockAgent.debug("invoke-saturn-job mockReply: " + jobClass + " not resolvable as bean ("
                                + notABean.getMessage() + "), running envelope only");
                    }
                }

                if (jobBean != null) {
                    java.lang.reflect.Method handleMethod = findHandleMsgJobMethod(jobBean.getClass(), appCL);
                    Object result = handleMethod.invoke(jobBean,
                            jobName != null ? jobName : jobClass, shardItem, shardParam, msgHolder, shardingContext);
                    Map<String, Object> response = ControlResponses.ok("result", JsonBridge.toJson(result, appCL));
                    response.put("resultType", result != null ? result.getClass().getName() : "void");
                    response.put("mockReply", MockReplyRuleRegistry.snapshot());
                    return response;
                }
                return ControlResponses.ok("mockReply", MockReplyRuleRegistry.snapshot());
            } finally {
                Thread.currentThread().setContextClassLoader(previousTccl);
                MockReplyRuleRegistry.clear();
            }
        }

        @SuppressWarnings("unchecked")
        private static Object constructShardingContext(Map<String, Object> body, String jobName, String jobClass,
                                                Integer shardItem, String shardParam, ClassLoader appCL) {
            try {
                Class<?> contextClass = Class.forName("com.vip.saturn.job.SaturnJobExecutionContext", false, appCL);
                Object ctx = contextClass.getDeclaredConstructor().newInstance();

                Map<String, Object> jobConfig = null;
                Object rawConfig = body.get("jobConfig");
                if (rawConfig instanceof Map) {
                    jobConfig = (Map<String, Object>) rawConfig;
                }

                String resolvedJobName = firstNonEmpty(stringFrom(jobConfig, "jobName"), jobName, jobClass);
                String resolvedJobClass = firstNonEmpty(stringFrom(jobConfig, "jobClass"), jobClass);
                String jobParameter = firstNonEmpty(asString(body.get("jobParameter")), stringFrom(jobConfig, "jobParameter"));
                String queueName = firstNonEmpty(asString(body.get("queueName")), stringFrom(jobConfig, "queueName"));
                String timeZone = firstNonEmpty(asString(body.get("timeZone")), stringFrom(jobConfig, "timeZone"));
                String cron = firstNonEmpty(asString(body.get("cron")), stringFrom(jobConfig, "cron"));
                Integer shardingTotalCount = firstNumber(body.get("shardingTotalCount"), numberFrom(jobConfig, "shardingTotalCount"));
                Integer processCountIntervalSeconds = firstNumber(body.get("processCountIntervalSeconds"), numberFrom(jobConfig, "processCountIntervalSeconds"));
                Integer loadLevel = firstNumber(body.get("loadLevel"), numberFrom(jobConfig, "loadLevel"));

                invokeStringSetter(ctx, "setJobName", resolvedJobName);
                invokeStringSetter(ctx, "setJobClass", resolvedJobClass);
                invokeStringSetter(ctx, "setJobParameter", jobParameter != null ? jobParameter : "");
                invokeStringSetter(ctx, "setQueueName", queueName);
                invokeStringSetter(ctx, "setTimeZone", timeZone);
                invokeStringSetter(ctx, "setCron", cron);
                if (shardingTotalCount != null) {
                    invokeIntSetter(ctx, "setShardingTotalCount", shardingTotalCount.intValue());
                }
                if (processCountIntervalSeconds != null) {
                    invokeIntSetter(ctx, "setProcessCountIntervalSeconds", processCountIntervalSeconds.intValue());
                }
                if (loadLevel != null) {
                    try {
                        contextClass.getMethod("setLoadLevel", Integer.class).invoke(ctx, loadLevel);
                    } catch (NoSuchMethodException ignored) {
                        invokeIntSetter(ctx, "setLoadLevel", loadLevel.intValue());
                    }
                }

                if (shardItem != null) {
                    java.util.ArrayList<Integer> items = new java.util.ArrayList<Integer>();
                    items.add(shardItem);
                    try {
                        contextClass.getMethod("setShardingItems", java.util.List.class).invoke(ctx, items);
                    } catch (NoSuchMethodException ignored) {
                    }
                }

                String sip = firstNonEmpty(asString(body.get("shardingItemParameters")), stringFrom(jobConfig, "shardingItemParameters"));
                if (sip != null && !sip.isEmpty()) {
                    try {
                        java.util.Map<Integer, String> sipMap = new java.util.LinkedHashMap<Integer, String>();
                        for (String part : sip.split(",")) {
                            String trimmed = part.trim();
                            if (trimmed.isEmpty()) continue;
                            int eq = trimmed.indexOf('=');
                            if (eq <= 0) continue;
                            try {
                                int item = Integer.parseInt(trimmed.substring(0, eq).trim());
                                sipMap.put(item, trimmed.substring(eq + 1));
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        if (shardParam != null && shardItem != null && !sipMap.containsKey(shardItem)) {
                            sipMap.put(shardItem, shardParam);
                        }
                        contextClass.getMethod("setShardingItemParameters", java.util.Map.class).invoke(ctx, sipMap);
                    } catch (NoSuchMethodException ignored) {
                    }
                } else if (shardParam != null && shardItem != null) {
                    try {
                        java.util.Map<Integer, String> sipMap = new java.util.LinkedHashMap<Integer, String>();
                        sipMap.put(shardItem, shardParam);
                        contextClass.getMethod("setShardingItemParameters", java.util.Map.class).invoke(ctx, sipMap);
                    } catch (NoSuchMethodException ignored) {
                    }
                }

                return ctx;
            } catch (ClassNotFoundException e) {
                JrunmockAgent.debug("SaturnJobExecutionContext class not found, passing null to handleMsgJob");
                return null;
            } catch (Exception e) {
                JrunmockAgent.debug("Failed to construct SaturnJobExecutionContext: " + e.getMessage());
                try {
                    Class<?> contextClass = Class.forName("com.vip.saturn.job.SaturnJobExecutionContext", false, appCL);
                    Object ctx = contextClass.getDeclaredConstructor().newInstance();
                    String jp = asString(body.get("jobParameter"));
                    invokeStringSetter(ctx, "setJobParameter", jp != null ? jp : "");
                    return ctx;
                } catch (Exception ignored) {
                    return null;
                }
            }
        }

        private static String asString(Object value) {
            if (value == null) return null;
            if (value instanceof String) return (String) value;
            return String.valueOf(value);
        }

        private static String stringFrom(Map<String, Object> map, String key) {
            if (map == null) return null;
            return asString(map.get(key));
        }

        private static Integer numberFrom(Map<String, Object> map, String key) {
            if (map == null) return null;
            return asNumber(map.get(key));
        }

        private static Integer asNumber(Object value) {
            if (value == null) return null;
            if (value instanceof Number) return ((Number) value).intValue();
            if (value instanceof String) {
                String t = ((String) value).trim();
                if (t.isEmpty()) return null;
                try { return Integer.valueOf(t); } catch (NumberFormatException e) { return null; }
            }
            return null;
        }

        private static String firstNonEmpty(String... values) {
            if (values == null) return null;
            for (String v : values) {
                if (v != null && !v.trim().isEmpty()) return v;
            }
            return null;
        }

        private static Integer firstNumber(Object a, Integer b) {
            Integer n = asNumber(a);
            return n != null ? n : b;
        }

        private static void invokeStringSetter(Object target, String method, String value) throws Exception {
            if (value == null) return;
            try {
                target.getClass().getMethod(method, String.class).invoke(target, value);
            } catch (NoSuchMethodException ignored) {
            }
        }

        private static void invokeIntSetter(Object target, String method, int value) throws Exception {
            try {
                target.getClass().getMethod(method, int.class).invoke(target, value);
            } catch (NoSuchMethodException e) {
                try {
                    target.getClass().getMethod(method, Integer.class).invoke(target, Integer.valueOf(value));
                } catch (NoSuchMethodException ignored) {
                }
            }
        }


        private static Object constructMsgHolder(byte[] payloadBytes, ClassLoader appCL) throws Exception {
            try {
                Class<?> msgHolderClass = Class.forName("com.vip.saturn.job.msg.MsgHolder", false, appCL);
                if (payloadBytes != null) {
                    try {
                        java.lang.reflect.Constructor<?> constructor = msgHolderClass.getConstructor(byte[].class);
                        return constructor.newInstance((Object) payloadBytes);
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                // No single-byte[] ctor; instantiate via no-arg ctor then inject payloadBytes.
                Object holder;
                try {
                    java.lang.reflect.Constructor<?> constructor = msgHolderClass.getConstructor();
                    holder = constructor.newInstance();
                } catch (NoSuchMethodException ignored) {
                    holder = msgHolderClass.newInstance();
                }
                if (payloadBytes != null) {
                    try {
                        java.lang.reflect.Method setPayload = msgHolderClass.getMethod("setPayloadBytes", byte[].class);
                        setPayload.invoke(holder, (Object) payloadBytes);
                    } catch (NoSuchMethodException ignored2) {
                        // No setter — write the private field directly
                        try {
                            java.lang.reflect.Field field = msgHolderClass.getDeclaredField("payloadBytes");
                            field.setAccessible(true);
                            field.set(holder, payloadBytes);
                        } catch (NoSuchFieldException ignored3) {
                        }
                    }
                }
                return holder;
            } catch (ClassNotFoundException e) {
                // MsgHolder not on classpath - return null, let handleMsgJob handle it
                JrunmockAgent.debug("MsgHolder class not found, passing null to handleMsgJob");
                return null;
            }
        }

        private static java.lang.reflect.Method findHandleMsgJobMethod(Class<?> beanClass, ClassLoader appCL) throws NoSuchMethodException {
            // Try exact signature: handleMsgJob(String, Integer, String, MsgHolder, SaturnJobExecutionContext)
            try {
                Class<?> msgHolderClass = Class.forName("com.vip.saturn.job.msg.MsgHolder", false, appCL);
                Class<?> contextClass = Class.forName("com.vip.saturn.job.SaturnJobExecutionContext", false, appCL);
                return beanClass.getMethod("handleMsgJob", String.class, Integer.class, String.class, msgHolderClass, contextClass);
            } catch (ClassNotFoundException ignored) {
            }
            // Fallback: find by name and parameter count
            for (java.lang.reflect.Method m : beanClass.getMethods()) {
                if (m.getName().equals("handleMsgJob") && m.getParameterCount() == 5) {
                    return m;
                }
            }
            // Try 4-parameter variant
            for (java.lang.reflect.Method m : beanClass.getMethods()) {
                if (m.getName().equals("handleMsgJob") && m.getParameterCount() >= 3) {
                    return m;
                }
            }
            throw new NoSuchMethodException("handleMsgJob not found on " + beanClass.getName());
        }
    }
