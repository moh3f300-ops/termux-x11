package com.termux.x11;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.input.InputStub;

import java.nio.charset.StandardCharsets;

public class TvPresentationController {
    private static final String PREFS_NAME = "novatv_x11_prefs";
    private static final int[] OVERSCAN_STEPS = new int[]{0, 2, 3, 4, 5, 6};
    private static final float[] SPEED_STEPS = new float[]{1.4f, 1.9f, 2.5f, 3.2f};

    private final Activity activity;
    private final DisplayManager displayManager;
    private final LorieView lorieView;
    private final ViewGroup originalParent;
    private final ViewGroup.LayoutParams originalParams;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TvPresentation tvPresentation;
    private View phonePadOverlay;
    private View dimOverlay;
    private X11KeyboardBar keyboardBar;
    private Runnable pendingRelease;

    private boolean userForcedPhone = false;
    private boolean isDimmed = false;
    private boolean started = false;
    private int overscanIdx = 2; // default 3% fit for ALHAFIDH TV
    private int speedIdx = 1;    // default 1.9x

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { updateDisplayState(); }
        @Override public void onDisplayRemoved(int displayId) { updateDisplayState(); }
        @Override public void onDisplayChanged(int displayId) { updateDisplayState(); }
    };

    public TvPresentationController(Activity activity, DisplayManager displayManager, LorieView lorieView, ViewGroup originalParent) {
        this.activity = activity;
        this.displayManager = displayManager;
        this.lorieView = lorieView;
        this.originalParent = originalParent;
        this.originalParams = lorieView.getLayoutParams();
        this.prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.overscanIdx = prefs.getInt("overscan_idx", 2);
        if (overscanIdx < 0 || overscanIdx >= OVERSCAN_STEPS.length) overscanIdx = 2;
        this.speedIdx = prefs.getInt("speed_idx", 1);
        if (speedIdx < 0 || speedIdx >= SPEED_STEPS.length) speedIdx = 1;
    }

    public void start() {
        if (started || displayManager == null) return;
        started = true;
        displayManager.registerDisplayListener(displayListener, mainHandler);
        updateDisplayState();
        mainHandler.postDelayed(this::updateDisplayState, 1500);
    }

    public void stop() {
        if (!started) return;
        started = false;
        cancelPendingRelease();
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        lorieView.setKeepNativeOnDetach(false);
        detachFromTv(false);
        setDimmed(false);
    }

    public boolean isOnTv() {
        return tvPresentation != null && tvPresentation.isShowing();
    }

    private float getMouseSpeed() {
        return SPEED_STEPS[speedIdx];
    }

    private int getOverscanPercent() {
        return OVERSCAN_STEPS[overscanIdx];
    }

    private Display findExternalDisplay() {
        if (displayManager == null) return null;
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

    public void updateDisplayState() {
        if (displayManager == null || activity.isFinishing()) return;
        Display tvDisplay = findExternalDisplay();

        if (tvDisplay != null && !userForcedPhone) {
            if (tvPresentation != null && tvPresentation.getDisplay().getDisplayId() == tvDisplay.getDisplayId() && tvPresentation.isShowing()) {
                return;
            }
            attachToTv(tvDisplay);
        } else {
            detachFromTv(tvDisplay != null);
        }
    }

    private void attachToTv(Display tvDisplay) {
        detachFromTv(false);
        try {
            lorieView.setKeepNativeOnDetach(true);
            ViewGroup parent = (ViewGroup) lorieView.getParent();
            if (parent != null) parent.removeView(lorieView);

            tvPresentation = new TvPresentation(activity, tvDisplay, lorieView, getOverscanPercent());
            tvPresentation.show();
            showPhoneTouchpadOverlay(true);
            Toast.makeText(activity, "📺 متصل بالتلفاز: " + tvDisplay.getName(), Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(activity, "تعذر فتح شاشة التلفاز: " + t.getMessage(), Toast.LENGTH_LONG).show();
            detachFromTv(false);
        }
    }

    private void detachFromTv(boolean showReturnToTvButton) {
        cancelPendingRelease();
        if (keyboardBar != null) keyboardBar.hideBarAndKeyboard();
        if (tvPresentation != null) {
            try {
                lorieView.setKeepNativeOnDetach(true);
                tvPresentation.detachLorieView();
                if (tvPresentation.isShowing()) tvPresentation.dismiss();
            } catch (Throwable ignored) { }
            tvPresentation = null;
        }
        removePhoneTouchpadOverlay();

        ViewGroup parent = (ViewGroup) lorieView.getParent();
        if (parent != originalParent) {
            lorieView.setKeepNativeOnDetach(true);
            if (parent != null) parent.removeView(lorieView);
            originalParent.addView(lorieView, 0, originalParams != null
                    ? originalParams
                    : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        if (showReturnToTvButton) {
            showPhoneTouchpadOverlay(false);
        }
    }

    private void showPhoneTouchpadOverlay(boolean tvActive) {
        removePhoneTouchpadOverlay();

        if (!tvActive) {
            Button btnTv = makePillBtn("📺 إرسال إلى التلفاز", "#0F766E", "#FFFFFF");
            btnTv.setOnClickListener(v -> {
                userForcedPhone = false;
                updateDisplayState();
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(24);
            phonePadOverlay = btnTv;
            originalParent.addView(phonePadOverlay, lp);
            return;
        }

        FrameLayout outer = new FrameLayout(activity);
        outer.setBackgroundColor(Color.parseColor("#090E1A"));
        outer.setClickable(true);
        outer.setFocusable(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(10), dp(10), dp(10));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        outer.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. Top Control Bar (Status + Overscan Fit + Speed + Dim + Phone)
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(roundRect("#111827", "#1E293B", 14, 1));
        topBar.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        tbLp.bottomMargin = dp(8);
        root.addView(topBar, tbLp);

        TextView title = new TextView(activity);
        title.setText("📺 NovaTV X11");
        title.setTextColor(Color.parseColor("#34D399"));
        title.setTextSize(13f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button btnFit = makeSmallBtn("حواف " + getOverscanPercent() + "%", "#1E293B", "#38BDF8");
        btnFit.setOnClickListener(v -> {
            overscanIdx = (overscanIdx + 1) % OVERSCAN_STEPS.length;
            prefs.edit().putInt("overscan_idx", overscanIdx).apply();
            btnFit.setText("حواف " + getOverscanPercent() + "%");
            if (tvPresentation != null) tvPresentation.applyOverscan(getOverscanPercent());
        });
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        fLp.setMarginEnd(dp(5));
        topBar.addView(btnFit, fLp);

        final Button btnSpd = makeSmallBtn(String.format("%.1fx", getMouseSpeed()), "#1E293B", "#FBBF24");
        btnSpd.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % SPEED_STEPS.length;
            prefs.edit().putInt("speed_idx", speedIdx).apply();
            btnSpd.setText(String.format("%.1fx", getMouseSpeed()));
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        sLp.setMarginEnd(dp(5));
        topBar.addView(btnSpd, sLp);

        Button btnDim = makeSmallBtn("🌙", "#1E293B", "#E2E8F0");
        btnDim.setOnClickListener(v -> setDimmed(true));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(36), dp(34));
        dLp.setMarginEnd(dp(5));
        topBar.addView(btnDim, dLp);

        Button btnPhone = makeSmallBtn("📱", "#374151", "#F8FAFC");
        btnPhone.setOnClickListener(v -> {
            userForcedPhone = true;
            setDimmed(false);
            updateDisplayState();
        });
        topBar.addView(btnPhone, new LinearLayout.LayoutParams(dp(36), dp(34)));

        // 2. Shortcut Row: Keyboard + Alt+Tab | F11 | Enter | Esc
        LinearLayout toolRow = new LinearLayout(activity);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        trLp.bottomMargin = dp(8);
        root.addView(toolRow, trLp);

        toolRow.addView(makeKeycapBtn("⌨", "#38BDF8", v -> {
            if (keyboardBar != null) {
                if (keyboardBar.isBarVisible()) keyboardBar.hideBarAndKeyboard();
                else keyboardBar.showBarAndKeyboard();
            }
        }), weightLp(0.95f, 5));

        toolRow.addView(makeKeycapBtn("Alt+Tab", "#A78BFA", v -> sendAltTab()), weightLp(1.25f, 5));
        toolRow.addView(makeKeycapBtn("F11", "#FBBF24", v -> tapKey(KeyEvent.KEYCODE_F11)), weightLp(0.85f, 5));
        toolRow.addView(makeKeycapBtn("Enter", "#60A5FA", v -> tapKey(KeyEvent.KEYCODE_ENTER)), weightLp(1.05f, 5));
        toolRow.addView(makeKeycapBtn("Esc", "#F87171", v -> tapKey(KeyEvent.KEYCODE_ESCAPE)), weightLp(0.85f, 0));

        // 3. Live-Synced Keyboard Bar (Arabic & English)
        keyboardBar = new X11KeyboardBar(activity);
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kbLp.bottomMargin = dp(8);
        root.addView(keyboardBar, kbLp);

        // 4. Full NovaTV Trackpad Area
        NovaX11Touchpad pad = new NovaX11Touchpad(activity, true);
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        padLp.bottomMargin = dp(8);
        root.addView(pad, padLp);

        // 5. Bottom 4 Smart Scroll Arrows (Left | Up | Down | Right)
        LinearLayout arrowRow = new LinearLayout(activity);
        arrowRow.setOrientation(LinearLayout.HORIZONTAL);
        arrowRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        root.addView(arrowRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        arrowRow.addView(makeScrollArrowBtn("◀", -75f, 0f), weightLp(1f, 6));
        arrowRow.addView(makeScrollArrowBtn("▲", 0f, -75f), weightLp(1f, 6));
        arrowRow.addView(makeScrollArrowBtn("▼", 0f, 75f), weightLp(1f, 6));
        arrowRow.addView(makeScrollArrowBtn("▶", 75f, 0f), weightLp(1f, 0));

        // 6. Cinema Dim Black Overlay (blind Trackpad active at 1% brightness)
        FrameLayout dimContainer = new FrameLayout(activity);
        dimContainer.setBackgroundColor(Color.parseColor("#FA000000"));
        dimContainer.setVisibility(isDimmed ? View.VISIBLE : View.GONE);
        dimContainer.addView(new NovaX11Touchpad(activity, false), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView wakeChip = new TextView(activity);
        wakeChip.setText("وضع التعتيم نشط  •  اضغط هنا لإظهار الواجهة");
        wakeChip.setTextColor(Color.parseColor("#64748B"));
        wakeChip.setTextSize(12f);
        wakeChip.setBackground(roundRect("#111827", "#1E293B", 16, 1));
        wakeChip.setPadding(dp(14), dp(8), dp(14), dp(8));
        wakeChip.setOnClickListener(v -> setDimmed(false));
        FrameLayout.LayoutParams wcLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        wcLp.topMargin = dp(24);
        dimContainer.addView(wakeChip, wcLp);

        dimOverlay = dimContainer;
        outer.addView(dimOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        phonePadOverlay = outer;
        originalParent.addView(phonePadOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void removePhoneTouchpadOverlay() {
        if (phonePadOverlay != null) {
            ViewGroup p = (ViewGroup) phonePadOverlay.getParent();
            if (p != null) p.removeView(phonePadOverlay);
            phonePadOverlay = null;
            dimOverlay = null;
            keyboardBar = null;
        }
    }

    private void setDimmed(boolean dim) {
        isDimmed = dim;
        if (dimOverlay != null) dimOverlay.setVisibility(dim ? View.VISIBLE : View.GONE);
        Window w = activity.getWindow();
        if (w != null) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.screenBrightness = dim ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            w.setAttributes(lp);
        }
    }

    // --- Direct X11 Input Helpers (calls LorieView / InputStub natively!) ---
    private void cancelPendingRelease() {
        if (pendingRelease != null) {
            mainHandler.removeCallbacks(pendingRelease);
            pendingRelease = null;
        }
    }

    private void moveMouseRelative(float dx, float dy) {
        lorieView.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
    }

    private void clickMouse(int button) {
        cancelPendingRelease();
        lorieView.sendMouseEvent(0, 0, button, true, true);
        pendingRelease = () -> {
            pendingRelease = null;
            lorieView.sendMouseEvent(0, 0, button, false, true);
        };
        mainHandler.postDelayed(pendingRelease, 35);
    }

    private void tapKey(int keyCode) {
        lorieView.sendKeyEvent(0, keyCode, true);
        mainHandler.postDelayed(() -> lorieView.sendKeyEvent(0, keyCode, false), 30);
    }

    private void sendKeyCombo(int modKeyCode, int keyCode) {
        lorieView.sendKeyEvent(0, modKeyCode, true);
        mainHandler.postDelayed(() -> lorieView.sendKeyEvent(0, keyCode, true), 25);
        mainHandler.postDelayed(() -> lorieView.sendKeyEvent(0, keyCode, false), 65);
        mainHandler.postDelayed(() -> lorieView.sendKeyEvent(0, modKeyCode, false), 95);
    }

    private void sendAltTab() {
        sendKeyCombo(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_TAB);
    }

    // --- NovaTV-style Trackpad (1-finger move/click, double-tap-drag, 2-finger scroll/right-click) ---
    private class NovaX11Touchpad extends FrameLayout {
        private final boolean showVisuals;
        private float lastX, lastY, downX, downY;
        private long downTime;
        private long lastTapTime = 0;
        private float lastTapX = 0, lastTapY = 0;
        private boolean moved = false;
        private boolean twoFinger = false;
        private boolean maybeTapDrag = false;
        private boolean touchDragging = false;

        NovaX11Touchpad(Context ctx, boolean showVisuals) {
            super(ctx);
            this.showVisuals = showVisuals;
            if (showVisuals) {
                setBackground(roundRect("#0F172A", "#1E293B", 18, 2));
                TextView hint = new TextView(ctx);
                hint.setText("لوحة اللمس — NovaTV X11 (60fps)\n• إصبع واحد: تحريك / نقرة يسار\n• نقرتان مع سحب: نقل وتكبير النوافذ\n• إصبعان: تمرير (Scroll) / نقرة يمين");
                hint.setTextColor(Color.parseColor("#475569"));
                hint.setTextSize(13f);
                hint.setGravity(Gravity.CENTER);
                addView(hint, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }

        private void startDrag() {
            cancelPendingRelease();
            touchDragging = true;
            moved = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (showVisuals) setBackground(roundRect("#0F172A", "#38BDF8", 18, 3));
            lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, true, true);
        }

        private void stopDrag() {
            if (touchDragging) {
                touchDragging = false;
                if (showVisuals) setBackground(roundRect("#0F172A", "#1E293B", 18, 2));
                lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, false, true);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            int count = ev.getPointerCount();

            if (action == MotionEvent.ACTION_DOWN) {
                lastX = downX = ev.getX();
                lastY = downY = ev.getY();
                downTime = System.currentTimeMillis();
                moved = false;
                twoFinger = false;
                touchDragging = false;
                maybeTapDrag = (downTime - lastTapTime) < 400
                        && Math.hypot(downX - lastTapX, downY - lastTapY) < dp(60);
                return true;
            } else if (action == MotionEvent.ACTION_POINTER_DOWN && count == 2) {
                stopDrag();
                maybeTapDrag = false;
                twoFinger = true;
                lastX = (ev.getX(0) + ev.getX(1)) / 2f;
                lastY = (ev.getY(0) + ev.getY(1)) / 2f;
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (twoFinger && count >= 2) {
                    float nx = (ev.getX(0) + ev.getX(1)) / 2f;
                    float ny = (ev.getY(0) + ev.getY(1)) / 2f;
                    float sx = (lastX - nx) * 1.4f;
                    float sy = (lastY - ny) * 1.4f;
                    lastX = nx;
                    lastY = ny;
                    if (Math.abs(sx) > 1.5f || Math.abs(sy) > 1.5f) {
                        lorieView.sendMouseWheelEvent(sx, sy);
                        moved = true;
                    }
                } else if (!twoFinger) {
                    float spd = getMouseSpeed();
                    float dx = (ev.getX() - lastX) * spd;
                    float dy = (ev.getY() - lastY) * spd;
                    lastX = ev.getX();
                    lastY = ev.getY();
                    float threshold = maybeTapDrag ? dp(4) : dp(7);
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
                if (touchDragging) {
                    stopDrag();
                    lastTapTime = 0;
                } else {
                    long dt = System.currentTimeMillis() - downTime;
                    if (!moved && dt < 280) {
                        if (twoFinger) {
                            clickMouse(InputStub.BUTTON_RIGHT);
                            lastTapTime = 0;
                        } else {
                            clickMouse(InputStub.BUTTON_LEFT);
                            lastTapTime = System.currentTimeMillis();
                            lastTapX = downX;
                            lastTapY = downY;
                        }
                    }
                }
                maybeTapDrag = false;
                twoFinger = false;
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    // --- Live-Synced Keyboard Bar (same Diff-Sync engine as NovaTV v2.6!) ---
    private class X11KeyboardBar extends LinearLayout {
        private final SyncEditText inputField;
        private String lastSyncedText = "";
        private boolean ignoreChanges = false;

        X11KeyboardBar(Context ctx) {
            super(ctx);
            setOrientation(VERTICAL);
            setBackground(roundRect("#0F172A", "#38BDF8", 12, 1));
            setPadding(dp(8), dp(6), dp(8), dp(6));
            setVisibility(GONE);

            LinearLayout inputRow = new LinearLayout(ctx);
            inputRow.setOrientation(HORIZONTAL);
            inputRow.setGravity(Gravity.CENTER_VERTICAL);
            inputRow.setLayoutDirection(LAYOUT_DIRECTION_RTL);
            LinearLayout.LayoutParams irLp = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            irLp.bottomMargin = dp(6);
            addView(inputRow, irLp);

            inputField = new SyncEditText(ctx);
            inputField.setHint("اكتب هنا (متطابق مع لينكس)...");
            inputField.setHintTextColor(Color.parseColor("#64748B"));
            inputField.setTextColor(Color.parseColor("#F8FAFC"));
            inputField.setTextSize(14f);
            inputField.setSingleLine(true);
            inputField.setBackground(roundRect("#090E1A", "#334155", 10, 1));
            inputField.setPadding(dp(10), dp(8), dp(10), dp(8));
            inputField.setInputType(InputType.TYPE_CLASS_TEXT);
            inputField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);

            inputField.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    if (!ignoreChanges) syncTextToX11(s.toString());
                }
            });
            inputField.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    tapKey(KeyEvent.KEYCODE_ENTER);
                    resetLocalOnly();
                    return true;
                }
                return false;
            });

            LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            etLp.setMarginEnd(dp(6));
            inputRow.addView(inputField, etLp);

            Button enterBtn = makeSmallBtn("↵", "#2563EB", "#FFFFFF");
            enterBtn.setOnClickListener(v -> { tapKey(KeyEvent.KEYCODE_ENTER); resetLocalOnly(); });
            LinearLayout.LayoutParams enLp = new LinearLayout.LayoutParams(dp(42), dp(38));
            enLp.setMarginEnd(dp(5));
            inputRow.addView(enterBtn, enLp);

            Button closeBtn = makeSmallBtn("✕", "#7F1D1D", "#FCA5A5");
            closeBtn.setOnClickListener(v -> hideBarAndKeyboard());
            inputRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));

            LinearLayout quickRow = new LinearLayout(ctx);
            quickRow.setOrientation(HORIZONTAL);
            quickRow.setLayoutDirection(LAYOUT_DIRECTION_LTR);
            addView(quickRow, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(32)));

            quickRow.addView(makeKeycapBtn("Ctrl+A", "#38BDF8", v -> { sendKeyCombo(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_A); resetLocalOnly(); }), weightLp(1f, 4));
            quickRow.addView(makeKeycapBtn("Ctrl+C", "#A78BFA", v -> sendKeyCombo(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_C)), weightLp(1f, 4));
            quickRow.addView(makeKeycapBtn("Ctrl+V", "#34D399", v -> { sendKeyCombo(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_V); resetLocalOnly(); }), weightLp(1f, 4));

            final Button bkspBtn = makeKeycapBtn("⌫ حذف", "#F87171", null);
            final Runnable repeatDel = new Runnable() {
                @Override public void run() {
                    fireDirectBackspace();
                    mainHandler.postDelayed(this, 75);
                }
            };
            bkspBtn.setOnTouchListener((v, ev) -> {
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    fireDirectBackspace();
                    mainHandler.removeCallbacks(repeatDel);
                    mainHandler.postDelayed(repeatDel, 280);
                    return true;
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    mainHandler.removeCallbacks(repeatDel);
                    return true;
                }
                return false;
            });
            quickRow.addView(bkspBtn, weightLp(1.1f, 4));
            quickRow.addView(makeKeycapBtn("حقل جديد", "#FBBF24", v -> resetLocalOnly()), weightLp(1.15f, 0));
        }

        boolean isBarVisible() { return getVisibility() == VISIBLE; }

        void showBarAndKeyboard() {
            resetLocalOnly();
            setVisibility(VISIBLE);
            inputField.requestFocus();
            mainHandler.postDelayed(() -> {
                if (!isBarVisible()) return;
                inputField.requestFocus();
                InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT);
            }, 70);
        }

        void hideBarAndKeyboard() {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(inputField.getWindowToken(), 0);
            inputField.clearFocus();
            resetLocalOnly();
            setVisibility(GONE);
        }

        void resetLocalOnly() {
            ignoreChanges = true;
            lastSyncedText = "";
            inputField.setText("");
            ignoreChanges = false;
        }

        private void fireDirectBackspace() {
            Editable ed = inputField.getText();
            if (ed != null && ed.length() > 0) ed.delete(ed.length() - 1, ed.length());
            else tapKey(KeyEvent.KEYCODE_DEL);
        }

        private void syncTextToX11(String newText) {
            if (newText.equals(lastSyncedText)) return;
            int oldLen = lastSyncedText.length();
            int newLen = newText.length();
            int common = 0;
            while (common < oldLen && common < newLen) {
                int cpOld = lastSyncedText.codePointAt(common);
                int cpNew = newText.codePointAt(common);
                if (cpOld != cpNew) break;
                common += Character.charCount(cpOld);
            }
            int backspaces = lastSyncedText.codePointCount(common, oldLen);
            String added = newText.substring(common);
            lastSyncedText = newText;

            for (int i = 0; i < backspaces; i++) {
                lorieView.sendKeyEvent(0, KeyEvent.KEYCODE_DEL, true);
                lorieView.sendKeyEvent(0, KeyEvent.KEYCODE_DEL, false);
            }
            if (!added.isEmpty()) {
                lorieView.sendTextEvent(added.getBytes(StandardCharsets.UTF_8));
            }
        }

        private class SyncEditText extends EditText {
            SyncEditText(Context c) { super(c); }
            @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
                InputConnection base = super.onCreateInputConnection(outAttrs);
                if (base == null) return null;
                return new InputConnectionWrapper(base, true) {
                    @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                        if (beforeLength > 0 && afterLength == 0 && getText().length() == 0) {
                            for (int i = 0; i < beforeLength; i++) tapKey(KeyEvent.KEYCODE_DEL);
                            return true;
                        }
                        return super.deleteSurroundingText(beforeLength, afterLength);
                    }
                    @Override public boolean sendKeyEvent(KeyEvent event) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_DEL && getText().length() == 0) {
                            tapKey(KeyEvent.KEYCODE_DEL);
                            return true;
                        }
                        return super.sendKeyEvent(event);
                    }
                };
            }
        }
    }

    // --- UI Helpers ---
    private View makeScrollArrowBtn(String label, final float dx, final float dy) {
        final Button b = new Button(activity);
        b.setText(label);
        b.setTextColor(Color.parseColor("#F8FAFC"));
        b.setTextSize(18f);
        b.setBackground(roundRect("#111827", "#1E293B", 14, 1));
        final Runnable repeatTask = new Runnable() {
            @Override public void run() {
                lorieView.sendMouseWheelEvent(dx, dy);
                mainHandler.postDelayed(this, 85);
            }
        };
        b.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                b.setBackground(roundRect("#2563EB", "#60A5FA", 14, 1));
                lorieView.sendMouseWheelEvent(dx, dy);
                mainHandler.removeCallbacks(repeatTask);
                mainHandler.postDelayed(repeatTask, 240);
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                b.setBackground(roundRect("#111827", "#1E293B", 14, 1));
                mainHandler.removeCallbacks(repeatTask);
                return true;
            }
            return false;
        });
        return b;
    }

    private Button makeKeycapBtn(String label, String fgHex, View.OnClickListener click) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(12f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundRect("#111827", "#334155", 10, 1));
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private Button makeSmallBtn(String text, String bgHex, String fgHex) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(11f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bgHex, "#334155", 10, 1));
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    private Button makePillBtn(String text, String bgHex, String fgHex) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(13f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bgHex, "#34D399", 24, 1));
        b.setPadding(dp(22), dp(10), dp(22), dp(10));
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float w, int marginEndDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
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

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    // --- TV Presentation with Adjustable Overscan Padding for ALHAFIDH TV ---
    private static class TvPresentation extends Presentation {
        private final Display tvDisplay;
        private final LorieView lorieView;
        private int overscanPercent;
        private FrameLayout root;

        TvPresentation(Context outerContext, Display display, LorieView lorieView, int overscanPercent) {
            super(outerContext, display);
            this.tvDisplay = display;
            this.lorieView = lorieView;
            this.overscanPercent = overscanPercent;
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            requestWindowFeature(Window.FEATURE_NO_TITLE);
            if (getWindow() != null) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN);
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            root = new FrameLayout(getContext());
            root.setBackgroundColor(Color.BLACK);
            setContentView(root);
            ViewGroup p = (ViewGroup) lorieView.getParent();
            if (p != null) p.removeView(lorieView);
            root.addView(lorieView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyOverscan(overscanPercent);
        }

        void applyOverscan(int percent) {
            this.overscanPercent = percent;
            if (root == null) return;
            DisplayMetrics dm = new DisplayMetrics();
            tvDisplay.getRealMetrics(dm);
            int padX = (dm.widthPixels * percent) / 100;
            int padY = (dm.heightPixels * percent) / 100;
            root.setPadding(padX, padY, padX, padY);
            root.requestLayout();
            lorieView.requestLayout();
            lorieView.postDelayed(lorieView::sendSurface, 100);
        }

        void detachLorieView() {
            if (root != null && lorieView.getParent() == root) {
                root.removeView(lorieView);
            }
        }
    }
}
