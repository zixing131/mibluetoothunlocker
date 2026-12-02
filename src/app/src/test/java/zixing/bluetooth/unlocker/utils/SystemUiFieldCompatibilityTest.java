package zixing.bluetooth.unlocker.utils;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SystemUiFieldCompatibilityTest {
    private static class LegacyHelper {
        private Object mBleListener;
        private boolean mBouncerVisible;
        private Object mUpdateMonitorCallback;
    }

    private static class Os4Helper {
        private Object bleListener;
        private boolean bouncerVisible;
        private Object updateMonitorCallback;
    }

    private static class UnknownHelper {
        private Object miuiUpdateMonitorCallback;
    }

    @Test public void acceptsKnownLegacyNames() {
        assertFields(LegacyHelper.class, "mBleListener", "mBouncerVisible", "mUpdateMonitorCallback");
    }

    @Test public void acceptsNamesFromIssue9SystemUi() {
        assertFields(Os4Helper.class, "bleListener", "bouncerVisible", "updateMonitorCallback");
    }

    @Test(expected = NoSuchFieldError.class)
    public void doesNotBindTheDifferentMiuiMonitorCallback() {
        ReflectUtil.findFieldWithAliases(UnknownHelper.class, Object.class,
                "updateMonitorCallback", "mUpdateMonitorCallback");
    }

    private void assertFields(Class<?> helper, String listener, String visible, String callback) {
        assertEquals(listener, ReflectUtil.findFieldWithAliases(helper, Object.class,
                "bleListener", "mBleListener").getName());
        assertEquals(visible, ReflectUtil.findFieldWithAliases(helper, boolean.class,
                "bouncerVisible", "mBouncerVisible").getName());
        assertEquals(callback, ReflectUtil.findFieldWithAliases(helper, Object.class,
                "updateMonitorCallback", "mUpdateMonitorCallback").getName());
    }
}
