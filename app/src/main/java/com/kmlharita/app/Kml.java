package com.kmlharita.app;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** KML / KMZ okuma ve nokta yazma. Android'e bagimli degildir. */
public class Kml {
    public static final int POINT = 0, LINE = 1, POLYGON = 2;

    public static class Shape {
        public int type;
        public String name = "";
        public final List<double[]> coords = new ArrayList<>(); // {enlem, boylam}
        public int lineColor = 0xFFE53935;
        public int fillColor = 0x40E53935;
        public float width = 4;
    }

    private static final int MAX_BYTES = 20 * 1024 * 1024;

    public static List<Shape> read(InputStream in) throws Exception {
        byte[] data = readAll(in);
        if (data.length > 2 && data[0] == 'P' && data[1] == 'K') data = unzip(data);
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setExpandEntityReferences(false);
        Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(data));

        Map<String, Element> styles = new HashMap<>();
        for (Element s : all(doc.getDocumentElement(), "Style")) {
            if (s.hasAttribute("id")) styles.put("#" + s.getAttribute("id"), s);
        }
        for (Element m : all(doc.getDocumentElement(), "StyleMap")) {
            for (Element pair : all(m, "Pair")) {
                if ("normal".equals(text(pair, "key"))) {
                    Element s = styles.get(text(pair, "styleUrl"));
                    if (s != null) styles.put("#" + m.getAttribute("id"), s);
                }
            }
        }

        List<Shape> out = new ArrayList<>();
        for (Element pm : all(doc.getDocumentElement(), "Placemark")) {
            String name = text(pm, "name");
            List<Element> inline = all(pm, "Style");
            Element style = inline.isEmpty() ? styles.get(text(pm, "styleUrl")) : inline.get(0);
            for (Element g : all(pm, "Point")) add(out, POINT, g, name, style);
            for (Element g : all(pm, "LineString")) add(out, LINE, g, name, style);
            for (Element g : all(pm, "Polygon")) {
                List<Element> outer = all(g, "outerBoundaryIs");
                add(out, POLYGON, outer.isEmpty() ? g : outer.get(0), name, style);
            }
        }
        return out;
    }

    private static void add(List<Shape> out, int type, Element geometry, String name, Element style) {
        Shape s = new Shape();
        s.type = type;
        s.name = name;
        for (String tuple : text(geometry, "coordinates").trim().split("\\s+")) {
            String[] p = tuple.split(",");
            if (p.length < 2) continue;
            try {
                double lon = Double.parseDouble(p[0]), lat = Double.parseDouble(p[1]);
                if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) s.coords.add(new double[]{lat, lon});
            } catch (NumberFormatException ignored) { }
        }
        if (s.coords.isEmpty()) return;
        if (style != null) {
            for (Element line : all(style, "LineStyle")) {
                s.lineColor = color(text(line, "color"), s.lineColor);
                try { s.width = Math.max(2, Float.parseFloat(text(line, "width"))); }
                catch (NumberFormatException ignored) { }
            }
            for (Element poly : all(style, "PolyStyle")) {
                s.fillColor = color(text(poly, "color"), s.fillColor);
                if ("0".equals(text(poly, "fill"))) s.fillColor = 0;
            }
        }
        out.add(s);
    }

    /** KML rengi aabbggrr, Android rengi aarrggbb. */
    static int color(String kml, int fallback) {
        if (kml.length() != 8) return fallback;
        try {
            long v = Long.parseLong(kml, 16);
            return (int) ((v & 0xFF00FF00L) | ((v & 0xFF) << 16) | ((v >> 16) & 0xFF));
        } catch (NumberFormatException e) { return fallback; }
    }

    public static String write(List<Shape> points) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n");
        for (Shape s : points) {
            double[] c = s.coords.get(0);
            String n = s.name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            b.append("<Placemark><name>").append(n).append("</name><Point><coordinates>")
             .append(c[1]).append(',').append(c[0]).append("</coordinates></Point></Placemark>\n");
        }
        return b.append("</Document></kml>\n").toString();
    }

    private static List<Element> all(Element root, String tag) {
        NodeList nodes = root.getElementsByTagName(tag);
        List<Element> list = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) list.add((Element) nodes.item(i));
        return list;
    }

    private static String text(Element e, String tag) {
        NodeList n = e.getElementsByTagName(tag);
        return n.getLength() == 0 ? "" : n.item(0).getTextContent().trim();
    }

    private static byte[] unzip(byte[] data) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.getName().toLowerCase(Locale.ROOT).endsWith(".kml")) return readAll(zip);
            }
        }
        throw new IOException("KMZ icinde KML yok");
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("Dosya cok buyuk");
        }
        return out.toByteArray();
    }
}
