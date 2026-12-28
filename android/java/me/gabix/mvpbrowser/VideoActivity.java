package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/**
 * Sajat videolejatszo (MP4 es egyeb, a rendszer MediaPlayer altal tamogatott
 * formatumok): teljes kepernyos, fekete hatteru player sajat vezerlokkel
 * (lejatszas/szunet, csuszka, eltelt es teljes ido, forgatas).
 *
 * A videot kozvetlenul a MediaPlayerrel jatszuk le egy SurfaceView-ra, amely
 * a video eredeti aranyat tartva letterboxol (nem torzit). A csuszka pontos
 * keresest hasznal (SEEK_CLOSEST), igy rovid, egy kulcskockas videokban is
 * oda ugrik, ahova koppintottunk.
 *
 * A vezerlok lejatszas kozben par masodperc utan elhalvanyulnak, koppintasra
 * elojonnek. Megnyithato mas appbol (VIEW video/* content:// vagy file://),
 * a bongeszo helyi fajljabol es a Letoltesek kepernyorol.
 */
public class VideoActivity extends Activity implements SurfaceHolder.Callback {

    private static final String STATE_POS = "pos";
    private static final int HIDE_DELAY_MS = 3500;
    private static final int TICK_MS = 400;

    private AspectSurfaceView surfaceView;
    private SurfaceHolder surfaceHolder;
    private boolean surfaceReady = false;
    private MediaPlayer player;

    private View topBar;
    private View bottomBar;
    private View loadingBox;
    private View errorBox;
    private ImageButton playBtn;
    private ImageButton centerPlay;
    private ImageButton rotateBtn;
    private SeekBar seekBar;
    private TextView titleView;
    private TextView curTime;
    private TextView totalTime;
    private TextView errorText;
    private TextView externalBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Uri uri;
    private String mime;
    private int durationMs = 0;
    private int resumePos = 0;
    private boolean prepared = false;
    private boolean completed = false;
    private boolean userSeeking = false;
    private boolean wasPlaying = false;
    private boolean hasError = false;
    private boolean controlsVisible = true;
    private boolean resumed = false;

    private final Runnable hideRunnable = new Runnable() {
        @Override
        public void run() {
            if (isPlaying() && !userSeeking) {
                setBarsVisible(false);
            }
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ViewerUi.hideSystemBars(this);
        if (savedInstanceState != null) {
            resumePos = savedInstanceState.getInt(STATE_POS, 0);
        }
        buildUi();
        setupIntent();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // video felulet: a video aranyat tartva letterboxol, kozepen
        surfaceView = new AspectSurfaceView(this);
        SurfaceHolder sh = surfaceView.getHolder();
        sh.addCallback(this);
        surfaceView.setOnClickListener(v -> toggleControls());
        FrameLayout.LayoutParams svlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        svlp.gravity = Gravity.CENTER;
        root.addView(surfaceView, svlp);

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

        // hiba allapot
        LinearLayout eb = new LinearLayout(this);
        eb.setOrientation(LinearLayout.VERTICAL);
        eb.setGravity(Gravity.CENTER);
        eb.setVisibility(View.GONE);
        int ep = Ui.dp(this, 32);
        eb.setPadding(ep, ep, ep, ep);
        errorText = new TextView(this);
        errorText.setText(R.string.viewer_video_error);
        errorText.setTextColor(0xFFE8EAED);
        errorText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        errorText.setGravity(Gravity.CENTER);
        eb.addView(errorText, ViewerUi.wrapContent());

        externalBtn = new TextView(this);
        externalBtn.setText(R.string.viewer_open_external);
        externalBtn.setTextColor(Color.WHITE);
        externalBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        externalBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        externalBtn.setGravity(Gravity.CENTER);
        externalBtn.setBackground(roundedBackground(0x33FFFFFF, 8));
        int ph = Ui.dp(this, 18);
        int pv = Ui.dp(this, 10);
        externalBtn.setPadding(ph, pv, ph, pv);
        externalBtn.setClickable(true);
        externalBtn.setOnClickListener(v -> openExternally());
        Ui.ripple(this, externalBtn);
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etlp.topMargin = Ui.dp(this, 18);
        eb.addView(externalBtn, etlp);
        errorBox = eb;
        root.addView(errorBox, ViewerUi.centered());

        // kozepso nagy lejatszas gomb (szunet / befejezes utan)
        centerPlay = new ImageButton(this);
        centerPlay.setImageResource(R.drawable.ic_play);
        centerPlay.setColorFilter(Color.WHITE);
        centerPlay.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        int cp = Ui.dp(this, 20);
        centerPlay.setPadding(cp, cp, cp, cp);
        centerPlay.setBackground(roundedBackground(0x66000000, 36));
        centerPlay.setLayoutParams(new FrameLayout.LayoutParams(Ui.dp(this, 72), Ui.dp(this, 72)));
        centerPlay.setContentDescription(getString(R.string.viewer_video_play));
        centerPlay.setVisibility(View.GONE);
        centerPlay.setOnClickListener(v -> togglePlay());
        root.addView(centerPlay, ViewerUi.centered());

        // felso sav: vissza + fajlnev
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(ViewerUi.overlayBackground(true));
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
        topBar = bar;
        FrameLayout.LayoutParams tblp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblp.gravity = Gravity.TOP;
        root.addView(topBar, tblp);

        // also sav: lejatszas/szunet, eltelt ido, csuszka, teljes ido, forgatas
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackground(ViewerUi.overlayBackground(false));
        int bPadBottom = ViewerUi.navBarHeight(this) + Ui.dp(this, 6);
        bottom.setPadding(Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4), bPadBottom);

        playBtn = ViewerUi.iconButton(this, R.drawable.ic_play, R.string.viewer_video_play);
        playBtn.setOnClickListener(v -> togglePlay());
        bottom.addView(playBtn);

        curTime = timeLabel();
        curTime.setText("0:00");
        bottom.addView(curTime);

        seekBar = new SeekBar(this);
        seekBar.setMax(1);
        seekBar.setProgress(0);
        styleSeekBar(seekBar);
        // fix 48dp magassag: konnyen eltalalhato es rendesen kirajzolt csuszka
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1f);
        slp.leftMargin = Ui.dp(this, 4);
        slp.rightMargin = Ui.dp(this, 4);
        bottom.addView(seekBar, slp);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    curTime.setText(formatTime(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                userSeeking = true;
                handler.removeCallbacks(hideRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                int p = sb.getProgress();
                if (prepared) {
                    completed = false;
                    doSeek(p);
                }
                if (prepared && isPlaying()) {
                    updatePlayUi(true);
                    scheduleHide();
                }
            }
        });

        totalTime = timeLabel();
        totalTime.setText("0:00");
        bottom.addView(totalTime);

        rotateBtn = ViewerUi.iconButton(this, R.drawable.ic_refresh, R.string.viewer_video_rotate);
        rotateBtn.setOnClickListener(v -> toggleOrientation());
        bottom.addView(rotateBtn);

        bottomBar = bottom;
        FrameLayout.LayoutParams bblp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bblp.gravity = Gravity.BOTTOM;
        root.addView(bottomBar, bblp);

        setContentView(root);
    }

    private TextView timeLabel() {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(Ui.dp(this, 42));
        t.setSingleLine(true);
        return t;
    }

    /** Sajat csuszka: vekony sav (feher hatar, accent kitoltes) es feher korong. */
    private void styleSeekBar(SeekBar sb) {
        int h = Ui.dp(this, 48);
        int trackH = Ui.dp(this, 4);
        int inset = (h - trackH) / 2;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x55FFFFFF);
        bg.setCornerRadius(trackH / 2f);
        GradientDrawable prog = new GradientDrawable();
        prog.setColor(getColor(R.color.accent));
        prog.setCornerRadius(trackH / 2f);
        LayerDrawable ld = new LayerDrawable(new Drawable[]{bg, prog});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        ld.setLayerInset(0, 0, inset, 0, inset);
        ld.setLayerInset(1, 0, inset, 0, inset);
        sb.setProgressDrawable(ld);

        int ts = Ui.dp(this, 16);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(Color.WHITE);
        thumb.setSize(ts, ts);
        sb.setThumb(thumb);
        sb.setThumbOffset(0);
        sb.setSplitTrack(false);
    }

    private GradientDrawable roundedBackground(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Ui.dp(this, radiusDp));
        return g;
    }

    private void setupIntent() {
        Intent in = getIntent();
        uri = in == null ? null : in.getData();
        if (uri == null) {
            showErrorBox();
            return;
        }
        String scheme = uri.getScheme();
        if (!"content".equals(scheme) && !"file".equals(scheme)) {
            showErrorBox();
            return;
        }
        mime = in.getType();
        if (TextUtils.isEmpty(mime)) {
            mime = LocalFiles.mimeType(this, uri);
        }
        titleView.setText(LocalFiles.displayName(this, uri));
        if (findExternalHandler() == null) {
            externalBtn.setVisibility(View.GONE);
        }
        if (surfaceReady && player == null && !hasError) {
            createPlayer(surfaceHolder);
        }
    }

    // ---- SurfaceHolder.Callback ----

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceHolder = holder;
        surfaceReady = true;
        if (player != null) {
            try {
                player.setDisplay(holder);
            } catch (Throwable ignored) {
            }
            if (wasPlaying && prepared && resumed && !completed && !hasError) {
                wasPlaying = false;
                try {
                    player.start();
                    updatePlayUi(true);
                    scheduleHide();
                } catch (Throwable ignored) {
                }
            }
        } else if (uri != null && !hasError && isPlayableScheme(uri)) {
            createPlayer(holder);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surfaceHolder = holder;
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (player != null) {
            try {
                if (isPlaying()) {
                    resumePos = getPosition();
                    wasPlaying = true;
                    player.pause();
                    updatePlayUi(false);
                }
                player.setDisplay(null);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isPlayableScheme(Uri u) {
        String s = u.getScheme();
        return "content".equals(s) || "file".equals(s);
    }

    private void createPlayer(SurfaceHolder holder) {
        try {
            final MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            mp.setDataSource(this, uri);
            mp.setDisplay(holder);
            mp.setOnPreparedListener(p -> onPrepared(p));
            mp.setOnCompletionListener(p -> onCompletion());
            mp.setOnErrorListener((p, what, extra) -> {
                showErrorBox();
                return true;
            });
            mp.prepareAsync();
        } catch (Throwable t) {
            releasePlayer();
            showErrorBox();
        }
    }

    private void onPrepared(MediaPlayer mp) {
        if (isFinishing() || isDestroyed() || mp != player) {
            return;
        }
        prepared = true;
        hasError = false;
        completed = false;
        durationMs = mp.getDuration();
        if (durationMs > 0) {
            seekBar.setMax(durationMs);
            totalTime.setText(formatTime(durationMs));
        } else {
            totalTime.setText("--:--");
        }
        int vw = mp.getVideoWidth();
        int vh = mp.getVideoHeight();
        if (vw > 0 && vh > 0) {
            surfaceView.setAspect((float) vw / (float) vh);
        }
        loadingBox.setVisibility(View.GONE);
        errorBox.setVisibility(View.GONE);
        int startAt = resumePos;
        resumePos = 0;
        if (resumed) {
            try {
                mp.start();
            } catch (Throwable t) {
                showErrorBox();
                return;
            }
            // inditas utan ugrunk a mentett poziciora (forgatas / visszateres)
            if (startAt > 0 && (durationMs <= 0 || startAt < durationMs)) {
                doSeek(startAt);
            }
            updatePlayUi(true);
            setBarsVisible(true);
            scheduleHide();
        } else {
            wasPlaying = true;
            if (startAt > 0 && (durationMs <= 0 || startAt < durationMs)) {
                doSeek(startAt);
            }
            updatePlayUi(false);
        }
    }

    private void onCompletion() {
        completed = true;
        updatePlayUi(false);
        if (durationMs > 0) {
            if (seekBar.getMax() != durationMs) {
                seekBar.setMax(durationMs);
            }
            seekBar.setProgress(durationMs);
            curTime.setText(formatTime(durationMs));
        }
        setBarsVisible(true);
        handler.removeCallbacks(hideRunnable);
    }

    private void releasePlayer() {
        MediaPlayer p = player;
        player = null;
        prepared = false;
        if (p != null) {
            try {
                p.reset();
            } catch (Throwable ignored) {
            }
            try {
                p.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private void showErrorBox() {
        prepared = false;
        hasError = true;
        completed = false;
        handler.removeCallbacks(hideRunnable);
        loadingBox.setVisibility(View.GONE);
        centerPlay.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        errorBox.setVisibility(View.VISIBLE);
        setBarsVisible(true);
        releasePlayer();
    }

    // ---- player vezerles ----

    private boolean isPlaying() {
        if (player == null || !prepared) {
            return false;
        }
        try {
            return player.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    private int getPosition() {
        if (player == null || !prepared) {
            return 0;
        }
        try {
            return player.getCurrentPosition();
        } catch (Throwable t) {
            return 0;
        }
    }

    private void doSeek(int ms) {
        if (player == null || !prepared) {
            return;
        }
        try {
            // pontos kereses: rovid, egy kulcskockas videoknal is a koppintott helyre ugrik
            player.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
        } catch (Throwable t) {
            try {
                player.seekTo(ms);
            } catch (Throwable ignored) {
            }
        }
    }

    private void updateProgress() {
        if (player == null || !prepared || userSeeking) {
            return;
        }
        int pos = getPosition();
        int dur = durationMs;
        if (dur > 0) {
            if (seekBar.getMax() != dur) {
                seekBar.setMax(dur);
            }
            seekBar.setProgress(Math.max(0, Math.min(pos, dur)));
        }
        curTime.setText(formatTime(pos));
    }

    private void updatePlayUi(boolean playing) {
        playBtn.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        playBtn.setColorFilter(Color.WHITE);
        playBtn.setContentDescription(getString(
                playing ? R.string.viewer_video_pause : R.string.viewer_video_play));
        boolean showCenter = !hasError && prepared && !playing;
        centerPlay.setVisibility(showCenter ? View.VISIBLE : View.GONE);
    }

    private void togglePlay() {
        if (!prepared || hasError || player == null) {
            return;
        }
        if (isPlaying()) {
            try {
                player.pause();
            } catch (Throwable ignored) {
            }
            updatePlayUi(false);
            setBarsVisible(true);
            handler.removeCallbacks(hideRunnable);
        } else {
            if (completed) {
                completed = false;
                doSeek(0);
            }
            try {
                player.start();
            } catch (Throwable t) {
                showErrorBox();
                return;
            }
            updatePlayUi(true);
            setBarsVisible(true);
            scheduleHide();
        }
    }

    private void toggleControls() {
        if (hasError) {
            return;
        }
        if (controlsVisible && isPlaying()) {
            setBarsVisible(false);
            handler.removeCallbacks(hideRunnable);
        } else {
            setBarsVisible(true);
            if (isPlaying()) {
                scheduleHide();
            }
        }
    }

    private void setBarsVisible(boolean visible) {
        controlsVisible = visible;
        topBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(visible && !hasError ? View.VISIBLE : View.GONE);
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideRunnable);
        if (prepared && !hasError && isPlaying()) {
            handler.postDelayed(hideRunnable, HIDE_DELAY_MS);
        }
    }

    private void toggleOrientation() {
        int cur = getResources().getConfiguration().orientation;
        if (cur == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        if (isPlaying()) {
            scheduleHide();
        }
    }

    private ResolveInfo findExternalHandler() {
        if (uri == null) {
            return null;
        }
        try {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, TextUtils.isEmpty(mime) ? "video/*" : mime);
            List<ResolveInfo> list = getPackageManager()
                    .queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo ri : list) {
                if (ri.activityInfo != null
                        && !getPackageName().equals(ri.activityInfo.packageName)) {
                    return ri;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Videolejatszas hiba eseten: megprobaljuk atadni egy masik (kulso) lejatszonak. */
    private void openExternally() {
        ResolveInfo ri = findExternalHandler();
        if (ri == null) {
            Toast.makeText(this, R.string.no_app_to_open, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, TextUtils.isEmpty(mime) ? "video/*" : mime);
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            view.setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
            startActivity(view);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_app_to_open, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, R.string.no_app_to_open, Toast.LENGTH_SHORT).show();
        }
    }

    private static String formatTime(int ms) {
        int total = Math.max(0, ms) / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        handler.post(tickRunnable);
        if (wasPlaying && prepared && !hasError && !completed && player != null && surfaceReady) {
            wasPlaying = false;
            try {
                player.start();
            } catch (Throwable ignored) {
            }
            updatePlayUi(true);
            scheduleHide();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (player != null) {
            if (prepared) {
                resumePos = getPosition();
            }
            wasPlaying = isPlaying();
            if (wasPlaying) {
                try {
                    player.pause();
                } catch (Throwable ignored) {
                }
                updatePlayUi(false);
            }
        }
        handler.removeCallbacks(tickRunnable);
        handler.removeCallbacks(hideRunnable);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        int pos = resumePos;
        if (player != null && prepared) {
            pos = getPosition();
        }
        outState.putInt(STATE_POS, pos);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        super.onDestroy();
    }

    /** SurfaceView, amely a video eredeti aranyat tartva meretezi magat (letterbox). */
    private static class AspectSurfaceView extends SurfaceView {
        private float aspect = 0f; // szelesseg / magassag

        AspectSurfaceView(Context context) {
            super(context);
        }

        void setAspect(float a) {
            if (a > 0f && Math.abs(a - aspect) > 0.0001f) {
                aspect = a;
                requestLayout();
                invalidate();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int aw = MeasureSpec.getSize(widthMeasureSpec);
            int ah = MeasureSpec.getSize(heightMeasureSpec);
            if (aspect > 0f && aw > 0 && ah > 0) {
                int w;
                int h;
                if (aw / (float) ah > aspect) {
                    h = ah;
                    w = Math.round(h * aspect);
                } else {
                    w = aw;
                    h = Math.round(w / aspect);
                }
                setMeasuredDimension(w, h);
            } else {
                setMeasuredDimension(aw, ah);
            }
        }
    }
}
