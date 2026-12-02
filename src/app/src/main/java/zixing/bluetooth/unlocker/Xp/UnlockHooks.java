package zixing.bluetooth.unlocker.Xp;

import android.app.Application;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothHeadset;
import android.os.Looper;
import androidx.core.content.ContextCompat;
import android.os.Handler;
import android.util.Log;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import zixing.bluetooth.unlocker.utils.BluetoothHelper;
import zixing.bluetooth.unlocker.utils.ConfigUtil;
import zixing.bluetooth.unlocker.utils.ReflectUtil;

public final class UnlockHooks {
    static final String TAG = "hookhelper";
    private static Consumer<String> frameworkLogger;
    private final HookBackend backend;
    private final Set<Class<?>> listenerClasses = new java.util.HashSet<>();
    private final Set<Class<?>> bouncerCallbackClasses = new java.util.HashSet<>();
    private Object bouncerCallback;
    private boolean installed;

    UnlockHooks(HookBackend backend, Consumer<String> logger) {
        this.backend = backend;
        frameworkLogger = logger;
    }

    public static void myLog(String msg) {
        Log.i(TAG, msg);
        if (frameworkLogger != null) frameworkLogger.accept(msg);
    }

    static boolean supports(String packageName) {
        return "com.android.settings".equals(packageName) || "com.android.systemui".equals(packageName);
    }

    void install(String packageName, ClassLoader loader) {
        if (installed || !supports(packageName)) return;
        installed = true;
        if ("com.android.settings".equals(packageName)) hookSettings(loader);
        else hookSystemUi(loader);
    }

    private Context findCurrentApplication() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object application = activityThread.getMethod("currentApplication").invoke(null);
            if (application instanceof Context) {
                return (Context) application;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void applyBluetoothUnlockConfig(Context app) {
        // Remove only the synthetic native registration written by older module versions.
        // Custom devices are checked by this module; native BLE must not connect to them too.
        try {
            Class<?> util = ReflectUtil.findClass("android.security.MiuiLockPatternUtils", app.getClassLoader());
            Object settings = ReflectUtil.newInstance(util, app);
            if ("mibluetoothunlocker".equals(ReflectUtil.callMethod(settings, "getBluetoothNameToUnlock"))) {
                ReflectUtil.callMethod(settings, "setBluetoothUnlockEnabled", false);
                ReflectUtil.callMethod(settings, "setBluetoothAddressToUnlock", "");
                ReflectUtil.callMethod(settings, "setBluetoothNameToUnlock", "");
                ReflectUtil.callMethod(settings, "setBluetoothKeyToUnlock", "");
            }
        } catch (Exception | LinkageError ex) {
            myLog("Native config migration unavailable: " + ex.getClass().getSimpleName());
        }
    }

    private boolean contextReady;
    private void initializeContext(Context app, boolean systemUi) {
        if (app == null || contextReady) return;
        context = app.getApplicationContext() == null ? app : app.getApplicationContext();
        applyBluetoothUnlockConfig(context);
        if (!systemUi) {
            contextReady = true;
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        Handler handler = new Handler(Looper.getMainLooper());
        Runnable check = UnlockHooks::CheckPhoneUnlock;
        ContextCompat.registerReceiver(context, new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                String action = intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                    handler.removeCallbacks(check);
                    BluetoothHelper.releaseGatt();
                    BluetoothHelper.stopPassive();
                    return;
                }
                if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) != BluetoothAdapter.STATE_ON) {
                        handler.removeCallbacks(check);
                        BluetoothHelper.releaseGatt();
                        BluetoothHelper.stopPassive();
                        return;
                    }
                    BluetoothHelper.preparePassive(ctx);
                } else if (!Intent.ACTION_SCREEN_ON.equals(action)) {
                    BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (device == null) return;
                    if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)
                            || BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                        BluetoothHelper.invalidatePassive(device.getAddress());
                    }
                    boolean connectedModeTarget = false;
                    for (zixing.bluetooth.unlocker.utils.TrustedDevice trusted : ConfigUtil.getDevices(2)) {
                        if (zixing.bluetooth.unlocker.utils.TrustedDevice.CONNECTED.equals(trusted.mode)
                                && trusted.address.equals(device.getAddress())) connectedModeTarget = true;
                    }
                    // Our own GATT connection also emits ACL events. Never cancel/restart it here.
                    if (!connectedModeTarget) return;
                }
                if (Intent.ACTION_SCREEN_ON.equals(action)) BluetoothHelper.preparePassive(ctx);
                handler.removeCallbacks(check);
                handler.postDelayed(check, 300);
            }
        }, filter, ContextCompat.RECEIVER_EXPORTED);
        contextReady = true;
        BluetoothHelper.preparePassive(context);
    }

    private void initializeSystemUiContext(Context app) {
        try {
            initializeContext(app, true);
        } catch (Exception | LinkageError ex) {
            myLog("SystemUI context initialization failed: " + ex);
        }
    }

    private void hookAfterMethods(Class<?> clazz, String name, HookBackend.AfterCallback callback) {
        for (Method method : clazz.getDeclaredMethods()) {
            if (name.equals(method.getName())) backend.after(method, callback);
        }
    }

    private void hookAfterConstructors(Class<?> clazz, HookBackend.AfterCallback callback) {
        if (clazz == null) return;
        for (Constructor<?> constructor : clazz.getDeclaredConstructors()) {
            backend.after(constructor, callback);
        }
    }

    private void hookSettings(ClassLoader classLoader) {
        SettingsDevicePreference.install(backend, classLoader);
        try {
        final Class<?> MiuiSecurityBluetoothMatchDeviceFragmentClass = ReflectUtil.findClass(
                "com.android.settings.MiuiSecurityBluetoothMatchDeviceFragment", classLoader);
        final Class<?> MiuiLockPatternUtilClass = ReflectUtil.findClass(
                "android.security.MiuiLockPatternUtils", classLoader);

        backend.after(ReflectUtil.findMethod(Application.class, "attach", Context.class),
                (receiver, args, result) -> initializeContext((Context) args[0], false));
        initializeContext(findCurrentApplication(), false);

        myLog("--------------" + MiuiLockPatternUtilClass + "------------");

        backend.before(ReflectUtil.findMethod(MiuiSecurityBluetoothMatchDeviceFragmentClass, "switchToTapConfirmingLayout"), call -> {
            try {
                myLog("--------------开始hook switchToTapConfirmingLayout MiuiLockPatternUtilClass------------");

                Field mLockPatternUtilsField = MiuiSecurityBluetoothMatchDeviceFragmentClass.getDeclaredField("mLockPatternUtils");
                mLockPatternUtilsField.setAccessible(true);
                mLockPatternUtils = mLockPatternUtilsField.get(call.receiver);

                Field mDeviceField = MiuiSecurityBluetoothMatchDeviceFragmentClass.getDeclaredField("mDevice");
                mDeviceField.setAccessible(true);
                Object mDevice = mDeviceField.get(call.receiver);

                Field mDeviceTypeField = MiuiSecurityBluetoothMatchDeviceFragmentClass.getDeclaredField("mDeviceType");
                mDeviceTypeField.setAccessible(true);
                Object mDeviceType = mDeviceTypeField.get(call.receiver);

                Field mDeviceMajorClassField = MiuiSecurityBluetoothMatchDeviceFragmentClass.getDeclaredField("mDeviceMajorClass");
                mDeviceMajorClassField.setAccessible(true);
                Object mDeviceMajorClass = mDeviceMajorClassField.get(call.receiver);

                Field mDeviceMinorClassField = MiuiSecurityBluetoothMatchDeviceFragmentClass.getDeclaredField("mDeviceMinorClass");
                mDeviceMinorClassField.setAccessible(true);
                Object mDeviceMinorClass = mDeviceMinorClassField.get(call.receiver);

                ReflectUtil.callMethod(mLockPatternUtils, "setBluetoothUnlockEnabled", true);
                ReflectUtil.callMethod(mLockPatternUtils, "setBluetoothAddressToUnlock",
                        ReflectUtil.callMethod(mDevice, "getAddress").toString());
                ReflectUtil.callMethod(mLockPatternUtils, "setBluetoothNameToUnlock",
                        Objects.toString(ReflectUtil.callMethod(mDevice, "getName"), "未命名设备"));
                ReflectUtil.callMethod(call.receiver, "saveDevice",
                        ReflectUtil.callMethod(call.receiver, "getContext"),
                        ReflectUtil.callMethod(mDevice, "getAddress").toString(),
                        mDeviceType, mDeviceMajorClass, mDeviceMinorClass, true);
                ReflectUtil.callMethod(call.receiver, "switchToSucceedLayout");
                myLog("--------------结束hook switchToTapConfirmingLayout------------");
            } catch (Exception | LinkageError ex) {
                myLog("-------------- 发生错误 ： " + ex);
            }
            call.returnEarly(null);
        });

        Class<?> MiuiSecurityBluetoothDeviceInfoFragment = ReflectUtil.findClassIfExists(
                "com.android.settings.MiuiSecurityBluetoothDeviceInfoFragment",
                classLoader
        );
        if (MiuiSecurityBluetoothDeviceInfoFragment == null) {
            return;
        }
        Method onCreate;
        try {
            onCreate = ReflectUtil.findMethod(MiuiSecurityBluetoothDeviceInfoFragment, "onCreate", android.os.Bundle.class);
        } catch (NoSuchMethodError e) {
            onCreate = null;
        }
        HookBackend.AfterCallback onCreateHooker = (receiver, args, result) -> {
            myLog("-------------- after hook MiuiSecurityBluetoothDeviceInfoFragment.onCreate ------------");
            try {
                Field mUnlockListenerField = MiuiSecurityBluetoothDeviceInfoFragment.getDeclaredField("mUnlockListener");
                mUnlockListenerField.setAccessible(true);
                mUnlockListener = mUnlockListenerField.get(receiver);

                Field mLockPatternUtilsField = MiuiSecurityBluetoothDeviceInfoFragment.getDeclaredField("mLockPatternUtils");
                mLockPatternUtilsField.setAccessible(true);
                mLockPatternUtils = mLockPatternUtilsField.get(receiver);

                if (mUnlockListener == null) return;
                Class<?> listenerClass = mUnlockListener.getClass();
                if (!listenerClasses.contains(listenerClass)) {
                    Method callback = ReflectUtil.findMethod(listenerClass, "onUnlocked", byte.class);
                    backend.before(callback, call -> {
                        if (call.receiver == mUnlockListener && Byte.valueOf((byte) 0).equals(call.args[0])) {
                            BluetoothHelper.CanUnlockByBluetoothOldDirect(context,
                                    Objects.toString(ReflectUtil.callMethod(mLockPatternUtils,
                                            "getBluetoothAddressToUnlock"), ""), classLoader, 1);
                            call.args[0] = (byte) 1;
                        }
                    });
                    listenerClasses.add(listenerClass);
                }
            } catch (Exception | LinkageError ex) {
                myLog("-------------- onCreate hook error ： " + ex);
            }
        };
        if (onCreate != null) {
            backend.after(onCreate, onCreateHooker);
        } else {
            hookAfterMethods(MiuiSecurityBluetoothDeviceInfoFragment, "onCreate", onCreateHooker);
        }
        } catch (ReflectUtil.ClassNotFoundError ex) {
            myLog("hookSettings missing class: " + ex);
        } catch (Exception | LinkageError ex) {
            myLog("hookSettings error: " + ex);
        }
    }

    private void hookSystemUi(ClassLoader classLoader) {
        try {
            myLog("com.android.systemui enter");
            UnlockHooks.classLoader = classLoader;
            try {
                backend.after(ReflectUtil.findMethod(Application.class, "attach", Context.class),
                        (receiver, args, result) -> initializeSystemUiContext((Context) args[0]));
            } catch (Exception | LinkageError ex) {
                myLog("SystemUI application attach hook unavailable: " + ex);
            }
            initializeSystemUiContext(findCurrentApplication());

            installUnlockToastPreference(classLoader);

            try {
                Class<?> controller = ReflectUtil.findClassIfExists(
                        "com.android.systemui.statusbar.policy.BluetoothControllerImpl", classLoader);
                hookAfterConstructors(controller, (receiver, args, result) ->
                        BluetoothHelper.BluetoothControllerImplInstance = receiver);
            } catch (Exception | LinkageError ex) {
                myLog("Optional SystemUI Bluetooth controller hook unavailable: " + ex);
            }

            Class<?> MiuiBleUnlockHelper = ReflectUtil.findClassIfExists(
                    "com.android.keyguard.MiuiBleUnlockHelper",
                    classLoader
            );
            if (MiuiBleUnlockHelper == null) {
                myLog("SystemUI BLE helper unavailable");
                return;
            }
            hookAfterConstructors(MiuiBleUnlockHelper, (helper, args, result) -> {
                Object constructorContext = args.length == 0 ? null : args[0];
                initializeSystemUiContext(constructorContext instanceof Context
                        ? (Context) constructorContext : findCurrentApplication());
                try {
                    bindSystemUiBleHelper(MiuiBleUnlockHelper, helper);
                } catch (Exception | LinkageError ex) {
                    myLog("SystemUI BLE helper binding failed: " + ex);
                }
            });
            try {
                backend.after(ReflectUtil.findMethod(MiuiBleUnlockHelper, "tryUnlockByBle"),
                        (receiver, args, result) -> {
                            if (bouncerCallback == null && !deliveringBluetoothResult && isBouncerShowing()) {
                                CheckPhoneUnlock();
                            }
                        });
            } catch (Exception | LinkageError ex) {
                myLog("SystemUI BLE check fallback unavailable: " + ex);
            }
        } catch (ReflectUtil.ClassNotFoundError ex) {
            myLog(ex.toString());
        } catch (Exception | LinkageError ex) {
            myLog(ex.toString());
        }
        myLog("com.android.systemui leave");
    }

    private void bindSystemUiBleHelper(Class<?> helperClass, Object helper) throws IllegalAccessException {
        if (systemBleHelper == helper) return;
        Field visible = ReflectUtil.findFieldWithAliases(helperClass, boolean.class,
                "bouncerVisible", "mBouncerVisible");
        Field listenerField = ReflectUtil.findFieldWithAliases(helperClass, Object.class,
                "bleListener", "mBleListener");
        Object listener = listenerField.get(helper);
        if (listener == null) throw new IllegalStateException(listenerField.getName() + " is null");
        Method onUnlocked = ReflectUtil.findMethod(listener.getClass(), "onUnlocked", byte.class);

        systemBleHelper = helper;
        bouncerVisibleField = visible;
        mBleListener = listener;
        systemBleUnlockCallback = onUnlocked;
        mLockPatternUtils = null;
        try {
            mLockPatternUtils = ReflectUtil.findFieldWithAliases(helperClass, Object.class,
                    "lockPatternUtils", "mLockPatternUtils").get(helper);
        } catch (Exception | LinkageError ex) {
            myLog("SystemUI native device settings unavailable: " + ex);
        }
        bindBouncerCallback(helperClass, helper);
        try {
            if (!listenerClasses.contains(listener.getClass())) {
                backend.before(onUnlocked, call -> {
                    if (call.receiver == mBleListener && Byte.valueOf((byte) 0).equals(call.args[0])) {
                        CheckPhoneUnlock(true);
                    }
                });
                listenerClasses.add(listener.getClass());
            }
        } catch (Exception | LinkageError ex) {
            myLog("SystemUI native BLE event hook unavailable: " + ex);
        }
        myLog("SystemUI BLE helper bound: listener=" + listenerField.getName()
                + " bouncer=" + visible.getName() + " bouncerHook=" + (bouncerCallback != null));
    }

    private void bindBouncerCallback(Class<?> helperClass, Object helper) {
        bouncerCallback = null;
        try {
            Field field = ReflectUtil.findFieldWithAliases(helperClass, Object.class,
                    "updateMonitorCallback", "mUpdateMonitorCallback");
            Object callback = field.get(helper);
            if (callback == null) return;
            if (!bouncerCallbackClasses.contains(callback.getClass())) {
                Method method = ReflectUtil.findMethod(callback.getClass(),
                        "onKeyguardBouncerStateChanged", boolean.class);
                backend.after(method, (receiver, args, result) -> {
                    if (receiver == bouncerCallback) {
                        if (Boolean.FALSE.equals(args[0])) BluetoothHelper.releaseGatt();
                        else if (!deliveringBluetoothResult) CheckPhoneUnlock();
                    }
                });
                bouncerCallbackClasses.add(callback.getClass());
            }
            bouncerCallback = callback;
        } catch (Exception | LinkageError ex) {
            myLog("SystemUI bouncer callback unavailable: " + ex);
        }
    }

    private void installUnlockToastPreference(ClassLoader loader) {
        try {
            Class<?> utilities = ReflectUtil.findClassIfExists("com.android.keyguard.utils.MiuiKeyguardUtils", loader);
            if (utilities != null) {
                try {
                    Method show = ReflectUtil.findMethod(utilities, "handleBleUnlockSucceed", Context.class);
                    backend.before(show, call -> {
                        if (!showUnlockTip()) call.returnEarly(null);
                    });
                    return;
                } catch (NoSuchMethodError ignored) {
                    // Some ROMs show the toast directly.
                }
            }

            Set<Object> unlockToasts = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
            backend.after(ReflectUtil.findMethod(Toast.class, "makeText", Context.class, int.class, int.class),
                    (receiver, args, result) -> {
                        if (!(result instanceof Toast) || !(args[0] instanceof Context)) return;
                        Context toastContext = (Context) args[0];
                        try {
                            String name = toastContext.getResources().getResourceName((Integer) args[1]);
                            if ("com.android.systemui:string/miui_keyguard_ble_unlock_succeed_msg".equals(name)) {
                                unlockToasts.add(result);
                            }
                        } catch (android.content.res.Resources.NotFoundException ignored) {
                        }
                    });
            backend.before(ReflectUtil.findMethod(Toast.class, "show"), call -> {
                if (unlockToasts.contains(call.receiver) && !showUnlockTip()) call.returnEarly(null);
            });
        } catch (Exception | LinkageError ex) {
            myLog("Optional unlock toast hook unavailable: " + ex.getClass().getSimpleName());
        }
    }

    private static boolean showUnlockTip() {
        return "1".equals(ConfigUtil.getString("showtips", "1", 2));
    }

    public static void CheckPhoneUnlock() { CheckPhoneUnlock(false); }

    private static void CheckPhoneUnlock(boolean nativeEvent) {
        // Basic mode follows the native feature's own enabled state/callbacks.
        if (context == null || systemBleUnlockCallback == null || !isBouncerShowing()) return;
        boolean hasCustomDevices = !ConfigUtil.getDevices(2).isEmpty();
        if (!nativeEvent && !hasCustomDevices) return;
        try {
            String legacy = hasCustomDevices || mLockPatternUtils == null ? "" : Objects.toString(
                    ReflectUtil.callMethod(mLockPatternUtils, "getBluetoothAddressToUnlock"), "");
            BluetoothHelper.CanUnlockByBluetoothOldDirect(context, legacy, classLoader, 2);
        } catch (Exception | LinkageError ex) {
            myLog("Unlock check unavailable: " + ex.getClass().getSimpleName());
        }
    }

    static ClassLoader classLoader = null;
    static Object mLockPatternUtils = null;
    static Context context = null;
    static Object mUnlockListener = null;
    private static Object mBleListener;
    private static Method systemBleUnlockCallback;
    private static Object systemBleHelper;
    private static Field bouncerVisibleField;
    private static boolean deliveringBluetoothResult;

    private static boolean isBouncerShowing() {
        try {
            return systemBleHelper != null && bouncerVisibleField != null
                    && bouncerVisibleField.getBoolean(systemBleHelper);
        } catch (IllegalAccessException | IllegalArgumentException ex) { return false; }
    }

    public static void UnlockPhone() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(UnlockHooks::UnlockPhone);
            return;
        }
        try {
            if (systemBleUnlockCallback != null && context != null && isBouncerShowing()
                    && BluetoothHelper.canCheckLockscreen(context)) {
                deliveringBluetoothResult = true;
                try { systemBleUnlockCallback.invoke(mBleListener, (byte) 2); }
                finally { deliveringBluetoothResult = false; }
            }
        } catch (Exception | LinkageError ex) { myLog("Unlock callback unavailable: " + ex); }
    }

    public static void SetBluetoothStatus(byte b) {
        try {
            if (mUnlockListener != null && context != null) {
                new Handler(context.getMainLooper()).post(() -> {
                    try { ReflectUtil.callMethod(mUnlockListener, "onUnlocked", b); }
                    catch (Exception | LinkageError ex) { myLog("Settings callback unavailable: " + ex); }
                });
            } else {
                myLog("---------------NULL unlockMethod--------------");
            }
        } catch (Exception e) {
            myLog(e.toString());
        }
    }
}
