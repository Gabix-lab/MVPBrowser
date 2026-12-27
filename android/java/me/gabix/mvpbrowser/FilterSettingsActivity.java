package me.gabix.mvpbrowser;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Szurolistak es kivetelek kepernyo:
 *  - a harom ABP szurolista (EasyList, EasyPrivacy, Hufilter) allapota, kulon
 *    be-/kikapcsolasa es frissitese (letoltes a megadott URL-ekrol),
 *  - az oldalankenti kivetelek (allowlist) listaja es torlese,
 *  - a sajat elemrejtesek (zapper) listaja es torlese.
 *
 * A lista ujraepitese a Rust magban tortenik (sulyos muvelet), ezert minden
 * kapcsolas es frissites hatter-szalon fut, az UI csak az eredmenyt jeleniti meg.
 */
public class FilterSettingsActivity extends Activity {

    private LinearLayout content;
    private LinearLayout listsBox;
    private LinearLayout exemptBox;
    private LinearLayout cosmeticBox;
    private TextView exemptEmpty;
    private TextView cosmeticEmpty;
    private TextView statusText;
    private TextView refreshBtn;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean changed = false;
    private boolean busy = false;
    private boolean loadingScheduled = false;
    private SimpleDateFormat dateFormat;

    private final Runnable loadingPoll = new Runnable() {
        @Override
        public void run() {
            loadingScheduled = false;
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (renderLists()) {
                schedulePoll();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_panel);

        dateFormat = new SimpleDateFormat("yyyy. MM. dd.", Locale.getDefault());
        ((TextView) findViewById(R.id.panelTitle)).setText(R.string.filters_title);
        findViewById(R.id.btnPanelClose).setOnClickListener(v -> finish());
        content = findViewById(R.id.panelContent);

        refreshBtn = Ui.pillButton(this, getString(R.string.filters_update));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = Ui.dp(this, 10);
        refreshBtn.setLayoutParams(rlp);
        refreshBtn.setOnClickListener(v -> startRefresh());
        content.addView(refreshBtn);

        statusText = Ui.text(this, "", 13, R.color.text_secondary);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = Ui.dp(this, 8);
        statusText.setLayoutParams(slp);
        statusText.setVisibility(View.GONE);
        content.addView(statusText);

        listsBox = new LinearLayout(this);
        listsBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listsBox);

        content.addView(Ui.sectionTitle(this, getString(R.string.filters_exceptions)));
        content.addView(Ui.sectionNote(this, getString(R.string.filters_exceptions_desc)));
        exemptBox = new LinearLayout(this);
        exemptBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(exemptBox);
        exemptEmpty = Ui.text(this, getString(R.string.filters_exceptions_empty), 14, R.color.text_secondary);
        exemptEmpty.setPadding(0, 0, 0, Ui.dp(this, 6));
        content.addView(exemptEmpty);

        content.addView(Ui.sectionTitle(this, getString(R.string.filters_cosmetics)));
        cosmeticBox = new LinearLayout(this);
        cosmeticBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(cosmeticBox);
        cosmeticEmpty = Ui.text(this, getString(R.string.filters_cosmetics_empty), 13, R.color.text_secondary);
        cosmeticEmpty.setPadding(0, 0, 0, Ui.dp(this, 6));
        content.addView(cosmeticEmpty);

        renderAll();
        if (renderLists()) {
            schedulePoll();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(loadingPoll);
        super.onDestroy();
    }

    @Override
    public void finish() {
        if (changed) {
            setResult(RESULT_OK);
        }
        super.finish();
    }

    private void schedulePoll() {
        if (loadingScheduled || busy || isFinishing() || isDestroyed()) {
            return;
        }
        loadingScheduled = true;
        handler.postDelayed(loadingPoll, 500);
    }

    private void renderAll() {
        renderLists();
        renderExempt();
        renderCosmetic();
    }

    /** A szurolista-kartyak ujraepitese. Visszaadja: meg toltodnek-e a listak. */
    private boolean renderLists() {
        listsBox.removeAllViews();
        boolean anyLoading = false;
        try {
            JSONArray arr = new JSONArray(NativeCore.nativeFilterListsJson());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                final String key = o.optString("key", "");
                String label = o.optString("label", key);
                final boolean enabled = o.optBoolean("enabled", false);
                boolean fromDisk = o.optBoolean("fromDisk", false);
                long updated = o.optLong("updated", 0L);
                int net = o.optInt("net", 0);
                int cosmetic = o.optInt("cosmetic", 0);
                boolean loading = o.optBoolean("loading", false);
                anyLoading |= loading;

                String desc;
                if (loading) {
                    desc = getString(R.string.filters_loading);
                } else if (!enabled) {
                    desc = getString(R.string.filters_disabled);
                } else {
                    String src;
                    if (fromDisk) {
                        String when = updated > 0
                                ? dateFormat.format(new Date(updated * 1000L))
                                : getString(R.string.filters_never);
                        src = getString(R.string.filters_downloaded, when);
                    } else {
                        src = getString(R.string.filters_builtin);
                    }
                    desc = src + "\n" + getString(R.string.filters_counts, net, cosmetic);
                }

                LinearLayout row = Ui.cardRow(this, label, desc);
                Switch sw = new Switch(this);
                sw.setChecked(enabled);
                sw.setEnabled(!busy);
                sw.setOnCheckedChangeListener((b, on) -> onListToggled(key, on, sw));
                row.addView(sw);
                listsBox.addView(row);
            }
        } catch (Throwable t) {
            showStatus(getString(R.string.filters_load_failed));
        }
        return anyLoading;
    }

    private void onListToggled(final String key, final boolean on, final Switch sw) {
        if (busy) {
            renderLists();
            return;
        }
        busy = true;
        changed = true;
        sw.setEnabled(false);
        showStatus(getString(R.string.filters_loading));
        new Thread(() -> {
            boolean ok = false;
            try {
                ok = NativeCore.nativeSetFilterListEnabled(key, on);
            } catch (Throwable ignored) {
            }
            final boolean fok = ok;
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!fok) {
                    statusText.setVisibility(View.GONE);
                    Toast.makeText(this, R.string.filters_toggle_failed, Toast.LENGTH_SHORT).show();
                } else {
                    statusText.setVisibility(View.GONE);
                }
                if (renderLists()) {
                    schedulePoll();
                }
            });
        }, "filter-toggle").start();
    }

    private void startRefresh() {
        if (busy) {
            return;
        }
        busy = true;
        refreshBtn.setEnabled(false);
        refreshBtn.setAlpha(0.5f);
        showStatus(getString(R.string.filters_updating));
        renderLists();
        new Thread(() -> {
            final FilterUpdate.Result r = FilterUpdate.updateAll(getApplicationContext());
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                changed = true;
                refreshBtn.setEnabled(true);
                refreshBtn.setAlpha(1f);
                showStatus(r.summary());
                if (renderLists()) {
                    schedulePoll();
                }
            });
        }, "filter-update").start();
    }

    private void showStatus(String text) {
        statusText.setText(text);
        statusText.setVisibility(View.VISIBLE);
    }

    private void renderExempt() {
        exemptBox.removeAllViews();
        int count = 0;
        try {
            JSONArray arr = new JSONArray(NativeCore.nativeGetSiteExceptions());
            for (int i = 0; i < arr.length(); i++) {
                final String host = arr.optString(i, "");
                if (host.isEmpty()) {
                    continue;
                }
                LinearLayout row = Ui.cardRow(this, host, null);
                ImageButton del = deleteButton(getString(R.string.clear));
                del.setOnClickListener(v -> {
                    try {
                        NativeCore.nativeSetSiteExempt(host, false);
                    } catch (Throwable ignored) {
                    }
                    changed = true;
                    renderExempt();
                });
                row.addView(del);
                exemptBox.addView(row);
                count++;
            }
        } catch (Throwable ignored) {
        }
        exemptEmpty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
    }

    private void renderCosmetic() {
        cosmeticBox.removeAllViews();
        int count = 0;
        try {
            JSONArray arr = new JSONArray(NativeCore.nativeGetAllUserCosmetic());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                final String host = o.optString("host", "");
                final String selector = o.optString("selector", "");
                if (selector.isEmpty()) {
                    continue;
                }
                String desc = host.isEmpty() ? getString(R.string.filters_generic_host) : host;
                LinearLayout row = Ui.cardRow(this, selector, desc);
                ImageButton del = deleteButton(getString(R.string.clear));
                del.setOnClickListener(v -> {
                    try {
                        NativeCore.nativeRemoveUserCosmetic(host, selector);
                    } catch (Throwable ignored) {
                    }
                    changed = true;
                    renderCosmetic();
                });
                row.addView(del);
                cosmeticBox.addView(row);
                count++;
            }
        } catch (Throwable ignored) {
        }
        cosmeticEmpty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
    }

    private ImageButton deleteButton(String description) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(R.drawable.ic_close);
        b.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.text_secondary)));
        Ui.borderless(this, b);
        b.setContentDescription(description);
        b.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        int size = Ui.dp(this, 42);
        b.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return b;
    }
}
