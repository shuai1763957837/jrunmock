package fixtures.springctx;

public class FakeAdmin implements FakeAdminMBean {
    private final Object applicationContext;

    public FakeAdmin(Object applicationContext) {
        this.applicationContext = applicationContext;
    }

    @Override
    public Object getApplicationContext() {
        return applicationContext;
    }
}
