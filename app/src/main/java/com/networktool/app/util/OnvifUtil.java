package com.networktool.app.util;

import android.content.Context;
import android.util.Log;

import com.networktool.app.model.OnvifDevice;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * ONVIF协议工具类 - 标准ONVIF协议实现
 */
public class OnvifUtil {
    private static final String TAG = "OnvifUtil";

    // ONVIF命名空间常量
    private static final String NS_DEVICE = "http://www.onvif.org/ver10/device/wsdl";
    private static final String NS_MEDIA = "http://www.onvif.org/ver10/media/wsdl";
    private static final String NS_SCHEMA = "http://www.onvif.org/ver10/schema";
    private static final String NS_DISCOVERY = "http://schemas.xmlsoap.org/ws/2005/04/discovery";
    private static final String NS_ADDRESSING = "http://schemas.xmlsoap.org/ws/2004/08/addressing";

    // HTTP客户端
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .sslSocketFactory(createNaiveSSLSocketFactory(), new NaiveTrustManager())
            .hostnameVerifier((hostname, session) -> true)
            .build();

    private static final MediaType SOAP_MEDIA_TYPE = MediaType.parse("application/soap+xml; charset=utf-8");

    // 设备服务地址 -> 媒体服务地址缓存
    private static final ConcurrentHashMap<String, String> MEDIA_SERVICE_URLS = new ConcurrentHashMap<>();

    /** 最近一次 SOAP 请求的失败原因（供界面提示；成功时清空） */
    private static volatile String lastErrorMessage;

    /** 取最近一次 SOAP 失败原因，没有则返回 null */
    public static String getLastErrorMessage() {
        return lastErrorMessage;
    }

    /** 从 SOAP Fault 响应里提炼一句能看懂的原因 */
    private static String describeFault(int httpCode, String body) {
        String reason = null;
        String subCode = null;
        if (body != null && !body.isEmpty()) {
            java.util.regex.Matcher textMatcher = java.util.regex.Pattern
                    .compile("<(?:[\\w]+:)?Text[^>]*>([^<]+)</",
                            java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(body);
            if (textMatcher.find()) reason = textMatcher.group(1).trim();
            // SOAP Fault 里第一个 <Value> 是 s:Sender / s:Receiver，
            // 真正说明原因的是它后面那个带命名空间的子代码（如 ter:ActionNotSupported）
            java.util.regex.Matcher codeMatcher = java.util.regex.Pattern
                    .compile("<(?:[\\w]+:)?Value[^>]*>([^<]+)</",
                            java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(body);
            while (codeMatcher.find()) {
                String candidate = codeMatcher.group(1).trim();
                if (candidate.isEmpty()) continue;
                if (subCode == null) subCode = candidate;
                String lower = candidate.toLowerCase(java.util.Locale.US);
                // 跳过 s:Sender / s:Receiver 这类通用代码，取真正的子代码
                if (!lower.endsWith("sender") && !lower.endsWith("receiver")) {
                    subCode = candidate;
                    break;
                }
            }
        }
        StringBuilder sb = new StringBuilder("HTTP ").append(httpCode);
        if (subCode != null && !subCode.isEmpty()) sb.append(" · ").append(subCode);
        if (reason != null && !reason.isEmpty()) sb.append(" · ").append(reason);
        return sb.toString();
    }

    // ========== 设备发现 ==========

    /**
     * 默认扫描时长。
     *
     * <p>WS-Discovery 走 UDP 组播，单次 Probe 很容易丢包；实测同一网段每次扫到的设备数会跳变。
     * 这里改为「多轮 Probe + 持续监听」，默认 10 秒，能明显提高发现率。</p>
     */
    public static final int DEFAULT_DISCOVERY_TIMEOUT_MS = 10000;

    /** 每轮 Probe 间隔 */
    private static final int PROBE_INTERVAL_MS = 1200;

    /** Probe 发送轮数 */
    private static final int PROBE_ROUNDS = 4;

    /** WS-Discovery 应答接收缓冲：部分设备会把多个 ProbeMatch 塞进一个包，留足空间 */
    private static final int DISCOVERY_BUFFER_SIZE = 65535;

    /** 设备发现回调：发现新设备或补全了已有设备信息时触发（在子线程回调） */
    public interface DeviceDiscoveryListener {
        void onDeviceFound(OnvifDevice device);
    }

    public static List<OnvifDevice> discoverDevices(Context context) {
        return discoverDevices(context, DEFAULT_DISCOVERY_TIMEOUT_MS, null);
    }

    /** 兼容旧调用（没有 Context 时只能走默认网络） */
    public static List<OnvifDevice> discoverDevices(int timeoutMs, DeviceDiscoveryListener listener) {
        return discoverDevices(null, timeoutMs, listener);
    }

    /**
     * 扫描局域网内的 ONVIF 设备。
     *
     * <p>同时连 WiFi 和有线时，普通 socket 只会走默认网络（通常是 WiFi），
     * 有线网段的设备收不到 Probe。这里按 ConnectivityManager 里的每个
     * 有线 / WiFi 网络各起一个线程，socket 先绑定到该网络，再发组播、收应答。</p>
     *
     * @param context   用于枚举局域网；为 null 时退回「所有网卡 + 默认网络」
     * @param timeoutMs 扫描时长（毫秒），建议不低于 6000
     * @param listener  发现回调，可为 null（在子线程回调）
     */
    public static List<OnvifDevice> discoverDevices(Context context, int timeoutMs,
                                                    DeviceDiscoveryListener listener) {
        List<OnvifDevice> devices = java.util.Collections.synchronizedList(new ArrayList<>());

        try {
            String probeMessage = createStandardProbeMessage();
            long deadline = System.currentTimeMillis() + Math.max(2000, timeoutMs);

            List<LanNetworkHelper.LanNetwork> lanNetworks =
                    LanNetworkHelper.getLanNetworks(context);

            if (lanNetworks.isEmpty()) {
                // 没有枚举到 WiFi / 有线网络（或调用方没给 Context）：
                // 沿用旧逻辑，在所有网卡上尝试
                runDiscoveryWorker(null, probeMessage, devices, deadline, listener);
            } else {
                List<Thread> workers = new ArrayList<>();
                for (LanNetworkHelper.LanNetwork lan : lanNetworks) {
                    Thread worker = new Thread(
                            () -> runDiscoveryWorker(lan, probeMessage, devices, deadline, listener),
                            "onvif-discovery-" + lan.getLabel());
                    worker.start();
                    workers.add(worker);
                }
                long joinUntil = deadline + 1500;
                for (Thread worker : workers) {
                    long remaining = joinUntil - System.currentTimeMillis();
                    if (remaining <= 0) break;
                    try {
                        worker.join(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }

            Log.d(TAG, "WS-Discovery发现完成，找到 " + devices.size() + " 个设备");
        } catch (Exception e) {
            Log.e(TAG, "设备发现失败: " + e.getMessage(), e);
        }

        return devices;
    }

    private static String createStandardProbeMessage() {
        String messageId = "uuid:" + UUID.randomUUID().toString();

        StringBuilder probe = new StringBuilder();
        probe.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        probe.append("<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\"\n");
        probe.append("    xmlns:wsa=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\"\n");
        probe.append("    xmlns:wsd=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\">\n");
        probe.append("  <soap:Header>\n");
        probe.append("    <wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</wsa:Action>\n");
        probe.append("    <wsa:MessageID>").append(messageId).append("</wsa:MessageID>\n");
        probe.append("    <wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>\n");
        probe.append("  </soap:Header>\n");
        probe.append("  <soap:Body>\n");
        probe.append("    <wsd:Probe>\n");
        probe.append("      <wsd:Types>tds:Device</wsd:Types>\n");
        probe.append("    </wsd:Probe>\n");
        probe.append("  </soap:Body>\n");
        probe.append("</soap:Envelope>");

        return probe.toString();
    }

    /**
     * 在单个网络（或 null = 所有网卡）上执行 Probe + 接收。
     * 多个网络并行执行，共用同一个 deadline。
     */
    private static void runDiscoveryWorker(LanNetworkHelper.LanNetwork lan,
                                           String probeMessage,
                                           List<OnvifDevice> devices,
                                           long deadline,
                                           DeviceDiscoveryListener listener) {
        java.net.MulticastSocket socket = null;
        try {
            java.net.InetAddress group = java.net.InetAddress.getByName("239.255.255.250");

            // WS-Discovery 的应答是单播回 3702，所以必须绑定 3702；
            // 绑定到各网络的本地 IP，避免多个网络抢同一个 0.0.0.0:3702。
            socket = new java.net.MulticastSocket(null);
            socket.setReuseAddress(true);
            if (lan != null) {
                LanNetworkHelper.bindSocket(lan, socket);
            }

            boolean bound = false;
            if (lan != null && lan.ipv4 != null) {
                bound = LanNetworkHelper.bindLocal(lan, socket, 3702);
            }
            if (!bound) {
                try {
                    socket.bind(new java.net.InetSocketAddress(3702));
                } catch (Exception bindError) {
                    socket.bind(new java.net.InetSocketAddress(0));
                    Log.w(TAG, "3702端口被占用，改用随机端口，可能收不到部分应答: "
                            + bindError.getMessage());
                }
            }
            socket.setTimeToLive(10);
            socket.setSoTimeout(250);

            List<java.net.NetworkInterface> interfaces = new ArrayList<>();
            if (lan != null) {
                java.net.NetworkInterface ni = lan.getNetworkInterface();
                if (ni != null) {
                    try {
                        socket.joinGroup(new java.net.InetSocketAddress(group, 3702), ni);
                        interfaces.add(ni);
                    } catch (Exception e) {
                        Log.w(TAG, "网卡 " + ni.getName() + " 加入组播组失败: " + e.getMessage());
                    }
                    LanNetworkHelper.setMulticastInterface(socket, lan);
                }
            } else {
                for (java.net.NetworkInterface ni : java.util.Collections.list(
                        java.net.NetworkInterface.getNetworkInterfaces())) {
                    try {
                        if (!ni.isUp() || ni.isLoopback() || !ni.supportsMulticast()) continue;
                        socket.joinGroup(new java.net.InetSocketAddress(group, 3702), ni);
                        interfaces.add(ni);
                    } catch (Exception e) {
                        Log.w(TAG, "网卡 " + ni.getName() + " 加入组播组失败: " + e.getMessage());
                    }
                }
            }

            byte[] probeData = probeMessage.getBytes(StandardCharsets.UTF_8);
            long nextProbeAt = System.currentTimeMillis();
            int probesSent = 0;
            byte[] buffer = new byte[DISCOVERY_BUFFER_SIZE];

            // 发送多轮 Probe，并在整个窗口内持续接收：设备应答时间不固定，只收一次很容易漏
            while (System.currentTimeMillis() < deadline) {
                long now = System.currentTimeMillis();
                if (probesSent < PROBE_ROUNDS && now >= nextProbeAt) {
                    sendProbe(socket, probeData, group, interfaces);
                    probesSent++;
                    nextProbeAt = now + PROBE_INTERVAL_MS;
                    Log.d(TAG, (lan == null ? "默认网络" : lan.getLabel())
                            + " 已发送第 " + probesSent + " 轮 WS-Discovery Probe");
                }

                java.net.DatagramPacket packet = new java.net.DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }

                String response = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                for (OnvifDevice device : parseDiscoveryResponse(response, packet.getAddress())) {
                    addOrMergeDevice(devices, device, listener);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "WS-Discovery失败(" + (lan == null ? "默认网络" : lan.getLabel()) + "): "
                    + e.getMessage(), e);
        } finally {
            if (socket != null) {
                socket.close();
            }
        }
    }

    /** 在每个网卡上各发一次 Probe */
    private static void sendProbe(java.net.MulticastSocket socket, byte[] probeData,
                                  java.net.InetAddress group,
                                  List<java.net.NetworkInterface> interfaces) {
        boolean sent = false;
        for (java.net.NetworkInterface ni : interfaces) {
            try {
                socket.setNetworkInterface(ni);
                socket.send(new java.net.DatagramPacket(probeData, probeData.length, group, 3702));
                sent = true;
            } catch (Exception e) {
                Log.w(TAG, "通过 " + ni.getName() + " 发送Probe失败: " + e.getMessage());
            }
        }
        if (!sent) {
            try {
                socket.send(new java.net.DatagramPacket(probeData, probeData.length, group, 3702));
            } catch (Exception e) {
                Log.w(TAG, "发送Probe失败: " + e.getMessage());
            }
        }
    }

    /** 把发现的设备合并进列表：同 UUID / 同 IP 视为同一台设备 */
    private static void addOrMergeDevice(List<OnvifDevice> devices, OnvifDevice device,
                                         DeviceDiscoveryListener listener) {
        if (device == null || device.getIpAddress() == null) return;

        // 多个网络（有线 / WiFi）会并行收应答，列表需要同步
        synchronized (devices) {
            for (OnvifDevice existing : devices) {
                if (!isSameDevice(existing, device)) continue;
                boolean changed = mergeDevice(existing, device);
                if (changed && listener != null) {
                    listener.onDeviceFound(existing);
                }
                return;
            }
            devices.add(device);
        }

        Log.d(TAG, "发现设备: " + device.getIpAddress() + ":" + device.getPort()
                + (device.getName() == null ? "" : " (" + device.getName() + ")"));
        if (listener != null) {
            listener.onDeviceFound(device);
        }
    }

    private static boolean isSameDevice(OnvifDevice a, OnvifDevice b) {
        if (!isEmpty(a.getUuid()) && !isEmpty(b.getUuid()) && a.getUuid().equals(b.getUuid())) {
            return true;
        }
        return !isEmpty(a.getIpAddress()) && !isEmpty(b.getIpAddress())
                && a.getIpAddress().equals(b.getIpAddress());
    }

    /** 用新应答补全已有设备的空字段，返回是否发生变化 */
    private static boolean mergeDevice(OnvifDevice target, OnvifDevice source) {
        boolean changed = false;
        if (isEmpty(target.getName()) && !isEmpty(source.getName())) {
            target.setName(source.getName());
            changed = true;
        }
        if (isEmpty(target.getHardware()) && !isEmpty(source.getHardware())) {
            target.setHardware(source.getHardware());
            changed = true;
        }
        if (isEmpty(target.getLocation()) && !isEmpty(source.getLocation())) {
            target.setLocation(source.getLocation());
            changed = true;
        }
        if (isEmpty(target.getScopes()) && !isEmpty(source.getScopes())) {
            target.setScopes(source.getScopes());
            changed = true;
        }
        if (isEmpty(target.getUuid()) && !isEmpty(source.getUuid())) {
            target.setUuid(source.getUuid());
            changed = true;
        }
        if (isEmpty(target.getDeviceType()) && !isEmpty(source.getDeviceType())) {
            target.setDeviceType(source.getDeviceType());
            changed = true;
        }
        if (target.getPort() <= 0 && source.getPort() > 0) {
            target.setPort(source.getPort());
            changed = true;
        }
        return changed;
    }

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    /** 从一条 WS-Discovery 应答里解析出所有 ProbeMatch（一台设备可能一次回多条） */
    private static List<OnvifDevice> parseDiscoveryResponse(String response,
                                                            java.net.InetAddress source) {
        List<OnvifDevice> result = new ArrayList<>();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            // 检查是否是ProbeMatch响应
            NodeList probeMatchList = doc.getElementsByTagNameNS(NS_DISCOVERY, "ProbeMatch");
            if (probeMatchList.getLength() == 0) {
                return result;
            }

            for (int i = 0; i < probeMatchList.getLength(); i++) {
                org.w3c.dom.Node matchNode = probeMatchList.item(i);
                OnvifDevice device = parseProbeMatch(matchNode, source);
                if (device != null) {
                    result.add(device);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "解析Discovery响应失败: " + e.getMessage());
        }
        return result;
    }

    private static OnvifDevice parseProbeMatch(org.w3c.dom.Node matchNode,
                                               java.net.InetAddress source) {
        OnvifDevice device = new OnvifDevice();

        // 解析XAddrs（服务地址）
        String xAddrs = childText(matchNode, NS_DISCOVERY, "XAddrs");
        ServiceAddress address = parseXAddrs(xAddrs, source);
        if (address == null) {
            // 没有可用地址就不加入列表：以前会留下 ip=null 的条目，界面显示成“未知:80”
            Log.w(TAG, "ProbeMatch缺少可用XAddrs，已忽略: " + xAddrs);
            return null;
        }
        device.setIpAddress(address.host);
        device.setPort(address.port);

        // 解析UUID
        String endpoint = childText(matchNode, NS_ADDRESSING, "Address");
        if (!isEmpty(endpoint)) {
            device.setUuid(endpoint);
        }

        // 解析Types：判断这台设备到底是摄像头、录像机还是普通电脑
        // Windows 电脑也会应答 WS-Discovery（pub:Computer），以前一律显示成“摄像头”会误导
        String types = childText(matchNode, NS_DISCOVERY, "Types");
        if (!isEmpty(types)) {
            device.setDeviceType(resolveDeviceType(types));
        }

        // 解析Scopes（提取name/hardware/location）
        String scopes = childText(matchNode, NS_DISCOVERY, "Scopes");
        if (!isEmpty(scopes)) {
            device.setScopes(scopes);
            for (String scope : scopes.trim().split("\\s+")) {
                if (scope.contains("/name/")) {
                    device.setName(decodeScope(scope.substring(scope.indexOf("/name/") + 6)));
                } else if (scope.contains("/Hardware/")) {
                    device.setHardware(decodeScope(scope.substring(scope.indexOf("/Hardware/") + 10)));
                } else if (scope.contains("/location/")) {
                    String loc = decodeScope(scope.substring(scope.indexOf("/location/") + 10));
                    if (device.getLocation() != null) {
                        device.setLocation(device.getLocation() + " " + loc);
                    } else {
                        device.setLocation(loc);
                    }
                }
            }
        }

        return device;
    }

    /** 取 matchNode 子树里第一个指定命名空间标签的文本 */
    private static String childText(org.w3c.dom.Node parent, String namespace, String tag) {
        if (!(parent instanceof org.w3c.dom.Element)) return null;
        NodeList list = ((org.w3c.dom.Element) parent).getElementsByTagNameNS(namespace, tag);
        if (list.getLength() == 0) return null;
        String text = list.item(0).getTextContent();
        return text == null ? null : text.trim();
    }

    private static final class ServiceAddress {
        final String host;
        final int port;

        ServiceAddress(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    /**
     * 解析 XAddrs。
     *
     * <p>不少设备（实测海康部分型号）会把 XAddrs 写成
     * {@code "vice http://[240e:...]/onvif/device_service"} 这种残缺字符串，
     * 直接取第一个空格前的 token 会得到 "vice"，解析出空主机名，
     * 列表就显示成“未知:80”。这里改成从字符串里提取所有合法 URL，并优先选 IPv4。</p>
     */
    private static ServiceAddress parseXAddrs(String xAddrs, java.net.InetAddress source) {
        ServiceAddress ipv6Candidate = null;

        if (!isEmpty(xAddrs)) {
            java.util.regex.Matcher urlMatcher = java.util.regex.Pattern
                    .compile("(?i)https?://[^\\s<>\"']+")
                    .matcher(xAddrs);
            while (urlMatcher.find()) {
                ServiceAddress parsed = parseServiceUrl(urlMatcher.group());
                if (parsed == null) continue;
                if (isIpv4Literal(parsed.host)) {
                    return parsed;
                }
                if (ipv6Candidate == null) {
                    ipv6Candidate = parsed;
                }
            }

            // 兼容只写 IP[:端口]、不带协议头的写法
            java.util.regex.Matcher ipMatcher = java.util.regex.Pattern
                    .compile("(\\d{1,3}(?:\\.\\d{1,3}){3})(?::(\\d{1,5}))?")
                    .matcher(xAddrs);
            if (ipMatcher.find()) {
                int port = 80;
                try {
                    if (ipMatcher.group(2) != null) {
                        port = Integer.parseInt(ipMatcher.group(2));
                    }
                } catch (NumberFormatException ignored) {
                }
                return new ServiceAddress(ipMatcher.group(1), port > 0 ? port : 80);
            }
        }

        // 只有 IPv6 地址时优先用应答报文的来源 IPv4：局域网内 IPv4 更通用，
        // 而且这类设备的 ONVIF 服务通常只在 IPv4 上监听
        if (source instanceof java.net.Inet4Address) {
            return new ServiceAddress(source.getHostAddress(), 80);
        }
        if (ipv6Candidate != null) {
            return ipv6Candidate;
        }
        if (source != null) {
            return new ServiceAddress(stripZoneId(source.getHostAddress()), 80);
        }
        return null;
    }

    private static ServiceAddress parseServiceUrl(String url) {
        try {
            java.net.URI uri = new java.net.URI(url);
            String host = uri.getHost();
            if (isEmpty(host)) return null;
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            host = stripZoneId(host);
            int port = uri.getPort() > 0 ? uri.getPort() : 80;
            return new ServiceAddress(host, port);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isIpv4Literal(String host) {
        return host != null && host.matches("\\d{1,3}(?:\\.\\d{1,3}){3}");
    }

    private static String stripZoneId(String host) {
        if (host == null) return null;
        int percent = host.indexOf('%');
        return percent > 0 ? host.substring(0, percent) : host;
    }

    /**
     * 把 WS-Discovery 的 Types 翻译成用户能看懂的类型。
     * 常见值：dn:NetworkVideoTransmitter（摄像头/编码器）、dn:NetworkVideoStorage（NVR）、
     * dn:NetworkVideoDisplay（解码器/监视器）、pub:Computer（Windows 电脑）。
     */
    private static String resolveDeviceType(String types) {
        if (types == null || types.isEmpty()) return null;
        String lower = types.toLowerCase();
        if (lower.contains("networkvideotransmitter")) return "摄像头";
        if (lower.contains("networkvideostorage") || lower.contains("networkvideorecording")) {
            return "硬盘录像机";
        }
        if (lower.contains("networkvideodisplay")) return "视频监视器";
        if (lower.contains("pub:computer") || lower.endsWith(":computer")) return "电脑";
        if (lower.contains("printer")) return "打印机";
        if (lower.contains("networkvideoencoder")) return "视频编码器";
        return "未知设备";
    }

    // ==================== 网段搜索（HTTP 探测，可跨网段） ====================

    /** 网段搜索时依次尝试的常见 ONVIF HTTP 端口（标准 80，另有厂商改到 8000/8080/8899） */
    private static final int[] SUBNET_SCAN_PORTS = {80, 8000, 8080, 8899};
    /** 单次网段搜索最多探测的地址数，防止误输入 /8 等大网段卡死 */
    private static final int SUBNET_MAX_HOSTS = 1024;

    /** 网段探测专用客户端：短超时，避免不可达地址长时间占用线程 */
    private static final OkHttpClient SUBNET_PROBE_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(400, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(1200, java.util.concurrent.TimeUnit.MILLISECONDS)
            .writeTimeout(800, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(2200, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build();

    /**
     * 解析用户输入的网段为待探测的 IPv4 地址列表。
     *
     * <p>支持：</p>
     * <ul>
     *   <li>CIDR：{@code 192.168.2.0/24}（前缀 22~32，最多 1024 个地址）</li>
     *   <li>简写：{@code 192.168.2}、{@code 192.168.2.*}、{@code 192.168.2.x}（按 /24 扫描 1~254）</li>
     *   <li>范围：{@code 192.168.2.1-254}、{@code 192.168.2.1-192.168.2.100}</li>
     *   <li>单个 IP：{@code 192.168.2.30}</li>
     * </ul>
     * 输入非法或超过上限时返回空列表。
     */
    public static List<String> parseSubnetHosts(String input) {
        List<String> hosts = new ArrayList<>();
        if (input == null) return hosts;
        String text = input.trim().replace('，', ',').replace('。', '.');
        if (text.isEmpty()) return hosts;
        try {
            // CIDR
            if (text.contains("/")) {
                String[] parts = text.split("/");
                if (parts.length != 2) return hosts;
                // 用 long 存 32 位地址：192.x 等首段 >= 128 的地址按有符号 int 会变成负数
                long ip = parseIpv4Number(parts[0]);
                int prefix;
                try {
                    prefix = Integer.parseInt(parts[1].trim());
                } catch (Exception e) {
                    return hosts;
                }
                if (ip < 0 || prefix < 16 || prefix > 32) return hosts;
                int hostBits = 32 - prefix;
                long count = hostBits == 0 ? 1 : (1L << hostBits);
                if (count > SUBNET_MAX_HOSTS) return hosts;
                long mask = hostBits == 0 ? 0xFFFFFFFFL : ((0xFFFFFFFFL << hostBits) & 0xFFFFFFFFL);
                long network = ip & mask;
                long first = hostBits >= 2 ? network + 1 : network;
                long last = hostBits >= 2 ? (network | (~mask & 0xFFFFFFFFL)) - 1 : network;
                for (long v = first; v <= last; v++) {
                    hosts.add(ipv4ToString(v));
                }
                return hosts;
            }
            // 范围：a.b.c.d-e 或 a.b.c.d-a.b.c.e
            int dash = text.indexOf('-');
            if (dash > 0) {
                String left = text.substring(0, dash).trim();
                String right = text.substring(dash + 1).trim();
                long start = parseIpv4Number(left);
                if (start < 0 || right.isEmpty()) return hosts;
                long end;
                if (right.contains(".")) {
                    end = parseIpv4Number(right);
                } else {
                    int lastOctet = parseIntOrMinusOne(right);
                    if (lastOctet < 0 || lastOctet > 255) return hosts;
                    end = (start & 0xFFFFFF00L) | (lastOctet & 0xFF);
                }
                if (end < 0 || end < start || end - start >= SUBNET_MAX_HOSTS) return hosts;
                for (long v = start; v <= end; v++) hosts.add(ipv4ToString(v));
                return hosts;
            }
            // 简写 192.168.2 / 192.168.2.* / 192.168.2.x
            String shortForm = text;
            String lower = shortForm.toLowerCase();
            if (lower.endsWith(".*") || lower.endsWith(".x")) {
                shortForm = shortForm.substring(0, shortForm.length() - 2);
            }
            String[] octets = shortForm.split("\\.");
            if (octets.length == 3) {
                int a = parseIntOrMinusOne(octets[0]);
                int b = parseIntOrMinusOne(octets[1]);
                int c = parseIntOrMinusOne(octets[2]);
                if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255) return hosts;
                for (int d = 1; d <= 254; d++) {
                    hosts.add(a + "." + b + "." + c + "." + d);
                }
                return hosts;
            }
            // 单个 IP
            long single = parseIpv4Number(text);
            if (single >= 0) hosts.add(ipv4ToString(single));
        } catch (Exception ignored) {
        }
        return hosts;
    }

    /** 解析 IPv4 为 0..4294967295 的无符号数值；非法返回 -1 */
    private static long parseIpv4Number(String s) {
        if (s == null) return -1;
        String[] parts = s.trim().split("\\.");
        if (parts.length != 4) return -1;
        long value = 0;
        for (String p : parts) {
            int n = parseIntOrMinusOne(p);
            if (n < 0 || n > 255) return -1;
            value = (value << 8) | n;
        }
        return value;
    }

    private static int parseIntOrMinusOne(String s) {
        if (s == null) return -1;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 3) return -1;
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String ipv4ToString(long v) {
        return ((v >> 24) & 0xFF) + "." + ((v >> 16) & 0xFF) + "."
                + ((v >> 8) & 0xFF) + "." + (v & 0xFF);
    }

    /**
     * 按网段搜索 ONVIF 设备（HTTP 探测 /onvif/device_service）。
     *
     * <p>WS-Discovery 组播只能发现同一广播域内的设备；跨网段/组播被拦截时，
     * 用这里逐个地址发 GetSystemDateAndTime（ONVIF 标准里无需认证的操作）判断是不是
     * ONVIF 设备，匿名允许时再取 GetDeviceInformation 补全厂商型号。</p>
     *
     * @param subnetText 用户输入的网段（格式见 {@link #parseSubnetHosts(String)}）
     * @param listener   每发现一台设备实时回调（子线程）
     * @return 发现的设备列表；输入非法时返回空列表
     */
    public static List<OnvifDevice> discoverDevicesBySubnet(String subnetText,
                                                            DeviceDiscoveryListener listener) {
        List<OnvifDevice> devices = java.util.Collections.synchronizedList(new ArrayList<>());
        List<String> hosts = parseSubnetHosts(subnetText);
        if (hosts.isEmpty()) return devices;

        int threadCount = Math.min(48, Math.max(8, hosts.size()));
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(threadCount);
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(hosts.size());
        for (String host : hosts) {
            pool.execute(() -> {
                try {
                    probeHostForOnvif(host, devices, listener);
                } finally {
                    latch.countDown();
                }
            });
        }
        pool.shutdown();
        try {
            latch.await(90, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.shutdownNow();
        Log.d(TAG, "网段搜索完成 " + subnetText + "，找到 " + devices.size() + " 个设备");
        return devices;
    }

    /** 对单个地址依次尝试常见端口，命中 ONVIF 服务就登记（同一地址只算一台） */
    private static void probeHostForOnvif(String ip, List<OnvifDevice> devices,
                                          DeviceDiscoveryListener listener) {
        for (int port : SUBNET_SCAN_PORTS) {
            try {
                String url = "http://" + ip + ":" + port + "/onvif/device_service";
                String envelope = buildSoapEnvelope(
                        "<soap:Body><tds:GetSystemDateAndTime/></soap:Body>", null, null);
                Request request = new Request.Builder()
                        .url(url)
                        .post(RequestBody.create(envelope, SOAP_MEDIA_TYPE))
                        .build();
                try (Response response = SUBNET_PROBE_CLIENT.newCall(request).execute()) {
                    int code = response.code();
                    String body = response.body() != null ? response.body().string() : "";
                    boolean onvif = code == 200 && (body.contains("GetSystemDateAndTimeResponse")
                            || body.contains("SystemDateAndTime") || body.contains("Envelope"));
                    boolean needAuth = code == 401 && response.header("WWW-Authenticate") != null;
                    if (!onvif && !needAuth) continue;

                    OnvifDevice device = new OnvifDevice();
                    device.setIpAddress(ip);
                    device.setPort(port);
                    device.setName(ip);
                    device.setUuid("subnet-" + ip + ":" + port);
                    if (onvif) {
                        enrichDeviceFromOnvif(ip, port, device);
                    }
                    addOrMergeDevice(devices, device, listener);
                    return;
                }
            } catch (Exception ignored) {
                // 该端口不通，继续试下一个
            }
        }
    }

    /** 匿名允许时取 GetDeviceInformation 补全厂商/型号/品牌 */
    private static void enrichDeviceFromOnvif(String ip, int port, OnvifDevice device) {
        try {
            String url = "http://" + ip + ":" + port + "/onvif/device_service";
            String envelope = buildSoapEnvelope(
                    "<soap:Body><tds:GetDeviceInformation/></soap:Body>", null, null);
            Request request = new Request.Builder()
                    .url(url)
                    .post(RequestBody.create(envelope, SOAP_MEDIA_TYPE))
                    .build();
            try (Response response = SUBNET_PROBE_CLIENT.newCall(request).execute()) {
                if (response.code() != 200 || response.body() == null) return;
                String body = response.body().string();
                if (!body.contains("GetDeviceInformationResponse")) return;
                parseDeviceInformation(body, device);
                String manufacturer = device.getManufacturer();
                String model = device.getModel();
                if (!isEmpty(manufacturer) || !isEmpty(model)) {
                    device.setName(!isEmpty(model) ? model : manufacturer);
                    device.setBrand(detectBrand(manufacturer, model));
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ========== 设备信息 ==========
    public static String getDeviceInformation(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:GetDeviceInformation/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取设备信息失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static void parseDeviceInformation(String response, OnvifDevice device) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            NodeList manufacturerList = doc.getElementsByTagNameNS(NS_DEVICE, "Manufacturer");
            if (manufacturerList.getLength() > 0) {
                device.setManufacturer(manufacturerList.item(0).getTextContent());
            }

            NodeList modelList = doc.getElementsByTagNameNS(NS_DEVICE, "Model");
            if (modelList.getLength() > 0) {
                device.setModel(modelList.item(0).getTextContent());
            }

            NodeList firmwareList = doc.getElementsByTagNameNS(NS_DEVICE, "FirmwareVersion");
            if (firmwareList.getLength() > 0) {
                device.setFirmwareVersion(firmwareList.item(0).getTextContent());
            }

            NodeList serialList = doc.getElementsByTagNameNS(NS_DEVICE, "SerialNumber");
            if (serialList.getLength() > 0) {
                device.setSerialNumber(serialList.item(0).getTextContent());
            }

            NodeList hardwareList = doc.getElementsByTagNameNS(NS_DEVICE, "HardwareId");
            if (hardwareList.getLength() > 0) {
                device.setHardware(hardwareList.item(0).getTextContent());
            }
        } catch (Exception e) {
            Log.e(TAG, "解析设备信息失败: " + e.getMessage(), e);
        }
    }

    /**
     * 解析设备信息响应并返回字符串（兼容旧代码）
     *
     * @param response SOAP响应字符串
     * @return 格式化的设备信息字符串
     */
    public static String parseDeviceInformation(String response) {
        if (response == null) return "获取失败";
        try {
            OnvifDevice device = new OnvifDevice();
            parseDeviceInformation(response, device);
            StringBuilder sb = new StringBuilder();
            if (device.getManufacturer() != null) sb.append("制造商: ").append(device.getManufacturer()).append("\n");
            if (device.getModel() != null) sb.append("型号: ").append(device.getModel()).append("\n");
            if (device.getFirmwareVersion() != null) sb.append("固件版本: ").append(device.getFirmwareVersion()).append("\n");
            if (device.getSerialNumber() != null) sb.append("序列号: ").append(device.getSerialNumber()).append("\n");
            if (device.getHardware() != null) sb.append("硬件ID: ").append(device.getHardware()).append("\n");
            return sb.length() > 0 ? sb.toString() : "解析失败";
        } catch (Exception e) {
            return "解析失败: " + e.getMessage();
        }
    }

    // ========== Profiles和流 ==========
    public static String getProfiles(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><trt:GetProfiles/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取Profiles失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static List<String> parseProfileTokens(String response) {
        List<String> tokens = new ArrayList<>();
        if (response == null) return tokens;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            // ONVIF标准: token是<trt:Profiles>元素的属性
            // 例如: <trt:Profiles token="Profile_1">
            NodeList profileList = doc.getElementsByTagNameNS(NS_MEDIA, "Profiles");
            if (profileList.getLength() == 0) {
                profileList = doc.getElementsByTagName("trt:Profiles");
            }
            if (profileList.getLength() == 0) {
                profileList = doc.getElementsByTagName("Profiles");
            }

            for (int i = 0; i < profileList.getLength(); i++) {
                Element profile = (Element) profileList.item(i);
                String token = profile.getAttribute("token");
                if (token != null && !token.isEmpty()) {
                    tokens.add(token);
                }
            }

            // 回退：如果上面没找到，尝试查找<tt:token>子元素（部分品牌兼容）
            if (tokens.isEmpty()) {
                NodeList tokenList = doc.getElementsByTagNameNS(NS_SCHEMA, "token");
                for (int i = 0; i < tokenList.getLength(); i++) {
                    String t = tokenList.item(i).getTextContent();
                    if (t != null && !t.isEmpty()) tokens.add(t);
                }
            }

            Log.d(TAG, "解析到 " + tokens.size() + " 个Profile Token");
        } catch (Exception e) {
            Log.e(TAG, "解析Profile Tokens失败: " + e.getMessage(), e);
        }
        return tokens;
    }

    public static String getStreamUri(String serviceUrl, String profileToken, String username, String password) {
        try {
            String soapBody = "<soap:Body>" +
                "<trt:GetStreamUri>" +
                "<trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup>" +
                "<trt:ProfileToken>" + escapeXml(profileToken) + "</trt:ProfileToken>" +
                "</trt:GetStreamUri>" +
                "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取流URI失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static String parseStreamUri(String response) {
        if (response == null) return null;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            // ONVIF标准响应: <trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>rtsp://...</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse>
            // Uri元素命名空间是 http://www.onvif.org/ver10/schema (NS_SCHEMA)
            NodeList uriList = doc.getElementsByTagNameNS(NS_SCHEMA, "Uri");
            if (uriList.getLength() == 0) {
                uriList = doc.getElementsByTagName("tt:Uri");
            }
            if (uriList.getLength() == 0) {
                uriList = doc.getElementsByTagName("Uri");
            }
            if (uriList.getLength() > 0) {
                return uriList.item(0).getTextContent().trim();
            }
        } catch (Exception e) {
            Log.e(TAG, "解析流URI失败: " + e.getMessage(), e);
        }
        return null;
    }

    // ========== 时间同步 ==========
    public static String getSystemDateAndTime(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:GetSystemDateAndTime/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取系统日期时间失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static String setSystemDateAndTime(String serviceUrl, String username, String password, String utcDateTime) {
        try {
            // 时区回填设备当前设置，避免硬编码 CST-8 覆盖非东八区的设备；
            // 读取失败时才回退 CST-8
            String tz = "CST-8";
            try {
                String current = getSystemDateAndTime(serviceUrl, username, password);
                if (current != null) {
                    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                    factory.setNamespaceAware(true);
                    Document doc = factory.newDocumentBuilder().parse(
                            new InputSource(new ByteArrayInputStream(current.getBytes(StandardCharsets.UTF_8))));
                    NodeList tzNodes = doc.getElementsByTagNameNS(NS_SCHEMA, "TZ");
                    if (tzNodes.getLength() == 0) tzNodes = doc.getElementsByTagName("TZ");
                    if (tzNodes.getLength() > 0) {
                        String deviceTz = tzNodes.item(0).getTextContent();
                        if (deviceTz != null && !deviceTz.trim().isEmpty()) {
                            tz = deviceTz.trim();
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "读取设备时区失败，使用默认 CST-8: " + e.getMessage());
            }

            // 解析UTC时间字符串 (格式: 2024-01-15T10:30:00Z)
            String[] parts = utcDateTime.replace("Z", "").split("T");
            String[] dateParts = parts[0].split("-");
            String[] timeParts = parts[1].split(":");

            String soapBody = "<soap:Body>" +
                "<tds:SetSystemDateAndTime>" +
                "<tds:DateTimeType>Manual</tds:DateTimeType>" +
                "<tds:DaylightSavings>false</tds:DaylightSavings>" +
                "<tds:TimeZone><tt:TZ>" + escapeXml(tz) + "</tt:TZ></tds:TimeZone>" +
                "<tds:UTCDateTime>" +
                "<tt:Time><tt:Hour>" + timeParts[0] + "</tt:Hour><tt:Minute>" + timeParts[1] + "</tt:Minute><tt:Second>" + timeParts[2] + "</tt:Second></tt:Time>" +
                "<tt:Date><tt:Year>" + dateParts[0] + "</tt:Year><tt:Month>" + dateParts[1] + "</tt:Month><tt:Day>" + dateParts[2] + "</tt:Day></tt:Date>" +
                "</tds:UTCDateTime>" +
                "</tds:SetSystemDateAndTime>" +
                "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置系统日期时间失败: " + e.getMessage(), e);
            return null;
        }
    }

    // ========== 设备友好名称（通道名） ==========

    /**
     * 获取设备友好名称（GetUserFriendlyName）
     *
     * 获取ONVIF设备的友好名称（设备名），许多NVR将此名称显示为通道名称。
     * 这是设备服务操作，发送到 device_service 地址。
     *
     * @param serviceUrl 设备服务地址（如 http://ip:port/onvif/device_service）
     * @param username 用户名
     * @param password 密码
     * @return SOAP响应XML，失败返回null
     */
    public static String getUserFriendlyName(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:GetUserFriendlyName/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取设备友好名称失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 解析GetUserFriendlyName响应，提取友好名称
     *
     * @param response GetUserFriendlyName的SOAP响应
     * @return 友好名称，解析失败返回null
     */
    public static String parseUserFriendlyName(String response) {
        if (response == null || response.isEmpty()) return null;
        try {
            // 匹配 <tds:FriendlyName>xxx</tds:FriendlyName> 或 < FriendlyName>xxx</FriendlyName>
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                    "<[^:]*:?FriendlyName[^>]*>([^<]*)</[^:]*:?FriendlyName[^>]*>",
                    java.util.regex.Pattern.DOTALL);
            java.util.regex.Matcher matcher = pattern.matcher(response);
            if (matcher.find()) {
                String name = matcher.group(1).trim();
                return name.isEmpty() ? null : name;
            }
        } catch (Exception e) {
            Log.e(TAG, "解析设备友好名称失败: " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * 设置设备友好名称（SetUserFriendlyName）
     *
     * 修改ONVIF设备的友好名称（设备名），许多NVR将此名称显示为通道名称。
     * 这是设备服务操作，发送到 device_service 地址。
     * 部分设备不支持此操作，会返回SOAP Fault。
     *
     * @param serviceUrl 设备服务地址（如 http://ip:port/onvif/device_service）
     * @param username 用户名
     * @param password 密码
     * @param friendlyName 新的友好名称
     * @return SOAP响应XML，失败返回null
     */
    public static String setUserFriendlyName(String serviceUrl, String username, String password,
                                              String friendlyName) {
        try {
            String soapBody = "<soap:Body>" +
                "<tds:SetUserFriendlyName>" +
                "<tds:FriendlyName>" + escapeXml(friendlyName) + "</tds:FriendlyName>" +
                "</tds:SetUserFriendlyName>" +
                "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置设备友好名称失败: " + e.getMessage(), e);
            return null;
        }
    }

    // ========== 网络配置 ==========
    public static String getNetworkInterfaces(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:GetNetworkInterfaces/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取网络接口失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 解析网络接口响应，提取接口Token列表
     *
     * @param response GetNetworkInterfaces的SOAP响应
     * @return 接口Token列表，失败返回空列表
     */
    public static List<String> parseNetworkInterfaceTokens(String response) {
        List<String> tokens = new ArrayList<>();
        if (response == null) return tokens;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            // 查找NetworkInterfaces节点
            NodeList ifaceList = doc.getElementsByTagNameNS(NS_DEVICE, "NetworkInterfaces");
            if (ifaceList.getLength() == 0) {
                ifaceList = doc.getElementsByTagName("tds:NetworkInterfaces");
            }
            if (ifaceList.getLength() == 0) {
                ifaceList = doc.getElementsByTagName("NetworkInterfaces");
            }

            for (int i = 0; i < ifaceList.getLength(); i++) {
                Element iface = (Element) ifaceList.item(i);
                String token = iface.getAttribute("token");
                if (token != null && !token.isEmpty()) {
                    tokens.add(token);
                }
            }

            Log.d(TAG, "解析到 " + tokens.size() + " 个网络接口Token");
        } catch (Exception e) {
            Log.e(TAG, "解析网络接口Token失败: " + e.getMessage(), e);
        }
        return tokens;
    }

    /**
     * 将子网掩码转换为前缀长度
     * 例如 255.255.255.0 -> 24
     */
    private static int subnetMaskToPrefixLength(String subnetMask) {
        if (subnetMask == null || subnetMask.isEmpty()) return 24;
        try {
            String[] parts = subnetMask.split("\\.");
            if (parts.length != 4) return 24;
            int bits = 0;
            for (String part : parts) {
                int octet = Integer.parseInt(part);
                // 计算每个字节中1的位数
                bits += Integer.bitCount(octet);
            }
            return bits;
        } catch (NumberFormatException e) {
            Log.w(TAG, "子网掩码格式错误: " + subnetMask + "，使用默认值24");
            return 24;
        }
    }

    public static String setNetworkInterfaces(String serviceUrl, String username, String password,
                                              String interfaceToken, String ipAddress,
                                              String subnetMask, String gateway) {
        try {
            int prefixLength = subnetMaskToPrefixLength(subnetMask);
            // 注意：SetNetworkInterfaces 的 NetworkInterface(tt:NetworkInterfaceSetConfiguration)
            // 只接受 Link/MTU/IPv4/Extension 子元素，没有 Enabled——多发会被严格校验的设备判为非法参数
            String soapBody = "<soap:Body>" +
                "<tds:SetNetworkInterfaces>" +
                "<tds:InterfaceToken>" + interfaceToken + "</tds:InterfaceToken>" +
                "<tds:NetworkInterface>" +
                "<tt:IPv4>" +
                "<tt:Enabled>true</tt:Enabled>" +
                "<tt:Manual>" +
                "<tt:Address>" + ipAddress + "</tt:Address>" +
                "<tt:PrefixLength>" + prefixLength + "</tt:PrefixLength>" +
                "</tt:Manual>" +
                "<tt:DHCP>false</tt:DHCP>" +
                "</tt:IPv4>" +
                "</tds:NetworkInterface>" +
                "</tds:SetNetworkInterfaces>" +
                "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置网络接口失败: " + e.getMessage(), e);
            return null;
        }
    }

    // ========== 视频配置 ==========
    public static String getVideoEncoderConfiguration(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><trt:GetVideoEncoderConfigurations/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取视频编码配置失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 获取视频编码配置（兼容旧代码）
     */
    public static String getVideoEncoderConfiguration(String serviceUrl, String profileToken, String username, String password) {
        // 忽略profileToken，获取所有配置
        return getVideoEncoderConfiguration(serviceUrl, username, password);
    }

    public static String setVideoEncoderConfiguration(String serviceUrl, String username, String password,
                                                      String configToken, int width, int height,
                                                      int bitrate, int fps, String encoding) {
        // 先读取设备上的当前完整配置，只改编码/分辨率/帧率/码率，
        // 避免只发部分字段被设备判为 ter:ConfigModify。
        VideoEncoderConfig current = null;
        try {
            List<VideoEncoderConfig> configs = parseVideoEncoderConfigurations(
                    getVideoEncoderConfiguration(serviceUrl, username, password));
            for (VideoEncoderConfig c : configs) {
                if (configToken != null && configToken.equals(c.token)) {
                    current = c;
                    break;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "读取当前视频编码配置失败，使用默认字段: " + e.getMessage());
        }
        if (current == null) {
            current = new VideoEncoderConfig();
            current.token = configToken == null ? "" : configToken;
            current.name = "VideoEncoder";
        }
        if (encoding != null && !encoding.isEmpty()) current.encoding = encoding;
        if (width > 0) current.width = width;
        if (height > 0) current.height = height;
        if (fps > 0) current.frameRateLimit = fps;
        if (bitrate > 0) current.bitrateLimit = bitrate;
        return setVideoEncoderConfiguration(serviceUrl, username, password, current);
    }

    /**
     * 设置视频编码配置（兼容旧代码 - OnvifActivity版本，6参数）
     */
    public static String setVideoEncoderConfiguration(String serviceUrl, String username, String password,
                                                      String encoding, String resolution, String profileToken) {
        // 解析分辨率
        int width = 1920, height = 1080;
        if (resolution != null && resolution.contains("x")) {
            String[] parts = resolution.split("x");
            try {
                width = Integer.parseInt(parts[0].trim());
                height = Integer.parseInt(parts[1].trim());
            } catch (Exception ignored) {}
        }
        return setVideoEncoderConfiguration(serviceUrl, username, password, profileToken, width, height, 4096, 25, encoding);
    }

    /**
     * 设置视频编码配置（兼容旧代码 - OnvifVideoConfigActivity版本，7参数）
     */
    public static String setVideoEncoderConfiguration(String serviceUrl, String username, String password,
                                                      String encoding, String widthStr, String heightStr, String profileToken) {
        // 解析分辨率
        int width = 1920, height = 1080;
        try {
            width = Integer.parseInt(widthStr);
            height = Integer.parseInt(heightStr);
        } catch (Exception ignored) {}
        return setVideoEncoderConfiguration(serviceUrl, username, password, profileToken, width, height, 4096, 25, encoding);
    }

    // ========== 视频配置（完整字段读写） ==========

    /**
     * 视频编码配置的完整字段。
     *
     * <p>ONVIF 的 SetVideoEncoderConfiguration 要求提交完整的 VideoEncoderConfiguration，
     * 只发 Encoding/Resolution 会被不少设备判为 ter:ConfigModify。
     * 修改时用当前配置填充这个对象，只改用户选的字段，其余原样保留。</p>
     */
    public static final class VideoEncoderConfig {
        public String token = "";
        public String name = "";
        public int useCount = 1;
        public String encoding = "H264";
        public int width = 1920;
        public int height = 1080;
        public int quality = 50;
        public int frameRateLimit = 25;
        public int encodingInterval = 1;
        public int bitrateLimit = 4096;
        public int govLength = 40;
        public String h264Profile = "Main";
        public String multicastAddress = "";
        public int multicastPort = 0;
        public int multicastTtl = 0;
        public boolean multicastAutoStart = false;
        public String sessionTimeout = "PT00H12M00S";
    }

    /** 解析 GetVideoEncoderConfigurations 响应 */
    public static List<VideoEncoderConfig> parseVideoEncoderConfigurations(String response) {
        List<VideoEncoderConfig> result = new ArrayList<>();
        if (response == null || response.isEmpty()) return result;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            NodeList nodes = doc.getElementsByTagNameNS("*", "Configurations");
            for (int i = 0; i < nodes.getLength(); i++) {
                org.w3c.dom.Element node = (org.w3c.dom.Element) nodes.item(i);
                VideoEncoderConfig cfg = new VideoEncoderConfig();
                cfg.token = node.getAttribute("token");
                cfg.name = firstText(node, "Name");
                cfg.useCount = firstInt(node, "UseCount", 1);
                cfg.encoding = firstText(node, "Encoding");
                if (cfg.encoding.isEmpty()) cfg.encoding = "H264";
                cfg.width = firstInt(node, "Width", 0);
                cfg.height = firstInt(node, "Height", 0);
                cfg.quality = firstInt(node, "Quality", 50);
                cfg.frameRateLimit = firstInt(node, "FrameRateLimit", 25);
                cfg.encodingInterval = firstInt(node, "EncodingInterval", 1);
                cfg.bitrateLimit = firstInt(node, "BitrateLimit", 0);
                // 有的设备（如 ONVIF_ICAMERA MCF40）会带一个 MPEG4 占位段（GovLength=0）排在
                // H264/H265 前面，直接取第一个 GovLength 会拿到 0；优先从编码段里取
                int gov = codecGovLength(node);
                cfg.govLength = gov > 0 ? gov : firstInt(node, "GovLength", 40);
                cfg.h264Profile = firstText(node, "H264Profile");
                if (cfg.h264Profile.isEmpty()) cfg.h264Profile = firstText(node, "H265Profile");
                cfg.multicastAddress = firstText(node, "IPv4Address");
                cfg.multicastPort = firstInt(node, "Port", 0);
                cfg.multicastTtl = firstInt(node, "TTL", 0);
                cfg.multicastAutoStart = "true".equalsIgnoreCase(firstText(node, "AutoStart"));
                cfg.sessionTimeout = firstText(node, "SessionTimeout");
                if (!cfg.token.isEmpty()) result.add(cfg);
            }
        } catch (Exception e) {
            Log.w(TAG, "解析视频编码配置失败: " + e.getMessage());
        }
        return result;
    }

    private static String firstText(org.w3c.dom.Node parent, String localName) {
        if (!(parent instanceof org.w3c.dom.Element)) return "";
        NodeList list = ((org.w3c.dom.Element) parent).getElementsByTagNameNS("*", localName);
        if (list.getLength() == 0) return "";
        String text = list.item(0).getTextContent();
        return text == null ? "" : text.trim();
    }

    private static int firstInt(org.w3c.dom.Node parent, String localName, int def) {
        String text = firstText(parent, localName);
        if (text.isEmpty()) return def;
        try {
            return (int) Double.parseDouble(text);
        } catch (Exception e) {
            return def;
        }
    }

    /** 从 H264 / H265 子元素里取 GovLength（避开 MPEG4 段里的同名占位元素） */
    private static int codecGovLength(org.w3c.dom.Element encoderConfig) {
        for (String codec : new String[]{"H264", "H265"}) {
            NodeList nodes = encoderConfig.getElementsByTagNameNS("*", codec);
            if (nodes.getLength() > 0) {
                int gov = firstInt(nodes.item(0), "GovLength", 0);
                if (gov > 0) return gov;
            }
        }
        return 0;
    }

    /** 用完整字段提交视频编码配置（只改调用方设置过的字段，其余按当前配置原样发送） */
    public static String setVideoEncoderConfiguration(String serviceUrl, String username, String password,
                                                      VideoEncoderConfig config) {
        if (config == null || config.token == null || config.token.isEmpty()) {
            lastErrorMessage = "缺少视频编码配置 Token";
            return null;
        }
        try {
            String cfg = buildEncoderConfigurationXml(config);
            String soapBody = "<soap:Body><trt:SetVideoEncoderConfiguration>" + cfg
                    + "</trt:SetVideoEncoderConfiguration></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password),
                    envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置视频编码配置失败: " + e.getMessage(), e);
            return null;
        }
    }

    /** 按 ONVIF schema 生成完整的 trt:Configuration 节点 */
    static String buildEncoderConfigurationXml(VideoEncoderConfig config) {
        String encoding = (config.encoding == null || config.encoding.isEmpty())
                ? "H264" : config.encoding.toUpperCase();
        int width = config.width > 0 ? config.width : 1920;
        int height = config.height > 0 ? config.height : 1080;
        int quality = config.quality > 0 ? config.quality : 50;
        int fps = config.frameRateLimit > 0 ? config.frameRateLimit : 25;
        int interval = config.encodingInterval > 0 ? config.encodingInterval : 1;
        int bitrate = config.bitrateLimit > 0 ? config.bitrateLimit : 2000;
        int govLength = config.govLength > 0 ? config.govLength : 40;

        StringBuilder cfg = new StringBuilder();
        cfg.append("<trt:Configuration token=\"").append(escapeXml(config.token)).append("\">");
        cfg.append("<tt:Name>")
                .append(escapeXml(config.name == null || config.name.isEmpty() ? "VideoEncoder" : config.name))
                .append("</tt:Name>");
        cfg.append("<tt:UseCount>").append(Math.max(0, config.useCount)).append("</tt:UseCount>");
        cfg.append("<tt:Encoding>").append(encoding).append("</tt:Encoding>");
        cfg.append("<tt:Resolution><tt:Width>").append(width)
                .append("</tt:Width><tt:Height>").append(height)
                .append("</tt:Height></tt:Resolution>");
        cfg.append("<tt:Quality>").append(quality).append("</tt:Quality>");
        cfg.append("<tt:RateControl>")
                .append("<tt:FrameRateLimit>").append(fps).append("</tt:FrameRateLimit>")
                .append("<tt:EncodingInterval>").append(interval).append("</tt:EncodingInterval>")
                .append("<tt:BitrateLimit>").append(bitrate).append("</tt:BitrateLimit>")
                .append("</tt:RateControl>");

        if ("H265".equals(encoding) || "H265+".equals(encoding)) {
            cfg.append("<tt:H265><tt:GovLength>").append(govLength).append("</tt:GovLength>")
                    .append("<tt:H265Profile>").append(h265Profile(config.h264Profile))
                    .append("</tt:H265Profile></tt:H265>");
        } else {
            cfg.append("<tt:H264><tt:GovLength>").append(govLength).append("</tt:GovLength>")
                    .append("<tt:H264Profile>").append(h264Profile(config.h264Profile))
                    .append("</tt:H264Profile></tt:H264>");
        }

        if (config.multicastAddress != null && !config.multicastAddress.isEmpty()) {
            cfg.append("<tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>")
                    .append(escapeXml(config.multicastAddress))
                    .append("</tt:IPv4Address></tt:Address>")
                    .append("<tt:Port>").append(Math.max(0, config.multicastPort)).append("</tt:Port>")
                    .append("<tt:TTL>").append(Math.max(0, config.multicastTtl)).append("</tt:TTL>")
                    .append("<tt:AutoStart>").append(config.multicastAutoStart).append("</tt:AutoStart>")
                    .append("</tt:Multicast>");
        }
        if (config.sessionTimeout != null && !config.sessionTimeout.isEmpty()) {
            cfg.append("<tt:SessionTimeout>").append(escapeXml(config.sessionTimeout))
                    .append("</tt:SessionTimeout>");
        }
        cfg.append("</trt:Configuration>");
        return cfg.toString();
    }

    private static String h264Profile(String value) {
        if (value == null) return "Main";
        String lower = value.toLowerCase();
        if (lower.equals("baseline") || lower.equals("main") || lower.equals("high")
                || lower.equals("extended")) {
            return value.substring(0, 1).toUpperCase() + value.substring(1).toLowerCase();
        }
        return "Main";
    }

    private static String h265Profile(String value) {
        if (value == null) return "Main";
        String lower = value.toLowerCase();
        if (lower.equals("main") || lower.equals("main10")) {
            return value.substring(0, 1).toUpperCase() + value.substring(1).toLowerCase();
        }
        return "Main";
    }

    // ========== 系统重启 ==========
    public static String systemReboot(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:SystemReboot/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "系统重启失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 尝试匿名发送 SystemReboot。
     * ONVIF 标准要求该操作具备管理员权限；仅当摄像头主动关闭了 ONVIF 认证时才会成功。
     */
    public static String systemRebootAnonymous(String serviceUrl) {
        try {
            String soapBody = "<soap:Body><tds:SystemReboot/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, null, null);
            return sendSoapRequest(serviceUrl, envelope, null, null);
        } catch (Exception e) {
            Log.e(TAG, "匿名重启失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 判断重启响应是否表示请求已被设备接受。
     * 部分设备在重启前只返回空响应，因此空字符串也视为已发送。
     */
    public static boolean isSystemRebootSuccess(String response) {
        if (response == null) return false;
        String normalized = response.trim();
        if (normalized.isEmpty()) return true;
        return normalized.toLowerCase(java.util.Locale.US)
                .contains("systemrebootresponse");
    }

    // ========== 系统重启（兼容旧代码） ==========
    public static String setRestart(String serviceUrl, String username, String password) {
        return systemReboot(serviceUrl, username, password);
    }

    // ========== 工厂重置（兼容旧代码） ==========
    public static String setFactoryDefault(String serviceUrl, String username, String password) {
        // 标准ONVIF没有工厂重置，返回null
        return null;
    }

    // ========== 品牌检测（兼容旧代码） ==========
    public static String detectBrand(String manufacturer, String model) {
        if (manufacturer == null) return "未知品牌";
        String lower = manufacturer.toLowerCase();
        if (lower.contains("hikvision") || lower.contains("海康")) return "海康威视";
        if (lower.contains("dahua") || lower.contains("大华")) return "大华";
        if (lower.contains("tp-link")) return "TP-Link";
        if (lower.contains("uniview") || lower.contains("宇视")) return "宇视";
        return manufacturer;
    }

    // ========== RTSP URL处理（兼容旧代码） ==========
    public static String processRtspUrl(String rtspUrl, String password) {
        return processRtspUrl(rtspUrl, "admin", password);
    }

    /**
     * 在 RTSP URL 缺少认证信息时，使用当前 ONVIF 用户名和密码补齐。
     * 不覆盖设备已经返回的认证信息。
     */
    public static String processRtspUrl(String rtspUrl, String username, String password) {
        if (rtspUrl == null || password == null || password.isEmpty()) {
            return rtspUrl;
        }
        try {
            java.net.URI uri = java.net.URI.create(rtspUrl);
            if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) {
                return rtspUrl;
            }
        } catch (Exception ignored) {
            // URI 解析失败时继续使用字符串替换
        }

        String user = (username == null || username.isEmpty()) ? "admin" : username;
        String encodedUser = encodeUserInfo(user);
        String encodedPassword = encodeUserInfo(password);
        int schemeEnd = rtspUrl.indexOf("://");
        if (schemeEnd < 0) {
            return rtspUrl;
        }
        return rtspUrl.substring(0, schemeEnd + 3)
                + encodedUser + ":" + encodedPassword + "@"
                + rtspUrl.substring(schemeEnd + 3);
    }

    private static String encodeUserInfo(String value) {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return value;
        }
    }

    // ========== 解析方法 ==========

    /**
     * 解析 GetSystemDateAndTime 响应，提取设备时间信息
     *
     * @param response SOAP响应XML
     * @return 格式化的时间字符串，包含UTC时间和本地时间
     */
    public static String parseSystemDateAndTime(String response) {
        if (response == null) return "获取失败";
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            StringBuilder sb = new StringBuilder();

            // 解析时间类型
            String dateTimeType = getXmlNodeText(doc, "DateTimeType");
            if (dateTimeType != null && !dateTimeType.isEmpty()) {
                sb.append("时间类型: ").append(dateTimeType).append("\n");
            }

            // 解析夏令时
            String daylightSavings = getXmlNodeText(doc, "DaylightSavings");
            if (daylightSavings != null && !daylightSavings.isEmpty()) {
                sb.append("夏令时: ").append("true".equalsIgnoreCase(daylightSavings) ? "开启" : "关闭").append("\n");
            }

            // 解析时区
            String tz = getXmlNodeText(doc, "TZ");
            if (tz != null && !tz.isEmpty()) {
                sb.append("时区: ").append(tz).append("\n");
            }

            // 解析UTC时间
            String utcTime = extractDateTime(doc, "UTCDateTime");
            if (utcTime != null) {
                sb.append("UTC时间: ").append(utcTime).append("\n");
            }

            // 解析本地时间
            String localTime = extractDateTime(doc, "LocalDateTime");
            if (localTime != null) {
                sb.append("本地时间: ").append(localTime).append("\n");
            }

            return sb.length() > 0 ? sb.toString() : "解析失败：未找到时间信息";
        } catch (Exception e) {
            Log.e(TAG, "解析系统时间失败: " + e.getMessage(), e);
            return "解析失败: " + e.getMessage();
        }
    }

    /**
     * 从XML文档中提取日期时间
     */
    private static String extractDateTime(Document doc, String parentTag) {
        try {
            NodeList parentList = doc.getElementsByTagNameNS(NS_SCHEMA, parentTag);
            if (parentList.getLength() == 0) {
                parentList = doc.getElementsByTagName("tt:" + parentTag);
            }
            if (parentList.getLength() == 0) {
                parentList = doc.getElementsByTagName(parentTag);
            }
            if (parentList.getLength() == 0) return null;

            Element parent = (Element) parentList.item(0);

            String year = getChildText(parent, "Year");
            String month = getChildText(parent, "Month");
            String day = getChildText(parent, "Day");
            String hour = getChildText(parent, "Hour");
            String minute = getChildText(parent, "Minute");
            String second = getChildText(parent, "Second");

            if (year != null && month != null && day != null) {
                String dateStr = year + "-" + padZero(month) + "-" + padZero(day);
                if (hour != null && minute != null) {
                    dateStr += " " + padZero(hour) + ":" + padZero(minute);
                    if (second != null) {
                        dateStr += ":" + padZero(second);
                    }
                }
                return dateStr;
            }
        } catch (Exception e) {
            Log.w(TAG, "提取" + parentTag + "失败: " + e.getMessage());
        }
        return null;
    }

    /**
     * 获取子元素的文本内容
     */
    private static String getChildText(Element parent, String tagName) {
        NodeList list = parent.getElementsByTagNameNS(NS_SCHEMA, tagName);
        if (list.getLength() == 0) {
            list = parent.getElementsByTagName("tt:" + tagName);
        }
        if (list.getLength() == 0) {
            list = parent.getElementsByTagName(tagName);
        }
        if (list.getLength() > 0) {
            return list.item(0).getTextContent();
        }
        return null;
    }

    /**
     * 从Document中获取指定标签的文本内容
     */
    private static String getXmlNodeText(Document doc, String tagName) {
        NodeList list = doc.getElementsByTagNameNS(NS_SCHEMA, tagName);
        if (list.getLength() == 0) {
            list = doc.getElementsByTagName("tt:" + tagName);
        }
        if (list.getLength() == 0) {
            list = doc.getElementsByTagName(tagName);
        }
        if (list.getLength() > 0) {
            return list.item(0).getTextContent();
        }
        return null;
    }

    private static String padZero(String value) {
        if (value == null) return "00";
        try {
            int num = Integer.parseInt(value);
            return String.format("%02d", num);
        } catch (NumberFormatException e) {
            return value;
        }
    }

    /**
     * 解析SOAP Fault响应，提取错误信息
     *
     * @param response SOAP响应XML
     * @return 错误描述字符串，无错误返回null
     */
    public static String parseSoapFault(String response) {
        if (response == null) return "未知错误";
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            // 检查是否存在实际的Fault元素节点
            NodeList faultNodes = doc.getElementsByTagNameNS("*", "Fault");
            if (faultNodes.getLength() == 0) {
                // 没有实际Fault元素，说明是正常响应
                return null;
            }

            // 尝试多种方式获取Fault信息
            String faultString = getFaultText(doc, "faultstring");
            String faultCode = getFaultText(doc, "faultcode");
            String detail = getFaultText(doc, "detail");

            StringBuilder sb = new StringBuilder();
            if (faultCode != null) {
                sb.append("错误代码: ").append(faultCode);
            }
            if (faultString != null) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("错误信息: ").append(faultString);
            }
            if (detail != null && !detail.isEmpty()) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("详细信息: ").append(detail);
            }

            if (sb.length() > 0) {
                // 常见错误映射
                String result = sb.toString();
                if (result.contains("NotAuthorized") || result.contains("not authorized")) {
                    return "认证失败：用户名或密码错误";
                }
                if (result.contains("Sender")) {
                    return "请求格式错误：" + result;
                }
                return result;
            }

            // 关键词回退
            if (response.contains("NotAuthorized")) return "认证失败";
            if (response.contains("Sender")) return "请求错误";
            return "操作失败";
        } catch (Exception e) {
            Log.w(TAG, "解析SOAP Fault失败: " + e.getMessage());
            // 关键词回退
            if (response.contains("NotAuthorized")) return "认证失败";
            if (response.contains("Sender")) return "请求错误";
            return "操作失败";
        }
    }

    /**
     * 从SOAP Fault中提取指定标签的文本
     */
    private static String getFaultText(Document doc, String tagName) {
        // 尝试带命名空间
        NodeList list = doc.getElementsByTagNameNS("*", tagName);
        if (list.getLength() > 0) {
            return list.item(0).getTextContent();
        }
        // 尝试不带命名空间
        list = doc.getElementsByTagName(tagName);
        if (list.getLength() > 0) {
            return list.item(0).getTextContent();
        }
        return null;
    }

    public static String parseProfilesToString(String response) {
        List<String> tokens = parseProfileTokens(response);
        if (tokens.isEmpty()) return "未找到Profiles";
        StringBuilder sb = new StringBuilder("Profiles:\n");
        for (String token : tokens) {
            sb.append("  - ").append(token).append("\n");
        }
        return sb.toString();
    }

    // ========== 设备能力与服务 ==========
    public static String getCapabilities(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:GetCapabilities>" +
                    "<tds:Category>All</tds:Category>" +
                    "</tds:GetCapabilities></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取设备能力失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static String getServices(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><tds:GetServices>" +
                    "<tds:IncludeCapability>false</tds:IncludeCapability>" +
                    "</tds:GetServices></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取设备服务失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static String getImagingSettings(String serviceUrl, String token, String username, String password) {
        return null;
    }

    public static String parseImagingSettings(String response) {
        return "暂不支持";
    }

    public static String getVideoSources(String serviceUrl, String username, String password) {
        return getVideoSourceConfigurations(serviceUrl, username, password);
    }

    /**
     * 获取视频源配置（GetVideoSourceConfigurations）
     *
     * 返回所有VideoSourceConfiguration，包含通道名称、SourceToken、Bounds等信息。
     */
    public static String getVideoSourceConfigurations(String serviceUrl, String username, String password) {
        try {
            String soapBody = "<soap:Body><trt:GetVideoSourceConfigurations/></soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取视频源配置失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 设置视频源配置（SetVideoSourceConfigurations）
     *
     * 修改摄像头的通道名称等视频源配置。
     *
     * @param serviceUrl 设备服务地址
     * @param username 用户名
     * @param password 密码
     * @param configToken VideoSourceConfiguration的token
     * @param name 新的通道名称
     * @param sourceToken VideoSource的token
     * @param bounds Bounds字符串（如 "0,0,1920,1080"），为null时使用默认值
     */
    public static String setVideoSourceConfigurations(String serviceUrl, String username, String password,
                                                       String configToken, String name,
                                                       String sourceToken, String bounds) {
        try {
            // 解析Bounds
            int x = 0, y = 0, width = 1920, height = 1080;
            if (bounds != null && !bounds.isEmpty()) {
                String[] parts = bounds.split(",");
                try {
                    if (parts.length >= 4) {
                        x = Integer.parseInt(parts[0].trim());
                        y = Integer.parseInt(parts[1].trim());
                        width = Integer.parseInt(parts[2].trim());
                        height = Integer.parseInt(parts[3].trim());
                    }
                } catch (Exception ignored) {}
            }

            // ONVIF Media 标准：请求里的元素名就是 Configurations（tt:VideoSourceConfiguration 类型），
            // 直接带 token 属性，没有额外的 VideoSourceConfiguration 包装层
            String soapBody = "<soap:Body>" +
                "<trt:SetVideoSourceConfigurations>" +
                "<trt:Configurations token=\"" + escapeXml(configToken) + "\">" +
                "<tt:Name>" + escapeXml(name) + "</tt:Name>" +
                "<tt:SourceToken>" + escapeXml(sourceToken) + "</tt:SourceToken>" +
                "<tt:Bounds x=\"" + x + "\" y=\"" + y + "\" width=\"" + width + "\" height=\"" + height + "\"/>" +
                "</trt:Configurations>" +
                "<trt:ForcePersistence>true</trt:ForcePersistence>" +
                "</trt:SetVideoSourceConfigurations>" +
                "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置视频源配置失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 解析VideoSourceConfiguration列表，提取每个配置的token、Name、SourceToken、Bounds
     *
     * <p>ONVIF Media 标准响应里元素名是 {@code Configurations}（类型为
     * tt:VideoSourceConfiguration，可重复出现），例如：
     * {@code <trt:Configurations token="VideoSourceMain"><tt:Name>...</tt:Name>...}。
     * 个别设备会写成 VideoSourceConfiguration，因此两种元素名都认。</p>
     *
     * @return List<String[]> 每个元素为 [token, name, sourceToken, bounds]
     */
    public static List<String[]> parseVideoSourceConfigurations(String response) {
        List<String[]> configs = new ArrayList<>();
        if (response == null || response.isEmpty()) return configs;

        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            Document doc = factory.newDocumentBuilder().parse(new InputSource(
                    new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));

            NodeList nodes = doc.getElementsByTagNameNS("*", "Configurations");
            if (nodes.getLength() == 0) {
                nodes = doc.getElementsByTagNameNS("*", "VideoSourceConfiguration");
            }
            for (int i = 0; i < nodes.getLength(); i++) {
                Element node = (Element) nodes.item(i);
                String token = node.getAttribute("token");
                if (token == null || token.isEmpty()) continue;

                String name = getXmlNodeText(node, "Name");
                String sourceToken = getXmlNodeText(node, "SourceToken");
                String bounds = "";
                NodeList boundsNodes = node.getElementsByTagNameNS("*", "Bounds");
                if (boundsNodes.getLength() > 0) {
                    Element b = (Element) boundsNodes.item(0);
                    bounds = b.getAttribute("x") + "," + b.getAttribute("y") + ","
                            + b.getAttribute("width") + "," + b.getAttribute("height");
                }
                configs.add(new String[]{token, name, sourceToken, bounds});
            }
        } catch (Exception e) {
            Log.e(TAG, "解析VideoSourceConfiguration失败: " + e.getMessage(), e);
        }
        return configs;
    }

    /** 读取节点下第一个指定本地名的元素文本，不存在返回空串 */
    private static String getXmlNodeText(Element parent, String localName) {
        try {
            NodeList list = parent.getElementsByTagNameNS("*", localName);
            if (list.getLength() > 0 && list.item(0).getTextContent() != null) {
                return list.item(0).getTextContent().trim();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    // ==================== OSD 操作 ====================

    /**
     * 获取设备OSD配置列表
     */
    public static String getOSDs(String serviceUrl, String username, String password) {
        try {
            String mediaUrl = resolveMediaServiceUrl(serviceUrl, username, password);
            // 必须带 <soap:Body> 包装，设备严格校验 SOAP 结构（缺了会直接 400）
            String soapBody = "<soap:Body><GetOSDs xmlns=\"http://www.onvif.org/ver10/media/wsdl\"/></soap:Body>";
            String soapEnvelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(mediaUrl, soapEnvelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取OSD配置失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 设置OSD配置（文字内容和位置）
     *
     * @param serviceUrl 设备服务地址
     * @param username 用户名
     * @param password 密码
     * @param osdToken OSD配置token
     * @param videoSourceToken 视频源token
     * @param text OSD文字内容
     * @param positionX 位置X坐标（-1.0到1.0，-1为最左，1为最右）
     * @param positionY 位置Y坐标（-1.0到1.0，-1为最下，1为最上）
     * @param fontSize 字体大小（可选，传null使用默认）
     * @param fontColor 字体颜色（可选，传null使用默认，格式如"white"或"#FFFFFF"）
     */
    public static String setOSD(String serviceUrl, String username, String password,
                                 String osdToken, String videoSourceToken,
                                 String text, float positionX, float positionY,
                                 String fontSize, String fontColor) {
        try {
            String mediaUrl = resolveMediaServiceUrl(serviceUrl, username, password);

            // 按 ONVIF schema：FontSize 是 TextString 的子元素，只能出现一个 TextString；
            // 文字颜色应使用 FontColor(OSDColor)，结构复杂且 UI 未提供输入，这里不再发送，
            // 避免生成 schema 外的非法元素导致设备拒绝整个请求
            StringBuilder textString = new StringBuilder();
            textString.append("<tt:TextString>");
            textString.append("<tt:Type>Plain</tt:Type>");
            textString.append("<tt:PlainText>").append(escapeXml(text)).append("</tt:PlainText>");
            if (fontSize != null && !fontSize.isEmpty()) {
                textString.append("<tt:FontSize>").append(escapeXml(fontSize)).append("</tt:FontSize>");
            }
            textString.append("</tt:TextString>");

            StringBuilder osdXml = new StringBuilder();
            osdXml.append("<soap:Body><trt:SetOSD>");
            osdXml.append("<trt:OSD token=\"").append(escapeXml(osdToken)).append("\">");
            osdXml.append("<tt:VideoSourceConfigurationToken>").append(escapeXml(videoSourceToken)).append("</tt:VideoSourceConfigurationToken>");
            osdXml.append("<tt:Type>Text</tt:Type>");
            osdXml.append("<tt:Position>");
            osdXml.append("<tt:Type>Custom</tt:Type>");
            osdXml.append("<tt:Pos x=\"").append(positionX).append("\" y=\"").append(positionY).append("\"/>");
            osdXml.append("</tt:Position>");
            osdXml.append(textString);
            osdXml.append("</trt:OSD>");
            osdXml.append("</trt:SetOSD></soap:Body>");

            String soapEnvelope = buildSoapEnvelope(osdXml.toString(), username, password);
            return sendSoapRequest(mediaUrl, soapEnvelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置OSD失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 创建OSD配置
     */
    public static String createOSD(String serviceUrl, String username, String password,
                                    String videoSourceToken, String text,
                                    float positionX, float positionY) {
        try {
            String mediaUrl = resolveMediaServiceUrl(serviceUrl, username, password);

            StringBuilder osdXml = new StringBuilder();
            osdXml.append("<soap:Body><trt:CreateOSD>");
            osdXml.append("<trt:OSD>");
            osdXml.append("<tt:VideoSourceConfigurationToken>").append(escapeXml(videoSourceToken)).append("</tt:VideoSourceConfigurationToken>");
            osdXml.append("<tt:Type>Text</tt:Type>");
            osdXml.append("<tt:Position>");
            osdXml.append("<tt:Type>Custom</tt:Type>");
            osdXml.append("<tt:Pos x=\"").append(positionX).append("\" y=\"").append(positionY).append("\"/>");
            osdXml.append("</tt:Position>");
            osdXml.append("<tt:TextString>");
            osdXml.append("<tt:Type>Plain</tt:Type>");
            osdXml.append("<tt:PlainText>").append(escapeXml(text)).append("</tt:PlainText>");
            osdXml.append("</tt:TextString>");
            osdXml.append("</trt:OSD>");
            osdXml.append("</trt:CreateOSD></soap:Body>");

            String soapEnvelope = buildSoapEnvelope(osdXml.toString(), username, password);
            return sendSoapRequest(mediaUrl, soapEnvelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "创建OSD失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 删除OSD配置
     */
    public static String deleteOSD(String serviceUrl, String username, String password, String osdToken) {
        try {
            String mediaUrl = resolveMediaServiceUrl(serviceUrl, username, password);
            String soapBody = "<soap:Body><trt:DeleteOSD>" +
                    "<trt:OSDToken>" + escapeXml(osdToken) + "</trt:OSDToken>" +
                    "</trt:DeleteOSD></soap:Body>";
            String soapEnvelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(mediaUrl, soapEnvelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "删除OSD失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static String getLighting(String serviceUrl, String username, String password) {
        return null;
    }

    public static String parseLighting(String response) {
        return "未实现";
    }

    /** 按 VideoEncoderConfiguration Token 查询编码能力范围（比 ProfileToken 更精确） */
    public static String getVideoEncoderConfigurationOptionsByToken(String serviceUrl, String configToken,
                                                                    String username, String password) {
        try {
            String safeToken = escapeXml(configToken == null ? "" : configToken);
            String soapBody = "<soap:Body>" +
                    "<trt:GetVideoEncoderConfigurationOptions>" +
                    (safeToken.isEmpty() ? "" : "<trt:ConfigurationToken>" + safeToken + "</trt:ConfigurationToken>") +
                    "</trt:GetVideoEncoderConfigurationOptions>" +
                    "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取编码参数范围失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static String getVideoEncoderConfigurationOptions(String serviceUrl, String token, String username, String password) {
        try {
            String safeToken = escapeXml(token == null ? "" : token);
            String soapBody = "<soap:Body>" +
                    "<trt:GetVideoEncoderConfigurationOptions>" +
                    (safeToken.isEmpty() ? "" : "<trt:ProfileToken>" + safeToken + "</trt:ProfileToken>") +
                    "</trt:GetVideoEncoderConfigurationOptions>" +
                    "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(resolveMediaServiceUrl(serviceUrl, username, password), envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "获取编码参数范围失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 解析设备的 Media Service 地址。
     * 优先从 GetCapabilities 返回的 Media/XAddr 获取，失败时回退到路径替换。
     */
    private static String resolveMediaServiceUrl(String serviceUrl, String username, String password) {
        if (serviceUrl == null) return null;
        String cached = MEDIA_SERVICE_URLS.get(serviceUrl);
        if (cached != null) return cached;

        String resolved = null;
        try {
            String capabilities = getCapabilities(serviceUrl, username, password);
            if (capabilities != null) {
                java.util.regex.Matcher mediaMatcher = java.util.regex.Pattern.compile(
                        "<(?:[\\w.-]+:)?Media\\b[^>]*>(.*?)</(?:[\\w.-]+:)?Media>",
                        java.util.regex.Pattern.DOTALL).matcher(capabilities);
                if (mediaMatcher.find()) {
                    java.util.regex.Matcher xaddrMatcher = java.util.regex.Pattern.compile(
                            "<(?:[\\w.-]+:)?XAddr>(.*?)</(?:[\\w.-]+:)?XAddr>",
                            java.util.regex.Pattern.DOTALL).matcher(mediaMatcher.group(1));
                    if (xaddrMatcher.find()) {
                        String candidate = xaddrMatcher.group(1).trim();
                        if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                            resolved = candidate;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "解析Media Service地址失败: " + e.getMessage());
        }

        if (resolved == null || resolved.isEmpty()) {
            // 认证失败或设备不支持 GetCapabilities 时使用路径回退，不缓存，便于下次凭据正确后重试
            return serviceUrl.replace("/device_service", "/media_service");
        }
        MEDIA_SERVICE_URLS.put(serviceUrl, resolved);
        return resolved;
    }

    /**
     * 设置网络配置（兼容旧代码 - 带interfaceToken版本）
     */
    public static String setNetworkConfiguration(String serviceUrl, String username, String password,
                                                  String interfaceToken, String ipAddress,
                                                  String subnetMask, String gateway) {
        return setNetworkInterfaces(serviceUrl, username, password, interfaceToken, ipAddress, subnetMask, gateway);
    }

    /**
     * 设置网络配置（兼容旧代码 - 自动获取接口Token）
     *
     * 注意：此方法会先调用GetNetworkInterfaces获取接口Token，
     * 然后使用第一个可用接口设置网络配置。
     * 建议先调用getNetworkInterfaces + parseNetworkInterfaceTokens获取Token，
     * 再使用setNetworkConfiguration(带interfaceToken版本)。
     */
    public static String setNetworkConfiguration(String serviceUrl, String username, String password,
                                                  boolean useDhcp, String ipAddress,
                                                  String subnetMask, String gateway, String dns) {
        try {
            // 先获取网络接口Token
            String ifaceResponse = getNetworkInterfaces(serviceUrl, username, password);
            List<String> tokens = parseNetworkInterfaceTokens(ifaceResponse);

            String interfaceToken;
            if (!tokens.isEmpty()) {
                interfaceToken = tokens.get(0);
                Log.d(TAG, "使用获取到的接口Token: " + interfaceToken);
            } else {
                // 回退：尝试常见接口名称
                String[] fallbackTokens = {"eth0", "lan0", "wlan0", "eth1", "NetworkInterface"};
                interfaceToken = fallbackTokens[0];
                Log.w(TAG, "未获取到接口Token，尝试使用: " + interfaceToken);
            }

            if (useDhcp) {
                // DHCP模式（NetworkInterface 下没有 Enabled 子元素，见 setNetworkInterfaces 注释）
                String soapBody = "<soap:Body>" +
                    "<tds:SetNetworkInterfaces>" +
                    "<tds:InterfaceToken>" + interfaceToken + "</tds:InterfaceToken>" +
                    "<tds:NetworkInterface>" +
                    "<tt:IPv4>" +
                    "<tt:Enabled>true</tt:Enabled>" +
                    "<tt:DHCP>true</tt:DHCP>" +
                    "</tt:IPv4>" +
                    "</tds:NetworkInterface>" +
                    "</tds:SetNetworkInterfaces>" +
                    "</soap:Body>";
                String envelope = buildSoapEnvelope(soapBody, username, password);
                return sendSoapRequest(serviceUrl, envelope, username, password);
            } else {
                return setNetworkInterfaces(serviceUrl, username, password, interfaceToken, ipAddress, subnetMask, gateway);
            }
        } catch (Exception e) {
            Log.e(TAG, "设置网络配置失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 设置DNS（SetDNS，标准设备服务操作）。
     * 修改网络配置时界面上收集了 DNS 输入，这里真正把它发给设备。
     */
    public static String setDNS(String serviceUrl, String username, String password, String dns) {
        try {
            if (dns == null || dns.trim().isEmpty()) return null;
            String soapBody = "<soap:Body>" +
                "<tds:SetDNS>" +
                "<tds:FromDHCP>false</tds:FromDHCP>" +
                "<tds:DNSManual>" +
                "<tt:Type>IPv4</tt:Type>" +
                "<tt:IPv4Address>" + escapeXml(dns.trim()) + "</tt:IPv4Address>" +
                "</tds:DNSManual>" +
                "</tds:SetDNS>" +
                "</soap:Body>";
            String envelope = buildSoapEnvelope(soapBody, username, password);
            return sendSoapRequest(serviceUrl, envelope, username, password);
        } catch (Exception e) {
            Log.e(TAG, "设置DNS失败: " + e.getMessage(), e);
            return null;
        }
    }

    // ========== 辅助方法 ==========

    /**
     * 构建SOAP Envelope（不含WS-Security头）
     * 认证通过HTTP Basic/Digest头处理
     */
    private static String buildSoapEnvelope(String soapBody, String username, String password) {
        StringBuilder envelope = new StringBuilder();
        envelope.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        envelope.append("<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\"\n");
        envelope.append("    xmlns:tds=\"").append(NS_DEVICE).append("\"\n");
        envelope.append("    xmlns:trt=\"").append(NS_MEDIA).append("\"\n");
        envelope.append("    xmlns:tt=\"").append(NS_SCHEMA).append("\">\n");
        // 注意: soapBody已包含<soap:Body>标签，直接追加
        envelope.append(soapBody).append("\n");
        envelope.append("</soap:Envelope>");

        return envelope.toString();
    }

    /**
     * 构建带WS-Security PasswordDigest认证的SOAP Envelope
     * 用于HTTP Digest认证也失败时的回退方案
     */
    private static String buildEnvelopeWithPasswordDigest(String soapBody, String username, String password) {
        try {
            // 生成随机Nonce
            byte[] nonceBytes = new byte[16];
            new java.security.SecureRandom().nextBytes(nonceBytes);
            String nonce = java.util.Base64.getEncoder().encodeToString(nonceBytes);

            // 生成Created时间戳 (ISO 8601 UTC)
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
            sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            String created = sdf.format(new java.util.Date());

            // 计算PasswordDigest: Base64(SHA1(nonce + created + password))
            byte[] nonceRaw = java.util.Base64.getDecoder().decode(nonce);
            byte[] createdBytes = created.getBytes(StandardCharsets.UTF_8);
            byte[] passwordBytes = password.getBytes(StandardCharsets.UTF_8);
            byte[] combined = new byte[nonceRaw.length + createdBytes.length + passwordBytes.length];
            System.arraycopy(nonceRaw, 0, combined, 0, nonceRaw.length);
            System.arraycopy(createdBytes, 0, combined, nonceRaw.length, createdBytes.length);
            System.arraycopy(passwordBytes, 0, combined, nonceRaw.length + createdBytes.length, passwordBytes.length);
            java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
            String passwordDigest = java.util.Base64.getEncoder().encodeToString(sha1.digest(combined));

            StringBuilder envelope = new StringBuilder();
            envelope.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            envelope.append("<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\"\n");
            envelope.append("    xmlns:tds=\"").append(NS_DEVICE).append("\"\n");
            envelope.append("    xmlns:trt=\"").append(NS_MEDIA).append("\"\n");
            envelope.append("    xmlns:tt=\"").append(NS_SCHEMA).append("\">\n");
            envelope.append("  <soap:Header>\n");
            envelope.append("    <Security xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\"\n");
            envelope.append("        xmlns:wsu=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">\n");
            envelope.append("      <UsernameToken wsu:Id=\"UsernameToken-1\">\n");
            envelope.append("        <Username>").append(escapeXml(username)).append("</Username>\n");
            envelope.append("        <Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">");
            envelope.append(passwordDigest).append("</Password>\n");
            envelope.append("        <Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">");
            envelope.append(nonce).append("</Nonce>\n");
            envelope.append("        <wsu:Created>").append(created).append("</wsu:Created>\n");
            envelope.append("      </UsernameToken>\n");
            envelope.append("    </Security>\n");
            envelope.append("  </soap:Header>\n");
            // 注意: 调用方可能传入已解包的 Body 内容，这里统一补齐 <soap:Body> 包裹
            String body = (soapBody == null || soapBody.trim().isEmpty())
                    ? "<soap:Body/>" : soapBody;
            if (!body.contains("<soap:Body")) {
                body = "<soap:Body>" + body + "</soap:Body>";
            }
            envelope.append(body).append("\n");
            envelope.append("</soap:Envelope>");

            return envelope.toString();
        } catch (Exception e) {
            Log.e(TAG, "构建PasswordDigest Envelope失败: " + e.getMessage(), e);
            // 降级到无WS-Security
            return buildSoapEnvelope(soapBody, username, password);
        }
    }

    /**
     * 从 SOAP Body 推导 SOAP 1.2 的 action。
     *
     * <p>不少设备（实测 TpseeCAM/部分海康固件）要求请求的 Content-Type 里带 action，
     * 否则直接回 wsa:ActionNotSupported。这里按 Body 第一个元素的前缀 + 命名空间自动生成，
     * 不用为每个操作单独维护映射表。</p>
     */
    private static String deriveSoapAction(String envelope) {
        if (envelope == null || envelope.isEmpty()) return null;
        try {
            java.util.regex.Matcher bodyMatcher = java.util.regex.Pattern
                    .compile("<(?:[\\w.-]+:)?Body[^>]*>(.*)", java.util.regex.Pattern.DOTALL)
                    .matcher(envelope);
            String body = bodyMatcher.find() ? bodyMatcher.group(1) : envelope;

            java.util.regex.Matcher opMatcher = java.util.regex.Pattern
                    .compile("<([\\w.-]+):([A-Za-z0-9_]+)[\\s/>]")
                    .matcher(body);
            if (!opMatcher.find()) return null;

            String prefix = opMatcher.group(1);
            String operation = opMatcher.group(2);
            java.util.regex.Matcher nsMatcher = java.util.regex.Pattern
                    .compile("xmlns:" + java.util.regex.Pattern.quote(prefix) + "=\"([^\"]+)\"")
                    .matcher(envelope);
            if (!nsMatcher.find()) return null;

            String namespace = nsMatcher.group(1);
            if (!namespace.contains("onvif.org")) return null;
            return namespace + "/" + operation;
        } catch (Exception e) {
            return null;
        }
    }

    /** SOAP 请求的 Content-Type：有 action 时带上，兼容严格要求 wsa:Action 的设备 */
    private static MediaType soapMediaTypeFor(String envelope) {
        String action = deriveSoapAction(envelope);
        if (action == null || action.isEmpty()) return SOAP_MEDIA_TYPE;
        return MediaType.parse("application/soap+xml; charset=utf-8; action=\"" + action + "\"");
    }

    private static String sendSoapRequest(String serviceUrl, String envelope) {
        return sendSoapRequestWithAuth(serviceUrl, envelope, null, null, 0);
    }

    private static String sendSoapRequest(String serviceUrl, String envelope, String username, String password) {
        return sendSoapRequestWithAuth(serviceUrl, envelope, username, password, 0);
    }

    /**
     * 发送SOAP请求，支持Basic/Digest/WS-Security PasswordDigest三级认证回退
     * 
     * 认证策略：
     * 1. 先尝试 HTTP Basic（无WS-Security）
     * 2. 401时尝试 HTTP Digest
     * 3. Digest也失败时，使用WS-Security PasswordDigest重试
     */
    private static String sendSoapRequestWithAuth(String serviceUrl, String envelope,
                                          String username, String password, int retryCount) {
        try {
            Request.Builder requestBuilder = new Request.Builder()
                    .url(serviceUrl)
                    .post(RequestBody.create(envelope, soapMediaTypeFor(envelope)));

            // 如果有认证信息，添加Authorization头
            if (username != null && password != null) {
                // 先尝试Basic认证
                String auth = java.util.Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
                requestBuilder.header("Authorization", "Basic " + auth);
            }

            Request request = requestBuilder.build();

            try (Response response = CLIENT.newCall(request).execute()) {
                if (response.isSuccessful()) {
                    lastErrorMessage = null;
                    return response.body() != null ? response.body().string() : "";
                } else if (response.code() == 401 && username != null && password != null) {
                    // 尝试HTTP Digest认证
                    boolean digestTried = false;
                    if (retryCount < 1) {
                        String authHeader = response.header("WWW-Authenticate");
                        if (authHeader != null && authHeader.contains("Digest")) {
                            String digestResult = sendDigestAuthRequest(serviceUrl, envelope, authHeader, username, password);
                            if (digestResult != null) {
                                return digestResult;
                            }
                            digestTried = true;
                            Log.d(TAG, "HTTP Digest认证返回空结果");
                        }
                    }
                    // Digest失败或不可用，尝试WS-Security PasswordDigest（标准ONVIF认证方式）
                    if (retryCount < (digestTried ? 2 : 1)) {
                        Log.d(TAG, (digestTried ? "HTTP Digest认证失败" : "WWW-Authenticate无Digest挑战") 
                                + "，尝试WS-Security PasswordDigest");
                        String digestEnvelope = buildEnvelopeWithPasswordDigest(
                            extractSoapBody(envelope), username, password);
                        Request.Builder digestBuilder = new Request.Builder()
                                .url(serviceUrl)
                                .post(RequestBody.create(digestEnvelope, soapMediaTypeFor(digestEnvelope)));
                        Request digestRequest = digestBuilder.build();
                        try (Response digestResp = CLIENT.newCall(digestRequest).execute()) {
                            if (digestResp.isSuccessful()) {
                                return digestResp.body() != null ? digestResp.body().string() : "";
                            } else {
                                Log.w(TAG, "WS-Security PasswordDigest认证失败: " + digestResp.code());
                            }
                        }
                    }
                    Log.w(TAG, "所有认证方式均失败 (retryCount=" + retryCount + ")");
                    lastErrorMessage = "认证失败：账号或密码不被设备接受";
                    return null;
                } else {
                    // 设备回了 SOAP Fault（多半是它根本不支持这个操作），
                    // 把原因留下来，界面才能提示到底是「不支持」还是「参数错」
                    String faultBody = "";
                    try {
                        faultBody = response.body() != null ? response.body().string() : "";
                    } catch (Exception ignored) {
                    }
                    lastErrorMessage = describeFault(response.code(), faultBody);
                    Log.w(TAG, "SOAP请求失败: " + response.code() + " "
                            + lastErrorMessage);
                    return null;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "发送SOAP请求失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * 从完整的SOAP Envelope中提取Body内容
     */
    private static String extractSoapBody(String envelope) {
        if (envelope == null) return "";
        int bodyStart = envelope.indexOf("<soap:Body>");
        int bodyEnd = envelope.indexOf("</soap:Body>");
        if (bodyStart >= 0 && bodyEnd > bodyStart) {
            return envelope.substring(bodyStart + "<soap:Body>".length(), bodyEnd);
        }
        // 尝试无命名空间前缀
        bodyStart = envelope.indexOf("<Body>");
        bodyEnd = envelope.indexOf("</Body>");
        if (bodyStart >= 0 && bodyEnd > bodyStart) {
            return envelope.substring(bodyStart + "<Body>".length(), bodyEnd);
        }
        return envelope;
    }

    /**
     * 发送Digest认证请求
     */
    private static String sendDigestAuthRequest(String serviceUrl, String envelope,
                                                String authHeader, String username, String password) {
        try {
            // 解析Digest参数
            String realm = extractDigestParam(authHeader, "realm");
            String nonce = extractDigestParam(authHeader, "nonce");
            String qop = extractDigestParam(authHeader, "qop");
            
            if (realm == null || nonce == null) {
                Log.w(TAG, "无法解析Digest认证参数");
                return null;
            }

            // 生成cnonce
            String cnonce = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            String nc = "00000001";
            String method = "POST";
            String uri = java.net.URI.create(serviceUrl).getPath();
            if (uri == null || uri.isEmpty()) uri = "/";

            // 计算HA1 = MD5(username:realm:password)
            String ha1 = md5(username + ":" + realm + ":" + password);
            // 计算HA2 = MD5(method:uri)
            String ha2 = md5(method + ":" + uri);
            // 计算response = MD5(HA1:nonce:nc:cnonce:qop:HA2)
            String response = md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + ha2);

            // 构建Authorization头
            StringBuilder authBuilder = new StringBuilder();
            authBuilder.append("Digest username=\"").append(username).append("\", ");
            authBuilder.append("realm=\"").append(realm).append("\", ");
            authBuilder.append("nonce=\"").append(nonce).append("\", ");
            authBuilder.append("uri=\"").append(uri).append("\", ");
            authBuilder.append("qop=").append(qop).append(", ");
            authBuilder.append("nc=").append(nc).append(", ");
            authBuilder.append("cnonce=\"").append(cnonce).append("\", ");
            authBuilder.append("response=\"").append(response).append("\"");

            Request request = new Request.Builder()
                    .url(serviceUrl)
                    .post(RequestBody.create(envelope, soapMediaTypeFor(envelope)))
                    .header("Authorization", authBuilder.toString())
                    .build();

            try (Response resp = CLIENT.newCall(request).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    return resp.body().string();
                } else {
                    Log.w(TAG, "Digest认证请求失败: " + resp.code());
                    return null;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Digest认证失败: " + e.getMessage(), e);
            return null;
        }
    }

    private static String extractDigestParam(String authHeader, String paramName) {
        String pattern = paramName + "=\"([^\"]+)\"";
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(pattern).matcher(authHeader);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    private static String md5(String input) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String escapeXml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;")
                   .replace("<", "&lt;")
                   .replace(">", "&gt;")
                   .replace("\"", "&quot;")
                   .replace("'", "&apos;");
    }

    private static javax.net.ssl.SSLSocketFactory createNaiveSSLSocketFactory() {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new NaiveTrustManager()}, null);
            return context.getSocketFactory();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static class NaiveTrustManager implements X509TrustManager {
        public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
        public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
            return new java.security.cert.X509Certificate[0];
        }
    }

    /**
     * 解码 scope 里的转义字符。
     *
     * <p>ONVIF 的 Scopes 是 URI 形式，名称里的空格等字符会被转义，
     * 例如 {@code onvif://www.onvif.org/name/HD%20IPC} 应显示为 {@code HD IPC}。
     * 这里只做 URL 解码，不处理 {@code +}（scope 中它是真实字符）。</p>
     */
    private static String decodeScope(String value) {
        if (value == null || value.isEmpty() || value.indexOf('%') < 0) return value;
        try {
            return java.net.URLDecoder.decode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }
}
