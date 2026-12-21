package com.termux.x11;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Exact 1:1 port of NovaTV 16:9 TurboOverlayController (8-Core Overlay over TermuxActivity)
 * wired directly to Termux:X11 TvPresentationController.
 */
public class NovaTurboOverlay implements SensorEventListener {
    private static final String PREFS_NAME = "novatv_x11_prefs";

    private final TvPresentationController ctrl;
    private final Context ctx;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    private boolean showing = false;
    private boolean minimized = false;
    private boolean dimMode = false;
    private boolean kbdFocused = false;

    private float mouseSpeed = 1.9f;
    private boolean arrowsScrollMode = true;
    private boolean airMouseEnabled = false;
    private boolean useGyro = false;
    private boolean tiltCalibrated = false;
    private float baseAx = 0f, baseAy = 0f;
    private float smoothAx = 0f, smoothAy = 0f;

    private final SensorManager sensorManager;
    private Sensor activeMotionSensor;

    private FrameLayout fullRoot;
    private WindowManager.LayoutParams fullParams;
    private View dimOverlay;
    private NovaKeyboardBar keyboardBar;
    private TextView airBadge;
    private LinearLayout miniPill;
    private WindowManager.LayoutParams miniParams;

    public NovaTurboOverlay(TvPresentationController controller, Context appContext) {
        this.ctrl = controller;
        this.ctx = appContext;
        this.wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        this.prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.sensorManager = (SensorManager) appContext.getSystemService(Context.SENSOR_SERVICE);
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
    }

    public boolean isShowing() { return showing; }

    public void reloadPrefs() {
        mouseSpeed = prefs.getFloat("mouse_speed", 1.9f);
        arrowsScrollMode = prefs.getBoolean("arrows_scroll", true);
        airMouseEnabled = prefs.getBoolean("air_mouse", false);
        if (airBadge != null) airBadge.setVisibility(airMouseEnabled ? View.VISIBLE : View.GONE);
        updateAirMouseListener();
    }

    public void show() {
        handler.post(() -> {
            if (wm == null || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(ctx))) return;
            reloadPrefs();
            if (showing) {
                if (minimized) expandFromMini();
                return;
            }
            buildFullOverlay();
            try {
                wm.addView(fullRoot, fullParams);
                showing = true;
                minimized = false;
                updateAirMouseListener();
            } catch (Exception e) {
                Toast.makeText(ctx, "تعذر فتح طبقة 8 أنوية: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                fullRoot = null;
                showing = false;
            }
        });
    }

    public void hide() {
        handler.post(() -> {
            if (sensorManager != null) {
                try { sensorManager.unregisterListener(NovaTurboOverlay.this); } catch (Exception ignored) {}
            }
            hideKeyboardNow();
            removeViewSafe(fullRoot);
            removeViewSafe(miniPill);
            fullRoot = null;
            miniPill = null;
            dimOverlay = null;
            keyboardBar = null;
            airBadge = null;
            showing = false;
            minimized = false;
            dimMode = false;
            kbdFocused = false;
        });
    }

    private void removeViewSafe(View v) {
        if (v != null && wm != null) {
            try { wm.removeViewImmediate(v); } catch (Exception ignored) {}
        }
    }

    private int overlayWindowType() {
        return (Build.VERSION.SDK_INT >= 26)
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
    }

    private void buildFullOverlay() {
        fullParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        fullParams.gravity = Gravity.TOP | Gravity.START;
        fullParams.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;

        fullRoot = new FrameLayout(ctx);
        fullRoot.setBackgroundColor(Color.parseColor("#F2090E1A"));

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(34), dp(10), dp(14));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        fullRoot.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 1. Top Bar
        LinearLayout topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(roundRect("#111827", "#10B981", 14, 1));
        topBar.setPadding(dp(10), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        tbLp.bottomMargin = dp(8);
        root.addView(topBar, tbLp);

        View statusDot = new View(ctx);
        statusDot.setBackground(circleShape("#34D399"));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.setMarginEnd(dp(8));
        topBar.addView(statusDot, dotLp);

        TextView statusLabel = new TextView(ctx);
        statusLabel.setTextColor(Color.parseColor("#ECFDF5"));
        statusLabel.setTextSize(13);
        statusLabel.setTypeface(Typeface.DEFAULT_BOLD);
        statusLabel.setSingleLine(true);
        statusLabel.setText("وضع 8 أنوية نشط  •  X11 متصل");
        topBar.addView(statusLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        View dimBtn = makeTopIconBtn(R.drawable.novatv_ic_moon, "#CBD5E1", "#1E293B");
        dimBtn.setOnClickListener(v -> setDimMode(true));
        LinearLayout.LayoutParams btnLp1 = new LinearLayout.LayoutParams(dp(36), dp(36));
        btnLp1.setMarginEnd(dp(6));
        topBar.addView(dimBtn, btnLp1);

        Button minBtn = makeSmallBadgeBtn("Termux", "#1E293B", "#38BDF8");
        minBtn.setOnClickListener(v -> collapseToMini());
        LinearLayout.LayoutParams minLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        minLp.setMarginEnd(dp(6));
        topBar.addView(minBtn, minLp);

        Button closeBtn = makeSmallBadgeBtn("✕", "#7F1D1D", "#FCA5A5");
        closeBtn.setOnClickListener(v -> {
            hide();
            Intent i = new Intent(ctx, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            ctx.startActivity(i);
        });
        topBar.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        // 2. Shortcut Row
        LinearLayout toolRow = new LinearLayout(ctx);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        trLp.bottomMargin = dp(8);
        root.addView(toolRow, trLp);

        View kbdIconBtn = makeTopIconBtn(R.drawable.novatv_ic_keyboard, "#38BDF8", "#111827");
        kbdIconBtn.setOnClickListener(v -> toggleKeyboard());
        toolRow.addView(kbdIconBtn, weightLp(0.95f, 5));

        toolRow.addView(makeKeycapBtn("Alt+Tab", "#A78BFA", v -> ctrl.sendAltTab()), weightLp(1.25f, 5));
        toolRow.addView(makeKeycapBtn("F11", "#FBBF24", v -> ctrl.sendKeyTap(TvPresentationController.KEY_F11)), weightLp(0.85f, 5));
        toolRow.addView(makeKeycapBtn("Enter", "#60A5FA", v -> ctrl.sendKeyTap(NovaKeyboardBar.KEY_ENTER)), weightLp(1.05f, 5));
        toolRow.addView(makeKeycapBtn("Esc", "#F87171", v -> {
            if (kbdFocused) hideKeyboardNow();
            else ctrl.sendKeyTap(NovaKeyboardBar.KEY_ESC);
        }), weightLp(0.85f, 0));

        // Keyboard Bar
        keyboardBar = new NovaKeyboardBar(ctx, new NovaKeyboardBar.HostCallback() {
            @Override public void sendKeyTap(int scanCode) { ctrl.sendKeyTap(scanCode); }
            @Override public void sendKeyCombo(int modScan, int keyScan) { ctrl.sendKeyCombo(modScan, keyScan); }
            @Override public void sendTextDelta(int backspaces, String added) { ctrl.sendTextDelta(backspaces, added); }
            @Override public void onRequestCloseKeyboard() { hideKeyboardNow(); }
        });
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kbLp.bottomMargin = dp(8);
        root.addView(keyboardBar, kbLp);

        // 3. Trackpad
        FrameLayout trackpadWrapper = new FrameLayout(ctx);
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        tpLp.bottomMargin = dp(8);
        root.addView(trackpadWrapper, tpLp);

        OverlayTouchpadView pad = new OverlayTouchpadView(ctx);
        trackpadWrapper.addView(pad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        airBadge = new TextView(ctx);
        airBadge.setText(useGyro ? "الماوس الهوائي نشط" : "الماوس بالميلان نشط • اضغط لتصفير المركز");
        airBadge.setTextColor(Color.parseColor("#38BDF8"));
        airBadge.setTextSize(11);
        airBadge.setTypeface(Typeface.DEFAULT_BOLD);
        airBadge.setBackground(roundRect("#0C2D48", "#38BDF8", 12, 1));
        airBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        airBadge.setVisibility(airMouseEnabled ? View.VISIBLE : View.GONE);
        airBadge.setOnClickListener(v -> {
            tiltCalibrated = false;
            Toast.makeText(ctx, "تم تصفير زاوية الماوس", Toast.LENGTH_SHORT).show();
        });
        FrameLayout.LayoutParams abLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        abLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        abLp.topMargin = dp(10);
        trackpadWrapper.addView(airBadge, abLp);

        // 4. Bottom 4 Smart Directional Arrows
        LinearLayout row3 = new LinearLayout(ctx);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        root.addView(row3, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_left, -1f, 0f, NovaKeyboardBar.KEY_LEFT), weightLp(1f, 6));
        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_up, 0f, -1f, NovaKeyboardBar.KEY_UP), weightLp(1f, 6));
        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_down, 0f, 1f, NovaKeyboardBar.KEY_DOWN), weightLp(1f, 6));
        row3.addView(makeSmartDirectionBtn(R.drawable.novatv_ic_arrow_right, 1f, 0f, NovaKeyboardBar.KEY_RIGHT), weightLp(1f, 0));

        // 5. Cinema Dim Black Overlay
        FrameLayout dimContainer = new FrameLayout(ctx);
        dimContainer.setBackgroundColor(Color.parseColor("#FA000000"));
        dimContainer.setVisibility(View.GONE);
        OverlayTouchpadView blindPad = new OverlayTouchpadView(ctx);
        blindPad.setBackgroundColor(Color.TRANSPARENT);
        blindPad.removeAllViews();
        dimContainer.addView(blindPad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView wakeChip = new TextView(ctx);
        wakeChip.setText("وضع التعتيم (8 أنوية)  •  اضغط هنا لإظهار الواجهة");
        wakeChip.setTextColor(Color.parseColor("#64748B"));
        wakeChip.setTextSize(12);
        wakeChip.setBackground(roundRect("#111827", "#1E293B", 16, 1));
        wakeChip.setPadding(dp(14), dp(8), dp(14), dp(8));
        wakeChip.setOnClickListener(v -> setDimMode(false));
        FrameLayout.LayoutParams wcLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        wcLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        wcLp.topMargin = dp(42);
        dimContainer.addView(wakeChip, wcLp);

        dimOverlay = dimContainer;
        fullRoot.addView(dimOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void collapseToMini() {
        if (!showing || minimized || wm == null) return;
        hideKeyboardNow();
        setDimMode(false);
        if (sensorManager != null) {
            try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
        }
        if (fullRoot != null) fullRoot.setVisibility(View.GONE);

        if (miniPill == null) {
            miniParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            miniParams.gravity = Gravity.TOP | Gravity.END;
            miniParams.x = dp(12);
            miniParams.y = dp(90);

            miniPill = new LinearLayout(ctx);
            miniPill.setOrientation(LinearLayout.HORIZONTAL);
            miniPill.setGravity(Gravity.CENTER_VERTICAL);
            miniPill.setBackground(roundRect("#064E3B", "#10B981", 20, 2));
            miniPill.setPadding(dp(12), dp(8), dp(12), dp(8));

            ImageView bolt = makeIconView(R.drawable.novatv_ic_bolt, "#34D399", 18);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(18), dp(18));
            bLp.setMarginEnd(dp(5));
            miniPill.addView(bolt, bLp);

            TextView lbl = new TextView(ctx);
            lbl.setText("تاتش باد");
            lbl.setTextColor(Color.parseColor("#ECFDF5"));
            lbl.setTextSize(12);
            lbl.setTypeface(Typeface.DEFAULT_BOLD);
            miniPill.addView(lbl);

            miniPill.setOnTouchListener(new View.OnTouchListener() {
                private int initX, initY;
                private float touchX, touchY;
                private boolean dragged;
                @Override public boolean onTouch(View v, MotionEvent ev) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN) {
                        initX = miniParams.x; initY = miniParams.y;
                        touchX = ev.getRawX(); touchY = ev.getRawY();
                        dragged = false;
                        return true;
                    } else if (act == MotionEvent.ACTION_MOVE) {
                        float dx = ev.getRawX() - touchX, dy = ev.getRawY() - touchY;
                        if (Math.hypot(dx, dy) > dp(6)) dragged = true;
                        if (dragged) {
                            miniParams.x = initX - Math.round(dx);
                            miniParams.y = initY + Math.round(dy);
                            try { wm.updateViewLayout(miniPill, miniParams); } catch (Exception ignored) {}
                        }
                        return true;
                    } else if (act == MotionEvent.ACTION_UP) {
                        if (!dragged) expandFromMini();
                        return true;
                    }
                    return false;
                }
            });
            try { wm.addView(miniPill, miniParams); } catch (Exception ignored) {}
        } else {
            miniPill.setVisibility(View.VISIBLE);
        }
        minimized = true;
    }

    private void expandFromMini() {
        if (!showing || !minimized) return;
        if (miniPill != null) miniPill.setVisibility(View.GONE);
        if (fullRoot != null) fullRoot.setVisibility(View.VISIBLE);
        minimized = false;
        reloadPrefs();
    }

    private void setDimMode(boolean enabled) {
        dimMode = enabled;
        if (dimOverlay != null) dimOverlay.setVisibility(enabled ? View.VISIBLE : View.GONE);
        if (fullRoot != null && fullParams != null && wm != null) {
            fullParams.screenBrightness = enabled ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            try { wm.updateViewLayout(fullRoot, fullParams); } catch (Exception ignored) {}
        }
    }

    private void toggleKeyboard() {
        if (kbdFocused) hideKeyboardNow();
        else showKeyboardNow();
    }

    private void showKeyboardNow() {
        if (fullRoot == null || fullParams == null || keyboardBar == null || wm == null) return;
        fullParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        fullParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        try { wm.updateViewLayout(fullRoot, fullParams); } catch (Exception ignored) {}
        kbdFocused = true;
        keyboardBar.showBarAndKeyboard();
    }

    private void hideKeyboardNow() {
        if (keyboardBar != null) keyboardBar.hideBarAndKeyboard();
        if (kbdFocused && fullRoot != null && fullParams != null && wm != null) {
            fullParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            try { wm.updateViewLayout(fullRoot, fullParams); } catch (Exception ignored) {}
        }
        kbdFocused = false;
    }

    private void updateAirMouseListener() {
        if (sensorManager == null) return;
        sensorManager.unregisterListener(this);
        if (showing && !minimized && airMouseEnabled && activeMotionSensor != null) {
            tiltCalibrated = false;
            sensorManager.registerListener(this, activeMotionSensor, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (!showing || minimized || !airMouseEnabled) return;
        if (useGyro && event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            float pitch = event.values[0], yaw = event.values[2];
            if (Math.abs(yaw) < 0.035f) yaw = 0f;
            if (Math.abs(pitch) < 0.035f) pitch = 0f;
            if (yaw == 0f && pitch == 0f) return;
            float gain = 14f * (mouseSpeed / 1.9f);
            ctrl.moveMouseRelative(-yaw * gain, -pitch * gain);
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
            if (dx != 0f || dy != 0f) ctrl.moveMouseRelative(dx, dy);
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private class OverlayTouchpadView extends FrameLayout {
        private float lastX, lastY, downX, downY;
        private long downTime, lastTapTime = 0;
        private float lastTapX = 0, lastTapY = 0;
        private boolean moved, twoFinger = false, maybeTapDrag = false, touchDragging = false;
        private float scrollAccum = 0f;

        OverlayTouchpadView(Context c) {
            super(c);
            setBackground(roundRect("#0F172A", "#10B981", 18, 2));
            TextView hint = new TextView(c);
            hint.setText("وضع 8 أنوية نشط (Termux بالواجهة)\n• إصبع واحد: تحريك / نقرة يسار\n• نقرتان متتاليتان مع سحب: نقل وتكبير النوافذ\n• إصبعان: تمرير / نقرة يمين");
            hint.setTextColor(Color.parseColor("#475569"));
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
            ctrl.setLeftButton(true);
        }

        private void stopDrag() {
            if (touchDragging) {
                touchDragging = false;
                if (!dimMode) setBackground(roundRect("#0F172A", "#10B981", 18, 2));
                ctrl.setLeftButton(false);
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
                        ctrl.sendScroll(0f, -scrollAccum * 2.5f);
                        scrollAccum = 0f; moved = true;
                    }
                } else if (!twoFinger) {
                    float dx = (ev.getX() - lastX) * mouseSpeed;
                    float dy = (ev.getY() - lastY) * mouseSpeed;
                    lastX = ev.getX(); lastY = ev.getY();
                    float threshold = maybeTapDrag ? dp(4) : dp(8);
                    if (!moved) {
                        if (Math.hypot(ev.getX() - downX, ev.getY() - downY) > threshold) {
                            moved = true;
                            if (maybeTapDrag) startDrag();
                        } else if (maybeTapDrag) {
                            return true;
                        }
                    }
                    ctrl.moveMouseRelative(dx, dy);
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (touchDragging) {
                    stopDrag(); lastTapTime = 0;
                } else {
                    long dt = System.currentTimeMillis() - downTime;
                    if (!moved && dt < 280) {
                        if (twoFinger) { ctrl.clickRight(); lastTapTime = 0; }
                        else { ctrl.clickLeft(); lastTapTime = System.currentTimeMillis(); lastTapX = downX; lastTapY = downY; }
                    }
                }
                maybeTapDrag = false; twoFinger = false;
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private ImageView makeIconView(int resId, String tintHex, int sizeDp) {
        ImageView iv = new ImageView(ctx);
        Drawable d = ctx.getDrawable(resId);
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
        FrameLayout box = new FrameLayout(ctx);
        box.setBackground(roundRect(bgHex, "#334155", 10, 1));
        ImageView iv = makeIconView(resId, tintHex, 20);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(20), dp(20));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);
        return box;
    }

    private Button makeSmallBadgeBtn(String text, String bgHex, String fgHex) {
        Button b = new Button(ctx);
        b.setText(text); b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(11); b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bgHex, "#334155", 10, 1));
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setMinWidth(0); b.setMinimumWidth(0);
        return b;
    }

    private Button makeKeycapBtn(String keyLabel, String textColorHex, View.OnClickListener click) {
        Button b = new Button(ctx);
        b.setText(keyLabel); b.setAllCaps(false);
        b.setTextColor(Color.parseColor(textColorHex));
        b.setTextSize(12); b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundRect("#111827", "#334155", 10, 1));
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        b.setOnClickListener(click);
        return b;
    }

    private View makeSmartDirectionBtn(int resId, float dx, float dy, int keyScan) {
        final FrameLayout box = new FrameLayout(ctx);
        box.setBackground(roundRect("#111827", "#1E293B", 14, 1));
        ImageView iv = makeIconView(resId, "#F8FAFC", 28);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(28), dp(28));
        lp.gravity = Gravity.CENTER;
        box.addView(iv, lp);

        final Runnable fireOnce = () -> {
            if (arrowsScrollMode) ctrl.sendScroll(dx * 65f, dy * 65f);
            else ctrl.sendKeyTap(keyScan);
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
                box.setBackground(roundRect("#10B981", "#34D399", 14, 1));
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

    private int dp(int v) { return Math.round(v * ctx.getResources().getDisplayMetrics().density); }
}
