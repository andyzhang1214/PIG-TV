package com.pigtv.ui.fragment;

import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;

import com.orhanobut.hawk.Hawk;
import com.pigtv.R;
import com.pigtv.base.BaseActivity;
import com.pigtv.base.BaseLazyFragment;
import com.pigtv.ui.activity.SettingActivity;
import com.pigtv.ui.adapter.SelectDialogAdapter;
import com.pigtv.ui.dialog.ApiDialog;
import com.pigtv.ui.dialog.MediaSettingDialog;
import com.pigtv.ui.dialog.ResetDialog;
import com.pigtv.ui.dialog.SelectDialog;
import com.pigtv.util.FastClickCheckUtil;
import com.pigtv.util.HawkConfig;
import com.pigtv.util.PlayerHelper;
import com.pigtv.widget.V8Switch;

import org.greenrobot.eventbus.EventBus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;

/**
 * 配置中心（v8 新版）。
 *
 * 老版是「左侧 4 个 tab 当索引 + 右侧 26 行平铺」，每行点下去再弹一个
 * SetTextDialog 选值；新版是单列 4 组 10 行：布尔项行内一枚开关，OK 就拨；
 * 只有两项的枚举项给分段胶囊，← → 换值；多档的（画面比例）才保留弹窗。
 *
 * 点播端和直播端用的是同一套骨架（行也是同一套代码拼的），差别只在
 * 组名和行内容：这边「接口」组管片源，「显示」组管明暗和语言。
 */
public class ModelSettingFragment extends BaseLazyFragment {

    public static final int GROUP_COUNT = 4;
    public static final int ROW_COUNT = 10;

    private static final String ACCENT = "#FFC24A";
    private static final String DANGER = "#FF7B77";

    private LinearLayout setRows;

    public static ModelSettingFragment newInstance() {
        return new ModelSettingFragment().setArguments();
    }

    public ModelSettingFragment setArguments() {
        return this;
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_model;
    }

    @Override
    protected void init() {
        setRows = findViewById(R.id.setRows);
        buildRows();
        SettingActivity.callback = new SettingActivity.DevModeCallback() {
            @Override
            public void onChange() {
            }
        };
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        SettingActivity.callback = null;
    }

    public void focusFirst() {
        if (setRows == null) return;
        for (int i = 0; i < setRows.getChildCount(); i++) {
            View v = setRows.getChildAt(i);
            if (v.isFocusable()) {
                v.requestFocus();
                return;
            }
        }
    }

    // =====================================================================
    //  版面
    // =====================================================================

    private void buildRows() {
        setRows.removeAllViews();

        addGroup("接口", "先配源，再看片");
        addAction(R.drawable.v8_ic_source, "配置地址", "点开换接口，换完首页要重载才生效",
                apiLabel(), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        FastClickCheckUtil.check(v);
                        showApiDialog();
                    }
                });
        addSwitch(R.drawable.v8_ic_speed, "首页显示源名称",
                "顶栏那枚胶囊显示当前源名字", HawkConfig.HOME_SHOW_SOURCE, false);

        addGroup("播放", "卡顿、没声音先看这里");
        addSegment(R.drawable.v8_ic_play, "播放器", "IJK 兼容老片子，EXO 起播更快",
                new String[]{"EXO", "IJK"}, new int[]{2, 1}, HawkConfig.PLAY_TYPE, 2, false);
        addAction(R.drawable.v8_ic_ratio, "解码 · 渲染", "花屏切软解；4K 卡顿用硬解",
                PlayerHelper.getRenderName(Hawk.get(HawkConfig.PLAY_RENDER, 0)), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        FastClickCheckUtil.check(v);
                        new MediaSettingDialog(mActivity).show();
                    }
                });
        addAction(R.drawable.v8_ic_ratio, "画面比例", "片头片尾被切、画面有黑边时换一档",
                PlayerHelper.getScaleName(Hawk.get(HawkConfig.PLAY_SCALE, 0)), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        FastClickCheckUtil.check(v);
                        showScaleDialog();
                    }
                });
        addSwitch(R.drawable.v8_ic_wrench, "视频净化",
                "去掉解析页里的浮层广告，个别站开了会黑屏", HawkConfig.VIDEO_PURIFY, true);

        addGroup("显示", "电视多大，界面就铺多满");
        // 点播端目前只有深色一套主题（UI_MODE 那两个键不存在），
        // 这一格放「搜索结果样式」—— 真会改观感、而且一直有人问在哪调
        addSegment(R.drawable.v8_ic_sun, "搜索结果样式", "缩略图一眼认片，列表能多看两行字",
                new String[]{"列表", "缩略图"}, new int[]{0, 1},
                HawkConfig.SEARCH_VIEW, 0, false);
        addSegment(R.drawable.v8_ic_clock_line, "界面语言", "英文只影响界面词，片子标题不动",
                new String[]{"中文", "English"}, new int[]{0, 1},
                HawkConfig.HOME_LOCALE, 0, true);

        addGroup("高级", "改坏了就恢复默认");
        addSwitch(R.drawable.v8_ic_play, "调试模式",
                "显示请求日志与解码信息，排障时再开", HawkConfig.DEBUG_OPEN, false);
        addDanger(R.drawable.v8_ic_reset, "恢复默认设置",
                "清掉接口、播放与显示偏好，观看记录都保留", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        FastClickCheckUtil.check(v);
                        new ResetDialog(mActivity).show();
                    }
                });
    }

    /** 「接口」那一行的值：有自定义名字就「名字 · 地址」，否则只显示地址 */
    private String apiLabel() {
        String url = Hawk.get(HawkConfig.API_URL, "");
        String name = Hawk.get(HawkConfig.API_NAME, "");
        boolean hasName = name != null && !name.trim().isEmpty();
        if (!hasName) return url == null || url.isEmpty() ? "未配置" : url;
        if (url == null || url.isEmpty()) return name.trim();
        return name.trim() + " · " + url;
    }

    // ---------------- 组头 ----------------

    private void addGroup(String title, String sub) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);
        row.setFocusable(false);
        row.setClickable(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(R.dimen.v8_setgroup_h);
        lp.bottomMargin = px(R.dimen.v8_setrow_gap);
        row.setLayoutParams(lp);

        TextView t = new TextView(mContext);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setgroup_title));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.parseColor("#FFF2F1F3"));
        t.setIncludeFontPadding(false);
        row.addView(t);

        TextView s = new TextView(mContext);
        s.setText(sub);
        s.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setgroup_sub));
        s.setTextColor(Color.parseColor("#8CFFFFFF"));
        s.setIncludeFontPadding(false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = px(R.dimen.v8_setrow_icon_gap);
        sp.bottomMargin = px(R.dimen.v8_setrow_gap) / 2;
        s.setLayoutParams(sp);
        row.addView(s);

        setRows.addView(row);
    }

    // ---------------- 行骨架 ----------------

    private LinearLayout addRow(int iconRes, String title, String desc, String titleColor) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.v8_set_row_bg);
        row.setFocusable(true);
        row.setFocusableInTouchMode(false);
        row.setClickable(true);
        row.setPadding(px(R.dimen.v8_setrow_pad), 0, px(R.dimen.v8_setrow_pad), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, px(R.dimen.v8_setrow_h));
        lp.bottomMargin = px(R.dimen.v8_setrow_gap);
        row.setLayoutParams(lp);

        ImageView icon = new ImageView(mContext);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                px(R.dimen.v8_setrow_icon_box), px(R.dimen.v8_setrow_icon_box));
        icon.setLayoutParams(ilp);
        icon.setImageResource(iconRes);
        icon.setBackgroundResource(R.drawable.v8_set_icon_bg);
        int in = px(R.dimen.v8_setrow_icon_box) / 4;
        icon.setPadding(in, in, in, in);
        icon.setDuplicateParentStateEnabled(true);
        icon.setImageTintList(ContextCompat.getColorStateList(mContext, R.color.v8_set_ico_tint));
        row.addView(icon);

        LinearLayout col = new LinearLayout(mContext);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = px(R.dimen.v8_setrow_icon_gap);
        col.setLayoutParams(clp);
        // duplicateParentState 只认「直接父级」：标题在 col 里，col 不接这一棒的话
        // 标题永远拿不到行的 focused，行变白底时标题还是浅字 = 看不见
        col.setDuplicateParentStateEnabled(true);

        TextView t = new TextView(mContext);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setrow_title));
        // 行获焦整块反白：标题必须跟着吃 focused 状态转深色，否则白底白字
        t.setDuplicateParentStateEnabled(true);
        t.setTextColor(titleColor == null
                ? ContextCompat.getColorStateList(mContext, R.color.v8_row_title_tx)
                : ColorStateList.valueOf(Color.parseColor(titleColor)));
        t.setIncludeFontPadding(false);
        col.addView(t);

        TextView d = new TextView(mContext);
        d.setText(desc);
        d.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setrow_desc));
        d.setDuplicateParentStateEnabled(true);
        d.setTextColor(ContextCompat.getColorStateList(mContext, R.color.v8_row_desc_tx));
        d.setIncludeFontPadding(false);
        d.setMaxLines(1);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dp.topMargin = px(R.dimen.v8_setrow_gap) / 2;
        d.setLayoutParams(dp);
        col.addView(d);

        row.addView(col);
        setRows.addView(row);
        return row;
    }

    // ---------------- 开关项 ----------------

    private void addSwitch(int iconRes, String title, String desc, final String key, final boolean def) {
        LinearLayout row = addRow(iconRes, title, desc, null);
        final V8Switch sw = new V8Switch(mContext);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                px(R.dimen.v8_setswitch_w), px(R.dimen.v8_setswitch_h));
        sw.setLayoutParams(lp);
        sw.setColors(Color.parseColor(ACCENT), Color.parseColor("#26FFFFFF"), Color.WHITE);
        sw.setChecked(Hawk.get(key, def), false);
        row.addView(sw);
        // 行获焦整块反白，开关得跟着换配色（淡黑轨道 + 深色滑块）
        row.setOnFocusChangeListener((v, hasFocus) -> sw.setRowFocused(hasFocus));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                boolean nv = !sw.isChecked();
                Hawk.put(key, nv);
                sw.setChecked(nv, true);
            }
        });
    }

    // ---------------- 分段项 ----------------

    private void addSegment(int iconRes, String title, String desc, String[] labels, final int[] values,
                            final String key, final int def, final boolean restart) {
        LinearLayout row = addRow(iconRes, title, desc, null);
        final LinearLayout seg = new LinearLayout(mContext);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(seg);

        final TextView[] items = new TextView[labels.length];
        final int[] cur = {Hawk.get(key, def)};
        for (int i = 0; i < labels.length; i++) {
            TextView item = new TextView(mContext);
            item.setText(labels[i]);
            item.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setseg_tx));
            item.setTextColor(ContextCompat.getColorStateList(mContext, R.color.v8_seg_tx));
            item.setBackgroundResource(R.drawable.v8_seg_item_bg);
            item.setGravity(Gravity.CENTER);
            item.setIncludeFontPadding(false);
            item.setPadding(px(R.dimen.v8_setseg_pad), 0, px(R.dimen.v8_setseg_pad), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, px(R.dimen.v8_setseg_h));
            if (i > 0) lp.leftMargin = px(R.dimen.v8_setrow_gap);
            item.setLayoutParams(lp);
            // 行获焦变白底时，未选中的那一档要转成深色玻璃底，不然看不见
            item.setSelected(cur[0] == values[i]);
            seg.addView(item);
            items[i] = item;
        }

        // 行获焦变白底时，未选中的那一档要转成深色玻璃底，不然白底白字看不见。
        // 用 activated 而不是 duplicateParentState：后者会把 item 自己的 selected
        // 一起覆盖掉，琥珀色的选中态就没了
        row.setOnFocusChangeListener((v, hasFocus) -> {
            for (TextView it : items) it.setActivated(hasFocus);
        });
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int idx = indexOf(values, cur[0]);
                applySegment(key, values, items, cur, (idx + 1) % values.length, restart);
            }
        });
        row.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                boolean left = keyCode == KeyEvent.KEYCODE_DPAD_LEFT;
                boolean right = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (!left && !right) return false;
                int idx = indexOf(values, cur[0]);
                if (left && idx > 0) applySegment(key, values, items, cur, idx - 1, restart);
                if (right && idx < values.length - 1) applySegment(key, values, items, cur, idx + 1, restart);
                return true;
            }
        });
    }

    private void applySegment(String key, int[] values, TextView[] items, int[] cur, int idx, boolean restart) {
        int old = cur[0];
        cur[0] = values[idx];
        for (int i = 0; i < items.length; i++) {
            items[i].setSelected(values[i] == cur[0]);
        }
        Hawk.put(key, cur[0]);
        if (restart && old != cur[0]) {
            reloadActivity();
        }
    }

    private static int indexOf(int[] arr, int value) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == value) return i;
        }
        return 0;
    }

    // ---------------- 值 + › 的行 ----------------

    private void addAction(int iconRes, String title, String desc, String value, View.OnClickListener l) {
        LinearLayout row = addRow(iconRes, title, desc, null);
        TextView v = new TextView(mContext);
        v.setText(value);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setrow_title));
        v.setIncludeFontPadding(false);
        v.setDuplicateParentStateEnabled(true);
        v.setTextColor(ContextCompat.getColorStateList(mContext, R.color.v8_flt_pill_tx));
        v.setMaxLines(1);
        row.addView(v);

        TextView chev = new TextView(mContext);
        chev.setText("›");
        chev.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setrow_title));
        chev.setIncludeFontPadding(false);
        chev.setDuplicateParentStateEnabled(true);
        chev.setTextColor(ContextCompat.getColorStateList(mContext, R.color.v8_flt_pill_tx));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = px(R.dimen.v8_setrow_gap) * 2;
        chev.setLayoutParams(clp);
        row.addView(chev);

        row.setOnClickListener(l);
    }

    private void addDanger(int iconRes, String title, String desc, View.OnClickListener l) {
        LinearLayout row = addRow(iconRes, title, desc, DANGER);
        View icon = row.getChildAt(0);
        icon.setBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#1FFF605C")));
        TextView chev = new TextView(mContext);
        chev.setText("›");
        chev.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(R.dimen.v8_setrow_title));
        chev.setIncludeFontPadding(false);
        chev.setDuplicateParentStateEnabled(true);
        chev.setTextColor(ContextCompat.getColorStateList(mContext, R.color.v8_flt_pill_tx));
        row.addView(chev);
        row.setOnClickListener(l);
    }

    // ---------------- 接口 / 画面比例（多档，保留弹窗） ----------------

    private void showApiDialog() {
        ApiDialog dialog = new ApiDialog(mActivity);
        EventBus.getDefault().register(dialog);
        dialog.setOnListener(new ApiDialog.OnListener() {
            @Override
            public void onchange(String api) {
                Hawk.put(HawkConfig.API_URL, api);
                buildRows();
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (mActivity instanceof BaseActivity) {
                    ((BaseActivity) mActivity).hideSystemUI(true);
                }
                EventBus.getDefault().unregister(dialog);
            }
        });
        dialog.show();
    }

    private void showScaleDialog() {
        int defaultPos = Hawk.get(HawkConfig.PLAY_SCALE, 0);
        ArrayList<Integer> values = new ArrayList<>();
        for (int i = 0; i <= 5; i++) values.add(i);
        final SelectDialog<Integer> dialog = new SelectDialog<>(mActivity);
        dialog.setTip(getString(R.string.dia_ratio));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
            @Override
            public void click(Integer value, int pos) {
                Hawk.put(HawkConfig.PLAY_SCALE, value);
                dialog.dismiss();
                buildRows();
            }

            @Override
            public String getDisplay(Integer val) {
                return PlayerHelper.getScaleName(val);
            }
        }, new DiffUtil.ItemCallback<Integer>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull Integer o, @NonNull @NotNull Integer n) {
                return o.intValue() == n.intValue();
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull Integer o, @NonNull @NotNull Integer n) {
                return o.intValue() == n.intValue();
            }
        }, values, defaultPos);
        dialog.show();
    }

    // ---------------- 工具 ----------------

    private int px(int dimenRes) {
        return mContext.getResources().getDimensionPixelSize(dimenRes);
    }

    private int attr(int attrRes) {
        TypedValue tv = new TypedValue();
        mContext.getTheme().resolveAttribute(attrRes, tv, true);
        if (tv.resourceId != 0) return ContextCompat.getColor(mContext, tv.resourceId);
        return tv.data;
    }

    private void reloadActivity() {
        if (mActivity == null) return;
        Intent intent = mActivity.getPackageManager().getLaunchIntentForPackage(mActivity.getPackageName());
        if (intent == null) return;
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        mActivity.startActivity(intent);
    }
}
