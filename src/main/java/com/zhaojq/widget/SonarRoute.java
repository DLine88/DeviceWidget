package com.zhaojq.widget;

import com.google.gson.*;
import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只连接本机 SteelSeriesSonar.exe 的回环监听端口，GG 重启后重新发现。 */
final class SonarRoute {
    private interface IpHelper extends StdCallLibrary {
        int GetExtendedTcpTable(Pointer table, IntByReference bytes, boolean sort, int family, int tableClass, int reserved);
    }
    private static final List<String> CHANNELS = List.of("game", "chat", "media", "aux");
    private final int port;
    private final ProcessHandle process;
    record Snapshot(List<Audio.Endpoint> targets, Map<String,String> routes, List<Audio.Endpoint> inputs, String micId) {
        String current() {
            return routes.size() == CHANNELS.size() && new HashSet<>(routes.values()).size() == 1 ? routes.get("game") : null;
        }
    }

    SonarRoute() throws IOException {
        process = ProcessHandle.allProcesses().filter(p -> p.info().command().orElse("").toLowerCase(Locale.ROOT)
                .endsWith("\\apps\\sonar\\steelseriessonar.exe"))
                .findFirst().orElseThrow(() -> new IOException("请启动 SteelSeries Sonar"));
        IpHelper helper = Native.load("iphlpapi", IpHelper.class);
        var size = new IntByReference();
        helper.GetExtendedTcpTable(null, size, false, 2, 3, 0);
        try (Memory rows = new Memory(size.getValue() + 4096L)) {
            size.setValue((int) rows.size());
            if (helper.GetExtendedTcpTable(rows, size, false, 2, 3, 0) == 0) {
                // MIB_TCPROW_OWNER_PID 每行六个 DWORD，端口以网络字节序保存。
                for (int i = 0; i < rows.getInt(0); i++) {
                    long offset = 4L + i * 24L;
                    if (rows.getInt(offset + 20) == process.pid() && rows.getInt(offset + 4) == 0x0100007f) {
                        port = Short.toUnsignedInt(Short.reverseBytes(rows.getShort(offset + 8)));
                        return;
                    }
                }
            }
        }
        throw new IOException("Sonar 服务尚未就绪");
    }

    private JsonElement request(String path, boolean put) throws IOException {
        if (!process.isAlive()) throw new IOException("Sonar 已退出");
        var connection = (HttpURLConnection) new URL("http", "127.0.0.1", port, path).openConnection(Proxy.NO_PROXY);
        connection.setConnectTimeout(500);
        connection.setReadTimeout(1500);
        connection.setInstanceFollowRedirects(false);
        try {
            if (put) {
                connection.setRequestMethod("PUT");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(0);
                connection.getOutputStream().close();
            }
            if (connection.getResponseCode() / 100 != 2) throw new IOException("Sonar 返回 " + connection.getResponseCode());
            try (var in = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(in);
            }
        } finally { connection.disconnect(); }
    }

    Snapshot read() throws IOException {
        if (!"classic".equals(request("/mode", false).getAsString())) throw new IOException("请在 Sonar 中选择经典模式");
        List<Audio.Endpoint> devices = new ArrayList<>();
        List<Audio.Endpoint> inputs = new ArrayList<>();
        for (var item : request("/audioDevices", false).getAsJsonArray()) {
            var d = item.getAsJsonObject();
            if (d.get("isVad").getAsBoolean() || !"active".equals(d.get("state").getAsString())) continue;
            var endpoint = new Audio.Endpoint(d.get("id").getAsString(), d.get("friendlyName").getAsString());
            switch (d.get("dataFlow").getAsString()) {
                case "render" -> devices.add(endpoint);
                case "capture" -> inputs.add(endpoint);
            }
        }
        // 麦克风独立于四路输出，先取出再判断播放设备是否一致。
        var redirects = routes();
        String micId = redirects.remove("mic");
        return new Snapshot(devices, redirects, inputs, micId);
    }

    Snapshot selectMic(String target) throws IOException {
        Snapshot before = read();
        if (before.inputs.stream().noneMatch(d -> d.id().equals(target))) throw new IOException("麦克风已断开");
        if (target.equals(before.micId)) return before;
        try {
            set("mic", target);
            Snapshot after = read();
            if (!target.equals(after.micId)) throw new IOException("Sonar 未确认输入切换");
            return after;
        } catch (IOException | RuntimeException error) {
            try {
                String current = routes().get("mic");
                if (before.micId != null && target.equals(current)) set("mic", before.micId);
                if (!Objects.equals(before.micId, routes().get("mic"))) throw new IOException("输入未恢复");
            } catch (Exception rollback) {
                error.addSuppressed(rollback);
                throw new IOException("请检查 GG 麦克风路由", error);
            }
            throw new IOException("未能切换麦克风，已保留原输入", error);
        }
    }

    // chatCapture 是 GG 处理后的麦克风通道。物理输入增益则由 Windows Core Audio 控制。
    Audio.State microphone(Integer percent, Boolean muted) throws IOException {
        String path = "/volumeSettings/classic/chatCapture/";
        if (percent != null) request(path + "volume/" + percent / 100.0, true);
        if (muted != null) request(path + "mute/" + muted, true);
        var state = request("/volumeSettings/classic", false).getAsJsonObject().getAsJsonObject("devices")
                .getAsJsonObject("chatCapture").getAsJsonObject("classic");
        return new Audio.State(Math.round(state.get("volume").getAsFloat() * 100), state.get("muted").getAsBoolean());
    }

    private Map<String,String> routes() throws IOException {
        Map<String,String> result = new LinkedHashMap<>();
        for (var entry : request("/classicRedirections", false).getAsJsonArray()) {
            var route = entry.getAsJsonObject();
            String channel = route.get("id").getAsString();
            if ((CHANNELS.contains(channel) || channel.equals("mic")) && route.has("deviceId") && !route.get("deviceId").isJsonNull())
                result.put(channel, route.get("deviceId").getAsString());
        }
        return result;
    }

    private void set(String channel, String id) throws IOException {
        request("/classicRedirections/" + channel + "/deviceId/" + URLEncoder.encode(id, StandardCharsets.UTF_8), true);
    }

    Snapshot select(String target) throws IOException {
        Snapshot before = read();
        if (before.routes.size() != CHANNELS.size()) throw new IOException("Sonar 播放通道不完整");
        if (before.targets.stream().noneMatch(d -> d.id().equals(target))) throw new IOException("设备已断开");
        if (target.equals(before.current())) return before;
        try {
            // GG 的链式联动可能替我们切换其余三路，逐次回读以跳过已切换的通道。
            for (String channel : CHANNELS) if (!target.equals(routes().get(channel))) set(channel, target);
            Snapshot after = read();
            if (!target.equals(after.current())) throw new IOException("Sonar 未确认切换");
            return after;
        } catch (RuntimeException | IOException error) {
            try {
                for (String channel : CHANNELS) {
                    String original = before.routes.get(channel);
                    if (!target.equals(original) && target.equals(routes().get(channel))) set(channel, original);
                }
                if (!before.routes.equals(read().routes)) throw new IOException("还原未确认");
            } catch (Exception rollback) {
                error.addSuppressed(rollback);
                throw new IOException("切换中断，请检查 GG 各通道", error);
            }
            throw new IOException("切换失败，已恢复原输出", error);
        }
    }
}


