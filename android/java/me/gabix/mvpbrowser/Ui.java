package me.gabix.mvpbrowser;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Kis programatikus UI-seged a Beallitasok es a Szurolistak kepernyohoz
 * (kartyak, sorok, szakaszcimek, gombok), hogy a ket kepernyo kozos megjelenesu legyen.
 */
final class Ui {
    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    private static LinearLayout.LayoutParams cardParams(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        return lp;
    }

    /** Ures kartyahatteru, gorgetheto oszlop (sajat tartalomhoz). */
    static LinearLayout cardColumn(Context c) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_clear_card);
        card.setLayoutParams(cardParams(c));
        int p = dp(c, 14);
        card.setPadding(dp(c, 16), p, dp(c, 16), p);
        return card;
    }

    /**
     * Kartya egy sorral: balra cim + leiras, jobbra a hivo altal hozzaadott vezerlo.
     * A visszaadott sor kattinthato is lehet (setOnClickListener).
     */
    static LinearLayout cardRow(Context c, String title, String desc) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_clear_card);
        row.setLayoutParams(cardParams(c));
        row.setMinimumHeight(dp(c, 56));
        row.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(c, 10);
        texts.setLayoutParams(tlp);

        TextView t = new TextView(c);
        t.setText(title);
        t.setTextColor(c.getColor(R.color.text_primary));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        texts.addView(t);

        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(c);
            d.setText(desc);
            d.setTextColor(c.getColor(R.color.text_secondary));
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(c, 2);
            d.setLayoutParams(dlp);
            texts.addView(d);
        }
        row.addView(texts);
        return row;
    }

    /** Szakaszcim (kis, kiemelt szoveg a kartyak felett). */
    static TextView sectionTitle(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(c.getColor(R.color.accent));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setAllCaps(true);
        t.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 18);
        lp.bottomMargin = dp(c, 8);
        t.setLayoutParams(lp);
        return t;
    }

    /** Szakaszhoz tartozo kis leiras. */
    static TextView sectionNote(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(c.getColor(R.color.text_secondary));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        t.setLayoutParams(lp);
        return t;
    }

    /** Kitoltott pill gomb (fontos muvelet). */
    static TextView pillButton(Context c, String text) {
        TextView b = new TextView(c);
        b.setText(text);
        b.setTextColor(c.getColor(R.color.on_accent));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundResource(R.drawable.bg_clear_button);
        b.setClickable(true);
        b.setFocusable(true);
        int ph = dp(c, 22);
        int pv = dp(c, 11);
        b.setPadding(ph, pv, ph, pv);
        return b;
    }

    /** Kornyezetes (keretes) gomb. */
    static TextView outlineButton(Context c, String text) {
        TextView b = new TextView(c);
        b.setText(text);
        b.setTextColor(c.getColor(R.color.accent));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundResource(R.drawable.bg_tab_search);
        b.setClickable(true);
        b.setFocusable(true);
        int ph = dp(c, 16);
        int pv = dp(c, 9);
        b.setPadding(ph, pv, ph, pv);
        return b;
    }

    /** Koppintas-visszajelzes (ripple) eloterbe helyezese egy kattinthato nezetre. */
    static void ripple(Context c, android.view.View v) {
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                && tv.resourceId != 0) {
            v.setForeground(c.getDrawable(tv.resourceId));
        }
    }

    /** Kor alaku, hatter nelkuli koppintas-visszajelzes (kis ikongombokhoz). */
    static void borderless(Context c, android.view.View v) {
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
                && tv.resourceId != 0) {
            v.setBackgroundResource(tv.resourceId);
        }
    }

    static TextView text(Context c, String text, float sizeSp, int colorRes) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(c.getColor(colorRes));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        return t;
    }
}
