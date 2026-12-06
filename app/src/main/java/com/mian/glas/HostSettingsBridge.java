package com.mian.glas;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Base64;

/**
 * 宿主侧的设置桥。
 *
 * LSPosed 的 Remote Preferences 依赖框架能力，某些框架不提供；ContentProvider 又会因为包可见性
 * 被系统拒绝（日志里表现为 Unknown authority）。这里改用显式广播：
 *  - 模块保存设置后，把整包设置 push 给每个宿主；
 *  - 宿主启动时如果还没有收到过设置，主动向模块请求一次；
 *  - 宿主把收到的值存在自己的 SharedPreferences 里，下次启动直接可用。
 * 全部是显式广播 + 包名白名单，不需要框架存储。
 */
final class HostSettingsBridge {
    static final String ACTION_REQUEST = "com.mian.glas.REQUEST_SETTINGS";
    static final String ACTION_PUSH = "com.mian.glas.SETTINGS_PUSH";
    static final String ACTION_RESULT = "com.mian.glas.SETTINGS_RESULT";
    static final String EXTRA_REPLY_TO = "replyTo";
    static final String EXTRA_PAYLOAD = "payload";
    static final String MODULE_PACKAGE = "com.mian.glas";
    private static final String PREFS = "vlass_delivered";
    private static final long REQUEST_INTERVAL_MS = 2500L;

    private static boolean registered;
    private static long lastRequestAt;

    private HostSettingsBridge() {}

    static synchronized void register(Context host) {
        if (registered || host == null) return;
        try {
            Context app = host.getApplicationContext();
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (!ACTION_RESULT.equals(action) && !ACTION_PUSH.equals(action)) return;
                    Bundle payload = intent.getBundleExtra(EXTRA_PAYLOAD);
                    if (payload == null) return;
                    store(context, payload);
                    UniversalGlassInstaller.applyDeliveredSettings();
                    ModuleLog.i("vlass", "settings delivered via broadcast");
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_RESULT);
            filter.addAction(ACTION_PUSH);
            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            registered = true;
        } catch (Throwable error) {
            ModuleLog.w("vlass", "settings bridge register failed", error);
        }
    }

    /** 宿主还没有拿到设置时，向模块主动要一次。 */
    static synchronized void request(Context host) {
        if (host == null) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastRequestAt < REQUEST_INTERVAL_MS) return;
        lastRequestAt = now;
        try {
            Intent intent = new Intent(ACTION_REQUEST);
            intent.setPackage(MODULE_PACKAGE);
            intent.putExtra(EXTRA_REPLY_TO, host.getPackageName());
            host.getApplicationContext().sendBroadcast(intent);
        } catch (Throwable error) {
            ModuleLog.w("vlass", "settings request failed", error);
        }
    }

    static TargetAppSettings load(Context host, TargetApp app) {
        if (host == null || app == null) return null;
        try {
            SharedPreferences prefs = host.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String encoded = prefs.getString(app.key, null);
            if (encoded == null) return null;
            byte[] data = Base64.decode(encoded, Base64.NO_WRAP);
            Parcel parcel = Parcel.obtain();
            try {
                parcel.unmarshall(data, 0, data.length);
                parcel.setDataPosition(0);
                Bundle bundle = parcel.readBundle(TargetAppSettings.class.getClassLoader());
                if (bundle == null) return null;
                bundle.setClassLoader(TargetAppSettings.class.getClassLoader());
                return TargetAppSettings.fromBundle(bundle, app);
            } finally {
                parcel.recycle();
            }
        } catch (Throwable error) {
            return null;
        }
    }

    private static void store(Context host, Bundle payload) {
        try {
            SharedPreferences.Editor editor =
                    host.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            for (TargetApp app : TargetApp.all()) {
                Bundle bundle = payload.getBundle(app.key);
                if (bundle == null) continue;
                bundle.setClassLoader(TargetAppSettings.class.getClassLoader());
                editor.putString(app.key, encode(bundle));
            }
            editor.commit();
        } catch (Throwable error) {
            ModuleLog.w("vlass", "settings store failed", error);
        }
    }

    private static String encode(Bundle bundle) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(bundle);
            return Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP);
        } finally {
            parcel.recycle();
        }
    }
}