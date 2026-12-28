package me.gabix.mvpbrowser;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

/**
 * Nagyithato kepnezet a kepnezegetohoz:
 * - ket ujjas csippentes (1x..5x, az ujjak kozotti pont korul),
 * - dupla koppintas (be/ki nagyitas animacioval),
 * - huzas nagyitott allapotban (pazazas, a kep szenyeihez igazitva),
 * - vizszintes huzas/legyintes nagyitas nelkul: lapozas (elozo/kovetkezo kep),
 * - egy koppintas: a felulet (cimsav) ki/be kapcsolasa.
 */
public class ZoomImageView extends ImageView {

    public interface Listener {
        void onTap();
        void onSwipe(int direction);
    }

    private static final float MAX_ZOOM = 5f;
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private final int touchSlop;
    private final int minFling;

    private Listener listener;
    private float zoom = 1f;      // relativ nagyitas a kepernyohoz illesztett alapmerethez
    private float tx;
    private float ty;
    private float baseScale = 1f;
    private float drawW;
    private float drawH;

    private float downX;
    private float downY;
    private float lastX;
    private float lastY;
    private boolean dragging;
    private boolean pinching;
    private ValueAnimator animator;

    public ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        setBackgroundColor(0xFF000000);
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity() * 3;
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                cancelAnim();
                pinching = true;
                dragging = false;
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                applyScale(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector detector) {
                pinching = false;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) {
                    listener.onTap();
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (pinching) {
                    return false;
                }
                float target = zoom > 1.05f ? 1f : DOUBLE_TAP_ZOOM;
                zoomTo(target, e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null || listener == null || zoom > 1.02f) {
                    return false;
                }
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(velocityX) > Math.abs(velocityY) * 1.4f
                        && Math.abs(velocityX) > minFling
                        && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    // balra huzas -> kovetkezo kep, jobbra -> elozo
                    listener.onSwipe(dx < 0 ? 1 : -1);
                    return true;
                }
                return false;
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** Uj kep beallitasa: a nagyitas es a pozicio visszaall a kezdeti allapotba. */
    public void setImage(Drawable d) {
        cancelAnim();
        zoom = 1f;
        tx = 0f;
        ty = 0f;
        dragging = false;
        setImageDrawable(d);
        recomputeBase();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeBase();
    }

    private void recomputeBase() {
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) {
            return;
        }
        drawW = d.getIntrinsicWidth();
        drawH = d.getIntrinsicHeight();
        if (drawW <= 0 || drawH <= 0) {
            drawW = vw;
            drawH = vh;
        }
        baseScale = Math.min(vw / drawW, vh / drawH);
        // a kepernyonel kisebb kepet nem nagyitjuk fel (ne legyen homalyos)
        if (baseScale > 1f) {
            baseScale = 1f;
        }
        clamp();
        applyMatrix();
    }

    private void applyMatrix() {
        Drawable d = getDrawable();
        if (d == null || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        float s = baseScale * zoom;
        float cx = getWidth() / 2f + tx;
        float cy = getHeight() / 2f + ty;
        matrix.reset();
        matrix.postScale(s, s);
        matrix.postTranslate(cx - drawW * s / 2f, cy - drawH * s / 2f);
        setImageMatrix(matrix);
    }

    private void clamp() {
        if (zoom <= 1.001f) {
            zoom = Math.min(zoom, 1f);
            tx = 0f;
            ty = 0f;
            return;
        }
        float vw = getWidth();
        float vh = getHeight();
        float s = baseScale * zoom;
        float maxX = Math.max(0f, (drawW * s - vw) / 2f);
        float maxY = Math.max(0f, (drawH * s - vh) / 2f);
        if (tx > maxX) {
            tx = maxX;
        } else if (tx < -maxX) {
            tx = -maxX;
        }
        if (ty > maxY) {
            ty = maxY;
        } else if (ty < -maxY) {
            ty = -maxY;
        }
    }

    private void applyScale(float factor, float focusX, float focusY) {
        float newZoom = zoom * factor;
        if (newZoom > MAX_ZOOM) {
            newZoom = MAX_ZOOM;
        }
        if (newZoom < 1f) {
            newZoom = 1f;
        }
        if (Math.abs(newZoom - zoom) < 0.0001f) {
            return;
        }
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        // a ket ujj kozotti kepont helyben marad
        float oldS = baseScale * zoom;
        float ix = (focusX - (cx + tx)) / oldS;
        float iy = (focusY - (cy + ty)) / oldS;
        float newS = baseScale * newZoom;
        tx = focusX - cx - ix * newS;
        ty = focusY - cy - iy * newS;
        zoom = newZoom;
        clamp();
        applyMatrix();
    }

    private void zoomTo(float targetZoom, float focusX, float focusY) {
        cancelAnim();
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        final float startZoom = zoom;
        final float startTx = tx;
        final float startTy = ty;
        final float endTx;
        final float endTy;
        if (targetZoom <= 1.001f) {
            endTx = 0f;
            endTy = 0f;
        } else {
            float s = baseScale * zoom;
            float ix = (focusX - (cx + tx)) / s;
            float iy = (focusY - (cy + ty)) / s;
            float ns = baseScale * targetZoom;
            float x = focusX - cx - ix * ns;
            float y = focusY - cy - iy * ns;
            float maxX = Math.max(0f, (drawW * ns - getWidth()) / 2f);
            float maxY = Math.max(0f, (drawH * ns - getHeight()) / 2f);
            endTx = Math.max(-maxX, Math.min(maxX, x));
            endTy = Math.max(-maxY, Math.min(maxY, y));
        }
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(220);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            zoom = startZoom + (targetZoom - startZoom) * f;
            tx = startTx + (endTx - startTx) * f;
            ty = startTy + (endTy - startTy) * f;
            if (targetZoom <= 1.001f && f >= 0.999f) {
                zoom = 1f;
                tx = 0f;
                ty = 0f;
            }
            applyMatrix();
        });
        animator.start();
    }

    private void cancelAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getDrawable() == null) {
            return true;
        }
        scaleDetector.onTouchEvent(ev);
        if (!scaleDetector.isInProgress()) {
            gestureDetector.onTouchEvent(ev);
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelAnim();
                downX = lastX = ev.getX();
                downY = lastY = ev.getY();
                dragging = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress() && ev.getPointerCount() == 1 && zoom > 1.001f) {
                    float x = ev.getX();
                    float y = ev.getY();
                    if (!dragging) {
                        if (Math.hypot(x - downX, y - downY) > touchSlop) {
                            dragging = true;
                            lastX = downX;
                            lastY = downY;
                        }
                    }
                    if (dragging) {
                        tx += x - lastX;
                        ty += y - lastY;
                        lastX = x;
                        lastY = y;
                        clamp();
                        applyMatrix();
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                break;
            default:
                break;
        }
        return true;
    }
}
