package org.claudetorrent;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Small view builders shared by the screens, so every screen uses the same type, spacing and colours. */
final class Ui {
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    static TextView text(Context c, CharSequence s, float sp, int colour) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(colour);
        t.setTypeface(Tokens.sans(400));
        t.setIncludeFontPadding(false);
        t.setDefaultFocusHighlightEnabled(false);
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    static TextView serif(Context c, CharSequence s, float sp, int colour) {
        TextView t = text(c, s, sp, colour);
        t.setTypeface(Tokens.serif(c, 380, sp));
        t.setLetterSpacing(-0.01f);
        return t;
    }

    /** A small capital label above a group. */
    static TextView label(Context c, String s) {
        TextView t = text(c, s.toUpperCase(java.util.Locale.UK), 11, Tokens.MUTED);
        t.setTypeface(Tokens.sans(500));
        t.setLetterSpacing(0.08f);
        t.setPadding(Tokens.dp(8), Tokens.dp(18), Tokens.dp(8), Tokens.dp(8));
        return t;
    }

    static TextView button(Context c, String s, boolean primary, View.OnClickListener l) {
        TextView t = text(c, s, 16, primary ? Tokens.ON_CLAY : Tokens.TEXT);
        t.setTypeface(Tokens.sans(500));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(Tokens.dp(16), 0, Tokens.dp(16), 0);
        t.setBackground(primary ? Tokens.pressable(Tokens.CLAY, Tokens.CLAY_PRESSED, 14, 0)
                : Tokens.pressable(Tokens.CARD, Tokens.ELEVATED, 14, Tokens.CHIP_LINE));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, Tokens.dp(52));
        lp.topMargin = Tokens.dp(10);
        t.setLayoutParams(lp);
        return t;
    }

    /** A tappable row with a label and an optional second line or right-hand value. */
    static LinearLayout row(Context c, String label, String detail, String value, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Tokens.dp(56));
        row.setPadding(Tokens.dp(8), Tokens.dp(10), Tokens.dp(8), Tokens.dp(10));
        row.setBackground(Tokens.pressable(0, Tokens.ELEVATED, 12, 0));
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(c, label, 16, Tokens.TEXT));
        if (detail != null) {
            TextView d = text(c, detail, 13, Tokens.SECONDARY);
            d.setPadding(0, Tokens.dp(4), 0, 0);
            d.setTag("detail");
            col.addView(d);
        }
        row.addView(col, new LinearLayout.LayoutParams(0, WRAP, 1));
        if (value != null) {
            TextView v = text(c, value, 15, Tokens.SECONDARY);
            v.setTag("value");
            v.setPadding(Tokens.dp(12), 0, 0, 0);
            row.addView(v);
        }
        if (l != null) row.setOnClickListener(l);
        return row;
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(Tokens.BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, Math.max(1, Tokens.dp(1)));
        lp.setMargins(Tokens.dp(8), Tokens.dp(6), Tokens.dp(8), Tokens.dp(6));
        v.setLayoutParams(lp);
        return v;
    }

    static TextView chip(Context c, String s, boolean on, View.OnClickListener l) {
        TextView t = text(c, s, 14, on ? Tokens.TEXT : Tokens.SECONDARY);
        t.setTypeface(Tokens.sans(on ? 500 : 400));
        t.setGravity(Gravity.CENTER);
        t.setPadding(Tokens.dp(16), 0, Tokens.dp(16), 0);
        t.setBackground(on ? Tokens.round(Tokens.ELEVATED, 20, Tokens.CLAY) : Tokens.pressable(0, Tokens.ELEVATED, 20, Tokens.CHIP_LINE));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, Tokens.dp(40));
        lp.rightMargin = Tokens.dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    /** A thin progress bar: a quiet track with a clay fill that turns sage when done. */
    static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float value;
        private int colour = Tokens.CLAY;

        Bar(Context c) {
            super(c);
        }

        private boolean sweeping;
        private long sweepStart;

        /** A short segment that travels along the track: work is going on, with no known end. */
        void sweep(boolean on) {
            if (on == sweeping) return;
            sweeping = on;
            sweepStart = android.os.SystemClock.uptimeMillis();
            invalidate();
        }

        void set(float v, int col) {
            if (v == value && col == colour) return;
            value = v;
            colour = col;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float h = getHeight(), w = getWidth();
            paint.setColor(Tokens.BORDER);
            r.set(0, 0, w, h);
            canvas.drawRoundRect(r, h / 2, h / 2, paint);
            if (sweeping) {
                float t = ((android.os.SystemClock.uptimeMillis() - sweepStart) % 1300) / 1300f;
                float seg = w * 0.28f;
                float x = -seg + t * (w + seg);
                paint.setColor(Tokens.CLAY);
                r.set(Math.max(0, x), 0, Math.min(w, x + seg), h);
                canvas.drawRoundRect(r, h / 2, h / 2, paint);
                postInvalidateOnAnimation();
                return;
            }
            if (value > 0) {
                paint.setColor(colour);
                r.set(0, 0, Math.max(h, w * Math.min(1, value)), h);
                canvas.drawRoundRect(r, h / 2, h / 2, paint);
            }
        }
    }

    /** A health label with a small coloured dot. */
    static final class Dot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dot(Context c) {
            super(c);
        }

        void set(int colour) {
            paint.setColor(colour);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f, paint);
        }
    }

    /** A scroll view that never grows taller than a share of the screen. */
    static final class CappedScroll extends ScrollView {
        CappedScroll(Context c) {
            super(c);
        }

        @Override protected void onMeasure(int w, int h) {
            int max = (int) (getResources().getDisplayMetrics().heightPixels * 0.82f);
            int avail = MeasureSpec.getSize(h);
            if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) max = Math.min(max, avail);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }

    /**
     * A bottom sheet in the launcher's style: card surface, thin border, a handle, a serif title.
     * It lives inside the activity's own layout, so rotation and the back button need no special care.
     */
    static final class Sheet {
        final Activity act;
        final FrameLayout host;
        final List<Sheet> stack;
        final FrameLayout overlay;
        final LinearLayout body;
        private final LinearLayout card;
        Runnable onClose;
        private boolean closed;

        Sheet(Activity a, FrameLayout host, List<Sheet> stack, String title) {
            this.act = a;
            this.host = host;
            this.stack = stack;
            overlay = new FrameLayout(a);
            overlay.setBackgroundColor(0xB3000000);
            overlay.setClickable(true);
            overlay.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    close();
                }
            });
            card = new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setClickable(true);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Tokens.CARD);
            float r = Tokens.dp(24);
            bg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
            bg.setStroke(Math.max(1, Tokens.dp(1)), Tokens.BORDER);
            card.setBackground(bg);
            View handle = new View(a);
            handle.setBackground(Tokens.round(Tokens.CHIP_LINE, 2, 0));
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Tokens.dp(36), Tokens.dp(4));
            FrameLayout grip = new FrameLayout(a);
            FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(Tokens.dp(36), Tokens.dp(4));
            gl.gravity = Gravity.CENTER_HORIZONTAL;
            gl.topMargin = Tokens.dp(10);
            gl.bottomMargin = Tokens.dp(14);
            grip.addView(handle, gl);
            card.addView(grip, new LinearLayout.LayoutParams(MATCH, WRAP));
            // The strip at the top follows a finger: pull it down far enough and the sheet closes.
            grip.setOnTouchListener(new View.OnTouchListener() {
                float startY;
                @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case android.view.MotionEvent.ACTION_DOWN:
                            startY = e.getRawY();
                            return true;
                        case android.view.MotionEvent.ACTION_MOVE:
                            card.setTranslationY(Math.max(0, e.getRawY() - startY));
                            return true;
                        case android.view.MotionEvent.ACTION_UP:
                        case android.view.MotionEvent.ACTION_CANCEL:
                            if (card.getTranslationY() > Tokens.dp(90)) close();
                            else card.animate().translationY(0).setDuration(160).start();
                            return true;
                        default:
                            return false;
                    }
                }
            });
            CappedScroll scroll = new CappedScroll(a);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(Tokens.dp(16), 0, Tokens.dp(16), Tokens.dp(24));
            scroll.addView(body, new FrameLayout.LayoutParams(MATCH, WRAP));
            card.addView(scroll, new LinearLayout.LayoutParams(MATCH, WRAP));
            FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(MATCH, WRAP);
            cl.gravity = Gravity.BOTTOM;
            overlay.addView(card, cl);
            if (title != null) {
                TextView t = serif(a, title, 22, Tokens.TEXT);
                t.setPadding(Tokens.dp(8), Tokens.dp(4), Tokens.dp(8), Tokens.dp(10));
                t.setMaxLines(4);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setTextIsSelectable(false);
                body.addView(t);
            }
        }

        TextView message(CharSequence s) {
            TextView t = text(act, s, 15, Tokens.SECONDARY);
            t.setLineSpacing(0, 1.3f);
            t.setPadding(Tokens.dp(8), 0, Tokens.dp(8), Tokens.dp(12));
            body.addView(t);
            return t;
        }

        Sheet add(View v) {
            body.addView(v);
            return this;
        }

        Sheet show() {
            host.addView(overlay, new FrameLayout.LayoutParams(MATCH, MATCH));
            stack.add(this);
            overlay.setAlpha(0);
            overlay.animate().alpha(1).setDuration(160).start();
            card.setTranslationY(Tokens.dp(80));
            card.animate().translationY(0).setDuration(220).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
            return this;
        }

        void close() {
            if (closed) return;
            closed = true;
            stack.remove(this);
            if (onClose != null) onClose.run();
            overlay.setClickable(false);
            card.animate().translationY(card.getTranslationY() + Tokens.dp(60)).setDuration(140).start();
            overlay.animate().alpha(0).setDuration(140).withEndAction(new Runnable() {
                @Override public void run() {
                    host.removeView(overlay);
                }
            }).start();
        }

        boolean isOpen() {
            return !closed;
        }
    }

    /** Grey placeholder rows that breathe while a search is running. */
    static final class Skeleton extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();

        Skeleton(Context c) {
            super(c);
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            double phase = (System.currentTimeMillis() % 1400) / 1400.0 * 2 * Math.PI;
            paint.setColor(Tokens.BOX);
            paint.setAlpha((int) (150 + 90 * Math.sin(phase)));
            float w = getWidth(), rowH = Tokens.dp(84), rad = Tokens.dp(5);
            float[] titles = {0.62f, 0.8f, 0.5f, 0.7f, 0.58f, 0.76f};
            for (int i = 0; i < titles.length && (i + 1) * rowH <= getHeight(); i++) {
                float top = i * rowH + Tokens.dp(6);
                r.set(0, top, w * titles[i], top + Tokens.dp(16));
                c.drawRoundRect(r, rad, rad, paint);
                r.set(0, top + Tokens.dp(28), w * 0.34f, top + Tokens.dp(38));
                c.drawRoundRect(r, rad, rad, paint);
                r.set(0, top + Tokens.dp(50), w * 0.52f, top + Tokens.dp(60));
                c.drawRoundRect(r, rad, rad, paint);
            }
            if (isAttachedToWindow() && isShown()) postInvalidateDelayed(40);
        }
    }

    static void closeAll(List<Sheet> stack) {
        for (Sheet s : new ArrayList<>(stack)) s.close();
    }
}
