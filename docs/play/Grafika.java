import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class Grafika {
    static final Color ZELENA = new Color(0x1B6E4F), ZLUTA = new Color(0xF2B230);

    /** Popředí ikony v souřadnicích 108×108 (stejné jako ic_launcher_foreground.xml). */
    static void ikona(Graphics2D g) {
        Path2D r = new Path2D.Double();
        r.moveTo(36, 28); r.lineTo(72, 28); r.lineTo(72, 76);
        double x = 72;
        for (int i = 0; i < 8; i++) { r.lineTo(x - 4.5, i % 2 == 0 ? 73 : 76); x -= 4.5; }
        r.closePath();
        g.setColor(Color.WHITE); g.fill(r);
        g.setColor(ZELENA);
        g.fill(new Rectangle2D.Double(42, 36, 24, 3));
        g.fill(new Rectangle2D.Double(42, 44, 24, 3));
        g.fill(new Rectangle2D.Double(42, 52, 14, 3));
        g.fill(new Ellipse2D.Double(55, 53, 26, 26));
        g.setColor(ZLUTA); g.fill(new Ellipse2D.Double(57.5, 55.5, 21, 21));
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D c = new Path2D.Double(); c.moveTo(63.2, 66.2); c.lineTo(66.5, 69.5); c.lineTo(72.9, 62.7);
        g.draw(c);
    }

    static Graphics2D g(BufferedImage im) {
        Graphics2D g = im.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    public static void main(String[] a) throws Exception {
        String out = a[0];
        BufferedImage ik = new BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = g(ik);
        g.setColor(ZELENA); g.fillRect(0, 0, 512, 512);
        double s = 512 / 76.0; g.scale(s, s); g.translate(-16, -16);
        ikona(g); g.dispose();
        ImageIO.write(ik, "png", new File(out, "ikona-512.png"));

        BufferedImage fg = new BufferedImage(1024, 500, BufferedImage.TYPE_INT_RGB);
        g = g(fg);
        g.setColor(ZELENA); g.fillRect(0, 0, 1024, 500);
        AffineTransform t = g.getTransform();
        g.translate(70, 70); g.scale(360 / 76.0, 360 / 76.0); g.translate(-16, -16); ikona(g);
        g.setTransform(t);
        g.setColor(Color.WHITE);
        g.setFont(new Font("Segoe UI Semibold", Font.PLAIN, 76));
        g.drawString("EET pokladna", 470, 225);
        g.setFont(new Font("Segoe UI", Font.PLAIN, 34));
        g.drawString("Evidence tržeb EET 2.0", 474, 290);
        g.setColor(new Color(0xF2D58A));
        g.drawString("Zdarma · bez reklam · bez účtu", 474, 340);
        g.dispose();
        ImageIO.write(fg, "png", new File(out, "banner-1024x500.png"));
    }
}
