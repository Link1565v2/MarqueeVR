import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** Draws Marquee VR's icon, a gold M on a dark tile, as a Windows .ico. Run: java MakeIcon.java out.ico */
public class MakeIcon {
  public static void main(String[] args) throws Exception {
    int[] sizes = {16, 24, 32, 48, 64, 128, 256};
    List<byte[]> images = new ArrayList<>();
    for (int size : sizes) {
      BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
      Graphics2D g = image.createGraphics();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.setColor(new Color(0x1A, 0x14, 0x10));
      int arc = Math.max(4, size * 9 / 32);
      g.fillRoundRect(0, 0, size, size, arc, arc);
      g.setColor(new Color(0xF2, 0xC1, 0x4E));
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(size * 0.72f)));
      String text = "M";
      int x = (size - g.getFontMetrics().stringWidth(text)) / 2;
      int y = (size + g.getFontMetrics().getAscent() - g.getFontMetrics().getDescent()) / 2;
      g.drawString(text, x, y);
      g.dispose();
      ByteArrayOutputStream png = new ByteArrayOutputStream();
      ImageIO.write(image, "png", png);
      images.add(png.toByteArray());
    }
    // ICO: a directory of PNG images, which Windows Vista and later read.
    try (DataOutputStream out = new DataOutputStream(new FileOutputStream(args[0]))) {
      writeShort(out, 0);
      writeShort(out, 1);
      writeShort(out, sizes.length);
      int offset = 6 + 16 * sizes.length;
      for (int i = 0; i < sizes.length; i++) {
        out.writeByte(sizes[i] >= 256 ? 0 : sizes[i]);
        out.writeByte(sizes[i] >= 256 ? 0 : sizes[i]);
        out.writeByte(0);
        out.writeByte(0);
        writeShort(out, 1);
        writeShort(out, 32);
        writeInt(out, images.get(i).length);
        writeInt(out, offset);
        offset += images.get(i).length;
      }
      for (byte[] image : images) out.write(image);
    }
  }

  private static void writeShort(DataOutputStream out, int value) throws Exception {
    out.writeByte(value & 0xFF);
    out.writeByte((value >> 8) & 0xFF);
  }

  private static void writeInt(DataOutputStream out, int value) throws Exception {
    writeShort(out, value & 0xFFFF);
    writeShort(out, (value >> 16) & 0xFFFF);
  }
}
