package com.example.privatelock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;

public class ShakeService extends Service
        implements SensorEventListener, SharedPreferences.OnSharedPreferenceChangeListener {

    private static final String CHANNEL_ID = "pl_shake";
    private static final int NOTIF_ID = 1001;

    private static volatile boolean running = false;

    public static boolean isRunning() { return running; }

    private SensorManager sm;
    private Sensor accel;
    private SharedPreferences prefs;

    private DevicePolicyManager dpm;
    private ComponentName admin;

    private volatile boolean screenOn = true;
    private volatile float threshold = 1.20f;
    private boolean sensorRegistered = false;
    private boolean firstSample = true;
    private long lastTriggerMs = 0;

    // фильтр гравитации
    private final float[] gravity = new float[]{0f, 0f, 0f};
    private static final float ALPHA = 0.85f;
    private static final float DEADZONE_G = 0.03f;

    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String a = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                screenOn = false;
                // экран погашен — датчик не нужен, экономим батарею
                stopSensor();
            } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                screenOn = true;
                startSensor();
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        running = true;

        prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        threshold = prefs.getFloat(MainActivity.KEY_THRESHOLD, 1.20f);
        prefs.registerOnSharedPreferenceChangeListener(this);
        prefs.edit().putBoolean(MainActivity.KEY_RUNNING, true).apply();

        if (Build.VERSION.SDK_INT >= 26) {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTIF_ID, n);
        }

        dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        admin = new ComponentName(this, MyDeviceAdminReceiver.class);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenRx, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenRx, f);

        sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm != null) {
            accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (screenOn) startSensor();
        }
    }

    private void startSensor() {
        if (sensorRegistered || sm == null || accel == null) return;
        gravity[0] = 0f;
        gravity[1] = 0f;
        gravity[2] = 0f;
        firstSample = true;
        sensorRegistered = sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME);
    }

    private void stopSensor() {
        if (!sensorRegistered || sm == null) return;
        sm.unregisterListener(this);
        sensorRegistered = false;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override public void onDestroy() {
        super.onDestroy();
        running = false;
        stopSensor();
        try { unregisterReceiver(screenRx); } catch (Exception ignored) {}
        if (prefs != null) {
            prefs.unregisterOnSharedPreferenceChangeListener(this);
            prefs.edit().putBoolean(MainActivity.KEY_RUNNING, false).apply();
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (MainActivity.KEY_THRESHOLD.equals(key)) {
            threshold = sharedPreferences.getFloat(MainActivity.KEY_THRESHOLD, 1.20f);
        }
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (e == null || e.values == null || e.values.length < 3) return;

        float ax = e.values[0], ay = e.values[1], az = e.values[2];

        // первый отсчёт после (пере)запуска датчика — инициализируем гравитацию
        if (firstSample) {
            firstSample = false;
            gravity[0] = ax;
            gravity[1] = ay;
            gravity[2] = az;
            return;
        }

        gravity[0] = ALPHA * gravity[0] + (1f - ALPHA) * ax;
        gravity[1] = ALPHA * gravity[1] + (1f - ALPHA) * ay;
        gravity[2] = ALPHA * gravity[2] + (1f - ALPHA) * az;

        float lx = ax - gravity[0];
        float ly = ay - gravity[1];
        float lz = az - gravity[2];

        float lin = (float) Math.sqrt(lx*lx + ly*ly + lz*lz);
        float shakeG = lin / SensorManager.GRAVITY_EARTH;
        if (shakeG < DEADZONE_G) return;
        if (shakeG < threshold) return;

        // экран погашен — НЕ блокируем
        if (!screenOn) return;

        long now = System.currentTimeMillis();
        if ((now - lastTriggerMs) <= 1200) return;
        lastTriggerMs = now;

        if (dpm != null && dpm.isAdminActive(admin)) {
            dpm.lockNow();
            return;
        }

        Intent i = new Intent(this, LockActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);

        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "Shake detector",
                    NotificationManager.IMPORTANCE_LOW
            );
            nm.createNotificationChannel(ch);
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("ShakeLock running")
                .setContentText("Shake to lock (open app to change threshold)")
                .setOngoing(true)
                .build();
    }
}
