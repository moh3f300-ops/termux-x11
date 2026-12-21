package com.termux.x11;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Exact 1:1 port of NovaTV 16:9 LinuxKeyboardBar wired directly to Termux:X11 LorieView.
 */
public class NovaKeyboardBar extends LinearLayout {

    public interface HostCallback {
        void sendKeyTap(int scanCode);
        void sendKeyCombo(int modScan, int keyScan);
        void sendTextDelta(int backspaces, String added);
        void onRequestCloseKeyboard();
    }

    public static final int KEY_ESC = 1;
    public static final int KEY_BACKSPACE = 14;
    public static final int KEY_TAB = 15;
    public static final int KEY_ENTER = 28;
    public static final int KEY_LEFTCTRL = 29;
    public static final int KEY_A = 30;
    public static final int KEY_C = 46;
    public static final int KEY_V = 47;
    public static final int KEY_UP = 103;
    public static final int KEY_LEFT = 105;
    public static final int KEY_RIGHT = 106;
    public static final int KEY_DOWN = 108;

    private final Context ctx;
    private final HostCallback host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SyncEditText inputField;

    private String lastSyncedText = "";
    private boolean ignoreChanges = false;

    public NovaKeyboardBar(Context context, HostCallback hostCallback) {
        super(context);
        this.ctx = context;
        this.host = hostCallback;

        setOrientation(VERTICAL);
        setBackground(roundRect("#0F172A", "#38BDF8", 12, 1));
        setPadding(dp(8), dp(6), dp(8), dp(6));
        setVisibility(GONE);

        // Row 1: Visible Live-Synced Input Field + Send/Enter + Close
        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setLayoutDirection(LAYOUT_DIRECTION_RTL);
        LinearLayout.LayoutParams irLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        irLp.bottomMargin = dp(6);
        addView(inputRow, irLp);

        inputField = new SyncEditText(ctx);
        inputField.setHint("اكتب هنا للبحث أو الكتابة (متطابق مع لينكس)...");
        inputField.setHintTextColor(Color.parseColor("#64748B"));
        inputField.setTextColor(Color.parseColor("#F8FAFC"));
        inputField.setTextSize(14);
        inputField.setSingleLine(true);
        inputField.setBackground(roundRect("#090E1A", "#334155", 10, 1));
        inputField.setPadding(dp(10), dp(8), dp(10), dp(8));
        inputField.setInputType(InputType.TYPE_CLASS_TEXT);
        inputField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);

        inputField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (ignoreChanges) return;
                syncTextToLinux(s.toString());
            }
        });

        inputField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submitEnterAndReset();
                return true;
            }
            return false;
        });

        inputField.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (host != null) host.onRequestCloseKeyboard();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_ENTER) { submitEnterAndReset(); return true; }
                if (keyCode == KeyEvent.KEYCODE_TAB) { sendTap(KEY_TAB); resetLocalOnly(); return true; }
                if (keyCode == KeyEvent.KEYCODE_ESCAPE) { sendTap(KEY_ESC); return true; }
                if (keyCode == KeyEvent.KEYCODE_DEL && inputField.getText().length() == 0) {
                    sendTap(KEY_BACKSPACE);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { sendTap(KEY_UP); return true; }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { sendTap(KEY_DOWN); return true; }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { sendTap(KEY_LEFT); return true; }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { sendTap(KEY_RIGHT); return true; }
            }
            return false;
        });

        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        etLp.setMarginEnd(dp(6));
        inputRow.addView(inputField, etLp);

        Button enterBtn = makeChipBtn("↵", "#2563EB", "#FFFFFF");
        enterBtn.setTextSize(15);
        enterBtn.setOnClickListener(v -> submitEnterAndReset());
        LinearLayout.LayoutParams enLp = new LinearLayout.LayoutParams(dp(42), dp(38));
        enLp.setMarginEnd(dp(5));
        inputRow.addView(enterBtn, enLp);

        Button closeBtn = makeChipBtn("✕", "#7F1D1D", "#FCA5A5");
        closeBtn.setOnClickListener(v -> {
            if (host != null) host.onRequestCloseKeyboard();
        });
        inputRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));

        // Row 2: Quick Linux Editing Keys
        LinearLayout quickRow = new LinearLayout(ctx);
        quickRow.setOrientation(HORIZONTAL);
        quickRow.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        addView(quickRow, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(32)));

        quickRow.addView(makeQuickBtn("Ctrl+A", "#38BDF8", v -> {
            sendCombo(KEY_LEFTCTRL, KEY_A);
            resetLocalOnly();
        }), weightLp(1f, 4));

        quickRow.addView(makeQuickBtn("Ctrl+C", "#A78BFA", v -> sendCombo(KEY_LEFTCTRL, KEY_C)), weightLp(1f, 4));

        quickRow.addView(makeQuickBtn("Ctrl+V", "#34D399", v -> {
            sendCombo(KEY_LEFTCTRL, KEY_V);
            resetLocalOnly();
        }), weightLp(1f, 4));

        final Button bkspBtn = makeQuickBtn("⌫ حذف", "#F87171", null);
        final Runnable repeatDel = new Runnable() {
            @Override public void run() {
                fireDirectBackspace();
                handler.postDelayed(this, 75);
            }
        };
        bkspBtn.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                bkspBtn.setBackground(roundRect("#7F1D1D", "#F87171", 8, 1));
                fireDirectBackspace();
                handler.removeCallbacks(repeatDel);
                handler.postDelayed(repeatDel, 280);
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                bkspBtn.setBackground(roundRect("#111827", "#334155", 8, 1));
                handler.removeCallbacks(repeatDel);
                return true;
            }
            return false;
        });
        quickRow.addView(bkspBtn, weightLp(1.1f, 4));

        quickRow.addView(makeQuickBtn("حقل جديد", "#FBBF24", v -> resetLocalOnly()), weightLp(1.15f, 0));
    }

    public boolean isBarVisible() { return getVisibility() == VISIBLE; }

    public void showBarAndKeyboard() {
        resetLocalOnly();
        setVisibility(VISIBLE);
        inputField.requestFocus();
        handler.postDelayed(() -> {
            if (!isBarVisible()) return;
            inputField.requestFocus();
            InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT);
        }, 70);
    }

    public void hideBarAndKeyboard() {
        InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(inputField.getWindowToken(), 0);
        inputField.clearFocus();
        resetLocalOnly();
        setVisibility(GONE);
    }

    public void resetLocalOnly() {
        ignoreChanges = true;
        lastSyncedText = "";
        inputField.setText("");
        ignoreChanges = false;
    }

    private void submitEnterAndReset() {
        sendTap(KEY_ENTER);
        resetLocalOnly();
    }

    private void fireDirectBackspace() {
        Editable ed = inputField.getText();
        if (ed != null && ed.length() > 0) {
            ed.delete(ed.length() - 1, ed.length());
        } else {
            sendTap(KEY_BACKSPACE);
        }
    }

    private void syncTextToLinux(String newText) {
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
        if (host != null && (backspaces > 0 || added.length() > 0)) {
            host.sendTextDelta(backspaces, added);
        }
    }

    private void sendTap(int scan) { if (host != null) host.sendKeyTap(scan); }
    private void sendCombo(int m, int k) { if (host != null) host.sendKeyCombo(m, k); }

    private class SyncEditText extends EditText {
        SyncEditText(Context c) { super(c); }
        @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
            InputConnection base = super.onCreateInputConnection(outAttrs);
            if (base == null) return null;
            return new InputConnectionWrapper(base, true) {
                @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                    if (beforeLength > 0 && afterLength == 0 && getText().length() == 0) {
                        if (host != null) host.sendTextDelta(beforeLength, "");
                        return true;
                    }
                    return super.deleteSurroundingText(beforeLength, afterLength);
                }
                @Override public boolean sendKeyEvent(KeyEvent event) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN
                            && event.getKeyCode() == KeyEvent.KEYCODE_DEL
                            && getText().length() == 0) {
                        sendTap(KEY_BACKSPACE);
                        return true;
                    }
                    return super.sendKeyEvent(event);
                }
            };
        }
    }

    private Button makeChipBtn(String text, String bgHex, String fgHex) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bgHex, "#334155", 9, 1));
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        return b;
    }

    private Button makeQuickBtn(String label, String fgHex, OnClickListener click) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(11);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundRect("#111827", "#334155", 8, 1));
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float w, int marginEndDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, w);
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
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
