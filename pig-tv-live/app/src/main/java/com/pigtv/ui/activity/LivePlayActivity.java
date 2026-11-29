package com.pigtv.ui.activity;

import static xyz.doikki.videoplayer.util.PlayerUtils.stringForTimeVod;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.RequestOptions;
import com.chad.library.adapter.base.BaseQuickAdapter;
import com.pigtv.R;
import com.pigtv.api.ApiConfig;
import com.pigtv.base.App;
import com.pigtv.base.BaseActivity;
import com.pigtv.bean.Epginfo;
import com.pigtv.bean.LiveChannelGroup;
import com.pigtv.callback.LiveEmptyCallback;
import com.pigtv.bean.LiveChannelItem;
import com.pigtv.bean.LiveEpgDate;
import com.pigtv.bean.LivePlayerManager;
import com.pigtv.bean.LiveSettingGroup;
import com.pigtv.bean.LiveSettingItem;
import com.pigtv.event.RefreshEvent;
import com.pigtv.player.controller.LiveController;
import com.pigtv.ui.adapter.ApiHistoryDialogAdapter;
import com.pigtv.ui.adapter.LiveChannelCardAdapter;
import com.pigtv.ui.adapter.LiveChannelGroupAdapter;
import com.pigtv.ui.adapter.LiveChannelItemAdapter;
import com.pigtv.ui.adapter.LiveEpgAdapter;
import com.pigtv.ui.adapter.LiveEpgDateAdapter;
import com.pigtv.ui.adapter.LiveSettingGroupAdapter;
import com.pigtv.ui.adapter.LiveSettingItemAdapter;
import com.pigtv.ui.dialog.ApiHistoryDialog;
import com.pigtv.ui.dialog.LivePasswordDialog;
import com.pigtv.util.EpgUtil;
import com.pigtv.util.FastClickCheckUtil;
import com.pigtv.util.FavoriteStore;
import com.pigtv.util.HawkConfig;
import com.pigtv.util.HawkUtils;
import com.pigtv.util.JavaUtil;
import com.pigtv.util.LOG;
import com.pigtv.util.LivePreload;
import com.pigtv.util.LocalIPAddress;
import com.pigtv.util.V8TopBar;
import com.pigtv.util.live.LiveLineProbe;
import com.pigtv.util.live.TxtSubscribe;
import com.google.gson.JsonArray;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.callback.StringCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.apache.commons.lang3.StringUtils;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Iterator;
import java.util.TimeZone;

import kotlin.Pair;
import xyz.doikki.videoplayer.player.VideoView;
import xyz.doikki.videoplayer.util.PlayerUtils;

/**
 * @author pj567
 * @date :2021/1/12
 * @description:
 */
public class LivePlayActivity extends BaseActivity {

    // Main View
    private VideoView mVideoView;
    private LiveController controller;

    // v8 顶栏：选台态 / 空态时浮在画面顶部，和首页同一排标签
    private View liveTopBar;
    private View liveNavCurrent;
    private boolean liveTopBarShown = false;
    /** 播放器自带的码率块（tag = top_container_hide），顶栏出现时让位 */
    private View mSpeedTop;

    // Left Channel View
    private LinearLayout tvLeftChannelListLayout;
    private TvRecyclerView mGroupGridView;
    private TvRecyclerView mChannelGridView;
    /** 面板底部「节目单」横条：列表态是入口，EPG 态是返回。两个角色共用一个控件 */
    private LinearLayout mEpgBar;
    private TextView tvEpgBarTitle;
    private TextView tvEpgBarAction;
    private LinearLayout mGroupEPG;
    private TvRecyclerView mEpgDateGridView;
    private TvRecyclerView mEpgInfoGridView;
    // Left Channel View - Variables
    private LiveChannelGroupAdapter liveChannelGroupAdapter;
    private LiveChannelItemAdapter liveChannelItemAdapter;
    private final List<LiveChannelGroup> liveChannelGroupList = new ArrayList<>();
    private final List<LiveSettingGroup> liveSettingGroupList = new ArrayList<>();
    public static int currentChannelGroupIndex = 0;
    private int currentLiveChannelIndex = -1;
    private LiveChannelItem currentLiveChannelItem = null;

    // 遥控器数字键输入的要切换的频道号码
    private int selectedChannelNumber = 0;
    private TextView tvSelectedChannel;

    // Right Channel View
    private LinearLayout tvRightSettingLayout;
    private TvRecyclerView mSettingGroupView;
    private TvRecyclerView mSettingItemView;
    // Right Channel View - Variables
    private LiveSettingGroupAdapter liveSettingGroupAdapter;
    private LiveSettingItemAdapter liveSettingItemAdapter;
    private final LivePlayerManager livePlayerManager = new LivePlayerManager();
    private final ArrayList<Integer> channelGroupPasswordConfirmed = new ArrayList<>();
    private int currentLiveChangeSourceTimes = 0;

    /**
     * 断网期间已经原地等了几轮。
     *
     * <p>断网时不换源（换了也是白换，还会把好线路记成失败），但要有个上限：
     * 见 {@link #MAX_NETWORK_WAIT_TIMES}。
     */
    private int networkWaitTimes = 0;
    /** 断网最多原地等 3 轮，每轮 10 秒 = 30 秒，之后无论网络状态都照常换源 */
    private static final int MAX_NETWORK_WAIT_TIMES = 3;
    /** 断网时的重试间隔 */
    private static final long NETWORK_WAIT_RETRY_MS = 10 * 1000L;

    // Bottom Channel View
    private LinearLayout tvBottomLayout;
    private ImageView tv_logo;
    private TextView tv_sys_time;
    private TextView tv_size;
    private TextView tv_source;
    // Bottom Channel View - Line 1 / 2 / 3
    private TextView tv_channelname;
    private TextView tv_channelnum;
    private TextView tv_curr_name;
    private TextView tv_curr_time;
    private TextView tv_next_name;
    private TextView tv_next_time;
    // Bottom Channel View - Variables
    private LiveEpgDateAdapter epgDateAdapter;
    private LiveEpgAdapter epgListAdapter;

    // Misc Variables
    public String epgStringAddress = "";
    SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd");
    private final Handler mHandler = new Handler();
    private static LiveChannelItem channel_Name = null;
    private static final Hashtable hsEpg = new Hashtable();
    private TextView tvTime;
    private TextView tvNetSpeed;

    // Seek Bar
    boolean mIsDragging;
    LinearLayout llSeekBar;
    TextView mCurrentTime;
    SeekBar mSeekBar;
    TextView mTotalTime;
    boolean isVOD = false;

    // center BACK button
    LinearLayout mBack;

    private boolean isSHIYI = false;
    private static String shiyi_time;//时移时间

    private HashMap<String, String> setPlayHeaders(String url) {
        HashMap<String, String> header = new HashMap();
        try {
            boolean matchTo = false;
            JSONArray livePlayHeaders = new JSONArray(ApiConfig.get().getLivePlayHeaders().toString());
            for (int i = 0; i < livePlayHeaders.length(); i++) {
                JSONObject headerObj = livePlayHeaders.getJSONObject(i);
                JSONArray flags = headerObj.getJSONArray("flag");
                JSONObject headerData = headerObj.getJSONObject("header");
                for (int j = 0; j < flags.length(); j++) {
                    String flag = flags.getString(j);
                    if (url.contains(flag)) {
                        matchTo = true;
                        break;
                    }
                }
                if (matchTo) {
                    Iterator<String> keys = headerData.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        String value = headerData.getString(key);
                        header.put(key, value);
                    }
                    break;
                }
            }
            if (!matchTo) {
                header.put("User-Agent", "Lavf/59.27.100");
            }
        } catch (Exception e) {
            header.put("User-Agent", "Lavf/59.27.100");
        }
        return header;
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_live_play;
    }

    @Override
    protected void init() {

        // takagen99 : Hide only when video playing
        hideSystemUI(false);

        // Getting EPG Address
        epgStringAddress = Hawk.get(HawkConfig.EPG_URL, "");
        if (StringUtils.isBlank(epgStringAddress)) {
            epgStringAddress = "https://epg.112114.xyz/";
//            Hawk.put(HawkConfig.EPG_URL, epgStringAddress);
        }
        // http://epg.aishangtv.top/live_proxy_epg_bc.php
        // http://diyp.112114.xyz/

        EventBus.getDefault().register(this);
        setLoadSir(findViewById(R.id.live_root));
        // 顶栏挂在 LoadSir 之外（live_page_root 下），空态里也还在
        initLiveTopBar();
        mVideoView = findViewById(R.id.mVideoView);

        tvSelectedChannel = findViewById(R.id.tv_selected_channel);
        tv_size = findViewById(R.id.tv_size);                 // Resolution
        tv_source = findViewById(R.id.tv_source);             // Source/Total Source
        tv_sys_time = findViewById(R.id.tv_sys_time);         // System Time

        // VOD SeekBar
        llSeekBar = findViewById(R.id.ll_seekbar);
        mCurrentTime = findViewById(R.id.curr_time);
        mSeekBar = findViewById(R.id.seekBar);
        mTotalTime = findViewById(R.id.total_time);

        // Center Back Button
        mBack = findViewById(R.id.tvBackButton);
        mBack.setVisibility(View.INVISIBLE);

        // Bottom Info
        tvBottomLayout = findViewById(R.id.tvBottomLayout);
        tvBottomLayout.setVisibility(View.INVISIBLE);
        tv_channelname = findViewById(R.id.tv_channel_name);  //底部名称
        tv_channelnum = findViewById(R.id.tv_channel_number); //底部数字
        tv_logo = findViewById(R.id.tv_logo);
        tv_curr_time = findViewById(R.id.tv_current_program_time);
        tv_curr_name = findViewById(R.id.tv_current_program_name);
        tv_next_time = findViewById(R.id.tv_next_program_time);
        tv_next_name = findViewById(R.id.tv_next_program_name);

        // EPG Info
        mGroupEPG = findViewById(R.id.mGroupEPG);
        mEpgBar = findViewById(R.id.mEpgBar);
        tvEpgBarTitle = findViewById(R.id.tvEpgBarTitle);
        tvEpgBarAction = findViewById(R.id.tvEpgBarAction);
        mEpgDateGridView = findViewById(R.id.mEpgDateGridView);
        mEpgInfoGridView = findViewById(R.id.mEpgInfoGridView);

        // Left Layout
        tvLeftChannelListLayout = findViewById(R.id.tvLeftChannelListLayout);
        mGroupGridView = findViewById(R.id.mGroupGridView);
        mChannelGridView = findViewById(R.id.mChannelGridView);

        // Right Layout
        tvRightSettingLayout = findViewById(R.id.tvRightSettingLayout);
        mSettingGroupView = findViewById(R.id.mSettingGroupView);
        mSettingItemView = findViewById(R.id.mSettingItemView);

        // Not in Used
        tvTime = findViewById(R.id.tvTime);
        tvNetSpeed = findViewById(R.id.tvNetSpeed);

        // Initialization
        initEpgDateView();
        initEpgListView();
        initVideoView();
        initChannelGroupView();
        initLiveChannelView();
        initSettingGroupView();
        initSettingItemView();
        initLiveChannelList();
        initLiveSettingGroupList();

        // takagen99 : Add SeekBar for VOD
        mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                mHandler.removeCallbacks(mHideChannelInfoRun);
                mHandler.postDelayed(mHideChannelInfoRun, 6000);

                long duration = mVideoView.getDuration();
                long newPosition = (duration * progress) / seekBar.getMax();
                if (mCurrentTime != null)
                    mCurrentTime.setText(stringForTimeVod((int) newPosition));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                mIsDragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                mIsDragging = false;
                long duration = mVideoView.getDuration();
                long newPosition = (duration * seekBar.getProgress()) / seekBar.getMax();
                mVideoView.seekTo((int) newPosition);
            }
        });
        mSeekBar.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View arg0, int keycode, KeyEvent event) {

                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (keycode == KeyEvent.KEYCODE_DPAD_LEFT || keycode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        mIsDragging = true;
                    }
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    mIsDragging = false;
                    long duration = mVideoView.getDuration();
                    long newPosition = (duration * mSeekBar.getProgress()) / mSeekBar.getMax();
                    mVideoView.seekTo((int) newPosition);
                }
                return false;
            }
        });
        // Button: BACK click to go back to previous page -------------------
        mBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                finish();
            }
        });
    }

    boolean PiPON = Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 2;

    // takagen99 : Enter PIP if supported
    @Override
    public void onUserLeaveHint() {
        if (supportsPiPMode() && PiPON) {
            // Hide controls when entering PIP
            mHandler.post(mHideChannelListRun);
            mHandler.post(mHideChannelInfoRun);
            mHandler.post(mHideSettingLayoutRun);
            enterPictureInPictureMode();
        }
    }

    @Override
    public void onBackPressed() {
        // 空态：什么都没在播，也没有任何浮层可收，一次返回就直接走。
        // 注意这个判断必须在下面几个 visibility 分支之前——空态时 initLiveState()
        // 从来没跑过，tvLeftChannelListLayout 还是 XML 里的默认 VISIBLE，
        // 先判断可见性会走成「收起频道列表」，于是按返回像没反应。
        if (liveEmptyShown) {
            super.onBackPressed();
            return;
        }
        // EPG 展开着：返回键先退回「分组 + 频道」两列，再按一次才收面板。
        // 原来 EPG 是靠左侧那根竖排页签退回的，页签改成底部横条后，
        // 遥控器上最顺手的退路就是 BACK —— 层级退一步，和「页签→列表→面板」一致。
        if (mGroupEPG != null && mGroupEPG.getVisibility() == View.VISIBLE) {
            divLoadEpgL(null);
            focusChannelColumn();
            return;
        }
        // 焦点正停在顶栏：先把它收掉、焦点还给频道列表，再按一次才是收列表
        if (liveTopBarShown && liveTopBar != null && liveTopBar.hasFocus()) {
            focusBackToChannelList();
            forceHideLiveTopBar();
            return;
        }
        if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelListRun);
            mHandler.post(mHideChannelListRun);
        } else if (tvRightSettingLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideSettingLayoutRun);
            mHandler.post(mHideSettingLayoutRun);
        } else if (tvBottomLayout.getVisibility() == View.VISIBLE) {
            // 底部信息栏是页面自己弹的（切台、连接失败重试都会弹，还会 6 秒重来一次），
            // 不是用户按出来的。以前这里「只收栏不返回」，碰上一直连不上的源就是：
            // 每次按返回都把正在弹的栏收掉，下一轮重试又弹出来，返回键像失灵。
            // 收栏顺手就返回 —— 用户按返回本来就是要走。
            mHandler.removeCallbacks(mHideChannelInfoRun);
            mHandler.post(mHideChannelInfoRun);
            super.onBackPressed();
        } else {
            mHandler.removeCallbacks(mConnectTimeoutChangeSourceRun);
            mHandler.removeCallbacks(mUpdateNetSpeedRun);
            mHandler.removeCallbacks(mUpdateTimeRun);
            mHandler.removeCallbacks(tv_sys_timeRunnable);
            // 独立直播 app：播放页永远是从频道表进来的，返回就应该回频道表。
            // 原来这里是「再按一次退出」，第一次按只弹一句英文 Toast，用户会以为返回键坏了。
            super.onBackPressed();
        }
    }

    private final Runnable mPlaySelectedChannel = new Runnable() {
        @Override
        public void run() {
            tvSelectedChannel.setVisibility(View.GONE);
            tvSelectedChannel.setText("");

            int grpIndx = 0;
            int chaIndx = 0;
            int getMin = 1;
            int getMax;
            // 上限必须取实际分组数：原来写死 20，源里分组少于 20 时
            // getLiveChannels(j) 会直接越界崩掉；分组多于 20 时（推荐源就有 40 组）
            // 第 21 组往后根本进不了循环，数字键按下去只会得到一个 chaIndx=0，
            // 最后 playChannel(0, -1) 落到一个不存在的下标上。
            int groupCount = liveChannelGroupList.size();
            for (int j = 0; j < groupCount; j++) {
                int size = getLiveChannels(j).size();
                // 空分组不占号（加密分组 getLiveChannels 会返回空表）
                if (size <= 0) continue;
                getMax = getMin + size - 1;

                if (selectedChannelNumber >= getMin && selectedChannelNumber <= getMax) {
                    grpIndx = j;
                    chaIndx = selectedChannelNumber - getMin + 1;
                    break;
                } else {
                    getMin = getMax + 1;
                }
            }

            // chaIndx 为 0 = 输入的数字超出了所有台的编号范围，什么都不做。
            // 原来判的是 selectedChannelNumber > 0，那只代表「按过数字」，
            // 不代表「这个号存在」。
            if (chaIndx > 0) {
                playChannel(grpIndx, chaIndx - 1, false);
            }
            selectedChannelNumber = 0;
        }
    };

    private void numericKeyDown(int digit) {
        selectedChannelNumber = selectedChannelNumber * 10 + digit;

        tvSelectedChannel.setText(Integer.toString(selectedChannelNumber));
        tvSelectedChannel.setVisibility(View.VISIBLE);

        mHandler.removeCallbacks(mPlaySelectedChannel);
        mHandler.postDelayed(mPlaySelectedChannel, 2000);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int keyCode = event.getKeyCode();
            // 换台面板开着时，任何一次按键都把 6 秒倒计时重新拨满：
            // 计时从「最后一次动手」算起，不是从「面板弹出」算起。
            // 只在 super 里靠 findFocus 判断是不行的 —— 焦点一直在面板里，
            // 面板就永远不收，自动收起等于失效。
            if (tvLeftChannelListLayout != null
                    && tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
            }
            // 顶栏 ↔ 频道列表的上下焦点桥，必须在其它按键处理之前
            if (handleTopBarKey(keyCode)) return true;
            // 面板里左右两列之间的桥：系统默认的焦点搜索在这里找不到左邻
            // （分组列和频道列之间只隔着 6mm 间距），按左键就原地不动，
            // 分组列等于进不去。
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && mChannelGridView.hasFocus()) {
                mGroupGridView.requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && mGroupGridView.hasFocus()) {
                mChannelGridView.requestFocus();
                return true;
            }
            // 频道列往右 = 展开节目单。原来右边是「节目/信息」竖排页签，
            // 得先按右键挪过去、再按一次 OK 才展开；页签改成底部横条后右边没有邻居，
            // 直接把右键映射成展开，少按一次，也符合「往右是看更详细的东西」。
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && mChannelGridView.hasFocus()) {
                divLoadEpgR(null);
                return true;
            }
            // 焦点在底部横条上：↑ 回内容列，← → 在分组列和频道列之间跳。
            // 不接管的话 findFocus 会去找「横条左边最近的视图」，落点常在分组列中间，
            // 用户按一次上就跳到别的台去了。
            if (mEpgBar != null && mEpgBar.hasFocus()) {
                boolean epgMode = mGroupEPG.getVisibility() == View.VISIBLE;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (epgMode) {
                        mEpgInfoGridView.requestFocus();
                    } else if (!mChannelGridView.requestFocus()) {
                        mGroupGridView.requestFocus();
                    }
                    return true;
                }
                // EPG 态下两列都是 GONE，左右没有落点，直接吃掉这次按键，
                // 免得走到默认焦点搜索里到处乱跳
                if (epgMode) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        return true;
                    }
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    mGroupGridView.requestFocus();
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    mChannelGridView.requestFocus();
                    return true;
                }
            }
            // 空态/失败态：OK 就是「重试」。这里必须先拦，否则会走下面
            // showChannelList()，弹一个没有频道的列表出来，等于二次伤害。
            // 焦点在顶栏上时不拦 —— 那一下 OK 是给导航项自己的。
            if (liveEmptyShown && !(liveTopBar != null && liveTopBar.hasFocus())) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                        || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    retryLoadChannelList();
                    return true;
                }
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                showSettingGroup();
            } else if (!isListOrSettingLayoutVisible()) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                        if (Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false))
                            playNext();
                        else
                            playPrevious();
                        break;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        if (Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false))
                            playPrevious();
                        else
                            playNext();
                        break;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        // takagen99 : To cater for newer Android w no Menu button
                        // playPreSource();
                        if (!isVOD) {
                            showSettingGroup();
                        } else {
                            showChannelInfo();
                        }
                        break;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        if (!isVOD) {
                            playNextSource();
                        } else {
                            showChannelInfo();
                        }
                        break;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                        showChannelList();
                        break;
                    default:
                        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
                            keyCode -= KeyEvent.KEYCODE_0;
                        } else if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
                            keyCode -= KeyEvent.KEYCODE_NUMPAD_0;
                        } else {
                            break;
                        }
                        numericKeyDown(keyCode);
                }
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
        }
        return super.dispatchKeyEvent(event);
    }

    // takagen99 : Use onStopCalled to track close activity
    private boolean onStopCalled;

    @Override
    protected void onResume() {
        super.onResume();
        if (mVideoView != null) {
            mVideoView.resume();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        onStopCalled = true;
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mVideoView != null) {
            if (supportsPiPMode()) {
                if (isInPictureInPictureMode()) {
                    // Continue playback
                    mVideoView.resume();
                } else {
                    // Pause playback
                    mVideoView.pause();
                }
            } else {
                mVideoView.pause();
            }
        }
    }

    // takagen99 : PIP fix to close video when close window
    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode);
        if (supportsPiPMode()) {
            if (!isInPictureInPictureMode()) {
                // Closed playback
                if (onStopCalled) {
                    mVideoView.release();
                }
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mVideoView != null) {
            mVideoView.release();
            mVideoView = null;
        }
    }

    private void showChannelList() {
        mBack.setVisibility(View.INVISIBLE);
        // 信息栏先收起，但**同一个按键继续往下开面板**。
        // 原来这里是「只收信息栏就 return」：刚切完台想马上换下一个，
        // 第一次按 OK 只是把信息栏收掉，看起来像按键没反应。
        if (tvBottomLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelInfoRun);
            mHandler.post(mHideChannelInfoRun);
        }
        if (tvRightSettingLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideSettingLayoutRun);
            mHandler.post(mHideSettingLayoutRun);
            return;
        }
        if (tvLeftChannelListLayout.getVisibility() == View.INVISIBLE) {
            //重新载入上一次状态
            liveChannelItemAdapter.setNewData(getLiveChannels(currentChannelGroupIndex));
            updatePanelCount(getLiveChannels(currentChannelGroupIndex).size());
            if (currentLiveChannelIndex > -1)
                mChannelGridView.scrollToPosition(currentLiveChannelIndex);
            mChannelGridView.setSelection(currentLiveChannelIndex);
            mGroupGridView.scrollToPosition(currentChannelGroupIndex);
            mGroupGridView.setSelection(currentChannelGroupIndex);
            mHandler.postDelayed(mFocusCurrentChannelAndShowChannelList, 200);
            mHandler.post(tv_sys_timeRunnable);
        } else {
            mHandler.removeCallbacks(mHideChannelListRun);
            mHandler.post(mHideChannelListRun);
            mHandler.removeCallbacks(tv_sys_timeRunnable);
        }
    }

    /** 把面板切回「分组 + 频道」两列（离开 EPG 页签或重开面板时用） */
    private void resetPanelToListMode() {
        mGroupGridView.setVisibility(View.VISIBLE);
        mChannelGridView.setVisibility(View.VISIBLE);
        mEpgInfoGridView.setVisibility(View.GONE);
        mGroupEPG.setVisibility(View.GONE);
        setEpgBarMode(false);
    }

    /**
     * 底部横条切到哪一档。
     *
     * <p>列表态：「节目单 / 按 OK 展开 ›」，OK 展开 EPG；
     * EPG 态：「节目单 / ‹ 返回频道列表」，OK 退回两列。
     * 左边标题两个字不变、只换右边动作 —— 用户看到的是同一条横条在换动作，
     * 而不是凭空多出或少掉一个按钮（原来左右两个竖排页签就是这种「凭空出现」）。
     */
    private void setEpgBarMode(boolean epgMode) {
        if (tvEpgBarAction == null) return;
        tvEpgBarAction.setText(epgMode ? R.string.v8_live_epg_bar_back : R.string.v8_live_epg_bar_open);
        if (tvEpgBarTitle != null) {
            tvEpgBarTitle.setText(epgMode
                    ? R.string.v8_live_epg_bar_back_title
                    : R.string.v8_live_epg_bar);
        }
    }

    /** 横条的点击/OK：列表态展开 EPG，EPG 态退回列表 */
    public void onEpgBarClick(View view) {
        if (mGroupEPG != null && mGroupEPG.getVisibility() == View.VISIBLE) {
            divLoadEpgL(view);
            focusChannelColumn();
        } else {
            divLoadEpgR(view);
        }
    }

    /** 把焦点送回频道列（当前选中那行；列表还没测量出来就交给整列） */
    private void focusChannelColumn() {
        mChannelGridView.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || mChannelGridView == null) return;
                int idx = currentLiveChannelIndex >= 0 ? currentLiveChannelIndex : 0;
                RecyclerView.ViewHolder holder = mChannelGridView.findViewHolderForAdapterPosition(idx);
                if (holder != null && holder.itemView.requestFocus()) return;
                mChannelGridView.requestFocus();
            }
        });
    }

    //频道列表
    public void divLoadEpgR(View view) {
        mGroupGridView.setVisibility(View.GONE);
        // 频道行也要收：面板宽度是固定的，留着一列频道，EPG 的节目单就会压在上面
        mChannelGridView.setVisibility(View.GONE);
        mEpgInfoGridView.setVisibility(View.VISIBLE);
        mGroupEPG.setVisibility(View.VISIBLE);
        setEpgBarMode(true);
        tvLeftChannelListLayout.setVisibility(View.INVISIBLE);
        showChannelList();
        loadEpgForCurrentDate();
        // 频道列刚被 GONE 掉，焦点没地方落 —— 直接交给节目单，否则方向键会回到频道行
        mEpgInfoGridView.postDelayed(() -> {
            if (!mEpgInfoGridView.hasFocus()) {
                if (epgListAdapter != null && epgListAdapter.getItemCount() > 0) {
                    mEpgInfoGridView.requestFocus();
                } else {
                    mEpgDateGridView.requestFocus();
                }
            }
        }, 500);
    }

    /**
     * 展开 EPG 时先把当前选中那天的节目单拉下来。
     * 原来只有「点某一天」才触发 getEpg，页签一点开就是整片空白，看着像坏了。
     */
    private void loadEpgForCurrentDate() {
        if (epgDateAdapter == null || epgDateAdapter.getData().isEmpty()) return;
        int idx = epgDateAdapter.getSelectedIndex();
        if (idx < 0 || idx >= epgDateAdapter.getData().size()) {
            idx = -1;
            for (int i = 0; i < epgDateAdapter.getData().size(); i++) {
                if (getString(R.string.v8_epg_today).equals(epgDateAdapter.getData().get(i).getDatePresented())) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx >= 0) {
            epgDateAdapter.setSelectedIndex(idx);
            mEpgDateGridView.setSelectedPosition(idx);
            mEpgDateGridView.setSelection(idx);
        }
        // EPG 是网络请求，慢的时候整片空白容易以为坏了；先给一句占位，拿到数据再撤
        TextView placeholder = findViewById(R.id.txtNoEpg);
        if (placeholder != null && mEpgInfoGridView != null) {
            placeholder.setText(R.string.v8_epg_loading);
            placeholder.setVisibility(View.VISIBLE);
            // 两个都是 weight=1，同屏会五五分；占位期间把列表收起来
            mEpgInfoGridView.setVisibility(View.GONE);
        }
        if (idx >= 0) getEpg(epgDateAdapter.getData().get(idx).getDateParamVal());
    }

    public void divLoadEpgL(View view) {
        mGroupGridView.setVisibility(View.VISIBLE);
        mChannelGridView.setVisibility(View.VISIBLE);
        mEpgInfoGridView.setVisibility(View.GONE);
        mGroupEPG.setVisibility(View.GONE);
        setEpgBarMode(false);
        tvLeftChannelListLayout.setVisibility(View.INVISIBLE);
        showChannelList();
    }

    private final Runnable mFocusCurrentChannelAndShowChannelList = new Runnable() {
        @Override
        public void run() {
            if (mGroupGridView.isScrolling() || mChannelGridView.isScrolling() || mGroupGridView.isComputingLayout() || mChannelGridView.isComputingLayout()) {
                mHandler.postDelayed(this, 100);
            } else {
                liveChannelGroupAdapter.setSelectedGroupIndex(currentChannelGroupIndex);
                liveChannelItemAdapter.setSelectedChannelIndex(currentLiveChannelIndex);
                RecyclerView.ViewHolder holder = mChannelGridView.findViewHolderForAdapterPosition(currentLiveChannelIndex);
                if (holder != null)
                    holder.itemView.requestFocus();
                tvLeftChannelListLayout.setVisibility(View.VISIBLE);
                tvLeftChannelListLayout.setAlpha(0.0f);
                tvLeftChannelListLayout.setTranslationX(-tvLeftChannelListLayout.getWidth() / 2);
                tvLeftChannelListLayout.animate()
                        .translationX(0)
                        .alpha(1.0f)
                        .setDuration(250)
                        .setInterpolator(new DecelerateInterpolator())
                        .setListener(null);
                // 顶栏跟着列表一起出来：切到直播也能直接横切标签，不用退回首页
                showLiveTopBar();
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
                mHandler.postDelayed(mUpdateLayout, 255);   // Workaround Fix : SurfaceView
            }
        }
    };

    private final Runnable mUpdateLayout = new Runnable() {
        @Override
        public void run() {
            tvLeftChannelListLayout.requestLayout();
            tvRightSettingLayout.requestLayout();
        }
    };

    private final Runnable mHideChannelListRun = new Runnable() {
        @Override
        public void run() {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) tvLeftChannelListLayout.getLayoutParams();
            if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
                tvLeftChannelListLayout.animate()
                        .translationX(-tvLeftChannelListLayout.getWidth() / 2)
                        .alpha(0.0f)
                        .setDuration(250)
                        .setInterpolator(new DecelerateInterpolator())
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                super.onAnimationEnd(animation);
                                tvLeftChannelListLayout.setVisibility(View.INVISIBLE);
                                tvLeftChannelListLayout.clearAnimation();
                                // 面板真的收掉了才复位：停在 EPG 页签里下次重开要回到频道列表。
                                // 放进 showChannelList() 会连 divLoadEpgR 那次调用一起复位，
                                // 页签刚点开就自己弹回列表（实测就是这个）。
                                resetPanelToListMode();
                                // 面板收了，右侧那个返回圆钮也得跟着走，
                                // 否则它会一个人留在屏幕右边中间（实测会一直挂着）
                                mBack.setVisibility(View.INVISIBLE);
                                hideLiveTopBar();
                            }
                        });
            } else {
                hideLiveTopBar();
            }
        }
    };

    private void showChannelInfo() {
        // takagen99: Check if Touch Screen, show back button
        if (supportsTouch()) {
            mBack.setVisibility(View.VISIBLE);
        }

        // 换台面板 / 设置面板开着的时候不弹底部信息栏。
        // 信息栏是从屏幕底部升上来的，正好压住面板最后两三行频道；
        // 而且「在放哪个台」面板里已经用红色直播徽标回答了，这一栏此时是纯干扰。
        // 它还会被连接失败的重试循环每 6 秒重新弹一次，所以必须在入口就拦住。
        if (isListOrSettingLayoutVisible()) return;

        if (tvBottomLayout.getVisibility() == View.GONE || tvBottomLayout.getVisibility() == View.INVISIBLE) {
            tvBottomLayout.setVisibility(View.VISIBLE);
            tvBottomLayout.setTranslationY(tvBottomLayout.getHeight() / 2);
            tvBottomLayout.setAlpha(0.0f);
            tvBottomLayout.animate()
                    .alpha(1.0f)
                    .setDuration(250)
                    .setInterpolator(new DecelerateInterpolator())
                    .translationY(0)
                    .setListener(null);
        }
        mHandler.removeCallbacks(mHideChannelInfoRun);
        mHandler.postDelayed(mHideChannelInfoRun, 6000);
        mHandler.postDelayed(mUpdateLayout, 255);   // Workaround Fix : SurfaceView
    }

    private final Runnable mHideChannelInfoRun = new Runnable() {
        @Override
        public void run() {
            mBack.setVisibility(View.INVISIBLE);
            if (tvBottomLayout.getVisibility() == View.VISIBLE) {
                tvBottomLayout.animate()
                        .alpha(0.0f)
                        .setDuration(250)
                        .setInterpolator(new DecelerateInterpolator())
                        .translationY(tvBottomLayout.getHeight() / 2)
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                super.onAnimationEnd(animation);
                                tvBottomLayout.setVisibility(View.INVISIBLE);
                                tvBottomLayout.clearAnimation();
                            }
                        });
            }
        }
    };

    private void toggleChannelInfo() {
        if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelListRun);
            mHandler.post(mHideChannelListRun);
        } else if (tvRightSettingLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideSettingLayoutRun);
            mHandler.post(mHideSettingLayoutRun);
        } else if (tvBottomLayout.getVisibility() == View.INVISIBLE) {
            showChannelInfo();
        } else {
            mBack.setVisibility(View.INVISIBLE);
            mHandler.removeCallbacks(mHideChannelInfoRun);
            mHandler.post(mHideChannelInfoRun);
            mHandler.post(mUpdateLayout);   // Workaround Fix : SurfaceView
        }
    }

    //显示侧边EPG
    private void showEpg(Date date, ArrayList<Epginfo> arrayList) {
        // 数据到了（哪怕是空）占位就先撤，剩下交给列表自己说
        TextView placeholder = findViewById(R.id.txtNoEpg);
        if (placeholder != null) placeholder.setVisibility(View.GONE);
        if (mEpgInfoGridView != null && mGroupEPG.getVisibility() == View.VISIBLE) {
            mEpgInfoGridView.setVisibility(View.VISIBLE);
        }
        if (arrayList != null && arrayList.size() > 0) {
            epgdata = arrayList;
            epgListAdapter.CanBack(currentLiveChannelItem.getinclude_back());
            epgListAdapter.setNewData(epgdata);

            int i = -1;
            int size = epgdata.size() - 1;
            while (size >= 0) {
                if (new Date().compareTo(epgdata.get(size).startdateTime) >= 0) {
                    break;
                }
                size--;
            }
            i = size;
            if (i >= 0 && new Date().compareTo(epgdata.get(i).enddateTime) <= 0) {
                mEpgInfoGridView.setSelectedPosition(i);
                mEpgInfoGridView.setSelection(i);
                epgListAdapter.setSelectedEpgIndex(i);
                int finalI = i;
                mEpgInfoGridView.post(new Runnable() {
                    @Override
                    public void run() {
                        mEpgInfoGridView.smoothScrollToPosition(finalI);
                    }
                });
            }
        } else {

            Epginfo epgbcinfo = new Epginfo(date, "暂无节目信息", date, "00:00", "23:59", 0);
            arrayList.add(epgbcinfo);
            epgdata = arrayList;
            epgListAdapter.setNewData(epgdata);

            //  mEpgInfoGridView.setAdapter(epgListAdapter);
        }
    }

    private final Runnable tv_sys_timeRunnable = new Runnable() {
        @Override
        public void run() {
            Date date = new Date();
            SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss", Locale.ENGLISH);
            tv_sys_time.setText(timeFormat.format(date));
            mHandler.postDelayed(this, 1000);

            // takagen99 : Update SeekBar
            if (mVideoView != null & !mIsDragging) {
                int currentPosition = (int) mVideoView.getCurrentPosition();
                mCurrentTime.setText(stringForTimeVod(currentPosition));
                mSeekBar.setProgress(currentPosition);
            }
        }
    };

    //显示底部EPG
    private void showBottomEpg() {
        if (isSHIYI)
            return;
        if (channel_Name.getChannelName() != null) {
            showChannelInfo();
            String savedEpgKey = channel_Name.getChannelName() + "_" + epgDateAdapter.getItem(epgDateAdapter.getSelectedIndex()).getDatePresented();
            if (hsEpg.containsKey(savedEpgKey)) {
                String[] epgInfo = EpgUtil.getEpgInfo(channel_Name.getChannelName());
                getTvLogo(channel_Name.getChannelName(), epgInfo == null ? null : epgInfo[0]);
                ArrayList arrayList = (ArrayList) hsEpg.get(savedEpgKey);
                if (arrayList != null && arrayList.size() > 0) {
                    Date date = new Date();
                    int size = arrayList.size() - 1;
                    while (size >= 0) {
                        if (date.after(((Epginfo) arrayList.get(size)).startdateTime) & date.before(((Epginfo) arrayList.get(size)).enddateTime)) {
//                            if (new Date().compareTo(((Epginfo) arrayList.get(size)).startdateTime) >= 0) {
                            tv_curr_time.setText(((Epginfo) arrayList.get(size)).start + " - " + ((Epginfo) arrayList.get(size)).end);
                            tv_curr_name.setText(((Epginfo) arrayList.get(size)).title);
                            if (size != arrayList.size() - 1) {
                                tv_next_time.setText(((Epginfo) arrayList.get(size + 1)).start + " - " + ((Epginfo) arrayList.get(size + 1)).end);
                                tv_next_name.setText(((Epginfo) arrayList.get(size + 1)).title);
                            } else {
                                tv_next_time.setText("00:00 - 23:59");
                                tv_next_name.setText("No Information");
                            }
                            break;
                        } else {
                            size--;
                        }
                    }
                }
                epgListAdapter.CanBack(currentLiveChannelItem.getinclude_back());
                epgListAdapter.setNewData(arrayList);
            } else {
                int selectedIndex = epgDateAdapter.getSelectedIndex();
                if (selectedIndex < 0)
                    getEpg(new Date());
                else
                    getEpg(epgDateAdapter.getData().get(selectedIndex).getDateParamVal());
            }
        }
    }

    // 获取EPG并存储 // 百川epg
    private List<Epginfo> epgdata = new ArrayList<>();

    // Get Channel Logo
    private void getTvLogo(String channelName, String logoUrl) {
        // takagen99 : Use Glide instead
        RequestOptions options = new RequestOptions();
        options.diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                .placeholder(R.drawable.img_logo_placeholder);
        Glide.with(App.getInstance())
                .load(logoUrl)
                .apply(options)
                .into(tv_logo);
    }

    public void getEpg(Date date) {

        String channelName = channel_Name.getChannelName();
        SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd");
        timeFormat.setTimeZone(TimeZone.getTimeZone("GMT+8:00"));
        String[] epgInfo = EpgUtil.getEpgInfo(channelName);
        String epgTagName = channelName;
        getTvLogo(channelName, epgInfo == null ? null : epgInfo[0]);
        if (epgInfo != null && !epgInfo[1].isEmpty()) {
            epgTagName = epgInfo[1];
        }
        epgListAdapter.CanBack(currentLiveChannelItem.getinclude_back());

        String epgUrl;
        if (epgStringAddress.contains("{name}") && epgStringAddress.contains("{date}")) {
            epgUrl = epgStringAddress.replace("{name}", URLEncoder.encode(epgTagName)).replace("{date}", timeFormat.format(date));
        } else {
            epgUrl = epgStringAddress + "?ch=" + URLEncoder.encode(epgTagName) + "&date=" + timeFormat.format(date);
        }
        OkGo.<String>get(epgUrl).execute(new StringCallback() {
            public void onSuccess(Response<String> response) {
                String paramString = response.body();
                ArrayList arrayList = new ArrayList();

                try {
                    if (paramString.contains("epg_data")) {
                        final JSONArray jSONArray = new JSONObject(paramString).optJSONArray("epg_data");
                        if (jSONArray != null)
                            for (int b = 0; b < jSONArray.length(); b++) {
                                JSONObject jSONObject = jSONArray.getJSONObject(b);
                                Epginfo epgbcinfo = new Epginfo(date, jSONObject.optString("title"), date, jSONObject.optString("start"), jSONObject.optString("end"), b);
                                arrayList.add(epgbcinfo);
                            }
                    }

                } catch (JSONException jSONException) {
                    jSONException.printStackTrace();
                }
                showEpg(date, arrayList);

                String savedEpgKey = channelName + "_" + epgDateAdapter.getItem(epgDateAdapter.getSelectedIndex()).getDatePresented();
                if (!hsEpg.contains(savedEpgKey))
                    hsEpg.put(savedEpgKey, arrayList);
                showBottomEpg();
            }

            public void onFailure(int i, String str) {
                showEpg(date, new ArrayList());
                showBottomEpg();
            }
        });
    }

    private boolean replayChannel() {
        if (mVideoView == null) return true;
        mVideoView.release();
        currentLiveChannelItem = getLiveChannels(currentChannelGroupIndex).get(currentLiveChannelIndex);
        Hawk.put(HawkConfig.LIVE_CHANNEL, currentLiveChannelItem.getChannelName());
        HawkUtils.setLastLiveChannelGroup(liveChannelGroupList.get(currentChannelGroupIndex).getGroupName());
        livePlayerManager.getLiveChannelPlayer(mVideoView, currentLiveChannelItem.getChannelName());
        channel_Name = currentLiveChannelItem;
        currentLiveChannelItem.setinclude_back(currentLiveChannelItem.getUrl().indexOf("PLTV/8888") != -1);
        mHandler.post(tv_sys_timeRunnable);
        tv_channelname.setText(channel_Name.getChannelName());
        tv_channelnum.setText("" + channel_Name.getChannelNum());
        if (channel_Name == null || channel_Name.getSourceNum() <= 0) {
            tv_source.setText("1/1");
        } else {
            tv_source.setText("线路 " + (channel_Name.getSourceIndex() + 1) + "/" + channel_Name.getSourceNum());
        }

        getEpg(new Date());
        // 组播线必须走 EXO：换线路时可能从 http 直接跳到 udp（同频道两条线协议不同），
        // 所以每次真正开播前再审一遍，而不是只在进频道时判断一次
        livePlayerManager.ensurePlayerForUrl(mVideoView, currentLiveChannelItem.getUrl());
        mVideoView.setUrl(currentLiveChannelItem.getUrl(), setPlayHeaders(currentLiveChannelItem.getUrl()));
        showChannelInfo();
        mVideoView.start();
        return true;
    }

    //节目播放
    private boolean playChannel(int channelGroupIndex, int liveChannelIndex, boolean changeSource) {
        if ((channelGroupIndex == currentChannelGroupIndex && liveChannelIndex == currentLiveChannelIndex && !changeSource)
                || (changeSource && currentLiveChannelItem.getSourceNum() == 1)) {
            showChannelInfo();
            return true;
        }
        if (mVideoView == null) return true;
        mVideoView.release();
        if (!changeSource) {
            currentChannelGroupIndex = channelGroupIndex;
            currentLiveChannelIndex = liveChannelIndex;
            currentLiveChannelItem = getLiveChannels(currentChannelGroupIndex).get(currentLiveChannelIndex);
            Hawk.put(HawkConfig.LIVE_CHANNEL, currentLiveChannelItem.getChannelName());
            HawkUtils.setLastLiveChannelGroup(liveChannelGroupList.get(currentChannelGroupIndex).getGroupName());
            livePlayerManager.getLiveChannelPlayer(mVideoView, currentLiveChannelItem.getChannelName());
        }
        channel_Name = currentLiveChannelItem;
        currentLiveChannelItem.setinclude_back(currentLiveChannelItem.getUrl().indexOf("PLTV/8888") != -1);

        // takagen99 : Moved update of Channel Info here before getting EPG (no dependency on EPG)
        mHandler.post(tv_sys_timeRunnable);

        // Channel Name & No. + Source No.
        tv_channelname.setText(channel_Name.getChannelName());
        tv_channelnum.setText("" + channel_Name.getChannelNum());
        if (channel_Name == null || channel_Name.getSourceNum() <= 0) {
            tv_source.setText("1/1");
        } else {
            tv_source.setText("线路 " + (channel_Name.getSourceIndex() + 1) + "/" + channel_Name.getSourceNum());
        }

        getEpg(new Date());
        // 组播线必须走 EXO：换线路时可能从 http 直接跳到 udp（同频道两条线协议不同），
        // 所以每次真正开播前再审一遍，而不是只在进频道时判断一次
        livePlayerManager.ensurePlayerForUrl(mVideoView, currentLiveChannelItem.getUrl());
        mVideoView.setUrl(currentLiveChannelItem.getUrl(), setPlayHeaders(currentLiveChannelItem.getUrl()));
        showChannelInfo();
        mVideoView.start();
        return true;
    }

    private void playNext() {
        if (!isCurrentLiveChannelValid()) return;
        Integer[] groupChannelIndex = getNextChannel(1);
        playChannel(groupChannelIndex[0], groupChannelIndex[1], false);
    }

    private void playPrevious() {
        if (!isCurrentLiveChannelValid()) return;
        Integer[] groupChannelIndex = getNextChannel(-1);
        playChannel(groupChannelIndex[0], groupChannelIndex[1], false);
    }

    public void playPreSource() {
        if (!isCurrentLiveChannelValid()) return;
        currentLiveChannelItem.preSource();
        playChannel(currentChannelGroupIndex, currentLiveChannelIndex, true);
    }

    public void playNextSource() {
        if (mVideoView == null) {
            return;
        }
        if (!isCurrentLiveChannelValid()) return;
        currentLiveChannelItem.nextSource();
        playChannel(currentChannelGroupIndex, currentLiveChannelIndex, true);
    }

    //显示设置列表
    private void showSettingGroup() {
        mBack.setVisibility(View.INVISIBLE);
        if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelListRun);
            mHandler.post(mHideChannelListRun);
        } else if (tvBottomLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelInfoRun);
            mHandler.post(mHideChannelInfoRun);
        } else if (tvRightSettingLayout.getVisibility() == View.INVISIBLE) {
            if (!isCurrentLiveChannelValid()) return;
            //重新载入默认状态
            loadCurrentSourceList();
            refreshFavSettingItem();
            liveSettingGroupAdapter.setNewData(liveSettingGroupList);
            selectSettingGroup(0, false);
            mSettingGroupView.scrollToPosition(0);
            mSettingItemView.scrollToPosition(currentLiveChannelItem.getSourceIndex());
            mHandler.postDelayed(mFocusAndShowSettingGroup, 200);
        } else {
            mBack.setVisibility(View.INVISIBLE);
            mHandler.removeCallbacks(mHideSettingLayoutRun);
            mHandler.post(mHideSettingLayoutRun);
        }
    }

    private final Runnable mFocusAndShowSettingGroup = new Runnable() {
        @Override
        public void run() {
            if (mSettingGroupView.isScrolling() || mSettingItemView.isScrolling() || mSettingGroupView.isComputingLayout() || mSettingItemView.isComputingLayout()) {
                mHandler.postDelayed(this, 100);
            } else {
                RecyclerView.ViewHolder holder = mSettingGroupView.findViewHolderForAdapterPosition(0);
                if (holder != null)
                    holder.itemView.requestFocus();
                tvRightSettingLayout.setVisibility(View.VISIBLE);
                tvRightSettingLayout.setAlpha(0.0f);
                // 设置面板从右边进来，会跟顶栏右边的时钟叠在一起，先把顶栏收掉
                forceHideLiveTopBar();
                tvRightSettingLayout.setTranslationX(tvRightSettingLayout.getWidth() / 2);
                tvRightSettingLayout.animate()
                        .translationX(0)
                        .alpha(1.0f)
                        .setDuration(250)
                        .setInterpolator(new DecelerateInterpolator())
                        .setListener(null);
                mHandler.removeCallbacks(mHideSettingLayoutRun);
                mHandler.postDelayed(mHideSettingLayoutRun, 6000);
                mHandler.postDelayed(mUpdateLayout, 255);   // Workaround Fix : SurfaceView
            }
        }
    };

    private final Runnable mHideSettingLayoutRun = new Runnable() {
        @Override
        public void run() {
            if (tvRightSettingLayout.getVisibility() == View.VISIBLE) {
                tvRightSettingLayout.animate()
                        .translationX(tvRightSettingLayout.getWidth() / 2)
                        .alpha(0.0f)
                        .setDuration(250)
                        .setInterpolator(new DecelerateInterpolator())
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                super.onAnimationEnd(animation);
                                tvRightSettingLayout.setVisibility(View.INVISIBLE);
                                tvRightSettingLayout.clearAnimation();
                                liveSettingGroupAdapter.setSelectedGroupIndex(-1);
                            }
                        });
            }
        }
    };

    private void initVideoView() {
        controller = new LiveController(this);
        controller.setListener(new LiveController.LiveControlListener() {
            @Override
            public boolean singleTap(MotionEvent e) {
                int fiveScreen = PlayerUtils.getScreenWidth(mContext, true) / 5;

                if (e.getX() > 0 && e.getX() < (fiveScreen * 2)) {
                    // left side <<<<<
                    showChannelList();
                } else if ((e.getX() > (fiveScreen * 2)) && (e.getX() < (fiveScreen * 3))) {
                    // middle screen
                    toggleChannelInfo();
                } else if (e.getX() > (fiveScreen * 3)) {
                    // right side >>>>>
                    showSettingGroup();
                }
                return true;
            }

            @Override
            public void longPress() {
                showSettingGroup();
            }

            @Override
            public void playStateChanged(int playState) {
                switch (playState) {
                    case VideoView.STATE_IDLE:
                    case VideoView.STATE_PAUSED:
                        break;
                    case VideoView.STATE_PREPARED:
                        // takagen99 : Retrieve Video Resolution & Retrieve Video Duration
                        if (mVideoView.getVideoSize().length >= 2) {
                            tv_size.setText(mVideoView.getVideoSize()[0] + " x " + mVideoView.getVideoSize()[1]);
                        }
                        // Show SeekBar if it's a VOD (with duration)
                        int duration = (int) mVideoView.getDuration();
                        if (duration > 0) {
                            isVOD = true;
                            llSeekBar.setVisibility(View.VISIBLE);
                            mSeekBar.setProgress(10);
                            mSeekBar.setMax(duration);
                            mSeekBar.setProgress(0);
                            mTotalTime.setText(stringForTimeVod(duration));
                        } else {
                            isVOD = false;
                            llSeekBar.setVisibility(View.GONE);
                        }
                        break;
                    case VideoView.STATE_BUFFERED:
                    case VideoView.STATE_PLAYING:
                        currentLiveChangeSourceTimes = 0;
                        networkWaitTimes = 0;
                        // 出画面了：这个台刚被记过的「线路暂不可用」要撤掉，
                        // 否则面板上会一直挂着一个已经好了的故障
                        if (currentLiveChannelItem != null) {
                            currentLiveChannelItem.clearAllSourceFailed();
                        }
                        mHandler.removeCallbacks(mConnectTimeoutChangeSourceRun);
                        mHandler.removeCallbacks(mConnectTimeoutReplayRun);
                        break;
                    case VideoView.STATE_ERROR:
                    case VideoView.STATE_PLAYBACK_COMPLETED:
                        mHandler.removeCallbacks(mConnectTimeoutChangeSourceRun);
                        mHandler.removeCallbacks(mConnectTimeoutReplayRun);
                        if (Hawk.get(HawkConfig.LIVE_CONNECT_TIMEOUT, 2) == 0) {
                            //缓冲30s重新播放
                            mHandler.postDelayed(mConnectTimeoutReplayRun, 30 * 1000L);
                        } else {
                            mHandler.post(mConnectTimeoutChangeSourceRun);
                        }
                        break;
                    case VideoView.STATE_PREPARING:
                    case VideoView.STATE_BUFFERING:
                        mHandler.removeCallbacks(mConnectTimeoutChangeSourceRun);
                        mHandler.removeCallbacks(mConnectTimeoutReplayRun);
                        if (Hawk.get(HawkConfig.LIVE_CONNECT_TIMEOUT, 2) == 0) {
                            //缓冲30s重新播放
                            mHandler.postDelayed(mConnectTimeoutReplayRun, 30 * 1000L);
                        } else {
                            mHandler.postDelayed(mConnectTimeoutChangeSourceRun, (Hawk.get(HawkConfig.LIVE_CONNECT_TIMEOUT, 2)) * 5000L);
                        }
                        break;
                }
            }

            @Override
            public void changeSource(int direction) {
                if (direction > 0)
                    playNextSource();
                else
                    playPreSource();
            }
        });
        controller.setCanChangePosition(false);
        controller.setEnableInNormal(true);
        controller.setGestureEnabled(true);
        controller.setDoubleTapTogglePlayEnabled(false);
        mVideoView.setVideoController(controller);
        mVideoView.setProgressManager(null);
    }

    private final Runnable mConnectTimeoutChangeSourceRun = new Runnable() {
        @Override
        public void run() {
            if (currentLiveChannelItem == null) return;

            // ---- 断网先别换 ----
            // 家里 WiFi 抖一下、路由器重连时，所有线路会「同时」连不上。原来的处理是把这
            // 当成线路挂了：一轮换过去，用户从 CCTV1 被连跳到 CCTV5，还得自己找回原台。
            // 这里先看网络：真断了就原地等，最多 3 轮（30 秒），之后无论网络状态如何都照常
            // 换源 —— 宁可切台，也不能永远卡在一个台上。
            // 等的时候不计入 currentLiveChangeSourceTimes，所以网络恢复后仍然从当前这条
            // 线路往下试，不会因为「等了两轮」就白白跳过两条好线路。
            if (networkWaitTimes < MAX_NETWORK_WAIT_TIMES
                    && !LocalIPAddress.isNetworkAvailable(mContext)) {
                networkWaitTimes++;
                if (networkWaitTimes == 1) {
                    Toast.makeText(mContext, R.string.v8_live_net_lost, Toast.LENGTH_SHORT).show();
                }
                mHandler.removeCallbacks(this);
                mHandler.postDelayed(this, NETWORK_WAIT_RETRY_MS);
                return;
            }
            networkWaitTimes = 0;

            // ---- 线路择优 ----
            // 原来是无脑 nextSource()：五条线里四条是死的，用户就得挨四次超时才换得走。
            // 这里在<b>第一次</b>失败时把线路按「失败次数 + 上次测速分数」重排一次，
            // 当前这条线跟着挪到它该在的位置，后面仍走原来的 nextSource()——
            // 于是换线变成「按质量顺序往下走」，而不是「按源站给的顺序往下走」。
            //
            // 只在第一次失败时排：每次失败都重排的话，测速还没回来就白排，
            // 而且线路号会连续跳动，看着像在乱切。
            java.util.List<String> urls = currentLiveChannelItem.getChannelUrls();
            int total = urls == null ? 0 : urls.size();
            if (total > 1 && currentLiveChangeSourceTimes == 0) {
                // 分不够就先在后台攒一轮，不挡这次换线；下次进这个台就用得上
                if (!LiveLineProbe.hasFreshScores(urls)) {
                    LiveLineProbe.probeAsync(urls, null);
                }
                currentLiveChannelItem.applyOrder(LiveLineProbe.rank(urls));
            }

            currentLiveChangeSourceTimes++;
            if (total == currentLiveChangeSourceTimes) {
                currentLiveChangeSourceTimes = 0;

                // 这一台的一轮线路全试完了 —— 把「本台挂了」这件事说出来，再跳下一个台。
                // 以前是静默跳：用户按了确定，画面黑一下换了个频道，既不知道刚才那个台挂了，
                // 也不知道是自己按错了、还是它自己跳的。面板上那一行同时也打上「线路暂不可用」，
                // 切回来还能看见（时间窗见 LiveChannelItemAdapter.FAIL_HINT_WINDOW_MS）。
                final String failName = LiveChannelCardAdapter.cleanName(
                        currentLiveChannelItem.getChannelName() == null
                                ? "" : currentLiveChannelItem.getChannelName());
                currentLiveChannelItem.markAllSourceFailed();
                refreshChannelRow(currentLiveChannelItem);
                Toast.makeText(mContext,
                        mContext.getString(R.string.v8_live_all_failed_switch, failName, total),
                        Toast.LENGTH_SHORT).show();

                Integer[] groupChannelIndex = getNextChannel(Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false) ? -1 : 1);
                playChannel(groupChannelIndex[0], groupChannelIndex[1], false);
            } else {
                playNextSource();
            }
        }
    };

    private final Runnable mConnectTimeoutReplayRun = new Runnable() {
        @Override
        public void run() {
            replayChannel();
        }
    };

    /**
     * 让面板里某一行重新走一遍 bind。
     *
     * <p>用在「刚被打上线路故障标记」这种场合：面板此刻可能是收起状态，
     * notifyItemChanged 对不可见的列表是零成本的，等下次展开自然就是新状态。
     */
    private void refreshChannelRow(LiveChannelItem item) {
        if (item == null || liveChannelItemAdapter == null) return;
        int pos = liveChannelItemAdapter.getData().indexOf(item);
        if (pos >= 0) liveChannelItemAdapter.notifyItemChanged(pos);
    }

    private void initEpgListView() {
        mEpgInfoGridView.setHasFixedSize(true);
        mEpgInfoGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        epgListAdapter = new LiveEpgAdapter();
        mEpgInfoGridView.setAdapter(epgListAdapter);

        mEpgInfoGridView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
            }
        });
        //电视
        mEpgInfoGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                epgListAdapter.setFocusedEpgIndex(-1);
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
                epgListAdapter.setFocusedEpgIndex(position);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {

                Date date = epgDateAdapter.getSelectedIndex() < 0 ? new Date() :
                        epgDateAdapter.getData().get(epgDateAdapter.getSelectedIndex()).getDateParamVal();
                SimpleDateFormat dateFormat = new SimpleDateFormat("yyyyMMdd");
                dateFormat.setTimeZone(TimeZone.getTimeZone("GMT+8:00"));
                Epginfo selectedData = epgListAdapter.getItem(position);
                String targetDate = dateFormat.format(date);
                String shiyiStartdate = targetDate + selectedData.originStart.replace(":", "") + "30";
                String shiyiEnddate = targetDate + selectedData.originEnd.replace(":", "") + "30";
                Date now = new Date();
                if (now.compareTo(selectedData.startdateTime) < 0) {
                    return;
                }
                epgListAdapter.setSelectedEpgIndex(position);
                if (now.compareTo(selectedData.startdateTime) >= 0 && now.compareTo(selectedData.enddateTime) <= 0) {
                    mVideoView.release();
                    isSHIYI = false;
                    mVideoView.setUrl(currentLiveChannelItem.getUrl(), setPlayHeaders(currentLiveChannelItem.getUrl()));
                    mVideoView.start();
                    epgListAdapter.setShiyiSelection(-1, false, timeFormat.format(date));
                }
                if (now.compareTo(selectedData.startdateTime) < 0) {

                } else {
                    mVideoView.release();
                    shiyi_time = shiyiStartdate + "-" + shiyiEnddate;
                    isSHIYI = true;
                    mVideoView.setUrl(currentLiveChannelItem.getUrl() + "?playseek=" + shiyi_time, setPlayHeaders(currentLiveChannelItem.getUrl()));
                    mVideoView.start();
                    epgListAdapter.setShiyiSelection(position, true, timeFormat.format(date));
                    epgListAdapter.notifyDataSetChanged();
                    mEpgInfoGridView.setSelectedPosition(position);
                }
            }
        });

        //手机/模拟器
        epgListAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                Date date = epgDateAdapter.getSelectedIndex() < 0 ? new Date() :
                        epgDateAdapter.getData().get(epgDateAdapter.getSelectedIndex()).getDateParamVal();
                SimpleDateFormat dateFormat = new SimpleDateFormat("yyyyMMdd");
                dateFormat.setTimeZone(TimeZone.getTimeZone("GMT+8:00"));
                Epginfo selectedData = epgListAdapter.getItem(position);
                String targetDate = dateFormat.format(date);
                String shiyiStartdate = targetDate + selectedData.originStart.replace(":", "") + "30";
                String shiyiEnddate = targetDate + selectedData.originEnd.replace(":", "") + "30";
                Date now = new Date();
                if (now.compareTo(selectedData.startdateTime) < 0) {
                    return;
                }
                epgListAdapter.setSelectedEpgIndex(position);
                if (now.compareTo(selectedData.startdateTime) >= 0 && now.compareTo(selectedData.enddateTime) <= 0) {
                    mVideoView.release();
                    isSHIYI = false;
                    mVideoView.setUrl(currentLiveChannelItem.getUrl(), setPlayHeaders(currentLiveChannelItem.getUrl()));
                    mVideoView.start();
                    epgListAdapter.setShiyiSelection(-1, false, timeFormat.format(date));
                }
                if (now.compareTo(selectedData.startdateTime) < 0) {

                } else {
                    mVideoView.release();
                    shiyi_time = shiyiStartdate + "-" + shiyiEnddate;
                    isSHIYI = true;
                    mVideoView.setUrl(currentLiveChannelItem.getUrl() + "?playseek=" + shiyi_time, setPlayHeaders(currentLiveChannelItem.getUrl()));
                    mVideoView.start();
                    epgListAdapter.setShiyiSelection(position, true, timeFormat.format(date));
                    epgListAdapter.notifyDataSetChanged();
                    mEpgInfoGridView.setSelectedPosition(position);
                }
            }
        });
    }

    private void initEpgDateView() {
        mEpgDateGridView.setHasFixedSize(true);
        mEpgDateGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));

        epgDateAdapter = new LiveEpgDateAdapter();
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(new Date());
//        SimpleDateFormat datePresentFormat = new SimpleDateFormat("dd-MMM", Locale.ENGLISH);
        SimpleDateFormat datePresentFormat = new SimpleDateFormat("EEEE", Locale.SIMPLIFIED_CHINESE);
        calendar.add(Calendar.DAY_OF_MONTH, -6);
        for (int i = 0; i < 9; i++) {
            Date dateIns = calendar.getTime();
            LiveEpgDate epgDate = new LiveEpgDate();
            epgDate.setIndex(i);

            // takagen99: Yesterday / Today / Tomorrow
            if (i == 5) {
                epgDate.setDatePresented("昨天");
            } else if (i == 6) {
                epgDate.setDatePresented("今天");
            } else if (i == 7) {
                epgDate.setDatePresented("明天");
            } else if (i == 8) {
                epgDate.setDatePresented("后天");
            } else {
                epgDate.setDatePresented(datePresentFormat.format(dateIns));
            }

            epgDate.setDateParamVal(dateIns);
            epgDateAdapter.addData(epgDate);
            calendar.add(Calendar.DAY_OF_MONTH, 1);
        }
        mEpgDateGridView.setAdapter(epgDateAdapter);
        mEpgDateGridView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
            }
        });

        //电视
        mEpgDateGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                epgDateAdapter.setFocusedIndex(-1);
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
                epgDateAdapter.setFocusedIndex(position);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
                epgDateAdapter.setSelectedIndex(position);
                getEpg(epgDateAdapter.getData().get(position).getDateParamVal());
            }
        });

        //手机/模拟器
        epgDateAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
                epgDateAdapter.setSelectedIndex(position);
                getEpg(epgDateAdapter.getData().get(position).getDateParamVal());
            }
        });
        epgDateAdapter.setSelectedIndex(1);
    }

    private void initChannelGroupView() {
        mGroupGridView.setHasFixedSize(true);
        mGroupGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));

        liveChannelGroupAdapter = new LiveChannelGroupAdapter();
        mGroupGridView.setAdapter(liveChannelGroupAdapter);
        mGroupGridView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
            }
        });

        //电视
        mGroupGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                selectChannelGroup(position, true, -1);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                if (isNeedInputPassword(position)) {
                    showPasswordDialog(position, -1);
                }
            }
        });

        //手机/模拟器
        liveChannelGroupAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                selectChannelGroup(position, false, -1);
            }
        });
    }

    private void selectChannelGroup(int groupIndex, boolean focus, int liveChannelIndex) {
        if (focus) {
            liveChannelGroupAdapter.setFocusedGroupIndex(groupIndex);
            liveChannelItemAdapter.setFocusedChannelIndex(-1);
        }
        if ((groupIndex > -1 && groupIndex != liveChannelGroupAdapter.getSelectedGroupIndex()) || isNeedInputPassword(groupIndex)) {
            liveChannelGroupAdapter.setSelectedGroupIndex(groupIndex);
            if (isNeedInputPassword(groupIndex)) {
                showPasswordDialog(groupIndex, liveChannelIndex);
                return;
            }
            loadChannelGroupDataAndPlay(groupIndex, liveChannelIndex);
        }
        if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelListRun);
            mHandler.postDelayed(mHideChannelListRun, 6000);
        }
    }

    private void initLiveChannelView() {
        mChannelGridView.setHasFixedSize(true);
        mChannelGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));

        liveChannelItemAdapter = new LiveChannelItemAdapter();
        mChannelGridView.setAdapter(liveChannelItemAdapter);
        mChannelGridView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
            }
        });

        //电视
        mChannelGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                if (position < 0) return;
                liveChannelGroupAdapter.setFocusedGroupIndex(-1);
                liveChannelItemAdapter.setFocusedChannelIndex(position);
                mHandler.removeCallbacks(mHideChannelListRun);
                mHandler.postDelayed(mHideChannelListRun, 6000);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                clickLiveChannel(position);
            }
        });

        //手机/模拟器
        liveChannelItemAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                clickLiveChannel(position);
            }
        });

        // 频道列选到最后一行再按 ↓ = 去底部「节目单」横条。
        // 交给默认的 focusSearch 也行，但它会先在 RecyclerView 内部找出屏的 item、
        // 落点经常跑到分组列那一侧；这里显式接管，方向是确定的。
        mChannelGridView.setOnInBorderKeyEventListener(new TvRecyclerView.OnInBorderKeyEventListener() {
            @Override
            public boolean onInBorderKeyEvent(int direction, View focused) {
                if (direction == View.FOCUS_DOWN && mEpgBar != null
                        && mEpgBar.getVisibility() == View.VISIBLE) {
                    return mEpgBar.requestFocus();
                }
                return false;
            }
        });
    }

    private void clickLiveChannel(int position) {
        liveChannelItemAdapter.setSelectedChannelIndex(position);

        // Set default as Today
        epgDateAdapter.setSelectedIndex(6);

        if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
            mHandler.removeCallbacks(mHideChannelListRun);
            mHandler.post(mHideChannelListRun);
//            mHandler.postDelayed(mHideChannelListRun, 500);
        }
        playChannel(liveChannelGroupAdapter.getSelectedGroupIndex(), position, false);
    }

    private void initSettingGroupView() {
        mSettingGroupView.setHasFixedSize(true);
        mSettingGroupView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));

        liveSettingGroupAdapter = new LiveSettingGroupAdapter();
        mSettingGroupView.setAdapter(liveSettingGroupAdapter);
        mSettingGroupView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                mHandler.removeCallbacks(mHideSettingLayoutRun);
                mHandler.postDelayed(mHideSettingLayoutRun, 5000);
            }
        });

        //电视
        mSettingGroupView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                selectSettingGroup(position, true);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        });

        //手机/模拟器
        liveSettingGroupAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                selectSettingGroup(position, false);
            }
        });
    }

    private void selectSettingGroup(int position, boolean focus) {
        if (!isCurrentLiveChannelValid()) return;
        if (focus) {
            liveSettingGroupAdapter.setFocusedGroupIndex(position);
            liveSettingItemAdapter.setFocusedItemIndex(-1);
        }
        if (position == liveSettingGroupAdapter.getSelectedGroupIndex() || position < -1)
            return;

        liveSettingGroupAdapter.setSelectedGroupIndex(position);
        liveSettingItemAdapter.setNewData(liveSettingGroupList.get(position).getLiveSettingItems());

        switch (position) {
            case 0:
                liveSettingItemAdapter.selectItem(currentLiveChannelItem.getSourceIndex(), true, false);
                break;
            case 1:
                liveSettingItemAdapter.selectItem(livePlayerManager.getLivePlayerScale(), true, true);
                break;
            case 2:
                liveSettingItemAdapter.selectItem(livePlayerManager.getLivePlayerType(), true, true);
                break;
        }
        int scrollToPosition = liveSettingItemAdapter.getSelectedItemIndex();
        if (scrollToPosition < 0) scrollToPosition = 0;
        mSettingItemView.scrollToPosition(scrollToPosition);
        mHandler.removeCallbacks(mHideSettingLayoutRun);
        mHandler.postDelayed(mHideSettingLayoutRun, 5000);
    }

    private void initSettingItemView() {
        mSettingItemView.setHasFixedSize(true);
        mSettingItemView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));

        liveSettingItemAdapter = new LiveSettingItemAdapter();
        mSettingItemView.setAdapter(liveSettingItemAdapter);
        mSettingItemView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                mHandler.removeCallbacks(mHideSettingLayoutRun);
                mHandler.postDelayed(mHideSettingLayoutRun, 5000);
            }
        });

        //电视
        mSettingItemView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                if (position < 0) return;
                liveSettingGroupAdapter.setFocusedGroupIndex(-1);
                liveSettingItemAdapter.setFocusedItemIndex(position);
                mHandler.removeCallbacks(mHideSettingLayoutRun);
                mHandler.postDelayed(mHideSettingLayoutRun, 5000);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                clickSettingItem(position);
            }
        });

        //手机/模拟器
        liveSettingItemAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                clickSettingItem(position);
            }
        });
    }

    private void clickSettingItem(int position) {
        int settingGroupIndex = liveSettingGroupAdapter.getSelectedGroupIndex();
        if (settingGroupIndex < 4) {
            if (position == liveSettingItemAdapter.getSelectedItemIndex())
                return;
            liveSettingItemAdapter.selectItem(position, true, true);
        }
        switch (settingGroupIndex) {
            case 0://线路切换
                currentLiveChannelItem.setSourceIndex(position);
                playChannel(currentChannelGroupIndex, currentLiveChannelIndex, true);
                break;
            case 1://画面比例
                livePlayerManager.changeLivePlayerScale(mVideoView, position, currentLiveChannelItem.getChannelName());
                break;
            case 2://播放解码
                mVideoView.release();
                livePlayerManager.changeLivePlayerType(mVideoView, position, currentLiveChannelItem.getChannelName());
                mVideoView.setUrl(currentLiveChannelItem.getUrl(), setPlayHeaders(currentLiveChannelItem.getUrl()));
                mVideoView.start();
                break;
            case 3://超时换源
                Hawk.put(HawkConfig.LIVE_CONNECT_TIMEOUT, position);
                break;
            case 4://偏好设置
                boolean select = false;
                switch (position) {
                    case 0:
                        select = !Hawk.get(HawkConfig.LIVE_SHOW_TIME, false);
                        Hawk.put(HawkConfig.LIVE_SHOW_TIME, select);
                        showTime();
                        break;
                    case 1:
                        select = !Hawk.get(HawkConfig.LIVE_SHOW_NET_SPEED, false);
                        Hawk.put(HawkConfig.LIVE_SHOW_NET_SPEED, select);
                        showNetSpeed();
                        break;
                    case 2:
                        select = !Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false);
                        Hawk.put(HawkConfig.LIVE_CHANNEL_REVERSE, select);
                        break;
                    case 3:
                        select = !Hawk.get(HawkConfig.LIVE_CROSS_GROUP, false);
                        Hawk.put(HawkConfig.LIVE_CROSS_GROUP, select);
                        break;
                    case 4:
                        // takagen99 : Added Skip Password Option
                        select = !Hawk.get(HawkConfig.LIVE_SKIP_PASSWORD, false);
                        Hawk.put(HawkConfig.LIVE_SKIP_PASSWORD, select);
                        break;
                    case 5:
                        // 收藏当前正在看的台。和频道表里长按 OK 是同一件事 ——
                        // 只是入口在这儿，因为「看着这一台、想把它收起来」是当下最直接的动作。
                        // 列表那边也是同一份数据（FavoriteStore），两处不会各存一份
                        boolean wasFav = FavoriteStore.isFav(currentLiveChannelItem);
                        if (!wasFav && FavoriteStore.isFull()) {
                            Toast.makeText(mContext,
                                    getString(R.string.v8_fav_toast_full, FavoriteStore.MAX),
                                    Toast.LENGTH_SHORT).show();
                            // 这里必须 return 而不是 break —— break 会落到下面那句
                            // selectItem(position, select=false, ...)，把「关闭密码」这个
                            // 开关的状态显示成关掉的，其实是开着的。走人之前手动续一下
                            // 面板的自动收起计时，别让用户刚按完就眼看着面板消失
                            mHandler.removeCallbacks(mHideSettingLayoutRun);
                            mHandler.postDelayed(mHideSettingLayoutRun, 5000);
                            return;
                        }
                        // 判断和写入都认首路地址；不能用当前线路，否则切到第二路后
                        // 「取消收藏」会找不到首路收藏记录，反而新增一条。
                        select = FavoriteStore.toggle(currentLiveChannelItem, "");
                        if (select == wasFav) {
                            // 写盘失败：select 是重新读出的真实状态，不能弹反方向的成功提示
                            Toast.makeText(mContext, R.string.v8_fav_toast_save_failed,
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(mContext,
                                    select ? getString(R.string.v8_fav_toast_add, currentLiveChannelItem.getChannelName())
                                            : getString(R.string.v8_fav_toast_del, currentLiveChannelItem.getChannelName()),
                                    Toast.LENGTH_SHORT).show();
                            // 侧栏那颗星的数据源就是 adapter 里的 item，重绑一次让它跟上；
                            // 列表这会儿是收起的，notify 不会抢焦点
                            if (liveChannelItemAdapter != null) liveChannelItemAdapter.notifyDataSetChanged();
                        }
                        break;
//                    case 5:
//                        // takagen99 : Added Live History list selection - 直播列表
//                        ArrayList<String> liveHistory = Hawk.get(HawkConfig.LIVE_HISTORY, new ArrayList<String>());
//                        if (liveHistory.isEmpty())
//                            return;
//                        String current = Hawk.get(HawkConfig.LIVE_URL, "");
//                        int idx = 0;
//                        if (liveHistory.contains(current))
//                            idx = liveHistory.indexOf(current);
//                        ApiHistoryDialog dialog = new ApiHistoryDialog(LivePlayActivity.this);
//                        dialog.setTip(getString(R.string.dia_history_live));
//                        dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
//                            @Override
//                            public void click(String liveURL) {
//                                Hawk.put(HawkConfig.LIVE_URL, liveURL);
//                                liveChannelGroupList.clear();
//                                try {
//                                    liveURL = Base64.encodeToString(liveURL.getBytes("UTF-8"), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP);
//                                    liveURL = "http://127.0.0.1:9978/proxy?do=live&type=txt&ext=" + liveURL;
//                                    loadProxyLives(liveURL);
//                                } catch (Throwable th) {
//                                    th.printStackTrace();
//                                }
//                                dialog.dismiss();
//                            }
//
//                            @Override
//                            public void del(String value, ArrayList<String> data) {
//                                Hawk.put(HawkConfig.LIVE_HISTORY, data);
//                            }
//                        }, liveHistory, idx);
//                        dialog.show();
//                        break;
                }
                liveSettingItemAdapter.selectItem(position, select, false);
                break;
            case 5:// 直播历史 takagen99 : Live History
                switch (position) {
                    case 0:
                        // takagen99 : Added Live History list selection - 直播列表
                        ArrayList<String> liveHistory = Hawk.get(HawkConfig.LIVE_HISTORY, new ArrayList<String>());
                        if (liveHistory.isEmpty())
                            return;
                        String current = Hawk.get(HawkConfig.LIVE_URL, "");
                        int idx = 0;
                        if (liveHistory.contains(current))
                            idx = liveHistory.indexOf(current);
                        ApiHistoryDialog dialog = new ApiHistoryDialog(LivePlayActivity.this);
                        dialog.setTip(getString(R.string.dia_history_live));
                        dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
                            @Override
                            public void click(String liveURL) {
                                Hawk.put(HawkConfig.LIVE_URL, liveURL);
                                liveChannelGroupList.clear();
                                try {
                                    liveURL = Base64.encodeToString(liveURL.getBytes("UTF-8"), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP);
                                    liveURL = "http://127.0.0.1:9978/proxy?do=live&type=txt&ext=" + liveURL;
                                    loadProxyLives(liveURL);
                                } catch (Throwable th) {
                                    th.printStackTrace();
                                }
                                dialog.dismiss();
                            }

                            @Override
                            public void del(String value, ArrayList<String> data) {
                                Hawk.put(HawkConfig.LIVE_HISTORY, data);
                            }
                        }, liveHistory, idx);
                        dialog.show();
                        break;
                }
                break;
            case 6:// 退出直播 takagen99 : Added Exit Option
                switch (position) {
                    case 0:
                        finish();
                        break;
                }
                break;
        }
        mHandler.removeCallbacks(mHideSettingLayoutRun);
        mHandler.postDelayed(mHideSettingLayoutRun, 5000);
    }

    /**
     * 频道表就绪：关掉看门狗、退出空态、进正常播放流程。
     * 以前这里散着写 showSuccess() + initLiveState()，加状态机会漏一条分支。
     */
    private void liveReady() {
        liveEmptyShown = false;
        mHandler.removeCallbacks(mLiveTimeoutRun);
        showSuccess();
        initLiveState();
        // 进页面先把频道列表亮出来 —— 顶栏只在列表态出现，用户第一眼就能看到
        // 顶上那排标签，想切走直接左右按，不必先退回首页。6 秒没人动它自己收。
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !liveEmptyShown) showChannelList();
            }
        }, 400);
    }

    /** 停在直播页显示「为什么没有内容」，而不是 Toast 完就把用户踢回首页 */
    private void showLiveEmpty(final String title, final String sub) {
        liveEmptyShown = true;
        mHandler.removeCallbacks(mLiveTimeoutRun);
        showCallback(LiveEmptyCallback.class);
        applyLiveEmptyText(title, sub);
        // 空态也要留住顶栏：这才是「没内容也能切走」的关键，
        // 否则用户只能一路按返回。顶栏在外层，不会被 LoadSir 的空态盖掉。
        showLiveTopBar();
        // 空态里没有任何可聚焦的东西，把焦点交给顶栏，左右就能选标签
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (liveEmptyShown && liveTopBarShown && liveNavCurrent != null
                        && getCurrentFocus() == null) {
                    liveNavCurrent.requestFocus();
                }
            }
        }, 150);
        // LoadSir 1.3.8 的 Callback 视图是构建期就 inflate 好的，onAttach/onViewCreate
        // 在它内部没有调用点，所以文案只能拿到视图之后自己写；再补一帧，防首次时序差。
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                applyLiveEmptyText(title, sub);
            }
        });
    }

    private void applyLiveEmptyText(String title, String sub) {
        View t = findViewById(R.id.lvEmptyTitle);
        if (t instanceof TextView && title != null) ((TextView) t).setText(title);
        View s = findViewById(R.id.lvEmptySub);
        if (s instanceof TextView && sub != null) ((TextView) s).setText(sub);
    }

    private void retryLoadChannelList() {
        showLoading();
        initLiveChannelList();
    }

    private void initLiveChannelList() {
        List<LiveChannelGroup> list = ApiConfig.get().getChannelGroupList();
        if (list == null || list.isEmpty()) {
            // 配置接口没给频道表（或给了个空源）时，先看有没有打包在 assets 里的内置源。
            // 没网、没配源也要能看到台 —— 和手机版是同一套兜底。
            if (ApiConfig.get().loadBuiltinLives()) {
                list = ApiConfig.get().getChannelGroupList();
            }
        }
        if (list == null || list.isEmpty()) {
            showLiveEmpty("直播频道还没准备好",
                    "当前接口没有提供直播频道\n换一个片源，或稍后再进来看看");
            return;
        }
        if (LivePreload.isProxyOnly(list)) {
            // 配置里只给了 127.0.0.1 代理地址，真实频道表要另外拉。
            // 首页焦点停在「直播」时已经预热过一次，这里先等它的结果，别重复请求。
            if (LivePreload.getState() == LivePreload.ST_LOADING) {
                showLoading();
                waitPreload(0);
                return;
            }
            loadProxyLives(list.get(0).getGroupName());
            return;
        }
        liveChannelGroupList.clear();
        liveChannelGroupList.addAll(list);
        liveReady();
    }

    /** 等预热结果，最多 6 秒；超时就自己再拉一次 */
    private void waitPreload(final int tick) {
        if (LivePreload.isReady()) {
            initLiveChannelList();
            return;
        }
        if (tick >= 60) {
            List<LiveChannelGroup> list = ApiConfig.get().getChannelGroupList();
            if (LivePreload.isProxyOnly(list)) {
                loadProxyLives(list.get(0).getGroupName());
            } else {
                initLiveChannelList();
            }
            return;
        }
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                waitPreload(tick + 1);
            }
        }, 100);
    }

    //加载列表
    public void loadProxyLives(String url) {
        final String proxyUrl = url;
        String realUrl = LivePreload.decodeProxyUrl(url);
        if (realUrl == null) {
            // 兼容老逻辑：偶尔 ext 用的是非 URL_SAFE 的 base64
            try {
                Uri parsedUrl = Uri.parse(url);
                realUrl = new String(Base64.decode(parsedUrl.getQueryParameter("ext"),
                        Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
            } catch (Throwable th) {
                realUrl = null;
            }
        }
        if (realUrl == null || realUrl.trim().isEmpty()) {
            showLiveEmpty("直播地址解析失败",
                    "这个片源的直播配置不完整\n换一个片源试试，或反馈给配置作者");
            return;
        }
        final String url2 = realUrl.trim();

        showLoading();
        // 看门狗：源站挂住的时候 OkGo 可能几十秒才超时，用户只会觉得「一直在加载」
        mHandler.removeCallbacks(mLiveTimeoutRun);
        mHandler.postDelayed(mLiveTimeoutRun, LIVE_LOAD_TIMEOUT_MS);

        OkGo.<String>get(url2).execute(new AbsCallback<String>() {

            @Override
            public String convertResponse(okhttp3.Response response) throws Throwable {
                return response.body().string();
            }

            @Override
            public void onSuccess(Response<String> response) {
                JsonArray livesArray;
                LinkedHashMap<String, LinkedHashMap<String, TxtSubscribe.Channel>> linkedHashMap = new LinkedHashMap<>();
                TxtSubscribe.parse(linkedHashMap, response.body());
                livesArray = TxtSubscribe.live2JsonArray(linkedHashMap);

                ApiConfig.get().loadLives(livesArray);
                List<LiveChannelGroup> list = ApiConfig.get().getChannelGroupList();
                if (list == null || list.isEmpty() || LivePreload.isProxyOnly(list)) {
                    showLiveEmpty("这份直播源是空的",
                            "地址能连通，但里面没有解析出任何频道\n换一个片源试试");
                    return;
                }
                liveChannelGroupList.clear();
                liveChannelGroupList.addAll(list);

                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        liveReady();
                    }
                });
            }

            @Override
            public void onError(Response<String> response) {
                super.onError(response);
                Throwable t = response == null ? null : response.getException();
                String why = t == null ? "" : "（" + t.getClass().getSimpleName() + "）";
                LOG.e("echo---LivePlayActivity loadProxyLives error " + proxyUrl + " " + t);
                showLiveEmpty("直播源连不上" + why,
                        "这个片源的直播地址暂时打不开\n按 OK 重试，或者换个片源再进来");
            }
        });
    }

    private static final long LIVE_LOAD_TIMEOUT_MS = 15_000L;

    private boolean liveEmptyShown = false;

    private final Runnable mLiveTimeoutRun = new Runnable() {
        @Override
        public void run() {
            if (liveEmptyShown) return;
            showLiveEmpty("直播源响应太慢",
                    "等了 15 秒还没拿到频道表\n按 OK 重试，或换个片源再进来");
        }
    };

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_LIVEPLAY_UPDATE) {
            Bundle bundle = (Bundle) event.obj;
            int channelGroupIndex = bundle.getInt("groupIndex", 0);
            int liveChannelIndex = bundle.getInt("channelIndex", 0);
            if (channelGroupIndex != liveChannelGroupAdapter.getSelectedGroupIndex())
                selectChannelGroup(channelGroupIndex, true, liveChannelIndex);
            else {
                clickLiveChannel(liveChannelIndex);
                mGroupGridView.scrollToPosition(channelGroupIndex);
                mChannelGridView.scrollToPosition(liveChannelIndex);
                playChannel(channelGroupIndex, liveChannelIndex, false);
            }
        }
    }

    private void initLiveState() {
        int lastChannelGroupIndex = -1;
        int lastLiveChannelIndex = -1;
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            lastChannelGroupIndex = bundle.getInt("groupIndex", 0);
            lastLiveChannelIndex = bundle.getInt("channelIndex", 0);
        } else {
            Pair<Integer, Integer> lastChannel = JavaUtil.findLiveLastChannel(liveChannelGroupList);
            lastChannelGroupIndex = lastChannel.getFirst();
            lastLiveChannelIndex = lastChannel.getSecond();
        }

        livePlayerManager.init(mVideoView);
        showTime();
        showNetSpeed();
        tvLeftChannelListLayout.setVisibility(View.INVISIBLE);
        tvRightSettingLayout.setVisibility(View.INVISIBLE);
        forceHideLiveTopBar();

        liveChannelGroupAdapter.setNewData(liveChannelGroupList);
        selectChannelGroup(lastChannelGroupIndex, false, lastLiveChannelIndex);
    }

    private boolean isListOrSettingLayoutVisible() {
        return tvLeftChannelListLayout.getVisibility() == View.VISIBLE || tvRightSettingLayout.getVisibility() == View.VISIBLE;
    }

    // =====================================================================
    //  v8 顶栏
    // =====================================================================

    private void initLiveTopBar() {
        liveTopBar = findViewById(R.id.liveTopBar);
        // 直播页自己也有一个 tvTime（播放器码流时间），id 会撞，
        // 所以顶栏用 liveNavBox / liveTopTime / liveTopDate 这组独立 id。
        // focusSwitch=true：焦点落到哪一格就直接切页，跟首页一致。
        liveNavCurrent = V8TopBar.attach(this, V8TopBar.NAV_LIVE,
                R.id.liveNavBox, R.id.liveTopTime, R.id.liveTopDate, true);
    }

    private void showLiveTopBar() {
        if (liveTopBar == null || liveTopBarShown) return;
        liveTopBarShown = true;
        liveTopBar.animate().cancel();
        liveTopBar.setAlpha(0f);
        liveTopBar.setVisibility(View.VISIBLE);
        liveTopBar.animate().alpha(1f).setDuration(160)
                .setInterpolator(new DecelerateInterpolator()).start();
        setPlayerSpeedVisible(false);
    }

    private void hideLiveTopBar() {
        if (liveTopBar == null || !liveTopBarShown) return;
        // 焦点还在顶栏上（或正往下走）就别收，用户还在挑标签
        if (liveTopBar.hasFocus()) return;
        forceHideLiveTopBar();
    }

    private void forceHideLiveTopBar() {
        if (liveTopBar == null) return;
        liveTopBarShown = false;
        liveTopBar.animate().cancel();
        liveTopBar.setAlpha(1f);
        liveTopBar.setVisibility(View.GONE);
        setPlayerSpeedVisible(true);
    }

    /**
     * 播放器自带的码率 + 转圈（tag = top_container_hide）和 v8 顶栏的时钟在同一个角上，
     * 顶栏一出来就是两个数字叠着印（实测「0.06 Mbps」直接压掉「12:53」）。
     * 顶栏可见时把它整块收掉，顶栏收起来再还原 —— 码率本身没丢，只是让位。
     */
    private void setPlayerSpeedVisible(boolean visible) {
        if (mSpeedTop == null) {
            View root = findViewById(android.R.id.content);
            if (root == null) return;
            mSpeedTop = root.findViewWithTag("top_container_hide");
            if (mSpeedTop == null) return;
        }
        mSpeedTop.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /**
     * 顶栏与频道列表之间的焦点桥。
     * <p>
     * 列表停在第一项时再按 ↑ → 进顶栏；焦点在顶栏按 ↓ → 回列表。
     * 没这座桥的话顶栏就是个看得见摸不着的装饰，切标签还得按返回。
     *
     * @return true 表示这个键已经被吃掉，不再往下传
     */
    private boolean handleTopBarKey(int keyCode) {
        if (!liveTopBarShown || liveTopBar == null) return false;

        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && liveTopBar.hasFocus()) {
            return focusBackToChannelList();
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && listAtTopOrEmpty()) {
            if (liveNavCurrent != null) {
                liveNavCurrent.requestFocus();
            } else {
                liveTopBar.requestFocus();
            }
            // 人已经在顶栏上了，别让频道列表按 6 秒自动收
            mHandler.removeCallbacks(mHideChannelListRun);
            return true;
        }
        return false;
    }

    /** 空态，或者焦点停在频道/分组列表的第一项 */
    private boolean listAtTopOrEmpty() {
        if (liveEmptyShown) return true;
        View focus = getCurrentFocus();
        if (focus == null) return false;
        if (isDescendantOf(mGroupGridView, focus)) {
            return mGroupGridView.getSelectedPosition() <= 0;
        }
        if (isDescendantOf(mChannelGridView, focus)) {
            return mChannelGridView.getSelectedPosition() <= 0;
        }
        return false;
    }

    private boolean focusBackToChannelList() {
        if (liveEmptyShown) {
            // 空态没有列表可回，↓ 就当作重试
            retryLoadChannelList();
            return true;
        }
        if (tvLeftChannelListLayout.getVisibility() != View.VISIBLE) {
            showChannelList();
            return true;
        }
        RecyclerView.ViewHolder holder =
                mChannelGridView.findViewHolderForAdapterPosition(Math.max(currentLiveChannelIndex, 0));
        if (holder != null) {
            holder.itemView.requestFocus();
        } else {
            mGroupGridView.requestFocus();
        }
        mHandler.removeCallbacks(mHideChannelListRun);
        mHandler.postDelayed(mHideChannelListRun, 6000);
        return true;
    }

    private boolean isDescendantOf(View parent, View child) {
        if (parent == null || child == null) return false;
        View p = child;
        while (p != null) {
            if (p == parent) return true;
            ViewParent vp = p.getParent();
            p = vp instanceof View ? (View) vp : null;
        }
        return false;
    }

    private void initLiveSettingGroupList() {
        ArrayList<String> groupNames = new ArrayList<>(Arrays.asList("线路选择", "画面比例", "播放解码", "超时换源", "偏好设置", "直播地址", "退出直播"));
        ArrayList<ArrayList<String>> itemsArrayList = new ArrayList<>();
        ArrayList<String> sourceItems = new ArrayList<>();
        ArrayList<String> scaleItems = new ArrayList<>(Arrays.asList("默认", "16:9", "4:3", "填充", "原始", "裁剪"));
        ArrayList<String> playerDecoderItems = new ArrayList<>(Arrays.asList("系统", "ijk硬解", "ijk软解", "exo"));
        ArrayList<String> timeoutItems = new ArrayList<>(Arrays.asList("关", "5s", "10s", "15s", "20s", "25s", "30s"));
        ArrayList<String> personalSettingItems = new ArrayList<>(Arrays.asList("显示时间", "显示网速", "换台反转", "跨选分类", "关闭密码",
                // 收藏本台挂在「偏好设置」这一组最后：它是一个开关（选中 = 当前台已收藏），
                // 和上面那几项是同一套操作手感，单独开一组反而要多按一次左右
                getString(R.string.v8_fav_current)));
        ArrayList<String> liveAdd = new ArrayList<>(Arrays.asList("列表历史"));
        ArrayList<String> exitConfirm = new ArrayList<>(Arrays.asList("确定"));
        itemsArrayList.add(sourceItems);
        itemsArrayList.add(scaleItems);
        itemsArrayList.add(playerDecoderItems);
        itemsArrayList.add(timeoutItems);
        itemsArrayList.add(personalSettingItems);
        itemsArrayList.add(liveAdd);
        itemsArrayList.add(exitConfirm);

        liveSettingGroupList.clear();
        for (int i = 0; i < groupNames.size(); i++) {
            LiveSettingGroup liveSettingGroup = new LiveSettingGroup();
            ArrayList<LiveSettingItem> liveSettingItemList = new ArrayList<>();
            liveSettingGroup.setGroupIndex(i);
            liveSettingGroup.setGroupName(groupNames.get(i));
            for (int j = 0; j < itemsArrayList.get(i).size(); j++) {
                LiveSettingItem liveSettingItem = new LiveSettingItem();
                liveSettingItem.setItemIndex(j);
                liveSettingItem.setItemName(itemsArrayList.get(i).get(j));
                liveSettingItemList.add(liveSettingItem);
            }
            liveSettingGroup.setLiveSettingItems(liveSettingItemList);
            liveSettingGroupList.add(liveSettingGroup);
        }
        liveSettingGroupList.get(3).getLiveSettingItems().get(Hawk.get(HawkConfig.LIVE_CONNECT_TIMEOUT, 2)).setItemSelected(true);
        liveSettingGroupList.get(4).getLiveSettingItems().get(0).setItemSelected(Hawk.get(HawkConfig.LIVE_SHOW_TIME, false));
        liveSettingGroupList.get(4).getLiveSettingItems().get(1).setItemSelected(Hawk.get(HawkConfig.LIVE_SHOW_NET_SPEED, false));
        liveSettingGroupList.get(4).getLiveSettingItems().get(2).setItemSelected(Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false));
        liveSettingGroupList.get(4).getLiveSettingItems().get(3).setItemSelected(Hawk.get(HawkConfig.LIVE_CROSS_GROUP, false));
        liveSettingGroupList.get(4).getLiveSettingItems().get(4).setItemSelected(Hawk.get(HawkConfig.LIVE_SKIP_PASSWORD, false));
    }

    /**
     * 设置面板里「收藏本台」那颗开关的选中态，跟着当前这个台走。
     *
     * <p>不能只在 init 时算一次：用户可能是从收藏档点进来的（这个台已收藏），
     * 也可能刚在别的入口取消过。面板每开一次就按 {@link FavoriteStore} 重算一遍最稳。
     */
    private void refreshFavSettingItem() {
        try {
            LiveSettingGroup g = liveSettingGroupList.get(4);
            ArrayList<LiveSettingItem> items = g == null ? null : g.getLiveSettingItems();
            if (items == null || items.size() < 6) return;
            items.get(5).setItemSelected(FavoriteStore.isFav(currentLiveChannelItem));
        } catch (Throwable th) {
            // 面板里少亮一颗开关是小事，不能让它把播放页拖崩
            LOG.e("refreshFavSettingItem", th.toString());
        }
    }

    private void loadCurrentSourceList() {
        ArrayList<String> currentSourceNames = currentLiveChannelItem.getChannelSourceNames();
        ArrayList<LiveSettingItem> liveSettingItemList = new ArrayList<>();
        for (int j = 0; j < currentSourceNames.size(); j++) {
            LiveSettingItem liveSettingItem = new LiveSettingItem();
            liveSettingItem.setItemIndex(j);
            liveSettingItem.setItemName(currentSourceNames.get(j));
            liveSettingItemList.add(liveSettingItem);
        }
        liveSettingGroupList.get(0).setLiveSettingItems(liveSettingItemList);
    }

    void showTime() {
        if (Hawk.get(HawkConfig.LIVE_SHOW_TIME, false)) {
            mHandler.post(mUpdateTimeRun);
            tvTime.setVisibility(View.VISIBLE);
        } else {
            mHandler.removeCallbacks(mUpdateTimeRun);
            tvTime.setVisibility(View.GONE);
        }
    }

    private final Runnable mUpdateTimeRun = new Runnable() {
        @Override
        public void run() {
            Date day = new Date();
            SimpleDateFormat df = new SimpleDateFormat("HH:mm:ss");
            tvTime.setText(df.format(day));
            mHandler.postDelayed(this, 1000);
        }
    };

    private void showNetSpeed() {
        if (Hawk.get(HawkConfig.LIVE_SHOW_NET_SPEED, false)) {
            mHandler.post(mUpdateNetSpeedRun);
            tvNetSpeed.setVisibility(View.VISIBLE);
        } else {
            mHandler.removeCallbacks(mUpdateNetSpeedRun);
            tvNetSpeed.setVisibility(View.GONE);
        }
    }

    private final Runnable mUpdateNetSpeedRun = new Runnable() {
        @Override
        public void run() {
            if (mVideoView == null) return;
            tvNetSpeed.setText(String.format("%.2fMB/s", (float) mVideoView.getTcpSpeed() / 1024.0 / 1024.0));
            mHandler.postDelayed(this, 1000);
        }
    };

    private void showPasswordDialog(int groupIndex, int liveChannelIndex) {
        if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE)
            mHandler.removeCallbacks(mHideChannelListRun);

        LivePasswordDialog dialog = new LivePasswordDialog(this);
        dialog.setOnListener(new LivePasswordDialog.OnListener() {
            @Override
            public void onChange(String password) {
                if (password.equals(liveChannelGroupList.get(groupIndex).getGroupPassword())) {
                    channelGroupPasswordConfirmed.add(groupIndex);
                    loadChannelGroupDataAndPlay(groupIndex, liveChannelIndex);
                } else {
                    Toast.makeText(App.getInstance(), "密码错误", Toast.LENGTH_SHORT).show();
                }

                if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE)
                    mHandler.postDelayed(mHideChannelListRun, 6000);
            }

            @Override
            public void onCancel() {
                if (tvLeftChannelListLayout.getVisibility() == View.VISIBLE) {
                    int groupIndex = liveChannelGroupAdapter.getSelectedGroupIndex();
                    liveChannelItemAdapter.setNewData(getLiveChannels(groupIndex));
                }
            }
        });
        dialog.show();
    }

    private void loadChannelGroupDataAndPlay(int groupIndex, int liveChannelIndex) {
        liveChannelItemAdapter.setNewData(getLiveChannels(groupIndex));
        updatePanelCount(getLiveChannels(groupIndex).size());
        if (groupIndex == currentChannelGroupIndex) {
            if (currentLiveChannelIndex > -1)
                mChannelGridView.scrollToPosition(currentLiveChannelIndex);
            liveChannelItemAdapter.setSelectedChannelIndex(currentLiveChannelIndex);
        } else {
            mChannelGridView.scrollToPosition(0);
            liveChannelItemAdapter.setSelectedChannelIndex(-1);
        }

        if (liveChannelIndex > -1) {
            clickLiveChannel(liveChannelIndex);
            mGroupGridView.scrollToPosition(groupIndex);
            mChannelGridView.scrollToPosition(liveChannelIndex);
            playChannel(groupIndex, liveChannelIndex, false);
        }
    }

    /** 面板牌子右上角的「N 个台」：跟着当前分组变，换分组时数字原地跳 */
    private void updatePanelCount(int count) {
        TextView tv = findViewById(R.id.tvPanelCount);
        if (tv != null) tv.setText(getString(R.string.v8_live_panel_count, count));
    }

    private boolean isNeedInputPassword(int groupIndex) {
        return !liveChannelGroupList.get(groupIndex).getGroupPassword().isEmpty()
                && !isPasswordConfirmed(groupIndex);
    }

    private boolean isPasswordConfirmed(int groupIndex) {
        if (Hawk.get(HawkConfig.LIVE_SKIP_PASSWORD, false)) {
            return true;
        } else {
            for (Integer confirmedNum : channelGroupPasswordConfirmed) {
                if (confirmedNum == groupIndex)
                    return true;
            }
            return false;
        }
    }

    private ArrayList<LiveChannelItem> getLiveChannels(int groupIndex) {
        if (!isNeedInputPassword(groupIndex)) {
            return liveChannelGroupList.get(groupIndex).getLiveChannels();
        } else {
            return new ArrayList<>();
        }
    }

    private Integer[] getNextChannel(int direction) {
        int channelGroupIndex = currentChannelGroupIndex;
        int liveChannelIndex = currentLiveChannelIndex;

        //跨选分组模式下跳过加密频道分组（遥控器上下键换台/超时换源）
        if (direction > 0) {
            liveChannelIndex++;
            if (liveChannelIndex >= getLiveChannels(channelGroupIndex).size()) {
                liveChannelIndex = 0;
                if (Hawk.get(HawkConfig.LIVE_CROSS_GROUP, false)) {
                    do {
                        channelGroupIndex++;
                        if (channelGroupIndex >= liveChannelGroupList.size())
                            channelGroupIndex = 0;
                    } while (!liveChannelGroupList.get(channelGroupIndex).getGroupPassword().isEmpty() || channelGroupIndex == currentChannelGroupIndex);
                }
            }
        } else {
            liveChannelIndex--;
            if (liveChannelIndex < 0) {
                if (Hawk.get(HawkConfig.LIVE_CROSS_GROUP, false)) {
                    do {
                        channelGroupIndex--;
                        if (channelGroupIndex < 0)
                            channelGroupIndex = liveChannelGroupList.size() - 1;
                    } while (!liveChannelGroupList.get(channelGroupIndex).getGroupPassword().isEmpty() || channelGroupIndex == currentChannelGroupIndex);
                }
                liveChannelIndex = getLiveChannels(channelGroupIndex).size() - 1;
            }
        }

        Integer[] groupChannelIndex = new Integer[2];
        groupChannelIndex[0] = channelGroupIndex;
        groupChannelIndex[1] = liveChannelIndex;

        return groupChannelIndex;
    }

    private int getFirstNoPasswordChannelGroup() {
        for (LiveChannelGroup liveChannelGroup : liveChannelGroupList) {
            if (liveChannelGroup.getGroupPassword().isEmpty())
                return liveChannelGroup.getGroupIndex();
        }
        return -1;
    }

    private boolean isCurrentLiveChannelValid() {
        if (currentLiveChannelItem == null) {
            Toast.makeText(App.getInstance(), "请先选择频道", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }
}
