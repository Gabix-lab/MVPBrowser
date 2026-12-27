package me.gabix.mvpbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

/**
 * Bingeszes adatok torlese kepernyo a Brave/Chrome mintajara: idoszak valaszto,
 * kartyak pipakkal (elozmenyek, cookie-k, gyorsitótár, lapok, jelszavak,
 * urlapadatok), lent az "Adatok torlese" gombbal.
 *
 * Az elozmenyeket, a cookie-kat es a webhelyadatokat kozvetlenul torli; a
 * gyorsitotarat a bongeszo (BrowserActivity) tudja torolni, ezert ezt
 * eredmeny-flagkent adja vissza a HistoryActivity-n keresztul. A nyitott
 * lapokhoz nem nyul: a "Lapok" kartya csak tajekoztato, szurke es nem
 * pipalhato, a lapokat a torles soha nem zarja be.
 */
public class ClearBrowsingDataActivity extends Activity {

    /** Eredmeny-kulcs: a gyorsitotarat a bongeszoben kell torolni. */
    public static final String EXTRA_CLEAR_CACHE = "clear_cache";

    private static final int PERIOD_ALL = 0;
    private static final int PERIOD_HOUR = 1;
    private static final int PERIOD_DAY = 2;
    private static final int PERIOD_WEEK = 3;
    private static final int PERIOD_MONTH = 4;
    private static final long[] PERIOD_SECONDS = {0L, 3600L, 86400L, 7L * 86400L, 28L * 86400L};
    private static final int[] PERIOD_LABELS = {
            R.string.clear_data_period_all,
            R.string.clear_data_period_hour,
            R.string.clear_data_period_day,
            R.string.clear_data_period_week,
            R.string.clear_data_period_month
    };

    private static final int OPT_HISTORY = 0;
    private static final int OPT_COOKIES = 1;
    private static final int OPT_CACHE = 2;
    private static final int OPT_TABS = 3;
    private static final int OPT_PASSWORDS = 4;
    private static final int OPT_AUTOFILL = 5;

    private static final class Option {
        /** Valoban torolheto-e az adott kategoriaban (jelszavak, urlapadatok: nem). */
        boolean selectable;
        boolean checked;
        View view;
        TextView desc;
        ImageView check;
    }

    private final Option[] options = new Option[6];
    private int period = PERIOD_HOUR;
    private int openTabs = 0;
    private int historyCount = 0;
    private boolean cookiesPresent = false;

    private TextView periodLabel;
    private TextView clearButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_clear_data);

        openTabs = Math.max(0, getIntent().getIntExtra(HistoryActivity.EXTRA_OPEN_TABS, 0));
        periodLabel = findViewById(R.id.clearPeriodLabel);
        clearButton = findViewById(R.id.btnClearData);

        ImageButton back = findViewById(R.id.btnClearBack);
        ImageButton help = findViewById(R.id.btnClearHelp);
        back.setOnClickListener(v -> finish());
        help.setOnClickListener(v -> showHelp());
        findViewById(R.id.clearPeriodPicker).setOnClickListener(v -> showPeriodPicker());
        clearButton.setOnClickListener(v -> clearSelected());

        LinearLayout box = findViewById(R.id.clearOptions);
        addOption(box, OPT_HISTORY, R.drawable.ic_history, R.string.clear_data_history, true, true);
        addOption(box, OPT_COOKIES, R.drawable.ic_cookie, R.string.clear_data_cookies, true, true);
        addOption(box, OPT_CACHE, R.drawable.ic_image, R.string.clear_data_cache, true, true);
        // a lapok nem torlodnek: a kartya tajekoztato, nem pipalhato
        addOption(box, OPT_TABS, R.drawable.ic_tab_page, R.string.clear_data_tabs, false, false);
        addOption(box, OPT_PASSWORDS, R.drawable.ic_key, R.string.clear_data_passwords, false, false);
        addOption(box, OPT_AUTOFILL, R.drawable.ic_edit, R.string.clear_data_autofill, false, false);

        refreshCounts();
    }

    private void addOption(LinearLayout box, int id, int iconRes, int titleRes,
                           boolean selectable, boolean checked) {
        Option o = new Option();
        o.selectable = selectable;
        o.checked = selectable && checked;
        o.view = LayoutInflater.from(this).inflate(R.layout.item_clear_option, box, false);

        ImageView icon = o.view.findViewById(R.id.clearOptionIcon);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(getColor(R.color.text_primary)));
        ((TextView) o.view.findViewById(R.id.clearOptionTitle)).setText(titleRes);
        o.desc = o.view.findViewById(R.id.clearOptionDesc);
        o.check = o.view.findViewById(R.id.clearOptionCheck);

        if (selectable) {
            o.view.setOnClickListener(v -> {
                o.checked = !o.checked;
                updateOption(o);
                updateButton();
            });
        } else {
            o.view.setClickable(false);
            o.view.setFocusable(false);
            o.view.setAlpha(0.45f);
            o.desc.setText(R.string.clear_data_none);
        }
        updateOption(o);
        box.addView(o.view);
        options[id] = o;
    }

    private void updateOption(Option o) {
        o.check.setImageResource(o.checked ? R.drawable.ic_check_box : R.drawable.ic_check_box_outline);
    }

    /** Az "Adatok torlese" gomb csak akkor aktiv, ha legalabb egy kategoria ki van pipalva. */
    private void updateButton() {
        boolean any = false;
        for (int i = OPT_HISTORY; i <= OPT_TABS; i++) {
            if (options[i] != null && options[i].selectable && options[i].checked) {
                any = true;
                break;
            }
        }
        clearButton.setEnabled(any);
        clearButton.setAlpha(any ? 1f : 0.38f);
    }

    /** Az idoszakhoz es a keszulek allapotahoz tartozo szamok es leirasok frissitese. */
    private void refreshCounts() {
        periodLabel.setText(PERIOD_LABELS[period]);
        historyCount = countHistory(sinceForPeriod());
        cookiesPresent = hasCookies();

        options[OPT_HISTORY].desc.setText(historyCount == 0
                ? getString(R.string.clear_data_none)
                : getString(R.string.clear_data_history_count, historyCount));
        options[OPT_COOKIES].desc.setText(cookiesPresent
                ? getString(R.string.clear_data_cookies_desc)
                : getString(R.string.clear_data_none));
        options[OPT_CACHE].desc.setText(R.string.clear_data_cache_desc);
        options[OPT_TABS].desc.setText(openTabs == 0
                ? getString(R.string.clear_data_no_tabs)
                : getString(R.string.clear_data_tabs_count, openTabs));
        updateButton();
    }

    /** Az idoszak kezdetenek idobelyege (Unix masodperc); 0 = minden ido. */
    private long sinceForPeriod() {
        if (period == PERIOD_ALL) {
            return 0L;
        }
        return System.currentTimeMillis() / 1000L - PERIOD_SECONDS[period];
    }

    private int countHistory(long sinceSec) {
        try {
            JSONArray arr = new JSONArray(NativeCore.nativeGetHistory());
            if (sinceSec <= 0) {
                return arr.length();
            }
            int n = 0;
            for (int i = 0; i < arr.length(); i++) {
                if (arr.getJSONObject(i).optLong("time", 0L) >= sinceSec) {
                    n++;
                }
            }
            return n;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Van-e egyaltalan tarolt cookie (a webhelyek szama a WebView API-bol nem kérdezheto le). */
    private boolean hasCookies() {
        try {
            return CookieManager.getInstance().hasCookies();
        } catch (Exception e) {
            return false;
        }
    }

    private void showPeriodPicker() {
        PopupMenu pm = new PopupMenu(this, findViewById(R.id.clearPeriodPicker));
        for (int i = 0; i < PERIOD_LABELS.length; i++) {
            pm.getMenu().add(0, i, i, PERIOD_LABELS[i]);
        }
        pm.setOnMenuItemClickListener(item -> {
            period = item.getItemId();
            refreshCounts();
            return true;
        });
        pm.show();
    }

    private void showHelp() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_data_help_title)
                .setMessage(R.string.clear_data_help_text)
                .setPositiveButton(R.string.close, null)
                .show();
    }

    private void clearSelected() {
        boolean doHistory = options[OPT_HISTORY].checked;
        boolean doCookies = options[OPT_COOKIES].checked;
        boolean doCache = options[OPT_CACHE].checked;
        if (!doHistory && !doCookies && !doCache) {
            return;
        }

        if (doHistory) {
            if (period == PERIOD_ALL) {
                NativeCore.nativeClearHistory();
            } else {
                NativeCore.nativeClearHistorySince(sinceForPeriod());
            }
        }
        if (doCookies) {
            try {
                CookieManager cm = CookieManager.getInstance();
                cm.removeAllCookies(null);
                cm.flush();
            } catch (Exception ignored) {
            }
            try {
                WebStorage.getInstance().deleteAllData();
            } catch (Exception ignored) {
            }
        }

        Intent out = new Intent();
        out.putExtra(EXTRA_CLEAR_CACHE, doCache);
        setResult(RESULT_OK, out);
        Toast.makeText(this, R.string.clear_data_done, Toast.LENGTH_SHORT).show();
        finish();
    }
}
