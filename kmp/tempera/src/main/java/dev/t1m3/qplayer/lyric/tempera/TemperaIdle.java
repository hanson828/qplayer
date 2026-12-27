package dev.t1m3.qplayer.lyric.tempera;

import java.util.ArrayList;
import java.util.List;

/**
 * 待机／前奏画面。
 *
 * <p>folia 的运行时在「没有段落可以画」时直接返回，什么都不留 —— 在它的宿主里那只是露出应用
 * 自己的背景，但 qplayer 的凝彩是<b>整帧独占</b>的宿主 pass：什么都不画就是一块黑板。于是
 * 「歌还没放到歌词」和「这首歌根本没有歌词」这两段会变成完全静止的黑屏。
 *
 * <p>这里补上那一层：纸色底 + 缓慢滚动的网点场 + 两块呼吸的几何板 + 曲名／歌手。前奏等待
 * 因此是一张像样的标题卡，而不是黑屏；整首没歌词的歌也有东西可看。
 *
 * <p>全部由绝对时间决定，seek 到同一时刻得到同一帧，不持有任何随机状态。
 */
public final class TemperaIdle {
    private final TemperaTextView textView;

    TemperaIdle(TemperaTextView textView) {
        this.textView = textView;
    }

    /** 网点场只有平移在变，所以按尺寸 + 颜色缓存整块图形（{@code Discs} 只建一次 Path）。 */
    private float cacheW = -1f;
    private float cacheH = -1f;
    private String cacheColor;
    private TemperaDraw.Graphic cacheDots;

    private TemperaPalette.Palette cachedPalette;
    private int tone1Argb;
    private int tone2Argb;
    private int paperArgb;
    private int inkArgb;
    private int tone4Argb;

    private String cachedTitle;
    private String cachedArtist;
    private float cachedTextW = -1f;
    private float cachedTextH = -1f;
    private long cachedTextGen = -1L;
    private TemperaGraphics.Text cachedTitleLine;
    private float cachedTitleSize;
    private TemperaGraphics.Text cachedArtistLine;
    private float cachedArtistSize;

    void dispose() {
        if (cacheDots != null) cacheDots.close();
        cacheDots = null;
        cachedTitleLine = null;
        cachedArtistLine = null;
        cachedTextGen = -1L;
    }

    private void syncPalette(TemperaPalette.Palette palette) {
        if (cachedPalette == palette) return;
        cachedPalette = palette;
        tone1Argb = TemperaColor.withAlpha(palette.tone1, 1f);
        tone2Argb = TemperaColor.withAlpha(palette.tone2, 1f);
        paperArgb = TemperaColor.withAlpha(palette.paper, 1f);
        inkArgb = TemperaColor.withAlpha(palette.ink, 1f);
        tone4Argb = TemperaColor.withAlpha(palette.tone4, 1f);
    }

    private static final int FONT_WEIGHT = 700;

    void paint(TemperaGraphics canvas, TemperaPalette.Palette palette,
               float width, float height, double time, String title, String artist, boolean inversion) {
        if (palette == null || width < 1f || height < 1f) return;
        syncPalette(palette);
        int save = canvas.save();
        // 极慢的整体呼吸：静止的几何也需要一点生命感，否则等待看起来像卡住了。
        float breath = 1f + (float) Math.sin(time * 0.22) * 0.012f;
        canvas.translate(width / 2f, height / 2f);
        canvas.scale(breath, breath);
        canvas.translate(-width / 2f, -height / 2f);

        paintDriftingPanels(canvas, width, height, time);
        paintDotField(canvas, palette, width, height, time);
        paintTitle(canvas, width, height, time, title, artist, inversion);

        canvas.restoreToCount(save);
    }

    /** 两块缓慢横移的色板：给空画面一个方向感，也给文字一个可反色的底。 */
    private void paintDriftingPanels(TemperaGraphics canvas,
                                     float width, float height, double time) {
        float drift = (float) Math.sin(time * 0.11) * width * 0.06f;
        float drift2 = (float) Math.cos(time * 0.07) * width * 0.05f;

        float upperY = height * 0.14f;
        float lowerY = height * 0.74f;
        float bandH = height * 0.09f;

        float upperX = -width * 0.1f + drift;
        float lowerX = -width * 0.1f + drift2;
        canvas.drawRect(upperX, upperY, upperX + width * 1.2f, upperY + bandH, tone1Argb, 1f);
        canvas.drawRect(lowerX, lowerY, lowerX + width * 1.2f, lowerY + bandH * 0.7f, tone2Argb, 1f);
    }

    /** 缓慢滚动的网点场：它是「凝彩」的底噪，静止时也一直在流动。 */
    private void paintDotField(TemperaGraphics canvas, TemperaPalette.Palette palette,
                                      float width, float height, double time) {
        float spacing = Math.max(20f, Math.min(46f, Math.min(width, height) * 0.05f));
        if (cacheDots == null || Math.abs(cacheW - width) > 0.5f || Math.abs(cacheH - height) > 0.5f
                || !palette.tone3.equals(cacheColor)) {
            List<TemperaCurves.Disc> dots = new ArrayList<>();
            for (float y = -spacing * 2f; y <= height + spacing * 2f; y += spacing) {
                for (float x = -spacing * 2f; x <= width + spacing * 2f; x += spacing) {
                    dots.add(new TemperaCurves.Disc(x, y, spacing * 0.055f));
                }
            }
            cacheW = width;
            cacheH = height;
            cacheColor = palette.tone3;
            if (cacheDots != null) cacheDots.close();
            cacheDots = TemperaShapes.drawDiscs(dots, palette.tone3, 0.5f);
            cacheDots.setPivot(0f, 0f);
        }
        float ox = (float) ((time * 9.0) % spacing);
        if (ox < 0f) ox += spacing;
        float oy = (float) ((time * 4.05) % spacing);
        if (oy < 0f) oy += spacing;
        cacheDots.setPosition(ox, -oy).paint(canvas);
    }

    /** 曲名 / 歌手。曲名与歌词字形一样走差分反色，所以始终读得出来。 */
    private void paintTitle(TemperaGraphics canvas,
                            float width, float height, double time,
                            String title, String artist,
                            boolean inversion) {
        float centerX = width / 2f;
        // 标题略微上下浮动，幅度控制在「看得出在动、但不像在抖」。
        float floatY = (float) Math.sin(time * 0.35) * height * 0.012f;
        float centerY = height * 0.44f + floatY;

        String text = title == null ? "" : title.trim();
        String artistText = artist == null ? "" : artist.trim();
        if (cachedTextGen != textView.generation()
                || !text.equals(cachedTitle)
                || !artistText.equals(cachedArtist)
                || Math.abs(cachedTextW - width) > 0.5f
                || Math.abs(cachedTextH - height) > 0.5f) {
            cachedTitle = text;
            cachedArtist = artistText;
            cachedTextW = width;
            cachedTextH = height;
            cachedTitleLine = null;
            cachedTitleSize = 0f;
            if (!text.isEmpty()) {
                float initial = Math.min(height * 0.26f, width * 0.16f);
                float maxWidth = width * 0.72f;
                TemperaGraphics.Text line = textView.lineFor(canvas, FONT_WEIGHT, initial, text);
                if (line != null) {
                    float w = line.width();
                    if (w > maxWidth && w > 1f) {
                        initial = Math.max(14f, initial * (maxWidth / w));
                        line = textView.lineFor(canvas, FONT_WEIGHT, initial, text);
                    }
                    if (line != null) {
                        cachedTitleLine = line;
                        cachedTitleSize = initial;
                    }
                }
            }
            cachedArtistLine = null;
            cachedArtistSize = 0f;
            if (!artistText.isEmpty()) {
                float subSize = cachedTitleSize > 0f
                        ? Math.max(15f, cachedTitleSize * 0.24f) : height * 0.035f;
                float maxWidth = width * 0.6f;
                TemperaGraphics.Text line = textView.lineFor(canvas, 500, subSize, artistText);
                if (line != null) {
                    float w = line.width();
                    if (w > maxWidth && w > 1f) {
                        subSize = Math.max(14f, subSize * (maxWidth / w));
                        line = textView.lineFor(canvas, 500, subSize, artistText);
                    }
                    if (line != null) {
                        cachedArtistLine = line;
                        cachedArtistSize = subSize;
                    }
                }
            }
            cachedTextGen = textView.generation();
        }

        if (cachedTitleLine != null) {
            textView.drawCachedLine(canvas, cachedTitleLine,
                    inversion ? paperArgb : inkArgb, 1f, centerX, centerY, inversion);
        }
        if (cachedArtistLine != null) {
            float cursor = centerY + cachedTitleSize * 0.78f;
            textView.drawCachedLine(canvas, cachedArtistLine,
                    tone4Argb, 0.78f, centerX, cursor + cachedArtistSize, false);
        }
    }
}
