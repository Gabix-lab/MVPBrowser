package me.gabix.mvpbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Beallitasok kepernyo: kezdolap, kereso motor, savszuro, cookie-sav kezeles,
 * privat alap, asztali nezet, szovegmeret, sotet tema kenzseritese, automatikus frissites.
 * A valtozasok azonnal mentodnek; a bongeszo a visszateres utan alkalmazza oket.
 */
public class SettingsActivity extends Activity {
    private static final int ZOOM_MIN = 60;
    private static final int ZOOM_STEP = 10;
    private static final int ZOOM_STEPS = 19; // 60 .. 250

    private LinearLayout content;
    private EditText homeInput;
    private TextView searchValue;
    private TextView zoomValue;
    private boolean changed = false;
    private boolean rendering = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_panel);

        ((TextView) findViewById(R.id.panelTitle)).setText(R.string.settings_title);
        findViewById(R.id.btnPanelClose).setOnClickListener(v -> finish());
        content = findViewById(R.id.panelContent);
        buildUi();
    }

    @Override
    public void finish() {
        if (changed) {
            setResult(RESULT_OK);
        }
        super.finish();
    }

    private LinearLayout.LayoutParams lp(int w, int h, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = Ui.dp(this, topDp);
        return p;
    }

    private void buildUi() {
        // ---- Kezdolap ----
        LinearLayout home = Ui.cardColumn(this);
        home.addView(Ui.text(this, getString(R.string.settings_homepage), 16, R.color.text_primary));
        TextView hd = Ui.text(this, getString(R.string.settings_homepage_desc), 13, R.color.text_secondary);
        hd.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        home.addView(hd);

        homeInput = new EditText(this);
        homeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        homeInput.setSingleLine(true);
        homeInput.setMaxLines(1);
        homeInput.setText(AppPrefs.getHomepage(this));
        homeInput.setHint(R.string.url_hint);
        homeInput.setTextColor(getColor(R.color.text_primary));
        homeInput.setHintTextColor(getColor(R.color.text_secondary));
        homeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        homeInput.setBackgroundResource(R.drawable.bg_tab_search);
        int ph = Ui.dp(this, 14);
        int pv = Ui.dp(this, 10);
        homeInput.setPadding(ph, pv, ph, pv);
        homeInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        homeInput.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        home.addView(homeInput);

        TextView save = Ui.pillButton(this, getString(R.string.settings_save));
        save.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 10));
        save.setOnClickListener(v -> saveHome());
        home.addView(save);
        content.addView(home);

        // ---- Keresomotor ----
        LinearLayout searchRow = Ui.cardRow(this, getString(R.string.settings_search),
                getString(R.string.settings_search_desc));
        searchValue = Ui.text(this, "", 15, R.color.accent);
        searchValue.setTypeface(Typeface.DEFAULT_BOLD);
        searchRow.addView(searchValue);
        searchRow.setClickable(true);
        searchRow.setFocusable(true);
        Ui.ripple(this, searchRow);
        searchRow.setOnClickListener(v -> pickSearchEngine());
        content.addView(searchRow);
        updateSearchValue();

        // ---- Savszuro ----
        final Switch blocking = addSwitchRow(getString(R.string.settings_blocking),
                getString(R.string.settings_blocking_desc), safeBlockingEnabled());
        blocking.setOnCheckedChangeListener((b, on) -> {
            if (rendering) {
                return;
            }
            b.setEnabled(false);
            new Thread(() -> {
                boolean ok = true;
                try {
                    NativeCore.nativeSetBlockingEnabled(on);
                } catch (Throwable t) {
                    ok = false;
                }
                final boolean fok = ok;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    rendering = true;
                    b.setChecked(safeBlockingEnabled());
                    rendering = false;
                    b.setEnabled(true);
                    if (fok) {
                        changed = true;
                    }
                });
            }, "blocking-toggle").start();
        });

        // ---- Cookie-sav ----
        final boolean cookieOn = safeCookieEnabled();
        final Switch cookie = addSwitchRow(getString(R.string.settings_cookie),
                getString(R.string.settings_cookie_desc), cookieOn);
        cookie.setOnCheckedChangeListener((b, on) -> {
            if (rendering) {
                return;
            }
            try {
                NativeCore.nativeSetCookieBannersEnabled(on);
                changed = true;
            } catch (Throwable t) {
                rendering = true;
                b.setChecked(safeCookieEnabled());
                rendering = false;
            }
        });

        // ---- Privat alap ----
        final Switch priv = addSwitchRow(getString(R.string.settings_private_default),
                getString(R.string.settings_private_default_desc), AppPrefs.isPrivateDefault(this));
        priv.setOnCheckedChangeListener((b, on) -> {
            if (rendering) {
                return;
            }
            AppPrefs.setPrivateDefault(this, on);
            changed = true;
        });

        // ---- Asztali nezet ----
        final Switch desktop = addSwitchRow(getString(R.string.settings_desktop),
                getString(R.string.settings_desktop_desc), AppPrefs.isDesktopMode(this));
        desktop.setOnCheckedChangeListener((b, on) -> {
            if (rendering) {
                return;
            }
            AppPrefs.setDesktopMode(this, on);
            changed = true;
        });

        // ---- Szovegmeret ----
        LinearLayout zoomCard = Ui.cardColumn(this);
        LinearLayout zoomTop = new LinearLayout(this);
        zoomTop.setOrientation(LinearLayout.HORIZONTAL);
        zoomTop.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView zt = Ui.text(this, getString(R.string.settings_zoom), 16, R.color.text_primary);
        zt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        zoomValue = Ui.text(this, "", 15, R.color.accent);
        zoomValue.setTypeface(Typeface.DEFAULT_BOLD);
        zoomTop.addView(zt);
        zoomTop.addView(zoomValue);
        zoomCard.addView(zoomTop);

        SeekBar zoom = new SeekBar(this);
        zoom.setMax(ZOOM_STEPS);
        int z = AppPrefs.getTextZoom(this);
        int step = Math.round((z - ZOOM_MIN) / (float) ZOOM_STEP);
        if (step < 0) {
            step = 0;
        }
        if (step > ZOOM_STEPS) {
            step = ZOOM_STEPS;
        }
        zoom.setProgress(step);
        zoom.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8));
        zoomValue.setText(getString(R.string.settings_zoom_value, ZOOM_MIN + step * ZOOM_STEP));
        zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                zoomValue.setText(getString(R.string.settings_zoom_value, ZOOM_MIN + progress * ZOOM_STEP));
                if (fromUser) {
                    AppPrefs.setTextZoom(SettingsActivity.this, ZOOM_MIN + progress * ZOOM_STEP);
                    changed = true;
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        zoomCard.addView(zoom);
        content.addView(zoomCard);

        // ---- Sotet tema kenzseritese ----
        final Switch dark = addSwitchRow(getString(R.string.settings_dark),
                getString(R.string.settings_dark_desc), AppPrefs.isForceDark(this));
        dark.setOnCheckedChangeListener((b, on) -> {
            if (rendering) {
                return;
            }
            AppPrefs.setForceDark(this, on);
            changed = true;
        });

        // ---- Automatikus frissites ----
        final Switch autoUpdate = addSwitchRow(getString(R.string.settings_auto_update),
                getString(R.string.settings_auto_update_desc), AppPrefs.isAutoUpdateEnabled(this));
        autoUpdate.setOnCheckedChangeListener((b, on) -> {
            if (rendering) {
                return;
            }
            AppPrefs.setAutoUpdateEnabled(this, on);
            changed = true;
        });
    }

    private Switch addSwitchRow(String title, String desc, boolean checked) {
        LinearLayout row = Ui.cardRow(this, title, desc);
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        row.addView(sw);
        content.addView(row);
        return sw;
    }

    private boolean safeBlockingEnabled() {
        try {
            return NativeCore.nativeIsBlockingEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean safeCookieEnabled() {
        try {
            return NativeCore.nativeIsCookieBannersEnabled();
        } catch (Throwable t) {
            return true;
        }
    }

    private void updateSearchValue() {
        searchValue.setText(AppPrefs.getSearchName(this));
    }

    private void pickSearchEngine() {
        String cur = AppPrefs.getSearchPrefix(this);
        int checked = 0;
        for (int i = 0; i < AppPrefs.SEARCH_PREFIXES.length; i++) {
            if (AppPrefs.SEARCH_PREFIXES[i].equals(cur)) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_search)
                .setSingleChoiceItems(AppPrefs.SEARCH_NAMES, checked, (d, which) -> {
                    AppPrefs.setSearchEngine(this, AppPrefs.SEARCH_NAMES[which], AppPrefs.SEARCH_PREFIXES[which]);
                    changed = true;
                    updateSearchValue();
                    d.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void saveHome() {
        String v = homeInput.getText().toString().trim();
        if (v.isEmpty()) {
            v = AppPrefs.DEFAULT_HOME;
        }
        if (!v.contains("://")) {
            v = "https://" + v;
        }
        Uri u = Uri.parse(v);
        if (u.getHost() == null || u.getHost().isEmpty()) {
            Toast.makeText(this, R.string.settings_home_invalid, Toast.LENGTH_SHORT).show();
            return;
        }
        AppPrefs.setHomepage(this, v);
        homeInput.setText(AppPrefs.getHomepage(this));
        homeInput.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(homeInput.getWindowToken(), 0);
        }
        changed = true;
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
    }
}
