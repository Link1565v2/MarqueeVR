package org.cef.browser;

import java.awt.Canvas;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.cef.CefClient;
import org.cef.callback.CefDragData;
import org.cef.handler.CefRenderHandler;
import org.cef.handler.CefScreenInfo;

/**
 * A Chromium page drawn into memory, for StormLight's panels: like JCEF's own off-screen browser
 * (CefBrowserOsr), but without its OpenGL window. Each picture goes to {@link Pixels} as BGRA, top row
 * first, which is how StormLight's pictures take them. In JCEF's package because the browser class it
 * builds on is only open to it.
 */
public final class PixelBrowser extends CefBrowser_N implements CefRenderHandler {
  /** Where finished pictures go: called on Chromium's thread, with the whole page each time. */
  public interface Pixels {
    void paint(ByteBuffer bgra, int width, int height);
  }

  private final Rectangle view;
  private final Pixels pixels;
  private final double scale;
  /** Only a source for the input events, which JCEF reads; never shown. */
  private final Component source = new Canvas();
  private final CopyOnWriteArrayList<Consumer<CefPaintEvent>> listeners = new CopyOnWriteArrayList<>();

  /** A drop-down list open over the page (Chromium draws it apart), and its last picture. */
  private Rectangle popup;
  private ByteBuffer popupPixels;
  private ByteBuffer page;

  public PixelBrowser(
      CefClient client, String url, CefRequestContext context, int width, int height, double scale, Pixels pixels) {
    super(client, url, context, null, null, null);
    this.view = new Rectangle(0, 0, (int) Math.round(width / scale), (int) Math.round(height / scale));
    this.scale = scale;
    this.pixels = pixels;
    source.setSize(view.width, view.height);
  }

  @Override
  public void createImmediately() {
    createBrowser(getClient(), 0, getUrl(), true, false, null, getRequestContext());
  }

  @Override
  public Component getUIComponent() {
    return source;
  }

  @Override
  public CefRenderHandler getRenderHandler() {
    return this;
  }

  @Override
  protected CefBrowser_N createDevToolsBrowser(
      CefClient client, String url, CefRequestContext context, CefBrowser_N parent, Point inspectAt) {
    return null;
  }

  @Override
  public CompletableFuture<BufferedImage> createScreenshot(boolean nativeResolution) {
    return CompletableFuture.failedFuture(new UnsupportedOperationException());
  }

  // ---- Input: [x] and [y] in the page's own pixels (the view, before scaling) ----

  /** A mouse event: [id] is MouseEvent's MOUSE_MOVED, MOUSE_PRESSED, MOUSE_RELEASED, MOUSE_EXITED... */
  public void mouse(int id, int x, int y, boolean down) {
    int modifiers = down ? InputEvent.BUTTON1_DOWN_MASK : 0;
    int button = (id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_RELEASED) ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON;
    int clicks = button == MouseEvent.NOBUTTON ? 0 : 1;
    sendMouseEvent(new MouseEvent(source, id, System.currentTimeMillis(), modifiers, x, y, clicks, false, button));
  }

  /** The wheel: [notches] down is positive, as Java has it. */
  public void wheel(int x, int y, int notches) {
    sendMouseWheelEvent(new MouseWheelEvent(
        source, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, x, y, 0, false,
        MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, notches));
  }

  public int viewWidth() {
    return view.width;
  }

  public int viewHeight() {
    return view.height;
  }

  // ---- CefRenderHandler ----

  @Override
  public Rectangle getViewRect(CefBrowser browser) {
    return view;
  }

  @Override
  public boolean getScreenInfo(CefBrowser browser, CefScreenInfo info) {
    info.Set(scale, 32, 8, false, view.getBounds(), view.getBounds());
    return true;
  }

  @Override
  public Point getScreenPoint(CefBrowser browser, Point viewPoint) {
    return new Point(viewPoint);
  }

  @Override
  public synchronized void onPopupShow(CefBrowser browser, boolean show) {
    if (!show) {
      popup = null;
      popupPixels = null;
      if (page != null) pixels.paint(page.rewind(), pageWidth, pageHeight);
    }
  }

  @Override
  public synchronized void onPopupSize(CefBrowser browser, Rectangle size) {
    // In view pixels; the pictures come at the device's.
    popup = new Rectangle(
        (int) Math.round(size.x * scale), (int) Math.round(size.y * scale),
        (int) Math.round(size.width * scale), (int) Math.round(size.height * scale));
  }

  private int pageWidth;
  private int pageHeight;
  /** The page with an open list drawn over it; kept between paints, as it's megabytes each time. */
  private ByteBuffer composed;

  @Override
  public synchronized void onPaint(
      CefBrowser browser, boolean isPopup, Rectangle[] dirtyRects, ByteBuffer buffer, int width, int height) {
    if (isPopup) {
      if (popup == null) return;
      popupPixels = copy(popupPixels, buffer, width * height * 4);
      popup.width = width;
      popup.height = height;
    } else {
      page = copy(page, buffer, width * height * 4);
      pageWidth = width;
      pageHeight = height;
    }
    if (page == null) return;
    ByteBuffer out = page;
    if (popup != null && popupPixels != null) {
      // The list drawn over a copy of the page, row by row, clipped to it.
      out = composed = copy(composed, page.rewind(), page.capacity());
      for (int row = 0; row < popup.height; row++) {
        int y = popup.y + row;
        if (y < 0 || y >= pageHeight) continue;
        int x0 = Math.max(popup.x, 0);
        int x1 = Math.min(popup.x + popup.width, pageWidth);
        if (x1 <= x0) continue;
        ByteBuffer line = popupPixels.duplicate();
        line.position((row * popup.width + (x0 - popup.x)) * 4).limit(line.position() + (x1 - x0) * 4);
        out.position((y * pageWidth + x0) * 4);
        out.put(line);
      }
    }
    pixels.paint(out.rewind(), pageWidth, pageHeight);
    if (!listeners.isEmpty()) {
      CefPaintEvent event = new CefPaintEvent(browser, isPopup, dirtyRects, buffer, width, height);
      for (Consumer<CefPaintEvent> l : listeners) l.accept(event);
    }
  }

  private static ByteBuffer copy(ByteBuffer into, ByteBuffer from, int size) {
    if (into == null || into.capacity() != size) into = ByteBuffer.allocateDirect(size);
    into.clear();
    ByteBuffer source = from.duplicate();
    source.rewind().limit(size);
    into.put(source);
    return into.rewind();
  }

  @Override
  public void addOnPaintListener(Consumer<CefPaintEvent> listener) {
    listeners.add(listener);
  }

  @Override
  public void setOnPaintListener(Consumer<CefPaintEvent> listener) {
    listeners.clear();
    listeners.add(listener);
  }

  @Override
  public void removeOnPaintListener(Consumer<CefPaintEvent> listener) {
    listeners.remove(listener);
  }

  @Override
  public boolean onCursorChange(CefBrowser browser, int cursorType) {
    return true;
  }

  @Override
  public boolean startDragging(CefBrowser browser, CefDragData dragData, int mask, int x, int y) {
    return false;
  }

  @Override
  public void updateDragCursor(CefBrowser browser, int operation) {}
}
