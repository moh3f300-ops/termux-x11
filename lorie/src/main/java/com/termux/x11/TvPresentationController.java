package com.termux.x11;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public class TvPresentationController {
    private final Activity activity;
    private final DisplayManager displayManager;
    private final LorieView lorieView;
    private final ViewGroup originalParent;
    private final ViewGroup.LayoutParams originalParams;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TvPresentation tvPresentation;
    private FrameLayout phonePadOverlay;
    private boolean userForcedPhone = false;
    private boolean isDimmed = false;
    private boolean started = false;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { updateDisplayState(); }
        @Override public void onDisplayRemoved(int displayId) { updateDisplayState(); }
        @Override public void onDisplayChanged(int displayId) { }
    };

    public TvPresentationController(Activity activity, DisplayManager displayManager, LorieView lorieView, ViewGroup originalParent) {
        this.activity = activity;
        this.displayManager = displayManager;
        this.lorieView = lorieView;
        this.originalParent = originalParent;
        this.originalParams = lorieView.getLayoutParams();
    }

    public void start() {
        if (started || displayManager == null) return;
        started = true;
        displayManager.registerDisplayListener(displayListener, mainHandler);
        updateDisplayState();
    }

    public void stop() {
        if (!started) return;
        started = false;
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        detachFromTv(false);
        setDimmed(false);
    }

    public boolean isOnTv() {
        return tvPresentation != null && tvPresentation.isShowing();
    }

    public void updateDisplayState() {
        if (displayManager == null || activity.isFinishing()) return;
        Display[] displays = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        Display tvDisplay = (displays != null && displays.length > 0) ? displays[0] : null;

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
            ViewGroup parent = (ViewGroup) lorieView.getParent();
            if (parent != null) parent.removeView(lorieView);

            tvPresentation = new TvPresentation(activity, tvDisplay, lorieView);
            tvPresentation.show();
            showPhoneTouchpadOverlay(true);
        } catch (Throwable t) {
            detachFromTv(false);
        }
    }

    private void detachFromTv(boolean showReturnToTvButton) {
        if (tvPresentation != null) {
            try {
                tvPresentation.detachLorieView();
                if (tvPresentation.isShowing()) tvPresentation.dismiss();
            } catch (Throwable ignored) { }
            tvPresentation = null;
        }
        removePhoneTouchpadOverlay();

        ViewGroup parent = (ViewGroup) lorieView.getParent();
        if (parent != originalParent) {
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
        phonePadOverlay = new FrameLayout(activity);
        phonePadOverlay.setClickable(false);
        phonePadOverlay.setFocusable(false);

        if (tvActive) {
            phonePadOverlay.setBackgroundColor(Color.parseColor("#0B0D12"));

            TextView hint = new TextView(activity);
            hint.setText("📺 NovaTV X11 — الشاشة تعمل على التلفاز\n\nحرّك إصبعك هنا كلوحة لمس (Touchpad)");
            hint.setTextColor(Color.parseColor("#6E7681"));
            hint.setTextSize(15f);
            hint.setGravity(Gravity.CENTER);
            hint.setClickable(false);
            hint.setFocusable(false);
            FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            phonePadOverlay.addView(hint, hintLp);
        }

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(16, 12, 16, 16);

        if (tvActive) {
            Button btnKb = makeBtn("⌨ كيبورد", "#1F2937");
            btnKb.setOnClickListener(v -> {
                InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
            });

            Button btnDim = makeBtn(isDimmed ? "☀ إضاءة" : "🌙 تعتيم", "#1F2937");
            btnDim.setOnClickListener(v -> {
                setDimmed(!isDimmed);
                btnDim.setText(isDimmed ? "☀ إضاءة" : "🌙 تعتيم");
            });

            Button btnPhone = makeBtn("📱 عرض على الهاتف", "#374151");
            btnPhone.setOnClickListener(v -> {
                userForcedPhone = true;
                setDimmed(false);
                updateDisplayState();
            });

            bar.addView(btnKb);
            bar.addView(btnDim);
            bar.addView(btnPhone);
        } else {
            Button btnTv = makeBtn("📺 إرسال إلى التلفاز", "#0F766E");
            btnTv.setOnClickListener(v -> {
                userForcedPhone = false;
                updateDisplayState();
            });
            bar.addView(btnTv);
        }

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        barLp.bottomMargin = 24;
        phonePadOverlay.addView(bar, barLp);

        originalParent.addView(phonePadOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void removePhoneTouchpadOverlay() {
        if (phonePadOverlay != null) {
            ViewGroup p = (ViewGroup) phonePadOverlay.getParent();
            if (p != null) p.removeView(phonePadOverlay);
            phonePadOverlay = null;
        }
    }

    private Button makeBtn(String label, String hexBg) {
        Button b = new Button(activity);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13f);
        b.setAllCaps(false);
        b.setPadding(28, 12, 28, 12);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(hexBg));
        bg.setCornerRadius(24f);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(8, 0, 8, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void setDimmed(boolean dim) {
        isDimmed = dim;
        Window w = activity.getWindow();
        if (w != null) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.screenBrightness = dim ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            w.setAttributes(lp);
        }
    }

    private static class TvPresentation extends Presentation {
        private final LorieView lorieView;
        private FrameLayout root;

        TvPresentation(Context outerContext, Display display, LorieView lorieView) {
            super(outerContext, display);
            this.lorieView = lorieView;
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            requestWindowFeature(Window.FEATURE_NO_TITLE);
            root = new FrameLayout(getContext());
            root.setBackgroundColor(Color.BLACK);
            setContentView(root);
            ViewGroup p = (ViewGroup) lorieView.getParent();
            if (p != null) p.removeView(lorieView);
            root.addView(lorieView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void detachLorieView() {
            if (root != null && lorieView.getParent() == root) {
                root.removeView(lorieView);
            }
        }
    }
}
