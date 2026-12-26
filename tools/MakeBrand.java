import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Draws every size of StormLight's artwork from branding/stormlight-mark.svg, with nothing but Java.
 *
 * <pre>
 *   java tools/MakeBrand.java            every file the apps use (run from the repository's folder)
 *   java tools/MakeBrand.java preview out.png mark.svg [mark2.svg ...] [--beside folder]
 * </pre>
 *
 * It reads only the small part of SVG the mark uses: path (M L H V C Q Z), rect, circle and polygon,
 * one mask whose black shapes are cut out of the group that names it, and fill="currentColor" for
 * the parts that are white on dark and dark on light. A cut with data-min="40" is left out of
 * pictures smaller than 40 pixels (fine detail that would only be noise there).
 */
public class MakeBrand {
  static final Color AMBER = new Color(0xE5, 0xA0, 0x0D);
  static final Color DARK = new Color(0x1E, 0x1D, 0x19);
  /** The tile of StormLight Test, also in android/trial-res. */
  static final Color TRIAL = new Color(0x1F, 0x5C, 0x99);
  static final Color PAPER = new Color(0xF6, 0xF6, 0xF4);
  static final Color NIGHT = new Color(0x16, 0x16, 0x15);
  static final Color WHITE = Color.WHITE;
  static final String WORD_ONE = "STORM", WORD_TWO = "LIGHT";
  /** How much of a tile (an app icon) the mark fills, and how round the tile's corners are. */
  static final double IN_TILE = 0.75;
  static final double TILE_ROUND = 0.20;

  // ---------------------------------------------------------------- the mark

  record Cut(Area area, int min) {}

  record Tinted(Shape shape, Color colour) {}

  static final class Mark {
    final List<Shape> body = new ArrayList<>();
    final List<Cut> cuts = new ArrayList<>();
    final List<Tinted> tinted = new ArrayList<>();

    /** The parts that take the ink colour, as they are in a picture of this many pixels. */
    Area body(int pixels) {
      Area all = new Area();
      for (Shape s : body) all.add(new Area(s));
      for (Cut c : cuts) if (pixels >= c.min) all.subtract(c.area);
      return all;
    }

    /** Draws the mark into the square at x, y. */
    void draw(Graphics2D g, double x, double y, double size, Color ink, int pixels) {
      AffineTransform before = g.getTransform();
      g.translate(x, y);
      g.scale(size / 1024.0, size / 1024.0);
      g.setColor(ink);
      g.fill(body(pixels));
      for (Tinted t : tinted) {
        g.setColor(t.colour);
        g.fill(t.shape);
      }
      g.setTransform(before);
    }
  }

  static Mark read(File svg) throws Exception {
    Element root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg).getDocumentElement();
    Mark mark = new Mark();
    for (Element e : children(root)) {
      switch (e.getTagName()) {
        case "defs" -> {
          for (Element mask : children(e)) {
            for (Element c : children(mask)) {
              if (!isBlack(c.getAttribute("fill"))) continue; // The white sheet that lets everything else through.
              Shape s = shape(c);
              Area a = new Area(s);
              if (!c.getAttribute("stroke-width").isEmpty()) {
                float w = Float.parseFloat(c.getAttribute("stroke-width"));
                int join = "round".equals(c.getAttribute("stroke-linejoin")) ? BasicStroke.JOIN_ROUND : BasicStroke.JOIN_MITER;
                a.add(new Area(new BasicStroke(w, BasicStroke.CAP_BUTT, join, 4f).createStrokedShape(s)));
              }
              String min = c.getAttribute("data-min");
              mark.cuts.add(new Cut(a, min.isEmpty() ? 0 : Integer.parseInt(min)));
            }
          }
        }
        case "g" -> {
          for (Element c : children(e)) mark.body.add(shape(c));
        }
        default -> mark.tinted.add(new Tinted(shape(e), Color.decode(e.getAttribute("fill"))));
      }
    }
    return mark;
  }

  static boolean isBlack(String fill) {
    return fill.equals("#000") || fill.equals("#000000") || fill.equals("black");
  }

  static List<Element> children(Element parent) {
    List<Element> list = new ArrayList<>();
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element e) list.add(e);
    return list;
  }

  static double number(Element e, String name) {
    String text = e.getAttribute(name);
    return text.isEmpty() ? 0 : Double.parseDouble(text);
  }

  static Shape shape(Element e) {
    switch (e.getTagName()) {
      case "rect": {
        double r = number(e, "rx") * 2;
        return new RoundRectangle2D.Double(number(e, "x"), number(e, "y"), number(e, "width"), number(e, "height"), r, r);
      }
      case "circle": {
        double r = number(e, "r");
        return new Ellipse2D.Double(number(e, "cx") - r, number(e, "cy") - r, r * 2, r * 2);
      }
      case "polygon":
        return path("M" + e.getAttribute("points") + "Z");
      case "path":
        return path(e.getAttribute("d"));
      default:
        throw new IllegalArgumentException("MakeBrand can't draw <" + e.getTagName() + ">");
    }
  }

  static final Pattern TOKEN = Pattern.compile("[A-Za-z]|-?(?:\\d+\\.?\\d*|\\.\\d+)");

  static Path2D path(String d) {
    List<String> t = new ArrayList<>();
    Matcher m = TOKEN.matcher(d);
    while (m.find()) t.add(m.group());
    Path2D.Double p = new Path2D.Double(Path2D.WIND_NON_ZERO);
    int i = 0;
    char cmd = 'M';
    double x = 0, y = 0;
    while (i < t.size()) {
      if (Character.isLetter(t.get(i).charAt(0))) cmd = t.get(i++).charAt(0);
      boolean rel = Character.isLowerCase(cmd);
      double ox = rel ? x : 0, oy = rel ? y : 0;
      switch (Character.toUpperCase(cmd)) {
        case 'M' -> {
          x = ox + Double.parseDouble(t.get(i++));
          y = oy + Double.parseDouble(t.get(i++));
          p.moveTo(x, y);
          cmd = rel ? 'l' : 'L';
        }
        case 'L' -> {
          x = ox + Double.parseDouble(t.get(i++));
          y = oy + Double.parseDouble(t.get(i++));
          p.lineTo(x, y);
        }
        case 'H' -> {
          x = ox + Double.parseDouble(t.get(i++));
          p.lineTo(x, y);
        }
        case 'V' -> {
          y = oy + Double.parseDouble(t.get(i++));
          p.lineTo(x, y);
        }
        case 'Q' -> {
          double cx = ox + Double.parseDouble(t.get(i++)), cy = oy + Double.parseDouble(t.get(i++));
          x = ox + Double.parseDouble(t.get(i++));
          y = oy + Double.parseDouble(t.get(i++));
          p.quadTo(cx, cy, x, y);
        }
        case 'C' -> {
          double ax = ox + Double.parseDouble(t.get(i++)), ay = oy + Double.parseDouble(t.get(i++));
          double bx = ox + Double.parseDouble(t.get(i++)), by = oy + Double.parseDouble(t.get(i++));
          x = ox + Double.parseDouble(t.get(i++));
          y = oy + Double.parseDouble(t.get(i++));
          p.curveTo(ax, ay, bx, by, x, y);
        }
        case 'Z' -> p.closePath();
        default -> throw new IllegalArgumentException("MakeBrand can't draw the path step " + cmd);
      }
    }
    return p;
  }

  // ---------------------------------------------------------------- pictures

  interface Painter {
    void paint(Graphics2D g, int size);
  }

  /** Draws at several times the size and averages down, which keeps 16 pixel icons crisp. */
  static BufferedImage picture(int width, int height, int pixels, java.util.function.Consumer<Graphics2D> painter) {
    int ss = pixels <= 64 ? 8 : pixels <= 256 ? 4 : 2;
    BufferedImage big = new BufferedImage(width * ss, height * ss, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = big.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    g.scale(ss, ss);
    painter.accept(g);
    g.dispose();
    BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    int[] row = new int[width * ss];
    for (int y = 0; y < height; y++) {
      long[] a = new long[width], r = new long[width], gr = new long[width], b = new long[width];
      for (int sy = 0; sy < ss; sy++) {
        big.getRGB(0, y * ss + sy, width * ss, 1, row, 0, width * ss);
        for (int sx = 0; sx < width * ss; sx++) {
          int p = row[sx], pa = p >>> 24, x = sx / ss;
          a[x] += pa;
          r[x] += ((p >> 16) & 255) * pa;
          gr[x] += ((p >> 8) & 255) * pa;
          b[x] += (p & 255) * pa;
        }
      }
      for (int x = 0; x < width; x++) {
        if (a[x] == 0) continue;
        long alpha = Math.round(a[x] / (double) (ss * ss));
        out.setRGB(x, y, (int) (alpha << 24 | Math.round(r[x] / (double) a[x]) << 16 | Math.round(gr[x] / (double) a[x]) << 8
            | Math.round(b[x] / (double) a[x])));
      }
    }
    return out;
  }

  /** The app icon: the mark, white with its amber bolt, on a dark tile with round corners. */
  static BufferedImage tile(Mark mark, int size) {
    return tile(mark, size, DARK);
  }

  static BufferedImage tile(Mark mark, int size, Color back) {
    return picture(size, size, size, g -> {
      g.setColor(back);
      g.fill(new RoundRectangle2D.Double(0, 0, size, size, size * TILE_ROUND * 2, size * TILE_ROUND * 2));
      double inner = size * (size < 32 ? 0.875 : IN_TILE);
      mark.draw(g, (size - inner) / 2, (size - inner) / 2, inner, WHITE, size);
    });
  }

  /** The mark alone, on nothing. */
  static BufferedImage alone(Mark mark, int size, Color ink) {
    return picture(size, size, size, g -> mark.draw(g, 0, 0, size, ink, size));
  }

  static Font impact(float size) {
    Font f = new Font("Impact", Font.PLAIN, 1).deriveFont(size);
    if (!f.getFamily().equalsIgnoreCase("Impact")) throw new IllegalStateException("The wordmark needs the Impact font, which comes with Windows.");
    return f;
  }

  /** STORM in the ink colour and LIGHT in amber, set in Impact as StormAmp's name is; returns its width. */
  static double wordmark(Graphics2D g, double x, double baseline, float size, Color ink) {
    Font f = impact(size).deriveFont(java.util.Map.of(java.awt.font.TextAttribute.TRACKING, 0.04f));
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    var first = f.createGlyphVector(g.getFontRenderContext(), WORD_ONE);
    var second = f.createGlyphVector(g.getFontRenderContext(), WORD_TWO);
    double w1 = first.getLogicalBounds().getWidth(), gap = 0, w2 = second.getLogicalBounds().getWidth();
    g.setColor(ink);
    g.fill(first.getOutline((float) x, (float) baseline));
    g.setColor(AMBER);
    g.fill(second.getOutline((float) (x + w1 + gap), (float) baseline));
    return w1 + gap + w2;
  }

  static void write(BufferedImage image, File file) throws Exception {
    file.getAbsoluteFile().getParentFile().mkdirs();
    ImageIO.write(image, "png", file);
  }

  // ---------------------------------------------------------------- the preview sheet

  static void preview(String[] args) throws Exception {
    File out = new File(args[1]);
    List<File> marks = new ArrayList<>();
    File beside = null;
    for (int i = 2; i < args.length; i++) {
      if (args[i].equals("--beside")) beside = new File(args[++i]);
      else marks.add(new File(args[i]));
    }
    int col = 470, pad = 30, top = 70, columns = marks.size() + (beside != null ? 1 : 0);
    int width = pad + columns * col, height = 1010;
    BufferedImage sheet = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = sheet.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    g.setColor(NIGHT);
    g.fillRect(0, 0, width, height);
    Font label = new Font("Segoe UI", Font.PLAIN, 15), title = new Font("Segoe UI", Font.BOLD, 24);
    int x = pad;
    if (beside != null) {
      g.setColor(new Color(0x9B, 0x9A, 0x93));
      g.setFont(title);
      g.drawString("StormAmp (for comparison)", x, 42);
      BufferedImage icon = ImageIO.read(new File(beside, "stormamp-icon-1024.png"));
      g.drawImage(smaller(icon, 256), x, top, null);
      int sx = x + 280;
      for (int s : new int[] {48, 32, 16}) {
        g.drawImage(smaller(icon, s), sx, top + 256 - s, null);
        sx += s + 14;
      }
      BufferedImage onDark = ImageIO.read(new File(beside, "stormamp-logo.png"));
      BufferedImage onLight = ImageIO.read(new File(beside, "stormamp-logo-dark.png"));
      int w = col - pad, h = w * onDark.getHeight() / onDark.getWidth();
      g.drawImage(smaller(onDark, w), x, 360, null);
      g.setColor(PAPER);
      g.fillRoundRect(x, 360 + h + 14, w, height - 360 - h - 14 - pad, 18, 18);
      int w2 = Math.min(w, (height - 360 - h - 14 - pad) * onLight.getWidth() / onLight.getHeight());
      g.drawImage(smaller(onLight, w2), x + (w - w2) / 2, 360 + h + 14, null);
      x += col;
    }
    char letter = 'A';
    for (File file : marks) {
      Mark mark = read(file);
      int w = col - pad;
      g.setColor(WHITE);
      g.setFont(title);
      String name = file.getName().replaceAll("^[a-z]-|\\.svg$", "");
      g.drawString(letter++ + "  " + name, x, 42);
      // The app icon, large and at the sizes Windows and the headset show.
      g.drawImage(tile(mark, 256), x, top, null);
      g.setFont(label);
      int sx = x + 280;
      for (int s : new int[] {48, 32, 16}) {
        g.drawImage(tile(mark, s), sx, top + 256 - s, null);
        g.setColor(new Color(0x9B, 0x9A, 0x93));
        g.drawString(String.valueOf(s), sx, top + 256 - s - 8);
        sx += s + 14;
      }
      // The same small icons on a light taskbar.
      g.setColor(PAPER);
      g.fillRoundRect(x + 270, top, 150, 150, 18, 18);
      sx = x + 280;
      for (int s : new int[] {48, 32, 16}) {
        g.drawImage(tile(mark, s), sx, top + 100 - s, null);
        sx += s + 14;
      }
      // The mark alone, on dark and on light.
      int half = (w - 14) / 2, y = 360;
      g.drawImage(alone(mark, half - 30, WHITE), x + 15, y + 15, null);
      g.setColor(PAPER);
      g.fillRoundRect(x + half + 14, y, half, half, 18, 18);
      g.drawImage(alone(mark, half - 30, DARK), x + half + 14 + 15, y + 15, null);
      sx = x + 4;
      // Mark and name together, as the menu's corner shows them.
      y += half + 20;
      for (int pass = 0; pass < 2; pass++) {
        Color ink = pass == 0 ? WHITE : DARK;
        if (pass == 1) {
          g.setColor(PAPER);
          g.fillRoundRect(x, y - 8, w, 76, 18, 18);
        }
        g.drawImage(alone(mark, 60, ink), x + 10, y, null);
        wordmark(g, x + 84, y + 51, 50f, ink);
        y += 90;
      }
      // Stacked, as StormAmp's full logo is.
      g.drawImage(alone(mark, 150, WHITE), x + (w - 150) / 2, y + 4, null);
      BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
      double ww = wordmark(probe.createGraphics(), 0, 0, 64f, WHITE);
      wordmark(g, x + (w - ww) / 2, y + 222, 64f, WHITE);
      x += col;
    }
    g.dispose();
    write(sheet, out);
    System.out.println("Wrote " + out);
  }

  static BufferedImage smaller(BufferedImage image, int width) {
    int height = Math.max(1, Math.round(image.getHeight() * (width / (float) image.getWidth())));
    BufferedImage now = image;
    while (now.getWidth() / 2 >= width) { // Halve in steps, so thin shapes don't break up.
      BufferedImage half = new BufferedImage(now.getWidth() / 2, now.getHeight() / 2, BufferedImage.TYPE_INT_ARGB);
      Graphics2D g = half.createGraphics();
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.drawImage(now, 0, 0, half.getWidth(), half.getHeight(), null);
      g.dispose();
      now = half;
    }
    BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = out.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    g.drawImage(now, 0, 0, width, height, null);
    g.dispose();
    return out;
  }

  // ---------------------------------------------------------------- the files the apps use

  /** A Windows icon: small sizes as plain bitmaps, which every part of Windows draws, and 256 as PNG. */
  static void ico(Mark mark, Color back, File file) throws Exception {
    int[] sizes = {16, 20, 24, 32, 40, 48, 64, 128, 256};
    List<byte[]> images = new ArrayList<>();
    for (int size : sizes) {
      BufferedImage image = tile(mark, size, back);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      if (size >= 256) {
        ImageIO.write(image, "png", bytes);
      } else {
        DataOutputStream out = new DataOutputStream(bytes);
        int mask = ((size + 31) / 32) * 4;
        le32(out, 40);
        le32(out, size);
        le32(out, size * 2); // The picture and its mask, one above the other.
        le16(out, 1);
        le16(out, 32);
        le32(out, 0);
        le32(out, size * size * 4 + mask * size);
        le32(out, 0);
        le32(out, 0);
        le32(out, 0);
        le32(out, 0);
        for (int y = size - 1; y >= 0; y--) for (int x = 0; x < size; x++) le32(out, image.getRGB(x, y));
        out.write(new byte[mask * size]);
      }
      images.add(bytes.toByteArray());
    }
    file.getAbsoluteFile().getParentFile().mkdirs();
    try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
      le16(out, 0);
      le16(out, 1);
      le16(out, sizes.length);
      int offset = 6 + 16 * sizes.length;
      for (int i = 0; i < sizes.length; i++) {
        out.writeByte(sizes[i] >= 256 ? 0 : sizes[i]);
        out.writeByte(sizes[i] >= 256 ? 0 : sizes[i]);
        out.writeByte(0);
        out.writeByte(0);
        le16(out, 1);
        le16(out, 32);
        le32(out, images.get(i).length);
        le32(out, offset);
        offset += images.get(i).length;
      }
      for (byte[] image : images) out.write(image);
    }
  }

  static void le16(DataOutputStream out, int value) throws Exception {
    out.writeByte(value & 0xFF);
    out.writeByte((value >> 8) & 0xFF);
  }

  static void le32(DataOutputStream out, int value) throws Exception {
    le16(out, value & 0xFFFF);
    le16(out, (value >> 16) & 0xFFFF);
  }

  /** A shape as SVG path data, which Android's vector pictures and Compose read too. */
  static String data(Shape shape) {
    StringBuilder out = new StringBuilder();
    double[] c = new double[6];
    for (PathIterator it = shape.getPathIterator(null); !it.isDone(); it.next()) {
      switch (it.currentSegment(c)) {
        case PathIterator.SEG_MOVETO -> out.append('M').append(n(c[0])).append(',').append(n(c[1]));
        case PathIterator.SEG_LINETO -> out.append('L').append(n(c[0])).append(',').append(n(c[1]));
        case PathIterator.SEG_QUADTO -> out.append('Q').append(n(c[0])).append(',').append(n(c[1])).append(' ').append(n(c[2])).append(',').append(n(c[3]));
        case PathIterator.SEG_CUBICTO -> out.append('C').append(n(c[0])).append(',').append(n(c[1])).append(' ').append(n(c[2])).append(',').append(n(c[3]))
            .append(' ').append(n(c[4])).append(',').append(n(c[5]));
        default -> out.append('Z');
      }
    }
    return out.toString();
  }

  static String n(double value) {
    String text = String.format(Locale.ROOT, "%.1f", value);
    return text.endsWith(".0") ? text.substring(0, text.length() - 2) : text;
  }

  static String hex(Color colour) {
    return String.format("#%06X", colour.getRGB() & 0xFFFFFF);
  }

  static void text(File file, String text) throws Exception {
    file.getAbsoluteFile().getParentFile().mkdirs();
    Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
  }

  /** The two words as outlines, 100 units tall, STORM starting at 0,0: {storm, light, width}. */
  static Object[] words() {
    Font f = impact(200f).deriveFont(java.util.Map.of(java.awt.font.TextAttribute.TRACKING, 0.04f));
    var context = new java.awt.font.FontRenderContext(null, true, true);
    var first = f.createGlyphVector(context, WORD_ONE);
    var second = f.createGlyphVector(context, WORD_TWO);
    Rectangle2D box = first.getOutline().getBounds2D();
    double scale = 100 / box.getHeight();
    AffineTransform one = AffineTransform.getScaleInstance(scale, scale);
    one.translate(-box.getX(), -box.getY());
    AffineTransform two = new AffineTransform(one);
    two.translate(first.getLogicalBounds().getWidth(), 0);
    Shape storm = one.createTransformedShape(first.getOutline()), light = two.createTransformedShape(second.getOutline());
    return new Object[] {storm, light, light.getBounds2D().getMaxX()};
  }

  /** An Android launcher icon in three files: the tile colour behind, the mark in front. */
  static void android(Mark mark, File res) throws Exception {
    double size = 49, at = (108 - size) / 2, scale = size / 1024; // Inside the circle every launcher shows.
    StringBuilder paths = new StringBuilder();
    paths.append("    <path android:fillColor=\"#FFFFFF\" android:pathData=\"").append(data(mark.body(512))).append("\" />\n");
    for (Tinted t : mark.tinted) {
      paths.append("    <path android:fillColor=\"").append(hex(t.colour)).append("\" android:pathData=\"").append(data(t.shape)).append("\" />\n");
    }
    String note = "<!-- Drawn by tools/MakeBrand.java from branding/stormlight-mark.svg. Change that, then run it again. -->\n";
    text(new File(res, "drawable/ic_launcher_foreground.xml"), note
        + "<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
        + "    android:width=\"108dp\" android:height=\"108dp\"\n"
        + "    android:viewportWidth=\"108\" android:viewportHeight=\"108\">\n"
        + "  <group android:translateX=\"" + n(at) + "\" android:translateY=\"" + n(at) + "\" android:scaleX=\"" + scale + "\" android:scaleY=\"" + scale + "\">\n"
        + paths + "  </group>\n</vector>\n");
    text(new File(res, "drawable/ic_launcher_background.xml"), note
        + "<shape xmlns:android=\"http://schemas.android.com/apk/res/android\">\n  <solid android:color=\"" + hex(DARK) + "\" />\n</shape>\n");
    text(new File(res, "drawable/ic_launcher.xml"), note
        + "<adaptive-icon xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
        + "  <background android:drawable=\"@drawable/ic_launcher_background\" />\n"
        + "  <foreground android:drawable=\"@drawable/ic_launcher_foreground\" />\n"
        + "</adaptive-icon>\n");
  }

  static void all() throws Exception {
    File svg = new File("branding/stormlight-mark.svg");
    if (!svg.isFile()) throw new IllegalStateException("Run this from the repository's folder: java tools/MakeBrand.java");
    Mark mark = read(svg);
    Object[] words = words();
    Shape storm = (Shape) words[0], light = (Shape) words[1];
    double wordWidth = (Double) words[2];

    // PC: the exe's and the setup's icon, and the window's and the tray's pictures.
    ico(mark, DARK, new File("desktop/installer/stormlight.ico"));
    ico(mark, TRIAL, new File("desktop/installer/stormlight-test.ico"));
    for (int size : new int[] {16, 20, 24, 32, 40, 48, 64, 128, 256}) {
      write(tile(mark, size), new File("desktop/src/main/resources/brand/icon-" + size + ".png"));
      write(tile(mark, size, TRIAL), new File("desktop/src/main/resources/brand/test-icon-" + size + ".png"));
    }
    // The name in the setup window, at twice the size it is shown.
    int tall = 68, wide = (int) Math.ceil(wordWidth * tall / 100);
    write(picture(wide, tall, 256, g -> {
      g.scale(tall / 100.0, tall / 100.0);
      g.setColor(WHITE);
      g.fill(storm);
      g.setColor(AMBER);
      g.fill(light);
    }), new File("desktop/installer/setup-name.png"));

    // Android: the Meta Quest app, the OpenXR app and the phone app.
    for (String app : new String[] {"quest", "xr", "phone"}) {
      File res = new File(app + "/src/main/res");
      if (res.isDirectory()) android(mark, res);
    }

    // The menus draw the mark and the name themselves, so they stay sharp at any size and take the menu colour.
    text(new File("ui/src/app/stormlight/ui/BrandArt.kt"),
        "// Drawn by tools/MakeBrand.java from branding/stormlight-mark.svg. Change that, then run it again.\n"
            + "package app.stormlight.ui\n\n"
            + "/** StormLight's mark (in a 1024 square) and name (100 tall), as path data. */\n"
            + "internal object BrandArt {\n"
            + "  const val MARK = \"" + data(mark.body(512)) + "\"\n"
            + "  const val BOLT = \"" + data(mark.tinted.get(0).shape) + "\"\n"
            + "  const val STORM = \"" + data(storm) + "\"\n"
            + "  const val LIGHT = \"" + data(light) + "\"\n"
            + "  const val NAME_WIDTH = " + n(wordWidth) + "f\n"
            + "}\n");

    // For the README and anywhere else that wants a picture.
    text(new File("branding/stormlight-wordmark.svg"),
        "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + n(wordWidth) + " 100\">\n"
            + "  <!-- STORMLIGHT set in Impact, as outlines. Drawn by tools/MakeBrand.java. -->\n"
            + "  <path fill=\"currentColor\" d=\"" + data(storm) + "\"/>\n"
            + "  <path fill=\"" + hex(AMBER) + "\" d=\"" + data(light) + "\"/>\n</svg>\n");
    write(tile(mark, 512), new File("branding/stormlight-icon-512.png"));
    int bw = 960, bh = 300;
    write(picture(bw, bh, 512, g -> {
      g.setColor(DARK);
      g.fill(new RoundRectangle2D.Double(0, 0, bw, bh, 48, 48));
      double m = 190, nameTall = 96, nameWide = wordWidth * nameTall / 100, gap = 32, x = (bw - m - gap - nameWide) / 2;
      mark.draw(g, x, (bh - m) / 2, m, WHITE, 512);
      g.translate(x + m + gap, (bh - nameTall) / 2);
      g.scale(nameTall / 100, nameTall / 100);
      g.setColor(WHITE);
      g.fill(storm);
      g.setColor(AMBER);
      g.fill(light);
    }), new File("branding/stormlight-logo.png"));
    steam(mark, storm, light, wordWidth);
    System.out.println("Drew StormLight's artwork from " + svg);
  }

  // ---------------------------------------------------------------- Steam's library

  /** A stormy night: charcoal, an amber glow, and faint bolts falling across it. */
  static void storm(Graphics2D g, Mark mark, int w, int h, double glowX, double glowY) {
    g.setPaint(new java.awt.GradientPaint(0, 0, NIGHT, 0, h, new Color(0x0B, 0x0B, 0x0A)));
    g.fillRect(0, 0, w, h);
    float reach = (float) (Math.max(w, h) * 0.62);
    g.setPaint(new java.awt.RadialGradientPaint(new java.awt.geom.Point2D.Double(glowX, glowY), reach,
        new float[] {0f, 0.45f, 1f},
        new Color[] {new Color(0xE5, 0xA0, 0x0D, 70), new Color(0xE5, 0xA0, 0x0D, 18), new Color(0xE5, 0xA0, 0x0D, 0)}));
    g.fillRect(0, 0, w, h);
    Shape bolt = mark.tinted.get(0).shape;
    Rectangle2D box = bolt.getBounds2D();
    // Places across the picture and sizes against its shorter side, the same in every shape.
    double[][] bolts = {{0.10, 0.30, 0.95, 26}, {0.90, 0.24, 0.75, 20}, {0.30, 0.86, 0.50, 14}, {0.74, 0.80, 0.62, 16}, {0.52, 0.10, 0.34, 10}};
    for (double[] b : bolts) {
      double tall = Math.min(w, h) * b[2], scale = tall / box.getHeight();
      AffineTransform place = AffineTransform.getTranslateInstance(w * b[0], h * b[1]);
      place.scale(scale, scale);
      place.translate(-box.getCenterX(), -box.getCenterY());
      g.setColor(new Color(0xE5, 0xA0, 0x0D, (int) b[3]));
      g.fill(place.createTransformedShape(bolt));
    }
  }

  /** The mark with the name beside it ([stacked] false) or under it, centred on cx, cy. */
  static void lockup(Graphics2D g, Mark mark, Shape storm, Shape light, double wordWidth, double cx, double cy,
      double markSize, double nameTall, boolean stacked) {
    double nameWide = wordWidth * nameTall / 100, gap = markSize * 0.16;
    double mx, my, nx, ny;
    if (stacked) {
      double tall = markSize + gap + nameTall;
      mx = cx - markSize / 2;
      my = cy - tall / 2;
      nx = cx - nameWide / 2;
      ny = my + markSize + gap;
    } else {
      double wide = markSize + gap + nameWide;
      mx = cx - wide / 2;
      my = cy - markSize / 2;
      nx = mx + markSize + gap;
      ny = cy - nameTall / 2;
    }
    mark.draw(g, mx, my, markSize, WHITE, 512);
    AffineTransform before = g.getTransform();
    g.translate(nx, ny);
    g.scale(nameTall / 100, nameTall / 100);
    g.setColor(WHITE);
    g.fill(storm);
    g.setColor(AMBER);
    g.fill(light);
    g.setTransform(before);
  }

  static void line(Graphics2D g, String text, double cx, double y, float size, Color ink) {
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    Font f = new Font("Segoe UI", Font.PLAIN, 1).deriveFont(size);
    var glyphs = f.createGlyphVector(g.getFontRenderContext(), text);
    g.setColor(ink);
    g.fill(glyphs.getOutline((float) (cx - glyphs.getLogicalBounds().getWidth() / 2), (float) y));
  }

  /**
   * The pictures Steam shows for a game in its library, which the setup and StormLight's own
   * "Add to Steam" put in Steam's grid folder: the tall cover, the wide one, the banner across the
   * game's page, and the name Steam lays over that banner.
   */
  static void steam(Mark mark, Shape storm, Shape light, double wordWidth) throws Exception {
    File out = new File("desktop/installer/steam");
    Color muted = new Color(0xC9, 0xC7, 0xC0);
    String about = "Your Plex library in a virtual cinema";
    write(picture(600, 900, 512, g -> {
      storm(g, mark, 600, 900, 300, 330);
      lockup(g, mark, storm, light, wordWidth, 300, 400, 330, 84, true);
      line(g, about, 300, 700, 27f, muted);
    }), new File(out, "portrait.png"));
    write(picture(920, 430, 512, g -> {
      storm(g, mark, 920, 430, 460, 200);
      lockup(g, mark, storm, light, wordWidth, 460, 190, 180, 84, false);
      line(g, about, 460, 372, 26f, muted);
    }), new File(out, "wide.png"));
    write(picture(1920, 620, 512, g -> {
      storm(g, mark, 1920, 620, 1380, 280);
      // The name goes over the left of this in Steam, so the mark sits to the right.
      mark.draw(g, 1160, 90, 440, new Color(255, 255, 255, 235), 512);
    }), new File(out, "hero.png"));
    write(picture(1280, 360, 512, g -> {
      lockup(g, mark, storm, light, wordWidth, 640, 150, 230, 118, false);
      line(g, about, 640, 332, 38f, new Color(0xE8, 0xE6, 0xE0));
    }), new File(out, "logo.png"));
  }

  public static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("preview")) preview(args);
    else all();
  }
}
