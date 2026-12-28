package me.gabix.mvpbrowser;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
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
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Letoltesek kepernyo: az MVP Browserbol inditott letoltesek (DownloadManager ID-k
 * az AppPrefs-ban) allapota. Keszen levo letoltesre koppintva a bongeszoben
 * megjelenitheto fajl (HTML, szoveg, JSON/XML, kep, SVG) a BrowserActivity-ben uj
 * lapon nyilik meg, az egyeb fajlt az ACTION_VIEW a rendszer megfelelo alkalmazasaban
 * nyitja meg; az x gomb a meg futo letoltest megszakitja,
 * a kesz letoltest csak a listabol rejti el (a fajl a Letoltesek mappaban marad).
 */
public class DownloadsActivity extends Activity {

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

    private String statusText(Row r) {
        switch (r.status) {
            case DownloadManager.STATUS_SUCCESSFUL:
                return getString(R.string.downloads_status_success, humanBytes(r.total >= 0 ? r.total : r.soFar));
            case DownloadManager.STATUS_RUNNING:
                if (r.total > 0) {
                    return getString(R.string.downloads_status_running, humanBytes(r.soFar), humanBytes(r.total));
                }
                return getString(R.string.downloads_status_running, humanBytes(r.soFar), "?");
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

    private void remove(Row r) {
        if (r.status == DownloadManager.STATUS_PENDING || r.status == DownloadManager.STATUS_RUNNING
                || r.status == DownloadManager.STATUS_PAUSED) {
            try {
                DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                dm.remove(r.id);
            } catch (Exception ignored) {
            }
        }
        AppPrefs.removeDownload(this, r.id);
        load();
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
            del.setContentDescription(getString(R.string.downloads_remove));
            del.setOnClickListener(v -> remove(r));
            row.setOnClickListener(v -> open(r));
            return row;
        }
    }
}
