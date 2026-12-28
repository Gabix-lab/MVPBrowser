package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Lebego "letoltes elindult" csik a kepernyo tetejen. Letoltes inditasakor
 * rovid idore megjelenik a fajl nevevel, koppintasra (vagy a "Reszletek"
 * gombra) a Letoltesek kepernyot nyitja meg, az x elrejti; 8 masodperc utan
 * magatol is eltunik.
 */
final class DownloadBar {

    /** A kepernyo, amely a csik koppintasara meg tudja nyitni a Letolteseket. */
    interface Host {
        void openDownloads();
    }

    private static final long AUTO_HIDE_MS = 8000L;

    private DownloadBar() {
    }

    static void show(final Activity a, final LinearLayout bar, String fileName,
                     int titleColor, int subColor, int pillBgRes, final Host host) {
        if (a == null || bar == null) {
            return;
        }
        hide(bar);
        final String name = TextUtils.isEmpty(fileName)
                ? a.getString(R.string.downloads_title) : fileName;

        final Runnable hideTask = () -> hide(bar);
        final View.OnClickListener open = v -> {
            hide(bar);
            if (host != null) {
                host.openDownloads();
            } else {
                try {
                    a.startActivity(new Intent(a, DownloadsActivity.class));
                } catch (Exception ignored) {
                }
            }
        };

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(a, 8), dp(a, 6), dp(a, 2), dp(a, 6));
        TypedValue tv = new TypedValue();
        if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            row.setBackgroundResource(tv.resourceId);
        }
        row.setContentDescription(a.getString(R.string.download_bar_open_cd, name));
        row.setOnClickListener(open);

        ImageView icon = new ImageView(a);
        icon.setImageResource(R.drawable.ic_download);
        icon.setImageTintList(ColorStateList.valueOf(titleColor));
        row.addView(icon, new LinearLayout.LayoutParams(dp(a, 20), dp(a, 20)));

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(dp(a, 10));
        tlp.setMarginEnd(dp(a, 6));

        TextView title = new TextView(a);
        title.setText(R.string.download_bar_title);
        title.setTextColor(titleColor);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        texts.addView(title);

        TextView sub = new TextView(a);
        sub.setText(name);
        sub.setTextColor(subColor);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        texts.addView(sub);
        row.addView(texts, tlp);

        TextView details = new TextView(a);
        details.setText(R.string.download_bar_details);
        details.setTextColor(titleColor);
        details.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        details.setSingleLine(true);
        details.setGravity(Gravity.CENTER);
        details.setBackgroundResource(pillBgRes);
        details.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
        details.setMinHeight(dp(a, 36));
        details.setContentDescription(a.getString(R.string.download_bar_open_cd, name));
        details.setOnClickListener(open);
        row.addView(details, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView close = new TextView(a);
        close.setText("\u00d7");
        close.setTextColor(subColor);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        close.setGravity(Gravity.CENTER);
        close.setMinWidth(dp(a, 40));
        close.setMinHeight(dp(a, 40));
        close.setContentDescription(a.getString(R.string.download_bar_close));
        TypedValue ctv = new TypedValue();
        if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ctv, true)) {
            close.setBackgroundResource(ctv.resourceId);
        }
        close.setOnClickListener(v -> hide(bar));
        row.addView(close, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        bar.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        bar.setVisibility(View.VISIBLE);
        bar.setTag(hideTask);
        bar.postDelayed(hideTask, AUTO_HIDE_MS);
    }

    static void hide(LinearLayout bar) {
        if (bar == null) {
            return;
        }
        Object tag = bar.getTag();
        if (tag instanceof Runnable) {
            bar.removeCallbacks((Runnable) tag);
            bar.setTag(null);
        }
        bar.removeAllViews();
        bar.setVisibility(View.GONE);
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}
