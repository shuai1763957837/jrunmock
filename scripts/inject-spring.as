vmtool --action getInstances --className org.springframework.context.support.AbstractApplicationContext --limit 5 --express @io.jrunmock.SpringContextBridge@set(instances[0])
vmtool --action getInstances --className org.springframework.context.ApplicationContext --limit 5 --express @io.jrunmock.SpringContextBridge@set(instances[0])
stop
