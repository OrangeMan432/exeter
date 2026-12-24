package me.friendly.exeter.window;

import com.mojang.blaze3d.platform.InputConstants;
import me.friendly.api.minecraft.render.RenderMethods;
import me.friendly.api.minecraft.render.font.FontUtil;
import me.friendly.exeter.core.Exeter;
import me.friendly.exeter.module.impl.active.render.Colors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;

public abstract class Window {
  protected String title;
  protected int x, y, width, height;
  private boolean dragging;
  private int dragOffsetX, dragOffsetY;
  private boolean focused;
  private boolean hidden;
  protected static final int TITLE_HEIGHT = 16;
  private static final int CLOSE_BUTTON_SIZE = 10;

  public Window(String title, int x, int y, int width, int height) {
    this.title = title;
    this.x = x;
    this.y = y;
    this.width = width;
    this.height = height;
  }

  public void render(int mouseX, int mouseY, float partialTicks) {
    if (hidden) return;

    int screenHw = Minecraft.getInstance().getWindow().getGuiScaledWidth();
    int screenHh = Minecraft.getInstance().getWindow().getGuiScaledHeight();
    if (dragging) {
      // Keep the whole title bar on screen; raw mouse coordinates can run past the edges while
      // dragging, which would otherwise leave the window stranded off-screen.
      int maxX = Math.max(0, screenHw - width);
      int maxY = Math.max(0, screenHh - TITLE_HEIGHT);
      x = Math.max(0, Math.min(maxX, mouseX - dragOffsetX));
      y = Math.max(0, Math.min(maxY, mouseY - dragOffsetY));
    }

    int headerColor;
    int headerColorEnd;
    boolean horizontalTitle = useRollingRainbow() && rollingHorizontal();
    boolean inverseTitle = useRollingRainbow() && rollingInverse();
    if (horizontalTitle) {
      headerColor = headerColorEnd = 0;
    } else if (useRollingRainbow()) {
      int base = focused ? 220 : 150;
      headerColor = Colors.rollingSample(false, inverseTitle, x, y, screenHw, screenHh, base);
      headerColorEnd =
          Colors.rollingSample(false, inverseTitle, x, y + TITLE_HEIGHT, screenHw, screenHh, base);
    } else {
      headerColor =
          focused ? Colors.getClientColorCustomAlpha(220) : Colors.getClientColorCustomAlpha(150);
      headerColorEnd =
          focused
              ? Colors.getDarkerClientColorCustomAlpha(220)
              : Colors.getDarkerClientColorCustomAlpha(150);
    }

    if (horizontalTitle) {
      int base = focused ? 220 : 150;
      RenderMethods.drawHorizontalSpectrumRect(
          x,
          y,
          x + width,
          y + TITLE_HEIGHT,
          sx -> Colors.rollingSample(true, inverseTitle, sx, y, screenHw, screenHh, base));
    } else if (useGradient()) {
      RenderMethods.drawGradientRect(
          x, y, x + width, y + TITLE_HEIGHT, headerColor, headerColorEnd);
    } else {
      RenderMethods.drawRect(x, y, x + width, y + TITLE_HEIGHT, headerColor);
    }

    FontUtil.drawString(title, x + 4, y + 4, 0xFFFFFFFF);

    int closeX = x + width - CLOSE_BUTTON_SIZE - 3;
    int closeY = y + 3;
    boolean closeHovered =
        mouseX >= closeX
            && mouseX <= closeX + CLOSE_BUTTON_SIZE
            && mouseY >= closeY
            && mouseY <= closeY + CLOSE_BUTTON_SIZE;
    int closeColor = closeHovered ? 0xFFFF5555 : 0xFFCCCCCC;
    FontUtil.drawString("X", closeX + 2, closeY + 1, closeColor);

    RenderMethods.drawRect(x, y + TITLE_HEIGHT, x + width, y + height, 0x77000000);

    renderContent(mouseX, mouseY, partialTicks);

    if (focused) {
      int screenH = Minecraft.getInstance().getWindow().getGuiScaledHeight();
      int screenW = Minecraft.getInstance().getWindow().getGuiScaledWidth();
      boolean rolling = useRollingRainbow();
      boolean horizontal = rolling && rollingHorizontal();
      boolean inverse = rolling && rollingInverse();
      int topAccent =
          rolling && !horizontal
              ? Colors.rollingSample(false, inverse, x, y, screenW, screenH, 220)
              : Colors.getClientColorCustomAlpha(220);
      int bottomAccent =
          rolling && !horizontal
              ? Colors.rollingSample(false, inverse, x, y + height, screenW, screenH, 220)
              : Colors.getClientColorCustomAlpha(220);
      if (horizontal && rolling) {
        RenderMethods.drawHorizontalSpectrumRect(
            x - 1,
            y - 1,
            x + width + 1,
            y,
            sx -> Colors.rollingSample(true, inverse, sx, y, screenW, screenH, 220));
        RenderMethods.drawHorizontalSpectrumRect(
            x - 1,
            y + height,
            x + width + 1,
            y + height + 1,
            sx -> Colors.rollingSample(true, inverse, sx, y + height, screenW, screenH, 220));
        RenderMethods.drawRect(
            x - 1,
            y,
            x,
            y + height,
            Colors.rollingSample(true, inverse, x - 1, y, screenW, screenH, 220));
        RenderMethods.drawRect(
            x + width,
            y,
            x + width + 1,
            y + height,
            Colors.rollingSample(true, inverse, x + width, y, screenW, screenH, 220));
        return;
      }
      RenderMethods.drawRect(x - 1, y - 1, x + width + 1, y, topAccent);
      RenderMethods.drawRect(x - 1, y + height, x + width + 1, y + height + 1, bottomAccent);
      // Sampled per strip so long windows stay on-hue like the buttons do.
      float stripH = 4.0f;
      for (float sy = y; sy < y + height; sy += stripH) {
        float ey = Math.min(sy + stripH, y + height);
        int stripTop =
            rolling
                ? Colors.rollingSample(false, inverse, x, (int) sy, screenW, screenH, 220)
                : topAccent;
        int stripBottom =
            rolling
                ? Colors.rollingSample(false, inverse, x, (int) ey, screenW, screenH, 220)
                : bottomAccent;
        RenderMethods.drawGradientRect(x - 1, sy, x, ey, stripTop, stripBottom);
        RenderMethods.drawGradientRect(x + width, sy, x + width + 1, ey, stripTop, stripBottom);
      }
    }
  }

  protected abstract void renderContent(int mouseX, int mouseY, float partialTicks);

  /** Mirrors the ClickGUI {@code Gradient} setting: no gradient anywhere when it is off. */
  protected static boolean useGradient() {
    try {
      var module = Exeter.getInstance().getModuleManager().getModuleByAlias("clickgui");
      return !(module instanceof me.friendly.exeter.module.impl.toggle.render.ClickGui cg)
          || cg.showGradient.getValue();
    } catch (Exception e) {
      return true;
    }
  }

  /** Rolling rainbow master switch, read off the ClickGUI settings like the gradient. */
  protected static boolean useRollingRainbow() {
    try {
      var module = Exeter.getInstance().getModuleManager().getModuleByAlias("clickgui");
      return module instanceof me.friendly.exeter.module.impl.toggle.render.ClickGui cg
          && cg.rollingRainbow.getValue();
    } catch (Exception e) {
      return false;
    }
  }

  protected static boolean rollingHorizontal() {
    try {
      var module = Exeter.getInstance().getModuleManager().getModuleByAlias("clickgui");
      return module instanceof me.friendly.exeter.module.impl.toggle.render.ClickGui cg
          && cg.rollingDirection.getValue()
              == me.friendly.exeter.module.impl.toggle.render.ClickGui.RollingDirection.HORIZONTAL;
    } catch (Exception e) {
      return false;
    }
  }

  protected static boolean rollingInverse() {
    try {
      var module = Exeter.getInstance().getModuleManager().getModuleByAlias("clickgui");
      return module instanceof me.friendly.exeter.module.impl.toggle.render.ClickGui cg
          && cg.rollingInverse.getValue();
    } catch (Exception e) {
      return false;
    }
  }

  public boolean mouseClicked(int mouseX, int mouseY, int button) {
    if (hidden) return false;

    if (button == InputConstants.MOUSE_BUTTON_LEFT && isCloseHovered(mouseX, mouseY)) {
      hidden = true;
      return true;
    }

    if (button == InputConstants.MOUSE_BUTTON_LEFT && isHoveredTitle(mouseX, mouseY)) {
      dragging = true;
      dragOffsetX = mouseX - x;
      dragOffsetY = mouseY - y;
      focused = true;
      return true;
    }

    if (button == InputConstants.MOUSE_BUTTON_LEFT && isHovered(mouseX, mouseY)) {
      focused = true;
      return consumeClick(mouseX, mouseY, button);
    }

    return false;
  }

  public void mouseReleased(int button) {
    if (button == InputConstants.MOUSE_BUTTON_LEFT) {
      dragging = false;
    }
  }

  public boolean mouseDragged(int mouseX, int mouseY) {
    if (hidden || !focused) return false;
    return consumeDragged(mouseX, mouseY);
  }

  protected boolean consumeDragged(int mouseX, int mouseY) {
    return false;
  }

  public boolean mouseScrolled(double mouseX, double mouseY, double scrollDelta) {
    if (hidden || !isHovered(mouseX, mouseY)) return false;
    return consumeScroll(mouseX, mouseY, scrollDelta);
  }

  public boolean keyPressed(KeyEvent event) {
    if (hidden || !focused) return false;
    return consumeKeyPress(event);
  }

  protected boolean consumeClick(int mouseX, int mouseY, int button) {
    return false;
  }

  protected boolean consumeScroll(double mouseX, double mouseY, double scrollDelta) {
    return false;
  }

  protected boolean consumeKeyPress(KeyEvent event) {
    return false;
  }

  /**
   * Appends the character for a key press to a text buffer.
   *
   * <p>Must use {@code event.key()} (HID usage codes, contiguous per group), never {@code
   * event.keycode()} (the scancode). Letters map shift-aware, digits map 1-9/0 in HID order, and
   * Shift+Minus yields an underscore for Minecraft usernames.
   *
   * @return true if a character was appended
   */
  protected static boolean appendKeyChar(StringBuilder buffer, KeyEvent event, int maxLength) {
    if (buffer.length() >= maxLength) {
      return false;
    }
    int code = event.key();
    if (code >= InputConstants.KEY_A && code <= InputConstants.KEY_Z) {
      char typed = (char) ('A' + code - InputConstants.KEY_A);
      if (!Minecraft.getInstance().hasShiftDown()) {
        typed = Character.toLowerCase(typed);
      }
      buffer.append(typed);
      return true;
    }
    if (code >= InputConstants.KEY_1 && code <= InputConstants.KEY_9) {
      buffer.append((char) ('1' + code - InputConstants.KEY_1));
      return true;
    }
    if (code == InputConstants.KEY_0) {
      buffer.append('0');
      return true;
    }
    if (code == InputConstants.KEY_MINUS) {
      buffer.append(Minecraft.getInstance().hasShiftDown() ? '_' : '-');
      return true;
    }
    if (code == InputConstants.KEY_SPACE) {
      buffer.append(' ');
      return true;
    }
    return false;
  }

  public boolean isHovered(double mouseX, double mouseY) {
    return mouseX >= x && mouseX <= x + width && mouseY >= y && mouseY <= y + height;
  }

  private boolean isHoveredTitle(double mouseX, double mouseY) {
    return mouseX >= x && mouseX <= x + width && mouseY >= y && mouseY <= y + TITLE_HEIGHT;
  }

  private boolean isCloseHovered(double mouseX, double mouseY) {
    int closeX = x + width - CLOSE_BUTTON_SIZE - 3;
    int closeY = y + 3;
    return mouseX >= closeX
        && mouseX <= closeX + CLOSE_BUTTON_SIZE
        && mouseY >= closeY
        && mouseY <= closeY + CLOSE_BUTTON_SIZE;
  }

  public void setFocused(boolean focused) {
    this.focused = focused;
  }

  public boolean isFocused() {
    return focused;
  }

  public boolean isHidden() {
    return hidden;
  }

  /**
   * Modal windows (e.g. an embedded color picker) claim clicks anywhere on screen while open, since
   * their content usually extends past the window bounds.
   */
  public boolean isModal() {
    return false;
  }

  public void setHidden(boolean hidden) {
    this.hidden = hidden;
  }

  public boolean isDragging() {
    return dragging;
  }

  public String getTitle() {
    return title;
  }

  public int getX() {
    return x;
  }

  public int getY() {
    return y;
  }

  public int getWidth() {
    return width;
  }

  public int getHeight() {
    return height;
  }

  public void setPosition(int x, int y) {
    this.x = x;
    this.y = y;
  }
}
