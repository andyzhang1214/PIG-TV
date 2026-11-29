package com.pigtv.player;

import android.content.Context;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.SocketException;
import java.util.Locale;

/**
 * udp:// 与 rtp:// 直播流的数据源（组播 / 单播都走这里）。
 *
 * <p>为什么需要它：运营商 IPTV 的原始地址就是 {@code udp://239.x.x.x:1234}（或经 udpxy 转成
 * http），TVBox 系的播放链路只认 http/rtsp/rtmp，组播地址在解析阶段就被当脏数据丢掉了。
 * 补上这一层，用运营商宽带直连机顶盒的场景才不会「导进去一个台都没有」。
 *
 * <p>四个必须做对的点，漏一个就是「有画无声」或者「一秒钟就断」：
 * <ol>
 *   <li><b>MulticastLock</b>：安卓默认把组播包过滤掉，不拿 WifiManager 的锁，socket 起来也收不到任何数据；</li>
 *   <li><b>{@code udp://@host:port}</b>：VLC/播放器圈沿用的写法，{@code @} 不是主机名的一部分，必须先剥掉；</li>
 *   <li><b>接收缓冲</b>：默认几十 KB，高清台一来就是丢包花屏，调到 512KB；</li>
 *   <li><b>RTP 头</b>：{@code rtp://} 的包里带 12 字节起步的 RTP 头，直接喂给 TsExtractor 会解析失败，
 *       要按 RFC 3550 剥掉（含 CSRC 列表、扩展头、尾部 padding）。</li>
 * </ol>
 *
 * <p>实现思路参照 SwiftTV（Apache-2.0）的 MulticastUdpDataSource，按本项目的 Java 链路重写。
 */
@UnstableApi
public final class MulticastUdpDataSource extends BaseDataSource {

    /** 单个 UDP 包的上限，组播常见 1316/1472 字节，给到 8KB 留足余量 */
    private static final int MAX_PACKET_SIZE = 8192;
    /** 收包超时：8 秒还没有一个包就判定线路死了，交给上层换线 */
    private static final int SOCKET_TIMEOUT_MS = 8000;
    /** 内核接收缓冲：小了会在高清台上丢包 */
    private static final int RECEIVE_BUFFER_BYTES = 512 * 1024;

    private final Context appContext;
    private final byte[] packetBuffer = new byte[MAX_PACKET_SIZE];

    private DatagramSocket socket;
    private MulticastSocket multicastSocket;
    private InetAddress multicastAddress;
    private WifiManager.MulticastLock multicastLock;

    private boolean opened;
    private Uri currentUri;
    private String currentScheme = "udp";

    /** 上一个报文剥完 RTP 头剩下的有效负载，以及已经读到的位置 */
    private byte[] pending = new byte[0];
    private int pendingOffset;

    public MulticastUdpDataSource(Context context) {
        // isNetwork = true：让 Media3 把它当网络源，计入带宽统计与错误分类
        super(true);
        this.appContext = context.getApplicationContext();
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        currentUri = dataSpec.uri;
        currentScheme = dataSpec.uri.getScheme() == null
                ? "udp" : dataSpec.uri.getScheme().toLowerCase(Locale.ROOT);

        String[] hostPort = resolveHostPort(dataSpec.uri);
        String host = hostPort[0];
        int port = parsePort(hostPort[1]);
        if (port < 1 || port > 65535) {
            throw new IOException("UDP/RTP 地址缺少有效端口：" + dataSpec.uri);
        }

        transferInitializing(dataSpec);
        try {
            InetAddress address = TextUtils.isEmpty(host) ? null : InetAddress.getByName(host);

            if (address != null && address.isMulticastAddress()) {
                // 组播：必须先拿锁，否则收不到包
                acquireMulticastLock();
                MulticastSocket ms = new MulticastSocket(null);
                ms.setReuseAddress(true);
                ms.setSoTimeout(SOCKET_TIMEOUT_MS);
                trySetReceiveBuffer(ms);
                ms.bind(new InetSocketAddress(port));
                //noinspection deprecation —— 单参 joinGroup 在 API 21 全量可用；
                // 新签名要求显式指定网卡，而电视盒子有多网卡时选错就收不到，这里保持默认路由
                ms.joinGroup(address);
                multicastAddress = address;
                multicastSocket = ms;
                socket = ms;
            } else {
                // 单播（很少见，但有些源直接给 udp://ip:port）
                DatagramSocket ds = new DatagramSocket(null);
                ds.setReuseAddress(true);
                ds.setSoTimeout(SOCKET_TIMEOUT_MS);
                trySetReceiveBuffer(ds);
                if (address != null && !address.isAnyLocalAddress()) {
                    ds.bind(new InetSocketAddress(address, port));
                } else {
                    ds.bind(new InetSocketAddress(port));
                }
                socket = ds;
            }

            opened = true;
            pending = new byte[0];
            pendingOffset = 0;
            transferStarted(dataSpec);
            // 直播流没有长度，必须报 LENGTH_UNSET，否则 Media3 会当成有限长度的文件读完就结束
            return C.LENGTH_UNSET;
        } catch (IOException e) {
            close();
            throw e;
        } catch (Exception e) {
            close();
            throw new IOException("无法打开 UDP/RTP 组播流：" + e.getMessage(), e);
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        // 上一个包读完了就再收一个；收不到有效负载（纯 RTP 空包）就继续等
        while (pendingOffset >= pending.length) {
            DatagramSocket activeSocket = socket;
            if (activeSocket == null) {
                return C.RESULT_END_OF_INPUT;
            }
            DatagramPacket datagram = new DatagramPacket(packetBuffer, packetBuffer.length);
            try {
                activeSocket.receive(datagram);
            } catch (SocketException e) {
                if (!opened) {
                    return C.RESULT_END_OF_INPUT;
                }
                throw e;
            }
            byte[] payload = RtpPacket.extractPayload(packetBuffer, datagram.getLength(), currentScheme);
            if (payload.length > 0) {
                pending = payload;
                pendingOffset = 0;
            }
        }
        int available = pending.length - pendingOffset;
        int count = Math.min(available, length);
        System.arraycopy(pending, pendingOffset, buffer, offset, count);
        pendingOffset += count;
        bytesTransferred(count);
        return count;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return currentUri;
    }

    @Override
    public void close() {
        currentUri = null;
        pending = new byte[0];
        pendingOffset = 0;

        // 先退出组播组再关 socket，顺序反了在部分盒子上会抛异常
        MulticastSocket ms = multicastSocket;
        InetAddress addr = multicastAddress;
        if (ms != null && addr != null) {
            try {
                //noinspection deprecation
                ms.leaveGroup(addr);
            } catch (Exception ignored) {
            }
        }
        multicastSocket = null;
        multicastAddress = null;

        DatagramSocket ds = socket;
        socket = null;
        if (ds != null) {
            try {
                ds.close();
            } catch (Exception ignored) {
            }
        }

        WifiManager.MulticastLock lock = multicastLock;
        multicastLock = null;
        if (lock != null) {
            try {
                if (lock.isHeld()) {
                    lock.release();
                }
            } catch (Exception ignored) {
            }
        }

        if (opened) {
            opened = false;
            transferEnded();
        }
    }

    /** 拿 WifiManager 的组播锁。拿不到不算失败 —— 有的设备走有线，本来就不需要它 */
    private void acquireMulticastLock() {
        try {
            WifiManager wifi = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) {
                return;
            }
            WifiManager.MulticastLock lock = wifi.createMulticastLock("PigLive-Multicast");
            // 不计数：切换频道时 open/close 可能交叠，计数模式下漏一次 release 就再也拿不到锁
            lock.setReferenceCounted(false);
            lock.acquire();
            multicastLock = lock;
        } catch (Exception ignored) {
        }
    }

    /** 接收缓冲调大。部分设备上限很低，调不上去也不影响可用性 */
    private void trySetReceiveBuffer(DatagramSocket target) {
        try {
            target.setReceiveBufferSize(RECEIVE_BUFFER_BYTES);
        } catch (Exception ignored) {
        }
    }

    /**
     * 把 {@code udp://@239.1.1.1:1234} 拆成 host 和 port。
     *
     * <p>{@code @} 是播放器圈里「监听这个组播地址」的记号，不是合法主机名的一部分，
     * 不剥掉 {@code InetAddress.getByName("@239.1.1.1")} 会直接抛异常。
     */
    static String[] resolveHostPort(Uri uri) {
        String raw = uri.toString();
        // 只剥 scheme 后面紧跟的那个 @，路径里的 @ 不动
        String cleaned = raw.replaceFirst("(?i)^(udp|rtp)://@", "$1://");
        Uri parsed = Uri.parse(cleaned);
        String host = parsed.getHost() == null ? "" : parsed.getHost().trim();
        int port = parsed.getPort();
        return new String[]{host, port < 0 ? "" : String.valueOf(port)};
    }

    private static int parsePort(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return -1;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * RTP 头剥离（RFC 3550 第 5.1 节）。
     *
     * <p>判断顺序很重要：**先看第一个字节是不是 MPEG-TS 同步字节 0x47**。
     * 运营商有些源标着 {@code rtp://} 实际直接吐裸 TS，这时不能按 RTP 剥，
     * 否则会把 TS 包的头部当成 RTP 头削掉，画面会碎成马赛克。
     */
    static final class RtpPacket {

        private RtpPacket() {
        }

        static byte[] extractPayload(byte[] packet, int length, String scheme) {
            if (length <= 0) {
                return new byte[0];
            }
            // 裸 TS 直接放行
            if (packet[0] == (byte) 0x47) {
                return copyOf(packet, length);
            }

            int version = (packet[0] >> 6) & 0x03;
            if (version != 2 || length < 12) {
                // 不是 RTP v2，原样返回，交给提取器自己判断
                return copyOf(packet, length);
            }

            int csrcCount = packet[0] & 0x0F;
            int headerLen = 12 + csrcCount * 4;
            if (headerLen >= length) {
                return copyOf(packet, length);
            }

            // 扩展头：2 字节 profile + 2 字节长度（以 32bit 字为单位）
            boolean hasExtension = (packet[0] & 0x10) != 0;
            if (hasExtension) {
                if (headerLen + 4 > length) {
                    return copyOf(packet, length);
                }
                int extWords = ((packet[headerLen + 2] & 0xFF) << 8) | (packet[headerLen + 3] & 0xFF);
                headerLen += 4 + extWords * 4;
            }

            // 尾部 padding：最后一个字节就是填充长度
            int end = length;
            boolean hasPadding = (packet[0] & 0x20) != 0;
            if (hasPadding && end > headerLen) {
                int padCount = packet[end - 1] & 0xFF;
                if (padCount >= 1 && padCount <= (end - headerLen)) {
                    end -= padCount;
                }
            }

            if (headerLen >= end) {
                return new byte[0];
            }

            boolean isRtpScheme = "rtp".equalsIgnoreCase(scheme);
            boolean payloadStartsWithTs = packet[headerLen] == (byte) 0x47;
            // 要么地址明写 rtp://，要么剥完之后真的是 TS 同步字节，才认为这层 RTP 头有效
            if (isRtpScheme || payloadStartsWithTs) {
                byte[] out = new byte[end - headerLen];
                System.arraycopy(packet, headerLen, out, 0, out.length);
                return out;
            }
            return copyOf(packet, length);
        }

        private static byte[] copyOf(byte[] src, int length) {
            byte[] out = new byte[length];
            System.arraycopy(src, 0, out, 0, length);
            return out;
        }
    }

    /** 给 Media3 用的工厂，负责按请求创建 DataSource 并挂上传输监听 */
    @UnstableApi
    public static final class Factory implements DataSource.Factory {

        private final Context context;
        private TransferListener transferListener;

        public Factory(Context context) {
            this.context = context.getApplicationContext();
        }

        public Factory setTransferListener(TransferListener listener) {
            this.transferListener = listener;
            return this;
        }

        @Override
        public DataSource createDataSource() {
            MulticastUdpDataSource dataSource = new MulticastUdpDataSource(context);
            if (transferListener != null) {
                dataSource.addTransferListener(transferListener);
            }
            return dataSource;
        }
    }
}
