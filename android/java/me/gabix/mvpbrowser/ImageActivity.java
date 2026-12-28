package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Sajat kepnezegeto: teljes kepernyos, fekete hatteru nezet csippentheto /
 * dupla koppintassal nagyithato kephez, elozo/kovetkezo kepek kozotti
 * vizszintes lapozassal (ha ugyanabban a mappaban vannak, file:// eseten).
 *
 * Megnyithato mas appbol (VIEW image/* content:// vagy file://), a
 * bongeszo helyi fajljabol, illetve a Letoltesek kepernyorol.
 */
public class ImageActivity extends Activity {

    private static final int MAX_DECODE_DIM = 2560;

    private ZoomImageView imageView;
    private View topBar;
    private View loadingBox;
    private TextView titleView;
    private TextView counterView;
    private TextView errorView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExecutorService executor;
    private final ArrayList<Uri> uris = new ArrayList<>();
    private int index = 0;
    private int loadToken = 0;
    private boolean barsVisible = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ViewerUi.hideSystemBars(this);
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "mvp-image");
            t.setDaemon(true);
            return t;
        });
        buildUi();
        handleIntent();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        imageView = new ZoomImageView(this);
        imageView.setListener(new ZoomImageView.Listener() {
            @Override
            public void onTap() {
                setBarsVisible(!barsVisible);
            }

            @Override
            public void onSwipe(int direction) {
                step(direction);
            }
        });
        root.addView(imageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // betoltes-jelzo
        LinearLayout lb = new LinearLayout(this);
        lb.setOrientation(LinearLayout.VERTICAL);
        lb.setGravity(Gravity.CENTER);
        ProgressBar pb = new ProgressBar(this);
        pb.getIndeterminateDrawable().setTint(Color.WHITE);
        lb.addView(pb, ViewerUi.wrapContent());
        TextView lt = new TextView(this);
        lt.setText(R.string.viewer_loading);
        lt.setTextColor(0xFFE8EAED);
        lt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams ltlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltlp.topMargin = Ui.dp(this, 12);
        lb.addView(lt, ltlp);
        loadingBox = lb;
        root.addView(loadingBox, ViewerUi.centered());

        // hiba uzenet
        errorView = new TextView(this);
        errorView.setText(R.string.viewer_image_error);
        errorView.setTextColor(0xFFE8EAED);
        errorView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        errorView.setGravity(Gravity.CENTER);
        int ep = Ui.dp(this, 32);
        errorView.setPadding(ep, ep, ep, ep);
        errorView.setVisibility(View.GONE);
        root.addView(errorView, ViewerUi.centered());

        // felso sav: vissza + fajlnev + kep szamlalo
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable g = ViewerUi.overlayBackground(true);
        bar.setBackground(g);
        int padTop = ViewerUi.statusBarHeight(this) + Ui.dp(this, 6);
        bar.setPadding(Ui.dp(this, 4), padTop, Ui.dp(this, 12), Ui.dp(this, 10));

        ImageButton back = ViewerUi.iconButton(this, R.drawable.ic_back, R.string.cd_back);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 4);
        bar.addView(titleView, tlp);

        counterView = new TextView(this);
        counterView.setTextColor(0xFFE8EAED);
        counterView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(this, 8);
        bar.addView(counterView, clp);

        topBar = bar;
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP;
        root.addView(topBar, blp);

        setContentView(root);
    }

    private void handleIntent() {
        Intent in = getIntent();
        Uri uri = in == null ? null : in.getData();
        if (uri == null) {
            showErrorState();
            return;
        }
        String scheme = uri.getScheme();
        if (!"content".equals(scheme) && !"file".equals(scheme)) {
            showErrorState();
            return;
        }
        String mime = in.getType();
        if (TextUtils.isEmpty(mime)) {
            mime = LocalFiles.mimeType(this, uri);
        }
        if (mime != null && mime.toLowerCase(Locale.ROOT).startsWith("image/svg")) {
            // az SVG-t a bongeszo (WebView) jeleniti meg, nem a raszteres kepnezegeto
            try {
                Intent b = new Intent(this, BrowserActivity.class);
                b.setAction(Intent.ACTION_VIEW);
                b.setDataAndType(uri, "image/svg+xml");
                b.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(b);
            } catch (Exception ignored) {
            }
            finish();
            return;
        }

        // file:// kep eseten ugyanabban a mappaban levo kepeket is osszegyujtjuk lapozashoz
        if ("file".equals(scheme)) {
            String path = uri.getPath();
            File f = path == null ? null : new File(path);
            File parent = f == null ? null : f.getParentFile();
            boolean found = false;
            if (parent != null && parent.isDirectory()) {
                File[] kids = parent.listFiles();
                if (kids != null) {
                    ArrayList<File> imgs = new ArrayList<>();
                    for (File k : kids) {
                        if (k.isFile() && LocalFiles.isImageName(k.getName())) {
                            imgs.add(k);
                        }
                    }
                    Collections.sort(imgs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                    String target = f.getAbsolutePath();
                    for (int i = 0; i < imgs.size(); i++) {
                        if (imgs.get(i).getAbsolutePath().equals(target)) {
                            index = uris.size();
                            found = true;
                        }
                        uris.add(Uri.fromFile(imgs.get(i)));
                    }
                }
            }
            if (!found) {
                uris.clear();
                uris.add(uri);
                index = 0;
            }
        } else {
            uris.add(uri);
            index = 0;
        }
        showCurrent();
    }

    private void showCurrent() {
        Uri u = uris.get(index);
        titleView.setText(LocalFiles.displayName(this, u));
        if (uris.size() > 1) {
            counterView.setText((index + 1) + " / " + uris.size());
            counterView.setVisibility(View.VISIBLE);
        } else {
            counterView.setVisibility(View.GONE);
        }
        load(u);
    }

    private void step(int direction) {
        int ni = index + direction;
        if (ni < 0 || ni >= uris.size()) {
            return;
        }
        index = ni;
        showCurrent();
    }

    private void load(final Uri target) {
        final int token = ++loadToken;
        errorView.setVisibility(View.GONE);
        loadingBox.setVisibility(View.VISIBLE);
        imageView.setImage(null);
        try {
            executor.execute(() -> {
                Drawable d = null;
                try {
                    d = decode(target);
                } catch (Throwable ignored) {
                }
                final Drawable fd = d;
                handler.post(() -> {
                    if (isFinishing() || isDestroyed() || token != loadToken) {
                        return;
                    }
                    loadingBox.setVisibility(View.GONE);
                    if (fd == null) {
                        showErrorState();
                        return;
                    }
                    imageView.setImage(fd);
                    if (fd instanceof Animatable) {
                        try {
                            ((Animatable) fd).start();
                        } catch (Throwable ignored) {
                        }
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private Drawable decode(Uri u) throws IOException {
        ImageDecoder.Source src;
        if ("content".equals(u.getScheme())) {
            src = ImageDecoder.createSource(getContentResolver(), u);
        } else {
            String path = u.getPath();
            if (path == null) {
                throw new IOException("no path");
            }
            src = ImageDecoder.createSource(new File(path));
        }
        return ImageDecoder.decodeDrawable(src, (decoder, info, source) -> {
            int w = info.getSize().getWidth();
            int h = info.getSize().getHeight();
            int max = Math.max(w, h);
            if (max > MAX_DECODE_DIM) {
                float r = (float) MAX_DECODE_DIM / max;
                decoder.setTargetSize(Math.max(1, Math.round(w * r)), Math.max(1, Math.round(h * r)));
            }
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
        });
    }

    private void showErrorState() {
        loadingBox.setVisibility(View.GONE);
        imageView.setImage(null);
        errorView.setVisibility(View.VISIBLE);
        setBarsVisible(true);
    }

    private void setBarsVisible(boolean visible) {
        barsVisible = visible;
        topBar.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (executor != null) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }
}
