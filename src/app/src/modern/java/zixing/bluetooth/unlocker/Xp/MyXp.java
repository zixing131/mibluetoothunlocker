package zixing.bluetooth.unlocker.Xp;

import android.util.Log;

import androidx.annotation.NonNull;

import java.lang.reflect.Executable;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;
import zixing.bluetooth.unlocker.BuildConfig;
import zixing.bluetooth.unlocker.utils.ConfigUtil;

public final class MyXp extends XposedModule implements HookBackend {
    private UnlockHooks unlockHooks;

    @Override public void onModuleLoaded(@NonNull XposedModuleInterface.ModuleLoadedParam param) {
        unlockHooks = new UnlockHooks(this, message -> log(Log.INFO, UnlockHooks.TAG, message));
        ConfigUtil.remoteReader = (key, def) -> getRemotePreferences(ConfigUtil.REMOTE_GROUP).getString(key, def);
        UnlockHooks.myLog("onModuleLoaded process=" + param.getProcessName()
                + " version=" + BuildConfig.VERSION_NAME + " framework=" + getFrameworkName()
                + " api=" + getApiVersion());
    }

    @Override public void onPackageReady(@NonNull XposedModuleInterface.PackageReadyParam param) {
        unlockHooks.install(param.getPackageName(), param.getClassLoader());
    }

    @Override public void before(Executable executable, BeforeCallback callback) {
        hook(executable).intercept(chain -> {
            BeforeCall call = new BeforeCall(chain.getThisObject(), chain.getArgs().toArray());
            callback.onCall(call);
            return call.skipOriginal ? call.result : chain.proceed(call.args);
        });
    }

    @Override public void after(Executable executable, AfterCallback callback) {
        hook(executable).intercept(chain -> {
            Object result = chain.proceed();
            callback.onReturn(chain.getThisObject(), chain.getArgs().toArray(), result);
            return result;
        });
    }
}
