package com.runfast.app.core;

import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * KML 读取器。
 *
 * 一个 KML 里可能有多个 Placemark，每个当成一条独立路线。
 * 顺序按文件里的出现顺序保留，不做排序——调用方自己决定用哪条。
 *
 * 支持的结构：
 *   <Document>
 *     <Placemark>
 *       <name>...</name>
 *       <LineString><coordinates>lon,lat,alt lon,lat,alt ...</coordinates></LineString>
 *     </Placemark>
 *   </Document>
 */
public final class KmlReader {

    private static final String TAG = "KmlReader";

    private KmlReader() { }

    /** 读一个流，返回所有路线（可能为空） */
    public static List<Route> read(InputStream in) {
        List<Route> out = new ArrayList<>();
        if (in == null) return out;

        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            // 防止外部实体
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Throwable ignored) { }

            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(in);
            doc.getDocumentElement().normalize();

            NodeList marks = doc.getElementsByTagName("Placemark");
            for (int i = 0; i < marks.getLength(); i++) {
                Route r = parsePlacemark((Element) marks.item(i), i);
                if (r != null) out.add(r);
            }
        } catch (Throwable e) {
            Log.e(TAG, "read failed: " + e.getMessage(), e);
        }
        return out;
    }

    private static Route parsePlacemark(Element mark, int index) {
        try {
            NodeList coordNodes = mark.getElementsByTagName("coordinates");
            if (coordNodes.getLength() == 0) return null;

            String text = coordNodes.item(0).getTextContent();
            if (text == null || text.trim().isEmpty()) return null;

            String label = readName(mark);
            if (label == null) label = "路线" + (index + 1);

            Route.Builder b = new Route.Builder().name(label);

            // KML 的 coordinates 是 "经度,纬度[,海拔]" 用空格分隔
            for (String token : text.trim().split("\\s+")) {
                if (token.isEmpty()) continue;
                String[] parts = token.split(",");
                if (parts.length < 2) continue;
                try {
                    double lon = Double.parseDouble(parts[0]);
                    double lat = Double.parseDouble(parts[1]);
                    if (lat < -90 || lat > 90 || lon < -180 || lon > 180) continue;
                    b.add(new Route.Point(lat, lon));
                } catch (NumberFormatException ignored) { }
            }

            return b.build();
        } catch (Throwable e) {
            Log.w(TAG, "placemark " + index + " skipped: " + e.getMessage());
            return null;
        }
    }

    private static String readName(Element mark) {
        try {
            NodeList names = mark.getElementsByTagName("name");
            if (names.getLength() == 0) return null;
            Node n = names.item(0);
            String s = n.getTextContent();
            if (s == null) return null;
            s = s.trim();
            return s.isEmpty() ? null : s;
        } catch (Throwable e) {
            return null;
        }
    }
}
