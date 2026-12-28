package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ImageButton;
import android.widget.ImageView;

/** Kozos feluleti segedek a teljes kepernyos kep- es videonezegetohoz. */
final class ViewerUi {
    private ViewerUi() {
    }

    /** Allapotsav es navigacios sav elrejtese (huzassal atmenetileg elohozhatok). */
    static void hideSystemBars(Activity a) {
        Window w = a.getWindow();
        // a DecorView-t elobb letre kell hozni, kulonben a getInsetsController() null-t ad
        w.getDecorView();
        w.setStatusBarColor(0xFF000000);
        w.setNavigationBarColor(0xFF000000);
        WindowInsetsController c = w.getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
        }
    }

    static int statusBarHeight(Context c) {
        int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? c.getResources().getDimensionPixelSize(id) : Ui.dp(c, 24);
    }

    static int navBarHeight(Context c) {
        int id = c.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? c.getResources().getDimensionPixelSize(id) : Ui.dp(c, 24);
    }

    /** Feher ikonos, kor alaku koppintas-visszajelzesu ikongomb 48dp merettel. */
    static ImageButton iconButton(Context c, int drawableRes, int descRes) {
        ImageButton b = new ImageButton(c);
        b.setImageResource(drawableRes);
        b.setColorFilter(0xFFFFFFFF);
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int p = Ui.dp(c, 12);
        b.setPadding(p, p, p, p);
        Ui.borderless(c, b);
        b.setContentDescription(c.getString(descRes));
        b.setLayoutParams(new ViewGroup.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48)));
        return b;
    }

    /** Felso (top=true) vagy also (top=false) elhalvanyulo fekete sav az vezerlok ala. */
    static GradientDrawable overlayBackground(boolean top) {
        GradientDrawable g = new GradientDrawable(
                top ? GradientDrawable.Orientation.TOP_BOTTOM : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xCC000000, 0x00000000});
        return g;
    }

    static ViewGroup.LayoutParams wrapContent() {
        return new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static android.widget.FrameLayout.LayoutParams centered() {
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        return lp;
    }
}
