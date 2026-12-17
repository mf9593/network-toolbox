package com.networktool.app.util;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * 枚举当前的有线 / WiFi 局域网，并把 socket 绑定到对应网络。
 *
 * <p>Android 的普通 socket 默认走「默认网络」（通常是 WiFi 或移动数据）。
 * 插网线后如果 WiFi 还在、或者移动数据是默认网络，组播探测就会从错误的网卡发出去，
 * 有线网段的 ONVIF / SADP 设备自然搜不到。这里按 Network 逐个绑定，
 * 让探测报文和单播应答都走各自的有线 / WiFi 网卡。</p>
 */
public final class LanNetworkHelper {

    private static final String TAG = "LanNetworkHelper";

    private LanNetworkHelper() {
    }

    /** 一个可用的局域网：Network + 网卡名 + IPv4 地址 */
    public static final class LanNetwork {
        public final Network network;
        public final String interfaceName;
        public final Inet4Address ipv4;
        public final int prefixLength;

        LanNetwork(Network network, String interfaceName, Inet4Address ipv4, int prefixLength) {
            this.network = network;
            this.interfaceName = interfaceName;
            this.ipv4 = ipv4;
            this.prefixLength = prefixLength;
        }

        public NetworkInterface getNetworkInterface() {
            if (interfaceName == null || interfaceName.isEmpty()) return null;
            try {
                return NetworkInterface.getByName(interfaceName);
            } catch (Exception e) {
                return null;
            }
        }

        public String getLabel() {
            return interfaceName == null ? "unknown" : interfaceName;
        }
    }

    /** 当前所有有线 / WiFi 网络（按以太网优先排序） */
    public static List<LanNetwork> getLanNetworks(Context context) {
        List<LanNetwork> ethernet = new ArrayList<>();
        List<LanNetwork> wifi = new ArrayList<>();
        if (context == null) return ethernet;

        try {
            ConnectivityManager cm =
                    (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return ethernet;

            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps == null) continue;
                boolean isEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                boolean isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                if (!isEthernet && !isWifi) continue;

                LinkProperties linkProperties = cm.getLinkProperties(network);
                if (linkProperties == null) continue;
                String interfaceName = linkProperties.getInterfaceName();

                Inet4Address ipv4 = null;
                int prefixLength = 24;
                for (LinkAddress linkAddress : linkProperties.getLinkAddresses()) {
                    InetAddress address = linkAddress.getAddress();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        ipv4 = (Inet4Address) address;
                        prefixLength = linkAddress.getPrefixLength();
                        break;
                    }
                }
                if (interfaceName == null && ipv4 == null) continue;

                LanNetwork lan = new LanNetwork(network, interfaceName, ipv4, prefixLength);
                if (isEthernet) ethernet.add(lan);
                else wifi.add(lan);
            }
        } catch (Exception e) {
            Log.w(TAG, "枚举局域网失败: " + e.getMessage());
        }

        List<LanNetwork> result = new ArrayList<>();
        result.addAll(ethernet);
        result.addAll(wifi);
        return result;
    }

    /**
     * 把 socket 绑定到指定网络（Android 6.0+）。
     *
     * @return 是否绑定成功；失败时调用方仍可继续，只是走默认网络
     */
    public static boolean bindSocket(LanNetwork lan, java.net.DatagramSocket socket) {
        if (lan == null || socket == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false;
        try {
            lan.network.bindSocket(socket);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "绑定网络 " + lan.getLabel() + " 失败: " + e.getMessage());
            return false;
        }
    }

    /** 按网卡绑定组播 socket 的出站网卡（Android 6.0 以下或 bindSocket 失败时兜底） */
    public static void setMulticastInterface(MulticastSocket socket, LanNetwork lan) {
        if (socket == null || lan == null) return;
        NetworkInterface ni = lan.getNetworkInterface();
        if (ni == null) return;
        try {
            socket.setNetworkInterface(ni);
        } catch (Exception e) {
            Log.w(TAG, "设置组播网卡 " + lan.getLabel() + " 失败: " + e.getMessage());
        }
    }

    /**
     * 把 socket 绑定到局域网地址。
     *
     * @param port 0 表示随机端口
     */
    public static boolean bindLocal(LanNetwork lan, java.net.DatagramSocket socket, int port) {
        if (socket == null) return false;
        try {
            SocketAddress address = (lan != null && lan.ipv4 != null)
                    ? new java.net.InetSocketAddress(lan.ipv4, port)
                    : new java.net.InetSocketAddress(port);
            socket.bind(address);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "绑定本地地址失败: " + e.getMessage());
            return false;
        }
    }

    /** 根据 IPv4 + 前缀长度算定向广播地址（如 192.168.1.5/24 -> 192.168.1.255） */
    public static InetAddress broadcastAddress(Inet4Address address, int prefixLength) {
        if (address == null || prefixLength < 0 || prefixLength > 32) return null;
        try {
            int ip = 0;
            for (byte b : address.getAddress()) ip = (ip << 8) | (b & 0xFF);
            int mask = prefixLength == 0 ? 0 : (0xFFFFFFFF << (32 - prefixLength));
            int broadcast = (ip & mask) | ~mask;
            byte[] bytes = new byte[]{
                    (byte) ((broadcast >>> 24) & 0xFF),
                    (byte) ((broadcast >>> 16) & 0xFF),
                    (byte) ((broadcast >>> 8) & 0xFF),
                    (byte) (broadcast & 0xFF)
            };
            return InetAddress.getByAddress(bytes);
        } catch (Exception e) {
            return null;
        }
    }
}
