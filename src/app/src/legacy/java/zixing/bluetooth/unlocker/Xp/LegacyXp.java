package zixing.bluetooth.unlocker.Xp;

import java.lang.reflect.Executable;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import zixing.bluetooth.unlocker.BuildConfig;
import zixing.bluetooth.unlocker.utils.ConfigUtil;

public final class LegacyXp implements IXposedHookLoadPackage, HookBackend {
    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        if (!param.isFirstApplication || !UnlockHooks.supports(param.packageName)) return;
        UnlockHooks unlockHooks = new UnlockHooks(this, message -> XposedBridge.log(UnlockHooks.TAG + ": " + message));
        XSharedPreferences prefs = new XSharedPreferences(BuildConfig.APPLICATION_ID, ConfigUtil.REMOTE_GROUP);
        ConfigUtil.remoteReader = (key, def) -> {
            prefs.reload();
            return prefs.getString(key, def);
        };
        UnlockHooks.myLog("onModuleLoaded process=" + param.processName + " version=" + BuildConfig.VERSION_NAME
                + " framework=XposedBridge api=" + XposedBridge.getXposedVersion());
        unlockHooks.install(param.packageName, param.classLoader);
    }

    @Override public void before(Executable executable, BeforeCallback callback) {
        XposedBridge.hookMethod(executable, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                BeforeCall call = new BeforeCall(param.thisObject, param.args.clone());
                callback.onCall(call);
                if (call.skipOriginal) param.setResult(call.result);
                else System.arraycopy(call.args, 0, param.args, 0, param.args.length);
            }
        });
    }

    @Override public void after(Executable executable, AfterCallback callback) {
        XposedBridge.hookMethod(executable, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!param.hasThrowable()) callback.onReturn(param.thisObject, param.args, param.getResult());
            }
        });
    }
}
