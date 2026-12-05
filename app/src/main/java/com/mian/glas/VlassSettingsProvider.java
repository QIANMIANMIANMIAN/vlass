package com.mian.glas;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 兜底设置通道。
 *
 * LSPosed 的 Remote Preferences 依赖框架声明的 PROP_CAP_REMOTE 能力；部分框架版本虽然
 * 接受 API 102 的模块，但并不提供远程偏好服务，结果就是"模块能挂上、设置改了却永远读到默认值"。
 * 这里用模块自带的一个只读 ContentProvider 把同一份设置直接交给宿主进程，读取时取
 * Remote Preferences 与 Provider 两者中 revision 更新的那一份。
 */
public final class VlassSettingsProvider extends ContentProvider {
    public static final String AUTHORITY = "com.mian.glas.prefs";
    public static final String METHOD_APP = "app";

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!METHOD_APP.equals(method) || arg == null) return null;
        if (!isKnownCaller()) return null;
        TargetApp app = TargetApp.fromKey(arg);
        if (app == null) return null;
        TargetAppSettings settings = TargetAppSettings.loadLocal(getContext(), app);
        Bundle bundle = settings.toBundle();
        bundle.putLong("revision", settings.revision);
        return bundle;
    }

    /** getCallingPackage() 在少数系统上为 null，用调用方 uid 反查包名再判断一次。 */
    private boolean isKnownCaller() {
        String pkg = getCallingPackage();
        if (isKnownHost(pkg)) return true;
        try {
            int uid = android.os.Binder.getCallingUid();
            if (uid == android.os.Process.myUid()) return true;
            String[] packages = getContext().getPackageManager().getPackagesForUid(uid);
            if (packages != null) {
                for (String candidate : packages) {
                    if (isKnownHost(candidate)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isKnownHost(String pkg) {
        if (pkg == null) return false;
        TargetApp app = TargetApp.fromPackage(pkg);
        return app != null;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) { return 0; }
}
