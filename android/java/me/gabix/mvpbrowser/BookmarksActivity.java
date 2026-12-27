package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Konyvjelzok kepernyo: a Rust magban tarolt konyvjelzok listaja (a legujabbtol).
 * Sorra koppintva az URL visszakerul a bongeszoba (RESULT_OK + picked_url),
 * az x gombbal torolheto a konyvjelzo.
 */
public class BookmarksActivity extends Activity {

    private static final class Row {
        String url;
        String title;
        String domain;
        long time;
    }

    private final List<Row> rows = new ArrayList<>();
    private ListView list;
    private TextView empty;
    private BookmarksAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_simple_list);

        ((TextView) findViewById(R.id.listTitle)).setText(R.string.bookmarks_title);
        findViewById(R.id.btnListClose).setOnClickListener(v -> finish());
        empty = findViewById(R.id.listEmpty);
        list = findViewById(R.id.simpleList);

        adapter = new BookmarksAdapter();
        list.setAdapter(adapter);
        load();

        if (rows.isEmpty()) {
            empty.setText(R.string.bookmarks_empty);
            empty.setVisibility(View.VISIBLE);
        }
    }

    private void load() {
        rows.clear();
        try {
            JSONArray arr = new JSONArray(NativeCore.nativeGetBookmarks());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Row r = new Row();
                r.url = o.optString("url", "");
                r.title = o.optString("title", "");
                r.time = o.optLong("time", 0L);
                if (r.url.isEmpty()) {
                    continue;
                }
                r.domain = domainOf(r.url);
                rows.add(r);
            }
        } catch (Exception ignored) {
            // hibas JSON eseten ures lista
        }
        adapter.notifyDataSetChanged();
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private static String domainOf(String url) {
        if (TextUtils.isEmpty(url)) {
            return "";
        }
        String host = Uri.parse(url).getHost();
        if (host != null && !host.isEmpty()) {
            return host.startsWith("www.") ? host.substring(4) : host;
        }
        return url;
    }

    private void open(Row r) {
        setResult(RESULT_OK, new Intent().putExtra(HistoryActivity.EXTRA_PICKED_URL, r.url));
        finish();
    }

    private void delete(Row r) {
        NativeCore.nativeRemoveBookmark(r.url);
        load();
    }

    private class BookmarksAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final Row r = rows.get(position);
            View row = convertView != null
                    ? convertView
                    : LayoutInflater.from(BookmarksActivity.this)
                    .inflate(R.layout.item_history_entry, parent, false);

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
                String s = r.domain.trim();
                letter.setText(s.isEmpty() ? "?" : s.substring(0, 1).toUpperCase(Locale.getDefault()));
            }

            ImageButton del = row.findViewById(R.id.historyRowDelete);
            del.setFocusable(false);
            del.setFocusableInTouchMode(false);
            del.setContentDescription(getString(R.string.bookmarks_removed));
            del.setOnClickListener(v -> delete(r));
            row.setOnClickListener(v -> open(r));
            return row;
        }
    }
}
