package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Elozmenyek kepernyo (a Brave/Chrome mintajara): nagy cim, kereses, adatok
 * torlese, datum szerint csoportositott sorok (korbe tett favicon vagy
 * kezdobetu, cim, domain, soronkenti x).
 *
 * Sorra koppintva az URL visszakerul a bongeszoba (setResult), ahol az aktiv
 * lapon megnyilik. A "Bingeszesi adatok torlese..." link a
 * ClearBrowsingDataActivity-t nyitja; az ott elvegzett torles (gyorsitotar,
 * lapok) eredmenyet ez a kepernyo tovabbadja a bongeszoba.
 */
public class HistoryActivity extends Activity {

    /** Az eredmeny-Intent kulcsa: a valasztott elozmeny URL-je. */
    public static final String EXTRA_PICKED_URL = "picked_url";
    /** A bongeszoben torlendo gyorsitotar jelzese. */
    public static final String EXTRA_CLEAR_CACHE = "clear_cache";
    /** Bemeneti kulcs: hany lap van nyitva a bongeszoben (a "Lapok" kartyahoz). */
    public static final String EXTRA_OPEN_TABS = "open_tabs";

    /** A "Bingeszesi adatok torlese" kepernyo requestCode-ja. */
    private static final int REQ_CLEAR_DATA = 201;

    private static final class Row {
        boolean header;
        String text;
        String url;
        String title;
        String domain;
        long time;
    }

    private final List<Row> allEntries = new ArrayList<>();
    private final List<Row> items = new ArrayList<>();

    private ListView list;
    private TextView empty;
    private EditText searchInput;
    private View searchBar;
    private HistoryAdapter adapter;
    private boolean searchShown = false;
    private SimpleDateFormat dateFormat;
    /** A valasztott elozmeny URL-je (sorra koppintva), amit visszaadunk a bongeszonek. */
    private String pickedUrl;
    /** A torles-kepernyon kert gyorsitotar-torles, amit a bongeszoben kell alkalmazni. */
    private boolean pendingClearCache;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);

        dateFormat = new SimpleDateFormat("yyyy. MMM d.", Locale.getDefault());

        list = findViewById(R.id.historyList);
        empty = findViewById(R.id.historyEmpty);
        searchBar = findViewById(R.id.historySearchBar);
        searchInput = findViewById(R.id.historySearchInput);
        ImageButton btnSearch = findViewById(R.id.btnHistorySearch);
        ImageButton btnClose = findViewById(R.id.btnHistoryClose);
        ImageButton searchClear = findViewById(R.id.historySearchClear);
        TextView clearLink = findViewById(R.id.historyClearLink);

        adapter = new HistoryAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= items.size()) {
                return;
            }
            openEntry(items.get(position));
        });

        btnClose.setOnClickListener(v -> finish());
        btnSearch.setOnClickListener(v -> toggleSearch());
        searchClear.setOnClickListener(v -> searchInput.setText(""));
        clearLink.setOnClickListener(v -> openClearData());

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                rebuild();
            }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard();
                searchInput.clearFocus();
                return true;
            }
            return false;
        });

        loadEntries();
    }

    /** Sor koppintasa: az URL visszakerul a bongeszoba (a finish adja at). */
    private void openEntry(Row r) {
        if (r == null || r.header) {
            return;
        }
        pickedUrl = r.url;
        finish();
    }

    /** A "Bingeszesi adatok torlese" kepernyo megnyitasa, a nyitott lapok szamaval. */
    private void openClearData() {
        Intent i = new Intent(this, ClearBrowsingDataActivity.class);
        i.putExtra(EXTRA_OPEN_TABS, getIntent().getIntExtra(EXTRA_OPEN_TABS, 0));
        startActivityForResult(i, REQ_CLEAR_DATA);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CLEAR_DATA && resultCode == RESULT_OK && data != null) {
            pendingClearCache = data.getBooleanExtra(ClearBrowsingDataActivity.EXTRA_CLEAR_CACHE, false);
            loadEntries();
        }
    }

    /**
     * A kepernyo bezarasa: a valasztott URL-t es a bongeszoben alkalmazando
     * torlesi flag-eket itt adjuk at a hivonak (BrowserActivity).
     */
    @Override
    public void finish() {
        boolean hasPicked = pickedUrl != null && !pickedUrl.isEmpty();
        if (hasPicked || pendingClearCache) {
            Intent out = new Intent();
            if (hasPicked) {
                out.putExtra(EXTRA_PICKED_URL, pickedUrl);
            }
            if (pendingClearCache) {
                out.putExtra(EXTRA_CLEAR_CACHE, true);
            }
            setResult(RESULT_OK, out);
        }
        super.finish();
    }

    /** Elozmenyek beolvasasa a Rust magbol es a lista felujitasa. */
    private void loadEntries() {
        allEntries.clear();
        try {
            JSONArray arr = new JSONArray(NativeCore.nativeGetHistory());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Row r = new Row();
                r.url = o.getString("url");
                r.title = o.optString("title", "");
                r.time = o.optLong("time", 0L);
                r.domain = domainOf(r.url);
                allEntries.add(r);
            }
        } catch (Exception ignored) {
            // hibas JSON eseten ures lista
        }
        rebuild();
    }

    /** A huszaru szurt lista ujraepitese datum-csoportokkal. */
    private void rebuild() {
        String q = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        items.clear();
        String lastDay = null;
        for (Row r : allEntries) {
            if (!q.isEmpty() && !matches(r, q)) {
                continue;
            }
            String day = dayKey(r.time);
            if (!day.equals(lastDay)) {
                Row h = new Row();
                h.header = true;
                h.text = sectionLabel(r.time);
                items.add(h);
                lastDay = day;
            }
            items.add(r);
        }
        adapter.notifyDataSetChanged();
        boolean none = items.isEmpty();
        if (none) {
            empty.setText(allEntries.isEmpty() ? R.string.history_empty : R.string.history_no_results);
            empty.setVisibility(View.VISIBLE);
        } else {
            empty.setVisibility(View.GONE);
        }
    }

    private boolean matches(Row r, String q) {
        return contains(r.title, q) || contains(r.url, q) || contains(r.domain, q);
    }

    private boolean contains(String s, String q) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(q);
    }

    /** A nap azonositoja (ev + evnap) a datum-csoportokhoz. */
    private String dayKey(long timeSec) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(timeSec * 1000L);
        return c.get(Calendar.YEAR) + "-" + c.get(Calendar.DAY_OF_YEAR);
    }

    /** Csoportfejlec szovege: Ma / Tegnap - datum / datum. */
    private String sectionLabel(long timeSec) {
        Calendar now = Calendar.getInstance();
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(timeSec * 1000L);
        if (now.get(Calendar.YEAR) == c.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)) {
            return getString(R.string.history_today);
        }
        Calendar y = Calendar.getInstance();
        y.add(Calendar.DAY_OF_YEAR, -1);
        String date = dateFormat.format(new Date(c.getTimeInMillis()));
        if (y.get(Calendar.YEAR) == c.get(Calendar.YEAR)
                && y.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)) {
            return getString(R.string.history_yesterday, date);
        }
        return date;
    }

    private String domainOf(String url) {
        if (TextUtils.isEmpty(url)) {
            return "";
        }
        String host = Uri.parse(url).getHost();
        if (host != null && !host.isEmpty()) {
            return host;
        }
        return url;
    }

    private void toggleSearch() {
        searchShown = !searchShown;
        if (searchShown) {
            searchBar.setVisibility(View.VISIBLE);
            searchInput.requestFocus();
            searchInput.postDelayed(() -> {
                InputMethodManager imm =
                        (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
                }
            }, 80);
        } else {
            hideKeyboard();
            searchInput.clearFocus();
            searchBar.setVisibility(View.GONE);
            if (searchInput.length() > 0) {
                searchInput.setText("");
            }
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    private void deleteEntry(Row r) {
        NativeCore.nativeRemoveHistoryEntry(r.url);
        loadEntries();
    }

    @Override
    public void onBackPressed() {
        if (searchShown) {
            toggleSearch();
            return;
        }
        super.onBackPressed();
    }

    /** Ketfele sor: datum-fejlec es elozmeny-bejegyzes. */
    private class HistoryAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return items.get(position).header ? 0 : 1;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final Row r = items.get(position);
            LayoutInflater inf = LayoutInflater.from(HistoryActivity.this);
            if (r.header) {
                TextView header = convertView instanceof TextView
                        ? (TextView) convertView
                        : (TextView) inf.inflate(R.layout.item_history_header, parent, false);
                header.setText(r.text);
                return header;
            }
            View row = convertView != null && !(convertView instanceof TextView)
                    ? convertView
                    : inf.inflate(R.layout.item_history_entry, parent, false);

            String shownTitle = TextUtils.isEmpty(r.title) ? r.url : r.title;
            ((TextView) row.findViewById(R.id.historyRowTitle)).setText(shownTitle);
            ((TextView) row.findViewById(R.id.historyRowDomain)).setText(r.domain);

            ImageView favicon = row.findViewById(R.id.historyRowFavicon);
            TextView letter = row.findViewById(R.id.historyRowLetter);
            Bitmap fav = FaviconCache.get(r.url);
            if (fav != null) {
                favicon.setImageBitmap(fav);
                favicon.setVisibility(View.VISIBLE);
                letter.setVisibility(View.GONE);
            } else {
                favicon.setImageDrawable(null);
                favicon.setVisibility(View.GONE);
                letter.setVisibility(View.VISIBLE);
                letter.setText(initialOf(r));
            }

            // A törlés gomb nem fókuszálható, különben a ListView nem kattintásra,
            // hanem fókuszálható gyerekként kezelné a sort. A sort saját listener
            // nyitja meg, így a gomb és a sor koppintása is külön működik.
            ImageButton del = row.findViewById(R.id.historyRowDelete);
            del.setFocusable(false);
            del.setFocusableInTouchMode(false);
            del.setOnClickListener(v -> deleteEntry(r));
            row.setOnClickListener(v -> openEntry(r));
            return row;
        }

        private String initialOf(Row r) {
            String s = !TextUtils.isEmpty(r.title) ? r.title : r.domain;
            if (s == null) {
                return "?";
            }
            s = s.trim();
            if (s.startsWith("www.")) {
                s = s.substring(4);
            }
            return s.isEmpty() ? "?" : s.substring(0, 1).toUpperCase(Locale.getDefault());
        }
    }
}
