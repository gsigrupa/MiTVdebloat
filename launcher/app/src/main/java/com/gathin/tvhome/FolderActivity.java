package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The folder tile's panel (config.json "folder_apps"): the folder's apps as banners on a dimmed Home. OK opens
 * one, Back closes the panel. Nothing is stored here; the list is read from config.json each time.
 */
public class FolderActivity extends Activity {

    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Config.Folder folder = Config.folder(this);
        if (folder == null) {
            finish();
            return;
        }
        density = getResources().getDisplayMetrics().density;
        PackageManager pm = getPackageManager();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xB3000000);
        root.setOnClickListener(v -> finish());

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(28), dp(22), dp(28), dp(26));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(0xF0141418);
        bg.setStroke(Math.max(1, dp(1)), 0x26FFFFFF);
        panel.setBackground(bg);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);

        TextView title = new TextView(this);
        title.setText(folder.label);
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        font(title, R.font.outfit_regular);
        panel.addView(title);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(4), dp(16), dp(4), dp(4));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        scroll.addView(row);
        panel.addView(scroll);

        View first = null;
        for (String pkg : folder.apps) {
            Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
            boolean leanback = launch != null;
            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) continue;
            View tile = tile(pm, pkg, launch, leanback);
            row.addView(tile);
            if (first == null) first = tile;
        }
        if (first == null) {
            finish();
            return;
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.leftMargin = lp.rightMargin = dp(40);
        root.addView(panel, lp);
        setContentView(root);
        first.requestFocus();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private void font(TextView t, int font) {
        try {
            t.setTypeface(getResources().getFont(font));
        } catch (Exception ignored) {
        }
    }

    private View tile(PackageManager pm, String pkg, Intent launch, boolean leanback) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginEnd(dp(18));
        box.setLayoutParams(blp);
        box.setClipChildren(false);

        FrameLayout card = new FrameLayout(this);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(12));
        cbg.setColor(0xFF24242A);
        card.setBackground(cbg);
        card.setClipToOutline(true);
        card.setFocusable(true);
        card.setClickable(true);

        ImageView art = new ImageView(this);
        Drawable banner = null;
        ResolveInfo ri = pm.resolveActivity(launch, 0);
        if (ri != null && ri.activityInfo != null) banner = ri.activityInfo.loadBanner(pm);
        if (banner == null) {
            try {
                banner = pm.getApplicationBanner(pkg);
            } catch (Exception ignored) {
            }
        }
        if (banner != null) {
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setImageDrawable(banner);
            card.addView(art, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            try {
                art.setImageDrawable(pm.getApplicationIcon(pkg));
            } catch (Exception ignored) {
            }
            card.addView(art, new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER));
        }
        box.addView(card, new LinearLayout.LayoutParams(dp(176), dp(99)));

        TextView name = new TextView(this);
        CharSequence label = ri != null ? ri.loadLabel(pm) : pkg;
        name.setText(TextUtils.isEmpty(label) ? pkg : label);
        name.setTextColor(0xCCFFFFFF);
        name.setTextSize(12);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setMaxWidth(dp(176));
        name.setPadding(0, dp(10), 0, 0);
        font(name, R.font.outfit_regular);
        box.addView(name);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(12));
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(2), Color.WHITE);
        card.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? ring : null);
            v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f).setDuration(150).start();
            name.setTextColor(focused ? Color.WHITE : 0xCCFFFFFF);
        });
        final Intent open = new Intent(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        card.setOnClickListener(v -> {
            try {
                startActivity(open);
            } catch (Exception ignored) {
            }
            finish();
        });
        return box;
    }
}
