package com.networktool.app.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 极简 DNS 查询客户端：支持自定义 DNS 服务器，查询 A / AAAA / CNAME / MX / NS / TXT。
 *
 * <p>只依赖 JDK，不引入额外库；UDP 响应被截断时自动走 TCP 重查。</p>
 */
public final class SimpleDnsClient {

    public static final int TYPE_A = 1;
    public static final int TYPE_NS = 2;
    public static final int TYPE_CNAME = 5;
    public static final int TYPE_MX = 15;
    public static final int TYPE_TXT = 16;
    public static final int TYPE_AAAA = 28;

    private static final Random RANDOM = new Random();

    private SimpleDnsClient() {
    }

    public static final class Record {
        public final String name;
        public final int type;
        public final long ttl;
        public final String value;

        Record(String name, int type, long ttl, String value) {
            this.name = name;
            this.type = type;
            this.ttl = ttl;
            this.value = value;
        }
    }

    public static final class Result {
        public final int rcode;
        public final List<Record> records;

        Result(int rcode, List<Record> records) {
            this.rcode = rcode;
            this.records = records;
        }
    }

    /**
     * 向指定 DNS 服务器查询一条记录。
     *
     * @param server    DNS 服务器 IP / 主机名
     * @param domain    域名
     * @param type      查询类型
     * @param timeoutMs 超时时间
     */
    public static Result query(String server, String domain, int type, int timeoutMs)
            throws IOException {
        String ascii = java.net.IDN.toASCII(domain);
        byte[] query = buildQuery(ascii, type);
        byte[] response = udpQuery(server, query, timeoutMs);
        if (response == null || response.length < 12) {
            throw new IOException("DNS 无响应");
        }
        int flags = u16(response, 2);
        if ((flags & 0x0200) != 0) {
            response = tcpQuery(server, query, timeoutMs);
        }
        return parse(response);
    }

    public static String typeName(int type) {
        switch (type) {
            case TYPE_A: return "A";
            case TYPE_NS: return "NS";
            case TYPE_CNAME: return "CNAME";
            case TYPE_MX: return "MX";
            case TYPE_TXT: return "TXT";
            case TYPE_AAAA: return "AAAA";
            default: return "TYPE" + type;
        }
    }

    public static String rcodeName(int rcode) {
        switch (rcode) {
            case 0: return "NOERROR";
            case 1: return "FORMERR";
            case 2: return "SERVFAIL";
            case 3: return "NXDOMAIN";
            case 4: return "NOTIMP";
            case 5: return "REFUSED";
            default: return "RCODE" + rcode;
        }
    }

    private static byte[] buildQuery(String domain, int type) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        int id = RANDOM.nextInt(0x10000);
        writeU16(out, id);
        writeU16(out, 0x0100); // recursion desired
        writeU16(out, 1);      // questions
        writeU16(out, 0);      // answers
        writeU16(out, 0);      // authority
        writeU16(out, 0);      // additional

        String name = domain.endsWith(".") ? domain.substring(0, domain.length() - 1) : domain;
        for (String label : name.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > 63) {
                throw new IOException("域名标签长度非法");
            }
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
        writeU16(out, type);
        writeU16(out, 1); // IN
        return out.toByteArray();
    }

    private static byte[] udpQuery(String server, byte[] query, int timeoutMs) throws IOException {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setSoTimeout(Math.max(300, timeoutMs));
            InetAddress address = InetAddress.getByName(server);
            DatagramPacket packet = new DatagramPacket(query, query.length, address, 53);
            socket.send(packet);
            byte[] buffer = new byte[4096];
            DatagramPacket response = new DatagramPacket(buffer, buffer.length);
            socket.receive(response);
            byte[] data = new byte[response.getLength()];
            System.arraycopy(buffer, 0, data, 0, response.getLength());
            return data;
        } catch (SocketTimeoutException e) {
            throw new IOException("DNS 查询超时");
        } finally {
            if (socket != null) socket.close();
        }
    }

    private static byte[] tcpQuery(String server, byte[] query, int timeoutMs) throws IOException {
        Socket socket = null;
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getByName(server), 53),
                    Math.max(500, timeoutMs));
            socket.setSoTimeout(Math.max(500, timeoutMs));
            OutputStream out = socket.getOutputStream();
            out.write((query.length >> 8) & 0xFF);
            out.write(query.length & 0xFF);
            out.write(query);
            out.flush();

            InputStream in = socket.getInputStream();
            int high = in.read();
            int low = in.read();
            if (high < 0 || low < 0) throw new IOException("DNS TCP 响应为空");
            int length = (high << 8) | low;
            if (length <= 0 || length > 65535) throw new IOException("DNS TCP 长度非法");
            byte[] data = new byte[length];
            int read = 0;
            while (read < length) {
                int count = in.read(data, read, length - read);
                if (count < 0) break;
                read += count;
            }
            if (read != length) throw new IOException("DNS TCP 响应不完整");
            return data;
        } finally {
            if (socket != null) socket.close();
        }
    }

    private static Result parse(byte[] data) throws IOException {
        if (data.length < 12) throw new IOException("DNS 响应过短");
        int flags = u16(data, 2);
        int rcode = flags & 0x0F;
        int questions = u16(data, 4);
        int answers = u16(data, 6);
        int offset = 12;
        for (int i = 0; i < questions; i++) {
            offset = skipName(data, offset);
            if (offset < 0 || offset + 4 > data.length) break;
            offset += 4;
        }

        List<Record> records = new ArrayList<>();
        for (int i = 0; i < answers && offset >= 0 && offset < data.length; i++) {
            NameResult owner = readName(data, offset);
            if (owner == null) break;
            offset = owner.next;
            if (offset + 10 > data.length) break;
            int type = u16(data, offset);
            // int clazz = u16(data, offset + 2);
            long ttl = u32(data, offset + 4);
            int rdLength = u16(data, offset + 8);
            int rdStart = offset + 10;
            offset = rdStart + rdLength;
            if (offset > data.length) break;

            String value = null;
            switch (type) {
                case TYPE_A:
                    if (rdLength == 4) value = ipv4(data, rdStart);
                    break;
                case TYPE_AAAA:
                    if (rdLength == 16) {
                        byte[] raw = new byte[16];
                        System.arraycopy(data, rdStart, raw, 0, 16);
                        value = InetAddress.getByAddress(raw).getHostAddress();
                    }
                    break;
                case TYPE_CNAME:
                case TYPE_NS: {
                    NameResult target = readName(data, rdStart);
                    if (target != null) value = target.name;
                    break;
                }
                case TYPE_MX: {
                    if (rdLength >= 3) {
                        int preference = u16(data, rdStart);
                        NameResult exchange = readName(data, rdStart + 2);
                        if (exchange != null) {
                            value = preference + " " + exchange.name;
                        }
                    }
                    break;
                }
                case TYPE_TXT: {
                    StringBuilder text = new StringBuilder();
                    int pos = rdStart;
                    int end = Math.min(data.length, rdStart + rdLength);
                    while (pos < end) {
                        int len = data[pos] & 0xFF;
                        pos++;
                        if (pos + len > end) break;
                        if (text.length() > 0) text.append(' ');
                        text.append(new String(data, pos, len, StandardCharsets.UTF_8));
                        pos += len;
                    }
                    value = text.toString();
                    break;
                }
                default:
                    value = "(" + rdLength + " bytes)";
                    break;
            }
            if (value != null && !value.isEmpty()) {
                records.add(new Record(owner.name, type, ttl, value));
            }
        }
        return new Result(rcode, records);
    }

    private static final class NameResult {
        final String name;
        final int next;

        NameResult(String name, int next) {
            this.name = name;
            this.next = next;
        }
    }

    private static int skipName(byte[] data, int offset) {
        int guard = 0;
        while (offset >= 0 && offset < data.length && guard++ < 128) {
            int len = data[offset] & 0xFF;
            if (len == 0) return offset + 1;
            if ((len & 0xC0) == 0xC0) return offset + 2;
            offset += 1 + len;
        }
        return -1;
    }

    private static NameResult readName(byte[] data, int offset) {
        StringBuilder name = new StringBuilder();
        int pos = offset;
        int next = -1;
        int jumps = 0;
        while (pos >= 0 && pos < data.length && jumps++ < 64) {
            int len = data[pos] & 0xFF;
            if (len == 0) {
                if (next < 0) next = pos + 1;
                break;
            }
            if ((len & 0xC0) == 0xC0) {
                if (pos + 1 >= data.length) return null;
                int pointer = ((len & 0x3F) << 8) | (data[pos + 1] & 0xFF);
                if (next < 0) next = pos + 2;
                pos = pointer;
                continue;
            }
            pos++;
            if (pos + len > data.length) return null;
            if (name.length() > 0) name.append('.');
            name.append(new String(data, pos, len, StandardCharsets.UTF_8));
            pos += len;
        }
        if (next < 0) return null;
        return new NameResult(name.toString(), next);
    }

    private static String ipv4(byte[] data, int offset) {
        return (data[offset] & 0xFF) + "." + (data[offset + 1] & 0xFF) + "."
                + (data[offset + 2] & 0xFF) + "." + (data[offset + 3] & 0xFF);
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static long u32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xFF) << 24)
                | ((long) (data[offset + 1] & 0xFF) << 16)
                | ((long) (data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }

    private static void writeU16(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 0xFF);
        out.write(value & 0xFF);
    }
}
