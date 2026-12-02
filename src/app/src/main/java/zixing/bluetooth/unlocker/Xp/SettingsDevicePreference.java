package zixing.bluetooth.unlocker.Xp;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.Toast;

import java.lang.reflect.Proxy;
import java.util.List;

import zixing.bluetooth.unlocker.BuildConfig;
import zixing.bluetooth.unlocker.utils.ConfigUtil;
import zixing.bluetooth.unlocker.utils.DeviceListPolicy;
import zixing.bluetooth.unlocker.utils.ReflectUtil;
import zixing.bluetooth.unlocker.utils.TrustedDevice;

/** Displays module configuration on the system Bluetooth unlock page. */
final class SettingsDevicePreference {
    private static final String KEY = "zixing_bluetooth_unlocker_devices";

    private SettingsDevicePreference() { }

    static void install(HookBackend backend, ClassLoader loader) {
        try {
            Class<?> page = ReflectUtil.findClassIfExists(
                    "com.android.settings.MiuiSecurityBluetoothSettingsFragment", loader);
            if (page == null) return;
            Class<?> preference = ReflectUtil.findClass("androidx.preference.Preference", loader);
            Class<?> category = ReflectUtil.findClass("androidx.preference.PreferenceCategory", loader);
            Class<?> clickListener = ReflectUtil.findClass(
                    "androidx.preference.Preference$OnPreferenceClickListener", loader);
            backend.after(page.getDeclaredMethod("onResume"),
                    (fragment, args, result) -> refresh(fragment, preference, category, clickListener));
        } catch (Exception | LinkageError ex) {
            UnlockHooks.myLog("Settings module device entry unavailable: " + ex);
        }
    }

    private static void refresh(Object fragment, Class<?> preferenceClass,
                                Class<?> categoryClass, Class<?> clickListenerClass) {
        try {
            Object screen = ReflectUtil.callMethod(fragment, "getPreferenceScreen");
            if (screen == null) return;
            Context context = (Context) ReflectUtil.callMethod(screen, "getContext");
            if (context == null) return;
            Object category = ReflectUtil.callMethod(fragment, "findPreference", KEY);
            if (category == null) {
                category = createPreference(categoryClass, context, "模块解锁设备");
                ReflectUtil.callMethod(category, "setKey", KEY);
                if (!Boolean.TRUE.equals(ReflectUtil.callMethod(screen, "addPreference", category))) return;
            }

            List<TrustedDevice> devices = ConfigUtil.getDevices(1);
            ReflectUtil.callMethod(category, "removeAll");
            BluetoothAdapter adapter = devices.isEmpty() ? null : getAdapter(context);
            for (TrustedDevice device : devices) {
                String suffix = device.address.substring(device.address.length() - 5);
                String name = systemDeviceName(adapter, device.address);
                String title = name.isEmpty() ? "蓝牙设备（" + suffix + "）" : name;
                String mode = TrustedDevice.CONNECTED.equals(device.mode) ? "连接模式" : "距离模式";
                Object row = createPreference(preferenceClass, context, title);
                ReflectUtil.callMethod(row, "setSummary", name.isEmpty() ? mode : mode + " · 尾号 " + suffix);
                ReflectUtil.callMethod(row, "setSelectable", false);
                ReflectUtil.callMethod(category, "addPreference", row);
            }

            Object manage = createPreference(preferenceClass, context, "管理模块设备");
            String summary = devices.isEmpty() ? "打开模块查看或添加设备" : "已配置 " + devices.size() + " 台";
            ReflectUtil.callMethod(manage, "setSummary", summary);
            setManageClickListener(manage, context, clickListenerClass);
            ReflectUtil.callMethod(category, "addPreference", manage);

            Object nativeCategory = ReflectUtil.callMethod(fragment, "findPreference", "bluetooth_devices");
            if (nativeCategory != null) ReflectUtil.callMethod(nativeCategory, "setTitle", "系统原生设备");
            Object nativeEmpty = ReflectUtil.callMethod(fragment, "findPreference", "no_matched_device");
            if (nativeEmpty != null) {
                ReflectUtil.callMethod(nativeEmpty, "setTitle", "系统尚未绑定原生解锁设备");
            }
        } catch (Exception | LinkageError ex) {
            UnlockHooks.myLog("Settings module device entry refresh failed: " + ex);
        }
    }

    private static void setManageClickListener(Object preference, Context context, Class<?> listenerClass) {
        Object listener = Proxy.newProxyInstance(listenerClass.getClassLoader(), new Class<?>[]{listenerClass},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "onPreferenceClick":
                            openModule(context);
                            return true;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "Bluetooth unlock module settings link";
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        ReflectUtil.callMethod(preference, "setOnPreferenceClickListener", listener);
    }

    private static void openModule(Context context) {
        Intent launch = new Intent(Intent.ACTION_MAIN)
                .setClassName(BuildConfig.APPLICATION_ID, BuildConfig.APPLICATION_ID + ".activity.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(launch);
        } catch (ActivityNotFoundException | SecurityException ex) {
            Toast.makeText(context, "无法打开蓝牙解锁模块，请检查应用是否已安装并启用", Toast.LENGTH_SHORT).show();
        }
    }

    private static BluetoothAdapter getAdapter(Context context) {
        try {
            BluetoothManager bluetooth = context.getSystemService(BluetoothManager.class);
            return bluetooth == null ? null : bluetooth.getAdapter();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Object createPreference(Class<?> type, Context context, String title) {
        Object preference = ReflectUtil.newInstance(type, context);
        ReflectUtil.callMethod(preference, "setPersistent", false);
        ReflectUtil.callMethod(preference, "setTitle", title);
        return preference;
    }

    @SuppressLint("MissingPermission")
    private static String systemDeviceName(BluetoothAdapter adapter, String address) {
        if (adapter == null) return "";
        try {
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                String alias = DeviceListPolicy.usableName(device.getAlias());
                if (!alias.isEmpty()) return alias;
            }
            return DeviceListPolicy.usableName(device.getName());
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}
