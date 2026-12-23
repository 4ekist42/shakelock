package com.example.privatelock;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.content.ContextCompat;

public class BootReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;

        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }

        SharedPreferences prefs = context.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_RUNNING, false)) return;

        try {
            Intent svc = new Intent(context, ShakeService.class);
            if (Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(context, svc);
            else context.startService(svc);
        } catch (RuntimeException e) {
            // запуск из фона запрещён (например, OEM-ограничение) — сбросим состояние
            prefs.edit().putBoolean(MainActivity.KEY_RUNNING, false).apply();
        }
    }
}
