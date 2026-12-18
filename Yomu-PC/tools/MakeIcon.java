import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import javax.imageio.ImageIO;

/** Draws the Yomu icon (the same shapes as icon.svg) into icon.ico and the window icon. Run: java tools/MakeIcon.java */
public class MakeIcon {
    static BufferedImage draw(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        double s = size / 72.0;
        g.setTransform(new AffineTransform(s, 0, 0, s, -18 * s, -18 * s));
        g.setColor(new Color(0x2B1B17));
        g.fill(new RoundRectangle2D.Double(18, 18, 72, 72, 32, 32));
        g.setColor(new Color(0xFFB4A2));
        g.fill(quad(30, 38, 52, 43, 52, 76, 30, 71));
        g.setColor(new Color(0xFFDAD2));
        g.fill(quad(78, 38, 56, 43, 56, 76, 78, 71));
        g.dispose();
        return img;
    }

    static Path2D quad(double... p) {
        Path2D path = new Path2D.Double();
        path.moveTo(p[0], p[1]);
        for (int i = 2; i < p.length; i += 2) path.lineTo(p[i], p[i + 1]);
        path.closePath();
        return path;
    }

    public static void main(String[] args) throws Exception {
        ImageIO.write(draw(256), "png", new File("src/main/resources/icon.png"));
        int[] sizes = {16, 24, 32, 48, 64, 256};
        byte[][] pngs = new byte[sizes.length][];
        for (int i = 0; i < sizes.length; i++) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(draw(sizes[i]), "png", out);
            pngs[i] = out.toByteArray();
        }
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream("icon.ico"))) {
            out.writeShort(0);
            out.writeShort(Short.reverseBytes((short) 1));
            out.writeShort(Short.reverseBytes((short) sizes.length));
            int offset = 6 + 16 * sizes.length;
            for (int i = 0; i < sizes.length; i++) {
                out.writeByte(sizes[i] == 256 ? 0 : sizes[i]);
                out.writeByte(sizes[i] == 256 ? 0 : sizes[i]);
                out.writeByte(0);
                out.writeByte(0);
                out.writeShort(Short.reverseBytes((short) 1));
                out.writeShort(Short.reverseBytes((short) 32));
                out.writeInt(Integer.reverseBytes(pngs[i].length));
                out.writeInt(Integer.reverseBytes(offset));
                offset += pngs[i].length;
            }
            for (byte[] png : pngs) out.write(png);
        }
    }
}
