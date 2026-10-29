import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Simulates Spring AOP JDK dynamic proxy:
 * - Proxy calls InvocationHandler.invoke()
 * - InvocationHandler delegates to the real method via method.invoke()
 *
 * Also tests: direct call on the real object (bypasses proxy).
 */
public class Main {
    public static void main(String[] args) throws Exception {
        final HelloServiceImpl real = new HelloServiceImpl();
        HelloService proxy = (HelloService) Proxy.newProxyInstance(
                Main.class.getClassLoader(),
                new Class<?>[]{ HelloService.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object o, Method method, Object[] a) throws Throwable {
                        return method.invoke(real, a);
                    }
                });

        System.out.println("[demo] JDK proxy class: " + proxy.getClass().getName());
        System.out.println("[demo] Real impl class:  " + real.getClass().getName());

        while (true) {
            // Via proxy (JDK dynamic proxy path)
            System.out.println("[demo-via-proxy] sayHello  = " + proxy.sayHello("world"));
            System.out.println("[demo-via-proxy] isEnabled = " + proxy.isEnabled());
            // Direct call (no proxy)
            System.out.println("[demo-direct]    sayHello  = " + real.sayHello("world"));
            System.out.println("[demo-direct]    isEnabled = " + real.isEnabled());
            Thread.sleep(3000);
        }
    }
}
