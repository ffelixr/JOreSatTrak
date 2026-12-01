package jsattrak.gui;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.SplashScreen;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;

/**
 * Animates the JVM {@link SplashScreen} overlay with a simple orbiting satellite
 * ring while the application initializes.
 */
public final class SplashAnimator {

    private static final int FRAME_DELAY_MS = 33;
    private static final double DEG_PER_FRAME = 6.0;

    private final SplashScreen splash;
    private final Thread thread;
    private volatile boolean running;

    private SplashAnimator(SplashScreen splash) {
        this.splash = splash;
        this.running = true;
        this.thread = new Thread(this::runLoop, "JOreSatTrak-SplashAnimator");
        this.thread.setDaemon(true);
    }

    /**
     * Starts animating the active JVM splash screen if one is visible.
     *
     * @return a {@link SplashAnimator} handle to stop the animation, or {@code null}
     *         if no splash screen is active.
     */
    public static SplashAnimator start() {
        if (GraphicsEnvironment.isHeadless()) {
            return null;
        }
        SplashScreen splash = SplashScreen.getSplashScreen();
        if (splash == null || !splash.isVisible()) {
            return null;
        }
        SplashAnimator animator = new SplashAnimator(splash);
        animator.thread.start();
        return animator;
    }

    /**
     * Stops the animation and closes the splash screen if it is still visible.
     */
    public void stop() {
        running = false;
        thread.interrupt();
        try {
            if (splash.isVisible()) {
                splash.close();
            }
        } catch (IllegalStateException ignored) {
            // Splash screen was already closed by AWT when the main window appeared.
        }
    }

    private void runLoop() {
        double angleDeg = 0.0;
        while (running) {
            try {
                if (!splash.isVisible()) {
                    break;
                }
                renderFrame(angleDeg);
                angleDeg = (angleDeg + DEG_PER_FRAME) % 360.0;
                Thread.sleep(FRAME_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (IllegalStateException e) {
                break;
            }
        }
    }

    private void renderFrame(double angleDeg) {
        Dimension size = splash.getSize();
        Graphics2D g = splash.createGraphics();
        if (g == null) {
            return;
        }
        try {
            int w = size.width;
            int h = size.height;

            // Clear overlay back to transparent so the base splash logo remains crisp.
            g.setComposite(AlphaComposite.Clear);
            g.fillRect(0, 0, w, h);

            g.setComposite(AlphaComposite.SrcOver);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            double margin = 4.0;
            double rx = (w - 2.0 * margin) / 2.0;
            double ry = (h - 2.0 * margin) / 2.0;
            double cx = w / 2.0;
            double cy = h / 2.0;

            // Trailing glowing orbital arc along the outer rim.
            g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(new Color(110, 255, 160, 170));
            g.draw(new Arc2D.Double(margin, margin, w - 2.0 * margin, h - 2.0 * margin, angleDeg - 65.0, 65.0, Arc2D.OPEN));

            // Orbiting satellite head at the leading edge of the arc.
            double rad = Math.toRadians(-angleDeg);
            double sx = cx + rx * Math.cos(rad);
            double sy = cy + ry * Math.sin(rad);

            g.setColor(new Color(140, 255, 180, 110));
            g.fill(new Ellipse2D.Double(sx - 5.0, sy - 5.0, 10.0, 10.0));

            g.setColor(new Color(235, 255, 245, 245));
            g.fill(new Ellipse2D.Double(sx - 2.5, sy - 2.5, 5.0, 5.0));

            splash.update();
        } finally {
            g.dispose();
        }
    }
}
