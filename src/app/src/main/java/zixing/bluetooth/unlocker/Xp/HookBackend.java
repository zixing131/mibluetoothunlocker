package zixing.bluetooth.unlocker.Xp;

import java.lang.reflect.Executable;

interface HookBackend {
    void before(Executable executable, BeforeCallback callback);
    void after(Executable executable, AfterCallback callback);

    @FunctionalInterface
    interface BeforeCallback {
        void onCall(BeforeCall call);
    }

    @FunctionalInterface
    interface AfterCallback {
        void onReturn(Object receiver, Object[] args, Object result);
    }

    final class BeforeCall {
        final Object receiver;
        final Object[] args;
        boolean skipOriginal;
        Object result;

        BeforeCall(Object receiver, Object[] args) {
            this.receiver = receiver;
            this.args = args;
        }

        void returnEarly(Object value) {
            result = value;
            skipOriginal = true;
        }
    }
}
