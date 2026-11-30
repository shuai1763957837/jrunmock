package com.vip.jmock.mock;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/**
 * mockReply 期间专用织入：mock 线程及其子线程由 {@link MockReplyRuleRegistry} 作答，
 * 没覆盖到的方法放行原逻辑。返回类型从方法描述符解析，与 {@link MockInterceptor} 相同。
 * <ul>
 *   <li>有返回值的方法：enter 返回的 MockDecision 由 exit 写回，且 skipOn 跳过原方法体；</li>
 *   <li>void 方法：同样 skipOn，throws 决策抛出指定异常。</li>
 * </ul>
 * Advice 方法体只碰 mock 包内类型和 JDK 类型，原类的类转义不受影响。
 */
public final class ScopedMockInterceptor {
    private ScopedMockInterceptor() {
    }

    @Advice.OnMethodEnter(skipOn = Advice.OnNonDefaultValue.class)
    public static Object enter(
            @Advice.Origin("#t") String className,
            @Advice.Origin("#m") String methodName,
            @Advice.Origin("#d") String descriptor,
            @Advice.AllArguments Object[] args,
            @Advice.Origin Class<?> type) {
        if (JmMockAgent.runtime() == null) {
            return null;
        }
        ClassLoader classLoader = type.getClassLoader();
        Class<?> returnType = MockInterceptor.returnType(descriptor, classLoader);
        if (MockReplyRuleRegistry.shouldDecideAny()) {
            return MockReplyRuleRegistry.decideAny(className, methodName, returnType, classLoader);
        }
        return MockReplyRuleRegistry.decide(className, methodName, args, returnType);
    }

    @Advice.OnMethodExit
    public static void exit(@Advice.Enter Object enter,
                            @Advice.Return(readOnly = false, typing = Assigner.Typing.DYNAMIC) Object returned) throws Throwable {
        if (enter == null) {
            return;
        }
        MockDecision decision = (MockDecision) enter;
        if (decision.getThrowable() != null) {
            throw decision.getThrowable();
        }
        returned = decision.getReturnValue();
    }
}
