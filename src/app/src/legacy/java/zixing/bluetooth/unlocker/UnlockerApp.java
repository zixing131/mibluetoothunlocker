package zixing.bluetooth.unlocker;

import android.app.Application;
import android.content.SharedPreferences;

import zixing.bluetooth.unlocker.utils.ConfigUtil;
import zixing.bluetooth.unlocker.utils.SPUtils;

public class UnlockerApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        SPUtils.getInstance().init(this);
        ConfigUtil.initXSP(this);
    }

    public static boolean isModuleEnabled() {
        return SPUtils.getInstance().hasLegacyPreferences();
    }

    public static SharedPreferences getRemotePreferences() {
        // XSharedPreferences reads the same local file that SPUtils writes.
        return null;
    }
}
