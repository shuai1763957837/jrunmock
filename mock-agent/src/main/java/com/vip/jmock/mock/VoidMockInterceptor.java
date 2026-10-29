package com.vip.jmock.mock;

import net.bytebuddy.asm.Advice;

/**
 * void 方法专用织入：决策复用 MockRuntime.decide，但 exit 不写
 * {@code @Advice.Return}（void 方法无返回值槽，写回会在织入期报错）。
 * throws 规则抛出指定异常；returns 规则跳过原方法体后空返回（屏蔽该 void 方法执行）。
 */
public final class VoidMockInterceptor {
    private VoidMockInterceptor() {
    }

    @Advice.OnMethodEnter(skipOn = Advice.OnNonDefaultValue.class)
    public static Object enter(
            @Advice.Origin("#t") String className,
            @Advice.Origin("#m") String methodName,
            @Advice.Origin("#d") String descriptor,
            @Advice.AllArguments Object[] args,
            @Advice.Origin Class<?> type,
            @Advice.This Object instance) {
        return JmMockAgent.runtime().decide(
                className,
                methodName,
                MockInterceptor.parameterTypes(descriptor),
                args,
                MockInterceptor.returnType(descriptor, type.getClassLoader()),
                type.getClassLoader(),
                instance);
    }

    @Advice.OnMethodExit
    public static void exit(@Advice.Enter Object enter) throws Throwable {
        if (enter == null) {
            return;
        }
        MockDecision decision = (MockDecision) enter;
        if (decision.getThrowable() != null) {
            throw decision.getThrowable();
        }
    }
}
