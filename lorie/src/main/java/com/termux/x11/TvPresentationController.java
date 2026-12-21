package com.termux.x11;

import android.app.Presentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.input.InputStub;

import java.nio.charset.StandardCharsets;

public class TvPresentationController implements DisplayManager.DisplayListener {
    private static final String TAG = "NovaTV-X11";
    private static final String PREFS = "novatv_x11_prefs";

    private static final int KEY_ESC = 1;
    private static final int KEY_BACKSPACE = 14;
    private static final int KEY_TAB = 15;
    private static final int KEY_ENTER = 28;
    private static final int KEY_LEFTCTRL = 29;
    private static final int KEY_A = 30;
    private static final int KEY_C = 46;
    private static final int KEY_V = 47;
    private static final int KEY_LEFTALT = 56;
    private static final int KEY_F11 = 87;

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

    private TvPresentation activePresentation;
    private View phonePadOverlay;
    private View cinemaDimOverlay;
    private LinearLayout kbBarContainer;
    private EditText kbEditText;
    private TextView speedBtn;

    private boolean started = false;
    private float mouseSpeed = 2.0f;
    private final float[] speedSteps = new float[] {1.4f, 2.0f, 2.6f, 3.2f};

    // Touchpad state (NovaTV exact gestures + 400ms double-tap-and-drag)
    private float lastX, lastY, downX, downY;
    private long downTime = 0, lastTapTime = 0;
    private boolean moved = false, dragging = false, twoFinger = false;
    private float twoStartY = 0, twoStartX = 0;
    private float scrollAccumX = 0, scrollAccumY = 0;

    // Live-synced keyboard bar state
    private String lastSynced = "";
    private boolean ignoreWatch = false;
    private boolean repeating = false;
    private Runnable repeatTask;

    public TvPresentationController(MainActivity activity, DisplayManager dm, LorieView lorieView, ViewGroup lorieParent) {
        this.activity = activity;
        this.displayManager = dm;
        this.lorieView = lorieView;
        this.lorieParent = lorieParent;
        this.prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.mouseSpeed = prefs.getFloat("mouse_speed", 2.0f);
    }

    public boolean isAttachedToTv() {
        return activePresentation != null;
    }

    public void start() {
        if (started) return;
        started = true;
        enforceX11Preferences();
        displayManager.registerDisplayListener(this, handler);
        checkDisplays();
        handler.postDelayed(this::checkDisplays, 1500);
    }

    public void stop() {
        if (!started) return;
        started = false;
        handler.removeCallbacksAndMessages(null);
        try { displayManager.unregisterDisplayListener(this); } catch (Exception ignored) {}
        detachFromTv();
    }

    private void enforceX11Preferences() {
        try {
            SharedPreferences x11Prefs = activity.getSharedPreferences(
                    activity.getPackageName() + "_preferences", Context.MODE_PRIVATE);
            x11Prefs.edit()
                    .putString("displayResolutionMode", "exact")
                    .putString("displayResolutionExact", "1920x1080")
                    .putBoolean("showAdditionalKbd", false)
                    .putBoolean("additionalKbdVisible", false)
                    .apply();
        } catch (Exception e) {
            Log.w(TAG, "prefs enforce err: " + e.getMessage());
        }
    }

    private void hideTermuxUi() {
        for (int id : TERMUX_UI_IDS) {
            View v = activity.findViewById(id);
            if (v != null) v.setVisibility(View.GONE);
        }
        if (phonePadOverlay != null) {
            phonePadOverlay.bringToFront();
        }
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

    private void attachToTv(Display display) {
        detachFromTv();
        try {
            enforceX11Preferences();
            lorieView.setKeepNativeOnDetach(true);
            lorieView.prepareForPresentation();
            if (lorieView.getParent() instanceof ViewGroup) {
                ((ViewGroup) lorieView.getParent()).removeView(lorieView);
            }
            activePresentation = new TvPresentation(activity, display);
            activePresentation.show();
            showPhoneOverlay();
            hideTermuxUi();
            handler.postDelayed(() -> {
                hideTermuxUi();
                lorieView.sendSurface();
                lorieView.refreshCursorSurface();
            }, 300);
            handler.postDelayed(() -> {
                hideTermuxUi();
                lorieView.refreshCursorSurface();
            }, 1200);
            Toast.makeText(activity, "📺 متصل بالتلفاز (1920×1080): " + display.getName(), Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Log.e(TAG, "attachToTv failed", e);
            Toast.makeText(activity, "خطأ اتصال الشاشة: " + e.getMessage(), Toast.LENGTH_LONG).show();
            restoreLorieToPhone();
        }
    }

    private void detachFromTv() {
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
        TvPresentation(Context outerContext, Display display) { super(outerContext, display); }

        @Override protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            Window w = getWindow();
            if (w != null) {
                w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            }
            FrameLayout root = new FrameLayout(getContext());
            root.setBackgroundColor(Color.BLACK);
            root.setPadding(0, 0, 0, 0);
            root.addView(lorieView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            setContentView(root);
        }
    }

    // ==================== NovaTV Phone Controller UI ====================
    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.getResources().getDisplayMetrics());
    }

    private GradientDrawable pill(int color, int radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private TextView makeBtn(String text, int bg, int fg) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(pill(bg, 10, 0x33FFFFFF));
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        return tv;
    }

    private void showPhoneOverlay() {
        removePhoneOverlay();
        ViewGroup contentRoot = activity.findViewById(android.R.id.content);
        if (contentRoot == null) contentRoot = lorieParent;

        FrameLayout outer = new FrameLayout(activity);
        outer.setBackgroundColor(0xFF0A0D12);
        outer.setClickable(true);
        outer.setFocusable(true);

        LinearLayout mainCol = new LinearLayout(activity);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setPadding(dp(8), dp(28), dp(8), dp(10));

        // 1) Top Bar
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText("📺 NovaTV X11 • 1920×1080");
        title.setTextColor(0xFFE2E8F0);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        speedBtn = makeBtn(String.format("سرعة %.1fx", mouseSpeed), 0xFF1E293B, 0xFF38BDF8);
        speedBtn.setOnClickListener(v -> cycleSpeed());
        LinearLayout.LayoutParams lpSp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpSp.setMargins(dp(4), 0, dp(4), 0);
        topBar.addView(speedBtn, lpSp);

        TextView dimBtn = makeBtn("🌙 تعتيم", 0xFF1E293B, 0xFFFBBF24);
        dimBtn.setOnClickListener(v -> toggleCinemaDim(true));
        topBar.addView(dimBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mainCol.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2) Live-Synced Keyboard Bar (initially hidden)
        kbBarContainer = buildKeyboardBar();
        kbBarContainer.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpKb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpKb.setMargins(0, dp(6), 0, 0);
        mainCol.addView(kbBarContainer, lpKb);

        // 3) Main Dark Touchpad
        FrameLayout pad = new FrameLayout(activity);
        pad.setBackground(pill(0xFF111827, 16, 0xFF1F2937));
        TextView hint = new TextView(activity);
        hint.setText("لوحة اللمس (Touchpad)\n• إصبع واحد: تحريك / نقر يسار\n• نقرتين مع السحب: تحريك النوافذ\n• إصبعين: تمرير / نقر يمين");
        hint.setTextColor(0xFF475569);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hint.setGravity(Gravity.CENTER);
        pad.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        pad.setOnTouchListener(this::handleTouchpadEvent);

        LinearLayout.LayoutParams lpPad = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lpPad.setMargins(0, dp(8), 0, dp(8));
        mainCol.addView(pad, lpPad);

        // 4) Scroll Arrows Row (hold to repeat)
        LinearLayout arrowsRow = new LinearLayout(activity);
        arrowsRow.setOrientation(LinearLayout.HORIZONTAL);
        arrowsRow.setGravity(Gravity.CENTER);
        addHoldScrollBtn(arrowsRow, "◀", -1f, 0f);
        addHoldScrollBtn(arrowsRow, "▲", 0f, -1f);
        addHoldScrollBtn(arrowsRow, "▼", 0f, 1f);
        addHoldScrollBtn(arrowsRow, "▶", 1f, 0f);
        LinearLayout.LayoutParams lpArr = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpArr.setMargins(0, 0, 0, dp(6));
        mainCol.addView(arrowsRow, lpArr);

        // 5) Bottom NovaTV Shortcut Row
        LinearLayout shortcuts = new LinearLayout(activity);
        shortcuts.setOrientation(LinearLayout.HORIZONTAL);
        addShortcutBtn(shortcuts, "⌨ كيبورد", 0xFF0EA5E9, Color.WHITE, this::toggleKeyboardBar);
        addShortcutBtn(shortcuts, "Alt+Tab", 0xFF1E293B, 0xFFE2E8F0, () -> sendCombo(KEY_LEFTALT, KEY_TAB));
        addShortcutBtn(shortcuts, "F11", 0xFF1E293B, 0xFFE2E8F0, () -> sendKeyTap(KEY_F11));
        addShortcutBtn(shortcuts, "Enter", 0xFF1E293B, 0xFFE2E8F0, () -> sendKeyTap(KEY_ENTER));
        addShortcutBtn(shortcuts, "Esc", 0xFF3F1D2B, 0xFFFCA5A5, () -> sendKeyTap(KEY_ESC));
        mainCol.addView(shortcuts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        outer.addView(mainCol, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 6) Cinema Dim Overlay
        FrameLayout dim = new FrameLayout(activity);
        dim.setBackgroundColor(Color.BLACK);
        dim.setVisibility(View.GONE);
        dim.setOnTouchListener(this::handleTouchpadEvent);
        TextView wakeBtn = makeBtn("☀️ إظهار", 0x331E293B, 0x9994A3B8);
        wakeBtn.setOnClickListener(v -> toggleCinemaDim(false));
        FrameLayout.LayoutParams lpWake = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        lpWake.setMargins(0, dp(32), dp(12), 0);
        dim.addView(wakeBtn, lpWake);
        cinemaDimOverlay = dim;
        outer.addView(dim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        phonePadOverlay = outer;
        contentRoot.addView(outer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        outer.bringToFront();
    }

    private void removePhoneOverlay() {
        stopRepeat();
        if (phonePadOverlay != null) {
            if (phonePadOverlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) phonePadOverlay.getParent()).removeView(phonePadOverlay);
            }
            phonePadOverlay = null;
            cinemaDimOverlay = null;
            kbBarContainer = null;
            kbEditText = null;
        }
    }

    private void addShortcutBtn(LinearLayout parent, String label, int bg, int fg, Runnable action) {
        TextView b = makeBtn(label, bg, fg);
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        parent.addView(b, lp);
    }

    private void addHoldScrollBtn(LinearLayout parent, String label, float dx, float dy) {
        TextView b = makeBtn(label, 0xFF172033, 0xFF93C5FD);
        b.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                startRepeat(() -> lorieView.sendMouseWheelEvent(dx * 60f, dy * 60f));
                return true;
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                stopRepeat();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        parent.addView(b, lp);
    }

    private void cycleSpeed() {
        int next = 0;
        for (int i = 0; i < speedSteps.length; i++) {
            if (Math.abs(mouseSpeed - speedSteps[i]) < 0.1f) {
                next = (i + 1) % speedSteps.length;
                break;
            }
        }
        mouseSpeed = speedSteps[next];
        prefs.edit().putFloat("mouse_speed", mouseSpeed).apply();
        if (speedBtn != null) speedBtn.setText(String.format("سرعة %.1fx", mouseSpeed));
    }

    private void toggleCinemaDim(boolean dim) {
        if (cinemaDimOverlay != null) {
            cinemaDimOverlay.setVisibility(dim ? View.VISIBLE : View.GONE);
        }
    }

    // ==================== Touchpad Engine ====================
    private boolean handleTouchpadEvent(View v, MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                downTime = System.currentTimeMillis();
                moved = false;
                twoFinger = false;
                if (downTime - lastTapTime < 400) {
                    dragging = true;
                    lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, true, true);
                } else {
                    dragging = false;
                }
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() == 2) {
                    if (dragging) {
                        lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, false, true);
                        dragging = false;
                    }
                    twoFinger = true;
                    moved = false;
                    twoStartX = (e.getX(0) + e.getX(1)) * 0.5f;
                    twoStartY = (e.getY(0) + e.getY(1)) * 0.5f;
                    scrollAccumX = 0;
                    scrollAccumY = 0;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (twoFinger && e.getPointerCount() >= 2) {
                    float cx = (e.getX(0) + e.getX(1)) * 0.5f;
                    float cy = (e.getY(0) + e.getY(1)) * 0.5f;
                    float dx = cx - twoStartX;
                    float dy = cy - twoStartY;
                    twoStartX = cx;
                    twoStartY = cy;
                    if (Math.abs(dx) > 2 || Math.abs(dy) > 2) moved = true;
                    scrollAccumX += dx;
                    scrollAccumY += dy;
                    if (Math.abs(scrollAccumX) >= 12 || Math.abs(scrollAccumY) >= 12) {
                        lorieView.sendMouseWheelEvent(-scrollAccumX * 2.5f, -scrollAccumY * 2.5f);
                        scrollAccumX = 0;
                        scrollAccumY = 0;
                    }
                    return true;
                }
                if (!twoFinger) {
                    float x = e.getX(), y = e.getY();
                    float dx = (x - lastX) * mouseSpeed;
                    float dy = (y - lastY) * mouseSpeed;
                    lastX = x;
                    lastY = y;
                    if (Math.hypot(x - downX, y - downY) > 10) moved = true;
                    if (Math.abs(dx) > 0.1f || Math.abs(dy) > 0.1f) {
                        lorieView.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
                    }
                }
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                if (twoFinger && !moved && System.currentTimeMillis() - downTime < 350) {
                    lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_RIGHT, true, true);
                    lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_RIGHT, false, true);
                    moved = true;
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, false, true);
                    dragging = false;
                } else if (!twoFinger && !moved && System.currentTimeMillis() - downTime < 300) {
                    lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, true, true);
                    lorieView.sendMouseEvent(0, 0, InputStub.BUTTON_LEFT, false, true);
                    lastTapTime = System.currentTimeMillis();
                }
                twoFinger = false;
                return true;
        }
        return true;
    }

    // ==================== Live-Synced Keyboard Bar ====================
    private LinearLayout buildKeyboardBar() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(pill(0xFF151E2E, 12, 0xFF334155));
        box.setPadding(dp(8), dp(8), dp(8), dp(8));

        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        kbEditText = new EditText(activity);
        kbEditText.setHint("اكتب هنا (عربي / إنجليزي)...");
        kbEditText.setHintTextColor(0xFF64748B);
        kbEditText.setTextColor(Color.WHITE);
        kbEditText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        kbEditText.setSingleLine(true);
        kbEditText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        kbEditText.setImeOptions(EditorInfo.IME_ACTION_SEND);
        kbEditText.setBackground(pill(0xFF0F172A, 8, 0xFF334155));
        kbEditText.setPadding(dp(10), dp(8), dp(10), dp(8));
        kbEditText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (ignoreWatch) return;
                syncDiffToX11(s.toString());
            }
        });
        kbEditText.setOnEditorActionListener((tv, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                sendKeyTap(KEY_ENTER);
                resetKbField();
                return true;
            }
            return false;
        });
        row1.addView(kbEditText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView enterBtn = makeBtn("↵", 0xFF0284C7, Color.WHITE);
        enterBtn.setOnClickListener(v -> { sendKeyTap(KEY_ENTER); resetKbField(); });
        LinearLayout.LayoutParams lpE = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpE.setMargins(dp(6), 0, dp(4), 0);
        row1.addView(enterBtn, lpE);

        TextView closeBtn = makeBtn("✕", 0xFF475569, Color.WHITE);
        closeBtn.setOnClickListener(v -> toggleKeyboardBar());
        row1.addView(closeBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(row1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lpR2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpR2.setMargins(0, dp(6), 0, 0);
        addShortcutBtn(row2, "Ctrl+A", 0xFF1E293B, 0xFFCBD5E1, () -> sendCombo(KEY_LEFTCTRL, KEY_A));
        addShortcutBtn(row2, "Ctrl+C", 0xFF1E293B, 0xFFCBD5E1, () -> sendCombo(KEY_LEFTCTRL, KEY_C));
        addShortcutBtn(row2, "Ctrl+V", 0xFF1E293B, 0xFFCBD5E1, () -> sendCombo(KEY_LEFTCTRL, KEY_V));

        TextView delBtn = makeBtn("⌫ حذف", 0xFF7F1D1D, Color.WHITE);
        delBtn.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                startRepeat(() -> sendKeyTap(KEY_BACKSPACE));
                return true;
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                stopRepeat();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams lpD = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpD.setMargins(dp(3), 0, dp(3), 0);
        row2.addView(delBtn, lpD);

        addShortcutBtn(row2, "حقل جديد", 0xFF1E293B, 0xFF38BDF8, this::resetKbField);
        box.addView(row2, lpR2);
        return box;
    }

    private void syncDiffToX11(String now) {
        int common = 0;
        int minLen = Math.min(lastSynced.length(), now.length());
        while (common < minLen && lastSynced.charAt(common) == now.charAt(common)) common++;
        int deletes = lastSynced.length() - common;
        for (int i = 0; i < deletes; i++) sendKeyTap(KEY_BACKSPACE);
        if (common < now.length()) {
            String added = now.substring(common);
            lorieView.sendTextEvent(added.getBytes(StandardCharsets.UTF_8));
        }
        lastSynced = now;
    }

    private void resetKbField() {
        ignoreWatch = true;
        lastSynced = "";
        if (kbEditText != null) kbEditText.setText("");
        ignoreWatch = false;
    }

    private void toggleKeyboardBar() {
        if (kbBarContainer == null || kbEditText == null) return;
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (kbBarContainer.getVisibility() == View.VISIBLE) {
            kbBarContainer.setVisibility(View.GONE);
            if (imm != null) imm.hideSoftInputFromWindow(kbEditText.getWindowToken(), 0);
        } else {
            resetKbField();
            kbBarContainer.setVisibility(View.VISIBLE);
            kbEditText.requestFocus();
            if (imm != null) imm.showSoftInput(kbEditText, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void sendKeyTap(int scanCode) {
        lorieView.sendKeyEvent(scanCode, 0, true);
        lorieView.sendKeyEvent(scanCode, 0, false);
    }

    private void sendCombo(int modScan, int keyScan) {
        lorieView.sendKeyEvent(modScan, 0, true);
        lorieView.sendKeyEvent(keyScan, 0, true);
        lorieView.sendKeyEvent(keyScan, 0, false);
        lorieView.sendKeyEvent(modScan, 0, false);
    }

    private void startRepeat(Runnable r) {
        stopRepeat();
        repeating = true;
        r.run();
        repeatTask = new Runnable() {
            @Override public void run() {
                if (!repeating) return;
                r.run();
                handler.postDelayed(this, 85);
            }
        };
        handler.postDelayed(repeatTask, 320);
    }

    private void stopRepeat() {
        repeating = false;
        if (repeatTask != null) {
            handler.removeCallbacks(repeatTask);
            repeatTask = null;
        }
    }
}
