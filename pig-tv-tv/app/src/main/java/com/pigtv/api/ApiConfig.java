package com.pigtv.api;

import static com.pigtv.util.RegexUtils.getPattern;
import android.app.Activity;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Base64;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.JsLoader;
import com.github.catvod.crawler.pyLoader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.python.IPyLoader;
import com.pigtv.R;
import com.pigtv.base.App;
import com.pigtv.bean.IJKCode;
import com.pigtv.bean.LiveChannelGroup;
import com.pigtv.bean.LiveChannelItem;
import com.pigtv.bean.ParseBean;
import com.pigtv.bean.SourceBean;
import com.pigtv.server.ControlManager;
import com.pigtv.ui.activity.HomeActivity;
import com.pigtv.util.AES;
import com.pigtv.util.AdBlocker;
import com.pigtv.util.DefaultConfig;
import com.pigtv.util.HawkConfig;
import com.pigtv.util.M3U8;
import com.pigtv.util.MD5;
import com.pigtv.util.FileUtils;
import com.pigtv.util.live.TxtSubscribe;
import com.pigtv.util.VideoParseRuler;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pigtv.util.LOG;
/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
public class ApiConfig {
    /**
     * 「本地接口」的伪地址：用户在添加片源接口时一次粘了多行接口地址，
     * 我们把它就地拼成一份配置存进 Hawk，API_URL 只留这个标记。
     * 这样不用起本地 HTTP 服务、也不用往 /sdcard 写文件（Android 11+ 拿不到权限）。
     */
    public static final String LOCAL_API_URL = "ptv://local";
    public static final String LOCAL_CONFIG_KEY = "ptv_local_config";

    private static ApiConfig instance;
    private final LinkedHashMap<String, SourceBean> sourceBeanList;
    /**
     * 保护 sourceBeanList / parseBeanList 的读写。
     * <p>
     * parseJson 跑在后台线程（配置回调 / 缓存解析线程），而 UI 线程随时在
     * {@code getSourceBeanList()}、{@code getParseBeanList()} 上遍历。
     * 原来 getParseBeanList 直接把内部 ArrayList 交出去，切源瞬间进播放页就会
     * ConcurrentModificationException。现在：变更加锁 + getter 只返回副本。
     */
    private static final Object CFG_LOCK = new Object();
    private SourceBean mHomeSource;
    private ParseBean mDefaultParse;
    private final List<LiveChannelGroup> liveChannelGroupList;
    private final List<ParseBean> parseBeanList;
    private List<String> vipParseFlags;
    private List<IJKCode> ijkCodes;
    private String spider = null;
    /** 真正生效的配置文件地址：多仓展开后是内层线路，相对路径按它补全 */
    private String configBaseUrl = "";
    /** github 加速前缀：raw.githubusercontent.com 在国内基本直连不通，
     *  配置和组件都要能绕过去，否则用户填了地址只看到空首页。 */
    private static final String[] GH_MIRRORS = {
            "https://gh-proxy.com/",
            "https://ghproxy.net/",
            "https://ghfast.top/",
    };
    /** 正在试第几个镜像，-1 = 直连 */
    private int cfgMirror = -1;
    /** 用户填的配置地址（不带镜像前缀）；镜像重试时用它重新拼 */
    private String cfgBaseUrl = "";
    public String wallpaper = "";
    public JsonArray livePlayHeaders;
    private final SourceBean emptyHome = new SourceBean();
    /** 本次解析跳过（不建）的 JS 爬虫站点数量，供诊断显示 */
    public int jsSiteSkipped = 0;

    private final JarLoader jarLoader = new JarLoader();
    private final JsLoader jsLoader = new JsLoader();
    private final IPyLoader pyLoader =  new pyLoader();
    // 拉配置的 UA 要分两套，因为不同的源按 UA 分流，而且是相反的：
    //   1) 盒子迷.top / 饭太硬 这类站，只给带 okhttp 特征的请求返回配置 JSON，
    //      浏览器 UA 一律 301 到一个 HTML 导航页（7.8KB，<title>TVBOX 影视仓</title>），
    //      于是解析必然失败 —— 手机端用的就是 okhttp/3.15，所以同一个源手机能出片、TV 空白。
    //   2) qist 这类套 Cloudflare 的站反过来，会拦 okhttp 特征，返回 11KB 的 HTML 挑战页。
    // 所以首次用客户端 UA，重试时换浏览器 UA，两种站都能覆盖到。
    private static final String UA_CLIENT = "okhttp/3.15";
    private static final String UA_BROWSER = "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final String requestAccept = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.9";

    private ApiConfig() {
        clearLoader();
        sourceBeanList = new LinkedHashMap<>();
        liveChannelGroupList = new ArrayList<>();
        parseBeanList = new ArrayList<>();
    }

    public static ApiConfig get() {
        if (instance == null) {
            synchronized (ApiConfig.class) {
                if (instance == null) {
                    instance = new ApiConfig();
                }
            }
        }
        return instance;
    }

    public static String FindResult(String json, String configKey) {
        String content = json;
        try {
            if (AES.isJson(content)) return content;
            Pattern pattern = getPattern("[A-Za-z0]{8}\\*\\*");
            Matcher matcher = pattern.matcher(content);
            if (matcher.find()) {
                content = content.substring(content.indexOf(matcher.group()) + 10);
                content = new String(Base64.decode(content, Base64.DEFAULT));
            }
            if (content.startsWith("2423")) {
                String data = content.substring(content.indexOf("2324") + 4, content.length() - 26);
                content = new String(AES.toBytes(content)).toLowerCase();
                String key = AES.rightPadding(content.substring(content.indexOf("$#") + 2, content.indexOf("#$")), "0", 16);
                String iv = AES.rightPadding(content.substring(content.length() - 13), "0", 16);
                json = AES.CBC(data, key, iv);
            } else if (configKey != null && !AES.isJson(content)) {
                json = AES.ECB(content, configKey);
            } else {
                json = content;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return json;
    }

    private static byte[] getImgJar(String body) {
        Pattern pattern = getPattern("[A-Za-z0]{8}\\*\\*");
        Matcher matcher = pattern.matcher(body);
        if (matcher.find()) {
            body = body.substring(body.indexOf(matcher.group()) + 10);
            return Base64.decode(body, Base64.DEFAULT);
        }
        return "".getBytes();
    }

    public void loadConfig(boolean useCache, LoadConfigCallback callback, Activity activity) {
        cfgMirror = -1;
        loadConfig(useCache, callback, activity, 0);
    }

    /**
     * 带重试层数的实现。重试次数必须由调用方传进来：
     * 原来写成「递归调用自己 + 局部 retried[0]++」，每次递归都会把计数重置成 0，
     * 于是「只重试一次」实际变成了死循环（配置不是 JSON 时一直打网络，界面永远转圈）。
     */
    private void loadConfig(boolean useCache, LoadConfigCallback callback, Activity activity, final int attempt) {
        // Embedded Source : Update in Strings.xml if required
        // qist 已下线：老包把它当内置源，用户可能在设置里手填过，Hawk 里就留着一条死链
        migrateLegacyApiUrl();
        String apiUrl = Hawk.get(HawkConfig.API_URL, HomeActivity.getRes().getString(R.string.app_source));
        if (apiUrl.isEmpty()) {
            callback.error("源地址为空");
            return;
        }
        // 本地合成的配置（用户在「添加片源接口」里一次粘了多行接口地址）。
        // 没有远端可拉，正文在 Hawk 里；不走网络也不走磁盘缓存。
        if (LOCAL_API_URL.equals(apiUrl)) {
            String body = Hawk.get(LOCAL_CONFIG_KEY, "");
            if (TextUtils.isEmpty(body)) {
                callback.error("本地接口配置丢了，请重新添加一次");
                return;
            }
            try {
                parseJson(apiUrl, body);
                callback.success();
            } catch (Throwable th) {
                th.printStackTrace();
                callback.error("本地接口配置解析失败");
            }
            return;
        }
        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/" + MD5.encode(apiUrl));
        if (useCache && cache.exists()) {
            // 解析配置可能触发多仓的二次网络请求，必须在后台线程做。
            // OkGo 的回调（NoCachePolicy）是投递到主线程的，主线程里发同步 HTTP
            // 会直接抛 NetworkOnMainThreadException —— 它的 message 是 null，
            // 日志里只看得到一句「拉取失败」，极难定位（模拟器上踩过）。
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        parseJson(apiUrl, cache);
                        postMain(new Runnable() {
                            @Override
                            public void run() {
                                callback.success();
                            }
                        });
                    } catch (Throwable th) {
                        th.printStackTrace();
                        LOG.i("echo---本地缓存解析不了，改走网络");
                        loadConfig(false, callback, activity, attempt);
                    }
                }
            }).start();
            return;
        }
        String TempKey = null, configUrl = "", pk = ";pk;";
        if (apiUrl.contains(pk)) {
            String[] a = apiUrl.split(pk);
            TempKey = a[1];
            if (apiUrl.startsWith("clan")) {
                configUrl = clanToAddress(a[0]);
            } else if (apiUrl.startsWith("http")) {
                configUrl = a[0];
            } else {
                configUrl = "http://" + a[0];
            }
        } else if (apiUrl.startsWith("clan")) {
            configUrl = clanToAddress(apiUrl);
        } else if (!apiUrl.startsWith("http")) {
            // 原代码这里拼的是 configUrl（此时还是空串），会得到 "http://" 而必然失败
            configUrl = "http://" + apiUrl;
        } else {
            configUrl = apiUrl;
        }
        // 中文域名（盒子迷.top 等）必须先转 punycode：直接交给 OkHttp，SNI/TLS 阶段就
        // 握手失败，用户看到的就是「加载失败」。与手机端 ApiConfig 同一步骤。
        configUrl = toAsciiUrl(configUrl);
        cfgBaseUrl = configUrl;
        if (cfgMirror >= 0) configUrl = GH_MIRRORS[cfgMirror] + configUrl;
        System.out.println("API URL :" + configUrl);
        String configKey = TempKey;
        // 运营商 DNS 会间歇性劫持配置域名（返回 200 + HTML 拦截页），重试一次
        // 大概率换到未污染的解析结果。解析失败和拉取失败都走重试，只重试一次。
        OkGo.<String>get(configUrl)
                .headers("User-Agent", attempt == 0 ? UA_CLIENT : UA_BROWSER)
                .headers("Accept", requestAccept)
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(final Response<String> response) {
                        // 只取文本，解析放后台：解析里可能要多打一次网络（多仓展开）
                        final String json = response.body();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    parseJson(apiUrl, json);
                                    writeCache(cache, json);
                                    postMain(new Runnable() {
                                        @Override
                                        public void run() {
                                            callback.success();
                                        }
                                    });
                                } catch (Throwable th) {
                                    th.printStackTrace();
                                    LOG.e("echo---解析配置失败 " + th.getMessage());
                                    if (attempt < 1) {
                                        LOG.i("echo---解析配置失败，自动重试一次");
                                        loadConfig(useCache, callback, activity, attempt + 1);
                                        return;
                                    }
                                    // 网络通了、但拿回来的不是配置（站点把旧路径 301 到网页 /
                                    // 运营商塞了拦截页）。这里补一次缓存兜底：拿不到新配置就用上次成功的。
                                    if (cache.exists()) {
                                        try {
                                            LOG.i("echo---两次都拿不到配置，退回本地缓存");
                                            parseJson(apiUrl, cache);
                                            postMain(new Runnable() {
                                                @Override
                                                public void run() {
                                                    callback.success();
                                                }
                                            });
                                            return;
                                        } catch (Throwable th2) {
                                            th2.printStackTrace();
                                        }
                                    }
                                    if (switchToNextMirror(cfgBaseUrl)) {
                                        loadConfig(useCache, callback, activity, 0);
                                        return;
                                    }
                                    final String detail = th.getMessage() == null ? "" : th.getMessage();
                                    postMain(new Runnable() {
                                        @Override
                                        public void run() {
                                            callback.error("解析配置失败\n" + detail);
                                        }
                                    });
                                }
                            }
                        }).start();
                    }

                    @Override
                    public void onError(final Response<String> response) {
                        super.onError(response);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                if (cache.exists()) {
                                    try {
                                        parseJson(apiUrl, cache);
                                        LOG.i("echo---拉取失败，退回本地缓存");
                                        postMain(new Runnable() {
                                            @Override
                                            public void run() {
                                                callback.success();
                                            }
                                        });
                                        return;
                                    } catch (Throwable th) {
                                        th.printStackTrace();
                                    }
                                }
                                if (attempt < 1) {
                                    LOG.i("echo---拉取配置失败，自动重试一次");
                                    loadConfig(useCache, callback, activity, attempt + 1);
                                    return;
                                }
                                if (switchToNextMirror(cfgBaseUrl)) {
                                    loadConfig(useCache, callback, activity, 0);
                                    return;
                                }
                                final String detail = response.getException() != null
                                        ? response.getException().getMessage() : "";
                                postMain(new Runnable() {
                                    @Override
                                    public void run() {
                                        callback.error("拉取配置失败\n" + detail);
                                    }
                                });
                            }
                        }).start();
                    }

                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        String result = "";
                        if (response.body() == null) {
                            result = "";
                        } else {
                            result = FindResult(response.body().string(), configKey);
                        }
                        if (apiUrl.startsWith("clan")) {
                            result = clanContentFix(clanToAddress(apiUrl), result);
                        }
                        result = fixContentPath(apiUrl, result);
                        return result;
                    }
                });
    }

    /** 最近一次 jar 下载的技术细节（给首页空态展示「为什么没内容」） */
    private volatile String lastJarDiag = "";
    /** 最近一次 jar 失败的一句话原因；成功时清空 */
    private volatile String lastJarError = null;
    /** 同一时刻只允许一轮 jar 下载 */
    private static final Object JAR_DL_LOCK = new Object();
    private static boolean jarDownloading = false;

    public String getJarDiag() {
        return lastJarDiag;
    }

    public String getJarError() {
        return lastJarError;
    }

    /**
     * 随 APK 一起带上的组件包，按「配置里写的 md5」索引。
     * <p>
     * 为什么需要：有些源把 1~2MB 的 jar 放在 Cloudflare（qist → 172.67.202.242）
     * 或自家限流节点（肥猫 → 每次只给几十 KB 就 RST）上，配置 JSON 几十 KB 能秒回，
     * jar 却永远下不完 —— 用户看到的就是「接口连上了、就是没内容」。
     * 这些包内容是固定的，与其让每台电视都去海外节点重下一遍，
     * 不如直接塞进 APK：md5 对得上就免下载。
     * <p>
     * 只按 md5 精确匹配，绝不做「猜」—— 拿错包会让爬虫类找不到而报
     * NoClassDefFoundError，比下载失败更难排查。
     */
    private static final String[][] BUILTIN_JARS = {
            // md5, assets 里的文件名, 来源
            {"ea98a70ee6967e433c24e4941ede7fd8", "spider_qist.jar", "qist"},
            {"b63a0eb8852bb7ab06500c424ccc3dae", "spider_boxmi.jar", "盒子迷"},
    };

    /** 配置里的 md5 命中内置包时返回 assets 文件名，否则返回空串 */
    private static String builtinJarFor(String md5) {
        if (md5 == null || md5.trim().isEmpty()) return "";
        String m = md5.trim();
        for (String[] e : BUILTIN_JARS) {
            if (e[0].equalsIgnoreCase(m)) return e[1];
        }
        return "";
    }

    /** 把 assets 里的组件包复制出来（assets 不能直接给 DexClassLoader 用） */
    private static boolean copyAsset(String name, File dst) {
        InputStream in = null;
        FileOutputStream out = null;
        try {
            in = App.getInstance().getAssets().open(name);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
            return dst.length() > 0;
        } catch (Throwable th) {
            LOG.e("echo---copyAsset fail: " + name + " " + th.getMessage());
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 用户手动放进 Download 根目录的组件包（微信「保存到手机」也落在附近），
     * 文件名固定几个常见写法；64KB 以下肯定是坏包/占位文件，别拿去 load。
     */
    private File findImportedJar() {
        String[] names = {"spider.jar", "tvbox_spider.jar", "tv_spider.jar", "spider(1).jar", "spider_1.jar"};
        try {
            File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (dl != null) {
                for (String n : names) {
                    File f = new File(dl, n);
                    if (f.exists() && f.isFile() && f.length() > 64 * 1024) return f;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            File dir = App.getInstance().getExternalFilesDir(null);
            if (dir != null) {
                File f = new File(dir, "spider.jar");
                if (f.exists() && f.isFile() && f.length() > 64 * 1024) return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 加载 spider 组件。
     *
     * <p>缓存命中就直接用；接口换过包（md5 对不上）时<b>先把旧包降级跑起来</b>，
     * 后台再悄悄换新包 —— 否则接口一升级 jar，所有老用户当场白屏。
     *
     * <p>真正的下载交给 {@link JarFetcher}：那个客户端专门为「1MB 二进制、慢站、
     * 会断线」调过（30 秒读超时 / 强制 HTTP/1.1 / Range 续传 / 拦截页识别），
     * 全局 OkGo 那套 10 秒超时的配置下不完这种文件。
     */
    /**
     * jar 结构完整性：能读到 zip 的中央目录才算下完整。
     *
     * <p>为什么不能只靠 {@code jarLoader.load()}：它只验证 dex 里有没有
     * {@code com.github.catvod.spider.Init}，而 dex 排在 zip 最前面，
     * 下载被截断时 Init 照样能加载、后面的类全丢 —— 表现就是「命中缓存 849KB」
     * 却报 {@code ClassNotFoundException}。
     *
     * <p>也不直接拿 md5 卡：站点写错 md5 的情况很常见，包本身是好的，
     * 因为一个字符串把它丢掉更冤。这里只判「结构是不是完整的」。
     */
    static boolean jarZipOk(File f) {
        if (f == null || !f.exists() || f.length() == 0) return false;
        java.util.zip.ZipFile zf = null;
        try {
            zf = new java.util.zip.ZipFile(f);
            return zf.size() > 0;
        } catch (Throwable th) {
            return false;                              // 中央目录缺失 = 下载被截断
        } finally {
            if (zf != null) {
                try {
                    zf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 本进程只自愈一次：源站配置本身写错时，重下多少次都一样，不能无限删缓存。 */
    private static volatile boolean mainJarHealed = false;

    /** 上一次「组件里找不到这个类」的类名，用来区分「组件过期」和「这个站本来就没有」 */
    private static volatile String lastMissingCls = "";

    /**
     * 记一次「组件里没有这个类」，返回是否该把整个主组件判为过期。
     *
     * <p>不能一遇到 ClassNotFoundException 就删主组件。接口更新比组件快是常态：
     * 新增的站（比如两个用 {@code csp_XPathGuard} 的导航站）在旧组件里根本没有对应类，
     * 但这**不代表组件该换** —— 其它几十个站都靠这一个 jar 活着。
     *
     * <p>真出过事：1.0.9 加了开机预热，预热挨个探站点，探到这两个没有类的站就
     * {@link #invalidateMainJar()}，把全站共用的主组件删了 → 重新下载的十几秒里
     * 首页和影视页全都空着，用户看到的就是「资源都加载出来了却没有视频内容」。
     *
     * <p>现在的判据：**两个不同的类都找不到**才认为是组件版本对不上。
     * 同一个类被多个站引用（常见）只说明那几个站不支持当前组件，不动主组件。
     */
    public boolean noteClassMissing(String clsKey) {
        if (clsKey == null || clsKey.isEmpty()) return false;
        String last = lastMissingCls;
        if (last != null && !last.isEmpty() && !last.equals(clsKey)) {
            return true;
        }
        lastMissingCls = clsKey;
        return false;
    }

    /**
     * 把主组件缓存判为「与当前接口不匹配」：删缓存 + 丢掉已注册的 classLoader。
     * <p>下次 {@link #loadJar} 会重新下载，而不是继续命中旧包。
     */
    public boolean invalidateMainJar() {
        if (mainJarHealed) return false;
        mainJarHealed = true;
        boolean deleted = false;
        try {
            String spider = getSpider();
            if (spider == null || spider.trim().isEmpty()) return false;
            String jarUrl = spider.split(";md5;")[0].trim();
            File cache = new File(App.getInstance().getFilesDir().getAbsolutePath()
                    + "/csp/" + MD5.string2MD5(jarUrl) + ".jar");
            File part = new File(cache.getAbsolutePath() + ".part");
            if (part.exists()) part.delete();          // 残包也一起清，避免拿旧字节续
            deleted = cache.exists() && cache.delete();
            jarLoader.removeLoader("main");
            System.out.println("JarDiag : 组件与接口不匹配，已丢弃缓存(deleted=" + deleted
                    + ")，下次重新下载 " + cache.getName());
        } catch (Throwable th) {
            System.out.println("JarDiag : 清理组件缓存失败 " + th.getMessage());
        }
        return deleted;
    }

    public void loadJar(boolean useCache, String spider, LoadConfigCallback callback) {
        String[] urls = spider.split(";md5;");
        String jarUrl = urls[0].trim();
        final String md5 = urls.length > 1 ? urls[1].trim() : "";
        final File cache = new File(App.getInstance().getFilesDir().getAbsolutePath()
                + "/csp/" + MD5.string2MD5(jarUrl) + ".jar");
        final File part = new File(cache.getAbsolutePath() + ".part");
        final File dir = cache.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();

        // ---------------------------------------------------------------
        // 1. 缓存
        // ---------------------------------------------------------------
        boolean degraded = false;
        if (cache.exists()) {
            // md5 声明了就必须严格匹配：站点换包后类名会对不上，
            // 旧包一直命中的结果就是 ClassNotFoundException、整站不可用
            // （真机踩过：缓存 849KB / 实际 1182KB，配置要 csp_WoGGGuard，
            //  旧包里根本没有这个类）。md5 没声明时才退回「一周内算新」。
            boolean md5Ok = md5.isEmpty() || md5.equalsIgnoreCase(MD5.getFileMd5(cache));
            boolean fresh = md5.isEmpty() ? !FileUtils.isWeekAgo(cache) : md5Ok;
            // jarLoader.load() 只验证 dex 里有 Init 类，而 dex 在 zip 最前面，
            // 下载被截断时 Init 照样能加载、后面的类全丢 —— 还要看 zip 结构。
            boolean loaded = jarLoader.load(cache.getAbsolutePath()) && jarZipOk(cache);
            if (loaded && fresh) {
                lastJarDiag = "命中缓存 " + (cache.length() / 1024) + "KB";
                lastJarError = null;
                callback.success();
                return;
            }
            if (loaded && md5.isEmpty()) {
                degraded = true;                       // 没版本号的老接口，旧包先顶上
                lastJarDiag = "版本已过期，先用旧包（" + (cache.length() / 1024) + "KB）顶上";
                callback.success();
            }
            if (!loaded) {
                cache.delete();                        // 缓存本身坏了，留着只会反复失败
            }
            // 不论是「坏了」还是「md5 对不上」，都已注册的 classLoader 必须丢掉：
            // loadClassLoader 开头会因 containsKey 直接 return true，
            // 不清掉的话后面对的新包也加载不进来。
            jarLoader.removeLoader("main");
        }

        // ---------------------------------------------------------------
        // 1.2 内置组件（随 APK 打的）
        // ---------------------------------------------------------------
        // 源站的 jar 放在 Cloudflare / 限流节点上时，配置几十 KB 能秒回、
        // 1~2MB 的包却永远下不完，表现就是「接口连上了但没内容」。
        // 这里按 md5 精确命中内置包，命中就落成标准缓存，下次启动直接走 1.。
        final String builtinName = builtinJarFor(md5);
        if (!builtinName.isEmpty()) {
            // 放在 cache 同目录、用 cache 路径派生的文件名，避免 dir 为 null
            File bt = new File(cache.getAbsolutePath() + ".builtin");
            boolean ready = bt.exists() && bt.length() > 0;
            if (!ready) ready = copyAsset(builtinName, bt);
            if (ready) {
                String got = MD5.getFileMd5(bt);
                if (md5.equalsIgnoreCase(got) && jarLoader.load(bt.getAbsolutePath())) {
                    copy(bt, cache);
                    lastJarDiag = "使用内置组件（" + (bt.length() / 1024) + "KB，无需下载）";
                    lastJarError = null;
                    post(callback::success);
                    return;
                }
                // 内置包坏了或与配置对不上（理论上不该发生），删掉别再试
                bt.delete();
                LOG.e("echo---builtin jar bad: " + builtinName + " got=" + got + " want=" + md5);
            }
        }

        // ---------------------------------------------------------------
        // 1.5 本地导入的组件
        // ---------------------------------------------------------------
        // 源站一旦对 jar 做「限速 + 短连接」，代码层怎么续传都没用 ——
        // 给用户留一条「自己把 jar 放进 Download 目录」的路，
        // 比让他对着空首页、还以为是 App 坏了要强。
        File imported = findImportedJar();
        if (imported != null) {
            if (jarLoader.load(imported.getAbsolutePath())) {
                if (copy(imported, cache)) {
                    lastJarDiag = "使用本地导入的组件（" + (imported.length() / 1024) + "KB，已写入缓存）";
                } else {
                    lastJarDiag = "使用本地导入的组件（" + (imported.length() / 1024) + "KB，写入缓存失败）";
                }
                lastJarError = null;
                post(callback::success);
                return;
            } else {
                lastJarDiag = "Download 里的 spider.jar 加载不了（很可能没下完整）";
            }
        }

        // ---------------------------------------------------------------
        // 2. 下载（放独立线程，不能占着调用方）
        // ---------------------------------------------------------------
        final boolean useOld = degraded;
        final boolean isImg = jarUrl.startsWith("img+");
        final String realUrl = isImg ? jarUrl.substring(4) : jarUrl;

        // 已经有一轮在下载：等它，绝不并发拉同一个 .part
        synchronized (JAR_DL_LOCK) {
            if (jarDownloading) {
                long deadline = System.currentTimeMillis() + 90_000L;
                while (jarDownloading && System.currentTimeMillis() < deadline) {
                    try {
                        JAR_DL_LOCK.wait(500L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
                final String m = lastJarError;
                if (m == null) post(callback::success);
                else if (!useOld) post(() -> callback.error(m));
                return;
            }
            jarDownloading = true;
        }

        Thread t = new Thread(() -> {
            JarFetcher.Result r;
            if (isImg) {
                r = new JarFetcher.Result();
                try {
                    String txt = JarFetcher.fetchText(realUrl);
                    byte[] data = getImgJar(txt);
                    if (data == null || data.length == 0) {
                        r.err = "组件地址里没有解出有效数据";
                    } else {
                        FileOutputStream fos = new FileOutputStream(part);
                        fos.write(data);
                        fos.flush();
                        fos.close();
                        r.file = part;
                        r.bytes = data.length;
                        r.expected = data.length;
                        r.ok = md5.isEmpty() || md5.equalsIgnoreCase(MD5.getFileMd5(part));
                    }
                } catch (Throwable th) {
                    r.err = "组件数据解包失败：" + th.getMessage();
                }
            } else {
                // 残包跨天就别续了：站点可能已经换了新包，接在旧字节后面拼出来的文件
                // 一定是坏的，还会一直校验不过。
                if (part.exists()
                        && System.currentTimeMillis() - part.lastModified() > 12 * 3600_000L) {
                    part.delete();
                }
                // github 直链在国内容易被墙/限速：直连不行就换镜像（有 md5 才换）
                r = JarFetcher.fetchOrMirror(realUrl, part, md5);
            }

            lastJarDiag = r.diag == null ? "" : r.diag;
            LOG.i("echo---jar fetch: ok=" + r.ok + " bytes=" + r.bytes
                    + " expected=" + r.expected + " " + lastJarDiag);

            // -----------------------------------------------------------
            // 3. 落地：先用 JarLoader 真的 load 一遍，能跑才替换缓存。
            //    不先信 md5：站点把 md5 写错 / 缓存页脏了的情况很常见，
            //    包本身是好的却因为一个字符串被丢掉，用户只能干瞪眼。
            // -----------------------------------------------------------
            boolean installed = false;
            if (r.file != null && r.file.exists() && r.file.length() > 0) {
                String got = MD5.getFileMd5(r.file);
                boolean md5Ok = md5.isEmpty() || md5.equalsIgnoreCase(got);
                try {
                    installed = jarLoader.load(r.file.getAbsolutePath());
                    // 只判「能 load」还不够：残缺包也能加载出 Init 类，
                    // 落进缓存后就成了永久坏包，所以再看一眼 zip 结构。
                    if (installed && !jarZipOk(r.file)) {
                        installed = false;
                        lastJarDiag = (lastJarDiag == null ? "" : lastJarDiag)
                                + " 组件只下到 " + (r.file.length() / 1024) + "KB（结构残缺），已丢弃";
                        LOG.e("echo---jar 下载不完整，丢弃 " + (r.file.length() / 1024) + "KB");
                        jarLoader.removeLoader("main");
                    }
                } catch (Throwable th) {
                    LOG.e("echo---jar Loader threw: " + th.getMessage());
                }
                if (installed) {
                    if (!md5Ok)
                        LOG.i("echo---jar md5 不符但能加载，接受 want=" + md5 + " got=" + got);
                    File old = cache.exists() ? cache : null;
                    if (old != null) old.delete();
                    if (!r.file.renameTo(cache)) {
                        // 极少数机型跨挂载点 rename 会失败，退化成复制
                        if (copy(r.file, cache)) r.file.delete();
                        else {
                            installed = false;
                            LOG.e("echo---jar 写入缓存失败");
                        }
                    }
                    if (installed) {
                        // 上面那次 load() 注册的 DexClassLoader 绑的是 **.part 路径**，
                        // rename 之后这个文件已经不存在了。加固壳里的站点类是懒加载的，
                        // 等 getCSP/categoryContent 真正用到时才炸 —— 现象是「配置和组件
                        // 都显示加载成功，但站点全部没有内容」。丢掉它，按正式缓存路径重注册。
                        jarLoader.removeLoader("main");
                        installed = jarLoader.load(cache.getAbsolutePath());
                        if (!installed) {
                            cache.delete();
                            lastJarDiag = lastJarDiag + " 按缓存路径重新加载失败，已丢弃";
                            LOG.e("echo---jar 缓存路径重新加载失败");
                        } else {
                            lastJarDiag = lastJarDiag + " 已生效";
                        }
                    }
                } else {
                    // 关键：**半截的包要留着**。下一轮 Range 续传就靠它，
                    // 删掉等于每次失败都从 0 开始，慢网永远下不完。
                    boolean complete = r.expected > 0 && r.file.length() >= r.expected;
                    if (complete) {
                        r.file.delete();                   // 长度够了还 load 不起来：确实是坏包
                    } else {
                        lastJarDiag = lastJarDiag + " 残包保留(" + r.file.length() / 1024
                                + "KB)，下次接着下";
                    }
                }
            }

            final boolean ok = installed;
            final String msg = ok ? "" : (r.err == null || r.err.isEmpty() ? "组件下载失败" : r.err);
            lastJarError = ok ? null : msg;
            synchronized (JAR_DL_LOCK) {
                jarDownloading = false;
                JAR_DL_LOCK.notifyAll();
            }
            post(() -> {
                if (ok) {
                    LOG.i("echo---jar 新包已生效");
                    if (!useOld) callback.success();
                } else if (!useOld) {
                    callback.error(msg);
                }
            });
        }, "jar-fetch");
        t.setDaemon(true);
        t.start();
    }

    private static void post(Runnable r) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
        } catch (Throwable th) {
            r.run();
        }
    }

    private static boolean copy(File src, File dst) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
            return true;
        } catch (Throwable th) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 中文域名（http://肥猫.net/tv）必须先转 punycode，否则 OkHttp 抛
     * IllegalArgumentException，用户看到的就是「加载失败」。
     */
    public static String toAsciiUrl(String url) {
        if (url == null || url.length() == 0) return "";
        int i = url.indexOf("://");
        if (i <= 0) return url;
        String head = url.substring(0, i + 3);
        String rest = url.substring(i + 3);
        int slash = rest.indexOf('/');
        String hostPort = slash < 0 ? rest : rest.substring(0, slash);
        String tail = slash < 0 ? "" : rest.substring(slash);
        String host = hostPort;
        String port = "";
        int colon = hostPort.lastIndexOf(':');
        if (colon > 0 && colon > hostPort.lastIndexOf(']')) {
            host = hostPort.substring(0, colon);
            port = hostPort.substring(colon);
        }
        boolean ascii = true;
        for (int k = 0; k < host.length(); k++) {
            if (host.charAt(k) > 127) {
                ascii = false;
                break;
            }
        }
        if (ascii) return url;
        try {
            host = java.net.IDN.toASCII(host);
        } catch (Throwable ignored) {
        }
        return head + host + port + tail;
    }

    private void parseJson(String apiUrl, File f) throws Throwable {
        System.out.println("从本地缓存加载" + f.getAbsolutePath());
        StringBuilder sb = new StringBuilder();
        // try-with-resources：以前手写 close()，readLine 抛异常时流就漏了
        try (BufferedReader bReader = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String s;
            while ((s = bReader.readLine()) != null) {
                sb.append(s).append('\n');
            }
        }
        parseJson(apiUrl, sb.toString());
    }

    private static  String jarCache ="true";

    /**
     * 取配置根对象。除了标准 TVBox 配置，这里还吃两种「用户以为能直接填」的东西：
     *
     * <ul>
     *   <li><b>macCMS 采集接口</b>（{@code api.php/provide/vod}，返回
     *       {@code {"code":1,"class":[…],"list":[…]}}）—— 它本身是有内容的，只是没有顶层
     *       {@code sites}，按标准解析取不到站点，用户看到的报错是「不是接口配置」；</li>
     *   <li><b>XML 采集接口</b>（{@code ac=videolist}，返回 {@code <rss>…}）—— 交给 Gson 直接抛异常。</li>
     * </ul>
     *
     * 两种都按「只含一个站点的配置」处理。key 由接口地址算 md5 得出，同一地址永远是同一个 key，
     * 首页记住的 HOME_API 才不会每次启动都漂走。
     */
    private JsonObject rootConfig(String apiUrl, String jsonStr) {
        return rootConfig(apiUrl, jsonStr, 0);
    }

    private JsonObject rootConfig(String apiUrl, String jsonStr, int depth) {
        String body = stripJsonComments(trimBom(jsonStr == null ? "" : jsonStr));
        if (body.startsWith("<")) {
            if (body.contains("<rss") || body.contains("<list>") || body.contains("<video>")) {
                return singleSiteConfig(apiUrl, 0);
            }
            throw new IllegalStateException("返回的是网页，不是配置也不是采集接口");
        }
        JsonObject cfg;
        try {
            cfg = new Gson().fromJson(body, JsonObject.class);
        } catch (Throwable th) {
            throw new IllegalStateException("返回的既不是配置也不是采集接口");
        }
        if (cfg == null) throw new IllegalStateException("返回的既不是配置也不是采集接口");
        if (cfg.has("video") || cfg.has("sites")) return cfg;
        // 多仓（影视仓/猫影视的「一个壳里套 N 条线路」）：
        //   {"urls":[{"url":"…tv.php","name":"❤VIP❤"}]}
        // 它本身没有 sites，以前直接当「不是配置」弹解析失败。
        if (cfg.has("urls") && depth < 3) return expandRepo(apiUrl, cfg, depth);
        // macCMS 的标志是 class（分类表）：list 可能是空数组，但 class 一定在
        if (cfg.has("class")) return singleSiteConfig(apiUrl, 1);
        // 剩下的原样返回，让下面的标准解析去暴露问题
        return cfg;
    }

    /** Windows 记事本存出来的配置带 UTF-8 BOM，直接 trim() 去不掉，
     *  Gson 会在第一个字符上就抛异常 —— 表现和「配置坏了」一模一样。 */
    private static String trimBom(String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length() && (s.charAt(i) == '\uFEFF' || s.charAt(i) <= ' ')) i++;
        return i == 0 ? s.trim() : s.substring(i).trim();
    }

    /**
     * 不少配置在 JSON 前面写几行 {@code //} 说明（老刘备、小盒子都是这样）。
     * Gson 严格模式碰到行首 {@code //} 直接抛异常，用户只看到「解析配置失败」。
     * 只处理行首，避免把 {@code http://} 里的斜杠当注释切掉。
     */
    private static String stripJsonComments(String s) {
        if (s == null) return "";
        if (s.indexOf("//") < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (String line : s.split("\n", -1)) {
            if (line.trim().startsWith("//")) continue;
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static boolean isGithubUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase();
        return u.contains("//raw.githubusercontent.com/")
                || u.contains("//github.com/")
                || u.contains("//objects.githubusercontent.com/");
    }

    /** 还有下一个镜像就换过去并返回 true；不是 github 地址或镜像用完了返回 false */
    private boolean switchToNextMirror(String origin) {
        if (!isGithubUrl(origin)) return false;
        if (cfgMirror + 1 >= GH_MIRRORS.length) return false;
        cfgMirror++;
        LOG.i("echo---配置直连失败，改用镜像 " + GH_MIRRORS[cfgMirror]);
        return true;
    }

    /**
     * 配置里的相对地址（{@code ./fty.jar}、{@code ../lib/x.js}）按配置文件所在目录补全，
     * 这是 TVBox 的通用约定。以前原样丢给 OkGo，只会得到
     * {@code Expected URL scheme 'http' or 'https'}：站点列表全在，点开全空。
     * {@code ;md5;xxx} 尾巴单独保留。
     */
    private static String resolveFromConfig(String base, String value) {
        if (value == null) return "";
        String v = value.trim();
        if (v.isEmpty()) return v;
        int md5Idx = v.indexOf(";md5;");
        String url = md5Idx >= 0 ? v.substring(0, md5Idx).trim() : v;
        String tail = md5Idx >= 0 ? v.substring(md5Idx) : "";
        if (url.startsWith("http://") || url.startsWith("https://")) return toAsciiUrl(url) + tail;
        if (!(url.startsWith("./") || url.startsWith("../") || url.startsWith("/"))) return v;
        String b = base == null ? "" : base.trim();
        int pk = b.indexOf(";pk;");
        if (pk >= 0) b = b.substring(0, pk);
        if (!b.startsWith("http")) return v;
        try {
            java.net.URI uri = java.net.URI.create(toAsciiUrl(b));
            // 配置地址常常写成 http://site/xhz（目录，但没结尾斜杠）：
            // 末尾那段不含点就当目录，避免把默认文件当成文件解析成上层路径
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (!path.endsWith("/")) {
                String last = path.substring(path.lastIndexOf('/') + 1);
                if (last.indexOf('.') < 0) uri = java.net.URI.create(toAsciiUrl(b) + "/");
            }
            java.net.URI r = uri.resolve(url);
            if (r != null) return r.toString() + tail;
        } catch (Throwable th) {
            LOG.i("echo---相对地址补全失败 " + url);
        }
        return v;
    }

    /**
     * 多仓单条线路专用的 OkHttp 客户端：10 秒硬超时。
     *
     * <p>原来直接走 OkGo 全局配置（没有显式超时，实际是 10s 连接 / 60s 读），
     * 而 {@code expandRepo} 是**串行**试线路的：34 条线路全挂时，配置页会转圈
     * 十几分钟，用户以为死机。这里给每条线路一个硬上限，配合 expandRepo 的总预算，
     * 最坏情况也被压到一分钟出头。
     */
    private static volatile okhttp3.OkHttpClient repoClient;

    private static okhttp3.OkHttpClient repoClient() {
        if (repoClient == null) {
            synchronized (ApiConfig.class) {
                if (repoClient == null) {
                    repoClient = OkGo.getInstance().getOkHttpClient().newBuilder()
                            .connectTimeout(6, TimeUnit.SECONDS)
                            .readTimeout(8, TimeUnit.SECONDS)
                            .callTimeout(10, TimeUnit.SECONDS)
                            .build();
                }
            }
        }
        return repoClient;
    }

    /** 多仓展开的总时间预算：超了就不再往下试，直接报「线路都拉不到」 */
    private static final long REPO_TOTAL_BUDGET_MS = 75_000L;

    /**
     * 展开多仓壳。依次试每条线路，第一条能解析出 sites 的就用；
     * 上次跑通的线路记在 Hawk 里，下次先试它，避免每次都先撞一遍坏线路。
     */
    private JsonObject expandRepo(String apiUrl, JsonObject shell, int depth) {
        List<String> lines = new ArrayList<>();
        try {
            JsonArray arr = shell.getAsJsonArray("urls");
            for (JsonElement el : arr) {
                if (el == null || el.isJsonNull()) continue;
                String u = "";
                if (el.isJsonPrimitive()) {
                    u = el.getAsString();
                } else if (el.isJsonObject()) {
                    JsonObject o = el.getAsJsonObject();
                    u = DefaultConfig.safeJsonString(o, "url", "");
                }
                u = u == null ? "" : u.trim();
                // 只认网络线路；assets:// 这类本地壳没有对应文件，试了也是白试
                if (u.length() > 8 && (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("clan")))
                    lines.add(u);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        if (lines.isEmpty()) throw new IllegalStateException("这是多仓入口，但里面没有可用的线路地址");

        // 上次成功的线路优先
        String memo = "";
        try {
            memo = Hawk.get("repo_line_" + MD5.encode(apiUrl == null ? "" : apiUrl), "");
        } catch (Throwable ignored) {
        }
        if (!TextUtils.isEmpty(memo) && lines.contains(memo)) {
            lines.remove(memo);
            lines.add(0, memo);
        }

        String firstError = "";
        long deadline = System.currentTimeMillis() + REPO_TOTAL_BUDGET_MS;
        int tried = 0;
        for (String line : lines) {
            if (System.currentTimeMillis() > deadline) {
                LOG.i("echo---多仓展开超预算，已试 " + tried + "/" + lines.size() + " 条");
                if (firstError.isEmpty()) firstError = "线路太多，试了 " + tried + " 条都没通";
                break;
            }
            tried++;
            try {
                JsonObject sub = loadRepoLine(line, depth + 1);
                if (sub != null && (sub.has("sites") || sub.has("video"))) {
                    try {
                        Hawk.put("repo_line_" + MD5.encode(apiUrl == null ? "" : apiUrl), line);
                    } catch (Throwable ignored) {
                    }
                    LOG.i("echo---多仓展开成功：" + line);
                    configBaseUrl = line;
                    return sub;
                }
                if (firstError.isEmpty()) firstError = hostOf(line) + "：返回的不是配置";
            } catch (Throwable th) {
                if (firstError.isEmpty())
                    firstError = hostOf(line) + "：" + (th.getMessage() == null ? "拉取失败" : th.getMessage());
                LOG.e("echo---多仓线路失败 " + line + " " + th.getMessage());
            }
        }
        throw new IllegalStateException("这是多仓入口，里面的线路都拉不到（" + firstError + "）");
    }

    /** 拉多仓里的一条线路，并解析成真正的配置；成功的结果落盘，下次断网也能起来 */
    private JsonObject loadRepoLine(String rawLine, int depth) throws Throwable {
        String line = rawLine == null ? "" : rawLine.trim();
        String configKey = null;
        if (line.contains(";pk;")) {
            String[] a = line.split(";pk;");
            line = a[0];
            configKey = a.length > 1 ? a[1] : null;
        }
        if (line.startsWith("clan")) line = clanToAddress(line);
        else if (!line.startsWith("http")) line = "http://" + line;
        line = toAsciiUrl(line);

        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/repo_" + MD5.encode(line));
        // 12 小时内直接用缓存：多仓壳本身很小，但每次启动都多打一次二级请求，
        // 冷启动会明显变慢。超过就重拉 —— 否则线路里增删了站点，用户永远看不到。
        boolean fresh = cache.exists()
                && System.currentTimeMillis() - cache.lastModified() < 12L * 3600L * 1000L;
        if (fresh) {
            try {
                return rootConfig(line, readText(cache), depth);
            } catch (Throwable th) {
                LOG.i("echo---多仓线路缓存不可用，改走网络 " + th.getMessage());
            }
        }
        // 同步拉取：调用方（配置回调 / 解析线程）本来就不在主线程。
        // OkGo 的同步 execute() 返回的是 okhttp3.Response（不是带回调的那个包装），
        // 直接取 body 文本，别再走一次 Gson。
        String rawBody;
        try {
            okhttp3.Response raw = OkGo.<String>get(line)
                    .client(repoClient())
                    .headers("User-Agent", UA_CLIENT)
                    .headers("Accept", requestAccept)
                    .execute();
            try {
                if (raw == null || raw.body() == null)
                    throw new IllegalStateException("HTTP 无响应");
                if (!raw.isSuccessful())
                    throw new IllegalStateException("HTTP " + raw.code());
                rawBody = raw.body().string();
            } finally {
                if (raw != null) raw.close();
            }
        } catch (Throwable th) {
            // 网络不行就退回旧缓存（过期也先用着，总比整屏空白强）
            if (cache.exists()) {
                LOG.i("echo---多仓线路拉取失败，退回缓存 " + th.getMessage());
                return rootConfig(line, readText(cache), depth);
            }
            throw th;
        }
        String body = FindResult(rawBody, configKey);
        body = fixContentPath(line, body);
        if (TextUtils.isEmpty(body) || !body.trim().startsWith("{"))
            throw new IllegalStateException("返回的不是 JSON");
        JsonObject sub = rootConfig(line, body, depth);
        // 只有真配置才值得存：被劫持的拦截页 JSON 不该顶掉好缓存
        if (sub != null && (sub.has("sites") || sub.has("video"))) {
            try {
                writeText(cache, body);
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
        return sub;
    }

    /** 回主线程：OkGo 的回调本来在主线程，多仓展开后要从后台线程回来 */
    private static void postMain(Runnable r) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            r.run();
            return;
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    /**
     * 写配置缓存：先写 .tmp 再 rename。
     * <p>
     * 原来是「先 delete 再写」——写一半失败（磁盘满、进程被杀）就既没有新缓存
     * 也没有旧缓存，下次冷启动只能干等网络。rename 在同一个分区内是原子的。
     */
    private void writeCache(File cache, String json) {
        if (json == null || json.isEmpty()) return;
        File tmp = null;
        try {
            File dir = cache.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            tmp = new File(cache.getAbsolutePath() + ".tmp");
            writeText(tmp, json);
            if (cache.exists() && !cache.delete()) {
                // 删不掉就退化成直接覆盖写，至少别丢内容
                writeText(cache, json);
                return;
            }
            if (!tmp.renameTo(cache)) {
                writeText(cache, json);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            if (tmp != null && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    private static String readText(File f) throws Throwable {
        StringBuilder sb = new StringBuilder();
        // try-with-resources：异常路径也要关流
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String s;
            while ((s = br.readLine()) != null) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    private static void writeText(File f, String body) throws Throwable {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(body.getBytes("UTF-8"));
            fos.flush();
        }
    }

    /** 把单个采集接口包成「一站配置」。type 0 = XML(videolist)，1 = JSON(detail) */
    private JsonObject singleSiteConfig(String apiUrl, int type) {
        String api = apiUrl == null ? "" : apiUrl.trim();
        int pk = api.indexOf(";pk;");
        if (pk > 0) api = api.substring(0, pk).trim();   // ;pk; 是配置级密钥，不属于站点地址
        String md5 = MD5.encode(api);
        String key = "cms_" + md5.substring(0, 8);
        String name = Hawk.get(siteNameKey(md5), "");
        if (TextUtils.isEmpty(name)) name = hostOf(api);
        JsonObject site = new JsonObject();
        site.addProperty("key", key);
        site.addProperty("name", name);
        site.addProperty("type", type);
        site.addProperty("api", api);
        site.addProperty("searchable", 1);
        site.addProperty("quickSearch", 1);
        site.addProperty("filterable", type == 1 ? 1 : 0);
        JsonArray arr = new JsonArray();
        arr.add(site);
        JsonObject cfg = new JsonObject();
        cfg.add("sites", arr);
        System.out.println("单接口模式：" + name + " type=" + type + " " + api);
        return cfg;
    }

    private static String siteNameKey(String md5) {
        return "cms_site_name_" + md5;
    }

    /**
     * 记下用户给某个接口地址起的名字。单接口被包成配置后，站名就用它 ——
     * 不然站点列表里显示的是一串域名，用户认不出自己刚加的是哪个。
     */
    public static void rememberSiteName(String apiUrl, String name) {
        if (TextUtils.isEmpty(apiUrl) || TextUtils.isEmpty(name)) return;
        try {
            String api = apiUrl.trim();
            int pk = api.indexOf(";pk;");
            if (pk > 0) api = api.substring(0, pk).trim();
            Hawk.put(siteNameKey(MD5.encode(api)), name.trim());
        } catch (Throwable ignored) {
        }
    }

    private static String hostOf(String api) {
        try {
            String h = Uri.parse(api).getHost();
            if (!TextUtils.isEmpty(h)) return h;
        } catch (Throwable ignored) {
        }
        return "采集接口";
    }

    /**
     * 多行粘贴支持：每行一条「名称 地址」或纯地址，拼成一份多站配置。
     * 少于两条有效地址返回 null（交给原来的单地址流程，避免把一行错字当配置）。
     */
    public static String buildLocalConfig(String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        String[] lines = raw.split("\\r?\\n");
        JsonArray sites = new JsonArray();
        for (String line : lines) {
            String s = line == null ? "" : line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            String name = "";
            String url;
            int at = indexOfUrl(s);
            if (at < 0) continue;
            if (at > 0) name = s.substring(0, at).trim();
            url = s.substring(at).trim();
            // 名称和地址之间常用若干空格做对齐；名字内部也可能有单空格（「[18+] 番号」），
            // 所以只在「连续两个及以上空格」处切，单空格留在名字里。
            int cut = name.lastIndexOf("  ");
            if (cut > 0) name = name.substring(0, cut).trim();
            if (name.endsWith(",") || name.endsWith("，")) name = name.substring(0, name.length() - 1).trim();
            if (url.length() < 12) continue;
            String md5 = MD5.encode(url);
            JsonObject site = new JsonObject();
            site.addProperty("key", "cms_" + md5.substring(0, 8));
            site.addProperty("name", TextUtils.isEmpty(name) ? hostOf(url) : name);
            site.addProperty("type", 1);
            site.addProperty("api", url);
            site.addProperty("searchable", 1);
            site.addProperty("quickSearch", 1);
            site.addProperty("filterable", 1);
            sites.add(site);
        }
        if (sites.size() < 2) return null;
        JsonObject cfg = new JsonObject();
        cfg.add("sites", sites);
        System.out.println("本地多站配置：共 " + sites.size() + " 个站");
        return cfg.toString();
    }

    private static int indexOfUrl(String s) {
        int a = s.indexOf("http://");
        int b = s.indexOf("https://");
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    private void parseJson(String apiUrl, String jsonStr) {
//        pyLoader.setConfig(jsonStr);
        configBaseUrl = apiUrl == null ? "" : apiUrl;
        // 定位「解析配置失败」：把实际收到的响应开头打出来（间歇性拿到非 JSON 时一眼可见）
        LOG.i("echo---config resp len=" + (jsonStr == null ? -1 : jsonStr.length())
                + " head=[" + (jsonStr == null ? "null" : jsonStr.substring(0, Math.min(120, jsonStr.length()))) + "]");
        // 非 JSON 响应整包落盘，pull 出来看到底是什么页
        String probe = stripJsonComments(trimBom(jsonStr == null ? "" : jsonStr));
        if (!probe.startsWith("{") && !probe.startsWith("[")) {
            try {
                java.io.File dbg = new java.io.File(App.getInstance().getFilesDir(), "debug_resp.html");
                java.io.FileOutputStream fos = new java.io.FileOutputStream(dbg);
                fos.write(jsonStr.getBytes("UTF-8"));
                fos.close();
                LOG.i("echo---non-json resp dumped to " + dbg.getAbsolutePath());
            } catch (Throwable th) {
                LOG.e("echo---dump fail " + th.getMessage());
            }
        }
        JsonObject infoJson = rootConfig(apiUrl, jsonStr);
        jarCache = DefaultConfig.safeJsonString(infoJson, "jarCache", "true");
        // spider（相对路径按配置目录补全，见 resolveFromConfig）
        spider = resolveFromConfig(configBaseUrl, DefaultConfig.safeJsonString(infoJson, "spider", ""));
        // wallpaper 同理：有的配置写 ./img/bg.png
        wallpaper = resolveFromConfig(configBaseUrl, DefaultConfig.safeJsonString(infoJson, "wallpaper", ""));
        // 直播播放请求头
        livePlayHeaders = infoJson.getAsJsonArray("livePlayHeaders");
        // 单接口包出来的配置没有这个键；LivePlayActivity 会直接 toString()，null 会 NPE
        if (livePlayHeaders == null) livePlayHeaders = new JsonArray();
        // 远端站点源
        // 换接口（设置→接口设置里扫码/推送新地址）时必须先清空，否则旧接口的站点
        // 会留在 sourceBeanList 里：Hawk 的 HOME_API 还是旧 key 时 getSource(home)
        // 仍能命中旧站点，首页就继续走旧接口，而 jar 已经换成新的 → 全空。
        // 清空动作放到下面的 CFG_LOCK 里，和 getSourceBeanList() 的拷贝互斥。
        mHomeSource = null;
        SourceBean firstSite = null;
        jsSiteSkipped = 0;
        // 站点表：标准配置在顶层 sites，老版（猫影视）包一层 video.sites。
        // 两种都缺就不是能用的配置——以前这里直接 getAsJsonArray() 抛 NPE，
        // 用户看到的是笼统的「解析配置失败」，看不出是「这地址里根本没有站点」。
        JsonArray sites = null;
        if (infoJson.has("video") && infoJson.get("video").isJsonObject()) {
            JsonObject v = infoJson.getAsJsonObject("video");
            if (v.has("sites") && v.get("sites").isJsonArray()) sites = v.getAsJsonArray("sites");
        }
        if (sites == null && infoJson.has("sites") && infoJson.get("sites").isJsonArray())
            sites = infoJson.getAsJsonArray("sites");
        if (sites == null)
            throw new IllegalStateException("配置里没有站点列表");
        // 逐站容错：第三方配置里「某个站点少 key / type 写成字符串 / api 是 null」
        // 非常常见。以前这里直接 get("key").getAsString()，一条脏数据就把整份配置
        // 判成失败（179 个站全丢），用户只看到「解析配置失败」。
        // 现在单站异常只跳过它自己，其余照常建站。
        int badSite = 0;
        synchronized (CFG_LOCK) {
            sourceBeanList.clear();
            for (JsonElement opt : sites) {
                if (opt == null || !opt.isJsonObject()) {
                    badSite++;
                    continue;
                }
                JsonObject obj = opt.getAsJsonObject();
                // 本机这版 quickjs 求值 ES module 时会在 native 层 SIGSEGV
                // （evaluateModule → JS_GetModuleExport），进程直接死，Java 层 catch 拦不住。
                // JS 爬虫站点一律不建，宁可少几个站，也不能让用户点一下就闪退。
                if (isJsSite(obj)) {
                    jsSiteSkipped++;
                    continue;
                }
                try {
                    String siteKey = DefaultConfig.safeJsonString(obj, "key", "").trim();
                    if (siteKey.isEmpty()) {
                        badSite++;
                        LOG.i("echo---跳过没有 key 的站点");
                        continue;
                    }
                    SourceBean sb = new SourceBean();
                    sb.setKey(siteKey);
                    sb.setName(DefaultConfig.safeJsonString(obj, "name", siteKey).trim());
                    sb.setType(DefaultConfig.safeJsonInt(obj, "type", 0));
                    sb.setApi(DefaultConfig.safeJsonString(obj, "api", "").trim());
                    sb.setSearchable(DefaultConfig.safeJsonInt(obj, "searchable", 1));
                    sb.setQuickSearch(DefaultConfig.safeJsonInt(obj, "quickSearch", 1));
                    if (siteKey.startsWith("py_")) {
                        sb.setFilterable(1);
                    } else {
                        sb.setFilterable(DefaultConfig.safeJsonInt(obj, "filterable", 1));
                    }
                    sb.setHide(DefaultConfig.safeJsonInt(obj, "hide", 0));
                    sb.setPlayerUrl(DefaultConfig.safeJsonString(obj, "playUrl", ""));
                    sb.setExt(DefaultConfig.safeJsonString(obj, "ext", ""));
                    sb.setJar(DefaultConfig.safeJsonString(obj, "jar", ""));
                    sb.setPlayerType(DefaultConfig.safeJsonInt(obj, "playerType", -1));
                    sb.setCategories(DefaultConfig.safeJsonStringList(obj, "categories"));
                    sb.setClickSelector(DefaultConfig.safeJsonString(obj, "click", ""));
                    sb.setStyle(DefaultConfig.safeJsonString(obj, "style", ""));
                    if (firstSite == null && sb.getHide() == 0)
                        firstSite = sb;
                    sourceBeanList.put(siteKey, sb);
                } catch (Throwable th) {
                    badSite++;
                    LOG.e("echo---跳过异常站点 " + th.getMessage());
                }
            }
        }
        if (badSite > 0) {
            LOG.i("echo---跳过 " + badSite + " 个字段不全的站点，保留 " + sourceBeanList.size() + " 个");
        }
        if (jsSiteSkipped > 0) {
            System.out.println("Sites : 跳过 " + jsSiteSkipped + " 个 JS 站点（本机 JS 引擎会崩），保留 "
                    + sourceBeanList.size() + " 个");
        }
        if (sourceBeanList != null && sourceBeanList.size() > 0) {
            String home = Hawk.get(HawkConfig.HOME_API, "");
            SourceBean sh = getSource(home);
            if (sh == null || sh.getHide() == 1)
                setSourceBean(firstSite);
            else
                setSourceBean(sh);
        }
        // 需要使用vip解析的flag
        vipParseFlags = DefaultConfig.safeJsonStringList(infoJson, "flags");
        // 解析地址：同样逐条容错 —— 少 name/url 的解析项不该让整份配置作废
        int badParse = 0;
        synchronized (CFG_LOCK) {
            parseBeanList.clear();
            if (infoJson.has("parses") && infoJson.get("parses").isJsonArray()) {
                JsonArray parses = infoJson.getAsJsonArray("parses");
                for (JsonElement opt : parses) {
                    if (opt == null || !opt.isJsonObject()) {
                        badParse++;
                        continue;
                    }
                    try {
                        JsonObject obj = opt.getAsJsonObject();
                        String pname = DefaultConfig.safeJsonString(obj, "name", "").trim();
                        String purl = DefaultConfig.safeJsonString(obj, "url", "").trim();
                        if (pname.isEmpty() || purl.isEmpty()) {
                            badParse++;
                            continue;
                        }
                        ParseBean pb = new ParseBean();
                        pb.setName(pname);
                        pb.setUrl(purl);
                        String ext = "";
                        if (obj.has("ext") && obj.get("ext").isJsonObject())
                            ext = obj.get("ext").getAsJsonObject().toString();
                        pb.setExt(ext);
                        pb.setType(DefaultConfig.safeJsonInt(obj, "type", 0));
                        parseBeanList.add(pb);
                    } catch (Throwable th) {
                        badParse++;
                        LOG.e("echo---跳过异常解析项 " + th.getMessage());
                    }
                }
                if (!parseBeanList.isEmpty()) {
                    addSuperParse();
                }
            }
        }
        if (badParse > 0) LOG.i("echo---跳过 " + badParse + " 个字段不全的解析项");
        // 获取默认解析
        if (parseBeanList != null && parseBeanList.size() > 0) {
            String defaultParse = Hawk.get(HawkConfig.DEFAULT_PARSE, "");
            if (!TextUtils.isEmpty(defaultParse))
                for (ParseBean pb : parseBeanList) {
                    if (pb.getName().equals(defaultParse))
                        setDefaultParse(pb);
                }
            if (mDefaultParse == null)
                setDefaultParse(parseBeanList.get(0));
        }

        // takagen99: Check if Live URL is setup in Settings, if no, get from File Config
        liveChannelGroupList.clear();           //修复从后台切换重复加载频道列表
        // 老包会把接口自带的直播地址写进 Hawk，先把那几个已经失效的历史默认值清掉，
        // 否则下面那句读到的就是「假用户选择」，内置源永远进不来。
        migrateLegacyLiveUrl();
        String liveURL = Hawk.get(HawkConfig.LIVE_URL, "");
        String epgURL  = Hawk.get(HawkConfig.EPG_URL, "");

        String liveURL_final = null;
        try {
            if (infoJson.has("lives") && infoJson.get("lives").getAsJsonArray() != null) {
                JsonObject livesOBJ = infoJson.get("lives").getAsJsonArray().get(0).getAsJsonObject();
                String lives = livesOBJ.toString();
                int index = lives.indexOf("proxy://");
                if (index != -1) {
                    int endIndex = lives.lastIndexOf("\"");
                    String url = lives.substring(index, endIndex);
                    url = DefaultConfig.checkReplaceProxy(url);

                    //clan
                    String extUrl = Uri.parse(url).getQueryParameter("ext");
                    if (extUrl != null && !extUrl.isEmpty()) {
                        String extUrlFix;
                        if (extUrl.startsWith("http") || extUrl.startsWith("clan://")) {
                            extUrlFix = extUrl;
                        } else {
                            extUrlFix = new String(Base64.decode(extUrl, Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                        }
                        if (extUrlFix.startsWith("clan://")) {
                            extUrlFix = clanContentFix(clanToAddress(apiUrl), extUrlFix);
                        }

                        // takagen99: Capture Live URL into Config
                        System.out.println("Live URL :" + extUrlFix);
                        putLiveHistory(extUrlFix);
                        // 只记录历史，**不写 Hawk**：Hawk 里的 LIVE_URL 是「用户自己选的」，
                        // 一旦把配置自带的地址写进去，就再也分不清是用户选的还是接口给的，
                        // 换接口不会跟着变，还会挡住打包在 assets 里的内置直播源。
                        // 用户手填过才用 Hawk 的值。
                        if (StringUtils.isNotBlank(liveURL)) {
                            extUrlFix = liveURL;
                        }

                        // Final Live URL
                        liveURL_final = extUrlFix;

//                    // Encoding the Live URL
//                    extUrlFix = Base64.encodeToString(extUrlFix.getBytes("UTF-8"), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP);
//                    url = url.replace(extUrl, extUrlFix);
                    }

                    // takagen99 : Getting EPG URL from File Config & put into Settings
                    if (livesOBJ.has("epg")) {
                        String epg = livesOBJ.get("epg").getAsString();
                        System.out.println("EPG URL :" + epg);
                        putEPGHistory(epg);
                        // Overwrite with EPG URL from Settings
                        if (StringUtils.isBlank(epgURL)) {
                            Hawk.put(HawkConfig.EPG_URL, epg);
                        } else {
                            Hawk.put(HawkConfig.EPG_URL, epgURL);
                        }
                    }

//                // Populate Live Channel Listing
//                LiveChannelGroup liveChannelGroup = new LiveChannelGroup();
//                liveChannelGroup.setGroupName(url);
//                liveChannelGroupList.add(liveChannelGroup);

                } else {

                    // if FongMi Live URL Formatting exists
                    if (!lives.contains("type")) {
                        loadLives(infoJson.get("lives").getAsJsonArray());
                    } else {
                        JsonObject fengMiLives = infoJson.get("lives").getAsJsonArray().get(0).getAsJsonObject();
                        Hawk.put(HawkConfig.LIVE_PLAYER_TYPE, DefaultConfig.safeJsonInt(fengMiLives, "playerType", -1));
                        String type = fengMiLives.get("type").getAsString();
                        if (type.equals("0")) {
                            String url = fengMiLives.get("url").getAsString();

                            // takagen99 : Getting EPG URL from File Config & put into Settings
                            if (fengMiLives.has("epg")) {
                                String epg = fengMiLives.get("epg").getAsString();
                                System.out.println("EPG URL :" + epg);
                                putEPGHistory(epg);
                                // Overwrite with EPG URL from Settings
                                if (StringUtils.isBlank(epgURL)) {
                                    Hawk.put(HawkConfig.EPG_URL, epg);
                                } else {
                                    Hawk.put(HawkConfig.EPG_URL, epgURL);
                                }
                            }

                            if (url.startsWith("http")) {
                                // takagen99: Capture Live URL into Settings
                                System.out.println("Live URL :" + url);
                                putLiveHistory(url);
                                // 同上面 proxy:// 分支：只记历史，不写 Hawk。
                                // Hawk 只保存用户手填的地址，否则会挡住内置直播源。
                                if (StringUtils.isNotBlank(liveURL)) {
                                    url = liveURL;
                                }

                                // Final Live URL
                                liveURL_final = url;

//                            url = Base64.encodeToString(url.getBytes("UTF-8"), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP);
                            }
                        }
                    }
                }

                // takagen99: Load Live Channel from settings URL (WIP)
                if (StringUtils.isBlank(liveURL_final)) {
                    liveURL_final = liveURL;
                }
                liveURL_final = Base64.encodeToString(liveURL_final.getBytes("UTF-8"), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP);
                liveURL_final = "http://127.0.0.1:9978/proxy?do=live&type=txt&ext=" + liveURL_final;
                LiveChannelGroup liveChannelGroup = new LiveChannelGroup();
                liveChannelGroup.setGroupName(liveURL_final);
                liveChannelGroupList.add(liveChannelGroup);
            }


        } catch (Throwable th) {
            th.printStackTrace();
        }

        // ===== 内置直播源 =====
        // 上面那段只在配置接口写了 lives 时才会往列表里塞东西，而且塞的是一条
        // 「http://127.0.0.1:9978/proxy?do=live&ext=<base64>」占位地址，真频道要播放器
        // 去拉才知道。接口那条 lives 一旦失效（源站给个空 M3U 头也算 200），直播页就是
        // 空白。assets/live_builtin.txt 里是逐条探测过、确认能播的频道表，
        // 用户没有自己指定直播源时改用它，保证「点直播一定有台」。
        // 用户手填过 LIVE_URL 就不介入，尊重用户自己的选择。（与手机版同一份实现）
        if (TextUtils.isEmpty(Hawk.get(HawkConfig.LIVE_URL, ""))) {
            List<LiveChannelGroup> fallback = new ArrayList<>(liveChannelGroupList);
            liveChannelGroupList.clear();
            if (!loadBuiltinLives()) {
                // 内置表读不出来（升级包异常之类）就退回原来的，不把功能搞没
                liveChannelGroupList.addAll(fallback);
            }
        }

        // Video parse rule for host
        if (infoJson.has("rules")) {
            VideoParseRuler.clearRule();
            for(JsonElement oneHostRule : infoJson.getAsJsonArray("rules")) {
                JsonObject obj = (JsonObject) oneHostRule;
                //嗅探过滤规则
                if (obj.has("host")) {
                    String host = obj.get("host").getAsString();
                    if (obj.has("rule")) {
                        JsonArray ruleJsonArr = obj.getAsJsonArray("rule");
                        ArrayList<String> rule = new ArrayList<>();
                        for (JsonElement one : ruleJsonArr) {
                            String oneRule = one.getAsString();
                            rule.add(oneRule);
                        }
                        if (rule.size() > 0) {
                            VideoParseRuler.addHostRule(host, rule);
                        }
                    }
                    if (obj.has("filter")) {
                        JsonArray filterJsonArr = obj.getAsJsonArray("filter");
                        ArrayList<String> filter = new ArrayList<>();
                        for (JsonElement one : filterJsonArr) {
                            String oneFilter = one.getAsString();
                            filter.add(oneFilter);
                        }
                        if (filter.size() > 0) {
                            VideoParseRuler.addHostFilter(host, filter);
                        }
                    }
                }
                //广告过滤规则
                if (obj.has("hosts") && obj.has("regex")) {
                    ArrayList<String> rule = new ArrayList<>();
                    ArrayList<String> ads = new ArrayList<>();
                    JsonArray regexArray = obj.getAsJsonArray("regex");
                    for (JsonElement one : regexArray) {
                        String regex = one.getAsString();
                        if (M3U8.isAd(regex)) ads.add(regex);
                        else rule.add(regex);
                    }
                    JsonArray array = obj.getAsJsonArray("hosts");
                    for (JsonElement one : array) {
                        String host = one.getAsString();
                        VideoParseRuler.addHostRule(host, rule);
                        VideoParseRuler.addHostRegex(host, ads);
                    }
                }
                //嗅探脚本规则 如 click
                if (obj.has("hosts") && obj.has("script")) {
                    ArrayList<String> scripts = new ArrayList<>();
                    JsonArray scriptArray = obj.getAsJsonArray("script");
                    for (JsonElement one : scriptArray) {
                        String script = one.getAsString();
                        scripts.add(script);
                    }
                    JsonArray array = obj.getAsJsonArray("hosts");
                    for (JsonElement one : array) {
                        String host = one.getAsString();
                        VideoParseRuler.addHostScript(host, scripts);
                    }
                }
            }
        }

        String defaultIJKADS = "{\"ijk\":[{\"options\":[{\"name\":\"opensles\",\"category\":4,\"value\":\"0\"},{\"name\":\"overlay-format\",\"category\":4,\"value\":\"842225234\"},{\"name\":\"framedrop\",\"category\":4,\"value\":\"0\"},{\"name\":\"soundtouch\",\"category\":4,\"value\":\"1\"},{\"name\":\"start-on-prepared\",\"category\":4,\"value\":\"1\"},{\"name\":\"http-detect-rangeupport\",\"category\":1,\"value\":\"0\"},{\"name\":\"fflags\",\"category\":1,\"value\":\"fastseek\"},{\"name\":\"skip_loop_filter\",\"category\":2,\"value\":\"48\"},{\"name\":\"reconnect\",\"category\":4,\"value\":\"1\"},{\"name\":\"enable-accurate-seek\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-auto-rotate\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-handle-resolution-change\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-hevc\",\"category\":4,\"value\":\"0\"},{\"name\":\"dns_cache_timeout\",\"category\":1,\"value\":\"600000000\"}],\"group\":\"软解码\"},{\"options\":[{\"name\":\"opensles\",\"category\":4,\"value\":\"0\"},{\"name\":\"overlay-format\",\"category\":4,\"value\":\"842225234\"},{\"name\":\"framedrop\",\"category\":4,\"value\":\"0\"},{\"name\":\"soundtouch\",\"category\":4,\"value\":\"1\"},{\"name\":\"start-on-prepared\",\"category\":4,\"value\":\"1\"},{\"name\":\"http-detect-rangeupport\",\"category\":1,\"value\":\"0\"},{\"name\":\"fflags\",\"category\":1,\"value\":\"fastseek\"},{\"name\":\"skip_loop_filter\",\"category\":2,\"value\":\"48\"},{\"name\":\"reconnect\",\"category\":4,\"value\":\"1\"},{\"name\":\"enable-accurate-seek\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-auto-rotate\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-handle-resolution-change\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-hevc\",\"category\":4,\"value\":\"1\"},{\"name\":\"dns_cache_timeout\",\"category\":1,\"value\":\"600000000\"}],\"group\":\"硬解码\"}],\"ads\":[\"mimg.0c1q0l.cn\",\"www.googletagmanager.com\",\"www.google-analytics.com\",\"mc.usihnbcq.cn\",\"mg.g1mm3d.cn\",\"mscs.svaeuzh.cn\",\"cnzz.hhttm.top\",\"tp.vinuxhome.com\",\"cnzz.mmstat.com\",\"www.baihuillq.com\",\"s23.cnzz.com\",\"z3.cnzz.com\",\"c.cnzz.com\",\"stj.v1vo.top\",\"z12.cnzz.com\",\"img.mosflower.cn\",\"tips.gamevvip.com\",\"ehwe.yhdtns.com\",\"xdn.cqqc3.com\",\"www.jixunkyy.cn\",\"sp.chemacid.cn\",\"hm.baidu.com\",\"s9.cnzz.com\",\"z6.cnzz.com\",\"um.cavuc.com\",\"mav.mavuz.com\",\"wofwk.aoidf3.com\",\"z5.cnzz.com\",\"xc.hubeijieshikj.cn\",\"tj.tianwenhu.com\",\"xg.gars57.cn\",\"k.jinxiuzhilv.com\",\"cdn.bootcss.com\",\"ppl.xunzhuo123.com\",\"xomk.jiangjunmh.top\",\"img.xunzhuo123.com\",\"z1.cnzz.com\",\"s13.cnzz.com\",\"xg.huataisangao.cn\",\"z7.cnzz.com\",\"xg.huataisangao.cn\",\"z2.cnzz.com\",\"s96.cnzz.com\",\"q11.cnzz.com\",\"thy.dacedsfa.cn\",\"xg.whsbpw.cn\",\"s19.cnzz.com\",\"z8.cnzz.com\",\"s4.cnzz.com\",\"f5w.as12df.top\",\"ae01.alicdn.com\",\"www.92424.cn\",\"k.wudejia.com\",\"vivovip.mmszxc.top\",\"qiu.xixiqiu.com\",\"cdnjs.hnfenxun.com\",\"cms.qdwght.com\"]}";
        JsonObject defaultJson = new Gson().fromJson(defaultIJKADS, JsonObject.class);
        // 广告地址
        if(AdBlocker.isEmpty()){
            //默认广告拦截
            for (JsonElement host : defaultJson.getAsJsonArray("ads")) {
                AdBlocker.addAdHost(host.getAsString());
            }
            //追加的广告拦截
            if(infoJson.has("ads")){
                for (JsonElement host : infoJson.getAsJsonArray("ads")) {
                    if(!AdBlocker.hasHost(host.getAsString())){
                        AdBlocker.addAdHost(host.getAsString());
                    }
                }
            }
        }
        // IJK解码配置
        if (ijkCodes == null) {
            ijkCodes = new ArrayList<>();
            boolean foundOldSelect = false;
            String ijkCodec = Hawk.get(HawkConfig.IJK_CODEC, "");
            JsonArray ijkJsonArray = infoJson.has("ijk") ? infoJson.get("ijk").getAsJsonArray() : defaultJson.get("ijk").getAsJsonArray();
            for (JsonElement opt : ijkJsonArray) {
                JsonObject obj = (JsonObject) opt;
                String name = obj.get("group").getAsString();
                LinkedHashMap<String, String> baseOpt = new LinkedHashMap<>();
                for (JsonElement cfg : obj.get("options").getAsJsonArray()) {
                    JsonObject cObj = (JsonObject) cfg;
                    String key = cObj.get("category").getAsString() + "|" + cObj.get("name").getAsString();
                    String val = cObj.get("value").getAsString();
                    baseOpt.put(key, val);
                }
                IJKCode codec = new IJKCode();
                codec.setName(name);
                codec.setOption(baseOpt);
                if (name.equals(ijkCodec) || TextUtils.isEmpty(ijkCodec)) {
                    codec.selected(true);
                    ijkCodec = name;
                    foundOldSelect = true;
                } else {
                    codec.selected(false);
                }
                ijkCodes.add(codec);
            }
            if (!foundOldSelect && ijkCodes.size() > 0) {
                ijkCodes.get(0).selected(true);
            }
        }
    }

    private void putLiveHistory(String url) {
        if (!url.isEmpty()) {
            ArrayList<String> liveHistory = Hawk.get(HawkConfig.LIVE_HISTORY, new ArrayList<String>());
            if (!liveHistory.contains(url))
                liveHistory.add(0, url);
            if (liveHistory.size() > 20)
                liveHistory.remove(20);
            Hawk.put(HawkConfig.LIVE_HISTORY, liveHistory);
        }
    }

    public static void putEPGHistory(String url) {
        if (!url.isEmpty()) {
            ArrayList<String> epgHistory = Hawk.get(HawkConfig.EPG_HISTORY, new ArrayList<String>());
            if (!epgHistory.contains(url))
                epgHistory.add(0, url);
            if (epgHistory.size() > 20)
                epgHistory.remove(20);
            Hawk.put(HawkConfig.EPG_HISTORY, epgHistory);
        }
    }

    public void loadLives(JsonArray livesArray) {
        liveChannelGroupList.clear();
        int groupIndex = 0;
        int channelIndex = 0;
        int channelNum = 0;
        for (JsonElement groupElement : livesArray) {
            LiveChannelGroup liveChannelGroup = new LiveChannelGroup();
            liveChannelGroup.setLiveChannels(new ArrayList<LiveChannelItem>());
            liveChannelGroup.setGroupIndex(groupIndex++);
            String groupName = ((JsonObject) groupElement).get("group").getAsString().trim();
            String[] splitGroupName = groupName.split("_", 2);
            liveChannelGroup.setGroupName(splitGroupName[0]);
            if (splitGroupName.length > 1)
                liveChannelGroup.setGroupPassword(splitGroupName[1]);
            else
                liveChannelGroup.setGroupPassword("");
            channelIndex = 0;
            for (JsonElement channelElement : ((JsonObject) groupElement).get("channels").getAsJsonArray()) {
                JsonObject obj = (JsonObject) channelElement;
                LiveChannelItem liveChannelItem = new LiveChannelItem();
                liveChannelItem.setChannelName(obj.get("name").getAsString().trim());
                liveChannelItem.setChannelIndex(channelIndex++);
                liveChannelItem.setChannelNum(++channelNum);
                ArrayList<String> urls = DefaultConfig.safeJsonStringList(obj, "urls");
                ArrayList<String> sourceNames = new ArrayList<>();
                ArrayList<String> sourceUrls = new ArrayList<>();
                int sourceIndex = 1;
                for (String url : urls) {
                    String[] splitText = url.split("\\$", 2);
                    sourceUrls.add(splitText[0]);
                    if (splitText.length > 1)
                        sourceNames.add(splitText[1]);
                    else
                        sourceNames.add("源" + sourceIndex);
                    sourceIndex++;
                }
                liveChannelItem.setChannelSourceNames(sourceNames);
                liveChannelItem.setChannelUrls(sourceUrls);
                liveChannelGroup.getLiveChannels().add(liveChannelItem);
            }
            liveChannelGroupList.add(liveChannelGroup);
        }
    }

    /**
     * 判断站点是不是走 JS 爬虫。
     * <p>
     * type=3 的站点里，api 以 .js 结尾（或含 .js?）的就是 JS 爬虫，会走 JsLoader →
     * quickjs evaluateModule；本机的 quickjs 求值 ES module 时在 native 层 SIGSEGV，
     * 整个进程挂掉，Java 层拦不住。type=1（JSON 采集）、type=0（xml）不碰 JS，安全。
     */
    private static boolean isJsSite(JsonObject obj) {
        try {
            int type = obj.has("type") ? obj.get("type").getAsInt() : 0;
            if (type != 3) return false;
            String api = obj.has("api") ? obj.get("api").getAsString().trim() : "";
            if (api.endsWith(".js")) return true;
            if (api.contains(".js?")) return true;
            if (api.contains("drpy")) return true;
            String ext = obj.has("ext") ? obj.get("ext").getAsString() : "";
            return ext.contains("drpy");
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * qist 站点已下线，留在 Hawk 里是死路，清掉回落内置源。
     * 高天流云以前也在这里被清掉，理由是「纯 JS 源、JS 引擎会崩」；
     * 现在 JS 站在建站阶段就被 isJsSite 跳过了，不会再崩，
     * 它的 71 个 csp_ 站是能用的，所以不再拉黑。
     */
    private void migrateLegacyApiUrl() {
        try {
            String cur = Hawk.get(HawkConfig.API_URL, "");
            if (TextUtils.isEmpty(cur)) return;
            if (cur.contains("qist.wyfc.qzz.io")) {
                Hawk.delete(HawkConfig.API_URL);
                System.out.println("ApiUrl : 清掉不可用的源 " + cur);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    /** 老版本由配置接口写进 Hawk 的直播地址（都已失效），迁移时清掉 */
    private static final String[] LEGACY_LIVE_URLS = {
            "https://develop202.github.io/migu_video/interface.txt",
            "https://epg.pw/test_channels.m3u",
    };

    /**
     * 一次性迁移：老版本会把配置接口自带的直播地址写进 Hawk(LIVE_URL)，那之后
     * 「用户手填」「接口给的」「内置源」三者的优先级就乱了 —— 拿着一个早就失效的
     * migu 地址当成用户的选择，打包在 assets 里的内置源永远进不来。
     * 只清上面这几个历史默认值（以及已下线的 qist 域名），用户自己填的地址一律不动。
     */
    private void migrateLegacyLiveUrl() {
        try {
            String cur = Hawk.get(HawkConfig.LIVE_URL, "");
            if (TextUtils.isEmpty(cur)) return;
            String v = cur.trim();
            for (String legacy : LEGACY_LIVE_URLS) {
                if (legacy.equalsIgnoreCase(v)) {
                    Hawk.delete(HawkConfig.LIVE_URL);
                    System.out.println("LiveUrl : 清掉历史默认值 " + v);
                    return;
                }
            }
            if (v.contains("qist.wyfc.qzz.io")) {
                Hawk.delete(HawkConfig.LIVE_URL);
                System.out.println("LiveUrl : 清掉已下线源的地址 " + v);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    /**
     * 读取打包在 assets 里的直播源 live_builtin.txt（TVBox 通用 txt 格式），
     * 解析成频道分组填进 liveChannelGroupList。与手机版用的是同一份文件、同一套解析。
     *
     * @return 是否解析出至少一个含频道的分组
     */
    public boolean loadBuiltinLives() {
        InputStream is = null;
        try {
            is = App.getInstance().getAssets().open("live_builtin.txt");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int len;
            while ((len = is.read(buf)) > 0) {
                bos.write(buf, 0, len);
            }
            String txt = bos.toString("UTF-8");
            if (TextUtils.isEmpty(txt)) {
                return false;
            }
            LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> map = new LinkedHashMap<>();
            TxtSubscribe.parse(map, txt);
            JsonArray arr = TxtSubscribe.live2JsonArray(map);
            if (arr == null || arr.size() == 0) {
                return false;
            }
            // loadLives 内部会先 clear，这里已经 clear 过了，重复一次无副作用
            loadLives(arr);
            System.out.println("BuiltinLive : " + liveChannelGroupList.size() + " 组 / "
                    + arr.size() + " 条原始分组");
            return liveChannelGroupList.size() > 0;
        } catch (Throwable th) {
            System.out.println("BuiltinLive : 读取失败 " + th);
            th.printStackTrace();
            return false;
        } finally {
            try {
                if (is != null) is.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public String getSpider() {
        return spider;
    }

    public Spider getCSP(SourceBean sourceBean) {
        if (sourceBean.getApi().endsWith(".js") || sourceBean.getApi().contains(".js?")){
            return jsLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }else if (sourceBean.getApi().contains(".py")) {
            return pyLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt());
        } else {
            return jarLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }
    }

    public Spider getPyCSP(String url) {
        return pyLoader.getSpider(MD5.string2MD5(url), url, "");
    }
	
    public Object[] proxyLocal(Map<String,String> param) {
        if ("js".equals(param.get("do"))) {
            return jsLoader.proxyInvoke(param);
        }
        SourceBean sourceBean = ApiConfig.get().getHomeSourceBean(); 
        String apiString = sourceBean.getApi();
        return apiString.contains(".py") ? pyLoader.proxyInvoke(param) : jarLoader.proxyInvoke(param);
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) {
        return jarLoader.jsonExt(key, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) {
        return jarLoader.jsonExtMix(flag, key, name, jxs, url);
    }

    public interface LoadConfigCallback {
        void success();

        void retry();

        void error(String msg);
    }

    public interface FastParseCallback {
        void success(boolean parse, String url, Map<String, String> header);

        void fail(int code, String msg);
    }

    public SourceBean getSource(String key) {
        synchronized (CFG_LOCK) {
            if (!sourceBeanList.containsKey(key))
                return null;
            return sourceBeanList.get(key);
        }
    }

    public void setSourceBean(SourceBean sourceBean) {
        this.mHomeSource = sourceBean;
        Hawk.put(HawkConfig.HOME_API, sourceBean.getKey());
    }

    public void setDefaultParse(ParseBean parseBean) {
        if (this.mDefaultParse != null)
            this.mDefaultParse.setDefault(false);
        this.mDefaultParse = parseBean;
        Hawk.put(HawkConfig.DEFAULT_PARSE, parseBean.getName());
        parseBean.setDefault(true);
    }

    public ParseBean getDefaultParse() {
        return mDefaultParse;
    }

    public List<SourceBean> getSourceBeanList() {
        synchronized (CFG_LOCK) {
            return new ArrayList<>(sourceBeanList.values());
        }
    }

    /**
     * 必须返回副本：调用方（播放页、解析弹窗、VodController）都在 UI 线程遍历，
     * 而后台 parseJson 会 clear() + 重填。以前直接返回内部 list，
     * 切源瞬间进播放页就会 ConcurrentModificationException。
     */
    public List<ParseBean> getParseBeanList() {
        synchronized (CFG_LOCK) {
            return new ArrayList<>(parseBeanList);
        }
    }

    public List<String> getVipParseFlags() {
        return vipParseFlags;
    }

    public SourceBean getHomeSourceBean() {
        return mHomeSource == null ? emptyHome : mHomeSource;
    }

    public List<LiveChannelGroup> getChannelGroupList() {
        return liveChannelGroupList;
    }

    public List<IJKCode> getIjkCodes() {
        return ijkCodes;
    }

    public IJKCode getCurrentIJKCode() {
        String codeName = Hawk.get(HawkConfig.IJK_CODEC, "");
        return getIJKCodec(codeName);
    }

    public IJKCode getIJKCodec(String name) {
        for (IJKCode code : ijkCodes) {
            if (code.getName().equals(name))
                return code;
        }
        return ijkCodes.get(0);
    }

    public JsonArray getLivePlayHeaders() {
        return livePlayHeaders;
    }

    String clanToAddress(String lanLink) {
        if (lanLink.startsWith("clan://localhost/")) {
            return lanLink.replace("clan://localhost/", ControlManager.get().getAddress(true) + "file/");
        } else {
            String link = lanLink.substring(7);
            int end = link.indexOf('/');
            return "http://" + link.substring(0, end) + "/file/" + link.substring(end + 1);
        }
    }

    String clanContentFix(String lanLink, String content) {
        String fix = lanLink.substring(0, lanLink.indexOf("/file/") + 6);
        return content.replace("clan://", fix);
    }

    String fixContentPath(String url, String content) {
        if (content.contains("\"./")) {
            url=url.replace("file://","clan://localhost/");
            if (!url.startsWith("http") && !url.startsWith("clan://")) {
                url = "http://" + url;
            }
            if (url.startsWith("clan://")) url = clanToAddress(url);
            content = content.replace("./", url.substring(0, url.lastIndexOf("/") + 1));
        }
        return content;
    }

    public void clearJarLoader()
    {
        jarLoader.clear();
    }
    private void addSuperParse(){
        ParseBean superPb = new ParseBean();
        superPb.setName("超级解析");
        superPb.setUrl("SuperParse");
        superPb.setExt("");
        superPb.setType(4);
        parseBeanList.add(0, superPb);
    }
    public void clearLoader(){
        jarLoader.clear();
        pyLoader.clear();
        jsLoader.clear();
    }
    String miTV(String url) {
        if (url.startsWith("p") || url.startsWith("mitv")) {

        }
        return url;
    }

}
