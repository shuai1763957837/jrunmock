package io.jrunmock;

import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SpringBeanInvoker {
    private SpringBeanInvoker() {}

    static Object handle(Map<String, Object> body) throws Exception {
            if (!SpringContextLocator.locateAndWait()) {
                long waited = SpringContextLocator.resolveWaitMs();
                return new MockHttpServer.ResponseEnvelope(503, MockHttpServer.errorBody("no_context",
                        "Spring ApplicationContext was not found after waiting " + waited
                                + "ms. The agent looks for an existing context via ContextLoader, JVM shutdown hooks, "
                                + "JMX, and static fields after attach, then waits briefly in case the process is still starting. "
                                + "Retry shortly, or start the process with -javaagent so the context can be captured during refresh."));
            }
            Object ifaceObj = body.get("interface");
            String method = (String) body.get("method");
            Object paramTypesObj = body.get("parameterTypes");
            Object argsObj = body.get("args");

            if (method == null || method.trim().isEmpty()) {
                return MockHttpServer.error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "method is required");
            }

            try {
                Object ctx = SpringContextBridge.get();
                Class<?> ctxClass = ctx.getClass();
                java.lang.reflect.Method getBeanMethod = ctxClass.getMethod("getBean", Class.class);

                ClassLoader appCL = ctxClass.getClassLoader();
                Class<?> ifaceClass = null;
                if (ifaceObj instanceof String && !((String) ifaceObj).trim().isEmpty()) {
                    ifaceClass = Class.forName((String) ifaceObj, false, appCL);
                }

                Object bean;
                if (ifaceClass != null) {
                    bean = getBeanMethod.invoke(ctx, ifaceClass);
                } else {
                    return MockHttpServer.error(HttpURLConnection.HTTP_BAD_REQUEST, "invalid_request", "interface is required");
                }

                Class<?>[] paramTypeArray = resolveParameterTypes(paramTypesObj, appCL);
                java.lang.reflect.Method targetMethod = findMethod(bean.getClass(), method, paramTypeArray);
                Object[] deserializedArgs = deserializeArgs(argsObj, targetMethod, appCL);

                // 预检：JDK 8 的 Method.invoke() 走 JNI invoke0() 绕过 ByteBuddy advice，
                // 此处显式调用 decide() 让 provider 侧的 mock/forward 规则也能命中
                MockRuntime rt = JrunmockAgent.runtime();
                Object result;
                if (rt != null) {
                    String beanClassName = bean.getClass().getName();
                    String[] paramTypeNames = new String[paramTypeArray.length];
                    for (int i = 0; i < paramTypeArray.length; i++) {
                        paramTypeNames[i] = paramTypeArray[i].getName();
                    }
                    MockDecision decision = rt.decide(beanClassName, method, paramTypeNames,
                            deserializedArgs, targetMethod.getReturnType(), appCL, bean);
                    if (decision != null) {
                        if (decision.getThrowable() != null) {
                            throw new java.lang.reflect.InvocationTargetException(decision.getThrowable());
                        }
                        result = decision.getReturnValue();
                    } else {
                        result = targetMethod.invoke(bean, deserializedArgs);
                    }
                } else {
                    result = targetMethod.invoke(bean, deserializedArgs);
                }
                return MockHttpServer.ok("result", JsonBridge.toJson(result, appCL),
                        "resultType", targetMethod.getReturnType().getName());
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getTargetException();
                Map<String, Object> errBody = MockHttpServer.errorBody("exception", cause.getMessage());
                errBody.put("exceptionClass", cause.getClass().getName());
                try {
                    errBody.put("result", JsonBridge.toJson(cause, cause.getClass().getClassLoader()));
                } catch (Exception ignored) {
                    // Some exceptions don't serialize cleanly
                }
                return new MockHttpServer.ResponseEnvelope(HttpURLConnection.HTTP_OK, errBody);
            } catch (ClassNotFoundException e) {
                return MockHttpServer.error(HttpURLConnection.HTTP_BAD_REQUEST, "class_not_found", e.getMessage());
            } catch (NoSuchMethodException e) {
                return MockHttpServer.error(HttpURLConnection.HTTP_BAD_REQUEST, "method_not_found", e.getMessage());
            }
        }

        @SuppressWarnings("unchecked")
        private static Class<?>[] resolveParameterTypes(Object paramTypesObj, ClassLoader appCL) throws ClassNotFoundException {
            if (paramTypesObj == null) {
                return new Class<?>[0];
            }
            if (paramTypesObj instanceof List) {
                List<String> names = (List<String>) paramTypesObj;
                Class<?>[] types = new Class<?>[names.size()];
                for (int i = 0; i < names.size(); i++) {
                    types[i] = resolveType(names.get(i), appCL);
                }
                return types;
            }
            return new Class<?>[0];
        }

        private static Class<?> resolveType(String name, ClassLoader appCL) throws ClassNotFoundException {
            if ("boolean".equals(name)) return Boolean.TYPE;
            if ("byte".equals(name)) return Byte.TYPE;
            if ("char".equals(name)) return Character.TYPE;
            if ("short".equals(name)) return Short.TYPE;
            if ("int".equals(name)) return Integer.TYPE;
            if ("long".equals(name)) return Long.TYPE;
            if ("float".equals(name)) return Float.TYPE;
            if ("double".equals(name)) return Double.TYPE;
            if ("void".equals(name)) return Void.TYPE;
            return Class.forName(name, false, appCL);
        }

        private static java.lang.reflect.Method findMethod(Class<?> beanClass, String methodName, Class<?>[] paramTypes) throws NoSuchMethodException {
            try {
                return beanClass.getMethod(methodName, paramTypes);
            } catch (NoSuchMethodException e) {
                for (java.lang.reflect.Method m : beanClass.getMethods()) {
                    if (m.getName().equals(methodName) && m.getParameterCount() == paramTypes.length) {
                        return m;
                    }
                }
                throw e;
            }
        }

        @SuppressWarnings("unchecked")
        private static Object[] deserializeArgs(Object argsObj, java.lang.reflect.Method targetMethod, ClassLoader appCL) throws Exception {
            if (argsObj == null) {
                return new Object[0];
            }
            if (!(argsObj instanceof List)) {
                return new Object[0];
            }
            List<Object> rawArgs = (List<Object>) argsObj;
            java.lang.reflect.Type[] genericParamTypes = targetMethod.getGenericParameterTypes();
            Object[] result = new Object[rawArgs.size()];
            for (int i = 0; i < rawArgs.size(); i++) {
                Object raw = rawArgs.get(i);
                if (raw == null) {
                    result[i] = null;
                } else {
                    java.lang.reflect.Type paramType = i < genericParamTypes.length ? genericParamTypes[i] : Object.class;
                    result[i] = JsonBridge.fromJson(raw, paramType, appCL);
                }
            }
            return result;
        }
    }
