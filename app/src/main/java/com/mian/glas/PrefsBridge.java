package com.mian.glas;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * 模块侧的设置广播桥：宿主主动来要，或者模块保存后主动推。
 * 与 {@link HostSettingsBridge} 成对使用，不依赖 LSPosed 的远端存储。
 */
public final class PrefsBridge extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!HostSettingsBridge.ACTION_REQUEST.equals(intent.getAction())) return;
        String replyTo = intent.getStringExtra(HostSettingsBridge.EXTRA_REPLY_TO);
        if (replyTo == null || TargetApp.fromPackage(replyTo) == null) return;
        sendSettings(context, replyTo);
    }

    /** 设置保存后调用：把整包设置推给每个宿主。 */
    public static void push(Context context) {
        if (context == null) return;
        try {
            if (!GlassSettings.MODULE_PACKAGE.equals(context.getPackageName())) return;
        } catch (Throwable ignored) {
            return;
        }
        for (TargetApp app : TargetApp.all()) {
            sendSettings(context, app.packageName);
        }
    }

    private static void sendSettings(Context context, String targetPackage) {
        try {
            Bundle payload = new Bundle();
            for (TargetApp app : TargetApp.all()) {
                payload.putBundle(app.key, TargetAppSettings.loadLocal(context, app).toBundle());
            }
            Intent result = new Intent(HostSettingsBridge.ACTION_PUSH);
            result.setPackage(targetPackage);
            result.putExtra(HostSettingsBridge.EXTRA_PAYLOAD, payload);
            context.sendBroadcast(result);
        } catch (Throwable ignored) {
        }
    }
}