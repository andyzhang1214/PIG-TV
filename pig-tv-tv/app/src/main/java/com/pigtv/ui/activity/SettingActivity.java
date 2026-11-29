package com.pigtv.ui.activity;

import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.widget.TextView;

import androidx.viewpager.widget.ViewPager;

import com.pigtv.R;
import com.pigtv.api.ApiConfig;
import com.pigtv.base.BaseActivity;
import com.pigtv.base.BaseLazyFragment;
import com.pigtv.ui.adapter.SettingPageAdapter;
import com.pigtv.ui.fragment.ModelSettingFragment;
import com.pigtv.util.AppManager;
import com.pigtv.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.List;

/**
 * 配置中心。
 *
 * v8 新版把左侧那 4 个分组索引去掉了：整页就是 4 组 10 行，组头本身在页面上，
 * 再放一列目录等于把同一份东西写两遍，还占掉 182mm 的宽度。
 * ViewPager 留着（只有一页），ModelSettingFragment 那一坨 Hawk 读写和弹窗
 * 都挂在它的生命周期上，不折腾。
 */
public class SettingActivity extends BaseActivity {
    private ViewPager mViewPager;
    private final List<BaseLazyFragment> fragments = new ArrayList<>();
    private final Handler mHandler = new Handler();
    private String homeSourceKey;
    private String currentApi;
    private String currentLive;
    private int homeRec;
    private int dnsOpt;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_setting;
    }

    @Override
    protected void init() {
        initView();
        initData();
    }

    private void initView() {
        mViewPager = findViewById(R.id.mViewPager);
        TextView meta = findViewById(R.id.tvSetMeta);
        if (meta != null) {
            meta.setText(getString(R.string.v8_setting_meta,
                    ModelSettingFragment.GROUP_COUNT, ModelSettingFragment.ROW_COUNT));
        }
    }

    private void initData() {
        currentApi = Hawk.get(HawkConfig.API_URL, "");
        currentLive = Hawk.get(HawkConfig.LIVE_URL, "");
        homeSourceKey = ApiConfig.get().getHomeSourceBean().getKey();
        homeRec = Hawk.get(HawkConfig.HOME_REC, 0);
        dnsOpt = Hawk.get(HawkConfig.DOH_URL, 0);

        fragments.add(ModelSettingFragment.newInstance());
        mViewPager.setAdapter(new SettingPageAdapter(getSupportFragmentManager(), fragments));
        mViewPager.setCurrentItem(0);

        // 焦点落在第一行（「配置地址」）：等那页挂上去再要，早一帧拿到的是空 FrameLayout
        mViewPager.postDelayed(new Runnable() {
            @Override
            public void run() {
                BaseLazyFragment f = fragments.isEmpty() ? null : fragments.get(0);
                if (f instanceof ModelSettingFragment) {
                    ((ModelSettingFragment) f).focusFirst();
                }
            }
        }, 120);
    }

    // ------------------------------------------------------------------
    //  调试模式的隐藏入口：连按 4 个「0」。新版调试项已经常显，
    //  这套按键保留着是为了旧习惯
    // ------------------------------------------------------------------
    public interface DevModeCallback {
        void onChange();
    }

    public static DevModeCallback callback = null;

    private String devMode = "";

    private final Runnable mDevModeRun = new Runnable() {
        @Override
        public void run() {
            devMode = "";
        }
    };

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_0) {
            mHandler.removeCallbacks(mDevModeRun);
            devMode += "0";
            mHandler.postDelayed(mDevModeRun, 200);
            if (devMode.length() >= 4 && callback != null) {
                callback.onChange();
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        boolean sourceChanged = (homeSourceKey != null && !homeSourceKey.equals(Hawk.get(HawkConfig.HOME_API, "")))
                || !currentApi.equals(Hawk.get(HawkConfig.API_URL, ""))
                || !currentLive.equals(Hawk.get(HawkConfig.LIVE_URL, ""))
                || homeRec != Hawk.get(HawkConfig.HOME_REC, 0)
                || dnsOpt != Hawk.get(HawkConfig.DOH_URL, 0);
        if (sourceChanged) {
            AppManager.getInstance().finishAllActivity();
            // 接口没变、只改了别的：可以吃缓存回首页；接口变了必须重建
            if (currentApi.equals(Hawk.get(HawkConfig.API_URL, ""))) {
                Bundle bundle = new Bundle();
                bundle.putBoolean("useCache", true);
                jumpActivity(HomeActivity.class, bundle);
            } else {
                jumpActivity(HomeActivity.class);
            }
        } else {
            super.onBackPressed();
        }
    }
}
