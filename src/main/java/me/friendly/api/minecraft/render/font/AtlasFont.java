package me.friendly.api.minecraft.render.font;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import me.friendly.api.minecraft.render.Textures;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

/**
 * Meteor-style self-owned font atlas: rasterizes a TrueType face with AWT into a single texture we
 * fully control (no vanilla stitcher involved). Glyphs bake white at a fixed height and are tinted
 * per draw.
 *
 * <p>Codepoints outside the pre-baked Latin range are baked on demand. When the selected face does
 * not contain a glyph (for example CJK text in Lexend or JetBrains Mono), the glyph is rasterized
 * from the platform sans-serif fallback and uploaded as its own small texture.
 */
public final class AtlasFont {
  public static final int BAKE_HEIGHT = 48;
  private static final int ATLAS_SIZE = 1024;
  private static final int COLS = 16;
  private static final int CELL = ATLAS_SIZE / COLS;
  private static final int FIRST_CODEPOINT = 32;
  private static final int GLYPH_COUNT = 224;

  public final Identifier textureId;
  public final int ascent;
  public final int cellHeight;

  private final Map<Integer, Glyph> glyphs = new HashMap<Integer, Glyph>();
  private final Map<Integer, Float> advances = new HashMap<Integer, Float>();
  private final Set<Integer> missing = new HashSet<Integer>();
  private final Font primary;
  private final Font fallback;
  private final FontRenderContext frc;
  private final int spaceAdvance;
  private TextureResources texture;

  public static final class Glyph {
    public final Identifier textureId;
    public final int textureWidth;
    public final int textureHeight;
    public final int u;
    public final int v;
    public final int width;
    public final float advance;
    public final int bearing;

    Glyph(
        Identifier textureId,
        int textureWidth,
        int textureHeight,
        int u,
        int v,
        int width,
        float advance,
        int bearing) {
      this.textureId = textureId;
      this.textureWidth = textureWidth;
      this.textureHeight = textureHeight;
      this.u = u;
      this.v = v;
      this.width = width;
      this.advance = advance;
      this.bearing = bearing;
    }
  }

  private AtlasFont(
      Identifier textureId,
      Font primary,
      Font fallback,
      FontRenderContext frc,
      int ascent,
      int spaceAdvance) {
    this.textureId = textureId;
    this.primary = primary;
    this.fallback = fallback;
    this.frc = frc;
    this.ascent = ascent;
    this.cellHeight = CELL;
    this.spaceAdvance = spaceAdvance;
  }

  public Glyph glyph(int codepoint) {
    Glyph glyph;
    synchronized (glyphs) {
      glyph = glyphs.get(Integer.valueOf(codepoint));
    }
    if (glyph != null) {
      return glyph;
    }
    if (!isDrawable(codepoint)) {
      return null;
    }
    return bakeDynamic(codepoint);
  }

  public float advance(int codepoint) {
    Glyph glyph;
    synchronized (glyphs) {
      glyph = glyphs.get(Integer.valueOf(codepoint));
      if (glyph != null) {
        return glyph.advance;
      }
      Float cached = advances.get(Integer.valueOf(codepoint));
      if (cached != null) {
        return cached.floatValue();
      }
    }
    float advance = measure(codepoint);
    synchronized (glyphs) {
      advances.put(Integer.valueOf(codepoint), Float.valueOf(advance));
    }
    return advance;
  }

  public void close() {
    if (texture != null) {
      try {
        texture.close();
      } catch (Exception ignored) {
      }
      texture = null;
    }
  }

  private static boolean isDrawable(int codepoint) {
    if (codepoint < FIRST_CODEPOINT) {
      return false;
    }
    if (codepoint >= Character.MIN_SURROGATE && codepoint <= Character.MAX_SURROGATE) {
      return false;
    }
    return codepoint <= Character.MAX_CODE_POINT;
  }

  private Font fontFor(int codepoint) {
    if (primary.canDisplay(codepoint)) {
      return primary;
    }
    if (fallback != null && fallback.canDisplay(codepoint)) {
      return fallback;
    }
    return null;
  }

  private float measure(int codepoint) {
    Font font = fontFor(codepoint);
    if (font == null) {
      return spaceAdvance;
    }
    try {
      String text = new String(Character.toChars(codepoint));
      GlyphVector glyphVector = font.createGlyphVector(frc, text);
      return (float) glyphVector.getGlyphMetrics(0).getAdvanceX();
    } catch (Exception e) {
      return spaceAdvance;
    }
  }

  /**
   * Bakes one codepoint that is not part of the static Latin atlas into its own small texture, so
   * the font never silently swaps unsupported characters for spaces.
   */
  private Glyph bakeDynamic(int codepoint) {
    synchronized (glyphs) {
      Glyph existing = glyphs.get(Integer.valueOf(codepoint));
      if (existing != null) {
        return existing;
      }
      if (missing.contains(Integer.valueOf(codepoint))) {
        return null;
      }
    }

    Font font = fontFor(codepoint);
    if (font == null) {
      synchronized (glyphs) {
        missing.add(Integer.valueOf(codepoint));
      }
      return null;
    }

    BufferedImage image = new BufferedImage(CELL, CELL, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = createGraphics(image);
    g.setFont(font);
    g.setColor(Color.WHITE);

    String text = new String(Character.toChars(codepoint));
    float advance;
    int bearing = 0;
    try {
      GlyphVector glyphVector = font.createGlyphVector(frc, text);
      advance = (float) glyphVector.getGlyphMetrics(0).getAdvanceX();
      double inkLeft = glyphVector.getGlyphVisualBounds(0).getBounds2D().getMinX();
      bearing = (int) Math.round(Math.max(0.0, Math.min(inkLeft, CELL / 2.0)));
    } catch (Exception e) {
      advance = g.getFontMetrics(font).charWidth(codepoint);
    }
    g.drawString(text, 0, ascent);
    g.dispose();

    Identifier id =
        Identifier.fromNamespaceAndPath(
            textureId.getNamespace(), textureId.getPath() + "_u" + Integer.toHexString(codepoint));
    Textures.register(id, () -> createAtlasImage(image));
    Textures.get(id);

    Glyph glyph =
        new Glyph(
            id,
            CELL,
            CELL,
            0,
            0,
            Math.min(Math.max(Math.round(advance), 1), CELL),
            advance,
            bearing);
    synchronized (glyphs) {
      glyphs.put(Integer.valueOf(codepoint), glyph);
      advances.put(Integer.valueOf(codepoint), Float.valueOf(advance));
    }
    System.out.println(
        "[Exeter] AtlasFont baked U+"
            + Integer.toHexString(codepoint).toUpperCase()
            + " from "
            + font.getFamily()
            + " ("
            + font.getName()
            + ")");
    return glyph;
  }

  public static AtlasFont bake(Font awt, Identifier textureId) {
    Font sized = awt.deriveFont(Font.PLAIN, (float) BAKE_HEIGHT);
    Font fallback = new Font(Font.SANS_SERIF, Font.PLAIN, BAKE_HEIGHT);
    BufferedImage image = new BufferedImage(ATLAS_SIZE, ATLAS_SIZE, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = createGraphics(image);
    FontMetrics fallbackMetrics = g.getFontMetrics(fallback);
    g.setFont(sized);
    FontMetrics metrics = g.getFontMetrics();
    int ascent = Math.max(metrics.getAscent(), fallbackMetrics.getAscent());
    FontRenderContext frc = g.getFontRenderContext();

    AtlasFont atlas =
        new AtlasFont(textureId, sized, fallback, frc, ascent, metrics.charWidth(' '));
    for (int i = 0; i < GLYPH_COUNT; i++) {
      int codepoint = FIRST_CODEPOINT + i;
      int col = i % COLS;
      int row = i / COLS;
      int cellX = col * CELL;
      int cellY = row * CELL;
      String s = String.valueOf((char) codepoint);
      Font font = sized.canDisplay(codepoint) || !fallback.canDisplay(codepoint) ? sized : fallback;
      g.setFont(font);
      float advance = g.getFontMetrics(font).charWidth(codepoint);
      int bearing = 0;
      if (codepoint != 32) {
        try {
          GlyphVector glyphVector = font.createGlyphVector(frc, s);
          advance = (float) glyphVector.getGlyphMetrics(0).getAdvanceX();
          double inkLeft = glyphVector.getGlyphVisualBounds(0).getBounds2D().getMinX();
          bearing = (int) Math.round(Math.max(0.0, Math.min(inkLeft, CELL / 2.0)));
        } catch (Exception ignored) {
        }
        g.drawString(s, cellX, cellY + ascent);
      }
      atlas.glyphs.put(
          Integer.valueOf(codepoint),
          new Glyph(
              textureId,
              ATLAS_SIZE,
              ATLAS_SIZE,
              cellX,
              cellY,
              Math.min(Math.max(Math.round(advance), 1), CELL),
              advance,
              bearing));
    }
    g.dispose();

    Textures.register(textureId, () -> createAtlasImage(image));
    atlas.texture = Textures.get(textureId);
    return atlas;
  }

  private static Graphics2D createGraphics(BufferedImage image) {
    Graphics2D g = image.createGraphics();
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
    g.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    return g;
  }

  /** Builds a fresh white image; the texture manager closes each one after uploading. */
  private static NativeImage createAtlasImage(BufferedImage image) {
    int width = image.getWidth();
    int height = image.getHeight();
    NativeImage nativeImage = new NativeImage(NativeImage.Format.RGBA, width, height, false);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int argb = image.getRGB(x, y);
        int a = (argb >> 24) & 0xFF;
        nativeImage.setPixelABGR(x, y, (a << 24) | 0x00FFFFFF);
      }
    }
    return nativeImage;
  }

  public static Font awtFromResource(String path) throws Exception {
    InputStream in = AtlasFont.class.getResourceAsStream(path);
    if (in == null) {
      throw new IllegalStateException("Missing bundled font " + path);
    }
    try {
      return Font.createFont(Font.TRUETYPE_FONT, in);
    } finally {
      in.close();
    }
  }

  public static Font awtFromFile(File file) throws Exception {
    return Font.createFont(Font.TRUETYPE_FONT, file);
  }

  public static Font awtSystem(String family) {
    return new Font(family, Font.PLAIN, BAKE_HEIGHT);
  }
}
