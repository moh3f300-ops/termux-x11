package com.termux.x11;

import android.app.AlertDialog;
import android.app.Presentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.input.InputStub;

import java.nio.charset.StandardCharsets;

/**
 * Exact 1:1 NovaTV 16:9 Phone Controller & External Display Presentation,
 * powered directly by Termux:X11 native OpenGL 60fps LorieView.
 */
public class TvPresentationController implements DisplayManager.DisplayListener, SensorEventListener {
    private static final String TAG = "NovaTV-X11";
    private static final String PREFS_NAME = "novatv_x11_prefs";
    private static final String TERMUX_PKG = "com.termux";
    private static final String RUN_CMD_SERVICE = "com.termux.app.RunCommandService";
    private static final String RUN_CMD_ACTION = "com.termux.RUN_COMMAND";
    private static final String RUN_CMD_PERM = "com.termux.permission.RUN_COMMAND";
    private static final String PREFIX_BIN = "/data/data/com.termux/files/usr/bin/";
    private static final String TERMUX_HOME = "/data/data/com.termux/files/home";

    public static final int KEY_LEFTALT = 56;
    public static final int KEY_F11 = 87;

    private static final String[] RES_LIST = new String[]{"1920x1080", "1600x900", "1280x720"};

    private static final int[] TERMUX_UI_IDS = new int[] {
        R.id.mouse_helper_visibility,
        R.id.mouse_buttons,
        R.id.terminal_toolbar_view_pager,
        R.id.stub,
        R.id.no_server_signal,
        R.id.activity_termux_bottom_space_view
    };

    private final MainActivity activity;
    private final DisplayManager displayManager;
    private final LorieView lorieView;
    private final ViewGroup lorieParent;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final AudioManager audioManager;
    private final SensorManager sensorManager;
    private final NovaTurboOverlay turboOverlay;
    private Sensor activeMotionSensor;

    private int resIdx = 0;
    private float mouseSpeed = 1.9f;
    private boolean airMouseEnabled = false;
    private boolean arrowsScrollMode = true;
    private boolean dimMode = false;
    private boolean useGyro = false;
    private boolean tiltCalibrated = false;
    private float baseAx = 0f, baseAy = 0f;
    private float smoothAx = 0f, smoothAy = 0f;

    private boolean started = false;
    private TvPresentation activePresentation;
    private FrameLayout phoneRootOverlay;
    private View statusDot;
    private TextView compactStatusText;
    private TextView tempText;
    private TextView airBadge;
    private View dimOverlay;
    private LinearLayout permBanner;
    private Button permBtn;
    private Button overlayBtn;
    private NovaKeyboardBar keyboardBar;
    private String latestTvStatus = "جاري البحث عن AnyCast...";

    private Button edgeGrabBtn;
    private NovaTouchpadView mainTouchpad;
    private boolean edgeLocked = false;
    private boolean edgeGraceActive = false;
    private final int[] edgeCursorMetrics = new int[6];
    private final Runnable edgeGraceHideTask = () -> {
        edgeGraceActive = false;
        updateEdgeGrabUi(false);
    };
    private final Runnable edgePollTask = new Runnable() {
        @Override public void run() {
            if (!isAttachedToTv()) return;
            if (lorieView.getCursorMetrics(edgeCursorMetrics)) {
                int xhot = edgeCursorMetrics[2];
                int yhot = edgeCursorMetrics[3];
                int cw = edgeCursorMetrics[4];
                int ch = edgeCursorMetrics[5];
                // Resize / edge cursors (double-arrow, diagonal, fleur) have centered hotspot (xhot>=5 && yhot>=5)
                boolean isEdge = cw >= 14 && ch >= 14 && cw <= 96 && ch <= 96 && xhot >= 5 && yhot >= 5;
                if (isEdge) {
                    edgeGraceActive = true;
                    handler.removeCallbacks(edgeGraceHideTask);
                    updateEdgeGrabUi(true);
                } else if (!edgeLocked && edgeGraceActive) {
                    handler.removeCallbacks(edgeGraceHideTask);
                    handler.postDelayed(edgeGraceHideTask, 1400L);
                }
            }
            handler.postDelayed(this, 120);
        }
    };

    private final Runnable tempPollTask = new Runnable() {
        @Override public void run() {
            updateTemperatureBadge();
            handler.postDelayed(this, 8000);
        }
    };

    public TvPresentationController(MainActivity activity, DisplayManager dm, LorieView lorieView, ViewGroup lorieParent) {
        this.activity = activity;
        this.displayManager = dm;
        this.lorieView = lorieView;
        this.lorieParent = lorieParent;
        this.prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.resIdx = prefs.getInt("res_idx", 0);
        if (this.resIdx < 0 || this.resIdx >= RES_LIST.length) this.resIdx = 0;
        this.mouseSpeed = prefs.getFloat("mouse_speed", 1.9f);
        this.airMouseEnabled = prefs.getBoolean("air_mouse", false);
        this.arrowsScrollMode = prefs.getBoolean("arrows_scroll", true);
        this.audioManager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        this.sensorManager = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            Sensor gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            if (gyro != null) {
                activeMotionSensor = gyro;
                useGyro = true;
            } else {
                activeMotionSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                useGyro = false;
            }
        }
        this.turboOverlay = new NovaTurboOverlay(this, activity.getApplicationContext());
    }

    public boolean isAttachedToTv() { return activePresentation != null; }

    public void start() {
        if (started) return;
        started = true;
        applyResolutionPrefs();
        displayManager.registerDisplayListener(this, handler);
        checkDisplays();
        handler.postDelayed(this::checkDisplays, 1500);
    }

    public void onResume() {
        if (!started) return;
        turboOverlay.hide();
        if (isAttachedToTv()) {
            hideTermuxUi();
            updatePermUI();
            updateTemperatureBadge();
            tiltCalibrated = false;
            updateAirMouseListener();
            handler.removeCallbacks(tempPollTask);
        handler.removeCallbacks(edgePollTask);
        handler.removeCallbacks(edgeGraceHideTask);
        if (edgeLocked) setEdgeLocked(false);
            handler.post(tempPollTask);
            handler.removeCallbacks(edgePollTask);
            handler.post(edgePollTask);
        } else {
            checkDisplays();
        }
    }

    public void onPause() {
        if (sensorManager != null) sensorManager.unregisterListener(this);
        handler.removeCallbacks(tempPollTask);
    }

    public void stop() {
        if (!started) return;
        started = false;
        turboOverlay.hide();
        if (sensorManager != null) sensorManager.unregisterListener(this);
        handler.removeCallbacksAndMessages(null);
        try { displayManager.unregisterDisplayListener(this); } catch (Exception ignored) {}
        detachFromTv();
    }

    public boolean handleVolumeKey(int keyCode) {
        if (!isAttachedToTv() || audioManager == null) return false;
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
            return true;
        }
        return false;
    }

    private void applyResolutionPrefs() {
        try {
            String res = RES_LIST[resIdx];
            SharedPreferences x11Prefs = activity.getSharedPreferences(
                    activity.getPackageName() + "_preferences", Context.MODE_PRIVATE);
            x11Prefs.edit()
                    .putString("displayResolutionMode", "exact")
                    .putString("displayResolutionExact", res)
                    .putBoolean("showAdditionalKbd", false)
                    .putBoolean("additionalKbdVisible", false)
                    .apply();
            Intent i = new Intent("com.termux.x11.CHANGE_PREFERENCE");
            i.setPackage(activity.getPackageName());
            i.putExtra("displayResolutionMode", "exact");
            i.putExtra("displayResolutionExact", res);
            i.putExtra("showAdditionalKbd", "false");
            i.putExtra("additionalKbdVisible", "false");
            activity.sendBroadcast(i);
        } catch (Exception e) {
            Log.w(TAG, "applyResolutionPrefs: " + e.getMessage());
        }
    }

    private void hideTermuxUi() {
        for (int id : TERMUX_UI_IDS) {
            View v = activity.findViewById(id);
            if (v != null) v.setVisibility(View.GONE);
        }
        if (phoneRootOverlay != null) phoneRootOverlay.bringToFront();
    }

    @Override public void onDisplayAdded(int displayId) { checkDisplays(); }
    @Override public void onDisplayChanged(int displayId) { checkDisplays(); }
    @Override public void onDisplayRemoved(int displayId) {
        if (activePresentation != null && activePresentation.getDisplay().getDisplayId() == displayId) {
            detachFromTv();
        }
        checkDisplays();
    }

    private Display findExternalDisplay() {
        Display[] pres = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (pres != null && pres.length > 0) return pres[0];
        Display[] all = displayManager.getDisplays();
        if (all != null) {
            for (Display d : all) {
                if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
            }
        }
        return null;
    }

    private void checkDisplays() {
        if (!started || activity.isFinishing() || activity.isDestroyed()) return;
        Display ext = findExternalDisplay();
        if (ext != null) {
            if (activePresentation == null || activePresentation.getDisplay().getDisplayId() != ext.getDisplayId()) {
                attachToTv(ext);
            }
        } else if (activePresentation != null) {
            detachFromTv();
        }
    }

    private boolean canUseOverlay() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(activity);
    }

    private void attachToTv(Display display) {
        detachFromTv();
        try {
            applyResolutionPrefs();
            DisplayMetrics dm = new DisplayMetrics();
            display.getRealMetrics(dm);
            latestTvStatus = "✓ متصل: " + display.getName() + " (" + dm.widthPixels + "×" + dm.heightPixels + ")";

            lorieView.setKeepNativeOnDetach(true);
            lorieView.prepareForPresentation();
            if (lorieView.getParent() instanceof ViewGroup) {
                ((ViewGroup) lorieView.getParent()).removeView(lorieView);
            }
            boolean overlayMode = canUseOverlay();
            activePresentation = new TvPresentation(overlayMode ? activity.getApplicationContext() : activity, display, overlayMode);
            activePresentation.show();

            showNovaTvPhoneUi();
            hideTermuxUi();
            updatePermUI();
            updateTemperatureBadge();
            updateAirMouseListener();
            handler.removeCallbacks(tempPollTask);
            handler.post(tempPollTask);

            handler.postDelayed(() -> {
                hideTermuxUi();
                lorieView.sendSurface();
                lorieView.prepareForPresentation();
            }, 300);
            handler.postDelayed(() -> {
                hideTermuxUi();
                lorieView.prepareForPresentation();
                if (canUseOverlay() && isAttachedToTv()) {
                    runTermuxForegroundScript("x11-auto");
                    handler.postDelayed(() -> {
                        if (isAttachedToTv()) turboOverlay.show();
                    }, 550);
                }
            }, 1200);
        } catch (Exception e) {
            Log.e(TAG, "attachToTv failed", e);
            Toast.makeText(activity, "خطأ اتصال التلفاز: " + e.getMessage(), Toast.LENGTH_LONG).show();
            restoreLorieToPhone();
        }
    }

    private void detachFromTv() {
        turboOverlay.hide();
        if (sensorManager != null) sensorManager.unregisterListener(this);
        handler.removeCallbacks(tempPollTask);
        removePhoneOverlay();
        if (activePresentation != null) {
            try { activePresentation.dismiss(); } catch (Exception ignored) {}
            activePresentation = null;
        }
        restoreLorieToPhone();
    }

    private void restoreLorieToPhone() {
        try {
            lorieView.setKeepNativeOnDetach(true);
            lorieView.restoreForPhone();
            if (lorieView.getParent() instanceof ViewGroup) {
                ((ViewGroup) lorieView.getParent()).removeView(lorieView);
            }
            if (lorieView.getParent() == null) {
                lorieParent.addView(lorieView, 0, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            lorieView.setKeepNativeOnDetach(false);
        } catch (Exception ignored) {}
    }

    private class TvPresentation extends Presentation {
        private final boolean overlayMode;

        TvPresentation(Context outerContext, Display display, boolean overlayMode) {
            super(outerContext, display);
            this.overlayMode = overlayMode;
        }

        @Override protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            Window w = getWindow();
            if (w != null) {
                w.requestFeature(Window.FEATURE_NO_TITLE);
                if (overlayMode) {
                    int type = (Build.VERSION.SDK_INT >= 26)
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
                    w.setType(type);
                }
                int flags = WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
                w.setFlags(flags, flags);
                w.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            FrameLayout root = new FrameLayout(getContext());
            root.setBackgroundColor(Color.BLACK);
            root.setPadding(0, 0, 0, 0);
            root.addView(lorieView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            setContentView(root);
        }
    }

    // ==================== Direct X11 Input Bridge ====================
    public void moveMouseRelative(float dx, float dy) {
        if (Math.abs(dx) > 0.05f || Math.abs(dy) > 0.05f) {
            lorieView.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
        }
    }

    public boolean isEdgeLocked() {
        return edgeLocked;
    }

    public void setEdgeLocked(boolean locked) {
        if (edgeLocked == locked) return;
        edgeLocked = locked;
        setLeftButton(locked);
        updateEdgeGrabUi(locked || edgeGraceActive);
    }

    public void toggleEdgeLock() {
        setEdgeLocked(!edgeLocked);
    }

    private void updateEdgeGrabUi(boolean available) {
        if (edgeGrabBtn != null) {
            if (edgeLocked) {
                edgeGrabBtn.setVisibility(View.VISIBLE);
                edgeGrabBtn.setText("🔓  تحرير النافذة (مثبّت)");
                edgeGrabBtn.setBackground(roundRect("#991B1B", "#F87171", 22, 2));
            } else if (available) {
                edgeGrabBtn.setVisibility(View.VISIBLE);
                edgeGrabBtn.setText("⤢  تثبيت حافة النافذة");
                edgeGrabBtn.setBackground(roundRect("#065F46", "#34D399", 22, 2));
            } else {
                edgeGrabBtn.setVisibility(View.GONE);
            }
        }
        if (mainTouchpad != null && !dimMode) {
            mainTouchpad.setBackground(roundRect("#0F172A", edgeLocked ? "#F59E0B" : "#1E293B", 18, edgeLocked ? 3 : 2));
        }
    }

    public void setLeftButton(boolean down) {
        lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, down, true);
    }

    public void clickLeft() {
        lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, true, true);
        lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, false, true);
    }

    public void clickRight() {
        lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_RIGHT, true, true);
        lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_RIGHT, false, true);
    }

    public void sendScroll(float dx, float dy) {
        lorieView.sendMouseWheelEvent(dx, dy);
    }

    public void sendKeyTap(int scanCode) {
        lorieView.sendKeyEvent(scanCode, 0, true);
        lorieView.sendKeyEvent(scanCode, 0, false);
    }

    public void sendKeyCombo(int modScan, int keyScan) {
        lorieView.sendKeyEvent(modScan, 0, true);
        lorieView.sendKeyEvent(keyScan, 0, true);
        lorieView.sendKeyEvent(keyScan, 0, false);
        lorieView.sendKeyEvent(modScan, 0, false);
    }

    public void sendAltTab() {
        lorieView.sendKeyEvent(KEY_LEFTALT, 0, true);
        handler.postDelayed(() -> lorieView.sendKeyEvent(NovaKeyboardBar.KEY_TAB, 0, true), 30);
        handler.postDelayed(() -> lorieView.sendKeyEvent(NovaKeyboardBar.KEY_TAB, 0, false), 70);
        handler.postDelayed(() -> lorieView.sendKeyEvent(KEY_LEFTALT, 0, false), 105);
    }

    public void sendTextDelta(int backspaces, String added) {
        for (int i = 0; i < backspaces; i++) {
            sendKeyTap(NovaKeyboardBar.KEY_BACKSPACE);
        }
        if (added != null && added.length() > 0) {
            lorieView.sendTextEvent(added.getBytes(StandardCharsets.UTF_8));
        }
    }

    // ==================== Exact 1:1 NovaTV 16:9 Phone UI ====================
    private void showNovaTvPhoneUi() {
        removePhoneOverlay();
        ViewGroup contentRoot = activity.findViewById(android.R.id.content);
        if (contentRoot == null) contentRoot = lorieParent;

        Window w = activity.getWindow();
        if (w != null) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                w.setStatusBarColor(Color.parseColor("#090E1A"));
                w.setNavigationBarColor(Color.parseColor("#090E1A"));
            }
        }

        FrameLayout outerRoot = new FrameLayout(activity);
        outerRoot.setBackgroundColor(Color.parseColor("#090E1A"));
        outerRoot.setClickable(true);
        outerRoot.setFocusable(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(28), dp(10), dp(10));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        outerRoot.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 1. Compact Sleek Top Bar
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(roundRect("#111827", "#1E293B", 14, 1));
        topBar.setPadding(dp(10), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        tbLp.bottomMargin = dp(8);
        root.addView(topBar, tbLp);

        statusDot = new View(activity);
        statusDot.setBackground(circleShape("#34D399"));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.setMarginEnd(dp(8));
        topBar.addView(statusDot, dotLp);

        compactStatusText = new TextView(activity);
        compactStatusText.setTextColor(Color.parseColor("#F1F5F9"));
        compactStatusText.setTextSize(13);
        compactStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        compactStatusText.setSingleLine(true);
        compactStatusText.setText("NovaTV X11  •  " + RES_LIST[resIdx]);
        compactStatusText.setOnClickListener(v -> showSettingsDialog());
        topBar.addView(compactStatusText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 8-Core Turbo Mode Button
        FrameLayout turboBtn = new FrameLayout(activity);
        turboBtn.setBackground(roundRect("#064E3B", "#10B981", 10, 1));
        ImageView turboIc = makeIconView(R.drawable.novatv_ic_bolt, "#34D399", 20);
        FrameLayout.LayoutParams ticLp = new FrameLayout.LayoutParams(dp(20), dp(20));
        ticLp.gravity = Gravity.CENTER;
        turboBtn.addView(turboIc, ticLp);
        turboBtn.setOnClickListener(v -> activateTurbo8CoreMode());
        LinearLayout.LayoutParams turboLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        turboLp.setMarginEnd(dp(6));
        topBar.addView(turboBtn, turboLp);

        // Temperature Pill
        LinearLayout tempPill = new LinearLayout(activity);
        tempPill.setOrientation(LinearLayout.HORIZONTAL);
        tempPill.setGravity(Gravity.CENTER_VERTICAL);
        tempPill.setBackground(roundRect("#0F172A", "#1E293B", 10, 1));
        tempPill.setPadding(dp(6), dp(4), dp(6), dp(4));
        LinearLayout.LayoutParams tpPillLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tpPillLp.setMarginEnd(dp(6));
        tempPill.addView(makeIconView(R.drawable.novatv_ic_thermo, "#38BDF8", 14));
        tempText = new TextView(activity);
        tempText.setTextColor(Color.parseColor("#CBD5E1"));
        tempText.setTextSize(11);
        tempText.setPadding(dp(3), 0, dp(2), 0);
        tempText.setText("--°C");
        tempPill.addView(tempText);
        topBar.addView(tempPill, tpPillLp);

        // Cinema Dim Button
        View dimBtn = makeTopIconBtn(R.drawable.novatv_ic_moon, "#CBD5E1", "#1E293B");
        dimBtn.setOnClickListener(v -> setDimMode(true));
        LinearLayout.LayoutParams dimLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        dimLp.setMarginEnd(dp(6));
        topBar.addView(dimBtn, dimLp);

        // Settings Button
        View settingsBtn = makeTopIconBtn(R.drawable.novatv_ic_settings, "#38BDF8", "#1E293B");
        settingsBtn.setOnClickListener(v -> showSettingsDialog());
        topBar.addView(settingsBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        // Optional Permissions Banner
        permBanner = new LinearLayout(activity);
        permBanner.setOrientation(LinearLayout.VERTICAL);
        root.addView(permBanner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        permBtn = makeTextBtn("منح صلاحية أوامر Termux (مرة واحدة)", "#D97706", "#FFFFFF");
        permBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                activity.requestPermissions(new String[]{RUN_CMD_PERM}, 77);
            }
        });
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        pLp.bottomMargin = dp(6);
        permBanner.addView(permBtn, pLp);

        overlayBtn = makeTextBtn("تفعيل بقاء التلفاز شغالاً ووضع 8 أنوية", "#7C3AED", "#FFFFFF");
        overlayBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
            }
        });
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        oLp.bottomMargin = dp(6);
        permBanner.addView(overlayBtn, oLp);

        // 2. Shortcut Row: Keyboard + English Keycaps
        LinearLayout toolRow = new LinearLayout(activity);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        trLp.bottomMargin = dp(8);
        root.addView(toolRow, trLp);

        View kbdIconBtn = makeTopIconBtn(R.drawable.novatv_ic_keyboard, "#38BDF8", "#111827");
        kbdIconBtn.setOnClickListener(v -> toggleKeyboard());
        toolRow.addView(kbdIconBtn, weightLp(0.95f, 5));

        toolRow.addView(makeKeycapBtn("Alt+Tab", "#A78BFA", v -> sendAltTab()), weightLp(1.25f, 5));
        toolRow.addView(makeKeycapBtn("F11", "#FBBF24", v -> sendKeyTap(KEY_F11)), weightLp(0.85f, 5));
        toolRow.addView(makeKeycapBtn("Enter", "#60A5FA", v -> sendKeyTap(NovaKeyboardBar.KEY_ENTER)), weightLp(1.05f, 5));
        toolRow.addView(makeKeycapBtn("Esc", "#F87171", v -> {
            if (isEdgeLocked()) setEdgeLocked(false);
            else sendKeyTap(NovaKeyboardBar.KEY_ESC);
        }), weightLp(0.85f, 0));

        // Live-Synced Keyboard Bar
        keyboardBar = new NovaKeyboardBar(activity, new NovaKeyboardBar.HostCallback() {
            @Override public void sendKeyTap(int scanCode) { TvPresentationController.this.sendKeyTap(scanCode); }
            @Override public void sendKeyCombo(int modScan, int keyScan) { TvPresentationController.this.sendKeyCombo(modScan, keyScan); }
            @Override public void sendTextDelta(int backspaces, String added) { TvPresentationController.this.sendTextDelta(backspaces, added); }
            @Override public void onRequestCloseKeyboard() {
                if (keyboardBar != null) keyboardBar.hideBarAndKeyboard();
            }
        });
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kbLp.bottomMargin = dp(8);
        root.addView(keyboardBar, kbLp);

        // 3. Expansive Trackpad Area
        FrameLayout trackpadWrapper = new FrameLayout(activity);
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        tpLp.bottomMargin = dp(8);
        root.addView(trackpadWrapper, tpLp);

        mainTouchpad = new NovaTouchpadView(activity);
        trackpadWrapper.addView(mainTouchpad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        airBadge = new TextView(activity);
        airBadge.setText(useGyro ? "الماوس الهوائي نشط" : "الماوس بالميلان نشط • اضغط لتصفير المركز");
        airBadge.setTextColor(Color.parseColor("#38BDF8"));
        airBadge.setTextSize(11);
        airBadge.setTypeface(Typeface.DEFAULT_BOLD);
        airBadge.setBackground(roundRect("#0C2D48", "#38BDF8", 12, 1));
        airBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        airBadge.setVisibility(airMouseEnabled ? View.VISIBLE : View.GONE);
        airBadge.setOnClickListener(v -> {
            tiltCalibrated = false;
            Toast.makeText(activity, "تم تصفير زاوية الماوس", Toast.LENGTH_SHORT).show();
        });
        FrameLayout.LayoutParams abLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        abLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        abLp.topMargin = dp(10);
        trackpadWrapper.addView(airBadge, abLp);

        edgeGrabBtn = new Button(activity);
        edgeGrabBtn.setAllCaps(false);
        edgeGrabBtn.setText("⤢  تثبيت حافة النافذة");
        edgeGrabBtn.setTextColor(Color.WHITE);
        edgeGrabBtn.setTextSize(14);
        edgeGrabBtn.setTypeface(Typeface.DEFAULT_BOLD);
        edgeGrabBtn.setBackground(roundRect("#065F46", "#34D399", 22, 2));
        edgeGrabBtn.setPadding(dp(20), dp(8), dp(20), dp(8));
        edgeGrabBtn.setVisibility(View.GONE);
        edgeGrabBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            toggleEdgeLock();
        });
        FrameLayout.LayoutParams egLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(44));
        egLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        egLp.bottomMargin = dp(14);
        trackpadWrapper.addView(edgeGrabBtn, egLp);

        // 4. Bottom 4 Directional Buttons (Vector Icons)
        LinearLayout row3 = new LinearLayout(activity);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        root.addView(row3, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_left, -1f, 0f, NovaKeyboardBar.KEY_LEFT), weightLp(1f, 6));
        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_up, 0f, -1f, NovaKeyboardBar.KEY_UP), weightLp(1f, 6));
        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_down, 0f, 1f, NovaKeyboardBar.KEY_DOWN), weightLp(1f, 6));
        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_right, 1f, 0f, NovaKeyboardBar.KEY_RIGHT), weightLp(1f, 0));

        // 5. Cinema Dim Black Overlay
        FrameLayout dimContainer = new FrameLayout(activity);
        dimContainer.setBackgroundColor(Color.parseColor("#FA000000"));
        dimContainer.setVisibility(View.GONE);
        NovaTouchpadView blindPad = new NovaTouchpadView(activity);
        blindPad.setBackgroundColor(Color.TRANSPARENT);
        blindPad.removeAllViews();
        dimContainer.addView(blindPad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView wakeChip = new TextView(activity);
        wakeChip.setText("وضع التعتيم نشط  •  اضغط هنا لإظهار الواجهة");
        wakeChip.setTextColor(Color.parseColor("#64748B"));
        wakeChip.setTextSize(12);
        wakeChip.setBackground(roundRect("#111827", "#1E293B", 16, 1));
        wakeChip.setPadding(dp(14), dp(8), dp(14), dp(8));
        wakeChip.setOnClickListener(v -> setDimMode(false));
        FrameLayout.LayoutParams wcLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        wcLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        wcLp.topMargin = dp(24);
        dimContainer.addView(wakeChip, wcLp);

        dimOverlay = dimContainer;
        outerRoot.addView(dimOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        phoneRootOverlay = outerRoot;
        contentRoot.addView(outerRoot, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        outerRoot.bringToFront();
    }

    private void removePhoneOverlay() {
        if (phoneRootOverlay != null) {
            if (phoneRootOverlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) phoneRootOverlay.getParent()).removeView(phoneRootOverlay);
            }
            phoneRootOverlay = null;
            dimOverlay = null;
            keyboardBar = null;
            airBadge = null;
            tempText = null;
            compactStatusText = null;
            statusDot = null;
        }
    }

    private void updatePermUI() {
        if (permBanner == null) return;
        boolean termuxOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || activity.checkSelfPermission(RUN_CMD_PERM) == PackageManager.PERMISSION_GRANTED;
        permBtn.setVisibility(termuxOk ? View.GONE : View.VISIBLE);
        boolean overlayOk = canUseOverlay();
        overlayBtn.setVisibility(overlayOk ? View.GONE : View.VISIBLE);
        permBanner.setVisibility((termuxOk && overlayOk) ? View.GONE : View.VISIBLE);
    }

    private void setDimMode(boolean enabled) {
        dimMode = enabled;
        if (dimOverlay != null) dimOverlay.setVisibility(enabled ? View.VISIBLE : View.GONE);
        Window w = activity.getWindow();
        if (w != null) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.screenBrightness = enabled ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            w.setAttributes(lp);
        }
    }

    private void toggleKeyboard() {
        if (keyboardBar == null) return;
        if (keyboardBar.isBarVisible()) keyboardBar.hideBarAndKeyboard();
        else keyboardBar.showBarAndKeyboard();
    }

    private void activateTurbo8CoreMode() {
        if (!canUseOverlay()) {
            Toast.makeText(activity, "فعّل صلاحية الظهور فوق التطبيقات أولاً لوضع 8 أنوية", Toast.LENGTH_LONG).show();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())));
            }
            return;
        }
        try {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(TERMUX_PKG);
            if (launch == null) {
                launch = new Intent();
                launch.setComponent(new ComponentName(TERMUX_PKG, "com.termux.app.TermuxActivity"));
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            activity.startActivity(launch);
        } catch (Exception e) {
            Toast.makeText(activity, "تعذر فتح Termux: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
        handler.postDelayed(turboOverlay::show, 220);
    }

    private void runTermuxForegroundScript(String scriptName) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && activity.checkSelfPermission(RUN_CMD_PERM) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            Intent intent = new Intent();
            intent.setClassName(TERMUX_PKG, RUN_CMD_SERVICE);
            intent.setAction(RUN_CMD_ACTION);
            intent.putExtra("com.termux.RUN_COMMAND_PATH", PREFIX_BIN + scriptName);
            intent.putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME);
            intent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) activity.startForegroundService(intent);
            else activity.startService(intent);
        } catch (Exception e) {
            Log.e(TAG, "runTermuxForegroundScript failed", e);
        }
    }

    private void runTermuxScript(String scriptName) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && activity.checkSelfPermission(RUN_CMD_PERM) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{RUN_CMD_PERM}, 77);
            return;
        }
        try {
            Intent intent = new Intent();
            intent.setClassName(TERMUX_PKG, RUN_CMD_SERVICE);
            intent.setAction(RUN_CMD_ACTION);
            intent.putExtra("com.termux.RUN_COMMAND_PATH", PREFIX_BIN + scriptName);
            intent.putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME);
            intent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) activity.startForegroundService(intent);
            else activity.startService(intent);
            Toast.makeText(activity, "جاري تنفيذ " + scriptName + "...", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(activity, "افتح Termux ثانية ثم ارجع هنا: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showSettingsDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.parseColor("#0F172A"));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        TextView title = new TextView(activity);
        title.setText("إعدادات NovaTV X11 (60fps)");
        title.setTextColor(Color.parseColor("#F8FAFC"));
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tLp.bottomMargin = dp(10);
        box.addView(title, tLp);

        TextView infoTv = new TextView(activity);
        infoTv.setTextColor(Color.parseColor("#94A3B8"));
        infoTv.setTextSize(12);
        infoTv.setText("التلفاز: " + latestTvStatus + "\nالدقة الحالية: " + RES_LIST[resIdx] + " (X11 مباشر)");
        infoTv.setBackground(roundRect("#111827", "#1E293B", 10, 1));
        infoTv.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        iLp.bottomMargin = dp(12);
        box.addView(infoTv, iLp);

        final AlertDialog[] holder = new AlertDialog[1];

        LinearLayout sessRow = new LinearLayout(activity);
        sessRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        srLp.bottomMargin = dp(10);
        box.addView(sessRow, srLp);

        Button bStart = makeTextBtn("تشغيل X11", "#2563EB", "#FFFFFF");
        bStart.setOnClickListener(v -> {
            runTermuxScript("x11-on");
            if (holder[0] != null) holder[0].dismiss();
        });
        sessRow.addView(bStart, weightLp(1f, 4));

        Button bConn = makeTextBtn("تحديث الشاشة", "#059669", "#FFFFFF");
        bConn.setOnClickListener(v -> {
            applyResolutionPrefs();
            lorieView.sendSurface();
            lorieView.prepareForPresentation();
            if (holder[0] != null) holder[0].dismiss();
        });
        sessRow.addView(bConn, weightLp(1f, 4));

        Button bStop = makeTextBtn("إغلاق", "#DC2626", "#FFFFFF");
        bStop.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            detachFromTv();
        });
        sessRow.addView(bStop, weightLp(1f, 0));

        Button bTurbo = makeTextBtn("⚡ وضع 8 أنوية (تاتش باد كامل فوق Termux)", "#059669", "#FFFFFF");
        bTurbo.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            activateTurbo8CoreMode();
        });
        LinearLayout.LayoutParams bTurboLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        bTurboLp.bottomMargin = dp(10);
        box.addView(bTurbo, bTurboLp);

        final Button bRes = makeTextBtn("الدقة المختارة: " + RES_LIST[resIdx] + " (اضغط للتبديل)", "#1E293B", "#38BDF8");
        bRes.setOnClickListener(v -> {
            resIdx = (resIdx + 1) % RES_LIST.length;
            prefs.edit().putInt("res_idx", resIdx).apply();
            applyResolutionPrefs();
            bRes.setText("الدقة المختارة: " + RES_LIST[resIdx] + " (اضغط للتبديل)");
            if (compactStatusText != null) compactStatusText.setText("NovaTV X11  •  " + RES_LIST[resIdx]);
        });
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        resLp.bottomMargin = dp(10);
        box.addView(bRes, resLp);

        // Air Mouse Toggle
        LinearLayout airRow = new LinearLayout(activity);
        airRow.setOrientation(LinearLayout.HORIZONTAL);
        airRow.setGravity(Gravity.CENTER_VERTICAL);
        airRow.setBackground(roundRect("#111827", "#1E293B", 10, 1));
        airRow.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        arLp.bottomMargin = dp(8);
        box.addView(airRow, arLp);

        ImageView airIc = makeIconView(R.drawable.novatv_ic_air_mouse, "#38BDF8", 20);
        LinearLayout.LayoutParams aicLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        aicLp.setMarginEnd(dp(8));
        airRow.addView(airIc, aicLp);

        TextView airLbl = new TextView(activity);
        airLbl.setText(useGyro ? "الماوس الهوائي (جيروسكوب)" : "الماوس بالميلان (حساس التسارع)");
        airLbl.setTextColor(Color.parseColor("#E2E8F0"));
        airLbl.setTextSize(13);
        airRow.addView(airLbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch airSw = new Switch(activity);
        airSw.setChecked(airMouseEnabled);
        airSw.setOnCheckedChangeListener((btn, isChecked) -> {
            if (isChecked && activeMotionSensor == null) {
                btn.setChecked(false);
                Toast.makeText(activity, "حساس الحركة غير متوفر", Toast.LENGTH_SHORT).show();
                return;
            }
            airMouseEnabled = isChecked;
            tiltCalibrated = false;
            prefs.edit().putBoolean("air_mouse", airMouseEnabled).apply();
            if (airBadge != null) airBadge.setVisibility(airMouseEnabled ? View.VISIBLE : View.GONE);
            updateAirMouseListener();
        });
        airRow.addView(airSw);

        // Smart Scroll Toggle
        LinearLayout arrRow = new LinearLayout(activity);
        arrRow.setOrientation(LinearLayout.HORIZONTAL);
        arrRow.setGravity(Gravity.CENTER_VERTICAL);
        arrRow.setBackground(roundRect("#111827", "#1E293B", 10, 1));
        arrRow.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams arrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        arrLp.bottomMargin = dp(10);
        box.addView(arrRow, arrLp);

        TextView arrLbl = new TextView(activity);
        arrLbl.setText("الأسهم السفلية: تمرير ذكي مكان الماوس");
        arrLbl.setTextColor(Color.parseColor("#E2E8F0"));
        arrLbl.setTextSize(13);
        arrRow.addView(arrLbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch arrSw = new Switch(activity);
        arrSw.setChecked(arrowsScrollMode);
        arrSw.setOnCheckedChangeListener((btn, isChecked) -> {
            arrowsScrollMode = isChecked;
            prefs.edit().putBoolean("arrows_scroll", arrowsScrollMode).apply();
        });
        arrRow.addView(arrSw);

        // Mouse Speed SeekBar
        final TextView spdLbl = new TextView(activity);
        spdLbl.setTextColor(Color.parseColor("#CBD5E1"));
        spdLbl.setTextSize(12);
        spdLbl.setText("سرعة حركة الماوس: " + String.format("%.1fx", mouseSpeed));
        box.addView(spdLbl);

        SeekBar spdBar = new SeekBar(activity);
        spdBar.setMax(20);
        spdBar.setProgress(Math.max(0, Math.min(20, Math.round((mouseSpeed - 1.0f) * 10f))));
        spdBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                mouseSpeed = 1.0f + (progress * 0.1f);
                spdLbl.setText("سرعة حركة الماوس: " + String.format("%.1fx", mouseSpeed));
                prefs.edit().putFloat("mouse_speed", mouseSpeed).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.bottomMargin = dp(8);
        box.addView(spdBar, sbLp);

        AlertDialog dlg = new AlertDialog.Builder(activity)
                .setView(box)
                .setNegativeButton("إغلاق", null)
                .create();
        holder[0] = dlg;
        dlg.show();
    }

    private void updateTemperatureBadge() {
        if (tempText == null) return;
        try {
            Intent bat = activity.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int tenths = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                if (tenths > 0) {
                    float c = tenths / 10f;
                    tempText.setText(String.format("%.0f°C", c));
                    if (c >= 42f) tempText.setTextColor(Color.parseColor("#F87171"));
                    else if (c >= 38f) tempText.setTextColor(Color.parseColor("#FBBF24"));
                    else tempText.setTextColor(Color.parseColor("#34D399"));
                }
            }
        } catch (Exception ignored) {}
    }

    private void updateAirMouseListener() {
        if (sensorManager == null) return;
        sensorManager.unregisterListener(this);
        if (isAttachedToTv() && airMouseEnabled && activeMotionSensor != null) {
            tiltCalibrated = false;
            sensorManager.registerListener(this, activeMotionSensor, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (!isAttachedToTv() || !airMouseEnabled) return;
        if (useGyro && event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            float pitch = event.values[0], yaw = event.values[2];
            if (Math.abs(yaw) < 0.035f) yaw = 0f;
            if (Math.abs(pitch) < 0.035f) pitch = 0f;
            if (yaw == 0f && pitch == 0f) return;
            float gain = 14f * (mouseSpeed / 1.9f);
            moveMouseRelative(-yaw * gain, -pitch * gain);
        } else if (!useGyro && event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            float ax = event.values[0], ay = event.values[1];
            if (!tiltCalibrated) {
                baseAx = smoothAx = ax; baseAy = smoothAy = ay;
                tiltCalibrated = true;
                return;
            }
            smoothAx += 0.25f * (ax - smoothAx);
            smoothAy += 0.25f * (ay - smoothAy);
            float tiltX = -(smoothAx - baseAx), tiltY = -(smoothAy - baseAy);
            float dead = 0.65f, dx = 0f, dy = 0f;
            if (Math.abs(tiltX) > dead) dx = Math.signum(tiltX) * Math.min(26f, (Math.abs(tiltX) - dead) * 4.5f * (mouseSpeed / 1.9f));
            if (Math.abs(tiltY) > dead) dy = Math.signum(tiltY) * Math.min(26f, (Math.abs(tiltY) - dead) * 4.5f * (mouseSpeed / 1.9f));
            if (dx != 0f || dy != 0f) moveMouseRelative(dx, dy);
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    // Pure Double-Tap-and-Drag Trackpad (exact NovaTV feel!)
    private class NovaTouchpadView extends FrameLayout {
        private float lastX, lastY, downX, downY;
        private long downTime, lastTapTime = 0;
        private float lastTapX = 0, lastTapY = 0;
        private boolean moved, twoFinger = false, maybeTapDrag = false, touchDragging = false;
        private float scrollAccum = 0f;

        NovaTouchpadView(Context ctx) {
            super(ctx);
            setBackground(roundRect("#0F172A", "#1E293B", 18, 2));
            TextView hint = new TextView(ctx);
            hint.setText("لوحة اللمس (Trackpad)\n• إصبع واحد: تحريك / نقرة يسار\n• نقرتان متتاليتان مع سحب: نقل وتكبير النوافذ\n• إصبعان: تمرير (Scroll) / نقرة يمين");
            hint.setTextColor(Color.parseColor("#334155"));
            hint.setTextSize(13);
            hint.setGravity(Gravity.CENTER);
            addView(hint, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        private void startDrag() {
            touchDragging = true;
            moved = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (!dimMode) setBackground(roundRect("#0F172A", "#38BDF8", 18, 3));
            setLeftButton(true);
        }

        private void stopDrag() {
            if (touchDragging) {
                touchDragging = false;
                if (!dimMode) setBackground(roundRect("#0F172A", "#1E293B", 18, 2));
                setLeftButton(false);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked(), count = ev.getPointerCount();
            if (action == MotionEvent.ACTION_DOWN) {
                lastX = downX = ev.getX(); lastY = downY = ev.getY();
                downTime = System.currentTimeMillis();
                moved = false; twoFinger = false; touchDragging = false; scrollAccum = 0f;
                maybeTapDrag = (downTime - lastTapTime) < 400 && Math.hypot(downX - lastTapX, downY - lastTapY) < dp(60);
                return true;
            } else if (action == MotionEvent.ACTION_POINTER_DOWN && count == 2) {
                stopDrag(); maybeTapDrag = false; twoFinger = true;
                lastY = (ev.getY(0) + ev.getY(1)) / 2f;
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (twoFinger && count >= 2) {
                    float ny = (ev.getY(0) + ev.getY(1)) / 2f;
                    scrollAccum += (ny - lastY); lastY = ny;
                    if (Math.abs(scrollAccum) > dp(16)) {
                        sendScroll(0f, -scrollAccum * 2.5f);
                        scrollAccum = 0f; moved = true;
                    }
                } else if (!twoFinger) {
                    float dx = (ev.getX() - lastX) * mouseSpeed;
                    float dy = (ev.getY() - lastY) * mouseSpeed;
                    lastX = ev.getX(); lastY = ev.getY();
                    if (isEdgeLocked()) {
                        moved = true;
                        moveMouseRelative(dx, dy);
                        return true;
                    }
                    float threshold = maybeTapDrag ? dp(4) : dp(8);
                    if (!moved) {
                        if (Math.hypot(ev.getX() - downX, ev.getY() - downY) > threshold) {
                            moved = true;
                            if (maybeTapDrag) startDrag();
                        } else if (maybeTapDrag) {
                            return true;
                        }
                    }
                    moveMouseRelative(dx, dy);
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (isEdgeLocked()) {
                    maybeTapDrag = false;
                    twoFinger = false;
                    return true;
                }
                if (touchDragging) {
                    stopDrag(); lastTapTime = 0;
                } else {
                    long dt = System.currentTimeMillis() - downTime;
                    if (!moved && dt < 280) {
                        if (twoFinger) { clickRight(); lastTapTime = 0; }
                        else { clickLeft(); lastTapTime = System.currentTimeMillis(); lastTapX = downX; lastTapY = downY; }
                    }
                }
                maybeTapDrag = false; twoFinger = false;
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private ImageView makeIconView(int resId, String tintHex, int sizeDp) {
        ImageView iv = new ImageView(activity);
        Drawable d = activity.getDrawable(resId);
        if (d != null) {
            d = d.mutate();
            d.setColorFilter(Color.parseColor(tintHex), PorterDuff.Mode.SRC_IN);
            iv.setImageDrawable(d);
        }
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    private View makeTopIconBtn(int resId, String tintHex, String bgHex) {
        FrameLayout box = new FrameLayout(activity);
        box.setBackground(roundRect(bgHex, "#334155", 10, 1));
        ImageView iv = makeIconView(resId, tintHex, 20);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(20), dp(20));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);
        return box;
    }

    private Button makeKeycapBtn(String keyLabel, String textColorHex, View.OnClickListener click) {
        Button b = new Button(activity);
        b.setText(keyLabel); b.setAllCaps(false);
        b.setTextColor(Color.parseColor(textColorHex));
        b.setTextSize(12); b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundRect("#111827", "#334155", 10, 1));
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        b.setOnClickListener(click);
        return b;
    }

    private View makeSmartDirectionBtn(int resId, float dx, float dy, int keyScan) {
        final FrameLayout box = new FrameLayout(activity);
        box.setBackground(roundRect("#111827", "#1E293B", 14, 1));
        ImageView iv = makeIconView(resId, "#F8FAFC", 28);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(28), dp(28));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);

        final Runnable fireOnce = () -> {
            if (arrowsScrollMode) sendScroll(dx * 65f, dy * 65f);
            else sendKeyTap(keyScan);
        };
        final Runnable repeatTask = new Runnable() {
            @Override public void run() {
                fireOnce.run();
                handler.postDelayed(this, 85);
            }
        };
        box.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                box.setBackground(roundRect("#2563EB", "#60A5FA", 14, 1));
                fireOnce.run();
                handler.removeCallbacks(repeatTask);
                handler.postDelayed(repeatTask, 240);
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                box.setBackground(roundRect("#111827", "#1E293B", 14, 1));
                handler.removeCallbacks(repeatTask);
                return true;
            }
            return false;
        });
        return box;
    }

    private Button makeTextBtn(String text, String bgHex, String fgHex) {
        Button b = new Button(activity);
        b.setText(text); b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(12); b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bgHex, "#334155", 10, 1));
        b.setPadding(dp(6), dp(4), dp(6), dp(4));
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float w, int marginEndDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w);
        lp.setMarginEnd(dp(marginEndDp));
        return lp;
    }

    private GradientDrawable roundRect(String fill, String stroke, int radiusDp, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(fill));
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(strokeDp), Color.parseColor(stroke));
        return g;
    }

    private GradientDrawable circleShape(String fill) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Color.parseColor(fill));
        return g;
    }

    private int dp(int v) { return Math.round(v * activity.getResources().getDisplayMetrics().density); }
}
