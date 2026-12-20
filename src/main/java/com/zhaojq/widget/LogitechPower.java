package com.zhaojq.widget;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import javax.xml.parsers.*;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

/** G502 X PLUS 的关灯配置。直接读取当前 G HUB 版本的功耗表，单位为 Wh 和 mW。 */
final class LogitechPower {
    private final Map<Integer, Double> fullHours = new HashMap<>();

    LogitechPower(Path root) {
        if (!Files.isRegularFile(root.resolve("current.json"))) return;
        try {
            String build = JsonParser.parseString(Files.readString(root.resolve("current.json")))
                    .getAsJsonObject().get("buildId").getAsString();
            if (!build.matches("[0-9]+")) return;
            Path depot = root.resolve("depots").resolve(build);
            try (var dirs = Files.newDirectoryStream(depot, "*-*-*-*-*")) {
                for (Path dir : dirs) {
                    Path model = dir.resolve("battery_ext1.xml");
                    if (!Files.isRegularFile(model)) continue;
                    String manifest = Files.readString(dir.resolve("manifest.json"));
                    if (!manifest.contains("\"g502x_plus_ext1\"")) continue;
                    load(model);
                    return;
                }
            }
        } catch (IOException | ParserConfigurationException | SAXException | RuntimeException error) {
            fullHours.clear();
            System.err.println("读取 G HUB 功耗表失败，使用本地续航历史 " + error);
        }
    }

    private void load(Path model) throws IOException, ParserConfigurationException, SAXException {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Element root = factory.newDocumentBuilder().parse(model.toFile()).getDocumentElement();
        if (!"0x4099".equalsIgnoreCase(root.getAttribute("pid"))) return;
        double capacity = Double.parseDouble(child(root, "capacity").getAttribute("watts_per_hour")) * 1000;
        Element blocks = child(root, "blocks");
        if (!"milliwatts".equals(blocks.getAttribute("default_unit"))) return;
        double base = 0;
        for (String name : List.of("sensor", "mcu", "roller", "hybrid")) {
            base += Double.parseDouble(child(blocks, name).getAttribute("power"));
        }
        Element zone = matching(blocks, "zone", "location", "all");
        Element off = matching(zone, "effect", "type", "off");
        double fixed = base + Double.parseDouble(off.getAttribute("power"));
        var intervals = blocks.getElementsByTagName("interval");
        for (int i = 0; i < intervals.getLength(); i++) {
            Element interval = (Element) intervals.item(i);
            double hours = capacity / (fixed + Double.parseDouble(interval.getAttribute("power")));
            if (Double.isFinite(hours) && hours > 0) {
                fullHours.put(Integer.parseInt(interval.getAttribute("milliseconds")), hours);
            }
        }
    }

    private static Element matching(Element parent, String tag, String attribute, String value) {
        var elements = parent.getElementsByTagName(tag);
        for (int i = 0; i < elements.getLength(); i++) {
            Element element = (Element) elements.item(i);
            if (value.equals(element.getAttribute(attribute))) return element;
        }
        throw new IllegalArgumentException("缺少功耗参数 " + tag + " " + value);
    }

    private static Element child(Element parent, String name) {
        return (Element) Objects.requireNonNull(parent.getElementsByTagName(name).item(0), name);
    }

    Double hours(int period, int percent) {
        Double full = fullHours.get(period);
        return full == null ? null : Math.round(full * percent / 10.0) / 10.0;
    }
}
