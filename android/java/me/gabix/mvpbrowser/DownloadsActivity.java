package me.gabix.mvpbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Letoltesek kepernyo: az MVP Browserbol inditott letoltesek (DownloadManager ID-k
 * az AppPrefs-ban) allapota. Keszen levo letoltesre koppintva a bongeszoben
 * megjelenitheto fajl (HTML, szoveg, JSON/XML, kep, SVG) a BrowserActivity-ben uj
 * lapon nyilik meg, az egyeb fajlt az ACTION_VIEW a rendszer megfelelo alkalmazasaban
 * nyitja meg; a harom pont menu: "Bejegyzes torlese" csak a listabol veszi ki,
 * "Torles az eszkozrol" megerosites utan a fajlt is torli az eszkozrol
 * (a meg futo letoltest megszakitja).
 */
public class DownloadsActivity extends Activity {

    /** Ha igy indul (nem for-result hivas, pl. a letoltes-csikbol), a bongeszoben megjelenitheto fajlt
     *  kulon hivas nelkul, kozvetlenul a BrowserActivity-ben nyitjuk meg. */
    public static final String EXTRA_FROM_BAR = "from_bar";

    private static final class Row {
        long id;
        String title;
        String uri;
        String mime;
        int status;
        int reason;
        long soFar;
        long total;
    }

    private final List<Row> rows = new ArrayList<>();
    // sebessegszamitas: id -> {utolso letoltott bajt, utolso minta ideje (elapsedRealtime)}
    private final Map<Long, long[]> samples = new HashMap<>();
    // id -> bytes/masodperc (csak a futó letolteseknel)
    private final Map<Long, Double> speeds = new HashMap<>();
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private boolean hasActive;
    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            load();
            if (hasActive) {
                ticker.postDelayed(this, 1000L);
            }
        }
    };
    private ListView list;
    private TextView empty;
    private TextView info;
    private DownloadsAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_simple_list);

        ((TextView) findViewById(R.id.listTitle)).setText(R.string.downloads_title);
        findViewById(R.id.btnListClose).setOnClickListener(v -> finish());
        empty = findViewById(R.id.listEmpty);
        info = findViewById(R.id.listInfo);
        list = findViewById(R.id.simpleList);

        adapter = new DownloadsAdapter();
        list.setAdapter(adapter);
        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ticker.removeCallbacks(refreshTask);
        load();
        if (hasActive) {
            ticker.postDelayed(refreshTask, 1000L);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ticker.removeCallbacks(refreshTask);
    }

    private void load() {
        rows.clear();
        JSONArray ids = AppPrefs.getDownloadIds(this);
        List<Long> idList = new ArrayList<>();
        for (int i = 0; i < ids.length(); i++) {
            long id = ids.optLong(i, -1);
            if (id >= 0) {
                idList.add(id);
            }
        }
        boolean pruned = false;
        boolean active = false;
        if (!idList.isEmpty()) {
            long[] arr = new long[idList.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = idList.get(i);
            }
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            Cursor c = null;
            List<Long> found = new ArrayList<>();
            try {
                c = dm.query(new DownloadManager.Query().setFilterById(arr));
                if (c != null) {
                    int iId = c.getColumnIndex(DownloadManager.COLUMN_ID);
                    int iTitle = c.getColumnIndex(DownloadManager.COLUMN_TITLE);
                    int iLocal = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
                    int iMime = c.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE);
                    int iStatus = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                    int iReason = c.getColumnIndex(DownloadManager.COLUMN_REASON);
                    int iSoFar = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
                    int iTotal = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
                    while (c.moveToNext()) {
                        Row r = new Row();
                        r.id = c.getLong(iId);
                        r.title = c.isNull(iTitle) ? "" : c.getString(iTitle);
                        r.uri = c.isNull(iLocal) ? null : c.getString(iLocal);
                        r.mime = c.isNull(iMime) ? null : c.getString(iMime);
                        r.status = c.isNull(iStatus) ? DownloadManager.STATUS_FAILED : c.getInt(iStatus);
                        r.reason = c.isNull(iReason) ? 0 : c.getInt(iReason);
                        r.soFar = c.isNull(iSoFar) ? 0 : c.getLong(iSoFar);
                        r.total = c.isNull(iTotal) ? -1 : c.getLong(iTotal);
                        if (TextUtils.isEmpty(r.title) && r.uri != null) {
                            r.title = Uri.decode(r.uri);
                        }
                        // sebesseg mérése a futó letolteseknel (két minta kozotti bajtkulonbseg / ido)
                        if (r.status == DownloadManager.STATUS_RUNNING) {
                            active = true;
                            long now = SystemClock.elapsedRealtime();
                            long[] prev = samples.get(r.id);
                            if (prev == null) {
                                samples.put(r.id, new long[]{r.soFar, now});
                            } else if (now - prev[1] >= 300) {
                                if (r.soFar >= prev[0]) {
                                    speeds.put(r.id, (r.soFar - prev[0]) * 1000.0 / (now - prev[1]));
                                }
                                samples.put(r.id, new long[]{r.soFar, now});
                            }
                        } else {
                            if (r.status == DownloadManager.STATUS_PENDING
                                    || r.status == DownloadManager.STATUS_PAUSED) {
                                active = true;
                            }
                            samples.remove(r.id);
                            speeds.remove(r.id);
                        }
                        rows.add(r);
                        found.add(r.id);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) {
                    c.close();
                }
            }
            // a rendszer Letoltesek listajabol torolt bejegyzeseket itt is toroljuk
            for (Long id : idList) {
                if (!found.contains(id)) {
                    AppPrefs.removeDownload(this, id);
                    pruned = true;
                }
            }
        }
        hasActive = active;
        java.util.Collections.sort(rows, (a, b) -> Long.compare(b.id, a.id));

        adapter.notifyDataSetChanged();
        if (rows.isEmpty()) {
            empty.setText(R.string.downloads_empty);
            empty.setVisibility(View.VISIBLE);
            info.setVisibility(View.GONE);
        } else {
            empty.setVisibility(View.GONE);
            info.setText(getString(R.string.downloads_info, rows.size()));
            info.setVisibility(View.VISIBLE);
        }
        if (pruned) {
            // az AppPrefs mar frissult
        }
    }

    private static String humanBytes(long b) {
        if (b < 0) {
            return "?";
        }
        if (b < 1024) {
            return b + " B";
        }
        double kb = b / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.getDefault(), "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.getDefault(), "%.1f MB", mb);
        }
        return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0);
    }

    /** Aktualis letoltesi sebesseg MB/s-ben (mindig MB/s, ket tizedessel). */
    private String speedText(double bytesPerSec) {
        double mbps = Math.max(0.0, bytesPerSec) / (1024.0 * 1024.0);
        String num = mbps >= 10.0
                ? String.format(Locale.getDefault(), "%.1f", mbps)
                : String.format(Locale.getDefault(), "%.2f", mbps);
        return getString(R.string.downloads_speed_mb, num);
    }

    private String statusText(Row r) {
        switch (r.status) {
            case DownloadManager.STATUS_SUCCESSFUL:
                return getString(R.string.downloads_status_success, humanBytes(r.total >= 0 ? r.total : r.soFar));
            case DownloadManager.STATUS_RUNNING: {
                String total = r.total > 0 ? humanBytes(r.total) : "?";
                Double bps = speeds.get(r.id);
                if (bps != null && bps > 0) {
                    return getString(R.string.downloads_status_running_speed,
                            humanBytes(r.soFar), total, speedText(bps));
                }
                return getString(R.string.downloads_status_running, humanBytes(r.soFar), total);
            }
            case DownloadManager.STATUS_PAUSED:
                return getString(R.string.downloads_status_paused);
            case DownloadManager.STATUS_PENDING:
                return getString(R.string.downloads_status_pending);
            default:
                return getString(R.string.downloads_status_failed);
        }
    }

    private void open(Row r) {
        if (r.status != DownloadManager.STATUS_SUCCESSFUL || TextUtils.isEmpty(r.uri)) {
            if (r.status == DownloadManager.STATUS_FAILED) {
                Toast.makeText(this, R.string.downloads_status_failed, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, R.string.downloads_in_progress, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        try {
            // API 29+ a letoltott fajlhoz content:// URI-t ad (a file:// ilyenkor tiltott)
            Uri u = null;
            try {
                DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                u = dm.getUriForDownloadedFile(r.id);
            } catch (Exception ignored) {
            }
            if (u == null) {
                u = Uri.parse(r.uri);
            }
            // a bongeszoben megjelenitheto fajl (HTML, szoveg, JSON/XML, kep, SVG) vagy
            // video: visszaadjuk a BrowserActivity-nek, ami uj lapon / a sajat
            // kepnezegetoben vagy videolejatszoban nyitja meg
            if (LocalFiles.isContent(u) && (LocalFiles.isRenderable(this, u)
                    || LocalFiles.isImage(this, u) || LocalFiles.isVideo(this, u))) {
                if (getIntent().getBooleanExtra(EXTRA_FROM_BAR, false)) {
                    // nem for-result hivas (pl. a letoltes-csikbol nyitva): a bongeszoben nyitjuk meg
                    Intent b = new Intent(this, BrowserActivity.class);
                    b.setAction(Intent.ACTION_VIEW);
                    b.setData(u);
                    b.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(b);
                    finish();
                    return;
                }
                setResult(RESULT_OK, new Intent().setData(u));
                finish();
                return;
            }
            // egyeb fajl (PDF, DOCX, ZIP, APK...): a rendszer megfelelo alkalmazasaban
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, TextUtils.isEmpty(r.mime) ? "*/*" : r.mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.downloads_open_failed, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, R.string.downloads_open_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** Harom pontos menu: csak a bejegyzes torlese, vagy torles az eszkozrol is. */
    private void showRowMenu(Row r, View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, 1, 0, R.string.downloads_menu_remove_entry);
        popup.getMenu().add(0, 2, 1, R.string.downloads_remove);
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) {
                removeEntry(r);
                return true;
            }
            if (item.getItemId() == 2) {
                confirmRemove(r);
                return true;
            }
            return false;
        });
        popup.show();
    }

    /** Csak a bejegyzest veszi ki a listabol; a letoltott fajl a telefonon marad. */
    private void removeEntry(Row r) {
        AppPrefs.removeDownload(this, r.id);
        samples.remove(r.id);
        speeds.remove(r.id);
        load();
        Toast.makeText(this, R.string.downloads_entry_removed, Toast.LENGTH_SHORT).show();
    }

    /** Megerosito kerdes utan torli a letoltest es a letoltott fajlt az eszkozrol. */
    private void confirmRemove(Row r) {
        String name = TextUtils.isEmpty(r.title) ? "?" : r.title;
        new AlertDialog.Builder(this)
                .setTitle(R.string.downloads_delete_title)
                .setMessage(getString(R.string.downloads_delete_message, name))
                .setPositiveButton(R.string.clear, (d, w) -> remove(r))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void remove(Row r) {
        // a DownloadManager a sajat letolteseinel a bejegyzessel egyutt a fajlt is torli;
        // futo letoltesnel ez egyben a megszakitast is jelenti
        Uri contentUri = null;
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                if (r.status == DownloadManager.STATUS_SUCCESSFUL) {
                    try {
                        contentUri = dm.getUriForDownloadedFile(r.id);
                    } catch (Exception ignored) {
                    }
                }
                dm.remove(r.id);
            }
        } catch (Exception ignored) {
        }
        // ha a fajl megis a helyen maradt (pl. nem a DownloadManager altal lett letoltve),
        // kozvetlenul is megprobaljuk torolni
        boolean stillThere = false;
        File file = null;
        if (r.uri != null && r.uri.startsWith("file:")) {
            try {
                String path = Uri.parse(r.uri).getPath();
                if (path != null) {
                    file = new File(path);
                    if (file.exists() && !file.delete()) {
                        stillThere = file.exists();
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (stillThere && contentUri != null) {
            try {
                getContentResolver().delete(contentUri, null, null);
                stillThere = file != null && file.exists();
            } catch (Exception ignored) {
            }
        }
        AppPrefs.removeDownload(this, r.id);
        samples.remove(r.id);
        speeds.remove(r.id);
        load();
        Toast.makeText(this, stillThere ? R.string.downloads_delete_failed : R.string.downloads_deleted,
                Toast.LENGTH_SHORT).show();
    }

    private class DownloadsAdapter extends BaseAdapter {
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
                    : LayoutInflater.from(DownloadsActivity.this)
                    .inflate(R.layout.item_history_entry, parent, false);

            ((TextView) row.findViewById(R.id.historyRowTitle))
                    .setText(TextUtils.isEmpty(r.title) ? "?" : r.title);
            ((TextView) row.findViewById(R.id.historyRowDomain)).setText(statusText(r));

            ImageView icon = row.findViewById(R.id.historyRowFavicon);
            icon.setImageResource(R.drawable.ic_down);
            icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                    getColor(R.color.text_secondary)));
            icon.setVisibility(View.VISIBLE);
            row.findViewById(R.id.historyRowLetter).setVisibility(View.GONE);

            ImageButton del = row.findViewById(R.id.historyRowDelete);
            del.setFocusable(false);
            del.setFocusableInTouchMode(false);
            del.setImageResource(R.drawable.ic_more_vert);
            del.setContentDescription(getString(R.string.downloads_menu_more));
            del.setOnClickListener(v -> showRowMenu(r, del));
            row.setOnClickListener(v -> open(r));
            return row;
        }
    }
}
